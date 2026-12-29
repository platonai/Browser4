# moli 通道验证与对比工具

本目录存放 moli（非 Chromium 引擎）通道的验证脚本，以及 moli 与 Chrome 行为差异的记录。
脚本按用途分为四类：能力探针、回归、逐阶段对比、性能对比。

## 迁移说明（临时位置）

`bin/tests/moli/` 目前是这套 N 臂对比脚本的**临时位置**：仓库里还有未关闭的 issue，外部文档与脚本也按现路径引用它们，
所以本轮**不删除、不搬迁**本目录下的任何脚本（`engines.psd1`、`engine-harness.ps1`、`run-channel-comparison.ps1`、
`summarize-channel-comparison.ps1`、`run-fair-comparison.ps1`、`run-swarm-throughput.ps1`、stage 目录与探针/回归脚本）。

这些脚本的内容已经与具体引擎无关——引擎差异只落在 `engines.psd1` 的描述项里——后续会整体迁移到通用的多引擎 harness 目录。
迁移时需同步更新引用方：`bin/tests/lightpanda/` 下的转发包装器、`docs-dev/copilot/` 下的测试记录，以及 `skills/` 中的相关文档。

## 脚本

| 脚本 | 用途 |
|---|---|
| `moli-cdp.ps1` | 共享 CDP 工具库（端口、就绪等待、命令发送、进程树 RSS），被 `run-swarm-throughput.ps1` dot-source |
| `probe-moli-tabs.ps1` | 单进程 N=1/2/4/8 标签页并发探针；默认按 `document.body.innerText` 非空判定，传 `-ContentSelector` 时按内容选择器命中判定；输出 `tabs.json`/`tabs.md`。`-Targets` 为 `[string[]]` 且支持逗号分隔，`pwsh -File … -Targets 1,2,4,8` 与 `-Command` 传数组均可；Chrome 腿同构探针对应 `bin/tests/chrome/probe-chrome-tabs.ps1`（同一 schema，`connectionMode=browser-ws-plus-per-tab-page-ws`） |
| `run-moli-regression.ps1` | moli 最小回归集（插件冒烟 + 3 个 REST 用例），强制 `-Dbrowser.channel=moli` |
| `run-channel-comparison.ps1` | N 臂逐阶段采集器：`-Arms chrome,moli,lightpanda`（`-Baseline` 默认 chrome，先跑且失败即中止；其余臂失败只记录）。缺二进制的臂会被跳过并写进 `comparison-meta.json`，`-StrictArms` 改为直接失败；两臂简写 `-Candidate` 保留；`-RunId` 指定输出目录名；`engines.psd1` 中带 `WslFixture` 的臂会启用 WSL relay 并把 MockSite/fixture 固定到宿主 gateway |
| `engines.psd1` | 引擎描述清单：每通道的二进制探测、安装提示、额外 `-D` 参数（如 moli 的 `block-private-networks`）、版本命令、能力声明、RSS 采样用的进程名（`ProcessName`）与是否跑在 WSL 内（`WslFixture`）；无条目的通道按通用 Chromium 通道运行 |
| `engine-harness.ps1` | 被三个 harness 脚本 dot-source 的共享层：引擎描述查找、能力格式化、二进制探测与臂跳过（`Resolve-ComparisonArms`）、WSL relay 与宿主 gateway、按轮次轮转臂顺序（`Get-RotatedArms`）、引擎进程名（`Get-EngineProcessName`） |
| `channel-comparison-stages.psd1` | 上面的 stage 目录（smoke/core/interaction/swarm/boundary/fair/throughput） |
| `summarize-channel-comparison.ps1` | 按 `classname#name` 对齐 N 臂的 Surefire 结果，输出逐用例状态矩阵、相对 baseline 的耗时比与判定（`SAME-PASS` / `ARM-FAIL` / `ARM-SKIP` / `BASELINE-*` / `BOTH-FAIL`；两臂旧报告仍用 `CANDIDATE-*`），写 `comparison.json`/`comparison.md` |
| `run-fair-comparison.ps1` | N 臂公平计时：`-Arms chrome,moli,lightpanda`；丢弃 warmup、按轮次轮转臂顺序（round k 从第 k mod N 个臂开始）、只取 Surefire 用例耗时；skipped 不计入通过也不计入计时；每臂按描述清单的进程名采样 RSS（total/renderer/browser 三档），无宿主进程的臂（WSL 内引擎）记为 `unsupported` 而非空值；`fair-metrics.json` 输出 `totals.byArm` 与逐用例 `ratios` 表，两臂 chrome/moli 时仍写 `moliOverChrome` 等旧字段 |
| `run-swarm-throughput.ps1` | N 臂吞吐对比：`-Arms chrome,moli,lightpanda`（`-Arm both` 仍等价于 `chrome,moli`，`-ArmOrder <arm>-first` 决定先跑哪个臂）；走产品路径（`swarm create`/`submit`），记录 requested 与 effective 形状、真实在飞峰值、任务跨度（任务时间戳）、三档 RSS、整机/后端 CPU、MockSite 延迟与 JVM GC（每臂一个 `jstat -gc -t <后端pid> 2000` 进程，写 `<arm>-wave-gc.txt` 并汇总到 `throughput.json` 的 `Gc*` 字段与 md GC 表）；`throughput.json` 的 `arms` 按通道给出每臂结果（`chrome`/`moli` 旧键保留）；`-Site mock\|amazon\|custom`，`custom` 用 `-Seeds` 指定真实站点 URL 文件；`-ServerOpts` 默认取各臂描述清单里的 `-D` 参数 |

## 差异报告原则

**moli 与 Chrome 任何行为不一致的地方都必须单独报告，不得只靠 compat 补丁静默消化。**
compat 补丁的作用是让产品可用，不是让差异消失：补丁生效本身就是「引擎缺少某项 Chromium 语义」的证据。

每条差异必须给出：

1. **现象**：观察到什么，而不是推测什么；
2. **两侧实测值**：同一命令、同一页面、同一参数下的 moli 与 Chrome 结果；
3. **复现命令**：能独立重跑的最小命令；
4. **归属判断**：`引擎差异` / `产品侧路径差异` / `待区分`——未验证的推断不得写成结论。

归属为「待区分」时，必须先设计判别实验再改代码；不要先用补丁把症状盖住。

差异按四类归档：命令支持（CDP 方法是否实现）、事件字段（事件 schema 是否完整）、
realm/context 语义（求值落在哪个世界）、时序与重试（就绪判据、超时、重试预算）。

## 已探明差异

测试对象：moli 1.1.32，MockSite（`localhost:18080`），2026-12-22 ～ 12-23。

| # | 现象 | moli 实测 | Chrome 实测 | 归属 | 状态 |
|---|---|---|---|---|---|
| 1 | 不携带 `contextId` 的 `Runtime.evaluate` 求值不到 `__pulsar_utils__`，就绪探针 `waitForReady()` 每轮抛 `ReferenceError`，60 轮≈75 s 后超时，被判为 PRIVACY 重试，重试预算 4 次耗尽 → 408 | 8 页 swarm 批次：7 680 次 `ReferenceError`（21:33:05–21:40:15），32 次就绪超时（8×4），28 次 privacy leak，8 次 `retry budget exhausted`；首个任务完成于 453 s，8/8 于 497 s | 同参数 160 页：0 次 `ReferenceError`，160/160 完成，228.4 s | **待区分**（可能是引擎 world 解析差异，也可能是「驱动未注册 isolated world 就求值」的产品侧路径缺陷——Chrome 臂恰好都带了 `contextId`，未暴露） | compat 层改道 + 补注入：`MoliRuntimeInjectionPatch` / `MoliRuntimeInjectionTransport` |
| 2 | `PUT /json/close/{id}` 未实现 | 返回 405，标签页仍留在 `/json/list`，重试报 "tab still exists" | 正常关闭 | 引擎差异 | compat 用 `Target.closeTarget` 兜底（`MoliChromeService.closeTab`） |
| 3 | `Network.requestWillBeSent` 缺 `request.initialPriority` | 缺字段 | 有字段 | 引擎差异 | 基库事件解码丢弃该事件；compat 在 transport 层补齐（`MoliCdpEventPatch`） |
| 4 | `Runtime.callFunctionOn` 在主 frame realm 编译函数 | 函数内 `this instanceof HTMLElement` 恒为 false，iframe 内 click 静默无效 | 按元素自身 realm 编译 | 引擎差异 | compat 改写为 `this.ownerDocument.defaultView.HTMLElement`（`MoliCdpCommandPatch`） |
| 5 | 吞吐差异（#1 的症状，单独计量） | 160 页单波：86 完成 / 3 失败 / **71 pending**，1810 s 超时截断，2.9 页/分 | 160 页单波：160/160，228.4 s，**42.0 页/分** | 症状，指向 #1 | 见下方 2026-12-23 更新 |
| 6 | 单页成本与批次成本不一致 | 单页 `crawl`：**6–7 s/页**；swarm 批次：4 页 451 s、8 页 447–497 s、160 页首个完成 423 s——与页数无关的固定开销 | 同类批次开销约 45 s | **待区分**（同样指向 #1：固定开销 ≈ 4 次 × 75 s 探针超时） | 同上 |
| 7 | 进程与内存模型 | 同 160 页、32 并发的峰值 RSS **0.70 GiB / 4 进程**；renderer 档不适用（进程内渲染） | **16.9 GiB / 247 进程**；renderer 档 14.9 GiB / 227 进程，browser/UI 档 783 MiB / 4 进程 | **引擎架构差异，非缺陷**：页面渲染内存差约 21×，但 browser 主进程基线接近（≈176 vs ≈194 MiB/进程），差距来自「每标签页一渲染进程」 | 三次测量稳定（692 / 702 / 705 MiB vs 16.9–17.0 GiB） |
| 8 | 任务注册丢失：`swarm submit` 退出码 0，但批次只登记 152–159/160 个任务；缺失任务既不是 failed 也不是 pending，`swarm list` 的 total 随之缩小 | 4 次实测：`tf-moli-wave-01-001100` 158/160、`tf-chrome-wave-01-001659` 159/160、`tf-moli-wave-01-011032` 159/160、`tf-chrome-wave-01-011608` **152/160** | chrome 臂同样出现（159/160、152/160） | **产品侧缺陷，与引擎无关**（丢失率 0.6%–5%，两臂都有） | 脚本改为以**种子页数**为分母校验 `unaccounted`，非 0 直接抛错并保留原始 list；结论见 `docs-dev/copilot/moli-vs-chrome-throughput-comparison-2026-12-23.md` |
| 9 | 浏览器级 CDP socket 断开后，**引擎进程照旧活着、照旧占着 profile 锁**，而 `NonChromiumBrowser` 的回收判据 `isClosed \|\| !isActive` 把 `Active,Disconnected` 当成"还活着" | 断连后 pid 仍存活（CPU 0 s、49 MiB）、`/json/version` 返回 200、`/json/list` 里页面还在，另开一条浏览器级 WS 可立刻 `Target.getTargets` | Chrome 路径靠 `attachPublishedBrowser` 复用已发布端点，不会陷入"再拉一个" | **产品侧缺陷（通用非 Chromium 路径）** | 已修：watcher 每 2 s 做一次真实探活（`Browser.getVersion`），连续 2 次失败即回收引擎释放锁；`onClose`/`onError` 提到 INFO 并带 status/reason |
| 10 | moli 对 `--profile-dir` 是**排他锁**，同一 profile 第二个 `moli serve` 立刻 `exit 1`；工厂丢弃子进程控制台，于是只剩 `did not become ready within 15s` | 手工复现：`Error: browser profile '<dir>' is already locked by '<dir>\moli-profile.lock'`，退出码 1；硬杀后同 profile 重启 502 ms 就绪 | Chrome 复用同一进程，不会出现该错误 | **引擎差异 + 产品侧诊断缺陷** | 已修：子进程控制台写入 `<profile>/browser4-engine-console.log`；端口等待在子进程非 0 退出时立即失败并把退出码 + 控制台尾部塞进异常 |
| 11 | 单 socket 共享一条 CDP 连接：Browser4 在读线程上同步投递帧，工具协程就地恢复后等待同步方法，与"等待响应的持有锁线程"互等 → **死锁**，整机所有 CDP 命令静默卡住 | 线程转储：读线程 `BLOCKED` 在 `PulsarBrowser.healthy()` 监视器；持有者卡在 `Target.closeTarget` 等响应 | Chrome 每页一条 socket、各有读线程，同类问题只影响单页，不会全局卡死 | **产品侧缺陷（通用单 socket 传输）** | 已修：每通道独立投递线程，读线程只解析与路由 |

2026-12-23 更新（归因更正）：刷新 runtime bundle 后 #5/#6 症状消失——moli 160 页
160/160、任务跨度 101–103 s、79–90 页/分；chrome 同参数 105–107 s、86–90 页/分。
旧 bundle 构建于 12-18，落后源码 4 天；**基库始终是 4.11.36，未升级**，因此
「较新基库带来提升」的说法不成立。最相关的源码差异是 12-20 的 `d9bc7d3351`
（等待驱动上限 `browser.task.wait.max`、privacy-context 重试加固），但**未做受控
bisect 验证**，归属仍为「待区分」。`MoliRuntimeInjectionTransport` 的改道分支在
真实批次中命中 **0 次**（日志 0 条 routing），说明它在这套依赖上未被触发，属降级
组合的防御网，由 `MoliRuntimeInjectionTransportTest` 强制覆盖。

已知但尚未验证的怀疑项（未列入上表，验证后再补）：HTTP 状态码（`mainResponseStatus`）可用性、
`Page.addScriptToEvaluateOnNewDocument` 是否真正生效、`Page.createIsolatedWorld` 的 world 复用语义。

### E1 判别实验：`--http-max-host-connections` 6 vs 32（2026-12-28，moli 1.1.37 / Windows）

moli 团队在 [lexmount/moli#7174](https://github.com/lexmount/moli/issues/7174) 的受控实验（200 ms
服务端延迟、4 进程 × 8 tab）证明连接池会把同主机 8 个请求压成两波，因此这里按他们请求的形状
重跑：Windows 11、moli 1.1.37、MockSite、B 档（`-Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`
+ `-LoadOptions '-scrollCount 0 -requireNotBlank'`）、4 上下文 × 8 tab、160 页单波、实测在飞 32/32、ABBA 换序。
引擎侧通过新增的 `moli.http-max-host-connections` 配置键透传（`MoliBinaryResolverStartCommandTest` 锁定）。

| 臂 | 任务跨度 | 单页中位 | `navigate` p50 | `totalMs` p50 | 起跑速率 | 峰值 RSS / 进程 |
|---|---|---|---|---|---|---|
| moli 默认（6/主机）r1 | 28 s | 5 s | 603 ms | 4 631 ms | 5.7 页/s | 609 MiB / 4 |
| moli `32`/主机 r1 | 27 s | 5 s | 680 ms | 4 830 ms | 5.9 页/s | 598 MiB / 4 |
| moli `32`/主机 r2 | 27 s | 5 s | 623 ms | 4 637 ms | 5.9 页/s | — |
| moli 默认（6/主机）r2 | 26 s | 4 s | 463 ms | 4 326 ms | 6.2 页/s | — |
| moli 32 上下文 × 1 tab（同 32 总并发） | 29 s | 5 s | 708 ms | 4 656 ms | 6.4 页/s | 32 进程 |
| Chrome 159（对照） | 27 s | 4 s | 150 ms | 4 605 ms | 5.9 页/s | 17 067 MiB / 248 |

结论（归属）：**`6` → `32` 对 `navigate`、跨度、起跑速率均无改善（`navigate` 反而略高）**，
与 moli 在 macOS 产品路径上的结论一致；连接池不是「同 profile 多 tab」成本的决定项。
**「同 profile 渲染串行」在本轮数据里不成立**：同 32 总并发下 32 上下文 × 1 tab 的 `navigate`
p50 是 708 ms，而 4 上下文 × 8 tab 是 463–680 ms —— 每 profile 多 tab 反而更快，1.1.32 时期
「32×1 = 165 ms vs 4×8 = 734 ms」的形状差在 1.1.37 上未能复现。
`navigate` 仍是 Chrome 的 3–4.5 倍（463–708 ms vs 150 ms），但它只占单页成本约 10–15%，
端到端吞吐已无差距（26–29 s vs 27 s），故 1.1.32 时期「起跑速率低 27–31%」在 1.1.37 上未复现。
C 档（`-MoliTopology parallel-tabs`，4 进程 × 8 tab、160 页）为 28.5 s / 336.8 页/分；逐页 `seconds`
p50 1.94 s，但这个值包含脚本单客户端每 150 ms 一轮、对 32 个页面串行 `Runtime.evaluate` 的检测延迟，
**不能当作引擎加载延迟**。直接量引擎的是 `probe-moli-tabs.ps1`：同一 profile 内 1 tab p50 0.04 s、
8 tab p50 0.06 s（「内容就绪」口径），即 8 tab 时看不到串行化；但它与产品路径的 `navigate`（stop watch
到 load 事件）不是同一口径，两者不可互换。

### 同夹具 A/B：moli 自己的 `probe-profile-tabs.py`（2026-12-29，Windows）

用 moli PR [#7175](https://github.com/lexmount/moli/pull/7175) 的夹具（single-profile、tabs=8、rounds=10，
每格为单页加载 / 整波中位毫秒）在 Windows 重跑，与他们的 Linux 数字对齐：

| 负载 | 本机默认 6 | 本机 `32` | moli Linux（默认 / 32） |
|---|---|---|---|
| 立即响应 | 20.4 / 24.6 | 20.5 / 25.9 | 21.1 / 21.8 |
| 200 ms 延迟 | 222.2 / 422.8 | 223.9 / 229.9 | 411.7 / 220.9 |
| 150 ms 内联 JS | 170.3 / 175.3 | 169.6 / 175.0 | 170.9 / 171.5 |

三行都落在他们 Linux 的同一区间内（200 ms 延迟臂的差别就是「6 连接两波 vs 32 连接一波」）。
配合下面三条，`navigate` 残差可以定位到我们产品路径里 `driver.navigate()` 的**完成信号**，
而不是引擎加载：

- MockSite 商品页只有 1 张图、无脚本无样式（10 KB），排除「多资源把 load 事件拖后」；
- 裸 CDP 内容就绪：moli 1 tab 0.04 s / 8 tab 0.06 s；加 `--layout` 后 0.12 s / 0.22 s；
  Chrome 同页 1 tab 0.17 s / 8 tab 0.45 s —— moli 的内容就绪比 Chrome 更快，产品路径 `navigate` 却慢 3–4.5 倍；
- 关掉 `--layout`（`-Dmoli.layout=false`）后产品路径反而更差（`navigate` p50 1 101 ms、单页 7 s、跨度 36 s），
  所以这不是布局成本，且 `--layout` 默认必须保留。

**CDP 导航时间线**（MockSite 商品页，带 `--layout`，`Page.navigate` 发出 → 各事件，中位毫秒）：

| 引擎 | tab | `navigate` 响应 | frameNavigated | domContent | load | frameStoppedLoading |
|---|---:|---:|---:|---:|---:|---:|
| moli 1.1.37 | 1 | 12 | 15 | 18 | 19 | 19 |
| moli 1.1.37 | 8 | 44 | 46 | 125 | 125 | 125 |
| Chrome 159 | 1+8 | 34 | 61 | 69 | 87 | 87 |

moli 的整条生命周期比 Chrome **更快**（19 / 125 ms 对 61–87 ms），可产品路径里 moli 的 `navigate`
是 463–708 ms、Chrome 是 150 ms —— 所以那 ~500 ms 既不在引擎加载、也不在任何导航事件上。

**导航后的 CDP 记账**（同样页面，moli 1 / 8 tab 中位毫秒；全部命令都是亚毫秒到几毫秒）：

| 调用 | 1 tab | 8 tab |
|---|---:|---:|
| `Target.createTarget` / `attachToTarget` | 2.0 / 0.3 | 4.0 / 0.6 |
| `Page/Runtime/DOM/Network/Log/Accessibility/CSS.enable` | ≤2.3 | ≤3.9 |
| `Page.navigate` 响应 | 4.9 | 36.8 |
| 到 `loadEventFired` | 16.7 | 144.1 |
| `Runtime.evaluate(readyState)` / `DOM.getDocument` | 0.6 / 0.9 | 0.7 / 0.9 |

domain 使能与首次求值都不是瓶颈。因此残差落在基类 `PulsarWebDriver.navigate`（兄弟目录
`browser4base/pulsar-core/pulsar-browser`）内部，下一步要么在 `super.navigate(entry)` 前后加分段计时，
要么补测 `Runtime.executionContextCreated` / `Page.lifecycleEvent(networkIdle)` 这类我们尚未打点的事件。

**基类 navigate 的每导航固定工作**（`navigateInvaded`：设备指标覆盖 → 注入 page-world 脚本 →
`Network.enable` → `Page.navigate`；主帧导航后重建 isolated world 并重新注入 runtime）：

| 步骤 | moli 实测 |
|---|---:|
| `Emulation.setDeviceMetricsOverride` | 0.3 ms |
| `Page.addScriptToEvaluateOnNewDocument`（263 KB 真实 bundle） | 3.0 ms |
| `Network.setCacheDisabled` | 0.2 ms |
| `Page.navigate` 响应 | 10.0 ms |
| `Page.createIsolatedWorld` | 1.8 ms |
| `Runtime.evaluate`（263 KB bundle） | 9.9 ms |
| `Runtime.evaluate(typeof __pulsar_utils__)` | 0.5 ms |

合计约 25 ms，仍然解释不了 500 ms。剩下来源只有 RPC/调度层（`rpc.invokeOnPage` 的重试与排队）
或 navigate 之外的页面获取，需要用进程内分段计时才能定位 —— 外置探针到此为止。

**B 档单页耗时构成**（160 页中位毫秒，`-Dmoli.layout=false` 那轮，日志字段原值）：
`totalMs 6360 = poolWaitMs 29 + navigateMs 1101 + settleMs 1401 + fixedWaitMs 2155 + captureMs 362 + postProcessMs 54`。
固定等待与 settle 才是单页主体（都和引擎无关，两个引擎一致），`navigateMs` 只占 10–25%；
日志里没有任何重试/退避记录（`retrying` / `slip-up` 均为 0 行），所以 200 ms 退避重试也被排除。

这两个大头都已定位到具体来源，且都不是引擎问题：

- `settleMs ≈ 1.4 s` = `waitForNetworkIdle`：先等 `isNetworkActivityIdle(1000)`（网络静默 1 s），
  再按 `NETWORK_IDLE_POLL_MS = 200` 轮询 —— 下限就是 1.0–1.2 s
  （`InteractiveBrowserEmulator.kt:1207-1220, 1403-1405`）。
- `fixedWaitMs`（`SETTLE_END` → `FIXED_WAIT_END`）= 传入的 `-waitAfterLoad` **加约 1.6 s 常量**。
  单页串行实测（moli 1.1.37、MockSite 商品页、`-scrollCount 0`、`swarm submit --url … --wait`，2026-12-29）：

  | `-waitAfterLoad` | 未传（0） | 500 ms | 1 s | 2 s | 4 s |
  |---|---:|---:|---:|---:|---:|
  | `fixedWaitMs` | 1604 / 1638 | 2101 | 3155 | 4181 / 4167 | 5587 |

  斜率是 1:1，所以 A 档那 2.2 s 的主体确实是脚本默认的 2 s 观察窗
  （`run-swarm-throughput.ps1:140`），不是产品开销。`-scrollCount` 不是这一段的来源：
  同一命令下 `0` / `1` / `3` 的 `fixedWaitMs` 分别是 1625 / 1625 / 1623。
- 残余的约 1.6 s **尚未归因**（待区分，暂按产品侧、与引擎无关处理）。区间内
  （`InteractiveBrowserEmulator.kt:954-992`）只剩 `emit1(willScroll)` / `emit1(didScroll)`
  与三个空选项分支（`clickBeforeCapture` 空、`waitAfterLoad` 0、`requireNotBlank` 空）；
  该路径上 `page.browseEventHandlers` 为 null（`options.rawEvent` 未设置），
  插件挂载点只注册 `onDocumentSteady`，静态阅读解释不了这 1.6 s —— 需要在
  `SETTLE_END` 与 `FIXED_WAIT_END` 之间再加一个 `SCROLL_END` 分段标记（诊断模式才打点，
  未开诊断零开销）才能定位。
- 跨引擎：12-27 基线里的 384 行 diag（chrome + moli 两臂混合，均为 `-waitAfterLoad PT2S`）
  `fixedWaitMs` 落在 3.5–5.0 s（中位约 3.9 s），两臂同一区间 → 这一段与引擎选择无关。

所以单页 6.36 s 里约 3.2 s 是「静默窗口 + 观察窗 + 上表常量」，与 moli / Chrome 无关，
这解释了吞吐为何持平；引擎侧的可比下限要用 `-waitAfterLoad 0s -scrollCount 0` 重测才看得到
（按上表，此时单页仍有约 3.1 s：导航 0.17 + settle 1.1 + 常量 1.6 + 捕获 0.15）。






### E1-B 三版本回溯：1.1.28 / 1.1.32 / 1.1.37（同日同夹具，2026-12-29）

同一 `probe-profile-tabs.py`（tabs=8、rounds=10、单 profile）只换二进制重跑，每格仍是
「单页加载 / 整波」中位毫秒，`默认` 即 moli 默认 6 连接/主机：

| 负载 | 版本 | 默认 6 | `32` |
|---|---|---:|---:|
| 立即响应 | 1.1.28 | 30.6 / 36.8 | 28.9 / 34.0 |
| 立即响应 | 1.1.32 | 25.9 / 30.7 | 20.8 / 25.4 |
| 立即响应 | 1.1.37 | 21.4 / 26.6 | 23.7 / 29.9 |
| 200 ms 延迟 | 1.1.28 | 228.7 / 424.4 | 232.0 / 238.7 |
| 200 ms 延迟 | 1.1.32 | 228.9 / 426.0 | 230.4 / 237.0 |
| 200 ms 延迟 | 1.1.37 | 221.9 / 419.8 | 222.9 / 229.4 |
| 150 ms 内联 JS | 1.1.28 | 175.1 / 180.5 | 177.1 / 182.5 |
| 150 ms 内联 JS | 1.1.32 | 177.3 / 181.4 | 178.3 / 183.7 |
| 150 ms 内联 JS | 1.1.37 | 171.9 / 177.2 | 172.6 / 177.3 |

结论：

- **「6 连接把 8 个请求压成两波」在三个版本上完全一致**：默认臂 200 ms 负载的整波落在
  419.8–426.0 ms，`32` 臂 229.4–238.7 ms。这不是 1.1.37 才有的行为，也不是回归，是连接池语义本身。
- 1.1.28 → 1.1.37 只是小幅改善（立即响应臂单页 30.6 → 21.4 ms、200 ms 臂 228.7 → 221.9 ms、
  150 ms JS 臂 175.1 → 171.9 ms），没有数量级变化 —— 所以产品路径上那 ~500 ms 的 `navigate`
  残差与版本无关，不需要再按版本追。
- 复现前提有两个版本漂移：1.1.28 的 `serve` **没有** `--lazy`（报
  `unexpected argument '--lazy' found`，提示 `--layout`），其默认即「不构建布局/绘制」，
  因此 1.1.28 腿等价地不加任何布局开关，1.1.32+ 必须带 `--lazy`；另外该 PR 的
  `moli_benchmark/sampling.py` 在 `clock_ticks_evidence()` 里直接调 `os.sysconf`，
  Windows 上会 `AttributeError`，本地临时改成 `hasattr(os, "sysconf")` 兜底后才跑通（夹具口径未变）。

### capture 随页面体积的曲线（MockSite `?kb=` 夹具，2026-12-29）

MockSite 原有页面的 HTML 全挤在 10–16 KB（商品页 10.4 KB、`/ec` 15.9 KB、分类页 12–13.4 KB），
体积差不到 1.5 倍，测不出斜率。为此新增夹具 [SizeFixtureController.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-tests/pulsar-tests-common/src/main/kotlin/ai/platon/pulsar/test/server/fixture/SizeFixtureController.kt)：
`GET /generated/size?kb=N` 返回体积恰为 N KB 的确定性文档（固定头部 + 等长行重复，`#productTitle` 供质量闸门使用，
不引用任何外部资源，所以 load 事件只取决于文档本身）。

测量走产品路径（`swarm submit --url … --load-options '-scrollCount 0' --refresh --wait`，后端
`-Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`），每个体积跑 2 次取中位，两臂各重启一次后端：

| HTML | capture（moli / Chrome） | settle（moli / Chrome） | 单页 total（moli / Chrome） |
|---:|---:|---:|---:|
| 10 KB | 292 / 104 ms | 1 154 / 1 116 ms | 3 974 / 5 583 ms |
| 50 KB | 961 / 51 ms | 1 518 / 1 065 ms | 4 984 / 3 339 ms |
| 200 KB | 3 641 / 165 ms | 2 841 / 1 106 ms | 9 404 / 3 817 ms |
| 800 KB | 13 792 / 530 ms | 8 399 / 1 469 ms | 28 288 / 5 240 ms |
| 2 MB | 36 527 / 1 505 ms | 19 718 / 2 030 ms | 67 771 / 9 126 ms |

结论：

- **moli 的 capture 与 settle 都随文档体积线性增长**：capture 约 18 ms/KB、settle 约 10 ms/KB；
  Chrome 的斜率约 0.75 ms/KB 与 0.5 ms/KB，差 24× 与 10×。
- **10 KB 时两者只差约 0.2 s**，所以此前基于 MockSite 的 160 页对比得出「两臂端到端持平」，
  只在 ~10 KB 文档上成立，**不能外推到真实页面**（真实列表/详情页常见 100–500 KB，
  按曲线 moli 单页 capture 会是 2–9 s）。
- 2 MB 文档 moli 单页 67.8 s、Chrome 8.7 s（7.8×）；其中 capture 36.5 vs 1.5 s（24×）、
  settle 19.7 vs 2.0 s（10×）。
- 归属：**已定位（引擎侧大 DOM 布局查询）**，两个判别实验见下两小节。

**裸 CDP 大字符串对比（2026-12-29，排除「引擎搬运慢」这一项）**：直接用裸 CDP 连两个引擎
（moli `serve -p … --lazy`；Chrome `--headless=new --remote-debugging-port`），同一夹具页面，
每格为 2 次中位毫秒（探针：`%TEMP%\moli-fixture\raw-cdp-bigstring.mjs`）：

| HTML | 引擎 | 小命令基线（`document.title`） | `DOM.getOuterHTML` | `Runtime.evaluate`（`returnByValue`） |
|---:|---|---:|---:|---:|
| 10 KB | moli 1.1.37 | 12.3 | 3.8 | 3.1 |
| 10 KB | Chrome 159 | 3.4 | 4.6 | 3.5 |
| 200 KB | moli 1.1.37 | 11.2 | 32.4 | 11.8 |
| 200 KB | Chrome 159 | 33.5 | 18.9 | 14.6 |
| 2 MB | moli 1.1.37 | 16.5 | 83.8 | 88.4 |
| 2 MB | Chrome 159 | 292.0 | 123.6 | 452.8 |

结论（归属更新）：**大字符串的引擎侧搬运不是瓶颈** —— 2 MB 文档上 moli 用 84–88 ms，
Chrome 用 124–453 ms，moli 反而更快。所以 capture 那 24× 的差距不能归给「moli 传大字符串慢」。

**capture 内部拆分（同日同夹具，moli vs Chrome，两次实测毫秒）**：diag 行新增
`runtimeMs`（运行时检查 + meta links）/ `steadyMs`（`documentSteady` 插件处理器）/
`lenMs`（`getOriginalContentLength`）/ `featuresMs`（`computeDocumentFeatures`）：

| HTML | 引擎 | capture | runtime | steady | len | features |
|---:|---|---:|---:|---:|---:|---:|
| 200 KB | moli 1.1.37 | 3 378 / 3 589 | 14 / 11 | 18 / 0 | 10 / 7 | **3 334 / 3 570** |
| 200 KB | Chrome 159 | 239 / 141 | 6 / 9 | 14 / 0 | 4 / 5 | **215 / 127** |
| 2 MB | moli 1.1.37 | 34 844 / 35 406 | 21 / 20 | 0 / 0 | 32 / 36 | **34 789 / 35 348** |
| 2 MB | Chrome 159 | 1 473 / 1 602 | 5 / 4 | 0 / 0 | 9 / 10 | **1 459 / 1 587** |

`computeDocumentFeatures` 只是一条 `Runtime.evaluate("__pulsar_utils__.compute()")`，其余三段都是几十毫秒，
所以那 36 s 全部落在这一条 JS 上 —— 「往返次数 × 单命令延迟」的假设同样排除。

**裸 CDP 重 JS 对比（同页面、无 Browser4 代码在路径上，2 次中位毫秒，探针 `%TEMP%\moli-fixture\raw-cdp-heavy-js.mjs`）**：
三条表达式都返回小值，排除结果传输的影响；`layout` 逐元素 `getBoundingClientRect()`：

| HTML | 引擎 | `plain`（只遍历） | `layout`（逐元素布局） | `stringify`（布局 + JSON） |
|---:|---|---:|---:|---:|
| 200 KB | moli 1.1.37 | 39.5 | 508.1 | 103.2 |
| 200 KB | Chrome 159 | 5.3 | 26.0 | 32.5 |
| 2 MB | moli 1.1.37 | 338.7 | 4 978.5 | 957.0 |
| 2 MB | Chrome 159 | 56.8 | 498.4 | 468.2 |

归属结论：**moli 在大 DOM 上的逐元素布局查询比 Chrome 慢 10–19.5×**
（`layout` 臂 508 vs 26 ms、4 978 vs 498 ms；纯遍历只差 6–7.5×）。
`__pulsar_utils__.compute()` 每个元素要读多个包围盒（`x y w h`，见
`InteractiveBrowserEmulator.kt` capture 段注释），于是引擎侧的布局差距被放大成 `featuresMs` 的 20×。
即：**引擎差异（moli 的按需布局/布局读取更慢）+ 我们的 features JS 每元素多次布局读取**，
既不是 CDP 传输，也不是往返次数。

### B 档 3 个批量交互用例的失败链（已修，2026-12-23）

`testCommandBatchFormSubmission` / `testCommandBatchStatefulFocusAndMouseFlow` /
`testCommandBatchInteractiveFlow` 在 moli 臂曾稳定失败（190.4 s / 153.9 s / 192 s，Chrome 同用例 3–6 s）。
单跑复现、`moli before: 0 / after: 0`，与历史残留进程无关。根因分三层，逐层修掉：

1. **根因（Browser4 单 socket 路径的死锁）**：`SingleSocketSessionChannel.deliver` 在 WebSocket
   读线程上同步调用消费者；devtools 的响应分发器用 `CompletableDeferred.complete` 唤醒等待中的
   协程，协程在**当前线程**恢复后继续跑工具代码。线程转储现场：
   读线程 `BLOCKED` 在 `PulsarBrowser.healthy()` 的监视器上，而持有该监视器的线程
   （`closeDrivers → closeTab → Target.closeTarget`）正在等一个只有读线程才能送来的响应。
   Chrome 的每页 socket 各自有读线程，所以这个结构性缺陷只在单 socket 的 moli 上致命。
   修复：每条通道一个投递线程（守护线程，顺序不变），读线程只解析与路由。
2. **放大项（30 倍）**：引擎因 profile 锁冲突立刻退出，但工厂丢弃子进程控制台、又不看退出码，
   于是每次失败都空等 15 s 报 `did not become ready within 15s`，上层的步骤级重试把单步放大到 91 s。
   修复：控制台写入 `<profile>/browser4-engine-console.log`；子进程非 0 退出立即失败并带出退出码与控制台尾部。
3. **滞留项**：会话被判死后引擎进程仍存活并占着 profile 锁，替换会话的启动永远被锁挡住。
   修复：watcher 每 2 s 做一次真实探活（`Browser.getVersion`），连续两次失败即回收引擎。

修复后同用例 18.87 s 通过，全部步骤 ok（click 893 ms / snapshot 240 ms / screenshot 63 ms），
`moli before: 0 / after: 0`。

## 测试方法（分层）

加载速度的对比结论必须标明它回答的是哪个问题。同一个实验不能同时回答「用户体感」与「引擎性能」：
产品默认配置下的端到端吞吐，其每页耗时主要由显式等待与 Browser4 流水线构成，分辨率不足以
分辨引擎差异（算术见下文 A 档）。

### 问题与实验的对应

| 待回答的问题 | 实验档位 | 状态 |
|---|---|---|
| Q1 用户按默认配置感知到的速度 | **A** 产品路径 + 默认等待 | 已测，结论仅限此问题 |
| Q2 去掉产品等待后引擎本身快多少 | **B** 关等待，仍走产品路径 | 已测（2026-12-26：公平计时 5+1 见 plan §10.2，L3 吞吐 4 轮 ABBA 见 §10.6） |
| Q3 引擎的容量上限 | **C** 绕过产品链路，裸 CDP | 部分（`probe-moli-tabs.ps1`） |
| Q4 每页耗时花在引擎还是流水线 | **D** 分阶段时间戳 | 未做 |
| Q5 资源成本（内存/进程） | 随 A 档采集 | 已稳定，与等待无关，可直接定论 |
| Q6 两臂是否撞上共同瓶颈 | **E** 并发梯度 + 整机 CPU | 已测（2026-12-26：并发 8/16/32 梯度 + 整机 CPU/MockSite，见 plan §10.8） |

### 档位定义

| 档 | 参数 | 指标 | 适用范围 |
|---|---|---|---|
| **A** 产品默认 | `-scrollCount 1 -waitAfterLoad 2s`，后端不加 diag | 任务跨度、页/分、三档 RSS | 「用户体感」；**不能**用于判断引擎差异 |
| **B** 去等待 | 后端 `-Dbrowser4.diag.skipRpaWait=true`；`-LoadOptions '-scrollCount 0 -requireNotBlank'` | 任务跨度、页/分 | 「引擎成本」；噪声带需重测确定 |
| **C** 引擎上限 | `probe-moli-tabs.ps1` / 裸 CDP | 单页时延、并发标签页上限 | 上界参考，不可与 A/B 同表比较 |
| **D** 分解 | 后端分阶段打点（导航/就绪/解析/落库） | 每页各阶段占比 | 定位剩余耗时的构成；涉及产品代码，需批准 |
| **E** 瓶颈归属 | 并发 32/16/8 各一轮 + 采样整机 CPU、MockSite 延迟 | 吞吐随并发变化 | 判断是否共同撞顶 |

A 档的算术依据：105 s 任务跨度 / 32 槽位 / 160 页 ≈ 每页每槽位 21 s，其中 `-waitAfterLoad 2s`
与 fetch 前 1–10 s 随机等待（均值 ≈5.5 s）合计 ≥36%，引擎占比不足 10%（裸 CDP 0.3–2 s/页）。
引擎即使相差 6 倍，端到端只差约 8%，落在观测噪声（101–109 s）之内。

### 判定规则（事前定好，避免事后解释）

1. **B 档** median 差异需超过噪声带（A 档实测 8% 为初值，B 档重测后修正）才可声称「引擎有性能差异」；
2. **C 档**给出引擎上界；B 档若已接近 C 档，说明产品开销基本消除；
3. **E 档**若 16/8 并发下两臂仍同速且整机 CPU 接近饱和 → 判为共同撞顶，A 档的「无差距」不得外推为引擎结论；
4. **完整性失败**的轮次不进统计（见「共用控制项 · 观测层」）。

### 工具能力缺口

| 需求 | 现状 | 需要补的改动 |
|---|---|---|
| B 档后端 diag 开关 | 手工设 `BROWSER4_SERVER_OPTS` | 脚本参数化，重启后端并校验生效 |
| 整机/后端 CPU、MockSite 延迟 | 已采集（2026-12-25，E 档用）：同一 2 s 采样 job 写 `cpuPct`/`backendCpuPct`/`mockMs` 列，汇总输出 CPU 峰值/均值与 MockSite p50/p95/max；后端 JVM 按监听端口 PID 定位 | 并发梯度仍按需手工/循环跑（E 档） |
| JVM GC 采样 | 已采集（2026-12-27）：每臂一个 `jstat -gc -t <后端pid> 2000`（读 hsperfdata，不 attach、不触发 safepoint），写 `<arm>-wave-gc.txt`；`throughput.json` 记录 `GcSamples/GcSpanSeconds/GcYoung*/GcFull*/GcConcurrent*/GcTotal*/GcHeapUsedPeakMiB/GcOldUsedPeakMiB` 等，md 输出 GC 表（含占总臂墙钟百分比） | — |
| 并发梯度 | 需手工改参数 | 循环 16/8/32，各出一行 |
| 分阶段耗时 | 已补（2026-12-27，D 档）：`-Dbrowser4.diagnosis=true` 时后端每条页加载写一行 `[B4-DIAG] stage=page url=… totalMs=… poolWaitMs=… preFetchMs=… navigateMs=… settleMs=… fixedWaitMs=… captureMs=… visitMs=… postProcessMs=… persistMs=…`（`B4DiagStages`，缺标记为 -1；未开诊断时零行为变化），从后端 `logs/pulsar.log` 聚合分位数 | 用 `-ServerOpts '-Dmoli.block-private-networks=false -Dbrowser4.diagnosis=true'` 跑一轮后解析日志 |

### 共用控制项

脚本已实际生效的控制按「发生在哪一层」列出；写结论时必须连同「仍未控制」一节一并声明。

#### 输入层：两臂拿到完全相同的任务

| 手段 | 做法 |
|---|---|
| 同一份 seed | 两臂读同一 wave 文件、同一顺序；MockSite 只有 101 个商品，超出部分加 `?b4run=2` 变体，保证两臂 URL 集合完全一致且唯一 |
| 同一请求形状 | `--max-browser-contexts 4 --max-open-tabs 8` 两臂都传；moli 臂用 `-s <name> open --channel moli` 固定会话，确保引擎不会静默回退到 Chrome |
| 同一 LoadOptions | `-scrollCount 1 -waitAfterLoad 2s`，报告中显式标注为「A 档：产品默认配置」 |
| 禁用缓存复用 | `--refresh`，避免第二臂命中第一臂写下的 page store |

#### 执行层：消除会话与启动状态差异

| 手段 | 做法 |
|---|---|
| 每臂重建会话 | `swarm close` → `create --clear-stale`；复用旧会话会继承旧形状，浏览器被外部杀掉后还会留下挂死会话 |
| warmup 与槽位对齐 | `-ChromeWarmupPages` 默认 `-1` = 按有效槽位数预热（当前 32）；固定 8 页会让剩余 24 个槽位在正式波次里付冷启动 |
| warmup 不计分 | 预热批次整批丢弃，只用于把进程/连接池拉起来 |
| 交替顺序（ABBA） | `-ArmOrder chrome-first` / `moli-first` 各跑一次，抵消 OS 文件缓存与 Defender 已扫描状态对后跑臂的偏袒。实测 chrome 两次差 1.0%，说明该控制有效 |
| 每轮独立 JVM | fair comparison 每个通道每轮都是新的 Maven fork，避免后端 JVM 的堆、线程池、驱动池跨臂继承 |

#### 计时层：让「快慢」可复现

| 手段 | 做法 |
|---|---|
| 任务时间戳优先 | 用 `swarm list` 的 `Batch window (local): 起 -> 止` 计算任务跨度；CLI 墙钟含轮询量化，实测偏差 4.7–18.2 s（moli-first 那轮按墙钟会把 moli 高估慢 15%） |
| 剔除 skipped 与空计时 | fair 脚本把 `<skipped>` 与缺失 `time` 的用例排除在 median/P90 外，防止 `time="0"` 拉低中位数；`Executed == 0` 视为 broken |
| 多轮取中位数 | fair 用 `-Rounds 5 -Warmup 1`；throughput 单轮只作吞吐/内存参考，不作计时结论 |
| 环境快照 | 运行前后记录 CPU、内存、电源计划、残留 Chrome、后端端口占用 |
| 构建溯源 | fair 的 `comparison-meta.json` 记录 `extraMavenArgs`（区分 A/B 档诊断开关）；`throughput.json`/`throughput.md` 记录 commit、dirty 状态与 chrome/moli/java 版本 |

#### 观测层：防止「测错了还以为测对了」

| 手段 | 做法 |
|---|---|
| 真实在飞并发 | `submit --wait` 放到后台 job，主线程每 2 s 采样 `swarm list` 的 `processing` 数取峰值。实测四次全部 32/32，证明 `4 x 8` 是真并发而非回显标签 |
| 完整性校验 | `unaccounted` 以**种子页数**为分母（不是 status 行自报的 total，那个值会滞后），非 0 直接抛错并附原始 `swarm list` |
| 形状回显硬校验 | 读不到 `contexts=…, max-tabs=…` 直接抛错，不回退到「假设请求生效」 |
| 内存口径隔离 | 只统计本次运行拥有的引擎进程（三规则取并集：本脚本进程树的子孙；命令行含 `.browser4` / 输出目录；命令行含 `--user-data-dir` 且创建时间晚于本轮开始——Chrome 的启动 pid 可能在拉起真实 browser 后 ~1 s 内退出导致进程树断链），排除用户自己的浏览器；分 total / renderer(`--type=renderer`) / browser-UI 三档；采样在 warmup 之后开始，另存 CSV 曲线；某轮 0 采样时输出告警，不再静默留空；某轮样本 < 20 告警并在 `comparison-meta.json` / `fair-metrics.json` 的 `memoryAttribution` 标 `incomplete` |
| 系统采样 | 与 RSS 同一 2 s 采样 job 记录整机 CPU（`Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime`）、后端 JVM CPU（按监听端口 PID 的 `PerfProc` 值）、MockSite 延迟（`-Site mock` 时每 tick 一次 HTTP GET，仅作 E 档归因，不是吞吐指标）；同臂另起 `jstat -gc -t <后端pid> 2000` 记录 JVM GC 次数/耗时/堆占用（首末样本差值为本臂 GC 成本） |
| 口径标注 | A 档（产品默认，含自动等待）／B 档（引擎成本，关等待）／C 档（裸 CDP 上限）严格分开，不合并成一张表 |
| 汇总自检 | fair-metrics 的 RSS 聚合先把 OrderedDictionary 记录投影成值数组再 `Measure-Object`；`fair-metrics.md` 写明 `Extra Maven args` 诊断档；RSS 缺失的通道给出告警 |

#### 仍未控制（须随结论一并声明）

1. **共享天花板**：MockSite（JVM 服务）、后端、两臂浏览器同机，两臂 84–86 页/分可能被同一个非引擎瓶颈压住。
2. **系统级干扰**：Windows Defender 对 chrome 大量 profile 文件的扫描不对称。
3. **moli 冷启动敏感**：先跑 121.2 s、后跑 105.7 s（差 14.7%）；chrome 仅 1.0%。单进程承担全部渲染，对缓存温度更敏感，方差不小。
4. **随机等待无种子**：fetch 前 1–10 s（`DefaultBrowseEventHandlers.onWillFetch`）随机，单轮不可比，只能靠多轮中位数消化。

#### B 档的两个前置条件

1. 两处等待合计约 37 s / 160 页 / 32 并发（约占 A 档墙钟三分之一），去掉后必须重测噪声带，
   不能沿用 A 档的 8%；
2. **必须同时校验提取非空**（`-requireNotBlank`）：`-waitAfterLoad 0` 在动态页上可能让
   「变快」只是「抓空」，否则测到的是质量退化而非引擎性能。

## 复现命令

```bash
# 环境：MockSite 与后端（moli 通道）
pwsh ./bin/test.ps1 mock-site -Dmock.site.port=18080
# swarm 吞吐脚本对 moli 臂默认带 -Dmoli.block-private-networks=false（可用 -ServerOpts 覆盖，
# 默认值在重启后用 jcmd 回读校验）；下面手动 open/crawl 与诊断档不在脚本内，仍需显式设置：
$env:BROWSER4_SERVER_OPTS = '-Dbrowser.channel=moli -Dmoli.block-private-networks=false'

# 单页基线（对照 swarm 路径）
pwsh ./b4w.ps1 -s moli-probe open --channel moli --headless
pwsh ./b4w.ps1 crawl "http://localhost:18080/ec/dp/B0A000001" --session moli-probe --refresh

# swarm 批次吞吐（-Arm moli 只跑 moli）
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm moli -Site mock -Pages 8 -Concurrency 8 -Waves 1

# 正式对比：ABBA 两组，单波 160 页，两臂同形状
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder chrome-first
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder moli-first

# 三臂同轮对比（缺二进制的臂自动跳过并写进 throughput.json 的 arms，-StrictArms 改为直接失败）
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arms chrome,moli,lightpanda -Site mock -Pages 160 -Concurrency 160 -Waves 1 -Out target/throughput/three-arms

# 真实外部站点小批（L5 产品链路）：-Seeds 必须是提前探测过的 URL 列表，每行一个；
# 不做站点专用预热，不使用 MockSite 延迟探针，结果只作内容/稳定性统计，不用于吞吐排名
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site custom -Seeds target/seeds/real-sites.txt -Pages 4 -Concurrency 4 -Waves 1 -Out target/throughput/l5-custom-moli

# 单页公平计时（丢弃 warmup、按轮次轮转臂顺序 5 轮、剔除 skipped、带三档 RSS）
pwsh bin/tests/moli/run-fair-comparison.ps1 -Rounds 5 -Warmup 1

# 三臂公平计时（同一份 stage，轮次轮转保证没有哪个臂总占第一/最后一位）
pwsh bin/tests/moli/run-fair-comparison.ps1 -Arms chrome,moli,lightpanda -Rounds 5 -Warmup 1 -Out target/comparison/fair-three-arms

# 抓取重试原因（诊断日志）
pwsh ./b4w.ps1 stop
$env:BROWSER4_SERVER_OPTS = '-Dbrowser.channel=moli -Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true'
pwsh ./b4w.ps1 open --headless
# 日志：<bundle>/logs/pulsar.log，按批次前的字节偏移截取
```

注意：`build-runtime-bundle.ps1` 在**后端运行时会因 bundle 目录被锁而失败**，必须
`b4w.ps1 stop` 之后再构建；构建成功后核对 `plugins/browser4-browser-moli-*.jar` 的 mtime。

注意：dev 模式的 bundle 失效检测**不覆盖模块源码变更**——源码已改但仍会打印
`Using existing local Browser4 runtime bundle` 并复用旧包。实测因此拿 4 天前的 bundle
测出 447 s/8 页。开始任何实测前先确认 bundle 里的插件 jar 时间戳，必要时
`build-runtime-bundle.ps1 -Force`。

## 新增一条差异记录

1. 先在 Chrome 上跑同一命令拿到对照值（同一页面、同一参数、同一批次规模）；
2. 再在 moli 上跑，记录两侧的失败计数、墙钟、日志关键行；
3. 归属判断写成 `引擎差异` / `产品侧路径差异` / `待区分`，不要跳过；
4. 追加到上表，并注明测试对象版本与日期；
5. 若加了 compat 补丁，状态列写明补丁位置，并在补丁 KDoc 里引用同一条现象。
