# 复盘修复：一次 90 分钟的采集→简报→发帖任务

**输入**：`RUN_ANALYSIS.md`（2026-12-03 16:17→17:32 的 agent run，交付完整但耗时 ≈90 min，预期 12–18 min）。
**结论**：耗时不在页面本身，而在四个可修复的产品缺口 —— 发帖编辑器写不进去、长任务轮询翻倍、同名浏览器被逼出新会话、批量采集的原语没被选中。

本文记录每个缺口的**机制级根因**、改动与验证，不是“再写一遍提示词”。

---

## TL;DR（中文）

| 根因（RUN_ANALYSIS 编号） | 实测占比 | 代码级根因 | 修复 |
|---|---|---|---|
| R1 发布进两个 SPA 编辑器 | 38 min / 50% | `fill` 直接赋值 `el.value`，被 React 的 value tracker 吞掉，**DOM 有值、框架状态为空**；`fill --verify` 选项从未透传；contenteditable 用 `textContent` 替换会毁掉 Draft.js/ProseMirror 内部模型 | `fillValueJs` 改走原型链 setter（input/textarea）与一次 `execCommand('insertText')`（contenteditable），回读校验；`--verify` 全链路打通 |
| R3 逐页 eval / 逐页 Python 子进程 | 155 evals，0 crawl | `b4.run` 工具描述仍在建议“写 Python driver 逐页调 CLI” | 描述与系统提示词改为“多页 → 一次 `crawl`/`swarm`”，并禁止逐页 driver |
| R5 10s 长任务跳转 | 121 次 “still running”，52 个 job 轮询 | `b4.run` 的 job yield 硬编码 10s；`b4.wait` 默认 60s | yield 30s；`b4.wait` 默认 120s |
| R2 会话/身份混乱 | 8 会话 / 3 浏览器 | 未命名 attach 被拒时提示只给 `-s <name>` 占位名，模型于是自造 `ego2` | attach 发现同 CDP 端口已有命名会话时，**拒绝并点名**（给出可直接复制的 `-s <name> attach --cdp …`）；discover 新增 SESSION 列 |
| R4 迭代切割后的重建 | 46 次重读 ≈ 13% 调用 | 溢出续接只给“改了哪些文件”，`progress.txt` 只被点名、不内联 | 续接里内联 `progress.txt` 尾部（12 行 / 800 字符） |

未在本次改动的部分见 §6。

---

## 1. R1 — `fill` 在框架编辑器上是「静默假成功」

### 1.1 机制

`Browser4WebDriver.fillSafe` → `fillValueJs`，旧实现：

```js
if (el.isContentEditable) { el.textContent = val; }
else { el.value = val; }
el.dispatchEvent(new Event('input', { bubbles: true }));
```

- **React 受控输入**：ReactDOM 在 **元素实例** 上重定义 `value`（`inputValueTracking`）。
  `el.value = val` 走的是这个被 patch 的 setter，tracker 当前值同步变成 `val`；随后的
  `input` 事件里 React 比较 `node.value === tracker.getValue()`，判定“没变”，`onChange`
  不触发 → 按钮保持 disabled / 提交内容为空。DOM 读回有值，所以旧 `fill` 看起来成功。
  这正是 2026-12-03 那次 run 在微博 compose 里手写
  `Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(...)`
  的原因（round-6.log #22）。
- **contenteditable（X 的 Draft.js）**：`textContent` 替换绕过编辑器事务，Draft.js 的内部
  model 不更新；run 里同样只能手写 `execCommand('insertText')`。
- **`fill --verify` 是空选项**：`commands.rs` 的 `fill` 声明了 `--verify`，但 `tool_params_fn`
  从未把 `verify` 放进 tool 参数，executor 的 `fill` 分支也不接受它 —— 选项存在、退出码 0、
  什么都没校验。

### 1.2 修复

- `browser4-core/browser4-browser/.../Browser4WebDriverScripts.kt`
  - input/textarea：用 `Object.getOwnPropertyDescriptor(<Proto>,'value').set.call(el, val)`
    绕过实例 patch（等价于真实粘贴）；number/range 保留 `valueAsNumber`；
  - contenteditable：`selectNodeContents` + 一次 `execCommand('insertText')`，失败才退回
    `textContent`；
  - 写入后回读 `{ok, kind, text, maxLength}` 返回给 Kotlin。
- `Browser4WebDriverParsers.kt`：新增 `fillVerificationError()`：
  - 非空文本写完后元素仍为空 → **无条件失败**（静默 no-op 不再被当成成功）；
  - `verify=true` 时再比较全文（NBSP/CRLF 归一化、尾随空白忽略）。
- `Browser4WebDriver.fillSafe(selector, text, verify = false)`：回读校验；页面拒绝写入时带原因抛错。
- `BrowserTabToolExecutor` 的 `fill` 分支接受并透传 `verify`；非 Browser4WebDriver 的 fallback
  在驱动返回回读时执行同一套校验。
- `cli/browser4-cli/src/commands.rs`：`fill --verify` 真正进入 tool 参数；描述说明
  “替换内容、支持 React/rich-text、写入会被回读”。

### 1.3 测试

- `Browser4WebDriverTest`：原型 setter、contenteditable 事务、回读字段、空写失败、verify 比较、尾随空白。
- `BrowserTabToolExecutorTest`：fallback 路径的“写入被丢弃”和 `verify` 不匹配。
- `cli/browser4-cli/src/commands.rs`：`--verify` 透传（有/无两种情况）。
- fixture `mcp-tool-controller-interactive-fixture.html`：新增 React 式 value tracker 的
  `#controlled-input` / `#controlled-textarea` 与 `#contenteditable-target`；
  CLI e2e `test_interaction_commands` 断言框架状态收到文本、`fill --verify` 成功、
  contenteditable 内容被替换而不是追加。

> 这条同时解释了为什么旧 run 会去写 5 个 probe 脚本探测编辑器 DOM：工具本身不报错，
> 模型只能假设选择器错了。

---

## 2. R2 — 一个浏览器，多个名字

### 2.1 机制

未命名 attach 在槽位被占用时拒绝，提示是 `browser4-cli -s <name> attach --cdp <port>`
—— **占位名**。run 里的模型把它理解成“随便起个名”，于是同一台 Chrome 上出现了
`ego` 与 `ego2`；8 个会话 / 2 个 CDP 端口 + 1 个扩展，名字与标签页内容全部错位
（`amazon` 停在微博、`ego` 停在电视榜），接下来 12 次走错 URL、3 次
`TARGET_NOT_FOUND`、2 次 `ENDPOINT_NO_PAGE_TARGETS` 都在为这件事付账。

### 2.2 修复

- `cli/browser4-cli/src/state.rs`：新增 `named_sessions()`（读主目录 + 两个 fallback 目录，
  按 `last_accessed_at` 新→旧）。
- `main.rs`：
  - `named_sessions_on_endpoint()` / `normalize_endpoint_for_match()`（大小写、尾斜杠、
    `127.0.0.1`↔`localhost`）；
  - `already_attached_hint()`：点名每个已绑定会话 + **可直接复制**的
    `browser4-cli -s ego attach --cdp http://localhost:9222`；
  - 未命名 CDP attach：若未命名槽位已指向该会话 → 用该名字重新 attach（丢标签页后的恢复路径）；
    若该浏览器已有其它命名会话 → 拒绝并点名；否则保持原逻辑（未命名槽位守卫、陈旧会话自动清理）；
    `ensure_unnamed_slot_free()` 抽成一处，扩展/仅 endpoint 传输仍走早期检查。
  - `discover`：CDP 表格新增 **SESSION** 列（该端口已绑定的 CLI 会话），P7 建议里补
    “already attached as …” 提示。
- 文档：`skills/browser4-cli/references/attach.md`（One browser, one name + discover 示例）、
  `SKILL.md`（§0 说明 SESSION 列与复用规则）。

### 2.3 测试

`state::tests::test_named_sessions_lists_the_sessions_bound_to_each_endpoint`、
`endpoint_matching_tolerates_slash_case_and_localhost_spelling`、
`already_attached_hint_names_every_session_and_one_exact_command`、
`already_attached_hint_names_a_placeholder_when_nothing_is_bound`、
`discover_reuse_note_names_the_sessions_bound_to_a_port`、
`cdp_attach_plan_reuses_the_session_the_unnamed_slot_drives`。

其中 `CdpAttachPlan` 把 handler 的三条分支（`Unnamed` / `Reuse(name)` / `Refuse`）
抽成纯函数，所以“未命名槽位指向同一会话 → 按名字重挂”“别的浏览器占着槽位 → 点名拒绝”
这两条行为不需要真实 CDP 浏览器即可回归；handler 只剩“先 plan、再执行”的 10 行装配。

**真 CLI 复验（2026-12-03 21:31，隔离的 `BROWSER4_CLI_STATE_DIR` + 假后端 + 无浏览器）**：

| 场景 | 结果 |
|---|---|
| A. 命名会话 `b4check` 已绑定 `http://localhost:9333`，再执行未命名 `attach --cdp` | **exit 1**，输出 `This browser is already attached: …` / `Session(s): 'b4check' (s-b4check)` / 可复制的 `browser4-cli -s b4check attach --cdp http://localhost:9333` |
| B. 未命名槽位已指向该会话 | **exit 0**，先打印 `Reusing existing session 'b4check' for … (the unnamed slot already drives it).` 再按该名字 attach |
| C. `-s b4check attach --cdp` 显式重挂 | **exit 0**，`Session opened: b4check` |
| D. 空状态（无绑定）未命名 attach | **exit 0**，走原来的未命名路径 |

复验使用假后端（`/actuator/health` 返回 UP、`/mcp/tools` 含 `open_session`/`browser_navigate` 即可），
未接触真实用户会话；结束后已清理假后端进程与临时状态目录。

---

## 3. R3 — 批量采集：把便宜原语放进模型必读的文本

旧 `b4.run` 描述写的是：

> For multi-step workflows spanning many pages (e.g. scrape 20 product detail pages),
> prefer writing a short Python driver script in `.b4scratch/` that calls browser4-cli
> via subprocess, rather than 20 separate `b4.run` invocations.

这条建议本身就是 run 里 164s/211s/231s 三个 `coding.shell` 调用的来源，并且与
`bulk-collection.md` 的“一次 crawl”相反。改为：

- 一次 `crawl --seed-file urls.txt -d 0 --sql @q.sql --format csv -o rows.csv --refresh`
  （或 `swarm`），说明引擎会并行加载、直接出行；
- 明确禁止“逐页 eval”与“逐页 subprocess 的 Python driver”。

系统提示词（`CliAgentPrompt.browsingRole`）新增分阶段纪律：SESSION / COLLECT / PUBLISH /
VERIFY，其中 PUBLISH 写明 `snapshot -v 0` → `fill` → `click` → **立刻读回 URL（permalink
才是完成信号）**，并明确“不要用 eval 重实现框架编辑器状态”。

测试：`CliAgentPromptTest.browsingRoleNamesTheCheapPrimitivePerPhase`。

---

## 4. R5 — 长任务轮询

- `B4CliToolExecutor` 的 `jobYieldMs` 10_000 → 30_000：10–30s 的命令直接返回结果，不再
  变成 “still running after 10s” + 一次 `b4.wait`。
- `b4.wait` 默认 `timeoutSeconds` 60 → 120：多数单页驱动/导航在 120s 内结束，少一次往返。
- 工具描述同步（`~30s`），并保留 `b4.status`/`b4.kill` 的语义。

> 说明：这不会让 3 分钟的 `crawl` 变成一个调用，但会把 run 里 52 个 job / 121 次
> “still running” 中 10–30s 的那部分（占多数）消掉。

---

## 4.5 R4 — 切割后不再“重新学习上下文”

run 被 40 调用上限切了 8 次，每次续接只拿到：
- 本轮执行过的工具摘要（最新 6 条结果，≤2K 字符），
- `coding.changeSummary()`（**文件名**列表，不是内容），
- 以及一句“去读 `.b4scratch/round-N.log` / `progress.txt`”。

模型于是每切一次就花若干调用重新读日志、重述计划（实测 46 次 read/list/grep + 5 次 help）。

修复：`RobustBrowserAgent.progressDigest()` 在文件名列表之后**内联已采集项**
（`.b4scratch/progress.txt` 尾部 12 行 / 800 字符，`progressFileDigest()`），
续接提示里直接给出“已经采到哪”。文件仍是完整列表的 source of truth。

测试：`OverflowProgressTest` 新增 3 条（尾部包含、旧行被截掉、空文件/超长行边界）。

---

## 5. 验证

| 范围 | 命令 | 结果 |
|---|---|---|
| Kotlin 编译 | `mvnw -DskipTests -pl browser4-core/browser4-browser,browser4-agentic -am test-compile` | BUILD SUCCESS |
| driver 单测 | `mvnw ... -Dtest=Browser4WebDriverTest` | 104 tests, 0 failures |
| agentic 单测 | `mvnw ... -Dtest=BrowserTabToolExecutorTest,CliAgentPromptTest,OverflowProgressTest` | 82 + 20 + 6 tests, 0 failures |
| **真实 Chrome** | `mvnw -pl browser4-core/browser4-browser -am test -Dtest=Browser4WebDriverFillE2ETest -Dsurefire.excludedGroups=NoSuchTag` | **4 tests, 0 failures**（React tracker 状态、contenteditable 替换、写丢失败、重写时 `--verify` 失败） |
| **CLI e2e（真后端+浏览器）** | 重建 runtime bundle 后 `cargo test --test e2e -- --scenario=test_e2e_interaction_commands` | **1 scenario passed（≈50s）**；新增断言全部通过：`fill #controlled-input`（框架状态可见）、`fill ... --verify` 成功、`fill #contenteditable-target`（一次事务替换）、`fill #drop-target` **必须失败**、`fill #rewriting --verify` **必须失败**、同样的写入不带 `--verify` 被接受 |
| CLI 全量单测 | `cargo test --bin browser4-cli` | **2459 passed, 0 failed, 4 ignored**（在并行会话的 batch deprecation 已入树的状态下重跑） |
| e2e harness 编译 | `cargo test --test e2e --no-run` | 通过 |
| 文档一致性（C3） | 审计 `docs/cli-reference.md` / `docs/cli-reference.zh.md` / `cli/browser4-cli/README.md` 的 fill/attach 行 | 已更新：fill 说明“替换 + React/contenteditable + 回读”；attach 说明“一个浏览器一个名字”；无残留旧说法 |

真实浏览器测试 `Browser4WebDriverFillE2ETest` 与 CLI e2e 是本次最关键的两条证据：它们启动临时 Chrome /
从源码构建的后端，用与 ReactDOM 相同方式安装 value tracker，然后断言框架状态
（`window.__fixture.controlledInputValue`）收到文本 —— 旧实现下这里恒为空，这解释了为什么同一次 run 里
手写的 `Object.getOwnPropertyDescriptor(...).set.call(...)` 才能发帖。

未用真实微博/X 账号复测（不可自动化）。

---

## 6. 本次未做（按 RUN_ANALYSIS 的剩余项）

1. **发布 permalink 的一等公民**：`fill`/`click` 之后读 URL 目前靠提示词纪律；`wait --url <glob>`
   与 `eval "location.href"` 已能组合出该动作，若要硬保证需要一个“提交后等 URL 变化并返回”的
   复合命令（新命令，涉及各站点语义，另立 issue）。
2. **`type` 的替换语义**：`type <text> <ref>` 仍是追加；本次只保证 `fill` 替换。run 里
   “typing then re-typing wiped the draft to len:1” 属于 `type` 的预期行为，提示词已导流到 `fill`。
3. **`ENDPOINT_NO_PAGE_TARGETS` 的自动重绑定**：现在的恢复路径是显式
   `-s <name> attach --cdp <endpoint>`；自动重连涉及后端 session 生命周期，未在本次改动。

---

## 7. 交接：并行会话下的提交拆分

本次改动落地时，同一 checkout（`D:\workspace\Browser4\Browser4-4.17`）还有另一个会话在改
`batch` 命令（`b4.batch` 移除、`batch` CLI 命令 deprecate、`B4CliBatchTest` → `B4CliStdinBatchTest`）。
两套改动**不重叠于语义**，但落在同一批文件里，提交前必须按下面处理。

### 7.1 本 workset 的文件

新增：
- `browser4-core/browser4-browser/src/test/kotlin/ai/platon/pulsar/chrome/Browser4WebDriverFillE2ETest.kt`
- `docs-dev/copilot/20261203-agent-run-slowdown-fix.md`（本文）

修改（只属于本 workset）：
- `browser4-core/browser4-browser/src/main/kotlin/ai/platon/pulsar/chrome/Browser4WebDriver.kt`
- `browser4-core/browser4-browser/src/main/kotlin/ai/platon/pulsar/chrome/Browser4WebDriverParsers.kt`
- `browser4-core/browser4-browser/src/main/kotlin/ai/platon/pulsar/chrome/Browser4WebDriverScripts.kt`
- `browser4-core/browser4-browser/src/test/kotlin/ai/platon/pulsar/chrome/Browser4WebDriverTest.kt`
- `browser4-agentic/src/main/kotlin/ai/platon/pulsar/agentic/agents/CliAgentPrompt.kt`
- `browser4-agentic/src/main/kotlin/ai/platon/pulsar/agentic/agents/RobustBrowserAgent.kt`
- `browser4-agentic/src/main/kotlin/ai/platon/pulsar/agentic/tools/builtin/BrowserTabToolExecutor.kt`
- `browser4-agentic/src/test/kotlin/ai/platon/pulsar/agentic/agents/CliAgentPromptTest.kt`
- `browser4-agentic/src/test/kotlin/ai/platon/pulsar/agentic/agents/OverflowProgressTest.kt`
- `browser4-agentic/src/test/kotlin/ai/platon/pulsar/agentic/tools/builtin/BrowserTabToolExecutorTest.kt`
- `browser4-tests/pulsar-tests-common/src/main/resources/static/b4/mcp-tool-controller-interactive-fixture.html`
- `cli/browser4-cli/src/state.rs`
- `cli/browser4-cli/src/help.rs`
- `cli/browser4-cli/src/tips.rs`
- `cli/browser4-cli/tests/e2e/scenarios/browser.rs`
- `skills/browser4-cli/references/attach.md`
- `skills/browser4-cli/references/quick-patterns.md`

### 7.2 共享文件（两套改动都在里面）

- `cli/browser4-cli/src/main.rs` — 本 workset：attach 复用/点名、discover SESSION 列、测试；另一会话：`batch` deprecation notice。
- `cli/browser4-cli/src/commands.rs` — 本 workset：`fill --verify` 透传 + 描述；另一会话：`DEPRECATED_COMMANDS`/`batch` 描述。
- `browser4-agentic/.../B4CliToolExecutor.kt` — 本 workset：yield 30s、`b4.wait` 120s、BULK/PUBLISH 描述；另一会话：移除 `b4.batch` 工具。
- `skills/browser4-cli/SKILL.md` — 本 workset：会话复用/SESSION 列说明；另一会话：删掉 `batch` 行。
- `docs/cli-reference.md` / `docs/cli-reference.zh.md` / `cli/browser4-cli/README.md` — 本 workset：fill/attach 行；
  另一会话：`batch` deprecation 段落（同文件不同行）。

**不要**把整个文件的 diff 直接 `git apply` 到对方收工后的树上（会重复/回退对方的 hunk）。
做法：等对方提交后，按上面的 hunk 重新落一次（每处都在 5–30 行内，我有备份）。

### 7.3 备份与门禁

- 备份：`%TEMP%\b4-90min-fix-20261203\`（`workset.tracked.patch`、`new-files/`、`FILES-tracked.txt`）。
- 合并树上的门禁（最近一次结果）：
  - `cargo test --bin browser4-cli` → 2459 passed / 0 failed（2026-12-03 21:47）
  - `mvn ... -Dtest=Browser4WebDriverTest,BrowserTabToolExecutorTest,CliAgentPromptTest,OverflowProgressTest` → 全过
  - `mvn ... -Dtest=Browser4WebDriverFillE2ETest -Dsurefire.excludedGroups=NoSuchTag` → 4 passed（真实 Chrome）
  - `cargo test --test e2e -- --scenario=test_e2e_interaction_commands` → 1 scenario passed
  - 真 CLI attach 复用四场景（A–D，隔离 state + 假后端）→ 见 §2.3

