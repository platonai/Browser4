# WebPage 持久化时机全景

> 调查日期：2026-11-29
> 目标：明确哪些路径会把页面内容写入 WebDb，哪些不会；帮助理解 CLI 命令与后端存储层的关系。

---

## 一、自动持久化的唯一主路径

整个仓库中，**自动持久化**（即"页面加载完自动存一下"）只有一个入口：

**`LoadComponent.onLoaded()` → `persist(page, options)` → `webDb.put(page)`**

位置：`browser4-core/browser4-skeleton/.../workflow/component/LoadComponent.kt`

```kotlin
private fun onLoaded(page: WebPage, normURL: NormURL) {
    // ... cache 处理、report、parse ...

    if (options.persist && !page.isCanceled && !options.readonly) {
        persist(page, options)   // ← 唯一自动入口
    }
}
```

### 三个守卫条件（必须同时满足）

| 条件 | 来源 | 默认值 | 关闭方式 |
|------|------|--------|---------|
| `options.persist == true` | `LoadOptions.persist` | `true` | `-persist false` |
| `!page.isCanceled` | 页面状态 | — | 用户 `Ctrl+C` / 超时 |
| `!options.readonly` | `LoadOptions.readonly` | `false` | `-readonly` |

### persist() 内部做了什么

```kotlin
private fun persist(page: WebPage, options: LoadOptions) {
    // 1. 内容裁剪 — storeContent=false 或 dropContent=true 时清掉 HTML 正文
    if (options.dropContent || !options.storeContent) {
        page.clearPersistContent()
    }

    // 2. 缓存命中的页面 — 清掉 CONTENT field 的 dirty 标记，避免覆盖掉旧内容
    if (page.isCached) {
        page.unbox().clearDirty(GWebPage.Field.CONTENT.index)
    }

    // 3. 写入 Gora WebDb
    webDb.put(page)
    ++numWrite

    // 4. 批量 flush — Gora 底层是 HBase/文件系统，put() 可能先进入 batch 队列
    if (numWrite < 200) {
        flush()                          // 前 200 次每次都 flush
    } else if (!options.lazyFlush || numWrite % 20 == 0) {
        flush()                          // 之后每 20 次 flush 一次；lazyFlush=true 则等到 numWrite >= 200
    }
}
```

---

## 二、手动持久化路径（共两处，均无条件守卫）

### 路径 A：Session API

位置：`AbstractPulsarSession.kt:771`

```kotlin
override suspend fun persist(page: WebPage) = ensureActive { context.webDb.put(page) }
```

### 路径 B：Context API

位置：`AbstractPulsarContext.kt:534-536`

```kotlin
override fun persist(page: WebPage) {
    webDbOrNull?.put(page, false)   // batch=false，跳过 Gora 批量缓冲，立即落盘
}
```

注意：`webDbOrNull` 可能为 null（context 已关闭或未初始化），此时是**静默空操作**。

**两条路径都不检查 `persist` 选项、`isCanceled`、`readonly`，直接写 DB。** 典型用途是用户手动构建了 page shell 后存进去，几乎所有业务代码都不需要手动调。

---

## 三、Flush 触发时机

`webDb.put()` 之后数据可能还在 Gora 缓冲中，`flush()` 才真正刷盘：

| 位置 | 触发条件 | 说明 |
|------|---------|------|
| `LoadComponent.persist()` 内部 | `numWrite < 200` 每次 flush；`numWrite >= 200` 时 `!lazyFlush` 或每 20 次 flush | LoadComponent 自己维护计数器 |
| `session.flush()` | 用户显式调用 | 透传 `context.webDb.flush()` |
| `context.flush()` | 用户显式调用 | 同上 |

**关闭时不 flush** — `AbstractPulsarContext.doClose0()` 只关闭 session 和 closable 对象，不主动调 `webDb.flush()`。如果 LoadComponent 最后几次写入还没到 flush 阈值就进程终止，取决于 Gora 底层存储的 memstore 刷盘策略。

---

## 四、不走 WebPage 持久化范畴的持久化机制

| 模块 | 持久化内容 | 存储介质 | 是否走 WebDb |
|------|-----------|---------|-------------|
| `CrawlCheckpoint` | 爬取任务的可恢复状态（已爬/失败/未完成 URL 列表） | JSON 文件 + JSONL 行日志 | ❌ |
| `CrawlLedger` | 爬取轮次的内存计数器 | 纯内存（不持久化） | ❌ |
| `JsonlPersistence`（browser4-agent-tools） | Swarm 任务状态、Agent Runner 进度快照 | JSONL 文件 | ❌ |
| `AgentHistory` / `AgentFileSystemSnapshot` | Agent 对话历史、文件系统快照 | 文件系统 | ❌ |

这些是**任务级流程状态**，和页面内容持久化是两条独立路径。

---

## 五、CLI 命令分类：哪些会触发 WebPage 持久化

### 会触发持久化的 CLI 命令

| CLI 命令 | 后端路径 | 持久化触发方式 |
|---------|---------|---------------|
| `crawl` / `crawl resume` | `CrawlService` → `ScrapeService.loadDocument()` | `session.load()` → `onLoaded()` → `persist()` |
| `swarm submit` | `SwarmService` → `SwarmFacade` → `ScrapeHyperlink` → 同上 | 同上 |
| `htmlsnapshot capture` | `HTMLSnapshotToolExecutor.capture()` → `session.capture()` → `LoadComponent.capture()` | `capture()` 最终走 `loadNormalURLWithEventHandlersDeferred()` → `onLoaded()` → `persist()` |
| `scrape` | `SnapshotFormatStepRunner.acquireSnapshot()` → `html_snapshot.capture` 工具 → 同上 | 内部调用 htmlsnapshot capture 工具 |
| `batch` | batch 步骤包含上述命令时 | 同上述 |
| `loop` | task 内容包含上述命令时 | 同上述 |

**持久化写入的页面特征**：
- `htmlsnapshot capture` 和 `scrape` 写入**当前标签页的归一化 URL**（不是 CLI 参数里可能指定的 URL），因为它们序列化的是 tab 当前显示的 live DOM
- `crawl` / `swarm submit` 写入的是被 fetch 的目标 URL

### 不会触发持久化的 CLI 命令

#### 纯 Driver 层操作（不走 WebPage / WebDb）

这些命令直接调 CDP（`driver.navigate`、`driver.click` 等），不创建 WebPage 对象：

| 类别 | CLI 命令 |
|------|---------|
| 导航 | `goto` / `open <url>` / `reload` / `go-back` / `go-forward` |
| 键盘 | `type` / `fill` / `press` / `key` / `keydown` / `keyup` / `keyboard` |
| 鼠标 | `click` / `dblclick` / `hover` / `drag` / `mousemove` / `mousedown` / `mouseup` / `mousewheel` / `scroll` |
| 表单 | `select` / `upload` / `check` / `uncheck` |
| 等待 | `wait` |
| 脚本 | `eval` / `console` / `errors` / `cdp` |
| 下载/网络 | `profiler-start` / `profiler-stop` / `download` / `network-requests` |
| 标签/会话 | `tabs *` / `close` / `attach` / `disconnect` / `profile-import` |

#### 只读查询（带 `-readonly` 选项阻止持久化）

`LoadComponent.persist()` 的守卫条件 `!options.readonly` 会拦截：

| CLI 命令 | 后端实现 |
|---------|---------|
| `htmlsnapshot get` / `query` / `grep` | `storedPageOrIndependentLoad()` → `sessionManager.load("-readonly")` |
| `htmlsnapshot inspect` / `summary` / `algorithms` | 读取存储或当前页面 DOM |
| `snapshot` / `snapshot-grep` / `snapshot-list` / `snapshot-clean` | 从当前页面读 DOM / 清理快照缓存 |
| `diff-snapshot` | 内存中对比 |

#### WebDb 管理命令（绕过 LoadComponent）

直接操作 WebDb，但不走 `onLoaded` 钩子：

| CLI 命令 | 说明 |
|---------|------|
| `webdb-export` | 从 WebDb 读取已有页面 |
| `webdb-delete` | 从 WebDb 删除 |
| `webdb-import` | 向 WebDb 写入（绕过 onLoaded，不算"自动持久化"） |

#### 其他完全不涉及浏览器/Db 的命令

`install` / `uninstall` / `skills*` / `webminer*` / `open`（无 URL 时）

---

## 六、核心分水岭：Driver 层 vs Session 层

```
CLI 命令
  │
  ├─ driver 操作 (driver.navigate / driver.click / driver.fill ...)
  │    └─ 直接 CDP → 不创建 WebPage → 不持久化
  │
  └─ session 操作 (session.load / session.capture)
       └─ LoadComponent.onLoaded()
            └─ if (persist && !isCanceled && !readonly)
                 └─ webDb.put(page)  ← 唯一的自动持久化入口
```

**最大的误解**：`goto` 命令不持久化页面——它只是让 Chrome 导航到那个 URL，Chrome 自己的 HTTP 缓存负责缓存页面内容，但 Browser4 的 WebDb 里不会留下这条 URL 的记录。

只有四类命令会真正把页面内容写入 WebDb：
1. `crawl` / `crawl resume`
2. `swarm submit`
3. `htmlsnapshot capture`
4. `scrape`

---

## 七、数据流示意图

```
                      ┌───────────────────────────────────────────────────────────┐
                      │                    CLI 层 (Rust)                        │
                      └──────┬──────────────────────────────────────────────────┘
                             │ HTTP POST /api/mcp/tool/call
                             ▼
┌─────────────────────────────────────────────────────────────────────────────────────┐
│                  MCPToolController (normalize + dispatch)                           │
│  FRONTEND_TOOL_NAME_ALIASES:                                                        │
│    browser_navigate → navigate          ← driver 操作                                │
│    browser_snapshot → aria_snapshot     ← 不持久化                                   │
│    browser_navigate_back → go_back       ← driver 操作                               │
│    ...                                                                              │
└──────┬──────────────────────────────────────┬──────────────────────────────────────┘
       │                                        │
       ▼                                        ▼
BrowserTabToolExecutor                      各自定义 Executor
┌──────────────────────────────────────────────────────────────────────────────────────┐
│ BrowserTabToolExecutor.navigate()                                                     │
│   → driver.navigate(url)  ← 直接 CDP Page.navigate()                                  │
│   → 不创建 WebPage → 不触发 LoadComponent → 不持久化                                   │
└──────────────────────────────────────────────────────────────────────────────────────┘

┌──────────────────────────────────────────────────────────────────────────────────────┐
│ HTMLSnapshotToolExecutor.capture()                                                    │
│   → session.capture(driver, url)                                                      │
│   → LoadComponent.capture(normURL, driver)                                            │
│   → loadNormalURLWithEventHandlersDeferred(normURL, page)                             │
│     → onLoaded(page, normURL)                                                         │
│       → if (persist && !isCanceled && !readonly)                                       │
│         → LoadComponent.persist(page, options)                                        │
│           → webDb.put(page)  ← 持久化                                                  │
└──────────────────────────────────────────────────────────────────────────────────────┘

┌──────────────────────────────────────────────────────────────────────────────────────┐
│ ScrapeService.loadDocument()                                                          │
│   → session.load(url, options)                                                        │
│   → 同上 LoadComponent 链路 → webDb.put(page)  ← 持久化                                │
│                                                                                        │
│ CrawlService / SwarmService 都是套壳，最终走到 ScrapeService.loadDocument()              │
└──────────────────────────────────────────────────────────────────────────────────────┘
```

---

## 八、持久化的页面标识

| 命令 | 写入的 URL 标识 | 说明 |
|------|----------------|------|
| `crawl` / `swarm submit` | 目标 fetch URL 的归一化形式 | 从 seed/frontier 发现的 URL |
| `htmlsnapshot capture` | **当前 tab 的归一化 URL** | 不是 capture 命令的参数，而是 live DOM 所在 URL |
| `scrape` | 同上（内部调 htmlsnapshot capture） | |
| 手动 `session.persist(page)` | page.url | 你自己构建的 page shell 的 url |

`htmlsnapshot capture` 的 URL 覆盖保护：同一 URL 的第二次 capture 会因为 page cache 而不会覆盖旧内容，所以它用 `MUST_WRITE_OPTION = "-expires 0s"` 强制绕过缓存，确保每次 capture 都是当前 tab 的快照。

---

## 九、影响持久化的 LoadOptions

从 CLI 传入 args 字符串，最终被 `LoadOptions` 解析：

| 选项 | 默认 | 影响 |
|------|------|------|
| `-persist true/false` | `true` | 关闭后 `onLoaded()` 里的 persist 守卫条件直接拦截 |
| `-readonly` | `false` | 开启后同上 |
| `-storeContent true/false` | `true` | `persist()` 内部决定是否把 HTML 正文写入 DB |
| `-dropContent true/false` | `false` | 与 `!storeContent` 等价 |
| `-lazyFlush` | `false` | 影响 flush 频率阈值 |

CLI 层面：`htmlsnapshot get` / `query` 这些命令会自动拼上 `-readonly`，用户无法改写。`crawl` / `swarm submit` / `htmlsnapshot capture` 则默认 `persist=true`，用户可以通过 `--args "-persist false"` 覆盖。

---

## 十、关键代码索引

| 功能 | 文件 | 行号 |
|------|------|------|
| 自动持久化唯一入口 | `browser4-core/browser4-skeleton/.../component/LoadComponent.kt` | L451-L452 |
| persist() 实现 | 同上 | L688-L713 |
| persist flush 策略 | 同上 | L708-L712 |
| 手动持久化（Session API） | `browser4-core/browser4-skeleton/.../session/AbstractPulsarSession.kt` | L771 |
| 手动持久化（Context API） | `browser4-core/browser4-skeleton/.../context/support/AbstractPulsarContext.kt` | L534-L536 |
| LoadOptions.persist 默认值 | `browser4-core/browser4-skeleton/.../options/LoadOptions.kt` | L478 |
| BrowserTabToolExecutor.navigate 实现 | `browser4-agentic/.../tools/builtin/BrowserTabToolExecutor.kt` | L1441-L1456 |
| HTMLSnapshotToolExecutor.capture 实现 | `browser4-rest/.../agent/tool/HTMLSnapshotToolExecutor.kt` | L404-L489 |
| ScrapeService.loadDocument | `browser4-agent-tools/.../crawl/service/ScrapeService.kt` | L46-L68 |
| SnapshotFormatStepRunner.acquireSnapshot | `browser4-rest/.../scrape/SnapshotFormatStepRunner.kt` | L87-L89 |
| CrawlCheckpointStore（独立持久化） | `browser4-rest/.../crawl/CrawlCheckpoint.kt` | 全文 |
| CrawlLedger（内存态） | `browser4-rest/.../crawl/CrawlLedger.kt` | 全文 |
| JsonlPersistence（独立持久化） | `browser4-agent-tools/.../common/JsonlPersistence.kt` | 全文 |
| FRONTEND_TOOL_NAME_ALIASES | `browser4-rest/.../mcp/controller/MCPToolController.kt` | L287-L291 |
| CLI 命令定义 | `cli/browser4-cli/src/commands.rs` | 全文（goto L1481, crawl L4744, scrape L3454, htmlsnapshot L5063） |

---

*Last updated: 2026-11-29*
