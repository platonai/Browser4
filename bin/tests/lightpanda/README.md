# lightpanda 通道验证与对比工具

本目录存放 lightpanda（非 Chromium 引擎）通道的验证脚本，以及 lightpanda 与 Chrome 行为差异的记录。
脚本按用途分为四类：能力探针、回归、逐阶段对比、性能对比，结构与 `bin/tests/moli/` 对齐。

**一句话结论**：lightpanda 比 moli 兼容性高得多——smoke（5）、core（50）、boundary（2）共 **57/57 全过**，
且 core 阶段多数用例比 Chrome 更快。interaction 阶段修复前 13/18 失败（3076 s），根因是 compat 传输层的两层
单 socket 缺陷（并发 send 无互斥 → `Send pending`；帧消费者在被响应恢复的协程里 `runBlocking` 卡死唯一的
投递线程 → 360 s 超时，见 #1）；**修复后 16/18 通过**（`target/comparison/lp-interaction-fix/comparison.md`，
Chrome 基线 18/18 同轮通过；除 iframe 用例等加载超时外，各用例耗时比 0.69–1.10×）。剩余 2 个失败是引擎能力
缺口——iframe/子帧不支持（#12）、JS 对话框不可应答（#13）；`DOMSnapshot`/`DOM.getDocument` 快照语义（#11）与
WSL 上传路径（#14）已在 compat 层修复。

## 脚本

| 脚本 | 用途 |
|---|---|
| `lightpanda-cdp.ps1` | 共享 CDP 工具库（端口、就绪等待、命令发送、WSL 中继启动、lightpanda 进程树 RSS），被 `run-swarm-throughput.ps1` / `probe-lightpanda-tabs.ps1` dot-source |
| `wsl-relay.py` | WSL → Windows 宿主机的端口中继（Windows 上 lightpanda 跑在 WSL 内，`127.0.0.1` 不通宿主机，MockSite 在 Windows `127.0.0.1:18080`） |
| `moli-cdp.ps1` | 从 `bin/tests/moli/` 原样复制，仅用于 chrome 臂的 `cdp-tabs` 诊断（dot-source 顺序：先 `lightpanda-cdp.ps1` 再 `moli-cdp.ps1`） |
| `probe-lightpanda-tabs.ps1` | 单进程 N=1/2/4/8 标签页并发探针；默认以 `document.body.innerText` 非空判定，传 `-ContentSelector` 时按内容选择器命中判定；默认每标签页一条 root WebSocket，大 N（如 1248）加 `-SingleConnection` 改为单连接多 target；输出 `tabs.json`/`tabs.md`（含 `connectionMode`）；Chrome 腿同构探针对应 `bin/tests/chrome/probe-chrome-tabs.ps1` |
| `run-lightpanda-regression.ps1` | lightpanda 最小回归集（插件冒烟 + 3 个 REST 用例），强制 `-Dbrowser.channel=lightpanda` |
| `run-channel-comparison.ps1` | 兼容入口：转发到 `bin/tests/moli/run-channel-comparison.ps1 -Arms chrome,lightpanda`（N 臂 harness 已下沉到 `bin/tests/moli/`，WSL relay 与 fixture host 固定由 `engines.psd1` 的 `WslFixture` 触发；`-RunId`/`-Stages`/`-MockPort`/`-FixturePort` 仍可用） |
| `summarize-channel-comparison.ps1` | 兼容入口：转发到 `bin/tests/moli/summarize-channel-comparison.ps1`（N 臂矩阵，旧的两通道输出目录仍可读） |
| `run-fair-comparison.ps1` | 兼容入口：转发到 `bin/tests/moli/run-fair-comparison.ps1 -Arms chrome,lightpanda`（N 臂公平计时已下沉；WSL relay 与 fixture host 由 `engines.psd1` 的 `WslFixture` 触发，`-MockPort`/`-FixturePort`/`-ModuleOnly` 仍可用；lightpanda 无 Windows 宿主进程，RSS 记为 `unsupported`） |
| `run-swarm-throughput.ps1` | 兼容入口：转发到 `bin/tests/moli/run-swarm-throughput.ps1 -Arms chrome,lightpanda`（`-Arm both\|chrome\|lightpanda` 与 `-ArmOrder` 保留；吞吐、形状、RSS/CPU/GC 采样口径与 moli 侧同一份实现；lightpanda 只走产品 swarm 路径，`cdp-tabs`/`parallel-tabs`/`processes` 诊断拓扑留在共享脚本） |

## 差异报告原则

**lightpanda 与 Chrome 任何行为不一致的地方都必须单独报告，不得只靠 compat 补丁静默消化。**
compat 补丁的作用是让产品可用，不是让差异消失：补丁生效本身就是「引擎缺少某项 Chromium 语义」的证据。

每条差异必须给出：

1. **现象**：观察到什么，而不是推测什么；
2. **两侧实测值**：同一命令、同一页面、同一参数下的 lightpanda 与 Chrome 结果；
3. **复现命令**：能独立重跑的最小命令；
4. **归属判断**：`引擎差异` / `产品侧路径差异` / `待区分`——未验证的推断不得写成结论。

归属为「待区分」时，必须先设计判别实验再改代码；不要先用补丁把症状盖住。

差异按四类归档：命令支持（CDP 方法是否实现）、事件字段（事件 schema 是否完整）、
realm/context 语义（求值落在哪个世界）、时序与重试（就绪判据、超时、重试预算）。

## 已探明差异

测试对象：lightpanda `1.1.0-nightly.13032+a60b8407e`（`lightpanda version`，注意不是 `--version`），
Chrome `159.0.8154.113`，MockSite（`localhost:18080`），2026-12-24。
L0 原始报告：`target/comparison/lp-l0-2/comparison.md`；吞吐：`target/throughput/lp-full-cf/` 与 `lp-full-lf/`。

| # | 现象 | lightpanda 实测 | Chrome 实测 | 归属 | 状态 |
|---|---|---|---|---|---|
| 1 | **（修前）interaction 阶段 13/18 失败，且比 Chrome 慢 22×–74×**（~182 s/~204 s FAIL、360 s 读超时）。两层根因：(a) `LightpandaCdpConnection.sendBlocking` 在**单条共享 root WebSocket** 上并发 `sendText(...).get(...)` 无互斥 → JDK `IllegalStateException: Send pending` → `RobustRPC` 重试楔死；(b) 帧消费者在读取线程（或单投递线程）上同步执行，而 Spring `suspend` 控制器用 `Dispatchers.Unconfined`，被响应帧恢复的协程继续同步进入 `PulsarSessionManager.checkHealthyBlocking` / `recoverLostDriverLink` 的 `runBlocking { driver.healthy() }`，阻塞了唯一能投递其等待响应的线程 → 死锁（~90 s 一步，最终 360 s 超时）。**已修**：`sendBlocking` 用 `ReentrantLock` 串行发送并等待上一笔超时中的 send；事件帧走单线程 `lightpanda-cdp-events` 保序；**响应帧走弹性线程池 `lightpanda-cdp-response`**（`runBlocking` 卡住一个投递线程时，下一笔响应仍由其他线程投递）。单测见 `LightpandaCdpConnectionTest`（并发 send、超时后不楔死、投递线程、阻塞响应不饿死下一响应） | 修前 13/18 FAIL、3076 s；传输修复后 14/18、109.2 s；#11/#14 compat 修复后 **16/18 PASS**（`target/comparison/lp-interaction-fix/comparison.md`，Chrome 基线同轮 18/18；剩余 2 个失败见 #12–#13） | 18/18 PASS，158.8 s | **产品侧路径差异**（单 socket 传输 + 帧投递线程；与 moli #11 同类） | **已修**（`browser4-browser-lightpanda` 单测 27：24 通过 / 0 失败 / 3 live skip；`MCPToolControllerE2ETest` lightpanda 16/18，deadlock/超时归零） |
| 2 | 进程与内存模型：lightpanda 单进程进程内渲染，无 `--type=renderer` 子进程 | 160 页 / 32 并发峰值 RSS **310 MiB / 4 进程**（browser/UI 档即整引擎，renderer 档 0）；ABBA 两轮 309 / 311 MiB，稳定 | **16 995 MiB（≈17.0 GiB）/ 247 进程**；renderer 档 ≈14.9 GiB / 227 进程，browser/UI 档 ≈861 MiB / 4 进程 | **引擎架构差异，非缺陷**：页面渲染内存差约 **55×**，browser 主进程基线接近（lightpanda 单进程 ≈310 MiB vs chrome 4 个主进程 ≈861 MiB，≈215 MiB/进程），差距来自「每标签页一渲染进程」 | 稳定（ABBA 两轮一致） |
| 3 | 产品路径吞吐（crawl/swarm，**不触发 #1**）：160 页单波、32 在飞，两臂同形状 `4 contexts x 8 tabs` | **160/160，0 failed**；ABBA 均值 **81.7 页/分**（cf 82.6 / lf 80.8），任务跨度 112–115 s | **160/160，0 failed**；ABBA 均值 **89.1 页/分**（cf 90.4 / lf 87.8），任务跨度 102–105 s | 共同瓶颈（MockSite/后端同机）+ 轻量产品等待主导，引擎差异被淹没（A 档，见测试方法） | 稳定；lightpanda 慢 9%，在观测噪声内 |
| 4 | L0 core 阶段 **50/50 全过**，且 44/50 用例 lightpanda 更快 | ratio（candidate/baseline）多数 0.56–0.98；最慢的 `test1a_extractSingleProductDetails` 117 s（ratio 18.95）也 PASS，疑似单轮冷启动/重试离群 | 50/50 PASS，380.6 s 墙钟 | lightpanda 在非交互抓取路径上不慢于 Chrome；#1 的楔死不出现 | 已测（L0 单轮 + fair 3 轮中位数，见「fair 计时对比」；compat 改动后 smoke 5/5、core 50/50、boundary 2/2 复验通过） |
| 5 | 并发标签页容量（裸 CDP 探针，C 档上界）：N=1/2/4/8 单进程加载 MockSite 商品页 | 全部 `with content`，empty=0；p50 0.03–0.07 s、max 0.03–0.07 s；8 标签页时 RSS **25.3 MiB** | Chrome 同构探针（§10.21 #2）：N=1/2/4/8 全命中，RSS 487→512.5 MiB / 11 进程 | **引擎架构差异**：单进程多标签，内存增长极缓 | 已测（`target/probe/lightpanda-tabs/mocksite/tabs.md`；Chrome 见 `evidence/20261227/probe/chrome-tabs/`） |
| 6 | `Accessibility.getFullAXTree` 可用 | 返回 301 个节点（此 nightly 版本有 a11y，与「lightpanda 无 a11y」的旧报告不同） | 正常 | **引擎差异（正向）**：该版本已实现 | 已确认（探针直接调用） |
| 7 | `Console.enable` 报 `not available on this transport` | 日志告警，但不影响用例 | 正常 | 引擎差异（传输层未实现 console 域） | 已观察，非阻塞 |
| 8 | Windows 上 lightpanda 跑在 **WSL** 内，WSL 内 `127.0.0.1` 不通 Windows 宿主机 | MockSite 在 Windows `127.0.0.1:18080`，需 `wsl-relay.py` 把 WSL `127.0.0.1:18080` 转发到 Windows 网关；relay 必须用 WMI `Win32_Process.Create` 脱离宿主进程树启动（宿主按 ParentProcessId 回收后代，`Start-Process` 起的 relay 随 shell 退出被杀） | Chrome 直连本机，无此问题 | **环境差异**：每个 lightpanda 请求多一跳 WSL↔Windows 网络，对计时公平性有影响（见「仍未控制」） | 已控制（relay 常驻，`lightpanda-cdp.ps1` 的 `Ensure-WslRelay`；`wsl-relay.py` 支持多端口，测试夹具见 #15） |
| 9 | REST 测试 JVM 需 ServiceLoader 插件在 classpath | 不加依赖则 `Unknown browser.channel: 'lightpanda'`（`browser4-rest-tests/pom.xml` 已加 `<scope>test</scope>` 的 `browser4-browser-lightpanda`） | （chrome 无需） | 工程配置：lightpanda 是 `ServiceLoader` 发现的插件，测试 fork 必须带上 | 已配置 |
| 10 | 内存采样器曾恒读 lightpanda **0 MiB** | 修前 CSV `lightpanda-wave-memory.csv` 每行 `totalProcs=2` 但 `totalMiB=0`：采样器里 `if ($line -match '...(...)...' -and $matches[2] -match 'lightpanda\s+serve') { [double]$matches[1] }` 的第二个 `-match` 覆盖了自动变量 `$matches`，导致块内 `$matches[1]` 为 `$null`→0 | （chrome 臂走 Win32_Process，不受影响） | **工具脚本缺陷**（非引擎） | 已修：先把 `$rssKb = [int]$matches[1]` / `$cmd = $matches[2]` 存进局部变量再做第二个匹配（`run-swarm-throughput.ps1` 与 `run-fair-comparison.ps1` 的 `Start-MemorySampler`）。修后 lightpanda 峰值正确读出 309–311 MiB |
| 11 | `browser_snapshot` 在 lightpanda 上失败：`DOMSnapshot.captureSnapshot` 返回 `-32601 wasn't found`，随后 `ariaSnapshot` 报 `the browser returned no accessibility tree ...`（注意裸 `Accessibility.getFullAXTree` 可用，见 #6） | 修前：`testCommandBatchInteractiveFlow` 仅 #4 `browser_snapshot` 失败。探针（MockSite `/ec/`）：`DOM.getDocument` 对 `depth`=1000/2/1/0 只返回 **3 个节点**（`#document` + 2 个子节点，无后代）；`depth=-1` 返回 **544 节点**（深度 10）；`Accessibility.getFullAXTree` 返回 **523 节点** | PASS | **引擎差异（命令语义）**：`DOMSnapshot` 域未实现（`-32601`）；`DOM.getDocument` 只在 `depth=-1` 时展开整棵树，基库快照传 `depth=1000` 时拿到空壳 DOM 树 → 合并树为空 → 无 `- role` 节点。基库 `CDPSnapshotService` 对 `DOMSnapshot` 失败本身容错（回退用 DOM + AX 树），缺的只是完整 DOM 树 | **已修（compat）**：出站统一出口 `LightpandaCdpConnection.sendBlocking` 在发送前把 `DOM.getDocument` 的 `depth > 1` 改写为 `-1`（`rewriteDomGetDocumentDepth`；浅请求与其它命令不动，session 命令与浏览器级控制命令都经过此出口）。修后 `browser_snapshot` 返回有效快照（1293 字符），`testCommandBatchInteractiveFlow`、`testFormControlsAndExports` 均 PASS。单测 `LightpandaCdpConnectionTest#domGetDocumentDepthIsRewritten`、`#controlCommandsAreRewritten` |
| 12 | iframe 文档不加载：frame switch 后断言 `Expected the pay iframe to load its document. Expected <ready> but got <pending>` | `testFrameSwitchTools` FAIL（23.7 s）；探针（MockSite 页注入 `<iframe id=f srcdoc=...>`）测得 `iframe.contentDocument == null`，`Page.getFrameTree` 无 `childFrames` | PASS | **引擎差异**：lightpanda 不支持 iframe/子帧（既不创建子帧也不挂载子文档） | 已证实，不可修（引擎能力缺失；跟踪 issue [#681](https://github.com/platonai/Browser4/issues/681)，与 #13 合并一条） |
| 13 | `browser_handle_dialog` 报 `No dialog is showing` | `testMouseDialogAndTabCommands` FAIL（4.8 s）；探针（about:blank 上 `window.prompt('Enter prompt text','seed')`）测得 lightpanda **会发** `Page.javascriptDialogOpening`（`type=prompt`、`hasBrowserHandler=false`、`defaultPrompt=""`），但 `Runtime.evaluate` 立即返回 `null`（prompt 不阻塞），随后 `Page.handleJavaScriptDialog` 返回 `-32000 No dialog is showing` | PASS | **引擎差异**：对话框事件只作了通知，窗口本身不存在且不可应答（无法通过 CDP 接受/拒绝）；除非篡改页面 `prompt/confirm` 语义，否则无法兼容 | 已证实，不可修（引擎能力缺失；跟踪 issue [#681](https://github.com/platonai/Browser4/issues/681)，与 #12 合并一条） |
| 14 | 上传失败：`upload failed: ... DOM.setFileInputFiles requires absolute paths readable by the browser process ... Original error: FileNotFound` | 修前 `testFormControlsAndExports` FAIL（3.6 s）；lightpanda 跑在 WSL，测试传的是 Windows 绝对路径（`C:\Users\...\Temp\upload.txt`），WSL 内对应路径是 `/mnt/c/Users/.../upload.txt`；修后该用例 PASS（3.8 s，`upload` outcome=OK 32–53 ms，`uploadName=upload.txt`、`uploadCount=1`） | PASS | **环境/部署差异** | 已修：新增 `WslPaths`（`compat.patch.lightpanda`），出站统一出口 `LightpandaCdpConnection.sendBlocking` 在发送前把 `DOM.setFileInputFiles` 的 `params.files` 中 Windows 盘符绝对路径（`C:\...`、`c:/...`、`\\?\D:\...`）改写为 `/mnt/<drive>/...`；其它命令、POSIX/相对/盘符相对/UNC 路径与数组中的非字符串元素原样通过。单测 `WslPathsTest` + `LightpandaCdpConnectionTest#fileInputPathsAreRewrittenForWsl`、`#controlCommandsAreRewritten`；lightpanda 插件单测 27（24 跑 0 失败 / 3 live skip） |
| 15 | 测试夹具服务器（`MCPToolControllerE2ETest.FixtureServer`）在 WSL lightpanda 下不可达：绑定 Windows `127.0.0.1` 的随机端口，WSL 内 `127.0.0.1` 不是 Windows。修完 #1 死锁后 interaction 仍有 13 个「找不到元素」假失败即由此造成 | 绑定 `127.0.0.1:0` 时 lightpanda 访问 `http://127.0.0.1:<随机端口>/interactive` 得到空白页，`#type-target`/`#state-log` 全部找不到；改为指向 Windows 网关 IP 后同一测试立刻 14/18 通过 | Chrome 在 Windows 本机，无此问题 | **环境/测试夹具差异**（非引擎缺陷） | 已控制：`FixtureServer` 新增可选属性 `-Dbrowser4.test.fixture.host` / `-Dbrowser4.test.fixture.port`（不传时保持 `127.0.0.1` + 临时端口，默认行为不变）；脚本用 `Get-WslHostGateway` 取网关 IP、端口固定 `18081`，Chrome 与 lightpanda 访问同一 URL（该地址同时可从 Windows 与 WSL 访问，不需中继）。注意：不能用 `0.0.0.0` 绑定固定端口，会与 WSL localhost 转发在 Windows 上占用的 `127.0.0.1:18081` 冲突（`Address already in use`） |
| 16 | 页面几何是「流式近似」：`__pulsar_utils__.compute()` 在 lightpanda 上确实执行、`vi` 属性非空且能被 `Box.parse` 解析，但坐标不是真实布局（无 margin/padding、无居中、无分栏） | 同页 `https://quotes.toscrape.com/`（1920×1080，`document.querySelectorAll("*")` 计数 151，与 Chrome 相同）：`h1.getBoundingClientRect()` = `0 0 1920 20`；`html_snapshot_capture` 的 `a.tag` box `67 480 203 32`、`(about)` `53 380 298 20`——同类元素 x 全落在 0/53/67，y 等差堆叠 | 同页：`h1` = `382.5 22 750 45.09`；`a.tag` `1356 208 163 41`、`(about)` `519 185 55 24`（右栏在 x≥1356） | **引擎差异**：有 `getBoundingClientRect` API 但没有 Blink 级 style/layout，rect 由流式排布近似得出 | 已证实，不可修；lightpanda 上依赖 `vi` 的取舍（`html_snapshot_capture` 的 box、`html_snapshot_inspect` 的 viewport 加权、按 `vi` 排序/判重叠）不能当真实几何使用。这也解释了 D 档 `capture` 仅 19 ms（同一步 JS 执行了，但不需要真实布局）。复现注意：`html_snapshot_capture` 用**后端默认 channel**，不跟随 session 引擎，必须先用 `-Dbrowser.channel=lightpanda` 启动后端再调该工具 |

### fair 计时对比（已测，2026-12-24）

命令：`pwsh bin/tests/lightpanda/run-fair-comparison.ps1 -Rounds 3 -Warmup 1 -ModuleOnly`
（先 `install -DskipTests -DrunRestTests=true` 一次；`-ModuleOnly` 跳过每轮 `-am` 重建）。
结果：`target/comparison/fair-lp/fair-metrics.md`（warmup 1 丢弃，3 轮交替测量）。

- **正确性**：Chrome 3 轮均 63/63 PASS；lightpanda 每轮 61/63，2 个失败固定为 #12 iframe、#13 对话框
  （issue #681），lightpanda 臂 exit=1 按预期记录。
- **计时（63 用例中位数求和）**：Chrome 349.49 s vs lightpanda 354.96 s，ratio **1.016**；lightpanda 更快
  （<0.90）**17** 个、Chrome 更快（>1.10）**8** 个、持平（0.90–1.10）**38** 个。剔除 iframe 用例
  （lightpanda 24.48 s vs Chrome 5.19 s，4.72×，等帧加载超时）后 lightpanda 合计 ≈335.7 s，ratio ≈**0.96**
  （整体约快 4%）。
- **RSS（3 轮测量期，2 s 采样）**：Chrome total 峰值 **845.6 MiB** / 均值 766 MiB / 10 进程（renderer 峰值
  327 MiB / 5 进程；browser/UI 191.3 MiB / 1 进程）；lightpanda total=进程内引擎 峰值 **441.7 MiB** / 均值
  288.7 MiB / 12 进程（公平单会话场景下峰值约为 Chrome 的 1/1.9、均值 1/2.65；A 档 32 并发吞吐场景为
  310 MiB vs 17 GiB，见 #3）。
- 汇总修复：原脚本用 `Measure-Object <property>` 聚合 `OrderedDictionary` 形式的每轮内存记录，导致 total 行
  空白；已改为先投影成值数组再聚合（`run-fair-comparison.ps1`），并把已生成的 `fair-metrics.json/md` 按
  `comparison-meta.json` 的每轮数值修正。

作为对照，L0 单轮 `target/comparison/lp-l0-2/comparison.md`：core 50/50 通过（多数用例 ratio 0.56–0.98×）；
interaction 除 iframe 用例（等加载超时 5.1×）外 ratio 0.69–1.10×。

## 测试方法（分层）

加载速度的对比结论必须标明它回答的是哪个问题。同一个实验不能同时回答「用户体感」与「引擎性能」：
产品默认配置下的端到端吞吐，其每页耗时主要由显式等待与 Browser4 流水线构成，分辨率不足以
分辨引擎差异。

### 问题与实验的对应

| 待回答的问题 | 实验档位 | 状态 |
|---|---|---|
| Q1 用户按默认配置感知到的速度 | **A** 产品路径 + 默认等待 | 已测（吞吐 ABBA 两轮），结论仅限此问题 |
| Q2 去掉产品等待后引擎本身快多少 | **B** 关等待，仍走产品路径 | 已测（2026-12-26：公平计时 5+1 见 plan §10.4，L3 吞吐 4 轮 ABBA 见 §10.7） |
| Q3 引擎的容量上限 | **C** 绕过产品链路，裸 CDP | 已测（`probe-lightpanda-tabs.ps1` N=1/2/4/8） |
| Q4 每页耗时花在引擎还是流水线 | **D** 分阶段时间戳 | 已测（2026-12-27：moli vs Chrome 见 plan §10.21；lightpanda vs Chrome 见 §10.22，引擎段 6.7% / 8.0%，~91–92% 为产品等待） |
| Q5 资源成本（内存/进程） | 随 A 档采集 | 已稳定，与等待无关，可直接定论 |
| Q6 两臂是否撞上共同瓶颈 | **E** 并发梯度 + 整机 CPU | 已测（2026-12-26：并发 8/16/32 梯度 + 整机 CPU/MockSite，见 plan §10.8） |

### 档位定义

| 档 | 参数 | 指标 | 适用范围 |
|---|---|---|---|
| **A** 产品默认 | `-scrollCount 1 -waitAfterLoad 2s`，后端不加 diag | 任务跨度、页/分、三档 RSS | 「用户体感」；**不能**用于判断引擎差异 |
| **B** 去等待 | 后端 `-Dbrowser4.diag.skipRpaWait=true`；`-LoadOptions '-scrollCount 0 -requireNotBlank'` | 任务跨度、页/分 | 「引擎成本」；噪声带需重测确定 |
| **C** 引擎上限 | `probe-lightpanda-tabs.ps1` / 裸 CDP | 单页时延、并发标签页上限 | 上界参考，不可与 A/B 同表比较 |
| **D** 分解 | 后端 `-Dbrowser4.diagnosis=true` 打点（每页一行 `[B4-DIAG] stage=page ...`：poolWait/preFetch/navigate/settle/fixedWait/capture/visit/postProcess/persist） | 每页各阶段占比 | 定位剩余耗时的构成；默认关闭零行为变化 |
| **E** 瓶颈归属 | 并发 32/16/8 各一轮 + 采样整机 CPU、MockSite 延迟 | 吞吐随并发变化 | 判断是否共同撞顶 |

A 档的算术依据：102 s 任务跨度 / 32 槽位 / 160 页 ≈ 每页每槽位 20 s，其中 `-waitAfterLoad 2s`
与 fetch 前 1–10 s 随机等待（均值 ≈5.5 s）合计 ≥36%，引擎占比不足 10%（裸 CDP 0.03–0.07 s/页，见 C 档）。
引擎即使相差数倍，端到端也只落在观测噪声（82–90 页/分）之内，故 #3 的「lightpanda 慢 9%」**不能外推为引擎性能结论**。

### 判定规则（事前定好，避免事后解释）

1. **B 档** median 差异需超过噪声带（A 档实测 ~3% 为初值，B 档重测后修正）才可声称「引擎有性能差异」；
2. **C 档**给出引擎上界；B 档若已接近 C 档，说明产品开销基本消除；
3. **E 档**若 16/8 并发下两臂仍同速且整机 CPU 接近饱和 → 判为共同撞顶，A 档的「无差距」不得外推为引擎结论；
4. **完整性失败**的轮次不进统计（见「共用控制项 · 观测层」）。

### 共用控制项

脚本已实际生效的控制按「发生在哪一层」列出；写结论时必须连同「仍未控制」一节一并声明。

#### 输入层：两臂拿到完全相同的任务

| 手段 | 做法 |
|---|---|
| 同一份 seed | 两臂读同一 wave 文件、同一顺序；MockSite 只有 101 个商品，超出部分加 `?b4run=2` 变体，保证两臂 URL 集合完全一致且唯一 |
| 同一请求形状 | `--max-browser-contexts 4 --max-open-tabs 8` 两臂都传；lightpanda 臂用 `-s <name> open --channel lightpanda` 固定会话，确保引擎不会静默回退到 Chrome |
| 同一 LoadOptions | `-scrollCount 1 -waitAfterLoad 2s`，报告中显式标注为「A 档：产品默认配置」 |
| 禁用缓存复用 | `--refresh`，避免第二臂命中第一臂写下的 page store |

#### 执行层：消除会话与启动状态差异

| 手段 | 做法 |
|---|---|
| 每臂重建会话 | `swarm close` → `create --clear-stale`；复用旧会话会继承旧形状，浏览器被外部杀掉后还会留下挂死会话 |
| warmup 与槽位对齐 | `-ChromeWarmupPages` 默认 `-1` = 按有效槽位数预热（当前 32） |
| warmup 不计分 | 预热批次整批丢弃，只用于把进程/连接池拉起来 |
| 交替顺序（ABBA） | `-ArmOrder chrome-first` / `lightpanda-first` 各跑一次，抵消 OS 文件缓存与 Defender 已扫描状态对后跑臂的偏袒。实测 chrome cf 90.4 → lf 87.8（-2.9%），lightpanda cf 82.6 → lf 80.8（-2.2%），方向一致且幅度小 |
| 每轮独立 JVM | channel comparison 每个通道每轮都是新的 Maven fork，避免后端 JVM 的堆、线程池、驱动池跨臂继承 |
| WSL 引擎回收 | Windows 上 `lightpanda` 是 WSL shim，杀 shim 进程不会停掉 Linux 侧的 `lightpanda serve`（已实测：杀 shim 后 WSL 内进程仍在）；compat 层在 `LightpandaChromeService.close()` 按本次分配的端口 `pkill` WSL 内引擎（`LightpandaWslProcess`，锚定 `^/…lightpanda serve …--port <port>` 避免误杀），修复跨轮进程/RSS 累积（见下一轮测试计划 §10.12） |

#### 计时层：让「快慢」可复现

| 手段 | 做法 |
|---|---|
| 任务时间戳优先 | 用 `swarm list` 的 `Batch window (local): 起 -> 止` 计算任务跨度；CLI 墙钟含轮询量化 |
| 剔除 skipped 与空计时 | fair 脚本把 `<skipped>` 与缺失 `time` 的用例排除在 median/P90 外；`Executed == 0` 视为 broken |
| 多轮取中位数 | fair 用 `-Rounds N -Warmup 1`；throughput 单轮只作吞吐/内存参考，不作计时结论（lightpanda fair 3 轮已测，见上） |
| 环境快照 | 运行前后记录残留引擎、后端端口占用 |
| 构建溯源 | fair 的 `comparison-meta.json` 记录 `extraMavenArgs`（区分 A/B 档诊断开关）；`throughput.json`/`throughput.md` 记录 commit、dirty 状态与 chrome/lightpanda/java 版本 |

#### 观测层：防止「测错了还以为测对了」

| 手段 | 做法 |
|---|---|
| 真实在飞并发 | `submit --wait` 放到后台 job，主线程每 2 s 采样 `swarm list` 的 `processing` 数取峰值。实测全部 32/32（lf 轮 lightpanda 瞬态 33），证明 `4 x 8` 是真并发 |
| 完整性校验 | `unaccounted` 以**种子页数**为分母，非 0 直接抛错并附原始 `swarm list`；本轮两臂四轮全部 0 |
| 形状回显硬校验 | 读不到 `contexts=…, max-tabs=…` 直接抛错，不回退到「假设请求生效」 |
| 内存口径隔离 | 只统计本次运行拥有的引擎进程（Chrome/工具进程三规则取并集：本脚本进程树的子孙；命令行含 `.browser4` / 输出目录；命令行含 `--user-data-dir` 且创建时间晚于本轮开始——Chrome 的启动 pid 可能在拉起真实 browser 后 ~1 s 内退出导致进程树断链。lightpanda 取 WSL 内 `ps` 的 `lightpanda serve` 行），排除用户自己的浏览器；分 total / renderer(`--type=renderer`) / browser-UI 三档；采样在 warmup 之后开始，另存 CSV 曲线；某轮或某通道 0 采样时输出告警；某轮样本 < 20 告警并在 `comparison-meta.json` / `fair-metrics.json` 的 `memoryAttribution` 标 `incomplete` |
| 系统采样 | 与 RSS 同一 2 s 采样 job 记录整机 CPU、后端 JVM CPU（按监听端口 PID）、MockSite 延迟（`-Site mock` 时每 tick 一次 HTTP GET，仅作 E 档归因，不是吞吐指标） |
| 口径标注 | A 档（产品默认，含自动等待）／B 档（引擎成本，关等待）／C 档（裸 CDP 上限）严格分开，不合并成一张表 |
| 汇总自检 | fair-metrics 的 RSS 聚合先把 OrderedDictionary 记录投影成值数组再 `Measure-Object`；`fair-metrics.md` 写明 `Extra Maven args` 诊断档；RSS 缺失的通道给出告警 |

#### 仍未控制（须随结论一并声明）

1. **共享天花板**：MockSite（JVM 服务）、后端、两臂浏览器同机，两臂 81–89 页/分可能被同一个非引擎瓶颈压住（#3 不得外推为引擎结论）。
2. **系统级干扰**：Windows Defender 对 chrome 大量 profile 文件的扫描不对称。
3. **WSL 中继网络跳**：lightpanda 每个请求经 `wsl-relay.py` 多一跳 WSL↔Windows（#8），对 lightpanda 计时是一个恒定不利偏置，chrome 没有；量级未单独标定，保守估计每页 +10–30 ms，远小于产品等待（秒级），不影响 #3 的相对结论，但会让 lightpanda 的绝对时延看起来更慢。
4. **lightpanda 冷启动敏感**：单进程承担全部渲染，对缓存温度更敏感；ABBA 已部分抵消，但方差仍可能大于 chrome。
5. **随机等待无种子**：fetch 前 1–10 s（`DefaultBrowseEventHandlers.onWillFetch`）随机，单轮不可比，只能靠多轮中位数消化。

#### B 档的两个前置条件

1. 两处等待合计约 37 s / 160 页 / 32 并发（约占 A 档墙钟三分之一），去掉后必须重测噪声带，
   不能沿用 A 档的 ~3%；
2. **必须同时校验提取非空**（`-requireNotBlank`）：`-waitAfterLoad 0` 在动态页上可能让
   「变快」只是「抓空」，否则测到的是质量退化而非引擎性能。

## 结果汇总

### L0 逐阶段对比（`target/comparison/lp-l0-2/comparison.md`）

75 个用例：62 SAME-PASS / 13 CANDIDATE-FAIL / **0 baseline (chrome) 失败**。

| Stage | chrome 墙钟 (s) | lightpanda 墙钟 (s) | lightpanda 结果 |
|---|---|---|---|
| smoke | 35.9 | 32.3 | ✅ 5/5 PASS |
| core | 380.6 | 478.5 | ✅ 50/50 PASS（多数用例 ratio 0.56–0.98） |
| interaction | 158.8 | 3076.5 | ❌ 13/18 FAIL（#1 单 socket 楔死；修复后见下） |
| boundary | 99.8 | 93.1 | ✅ 2/2 PASS |

**修复后的 interaction（`target/comparison/lp-interaction-fix/comparison.md`，2026-12-24）**：Chrome 基线
18/18 PASS；lightpanda **16 PASS / 2 FAIL**（`SAME-PASS 16 / CANDIDATE-FAIL 2`），除 iframe 用例
（`testFrameSwitchTools` 等加载超时，5.1×）外，各用例耗时比 0.69–1.10×。剩余 2 个失败为引擎能力缺口
（#12 iframe、#13 JS 对话框）；#11 快照与 #14 上传已由 compat 修复（见 #1/#11/#14）。无 deadlock、无 360 s 超时。
修复代码见 `LightpandaCdpConnection.kt`（发送串行化、事件/响应分线程投递、`DOM.getDocument` 深度改写）、
`WslPaths.kt`（Windows→WSL 路径映射）；单测 27 项（24 通过 / 0 失败 / 3 live skip）。

### 并发标签页探针（C 档，`target/probe/lightpanda-tabs/mocksite/tabs.md`）

| N | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) |
|---|---|---|---|---|---|---|
| 1 | 1 | 0 | 0.03 | 0.03 | 0.03 | 23.4 |
| 2 | 2 | 0 | 0.07 | 0.07 | 0.07 | 23.8 |
| 4 | 4 | 0 | 0.04 | 0.05 | 0.05 | 24.5 |
| 8 | 8 | 0 | 0.05 | 0.06 | 0.06 | 25.3 |

大 N 容量（MockSite `#productTitle`，`-TimeoutSeconds 120`，单连接多 target：`-SingleConnection`，2026-12-26，证据 `evidence/20261226/probe/lightpanda-tabs/mocksite-1248-20261226`）：

| N | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) |
|---|---|---|---|---|---|---|
| 1248 | 1248 | 0 | 11.14 | 11.49 | 11.57 | 27.8 |

### 产品路径吞吐（A 档，ABBA，160 页单波 / 32 在飞）

| 轮次 | Arm | 页/分 | 任务跨度 (s) | 峰值 RSS (MiB) | 峰值进程数 |
|---|---|---|---|---|---|
| chrome-first | chrome | 90.4 | 102 | 16 966.8 | 246 |
| chrome-first | lightpanda | 82.6 | 112 | 309.1 | 4 |
| lightpanda-first | lightpanda | 80.8 | 115 | 310.8 | 4 |
| lightpanda-first | chrome | 87.8 | 105 | 17 022.2 | 248 |
| **ABBA 均值** | chrome | 89.1 | 103.5 | 16 994.5 | 247 |
| **ABBA 均值** | lightpanda | 81.7 | 113.5 | 309.95 | 4 |

两臂四轮全部 **160/160、0 failed、0 unaccounted**。lightpanda 内存约为 chrome 的 **1/55**。

## 复现命令

```powershell
# 0. 环境：MockSite 与后端（lightpanda 通道）
pwsh ./bin/test.ps1 mock-site -Dmock.site.port=18080
$env:BROWSER4_SERVER_OPTS = '-Dbrowser.channel=lightpanda'

# 1. 能力探针：N=1/2/4/8 并发标签页（会自动起 WSL 中继）
pwsh bin/tests/lightpanda/probe-lightpanda-tabs.ps1 -Out target/probe/lightpanda-tabs

# 2. L0 逐阶段对比（chrome 先跑，lightpanda 失败只记录）
pwsh bin/tests/lightpanda/run-channel-comparison.ps1 -RunId lp-l0-2 -Stages smoke,core,interaction,boundary

# 2b. 只跑 interaction 阶段（脚本会把测试夹具的 host 设为 WSL 网关、端口固定 18081；
#     lightpanda 单通道验证也可直接 mvnw，但需带 -Dbrowser4.test.fixture.host/-port）
pwsh bin/tests/lightpanda/run-channel-comparison.ps1 -Stage interaction -Out target/comparison/lp-interaction-fix

# 3. 产品路径吞吐（小规模先验证路径，再 ABBA 全量）
pwsh bin/tests/lightpanda/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 16 -Concurrency 4 -Waves 4 -Out target/throughput/lp-small
pwsh bin/tests/lightpanda/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder chrome-first   -Out target/throughput/lp-full-cf
pwsh bin/tests/lightpanda/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder lightpanda-first -Out target/throughput/lp-full-lf

# 真实外部站点小批（L5 产品链路）：-Seeds 为提前探测过的 URL 列表（每行一个）；WSL 直连公网，
# 不启动 MockSite relay、不做站点专用预热；结果只作内容/稳定性统计，不用于吞吐排名
pwsh bin/tests/lightpanda/run-swarm-throughput.ps1 -Arm both -Site custom -Seeds target/seeds/real-sites.txt -Pages 4 -Concurrency 4 -Waves 1 -Out target/throughput/l5-custom-lp

# 4. 公平计时（fair stage 在 lightpanda 上仅剩 #12/#13 两个引擎缺口失败；-ModuleOnly 需先 install 依赖链一次）
pwsh bin/tests/lightpanda/run-fair-comparison.ps1 -Rounds 3 -Warmup 1 -ModuleOnly

# 5. 最小回归
pwsh bin/tests/lightpanda/run-lightpanda-regression.ps1
```

注意事项：

- `lightpanda --version` 不工作，用 `lightpanda version`；Windows 上的 `lightpanda.EXE` 是 227 KB 的 **WSL shim**，真实引擎跑在 WSL 内。
- lightpanda shim 会把 `127.0.0.1` 改写成 `0.0.0.0`（通配绑定告警，无害）。
- lightpanda **不需要** `-Dmoli.block-private-networks=false`——relay 让目标看起来是本地。
- `-Dbrowser4.test.fixture.host` / `-Dbrowser4.test.fixture.port`：仅 `MCPToolControllerE2ETest.FixtureServer` 读取，不传时保持 `127.0.0.1` + 临时端口（默认不变）。lightpanda 在 WSL 内无法访问 Windows `127.0.0.1`，脚本自动取 `Get-WslHostGateway` 并固定端口 18081；不能用 `0.0.0.0` 绑定（与 WSL localhost 转发占用的 Windows `127.0.0.1:18081` 冲突）。
- `build-runtime-bundle.ps1` 在后端运行时会因 bundle 目录被锁而失败，必须 `b4w.ps1 stop` 后再构建；构建后核对 `plugins/browser4-browser-lightpanda-*.jar` 的 mtime。dev 模式的 bundle 失效检测不覆盖模块源码变更，实测前先确认插件 jar 时间戳，必要时 `build-runtime-bundle.ps1 -Force`。
- 原始数据落在 `target/` 下（git-ignored），不在本目录。

## 新增一条差异记录

1. 先在 Chrome 上跑同一命令拿到对照值（同一页面、同一参数、同一批次规模）；
2. 再在 lightpanda 上跑，记录两侧的失败计数、墙钟、日志关键行；
3. 归属判断写成 `引擎差异` / `产品侧路径差异` / `待区分`，不要跳过；
4. 追加到上表，并注明测试对象版本与日期；
5. 若加了 compat 补丁，状态列写明补丁位置，并在补丁 KDoc 里引用同一条现象；补丁必须放在 `ai.platon.pulsar.browser.compat.patch.lightpanda` 包下（见 AGENTS.md「Browser-specific compatibility code」），核心代码不得出现 `if (browser is Lightpanda)` 分支。
