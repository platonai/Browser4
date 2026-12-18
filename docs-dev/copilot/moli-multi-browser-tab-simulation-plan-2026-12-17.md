# moli「多套独立浏览器 × 每套多标签」模拟方案

- 日期：2026-12-17
- 状态：设计，未实现
- 关联：[吞吐对比方案](swarm-throughput-comparison-plan-2026-12-17.md)、issue #664 / #677
- 目标形态：4 套独立浏览器 × 每套 8 个标签 = 32 路并发，与 Chrome 对齐

## 1. 要解决的问题

Chrome 侧是天然的 `4 进程 × 8 tab`。moli 侧当前只有两条被验证过的路：

- 一个 moli 进程里 Multiple tab：协议层可用，但并发加载会出空页（#664 记录 6–12 并发 tab → `got 200 0`）；
- 多个 moli 进程 × 每进程 1 tab：能跑，但形态与 Chrome 不对称。

所以「模拟」的核心不是造数据，而是先量清 moli 一个进程到底能承载几个 tab、这几种 tab 之间是并行还是串行，再据此选一种与 Chrome 可对齐、且不伪造能力的形态。

## 2. 概念定义

| 概念 | 定义 |
|---|---|
| 虚拟浏览器 | 一个 moli 进程 + 一个独立 profile 目录 |
| 标签 | 该进程内的一个 CDP target（`Target.createTarget`），有独立 page |
| 并行标签 | 同一进程内 N 个 target **同时**处于加载/渲染状态 |
| 顺序标签 | 同一进程内 N 个 target **依次**创建、加载、读取、关闭 |
| in-flight 并发 | 同一时刻真正在加载的页面数 |

「4 套 × 8 标签」在 T1 下 in-flight = 32；在 T2 下 in-flight = 4（每套同时只有 1 个在飞）；这点必须在结论里写清楚，否则会把「标签数」当成「并发数」。

## 3. 已知能力事实（决定方案边界）

| 事实 | 证据 |
|---|---|
| resolver 声明每进程最多 1 页 | `MoliBinaryResolver.kt:77` `override val maxConcurrentPages: Int? = 1` |
| moli 以 CDP server 形式启动，端口可配 | 同文件 `:122-149`，`moli serve --port <cdpPort>` |
| tab 的发现与激活走 CDP HTTP 端点 | `compat/patch/moli/MoliChromeService.kt:24` |
| 6–12 并发 tab 会出空页；1 tab 时约 37–40 s/页 | #664 的 I4 记录 |
| 产品层已钳制到 1 页 | `PulsarSessionManager.clampSwarmConcurrency`（`:1889-1933`）、`MCPToolControllerOpenSessionTest` 期望 1×1 |
| CLI 已有 tab 原语 | `tab-list` / `tab-new` / `tab-close` / `tab-select`（`commands.rs:3681-3759`） |

结论：**多 tab 在协议上是存在的，未知的是「同进程多 tab 能并行到什么程度」**。这正是探针要回答的。

## 4. 三档模拟形态

### T1 并行标签（最贴近 Chrome）

4 个 moli 进程，每个进程内同时创建 8 个 target 并行加载。

- 优点：与 Chrome `4×8` 完全同构，in-flight 都是 32。
- 代价：必须绕过产品层的 `maxConcurrentPages` 钳制，直接走 CDP（`Target.createTarget` + `Page.navigate`）。这属于测试设施，不进核心代码；按仓库规则，引擎适配代码放 `ai.platon.pulsar.browser.compat.patch.moli`，而这里只是 test harness，不动产品语义。
- 风险：若 moli 本身不支持 8 个并行 tab，会大面积空页——那就不是「模拟」问题，而是引擎能力问题。

### T2 顺序标签（最贴近现有能力）

4 个 moli 进程，每个进程内用 `tab new` → 加载 → 滚动 → 取 HTML → `tab close`，重复 8 次。

- 优点：只用到现有 CLI（`open --channel moli` + `tab new/close` + `eval`/`htmlsnapshot`），零核心改动。
- 代价：in-flight = 4，不是 32。要凑 32 in-flight 只能回到 T3。
- 用途：作为「一个浏览器生命周期内处理 8 个页面」的形态，衡量进程复用收益（省掉的启动成本）。

### T3 多进程单标签（已实现）

32 个 moli 进程 × 每进程 1 个 tab。

- 优点：in-flight 真 32，且是当前产品默认可达的形态。
- 代价：进程数多、内存高（约 6.4 GB）、与 Chrome 形态不对称。

### 选择规则

由探针结果决定，不预设：

```
P0 探针: N=8 并行 tab 是否全部非空?
  是 → T1（并记录 p90、空页率）
  否，但 N=2..4 部分可用 → 降到可用并发数，按「M 进程 × 可用并发」重算 M 使总数=32
  否，仅顺序可用 → T2（并说明 in-flight 只有 4）
  连顺序都失败 → T3
```

## 5. 前置探针 P0（必须先跑，约 10 分钟）

### 5.1 原始 CDP 层

1. 用固定 profile 启动一个 moli：`moli serve --layout --port <port>`（实际参数以 `moli serve --help` 为准，resolver 里已注明参数名待确认）。
2. 连 browser 级 WebSocket，依次做四组：创建 N=1/2/4/8 个 target。
3. 每个 target `Page.navigate` 到本地 MockSite 商品页，等待 `load`，然后 `Runtime.evaluate` 读 `document.title` 与 `document.body.innerText.length`。
4. 记录：成功数、空页数、每 target 墙钟、进程 RSS。

判定：8/8 非空且 p90 不超过单 tab 的 2 倍 → T1 可用。

### 5.2 产品层交叉验证

在同一个 moli 会话里连续 `tab new <url>` 8 次，再 `tab list` 与逐 tab 读标题，看产品层是否与原始 CDP 一致（防止只在绕开产品路径时「看起来能跑」）。

### 5.3 探针产物

`target/probe/moli-tabs/<ts>/tabs.json`：N → { success, empty, p50, p90, rssMiB }，外加产品层结果。这份数据同时是给 moli 团队的新证据：如果 8 并行可用，就说明 `maxConcurrentPages = 1` 过于保守，可以直接回帖补充到 #664 / #677。

## 6. 与 Chrome 的对齐

| 形态 | 进程数 | 每进程 tab | in-flight | 与 Chrome 4×8 可比性 |
|---|---|---|---|---|
| Chrome | 4 | 8 | 32 | 基准 |
| T1 | 4 | 8 | 32 | 完全同构，可直接比总墙钟 |
| T2 | 4 | 8（顺序） | 4 | 只能比「每套浏览器处理 8 页的耗时」，或按 in-flight 归一化 |
| T3 | 32 | 1 | 32 | in-flight 相同、形态不同；需同时报告进程数与内存 |

汇总口径统一为：总墙钟、成功页数、页/秒、每页 p50/p90、空页率、峰值内存。T2 额外给「进程复用收益」= T3 的单页成本 − T2 的单页成本。

## 7. 实现落点

| 步骤 | 落点 | 说明 |
|---|---|---|
| P0 探针 | 新增 `bin/tests/probe-moli-tabs.ps1` | 纯 CDP + 产品层交叉验证，不改产品代码 |
| T1 驱动 | 扩 `run-swarm-throughput.ps1`：`-MoliTopology parallel-tabs` | 进程内多 target 的加载用 CDP 直连，HTML 通过 `DOM.getOuterHTML` 落盘 |
| T2 驱动 | 同上：`-MoliTopology serial-tabs` | 全部走现有 CLI，`tab new/close` 循环 |
| T3 驱动 | 同脚本：`-MoliTopology processes` | 已实现 |
| profile 隔离 | 每个虚拟浏览器一个 `--user-data-dir` | 同一 profile 不能被两个进程同时占用 |
| HTML 落盘 | T1/T2 显式写文件；T3 走 `storeContent` 默认行为 | 三档都要能数出「落盘页数 = 成功页数」 |

## 8. 风险

| 风险 | 处理 |
|---|---|
| moli 多 tab 并行时静默出空页 | 探针必须把「空页」计为失败，不能只看 HTTP 200 |
| 把标签数当并发数 | 报告里强制列出 in-flight 一列 |
| 同 profile 被多进程占用导致启动失败 | 静态检查 profile 目录唯一性 |
| T1 的结果被误读为「产品支持」 | 结论里注明 T1 走的是测试设施直连 CDP，产品路径仍受 `maxConcurrentPages` 限制 |
| Amazon 反爬在 32 并发下放大 | 沿用吞吐方案里的预热 + 4 页 ramp，失败即中止 |

## 9. 待确认

1. 先跑 P0 探针（建议），还是直接按 T3 出数、把 T1/T2 作为后续？
2. T1 若可用，是否接受「测试设施直连 CDP」这种方式（产品代码不动）？
3. 探针与正式测试都先用 MockSite，Amazon 只在 T1/T3 确定可用后再上？

## 10. P0 探针结果（2026-12-17，已执行）

脚本：[probe-moli-tabs.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/probe-moli-tabs.ps1)
产物：[tabs.json](file:///D:/workspace/Browser4/Browser4-4.17/target/probe/moli-tabs/mocksite/tabs.json)、[tabs.md](file:///D:/workspace/Browser4/Browser4-4.17/target/probe/moli-tabs/mocksite/tabs.md)

环境：moli 1.1.32（UA `Chrome/156.0.8078.74`，`Moli-Version: 1.1.32`），Windows 11，单个 `moli serve` 进程，页面为 MockSite 商品详情页 `http://localhost:18080/ec/dp/B0A000001`。

| N 个 tab | 有内容 | 空页 | p50 (s) | p90 (s) | max (s) | 进程树 RSS (MiB) |
|---|---|---|---|---|---|---|
| 1 | 1 | 0 | 0.08 | — | — | 44.8 |
| 2 | 2 | 0 | 0.12 | 0.12 | 0.12 | 52.8 |
| 4 | 4 | 0 | 0.19 | 0.21 | 0.21 | 58.6 |
| 8 | 8 | 0 | 0.23 | 0.28 | 0.28 | 68.7 |
| 16 | 16 | 0 | 0.32 | 0.48 | 0.50 | 89.6 |
| 32 | 32 | 0 | 0.25 | 0.41 | 0.45 | 123.7 |

结论：

1. **moli 1.1.32 的一个进程能同时打开 32 个 tab 并全部拿到内容**，没有复现 #664 记录的「200 空页」。该记录发生在真实网站上，本次是本地 fixture，因此不能据此推翻 #664，只能说明引擎层没有 32 tab 的硬上限。
2. N=32 的 p50 低于 N=16，是单批次方差，不构成「越多越快」的证据；同一 N 需要多次采样才有统计意义。
3. 探针绕过了产品层的 `clampSwarmConcurrency`，所以这只证明引擎能力，不证明产品路径能用到。
4. 内存随 tab 线性增长（约 2.4 MiB/tab 增量），32 tab 仅 124 MiB，远低于 32 个独立进程的约 6.4 GB。

据此：**T1（4 进程 × 8 tab）在本地站点上可落地**，并且可以再加一档 T1'（1 进程 × 32 tab）做对照。T2/T3 保留为真实站点失败后的回退。

尚缺的一步：真实网站的同样探针（Amazon 商品页），它才能回答 #664 的空页是否与站点复杂度相关。建议先在真实站点上按 1 → 2 → 4 → 8 递增，不直接上 32。

## 11. T1 落地与首次整轮执行（2026-12-17）

T1 已实现在 [run-swarm-throughput.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/run-swarm-throughput.ps1)：
`-MoliTopology parallel-tabs -MoliBrowsers 4 -MoliTabsPerBrowser 8`，CDP 辅助函数抽到
[lib/moli-cdp.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/lib/moli-cdp.ps1)。

### moli 腿：通过

4 个 moli 进程 × 每进程 8 个并行 tab。每波 32 个商品页：

| 波次 | OK/总量 | 墙钟 |
|---|---|---|
| wave-01 | 32/32 | 5.9 s |
| wave-02 | 32/32 | 5.9 s |
| wave-03 | 32/32 | 5.9 s |

每页 HTML 约 10 KB，含 `#productTitle` 与 ASIN；4 个进程 RSS 各 72–75 MiB。即 32 并发下约 0.18 s/页。

### Chrome 腿：两次都没跑完

第一次：wave-01/02/03 成功，但每波 32 页要 164 / 171 / 180 s（≈5.2 s/页），与「32 并发」应有的时间不符，实际有效并发接近 1。

第二次：`swarm create` 成功（contexts=4, max-tabs=8），但 8 个预热任务在 `swarm list` 里持续 `processing` 超过 30 分钟，
而 `data/store/localhost/*.avro` 仍在持续写入——说明页面已被抓取并落盘，任务状态却没有进入终态，
`swarm submit --wait` 只能等到 `--wait-timeout` 才返回。

### 由此确认的三个产品侧问题（待单独提 issue）

1. swarm 任务状态卡在 `processing`，即使页面已抓取并持久化。
2. 已存在会话时 `swarm create` 会复用旧配置（4×8 请求、实际 2×4），并打印
   `the 'chrome' engine caps concurrent page loads`——但 Chrome 的 resolver 并未声明 `maxConcurrentPages`
   （`BrowserBinaryResolver.kt:62` 默认 null），这条归因是错的。
3. 杀掉残留 Chrome 后再复用会话，会让队列里的任务永远等不到浏览器。

### 顺带修掉的 harness 缺陷

| 缺陷 | 处理 |
|---|---|
| `"$url?b4run=$round"` 被解析成变量名，产出 `=2` 这类无效种子 | 改为 `${url}?b4run=$round` |
| 复用旧 swarm 会话导致形态不符 | create 前先 `swarm close`，并对 create 输出断言 contexts/tabs |
| 首次 wave 含浏览器冷启动 | 增加 `-ChromeWarmupPages`（默认 8）丢弃预热批次 |
| app data 定位错误，HTML 落盘数一直是 unknown | 从 `~/.browser4/workspaces/<repo>-*/app-data` 解析 |
| MockSite 只有 101 个商品页，160 页取不到种子 | 循环使用并追加 `?b4run=N` 区分 URL |

## 12. 方案 A 首次完整对比（2026-12-17）

Chrome 腿改为与 moli 完全同构的 CDP 直连（`-ChromeTopology cdp-tabs`），两边都是
4 个浏览器进程 × 每进程 8 个并行 tab，每页滚动一次后抓 `DOM.getOuterHTML`。

产物：[throughput.json](file:///D:/workspace/Browser4/Browser4-4.17/target/throughput/mock-160-cdp/throughput.json)、[throughput.md](file:///D:/workspace/Browser4/Browser4-4.17/target/throughput/mock-160-cdp/throughput.md)

| 项 | Chrome 4×8 | moli 4×8 |
|---|---|---|
| 成功页 | 160/160 | 160/160 |
| 总墙钟 | 157.4 s | **47.1 s** |
| 吞吐 | 61 页/分 | **203.8 页/分** |
| 单页 p50 | 19.1 s | **2.47 s** |
| 单页 p90 | 25.6 s | **4.31 s** |
| 每浏览器 RSS | ~410 MiB | **~73 MiB** |
| 落盘 HTML | 160 | 160 |

逐波：Chrome 43.6 → 34.5 → 29.1 → 29.5 → 20.5 s（逐波下降，冷启动与缓存生效）；
moli 9.4 / 9.5 / 9.9 / 8.9 / 9.4 s（稳定）。

读数注意：

1. 就绪判据是「body 有文本且 `#productTitle` 非空」，不看 `document.readyState`。
   早期版本用 `complete` 时 Chrome 单页要 4.9 s、moli 0.4 s，因为 Chrome 会等第三方字体/图片，
   那测的是 CDN 而不是引擎。改为标题判据后两边同口径。
2. Chrome 单页 p50 19 s 仍偏高，含 `Target.createTarget` 与页面脚本执行；moli 是文本 DOM 引擎，
   不执行同等量的渲染。这属于引擎形态差异，不宜单独解读为「Chrome 慢 8 倍」。
3. 两边各 4 个独立 profile，互不共享缓存；Chrome 逐波变快是它自己的缓存与进程预热。
4. 总量看 moli 是 Chrome 的 0.30（47.1 / 157.4），内存约为 1/5.6。

## 13. swarm/crawl 修复后的产品路径同构复核（2026-12-18）

### 13.1 复核口径

§12 是 CDP 直连的同构（绕过产品链路）。本轮改成**产品路径同构**：两边走完全相同的命令、
相同的种子、相同的 load options，只有 `--channel` 不同：

```
swarm create --channel <chrome|moli> --max-browser-contexts 4 --max-open-tabs 8 --clear-stale
swarm submit --seed-file wave-NN.txt --load-options "-scrollCount 1 -waitAfterLoad 2s" \
             --batch-id <id> --refresh --wait --wait-timeout 1800
```

- 站点：本机 MockSite（`http://localhost:18080`），商品详情页，160 个 URL（32/波 × 5 波，
  catalogue 只有 101 页，其余用 `?b4run=N` 轮转）。
- 预热：先取 sitemap + 3 页，再交一批 8 页丢弃批次。
- 后端：4.17.9-SNAPSHOT，含 `b372169baa`（会话形状生效）、`4b56e7d9db`（重试状态持久化 +
  空解析失败）、`6fcb163b76`（保留 403/429 成因）。
- moli 1.1.32；MockSite 是 localhost，因此后端需 `-Dmoli.block-private-networks=false`
  且进程环境 `MOLI_BLOCK_PRIVATE_NETWORKS=false`。

### 13.2 结果

| 项 | Chrome | moli |
|---|---|---|
| 请求形状 | 4 contexts × 8 tabs | 4 contexts × 8 tabs（同一条命令） |
| **实际生效** | 4 × 8 = 32 并发 | **1 × 1 = 1 并发**（引擎声明上限 1，后端 clamp） |
| 8 页冒烟 | 36 s，0 失败 | 143 s，0 失败 |
| 32 页/波 | 80.5 / 82.9 / 84.7 / 86.6 / 86.9 s，每波 32/32 completed | 第 1 波 1399.1 s，32/32 completed |
| 吞吐 | 160 页 / 421.6 s ≈ **22.8 页/分**（≈2.6 s/页） | 32 页 / 1399.1 s ≈ **1.37 页/分**（≈43.7 s/页） |
| 整轮 160 页 | 已完成 | 按 1×1 线性外推约 117 min，第 1 波后按决策停止 |

结论：**批次生命周期已经修好，形状没修**。`swarm submit --wait` 现在能收敛到终态
（此前是 `processing` 挂死），`swarm create` 也会打印实际生效值与原因；但 moli 的产品路径
并发仍是 1，所以「与 Chrome 完全同构」只在**命令/流程**层面成立，在**并发形状**层面不成立。

收窄点有两处，缺一不可：

1. `MoliBinaryResolver.maxConcurrentPages = 1`
   （[MoliBinaryResolver.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-plugins/browser4-browser-moli/src/main/kotlin/ai/platon/pulsar/protocol/browser/resolver/MoliBinaryResolver.kt#L77)）
   → `clampSwarmConcurrency` 把 4×8 算成 `tabs=min(8,1)=1`、`contexts=min(4, max(1, 1/1))=1`。
   moli 的并发模型是 **process-per-worker**，4 个 context 本来就是 4 个合法 worker，
   但这条算术把 4 个进程一起压成 1 个。
2. `ChannelAwareBrowserFetcher` 的 per-channel `Semaphore(1)`：即使会话层放开到 N 个 context，
   fetcher 层仍会把整个 channel 串行化。

要做真正的形状同构，得把「每进程几页」和「几个进程」分开声明，而不是一个总数上限。

### 13.3 moli 单页成本定位

同一 URL 经同一条产品链路（`LoadComponent` 日志 `in Xs`）：

| 路径 | 单页耗时 |
|---|---|
| Chrome（4×8，产品链路） | 4.98 / 5.05 / 5.61 s |
| moli（1×1，产品链路） | 4.0 s（会话首屏）→ 8–20 s（连跑 8 页）→ **24–41 s**（32 页波次内） |
| moli 驱动直连 `goto`（不经 fetch pipeline） | 3.1 / 4.4 s |

排除项：

- **不是 scroll / waitAfterLoad**：同一页 `-scrollCount 0 -waitAfterLoad 0s` 31.8 s、
  `-scrollCount 1 -waitAfterLoad 2s` 23.1 s，两者无差别。
- **不是 network-idle 等待**：给 `waitForNetworkIdle` 加了 debug 统计（rounds/elapsed），
  实测 `idl:0`（0 轮即判定 idle），这一路径没有吃到等待预算。
- **不是上下文启动**：上下文冷启动计入的是 queue 时间，不在任务 DURATION 里。

剩下的特征是：moli 在**同一个进程内连续处理页面时单页成本显著上升**（首屏 4 s → 波次内
24–41 s），而 Chrome 在同形状下稳定在 5 s。这与 §12 的 CDP 直连结果（moli 32 并发仍 2.47 s/页）
不一致，说明劣化发生在产品链路的会话/选项卡复用路径上，而不是 moli 引擎本身。
下一步要定位它，需要在 `LoadComponent` 前后的基座流水线（`pulsar-*` jar）里打点分段计时，
或者对 moli 进程做一次持续负载下的 CPU/heap 采样；本轮未做。

### 13.4 复核中发现的两个新缺陷

1. **`swarm close` 不终止 moli 进程**，下一次 moli 会话拿不到浏览器：任务永久 `queued`。
   现象：`swarm close` 后重新 `create --channel moli` 返回 1×1，但单页提交 600 s 超时；
   此时 `Get-Process moli` 仍是上一个会话的 `moli serve --port 47573`（启动时间早于 close）。
   杀掉 moli 进程 + 重启后端后同一命令立刻恢复（单页 4 s）。
2. **杀掉正在运行的 swarm Chrome 再重建会话**，新上下文会挂到已死浏览器上：
   日志 `JavaScript is not injected` → `__pulsar_utils__ 不可用` → `Failed to parse`，
   整批任务 `failed (expectation failed)`（417）。旧版本表现为「卡 processing」，现在至少
   是显式失败，但根因（复用已死浏览器）仍在。绕过办法：重启后端，不要在会话存活时杀浏览器。

### 13.5 环境备注

本机 `netsh interface ipv4 show excludedportrange protocol=tcp` 显示 Windows 保留了
8265–8364，正好覆盖 dev 后端默认的 8282–8313，后端无法绑定，CLI 报的是误导性的
“Port 8282 was already in use”。本轮改为手动在 18282 起 bundle，并全程用 `--server` 指向。

### 13.6 harness 变更

`bin/tests/run-swarm-throughput.ps1`：

- `-MoliTopology` 新增 `swarm`（默认），moli 与 Chrome 走同一条 `swarm create/submit` 命令；
  旧的 `processes` / `parallel-tabs` 保留为诊断拓扑。
- 新增 `-Server`，把 `--server` 透传给所有 CLI 调用（含 worker job）。
- 新增 `-StrictShape`：默认对 moli 只记录「请求 vs 生效」形状差异，Chrome 形状不符仍直接失败。
- `Get-BatchCounts` 改为解析 `swarm list --batch` 的 `Status: N total, …` 汇总行。
- 报告表改为「请求形状 / 生效形状 / in-flight / 墙钟 / 页数 / 页每分」。

## 14. 形状同构落地（2026-12-18）

§13.2 的两处收窄点都改掉了，核心是**把「每进程几页」与「几个进程」拆开声明**。

### 14.1 契约变更

`BrowserBinaryResolver` 新增可选属性（默认 `null`，Chrome 等现有引擎行为不变）：

```kotlin
/**
 * 一个浏览器进程（一个 browser context）能承受的并发页面数；null = 未声明。
 * 每个 context 是独立进程，因此声明后 swarm 保留请求的 contexts，只压每上下文 tabs。
 * 与 maxConcurrentPages 同时声明时以本项为准。
 */
val maxConcurrentPagesPerContext: Int? get() = null
```

- `MoliBinaryResolver`：`maxConcurrentPages = 1` → **`maxConcurrentPagesPerContext = 1`**。
  moli 的上限本来就是「单进程一个活跃页」（上游 #664），process-per-worker 正是
  Browser4 的 context 模型，所以 4 contexts × 1 tab = 4 个合法 worker。
  > 注：该 clamp 已被 §16 移除——moli 1.1.32 实测每个 context 可并发多个 tab，
  > 现在一个 moli 进程 = 一个 browser context，`--max-open-tabs` 按请求生效。
- `maxConcurrentPages`（引擎整体上限）语义保留，Chrome / lightpanda 都未声明。

### 14.2 三个落点

1. `PulsarSessionManager.clampSwarmConcurrency`：新增第三参数
   `maxConcurrentPagesPerContext`；声明了每进程上限时 `tabs = min(reqTabs, perContext)`、
   **contexts 原样保留**，note 明确写「each context is a separate process」。引擎级上限走原算术。
2. `ChannelAwareBrowserFetcher`：闸门不再是 `Semaphore(1)`，而是
   `pageLoadLimit = 每进程页数 × 会话 contexts`（`4`），并保留「后续更大会话替换信号量」的能力。
   纯算术抽成 `pageLoadLimit(engineCap, perContextCap, contexts)` 便于单测。
3. 上报与回显：`open_session` 新增 `engineMaxConcurrentPagesPerContext`；
   `browser4-cli swarm create` 的 `Effective concurrency` 说明改为「该引擎每个浏览器进程允许
   N 个并发页面，因此收敛 max-tabs、保留 contexts」，不再误报成引擎整体上限。

单测：`SwarmConcurrencyClampTest`（11 个，含 4×8→4×1、空请求保留默认 contexts、
请求已在上限内不动）、`ChannelAwareBrowserFetcherTest`（11 个，含每进程 × contexts 与
引擎整体上限优先级）、CLI `swarm_effective_limits_*`（6 个，含 per-process 文案）。
全部通过；无引擎声明时闸门仍为 `Int.MAX_VALUE`（Chrome 不受影响）。

### 14.3 运行时复核推翻的第三个收窄点：channel 组件的 conf 丢了会话层

形状改完后实测（4×8，生效 `contexts=4, max-tabs=1`）moli 仍然只起 **1 个进程**，4 个并发
页面全部挤在这一个进程里，全部返回空页（`ZeroByteFileException`），单页 60 s 超时。
后端日志给出直接证据：

```
Creating channel-scoped browser components | channel=moli
Permanent privacy context is created | #default | ...\browser\chrome\default
```

`ChannelAwareBrowserFetcher.channelFetcher()` 原来用
`page.conf.toMutableConfig().apply { set(BROWSER_CHANNEL, requested) }` 建 channel conf。
任务 conf 是 `VolatileConfig`，会话配置挂在它的 `fallbackConfig` 上；而
`ImmutableConfig.toMutableConfig()` 走 `MutableConfig(ImmutableConfig)` → `unbox()`，
只拷贝**本层**的 `multiSourceProperties`（`javap -c` 已确认），会话层被整个丢掉。于是 channel
池读到的是服务端默认值：`browser.profile.mode` 缺省 → `DefaultBrowserProfileGenerator` →
**一个 permanent context**；`browser.max.open.tabs` → 8。也就是说：

- `contexts=4` 从来只体现在会话上报里，池里一直只有 1 个 permanent context；
- 之前「1×1 但单页 4 s」之所以能跑通，是因为 tabs 也被压到 1，一个进程刚好一页；
- 这次放开 contexts 后，1 个 context × 8 tabs 把 4 页塞进同一个 moli 进程，正好复现上游
  说的空页形态。

修复：`channelConfFor()` 以会话层为基底（`(pageConf as? VolatileConfig)?.fallbackConfig`），
并显式物化池/启动所需的会话键（profile mode、contexts、tabs、display mode、launch policy、
profile path），单测 `the channel conf carries the session pool keys` 钉住。

### 14.4 复核结果（全新 data dir，MockSite 18080，moli 4 contexts × 1 tab）

| 场景 | 之前 | 现在 |
|---|---|---|
| `swarm create` 回显 | `contexts=1, max-tabs=1`（引擎级上限） | `contexts=4, max-tabs=1` + per-process 说明 |
| moli 实际进程数 | 1 | **4**（每个 context 一个 `moli serve`） |
| 8 页 | 143 s（1×1） | **32 s，8/8 成功** |
| 32 页单波 | 未测（160 页 1×1 约 43.7 s/页） | **62 s，16/32 成功**，16 页 `empty page content: 0 bytes` |

同环境下 Chrome 32 页单波（4×8）为 **48.2 s，24/32 成功**，8 页失败同为冷启动竞态，
说明失败不是 moli 独有；moli 的成功率（50%）仍低于 Chrome（75%），且几乎全部落在
`0 bytes`，与上游 #664 的空页症状一致——单进程一页的上限已经守住（4 个进程、每进程 1 页），
所以这不再是「同进程多标签」问题，而是**冷启动/首批页面**的竞态，下一步单独定位。

### 14.5 环境注意（本轮踩到，已确认）

给 moli 关掉私网阻断需要**两条路都设**：只设服务端参数 `--moli.block-private-networks=false`
时，本轮实测 moli 启动命令仍带 `--block-private-networks`（16:10 的进程命令行），页面 60 s
`Timeout to wait for document ready`；只设环境变量 `MOLI_BLOCK_PRIVATE_NETWORKS=false` 时，
上一轮同样失败。两者同时设置后页面正常。用 MockSite/本地静态页验证 moli 时必须同时设置，
并在启动后确认 `moli.exe` 命令行里**没有** `--block-private-networks`。

### 14.6 harness 修复

`run-swarm-throughput.ps1` 报告段用 `$arm = $report[$armName]`，PowerShell 变量名大小写不敏感，
`$arm` 与 `[ValidateSet]` 约束的 `$Arm` 是同一个变量，赋 hashtable 直接抛参数校验错误、
报告未生成。已改名为 `$armReport`（并保留注释说明原因）。

## 15. 冷启动 0 字节/408 的根因定位（2026-12-18 续）

### 15.1 复现（不依赖 MockSite）

用 `python -m http.server 18081` 服务一个静态商品页，后端 18282（`--moli.block-private-networks=false`
**且**环境变量 `MOLI_BLOCK_PRIVATE_NETWORKS=false`），moli 会话：

- 1 context × 1 tab，3 页：105 s **3/3 成功**（≈35 s/页，含冷启动）。
- 4 contexts × 1 tab，8 页：6 成功、2–4 失败。
- 同条件 `--profile-mode TEMPORARY`：5 成功、3 失败 —— **与 profile mode 无关**。

失败任务的终态不是 `0 bytes`，而是：

```
Page fetch failed with status 408 (retry budget exhausted after 4 attempts: No driver available)
```

### 15.2 根因链

`MultiPrivacyContextManager.runWithPrivacyContextChecked()`：

```kotlin
if (!privacyContext.hasWebDriverPromise()) {
    logger.warn("No driver available | {} | promised: {} | state: {} | retry #{} | {}", ...)
    return FetchResult.crawlRetry(task, delay = Duration.ofSeconds(10), "No driver available")
}
```

日志证据（同一秒内 4 个任务）：

```
No driver available | 001 | promised: 0 | state: {active,isActive,isFullCapacity,browser:001,...}
... got 1601 0 <- 0 in 0s ... Retry(1601) rs: No driver available
... got 408 0 ... retry budget exhausted after 4 attempts: No driver available
```

链条：context 池还没有可承诺的 driver（moli 一个进程冷启动 30–60 s）→ 每个等不到 driver 的页面
按 **10 s 延迟 × 4 次重试** 消耗爬取预算（≈40 s）→ 预算在 context ready 之前耗尽 → 终态 408。

这解释了 §14.4 里两个看起来不同的现象：`0 bytes` 与 `No driver available` 是同一上游
（页面在容量就绪前被 fetch）在不同时刻的两个分支——先拿不到 driver 的以 408 结束；拿到
正在冷启动/半就绪 tab 的则以空捕获结束（`<- 13.88 KiB` 但 content 0）。

### 15.3 结论与建议修复（未实现，需单独批准）

- 等待可用容量**不应消耗爬取重试预算**，也不应用固定 10 s × 4 猜冷启动时长。
  建议在 `runWithPrivacyContextChecked` 引入与 `FetchWaitListener` 一致的等待心跳，
  按时间预算（如 `browser.task.wait.max`，默认 120 s）等待 promise，而不是 `crawlRetry`。
- 该改动位于核心（所有引擎共享），按 AGENTS.md 需要批准与回归证明（Chrome 行为会从
  “40 s 后失败”变为“最多等 120 s”）。
- 在此之前，moli 4 并发下的失败率不能归因于并发形状：形状（4 processes × 1 tab）已确认正确。

### 15.4 更正：§15.2 的“moli 冷启动 30–60 s”是误判（复查）

直接测量 `moli.exe serve --host 127.0.0.1 --port <p> --layout` 到 CDP 端口就绪：

| 场景 | 实测 |
|---|---|
| 单进程，首次（文件缓存冷） | 3475 ms |
| 单进程，第二/三次 | 1412 ms / 1322 ms |
| 4 进程并发启动 | **4857 ms（4/4 就绪）** |

moli 的真实启动成本是**秒级**，不是 30–60 s。那个数字来自 `swarm create` 的产品提示文案
（`browser contexts are starting in the background (~30-60s on a fresh session)`，§14 曾据此
写进环境备注），它把“product 侧上下文后台预热”的经验值当成了引擎启动时间。

因此 §15.2 的因果链**撤回**：`No driver available` 不能解释为“40 s 重试预算 < 60 s 冷启动”。
1×1 三页 105 s（≈35 s/页）也不是启动开销，而是每页内部成本（§13.3 已排除滚动与网络空闲）。
真正原因仍需一次有效复现来判定，候选：

1. 池里可服务的 context 数少于 gate 放行数（日志 state 只出现 `001 | isFullCapacity`，
   `promised: 0`），页面**永远**等不到 driver，多等也不会成功；
2. 该状态与 `browser.context.number` 是否真正进入 channel 池的 conf 有关（§14.3 同类问题）。

验证步骤（待执行）：后端以 `--moli.block-private-networks=false` 启动并确认 18282 监听
**之后**，`swarm create --channel moli --max-browser-contexts 4` → 提交 8 页 → 每 2 s 采样
`Get-Process moli` 并抓 `privacy context is created` / `state:` 完整行，确认 context 数是否为 4。
（上一轮采样得到全 0，是因为后端未真正启动，`swarm create` 落到了 CLI 自起的 dev 后端上，
数据无效，不可作为结论。）

## 16. moli 的 browser context 与多 tab 模拟（2026-12-18，已落地）

### 16.1 moli 仓库中的正确用法（moli 1.1.32 源码 + CDP 探针）

- **原生 browser context**：`Target.createBrowserContext`（`moli-protocol/src/domains/target/browser_context.rs`）
  在一个 moli 进程内创建隔离的临时 context（独立存储分区、可选 proxy）；`persistentPartitionId`
  会被明确拒绝（`PersistentBrowserContextNotSupported`），只有 `moli serve --profile-dir <dir>`
  的默认 context 支持持久化。
- **context 内多 tab**：`Target.createTarget { browserContextId }` 在指定 context 创建 tab，
  不传 `browserContextId` 则落到默认 context。同一 context 的 tab 共享 cookie/localStorage，
  `sessionStorage` 与 JS 隔离；`Target.disposeBrowserContext` 关闭 context 下所有 tab，不影响其他
  context；`Target.getTargets` 正确返回各 tab 的 `browserContextId`。
- **CDP 连接方式**：moli 同时支持 `/devtools/browser/<id>` 的 browser 级 WebSocket 与
  `Target.attachToTarget(flatten=true)` 会话复用；这是 moli 测试与 Playwright 使用的多 tab 模式，
  而不是每个 tab 新建 browser/page 两条连接。

探针结果（`node` + 本地延迟 1.5s 的 HTTP server，单 moli 进程）：

| 场景 | 结果 |
|---|---|
| 1 个原生 context × 4 tab（1.5s 延迟） | ≈1.7 s 全部完成（并行） |
| 1 个默认 context × 8 tab（1.5s 延迟） | 3242 ms 8/8 完成（受 `--http-max-host-connections` 默认 6/主机限制，两波） |
| 4 个原生 context × 8 tab（单进程，1.5s 延迟） | 3260 ms 32/32 完成 |
| context 存储隔离 | 同 context 两 tab 共享 localStorage；跨 context 为 null；sessionStorage 按 tab 隔离 |
| `Target.disposeBrowserContext` | 该 context 所有 tab 消失，其他 context 的 tab 仍可求值 |
| 两个 moli 进程共用同一 `--profile-dir` | 第二个进程竞态起不来（profile 锁），因此每个 context 必须独立目录 |
| `moli fetch --profile-dir <dir>` 连续两次 | 第二次读到第一次写入的 localStorage（持久化用法正确） |

结论：Browser4 的「browser context」用一个带独立 `--profile-dir` 的 `moli serve` 进程模拟；
context 内多个 tab 共享该进程的默认原生 context；tab 复用一条 browser 级 WebSocket 的 flatten 会话。
原生 `Target.createBrowserContext` 适用于 TEMPORARY 的单进程多 context 优化，但持久化分区不可用、
且需要 core 侧 BrowserId↔browserContextId 映射，本轮不改产品模型。

### 16.2 产品改动

1. `MoliBinaryResolver`：移除 `maxConcurrentPagesPerContext = 1`；会话恢复为请求的
   `contexts=4, max-tabs=8`（与 Chrome 一致）。
2. `BrowserBinaryResolver` 新增四参数 `buildCdpStartCommand(..., profileDir)`，默认委托原方法；
   `DefaultBrowserFactory.launchNonChromium` 传入 `browserId.userDataDir`；`MoliBinaryResolver`
   追加 `--profile-dir <abs path>`，让每个 Browser4 context 绑定独立存储分区。
3. `MoliBinaryResolver.connectCdp` 改为单 socket flatten CDP：通过 core 新增的
   `openSingleSocketChromeService(host, port, browserWebSocketUrl, transportFactory)`，用
   `JdkWebSocketTransportFactory` + `PayloadAdaptingTransport`（同时应用 `MoliCdpEventPatch`
   与 `MoliCdpCommandPatch`）复用一条 browser WS，每 tab 一个 flatten session。
   旧的 `MoliChromeService` per-tab 双连接路径保留为无 browser WS URL 时的 fallback，并给
   `createDevTools` 增加了 3 次 transport connect 重试与退避。
4. 单测：`MoliServiceLoaderTest` 新增 `moliResolverAllowsMultipleTabsPerContext`，断言
   `maxConcurrentPagesPerContext == null`；原有 `MoliProtocolBridgeTest` /
   `SingleSocketChromeServiceTest` 通过。

### 16.3 验证

- 命令：`swarm create --channel moli --max-browser-contexts 4 --max-open-tabs 8 --profile-mode TEMPORARY`
  输出 `Swarm session created: SWARM (display=HEADLESS, contexts=4, max-tabs=8)`，无 clamp 说明。
- 全新后端提交 32 个 `example.com` 页面：32/32 成功；同时存在 4 个 moli 进程，命令行各自带
  不同的 `--profile-dir`，每个进程 8–9 个 page target（8 tabs/context，另 1 个 spare）；
  端到端跑通多 context × 多 tab。




