# moli 通道测试适用性评估

- 日期：2026-12-10
- 代码：`4.17.x`（`4.17.6-SNAPSHOT`）
- 通道：moli 1.1.28（非 Chromium 内核，CDP 接入）
- 关联材料：`docs-dev/copilot/moli-crawl-swarm-test-report-2026-12-10.md`（moli 实测报告）

> 目的：盘点系统中现有的浏览器测试资产，判断哪些可以用 moli 作为后端浏览器执行，给出分档清单、运行前提和推荐回归集。本文只做适用性判断，不改变任何测试代码。

---

## 1. 判定依据：moli 的能力边界

以下边界决定了测试能否在 moli 上成立，均来自代码声明或实测结论。

| 能力项 | moli 行为 | 依据 |
|---|---|---|
| 内核类型 | 非 Chromium（Rust 自研，原生 CDP） | `MoliBinaryResolver.isChromiumBased = false` |
| 并发页面数 | **上限 1**，swarm/会话被钳制为 `maxOpenTabs=1 / maxBrowserContexts=1` | `MoliBinaryResolver.maxConcurrentPages = 1`；`PulsarSessionManager.engineMaxConcurrentPages()` |
| 窗口模式 | 始终 headless（`moli serve --layout`），无可见窗口 | `buildCdpStartCommand()` |
| 扩展支持 | 无 Chromium 扩展能力 | 非 Chromium 架构 |
| 私网访问 | 默认追加 `--block-private-networks`，**屏蔽 127.0.0.1/localhost** | `buildCdpStartCommand()` |
| 资源加载 | 默认不加载图片/字体/音视频，需 `--resource` | `MoliBinaryResolver` 可选参数 |
| Profile | 无 Chromium `user-data-dir` / Preferences 概念 | 启动路径为 ProcessBuilder |
| CDP 覆盖 | 自研实现，`Network.requestWillBeSent` 缺 `initialPriority`/`referrerPolicy`，已由 compat 层补齐 | `MoliCdpEventPatch`；M-4 修复记录 |
| 单页成本 | 本地 MockSite 约 5–19s/页，串行 | 实测报告 §3 |

已实测通过的边界（moli 1.1.28）：`open`/`eval`、`crawl -d 0/1/2` + X-SQL + CSV、swarm 串行批次、404/空提取失败语义、后台 crawl、跨 scheme 重定向、iframe 抓取、JS 水合页面。

---

## 2. 测试资产盘点

### 2.1 JUnit 测试

- 真正的浏览器 E2E / 集成测试集中在 `browser4-tests/browser4-rest-tests/src/test/kotlin/ai/platon/pulsar/rest/api/controller/`
- 跨模块 E2E：`browser4-tests/browser4-e2e-tests/`（`AgentE2ETest`、`SkillInstallE2ETest`，均 `ManualOnly` + 需 LLM）
- 测试基础设施自检：`browser4-tests/pulsar-tests-common/src/test/kotlin/ai/platon/pulsar/test/self/`
- moli 适配层单测：`browser4-plugins/browser4-browser-moli/src/test/`

测试标签体系：`IntegrationTest` / `E2ETest` / `Heavy` / `RequiresBrowser` / `Slow` / `ManualOnly` / `RequiresAI` / `TestInfraCheck`。CI 门禁与 nightly 对标签有不同包含/排除策略。

### 2.2 real-world 场景

`browser4-tests/real-world-scenarios/tasks/` 下 50 个 markdown 场景，由 LLM agent 通过 browser4-cli 执行：

- `mock-site/`：19 个，依赖本地 MockSite（`localhost:18080`）
- `real-world/generic/`：10 个，通用浏览器任务
- `real-world/browser4/`：21 个，Browser4 特性（X-SQL、crawl、agent、attach、扩展、插件）

> 注意：场景是自然语言 prompt 交给 agent，**agent 不会自动选择 moli**。要跑 moli 必须在任务文案或 agent 指令中显式要求 `--channel moli`。

### 2.3 生产脚本

`browser4-tests/tests-production/*.ps1` 主要验证 CLI 路由、安装、帮助等与浏览器引擎无关的行为，少量页面访问脚本默认走 Chrome，不纳入本次评估。

---

## 3. 分档评估

### A 档：直接可用（已有 moli 实测证据或明确无冲突）

| 测试 | 驱动能力 | 说明 |
|---|---|---|
| `NonChromiumBrowserSmokeTest` | 启动/关闭/进程回收 | 含 moli 专属用例；找不到二进制自动绿色跳过；已纳入 `weekly-non-chromium-smoke.yml` |
| `CrawlXSqlE2ETest` | crawl d0 + X-SQL | 实测 `crawl -d 0 --sql` 5/5 行通过 |
| `CommandXSqlTest` | 单页 X-SQL | 单页、无模型依赖 |
| `SwarmControllerE2ETest` | swarm 单 URL | 会被钳制为串行，结果正确 |
| `SwarmCrawlFixtureTest` | swarm `/generated/crawl/` | 串行可用 |
| `CrawlLinkDiscoveryTest` | 深度发现 | 实测 d1/d2 通过；需放宽超时 |
| `CrawlDeliveryRetryTest` | 投递重试 | 不依赖并行 |
| `CrawlFixtureMetadataTest` | 页面元数据 | 不依赖并行 |
| `CrawlInFlightProgressTest` | 进度采样 | **仅 `parallelTabs=1` 的用例**；`parallelTabs=2` 用例不可用 |

对应 real-world 场景：`crawl-advanced-extraction`、`crawl-link-options`、`crawl-sql-formats`、`x-sql-extraction-functions`、`javascript-evaluation`、`navigation-basics`、`hacker-news`、`plugin-markdown-conversion`、`plugin-pptx-generation`。

### B 档：需先做定点验证（能力未实测，可能可用）

| 测试 | 待验证点 |
|---|---|
| `HtmlSnapshotScenariosE2ETest` | `html_snapshot_*` 在 moli DOM 实现上的语义；多 tab 切换部分 |
| `StorageStateCookiePathE2ETest` | `Network.setCookies` 的 path 作用域是否生效 |
| `MCPToolControllerE2ETest` | screenshot（`--layout` 应可用）、upload（`DOM.setFileInputFiles` 未知）、batch |
| `CommandControllerE2ETest` | 页面访问主体可用；headed 相关断言不可用 |
| `InteractivePagesTest` | 鼠标/拖拽/焦点，`--layout` 坐标输入理论支持 |
| `AccessibilityAndDragDropTest` | 同上 |

对应 real-world 场景：`form-filling`、`advanced-mouse-interaction`、`element-assertions-and-focus`、`iframes-and-popups`、`storage-state-management`、`network-observability`、`snapshot-mastery`、`tab-management`、`bot-stealth-check`。

### C 档：明确不可用（硬依赖冲突）

| 测试 / 场景 | 冲突原因 |
|---|---|
| `CrawlParallelTabsTest` | 断言 `maxConcurrentFetches >= 2` 且服务器侧并发 ≥2；moli 恒为 1，必然失败 |
| `MassiveScrapeTaskTest` | 显式 `maxBrowserContexts(5).maxOpenTabs(8)`，且 `@Ignore` |
| `CaptureIgnoreDomFeaturesE2ETest` | 注释明确 "needs a real Chrome"，依赖 Chrome 专属 DOM feature 管线 |
| `AgentE2ETest` / `SkillInstallE2ETest` | `ManualOnly` + `RequiresAI`；技术上可跑但成本高、确定性差 |
| real-world `headed-window-visibility` | moli 无可见窗口 |
| real-world `extension-attach-single-connection` | moli 不支持 Chromium 扩展 |
| real-world `agent-run-session-hygiene` | 依赖扩展 attach 会话 |
| real-world `backend-browser-footprint` | Chrome 进程/footprint 专属 |
| real-world `amazon-cell-phone-60-pages` | 60 页并行采集 |
| real-world `swarm-parallel-scraping` | 并行 swarm |
| real-world `plugin-image-detection-download` | moli 默认不加载图片（需 `--resource`） |
| real-world `plugin-media-video-detection` | moli 默认不加载视频（需 `--resource`） |
| real-world `visual-screenshot-controls` 的 PDF 部分 | `Page.printToPDF` 未验证/大概率不支持 |
| real-world `console-errors-and-cdp` | raw CDP 透传，moli domain 覆盖有限 |
| real-world `device-and-network-emulation` | Emulation domain 覆盖不完整 |
| real-world `file-upload-and-download` | 下载事件与文件输入域未验证，高风险 |

### D 档：不启动浏览器、直接覆盖 moli 逻辑的单元测试（全部可跑）

| 测试 | 覆盖点 |
|---|---|
| `MoliCdpEventPatchTest` | Network 事件缺字段修复（6 用例） |
| `PayloadAdaptingTransportTest` | 入站帧修复、出站原样委托（4 用例） |
| `MoliServiceLoaderTest` | resolver 的 ServiceLoader 注册 |
| `NonChromiumBrowserTest` | 进程回收、CDP 关闭异常、幂等关闭 |
| `SwarmConcurrencyClampTest` | `maxConcurrentPages=1` 的并发钳制 |
| `ChannelAwareBrowserFetcherTest` | 会话级 `browser.channel` 路由 |
| `StreamingTaskLoopFetchSessionTest` | `swarm close` + `create --channel moli` 后的 fetch 会话重绑 |
| `BrowserBinaryResolverRegistryTest` | channel 别名、配置覆盖 |
| `SnapshotOriginGuardTest` | TabOriginMismatch 守卫（含重定向证据） |

---

## 4. 运行前提

### 4.1 必须设置

```powershell
# 关闭私网屏蔽，否则所有 localhost / 127.0.0.1 的 MockSite 测试不可达
$env:BROWSER4_SERVER_OPTS = '-Dmoli.block-private-networks=false'
```

### 4.2 通道切换

- **REST / JUnit 测试**：测试 server 继承服务端 `browser.channel`（当前 `application.properties` 未显式指定，默认走 Chrome）。跑 moli 需在测试 JVM 上覆盖为 `moli`。
- **real-world 场景**：agent 默认按 `discover` 推荐通道执行，必须在任务文案中明确写出 `--channel moli`。
- **swarm 类**：后端会把并发钳制为 1/1，CLI 已回显生效值（M-3 修复），参数无需按 6 传，但批次耗时按串行规划。

### 4.3 超时与资源

- 单页 5–19s，7 页深度 2 批次约 61s；大批次需按串行时间设置 `--timeout`。
- `CrawlTestBase` 的 10 分钟任务预算与 2 分钟 slack 在 moli 上可能不足，建议单独放宽。
- 测试前清理残留自动化 Chrome 进程，避免 profile 锁触发 M-2（Chrome 启动失败链）。

### 4.4 已知环境坑

- 机器上遗留的 `PULSAR_CHROME` 进程会锁住 profile，导致 Chrome 以 `exit code 21` 启动失败，并可能拖垮 moli 会话下的 crawl（M-2）。
- `kill-browsers.ps1` 当前生成为 0 字节，提示无效（M-5）。

---

## 5. 建议的最小 moli 回归集

优先固化以下 5 个用例，覆盖 moli 的核心价值路径，避免被 1 并发的串行耗时拖垮 CI：

1. `NonChromiumBrowserSmokeTest`（moli 专属启动/回收）
2. `CrawlXSqlE2ETest`（crawl + X-SQL）
3. `CommandXSqlTest`（单页 X-SQL）
4. `SwarmCrawlFixtureTest`（swarm 串行）
5. `CrawlLinkDiscoveryTest`（深度发现，d1）

real-world 侧可加：`crawl-link-options`、`crawl-sql-formats`、`x-sql-extraction-functions`。

---

## 6. 待验证实验清单

按优先级排列，验证后回填本表与实测报告：

| 优先级 | 实验 | 判定标准 |
|---|---|---|
| 高 | `html_snapshot_*` 在 moli 下的输出 | snapshot 非空、query 选择器命中 |
| 高 | `Network.setCookies` 的 path 作用域 | `/ec/dp` 下可见、同源其他路径不可见 |
| 高 | `browser_take_screenshot` | 返回长度 > 100 的截图载荷 |
| 中 | upload（`DOM.setFileInputFiles`） | `uploadName/uploadCount` 正确 |
| 中 | 多 tab 顺序切换（非并发） | `tab-new` / `tab-switch` 后 capture 指向新 tab |
| 中 | iframe + popup | frame 作用域与 window target 正确 |
| 低 | raw CDP 透传 | `cdp` 调用的 domain 覆盖范围 |
| 低 | Emulation / 设备模拟 | 视口、UA、geo 生效 |

---

## 7. 结论

1. moli 可直接承接**采集类核心路径**：页面加载、JS 执行、X-SQL 提取、crawl 深度 0–2、串行 swarm、后台任务。
2. **并行、headed、扩展、图片/视频资源、raw CDP、Emulation** 六类能力是当前硬边界，相关测试不应迁到 moli。
3. 第二档的截图、cookie、HTML snapshot、upload 是投入产出比最高的验证项，验证通过后可显著扩大 moli 的可用测试面。
4. 建议以最小回归集接入，而不是全量参数化；moli 的串行成本决定了它适合作为 nightly/定点验证通道，不适合作为主 CI 门禁。
