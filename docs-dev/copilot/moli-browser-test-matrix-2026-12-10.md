# moli 通道测试适用性评估

- 日期：2026-12-10
- 代码：`4.17.x`（`4.17.6-SNAPSHOT`）
- 通道：moli 1.1.28（非 Chromium 内核，CDP 接入）
- 关联材料：`docs-dev/copilot/moli-crawl-swarm-test-report-2026-12-10.md`（moli 实测报告）

> 目的：盘点系统中现有的浏览器测试资产，判断哪些可以用 moli 作为后端浏览器执行，给出分档清单、运行前提和推荐回归集。2026-12-10 已按 §5 接入最小回归集并回填实测结果（§6）。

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
| `NonChromiumBrowserSmokeTest` | 启动/关闭/进程回收 | ✅ 实测 5/5 通过（moli/lightpanda/obscura 均已安装）；测试位于 moli 插件模块，三个 resolver jar 都在测试类路径上（原在 `browser4-protocol` 时全 skip，见 §6.2） |
| `CrawlXSqlE2ETest` | crawl d0 + X-SQL | ✅ 实测 2/2 通过（moli 1.1.28） |
| `CommandXSqlTest` | 单页 X-SQL | ✅ 实测 2/2 通过 |
| `CrawlLinkDiscoveryTest` | 深度发现 | ✅ 实测 3/3 通过（d1、d2，7 页，峰值并发 1） |
| `CrawlDeliveryRetryTest` | 投递重试 | 不依赖并行 |
| `CrawlFixtureMetadataTest` | 页面元数据 | 不依赖并行 |
| `CrawlInFlightProgressTest` | 进度采样 | **仅 `parallelTabs=1` 的用例**；`parallelTabs=2` 用例不可用 |

对应 real-world 场景：`crawl-advanced-extraction`、`crawl-link-options`、`crawl-sql-formats`、`x-sql-extraction-functions`、`javascript-evaluation`、`navigation-basics`、`hacker-news`、`plugin-markdown-conversion`、`plugin-pptx-generation`。

### B 档：定点验证结果（2026-12-10 回填）

| 测试 | 待验证点 |
|---|---|
| `HtmlSnapshotScenariosE2ETest` | ✅ 1a/1b/1c/1e 通过：`html_snapshot_scrape`、X-SQL 读取、export、tab-new→select 回切均正常 |
| `StorageStateCookiePathE2ETest` | ✅ 4/4 通过：`/ec/dp` 深路径 cookie 只在该路径可见，根路径对照正常 |
| `MCPToolControllerE2ETest` | ⚠️ 部分：upload / browser_snapshot / browser_take_screenshot 通过；`browser_tabs close` 与 frame 内 `click` 均已修复并通过（见 §6.2） |
| `CommandControllerE2ETest` | 页面访问主体可用；headed 相关断言不可用 |
| `InteractivePagesTest` | 鼠标/拖拽/焦点，`--layout` 坐标输入理论支持 |
| `AccessibilityAndDragDropTest` | 同上 |

对应 real-world 场景：`form-filling`、`advanced-mouse-interaction`、`element-assertions-and-focus`、`iframes-and-popups`、`storage-state-management`、`network-observability`、`snapshot-mastery`、`tab-management`、`bot-stealth-check`。

### C 档：明确不可用（硬依赖冲突）

| 测试 / 场景 | 冲突原因 |
|---|---|
| `CrawlParallelTabsTest` | 断言 `maxConcurrentFetches >= 2` 且服务器侧并发 ≥2；moli 恒为 1，必然失败 |
| `MassiveScrapeTaskTest` | 显式 `maxBrowserContexts(5).maxOpenTabs(8)`，且 `@Ignore` |
| `SwarmCrawlFixtureTest` | ⚠️ 2/3 失败，但**与 moli 无关**：默认 Chrome 通道同样复现（见 §6.2） |
| `SwarmControllerE2ETest` 的 URL 提交用例 | ⚠️ 4/5：仅 `testSubmitUrlAndQuerySwarmScrapeStatusResult` 失败，Chrome 同样复现 |
| MCP `browser_tabs` 的 `close` | 已修复：moli 不实现 HTTP `PUT /json/close/{id}`（实测 405），改走 CDP `Target.closeTarget`；new/list/select/close 均通过 |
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
| `CrawlSessionBinderTest` | crawl 自建会话复制 `browser.channel`、绑定失败上抛（6 用例） |
| `TestLoadOptionsCompanion` | `-channel "moli"` 去引号并写入页面配置（25 用例） |

---

## 4. 运行前提

### 4.1 必须设置

```powershell
# 关闭私网屏蔽，否则所有 localhost / 127.0.0.1 的 MockSite 测试不可达
$env:BROWSER4_SERVER_OPTS = '-Dmoli.block-private-networks=false'
```

REST / JUnit 测试的 server 与测试同 JVM，用 surefire 的 `-Dmoli.block-private-networks=false` 即可（`BROWSER4_SERVER_OPTS` 只作用于 CLI 启动的独立后端）。

### 4.2 通道切换

- **REST / JUnit 测试**：测试 server 继承服务端 `browser.channel`（当前 `application.properties` 未显式指定，默认走 Chrome）。跑 moli 需在测试 JVM 上覆盖为 `moli`。Maven surefire 会把命令行 `-D` 透传给 fork 出的测试 JVM，因此 `-Dbrowser.channel=moli` 即可；`@SpringBootTest` 启动的 server 与测试同 JVM，无需外部 `test.ps1 mock-site`。
- **crawl 传参**：`CrawlSupport.buildLinkArgs` 会把会话通道写成 `-channel "moli"`（引号用于含空格的别名），而 `LoadOptions` 之前只对 `outLink` 去引号，导致 `browser.channel` 变成字面量 `"moli"` 并被判为 unknown。已在 `LoadOptions.parse` 统一去引号并补单测。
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

## 5. 已接入的最小 moli 回归集

已固化为 `bin/tests/run-moli-regression.ps1`：脚本检查 moli 可执行文件、提示残留自动化 Chrome 进程，然后自动带上 `-Dbrowser.channel=moli` 与 `-Dmoli.block-private-networks=false` 跑两段：

1. `NonChromiumBrowserSmokeTest`（moli 插件模块；三个非 Chromium 引擎的启动/关闭/进程回收）
2. `CrawlXSqlE2ETest`（✅ crawl + X-SQL）
3. `CommandXSqlTest`（✅ 单页 X-SQL）
4. `CrawlLinkDiscoveryTest`（✅ 深度发现 d1/d2）

2026-12-10 端到端实测：REST 段 7/7 通过，脚本输出 `moli minimal regression passed.`。

`SwarmCrawlFixtureTest` 不进入默认集：moli 下 swarm 的“原始 URL 提交”路径（内部包成 `dom_base_uri(dom)` 查询）曾在 2026-12-10 返回 417，已定位为与浏览器无关的空提取判定缺陷并修复（见 §6.2），可用 `-Only SwarmCrawlFixtureTest` 复现。`rest-tests` 的 pom 已加入 `browser4-browser-moli` 的 test 依赖，否则 `browser.channel=moli` 无法被 ServiceLoader 解析。

real-world 侧可加：`crawl-link-options`、`crawl-sql-formats`、`x-sql-extraction-functions`。

---

## 6. 验证结果（2026-12-10 回填）

运行方式：`bin/tests/run-moli-regression.ps1`（或等价的 `mvnw -DrunRestTests=true -pl browser4-tests/browser4-rest-tests -am test -Dtest=... -Dbrowser.channel=moli -Dmoli.block-private-networks=false`）。moli 1.1.28，本地 Windows，MockSite 为测试内嵌实例。

| 优先级 | 实验 | 结果 | 说明 |
|---|---|---|---|
| 高 | `html_snapshot_*` | ✅ 通过 | 1a/1b/1c 均命中字段；1e 的 tab-new→select 回切也通过 |
| 高 | `Network.setCookies` 的 path 作用域 | ✅ 通过 | 深路径 cookie 仅在 `/ec/dp` 可见，根路径对照正常 |
| 高 | `browser_take_screenshot` | ✅ 通过 | `testFormControlsAndExports` 返回非空截图载荷 |
| 中 | upload（`DOM.setFileInputFiles`） | ✅ 通过 | `uploadName=upload.txt`、`uploadCount=1` |
| 中 | 多 tab 顺序切换 | ✅ 通过 | new/list/select/close 均正常；close 修复后附带“关闭后列表中不再出现该 GUID”的断言 |
| 中 | iframe | ✅ 通过（修复后） | list/switch/fill 正常；frame 内 `click` 修复后能触发 iframe 状态更新 |
| 低 | raw CDP 透传 | 未验证 | 本轮回填不覆盖 |
| 低 | Emulation / 设备模拟 | 未验证 | 本轮回填不覆盖 |

### 6.1 回归集实测明细

| 测试 | 结果 | 证据 |
|---|---|---|
| `NonChromiumBrowserSmokeTest` | ✅ 5/5（修复后） | 原在 `browser4-protocol`，ServiceLoader 看不到插件 jar，5 个用例全 skip；已迁移到 `browser4-browser-moli` 并把 lightpanda/obscura 声明为 test 依赖，本机三个引擎均实际启动并回收进程 |
| `CommandXSqlTest` | ✅ 2/2 | 单页 X-SQL，主动加载 moli |
| `CrawlXSqlE2ETest` | ✅ 2/2 | crawl d0 + X-SQL，无二次抓取 |
| `CrawlLinkDiscoveryTest` | ✅ 3/3 | d1/d2，4 页与 7 页两批，串行峰值 1 |
| `SwarmCrawlFixtureTest` | ✅ 3/3（修复后） | 修复前 2/3 失败：`dom_base_uri(dom)` 实际返回了正确 url，但被空提取判定误判为 417；修复后 Chrome 通道 3/3 通过 |
| `SwarmControllerE2ETest` | ✅ 5/5（修复后） | 修复前原始 URL 提交用例 417；修复后 Chrome 通道 5/5 通过 |
| `HtmlSnapshotScenariosE2ETest` | ✅ 4/4 | 1a/1b/1c/1e |
| `StorageStateCookiePathE2ETest` | ✅ 4/4 | cookie path 作用域 |
| `MCPToolControllerE2ETest` | ✅ 3/3（修复后） | `testFormControlsAndExports`、`testMouseDialogAndTabCommands`（含 close 消失断言）与 `testFrameSwitchTools`（含 frame 内 click 断言）均通过 |

### 6.2 本轮回填发现的缺陷与修复

| 项 | 现象 | 处理 |
|---|---|---|
| `-channel "moli"` 引号 | crawl 传给页面参数的通道是字面量 `"moli"`，`ChannelAwareBrowserFetcher` 报 `Unknown browser.channel: '"moli"'`，所有后续页面走隐私上下文重试并最终 417 | 已修：`LoadOptions.parse` 对 `channel` 去引号（与 `outLink` 一致），并补 `TestLoadOptionsCompanion` 用例（25/25 通过） |
| M-2 回退 Chrome | crawl 自建会话未复制会话通道，失败后回退 Chrome 启动（profile 锁），后端 JVM 可能静默退出 | 修复已在工作区：`CrawlSessionBinder` 复制 `browser.channel` 并抛 `CrawlBrowserBindingException`；本轮 `CrawlSessionBinderTest` 6/6 通过 |
| swarm 页加载 | 原始 URL 提交（内部 `select dom_base_uri(dom) as url from load_and_select(...)`）返回 417；**默认 Chrome 通道同样复现**，与 moli 无关 | 已定位并修复（见下），与浏览器/DOM 解析无关 |
| 空提取判定误杀 url-only 查询 | `ScrapeAPIUtils.hasExtractedData` 把列名含 url/uri/base 的列一律视为“页面标识列”而忽略；原始 URL 提交只 select 一列 `url`，于是任何结果都被判“全字段为空”→ 417 | 已修：仅当行内**存在非标识列**时才忽略标识列；若全部列都是标识列（url-only 查询），非空 url 本身就是提取结果。`ScrapeAPIUtilsTest` 新增 4 个用例，`XSQLScrapeHyperlinkTest` 新增 url-only 完成用例；`SwarmCrawlFixtureTest` Chrome 通道 3/3 通过 |
| smoke 测试永不执行 | `NonChromiumBrowserSmokeTest` 位于 `browser4-protocol`，而 resolver 在各插件 jar 中且插件依赖 protocol（Maven 循环依赖，不能反加 test 依赖），ServiceLoader 永远看不到 resolver → 5 个用例全 skip | 已修：测试迁移到 `browser4-browser-moli` 测试源码（自带 moli resolver），并在 moli pom 中把 `browser4-browser-lightpanda`、`browser4-browser-obscura` 声明为 test 依赖；本机实测 5/5 通过（三个引擎均启动 + 进程回收） |
| tab close 静默失败 | moli 不实现 Chrome 的 HTTP `PUT /json/close/{id}`（实测 405），标准 `closeTab` 抛出的错误被关闭路径吞掉，`BrowserToolExecutor` 重试 3 次后报 “tab still exists” | 已在 moli compat 层（`MoliChromeService.closeTab`）改用 CDP `Target.closeTarget`（browser socket，实测返回 `{"success":true}` 并移出 `/json/list`），HTTP 路径保留为兜底；`MCPToolControllerE2ETest` 增加“关闭后列表不再包含该 GUID”断言，moli 与 Chrome 均通过 |
| frame 内 click 静默无效 | moli 把 `Runtime.callFunctionOn` 的函数编译在主 realm：`this` 虽指向 iframe 元素，函数里的 `HTMLElement` 却是主文档的构造器，base 的 DOM click/focus 脚本 `if (this instanceof HTMLElement)` 恒为 false，整段函数体被跳过；命令成功返回、页面无任何变化（实测 moli 1.1.28：同 frame 元素 `isHtml=false`、`this instanceof this.ownerDocument.defaultView.HTMLElement` 为 true） | moli compat 层新增 `MoliCdpCommandPatch`：出站 `Runtime.callFunctionOn` 把该 realm 相关的守卫改写为按元素自身 realm 判定（`this.ownerDocument.defaultView.HTMLElement`），`PayloadAdaptingTransport` 增加可选出站适配器（默认 identity，事件修复行为不变）；新增 `MoliCdpCommandPatchTest` 6 例与出站适配单测；`testFrameSwitchTools` 在 moli 与 Chrome 均通过 |

**深挖证据（2026-12-10，Chrome 通道，`testSubmitGeneratedCrawlContentQuery`）**：

- 页面：`/generated/crawl/product/1.html`，`fetched=true`、6064 bytes、`PrimerHtmlParser`、document baseUri 与 `:root` 元素数 1 均正常。
- SQL 行结果：`rows=[{url=http://localhost:3913/generated/crawl/product/1.html}]` —— `dom_base_uri(dom)` **返回完全正确**。
- 紧接着日志：`X-SQL extracted no data: every field is empty` → 417。即 417 与 DOM、baseURI、缓存、moli 均无关，是判定规则对 url-only 查询的误判。

---

## 7. 结论

1. moli 可直接承接**采集类核心路径**：页面加载、JS 执行、X-SQL 提取、crawl 深度 0–2、后台任务；截图、cookie path、HTML snapshot、upload、多 tab 创建/切换也已实测通过。
2. **并行、headed、扩展、图片/视频资源、raw CDP、Emulation** 六类能力是当前硬边界，相关测试不应迁到 moli。
3. swarm 的**页加载路径**（原始 URL 提交）在 moli 和默认 Chrome 通道都返回过 417，属**与浏览器无关的空提取判定缺陷**，已修复并有单测与 REST 用例覆盖；tab `close` 已通过 CDP `Target.closeTarget` 在 moli compat 层修复；frame 内 `click` 已通过出站 `Runtime.callFunctionOn` 的 realm 自适应改写修复，`testFrameSwitchTools` 在 moli 与 Chrome 均通过。
4. 建议以最小回归集接入（`bin/tests/run-moli-regression.ps1`），而不是全量参数化；moli 的串行成本决定了它适合作为 nightly/定点验证通道，不适合作为主 CI 门禁。
