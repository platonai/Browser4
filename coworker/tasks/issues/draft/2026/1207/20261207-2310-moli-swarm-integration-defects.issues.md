# Issues: moli 内核在 swarm 采集下不可用（池忽略 channel / CDP 事件严格反序列化 / 进程泄漏 / 并发空页）

> **Source:** 2026-12-07 22:16–22:47 本机实测（dev backend `4.17.5-SNAPSHOT`，channel=moli，真实 Amazon Best Sellers 采集）
> **Date:** 20261207-2310 · **Mode:** dev
> **状态:** **已提交 GitHub #664** · https://github.com/platonai/Browser4/issues/664（缺陷未修复，等排期；正文见英文版，本文件为中文原始记录）
> **代码基线:** `4.17.5-SNAPSHOT` @ `ffb94877f8`
> **报告人:** 本会话 agent（用 `swarm` + `moli` 采集 Amazon 耳机热卖榜时发现）
> **影响面:** `swarm` + 任何**非 Chromium 内核**（`moli` / `lightpanda` / `obscura`）的可用性

---

## 0. 结论摘要

| 编号 | 问题 | 是产品缺陷吗 | 置信度 | 建议决策 |
|---|---|---|---|---|
| I1 | `swarm create` **没有 `--channel`**；会话能力里的 `channel` 不进入 swarm 的隐私上下文池，池仍用 Chrome 静默跑 | 是（静默用错浏览器） | 高 | ACCEPT |
| I2 | moli 的 `Network.requestWillBeSent` 不带 `initialPriority`，严格 CDP DTO 对**每个事件**抛 NPE（本次日志 **3282 次**，每行带完整栈） | 是（跨内核兼容 + 日志风暴） | 高 | ACCEPT |
| I3 | `close` / `swarm close` 打印 "Browser terminated"，moli 子进程仍存活（实测 **2 个残留**，各 60–80s CPU） | 是（进程泄漏） | 高 | ACCEPT |
| I4 | 同一 moli 进程并发 6–12 个标签抓商品页时返回 **0 字节页**，`Runtime.evaluate` 超时（本次 **49** 个空页 / **11** 次超时，转为 51 次重试风暴） | 是（可用性 + 错误语义） | 中-高 | ACCEPT（先加保护，再找上游） |
| I5 | 观察项：非 Chromium 复用 `app-data/browser/chrome/default` 目录名；`swarm status <batch>` 先打一条 `Swarm task not found` WARN；榜单 page 2 在 moli 下只渲染 30 条 | 否 / 待确认 | 中 | 记录 |

**一句话**：`swarm` 目前是一条只对 Chromium 成立的路径——选不到非 Chromium 内核（I1），选到了也会被事件反序列化拖死（I2/I4），关会话还回收不掉进程（I3）。

---

## 1. 环境与复现素材

| 项 | 值 |
|---|---|
| OS | Windows 11 10.0.26300（20 核 / 31.7 GB） |
| Browser4 | `4.17.5-SNAPSHOT`（本地 runtime bundle，dev server 端口 8282） |
| moli | `moli 1.1.28`（`%LOCALAPPDATA%\Moli\bin\moli.exe`） |
| JVM | GraalVM JDK 25（`JAVA_HOME`），server 由 `b4w.ps1` 拉起 |
| 目标站点 | `https://www.amazon.com/gp/bestsellers/electronics/172541`（Headphones & Earbuds） |
| 采集脚本 | `.b4scratch/q-bestsellers.sql` / `q-product.sql` / `seeds-products.txt`（已被 gitignore） |
| 后端日志 | `browser4-apps/browser4-bundle/target/runtime-bundle/_work/browser4-bundle-runtime-windows-x64/browser4-bundle-runtime-windows-x64/logs/pulsar.log` |

本次实测中 moli 确实成功驱动过页面（不是完全不可用）：

```
22:27:16.651 Permanent privacy context is created | #default
22:27:16.767 Moli startup command: ...\moli.EXE serve --host 127.0.0.1 --port 36550 --layout --block-private-networks
22:27:16.932 'moli' ready on 127.0.0.1:36550 (pid=57968)
```

两条榜单页各 32.7s / 33.4s 完成、50 条 + 30 条数据；商品详情页单标签 37–40s 完成。问题出在**选择、并发与关闭**这三处。

---

## 2. I1 — swarm 池忽略会话级 `channel`，静默用 Chrome

### 现象

先按"会话能力"指定 moli（`/api/system/status` 里能看到 `"channel": "moli"`），再建 swarm 会话并提交任务，任务实际跑在 Chrome 上：

```
22:21:54.527 Permanent privacy context is created | #default | ...\app-data\browser\chrome\default
22:21:54.547 ChromeLauncher - Found valid existing Chrome process on port: 6129
22:21:54.555 ChromeLauncher - Reusing existing Chrome process, CDP URL: ws://127.0.0.1:6129/devtools/browser/58d86762-...
```

### 复现

```powershell
# 1) 会话级 channel（无效）：直接打 MCP open_session，SWARM 会话带 channel=moli
$body = @{ tool='open_session'; arguments=@{ capabilities=@{
  sessionId='SWARM'; channel='moli'; profileMode='SEQUENTIAL'; displayMode='HEADLESS'
} } } | ConvertTo-Json -Depth 6
Invoke-RestMethod -Uri 'http://127.0.0.1:8282/mcp/call-tool' -Method Post -ContentType 'application/json' -Body $body

# 2) CLI 侧确认它没有 --channel（只有 profile-mode/max-open-tabs/max-browser-contexts/display-mode/clear-stale/session/profile）
./b4w.ps1 swarm create --display-mode HEADLESS --max-browser-contexts 2 --max-open-tabs 4

# 3) 提交任务 → 日志里出现 ChromeLauncher 复用，而不是 Moli startup command
./b4w.ps1 swarm query --sql "@.b4scratch/q-bestsellers.sql" --seed-file ".b4scratch/seeds-bestsellers.txt"
```

### 根因（代码可见部分）

- CLI：`swarm create` 的 `CommandDef` 没有 `channel` 选项；`build_swarm_create_capabilities()`（`cli/browser4-cli/src/main.rs`）只组装 `profileMode` / `maxOpenTabs` / `maxBrowserContexts` / `displayMode` / `profileSession` / `profilePath`。
- 后端：`PulsarSessionManager.ensureSwarmSession(capabilities)` 会把能力交给 `PulsarSettings.parse`，但 swarm 的抓取走**隐私上下文池**：
  - `MultiPrivacyContextManager.createUnmanagedContext()` → `BrowserPrivacyContext(proxyPoolManager, driverPoolManager, coreMetrics, conf, profile)`（`browser4-core/browser4-protocol/.../emulator/context/MultiPrivacyContextManager.kt:178`）
  - `BrowserPrivacyContext` 内 `WebDriverContext(browserId, driverPoolManager, conf)`（`BrowserPrivacyContext.kt:62`）
  - `WebDriverPoolManager.createUnmanagedDriverPool(browserId)` → `LoadingWebDriverPool(browserId, browserManager, immutableConfig)`（`WebDriverPoolManager.kt:283`）
  
  这条链上拿到的是**服务端 `ImmutableConfig`**，会话能力里的 `channel` 从未参与决策；`DefaultBrowserFactory.launch()`（唯一读 `browser.channel` 的地方）也不在这条路径上。

### 现有绕过（本次实测有效）

把 channel 放到服务端，池才会拉 moli：

```powershell
$env:BROWSER4_SERVER_OPTS='-Dbrowser.channel=moli'
# 重启后端后：
22:27:16.767 Moli startup command: ...\moli.EXE serve --host 127.0.0.1 --port 36550 --layout --block-private-networks
22:27:16.932 'moli' ready on 127.0.0.1:36550 (pid=57968)
```

### 建议修复

1. `swarm create` 增加 `--channel`，写进 `capabilities.channel`（与 `open` 对齐）。
2. `ensureSwarmSession` 把 channel 一路带到池：要么池按会话创建（`WebDriverContext` 使用会话 settings），要么在池创建前校验"会话 channel ≡ 池 channel"。
3. **不允许静默退化**：会话要求 `moli` 却拿到 Chrome 时，`swarm create` 或首个任务必须失败并给出修复指引（与 `attach` 的 `channelMismatch` 同一契约精神）。
4. 文档：`skills/browser4-cli/references/swarm.md` 目前完全没有 channel 一节，需补"swarm 的 channel 是服务级的"或修复后的新语义。

### 验收

- `swarm create --channel moli` 后，`GET /api/system/status` 的 browsers/drivers 显示 moli 身份；任务启动日志出现 `Launching non-Chromium browser 'moli'`。
- 未知 channel（如 `--channel nope`）报错并列出已知别名。
- 回归：默认（无 channel）行为仍是 Chrome。

---

## 3. I2 — CDP 事件严格反序列化：moli 缺 `initialPriority` 时每个请求抛一次 NPE

### 现象

moli 一接手页面，日志立刻开始刷（本次会话共 **3282** 次）：

```
22:16:25.753 [-worker-12] WARN  a.p.p.c.p.t.EventDispatcher - Failed to handle event
com.fasterxml.jackson.databind.exc.ValueInstantiationException: Cannot construct instance of
  `ai.platon.cdt.kt.protocol.types.network.Request`, problem: Parameter specified as non-null is null:
  method ai.platon.cdt.kt.protocol.types.network.Request.<init>, parameter initialPriority
    at ai.platon.pulsar.chrome.protocol.transport.EventDispatcher.deserialize(EventDispatcher.kt:166)
    at ai.platon.pulsar.chrome.protocol.transport.EventDispatcher.handleEvent1(EventDispatcher.kt:317)
```

### 根因

- `Network.requestWillBeSent` 的 `request` 对象在 moli 里不带 `initialPriority`（Chromium 带）。
- `ai.platon.cdt:cdt-kotlin-client:4.8.0`（根 `pom.xml` 的 `cdt-kotlin-client.version`）把该字段生成为**非空 Kotlin 参数**，Jackson 严格模式下直接抛 `ValueInstantiationException`。
- `EventDispatcher.deserialize`（base `pulsar` 库，非本仓库源码）没有按事件降级：**每个**受影响事件都打一条 WARN + 完整栈，事件本身被丢弃。

### 影响

- 页面就绪判定依赖网络事件，事件丢失会让加载状态机晚判/误判（本次表现为配合 I3/I4 的任务卡住与重试）。
- 日志风暴：3282 条带栈 WARN，足以淹没真实故障。

### 建议修复

1. 上游 `cdt-kotlin-client`：把 CDP 中可选字段生成为可空（`initialPriority: String? = null`），或按 schema 的 `optional` 生成默认值。
2. 本仓库可先做的兜底：`EventDispatcher` 对 `ValueInstantiationException` **按事件类型限流告警**（首次 + 每分钟一次），其余静默丢弃，不让单个字段毁掉整条事件流。
3. 加一个引擎能力/事件容错剖面（moli/lightpanda 走 tolerant 解析），避免"每个新内核都要改 DTO"。

### 验收

- 单测：喂一个不含 `initialPriority` 的 `Network.requestWillBeSent` JSON，断言事件被处理或**有界**告警，不再产生每事件栈。
- 实测：moli 抓 1 个 Amazon 商品页，`pulsar.log` 中 `initialPriority` 出现次数为 0（或 ≤ 限流阈值）。

---

## 4. I3 — `close` / `swarm close` 不回收 moli 子进程

### 现象

```
$ ./b4w.ps1 swarm close
Swarm session closed. Browser terminated. 1 pending task(s) aborted ...

$ Get-Process moli
   Id StartTime            CPU
41708 2026/12/7 22:44:40 80.00
73608 2026/12/7 22:47:44 62.40
```

（`close` 默认会话同样如此；本次多次 close 后都有残留，最后一次实测 **2 个**，全部需要 `Stop-Process -Force` 手工清理；残留进程 CPU 60–105s，说明它们并不是挂起等死。）

### 根因（本仓库代码可见）

`DefaultBrowserFactory.launchNonChromium()`（`browser4-core/browser4-protocol/.../impl/DefaultBrowserFactory.kt:141-190`）：

```kotlin
val process: Process = ProcessBuilder(command)...start()
...
registerShutdownHook(process, resolver.id)          // 唯一的持有者
return launcher.connect(port, launcherOptions.settings)
```

- `registerShutdownHook()`（同文件 `:220-230`）只在 **JVM 退出**时 `destroyForcibly()`；
- 返回的 `Browser` 上没有 process 句柄，`Browser.close()` 走的是 CDP `Browser.close`/连接关闭，杀不到这个 OS 子进程；
- 因此长期运行的后端里，每次关闭非 Chromium 会话都泄漏一个进程，直到 JVM 退出。`NonChromiumBrowserSmokeTest` 只断言 `close()` 不抛异常、不验证进程消失；测试 JVM 退出时 shutdown hook 会兜底，所以这条泄漏在冒烟测试里看不到。

### 建议修复

1. 给非 Chromium 浏览器一个 `ProcessHandle`-aware 的 Browser/Launcher：`close()` 时 `destroy()` → `waitFor(3s)` → `destroyForcibly()`；shutdown hook 仅作兜底。
2. 复用现有的进程回收设施（`BrowserProcessReaper`）登记非 Chromium 子进程，让 `close all` / 会话回收统一生效。
3. 测试：`NonChromiumBrowserSmokeTest` 增加"close 后子进程消失"断言（`ProcessHandle.of(pid).isAlive == false`，或用一个可控的假二进制：`serve` 后 `Start-Sleep`），并让该断言在**不退出 JVM** 的前提下成立。

### 验收

- 起 swarm（moli）→ 抓 1 页 → `swarm close` → `Get-Process moli` 为空（±2s）。
- 单测覆盖：`DefaultBrowserFactory` 非 Chromium 分支的 launch→close 生命周期。

---

## 5. I4 — 并发标签下 moli 返回 0 字节页（retry 风暴）

### 现象

同一批 80 个商品页，`max-browser-contexts=2`、`max-open-tabs=6`（12 个并行槽）提交后，**没有一页成功**，全部走同一条路径：

```
22:37:27.112 Task - 36. got 200 0 in 10.123s ... https://www.amazon.com/dp/B0CZPGX972 -expireAt 1970-01-01T00:00:00Z -expires PT0S -ignoreFailure
22:37:27.121 Task - 36. Trying 1th 38s later | ... got 1601 0 ... Retry(1601) rs: parse failed, rsp: CRAWL
22:29:31.751 RobustRPC - Oop, a bit slip-up executing action: [evaluate], retrying 1/2 time ... | No response | Runtime.evaluate | #3, (PT30S)
```

计数（同一份 `pulsar.log`）：`got 200 0 in` **49** 次、`Retry(1601) rs: parse failed` **51** 次、`No response | Runtime.evaluate` **11** 次。

对照实验（同一 URL、同一 moli 二进制）：`max-open-tabs=1` 时单页 37–40s **成功**（`pageContentBytes ≈ 1.5 MB`）；`max-open-tabs=4~6` 时成功 50 条榜单页、但商品页开始出现 0 字节。说明瓶颈在 **moli 的并发渲染**，不在 URL 或选择器。

### 建议

1. 非 Chromium 引擎的默认并发收敛（例如 `maxOpenTabs=1`、`maxBrowserContexts=1`），或按引擎能力声明 `maxConcurrentPages`。
2. 0 字节页 + `Resource` 解析失败时给**类型化错误**（`EngineBusy` / `EmptyResponse`），不要退化成 10s 超时 + 反复 `Retry(1601)`；`-ignoreFailure` 下更要如此，否则任务只是静默失败。
3. swarm 的 stale timeout（默认 120s）目前会把这类任务直接判失败——建议把"引擎侧空页"与"页面真的不可达"区分开。
4. 向上游确认 moli 的并发模型（本次未验证是否与其 `--layout` 渲染器单线程有关；可试 `engine.start-command` 去掉 `--layout` 做 A/B）。

---

## 6. I5 — 附带观察（未定性）

| 观察 | 说明 |
|---|---|
| profile 目录名 | 非 Chromium 会话/池仍使用 `app-data/browser/chrome/default/...`；moli 不读 Chrome profile，目录名会误导排查 |
| `swarm status <batchId>` | 先打一条 `WARN a.p.p.s.s.SwarmService - Swarm task not found: <batchId>`，随后才输出 batch 报告（`swarm status 0186...` 时实测），属噪音 |
| 榜单 page 2 只渲染 30 条 | moli 下 page 1 能滚出 50 条，page 2 多次尝试都停在 30 条（#51–#80），`-scrollCount 45` 还会触发 120s 超时；裸 HTTP 抓到的 page 2 HTML 同样只有 30 个 `data-asin`，**更像 Amazon 侧差异**，建议作为渲染对比样本留存 |

---

## 7. 影响

- 文档承诺（`docs/browser-kernel-support.md` §二/§九、`skills/browser4-cli/references/swarm.md`）里 swarm 是通用并行采集面，但对非 Chromium 内核实际不可用，且失败方式不诚实：
  - 选不中（I1，静默 Chrome）；
  - 选中也跑不稳（I2/I4）；
  - 退出不干净（I3）。
- 本次只能交出 **80 条**榜单数据（`#1–#80`）+ 2 个详情页样本；100 页商品详情在 moli 上需要串行约 53–67 分钟（40s/页），高并发则全线 0 字节。

---

## 8. 建议修复顺序

| 顺序 | 内容 | 理由 |
|---|---|---|
| P0 | I3 进程回收 | 长驻后端每次采集都泄漏进程，风险随使用时长累积 |
| P0 | I1 channel 贯通 + 不静默退化 | 让"swarm 用 moli"这件事第一次成为可能 |
| P1 | I2 事件容错 + 告警限流 | 3282 条栈 WARN 抹掉了 I3/I4 的证据可见性 |
| P1 | I4 并发保护 + 类型化错误 | 把"静默 0 字节"变成可诊断的失败 |
| P2 | I5 清理项（目录名/日志/文档） | 降低后续排查成本 |

测试落点：`NonChromiumBrowserSmokeTest` 扩为"launch + 1 页 + close 后进程消失"；`browser4-boot` 的 `PluginResolverDiscoveryTest` 旁补一条 channel 贯通用例；`MCPToolController` 的 swarm 参数校验表补 `channel`。

---

## 9. 关联

- 代码：
  - `browser4-core/browser4-protocol/src/main/kotlin/ai/platon/pulsar/protocol/browser/impl/DefaultBrowserFactory.kt:141-230`（非 Chromium 启动 + shutdown hook）
  - `browser4-core/browser4-protocol/src/main/kotlin/ai/platon/pulsar/protocol/browser/emulator/context/MultiPrivacyContextManager.kt:178`、`BrowserPrivacyContext.kt:40,62`、`driver/WebDriverPoolManager.kt:283`
  - `browser4-rest/src/main/kotlin/ai/platon/pulsar/rest/session/PulsarSessionManager.kt:233-264`（`ensureSwarmSession`）
  - `cli/browser4-cli/src/commands.rs`（`swarm-create`）、`cli/browser4-cli/src/main.rs`（`build_swarm_create_capabilities`）
  - `browser4-plugins/browser4-browser-moli/src/main/kotlin/.../MoliBinaryResolver.kt`
- 依赖：`ai.platon.cdt:cdt-kotlin-client:4.8.0`（`initialPriority` 严格非空）
- 文档：`docs/browser-kernel-support.md` §九（仅 launch+close 冒烟）、`skills/browser4-cli/references/swarm.md`、`bin/install-non-chromium-browsers.ps1`
- 本次实测资产：`.b4scratch/`（`q-bestsellers.sql`、`q-product.sql`、`seeds-products.txt`、`amazon-headphones-bestsellers-2026-12-07.{csv,json}`、`amazon-headphones-details-2026-12-07.json`）
