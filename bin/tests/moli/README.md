# moli 通道验证与对比工具

本目录存放 moli（非 Chromium 引擎）通道的验证脚本，以及 moli 与 Chrome 行为差异的记录。
脚本按用途分为四类：能力探针、回归、逐阶段对比、性能对比。

## 脚本

| 脚本 | 用途 |
|---|---|
| `moli-cdp.ps1` | 共享 CDP 工具库（端口、就绪等待、命令发送、进程树 RSS），被 `run-swarm-throughput.ps1` dot-source |
| `probe-moli-tabs.ps1` | 单进程 N=1/2/4/8 标签页并发探针；以 `document.body.innerText` 非空判定成功，输出 `tabs.json`/`tabs.md` |
| `run-moli-regression.ps1` | moli 最小回归集（插件冒烟 + 3 个 REST 用例），强制 `-Dbrowser.channel=moli` |
| `run-channel-comparison.ps1` | 双通道逐阶段采集器：baseline(chrome) 先跑，失败即中止；candidate(moli) 失败只记录 |
| `channel-comparison-stages.psd1` | 上面的 stage 目录（smoke/core/interaction/swarm/boundary/fair/throughput） |
| `summarize-channel-comparison.ps1` | 按 `classname#name` 对齐两通道的 Surefire 结果，输出 `comparison.json`/`comparison.md` |
| `run-fair-comparison.ps1` | 公平计时对比：丢弃 warmup、两通道交替、只取 Surefire 用例耗时；skipped 不计入通过也不计入计时；每个被测 fork 采样引擎 RSS（total/renderer/browser 三档） |
| `run-swarm-throughput.ps1` | 走产品路径（`swarm create`/`submit`）的吞吐对比；记录 requested 与 effective 形状、真实在飞峰值、任务跨度（任务时间戳）、三档 RSS |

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
| 8 | 任务注册丢失 | moli 批次 `158/160`、每波 `1–2` 个任务既不 failed 也不 pending，且**完全不在 `swarm list` 中**（status 行 total 随之缩小） | chrome 批次 `159/160`，同样的形态 | **待区分**（两臂都出现，倾向产品侧偶发） | 脚本改为以**种子页数**为分母校验 `unaccounted`，非 0 直接抛错 |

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

## 测量口径与公平性控制

加载速度对比的结论只有在口径一致时才有意义。下面按「控制发生在哪一层」列出脚本已实际生效的手段，
以及仍未被控制、写结论时必须一并声明的因素。

### 输入层：两臂拿到完全相同的任务

| 手段 | 做法 |
|---|---|
| 同一份 seed | 两臂读同一 wave 文件、同一顺序；MockSite 只有 101 个商品，超出部分加 `?b4run=2` 变体，保证两臂 URL 集合完全一致且唯一 |
| 同一请求形状 | `--max-browser-contexts 4 --max-open-tabs 8` 两臂都传；moli 臂用 `-s <name> open --channel moli` 固定会话，确保引擎不会静默回退到 Chrome |
| 同一 LoadOptions | `-scrollCount 1 -waitAfterLoad 2s`，报告中显式标注为「A 档：产品默认配置」 |
| 禁用缓存复用 | `--refresh`，避免第二臂命中第一臂写下的 page store |

### 执行层：消除会话与启动状态差异

| 手段 | 做法 |
|---|---|
| 每臂重建会话 | `swarm close` → `create --clear-stale`；复用旧会话会继承旧形状，浏览器被外部杀掉后还会留下挂死会话 |
| warmup 与槽位对齐 | `-ChromeWarmupPages` 默认 `-1` = 按有效槽位数预热（当前 32）；固定 8 页会让剩余 24 个槽位在正式波次里付冷启动 |
| warmup 不计分 | 预热批次整批丢弃，只用于把进程/连接池拉起来 |
| 交替顺序（ABBA） | `-ArmOrder chrome-first` / `moli-first` 各跑一次，抵消 OS 文件缓存与 Defender 已扫描状态对后跑臂的偏袒。实测 chrome 两次差 1.0%，说明该控制有效 |
| 每轮独立 JVM | fair comparison 每个通道每轮都是新的 Maven fork，避免后端 JVM 的堆、线程池、驱动池跨臂继承 |

### 计时层：让「快慢」可复现

| 手段 | 做法 |
|---|---|
| 任务时间戳优先 | 用 `swarm list` 的 `Batch window (local): 起 -> 止` 计算任务跨度；CLI 墙钟含轮询量化，实测偏差 4.7–18.2 s（moli-first 那轮按墙钟会把 moli 高估慢 15%） |
| 剔除 skipped 与空计时 | fair 脚本把 `<skipped>` 与缺失 `time` 的用例排除在 median/P90 外，防止 `time="0"` 拉低中位数；`Executed == 0` 视为 broken |
| 多轮取中位数 | fair 用 `-Rounds 5 -Warmup 1`；throughput 单轮只作吞吐/内存参考，不作计时结论 |
| 环境快照 | 运行前后记录 CPU、内存、电源计划、残留 Chrome、后端端口占用 |

### 观测层：防止「测错了还以为测对了」

| 手段 | 做法 |
|---|---|
| 真实在飞并发 | `submit --wait` 放到后台 job，主线程每 2 s 采样 `swarm list` 的 `processing` 数取峰值。实测四次全部 32/32，证明 `4 x 8` 是真并发而非回显标签 |
| 完整性校验 | `unaccounted` 以**种子页数**为分母（不是 status 行自报的 total，那个值会滞后），非 0 直接抛错并附原始 `swarm list` |
| 形状回显硬校验 | 读不到 `contexts=…, max-tabs=…` 直接抛错，不回退到「假设请求生效」 |
| 内存口径隔离 | 只统计命令行含 `.browser4` 或本次输出目录的进程，排除用户自己的浏览器；分 total / renderer(`--type=renderer`) / browser-UI 三档；采样在 warmup 之后开始，另存 CSV 曲线 |
| 口径标注 | A 档（产品默认，含自动等待）／B 档（引擎成本，关等待）／C 档（裸 CDP 上限）严格分开，不合并成一张表 |

### 仍未控制（须随结论一并声明）

1. **共享天花板**：MockSite（JVM 服务）、后端、两臂浏览器同机，两臂 84–86 页/分可能被同一个非引擎瓶颈压住。
2. **系统级干扰**：Windows Defender 对 chrome 大量 profile 文件的扫描不对称。
3. **moli 冷启动敏感**：先跑 121.2 s、后跑 105.7 s（差 14.7%）；chrome 仅 1.0%。单进程承担全部渲染，对缓存温度更敏感，方差不小。
4. **随机等待无种子**：fetch 前 1–10 s（`DefaultBrowseEventHandlers.onWillFetch`）随机，单轮不可比，只能靠多轮中位数消化。

### 自动等待对口径的影响

`-waitAfterLoad 2s`（每页固定）与 fetch 前 1–10 s 随机等待合计约 37 s / 160 页 / 32 并发，
约占 ~105 s 墙钟的三分之一，会把两臂真实差距压扁。因此：

- **A 档**（默认，含等待）回答「用户按默认配置能拿到多少吞吐」；
- **B 档**（后端加 `-Dbrowser4.diag.skipRpaWait=true`，`-LoadOptions '-scrollCount 0 -requireNotBlank'`）回答「引擎本身快多少」；
- B 档必须同时校验提取非空，否则「变快」可能只是「抓空」。

## 复现命令

```bash
# 环境：MockSite 与后端（moli 通道）
pwsh ./bin/test.ps1 mock-site -Dmock.site.port=18080
$env:BROWSER4_SERVER_OPTS = '-Dbrowser.channel=moli -Dmoli.block-private-networks=false'

# 单页基线（对照 swarm 路径）
pwsh ./b4w.ps1 -s moli-probe open --channel moli --headless
pwsh ./b4w.ps1 crawl "http://localhost:18080/ec/dp/B0A000001" --session moli-probe --refresh

# swarm 批次吞吐（-Arm moli 只跑 moli）
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm moli -Site mock -Pages 8 -Concurrency 8 -Waves 1

# 正式对比：ABBA 两组，单波 160 页，两臂同形状
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder chrome-first
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder moli-first

# 单页公平计时（丢弃 warmup、交替 5 轮、剔除 skipped、带三档 RSS）
pwsh bin/tests/moli/run-fair-comparison.ps1 -Rounds 5 -Warmup 1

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
