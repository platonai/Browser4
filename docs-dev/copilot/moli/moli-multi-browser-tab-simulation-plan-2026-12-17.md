# moli「多套独立浏览器 × 每套多标签」模拟方案

- 日期：2026-12-17
- 状态：已落地（§14–§16），验证进行中（§17；未验边界见 §17.5–§17.6）
- 关联：[吞吐对比方案](../swarm-throughput-comparison-plan-2026-12-17.md)、issue #664 / #677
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

> 本节在 2026-12-18 复查后按**当前代码**重写。原表有两行已被 §16 的改动推翻
> （resolver 声明、产品层钳制），两行需要限定版本与场景（空页、tab 端点），一行行号失效。

| 事实 | 证据（当前代码） |
|---|---|
| moli **不再声明**任何并发上限（每进程、整机都没有） | `MoliBinaryResolver.kt:84` 注释「不再声明 maxConcurrentPagesPerContext」；`MoliServiceLoaderTest.moliResolverAllowsMultipleTabsPerContext` 断言 `maxConcurrentPagesPerContext` 与 `maxConcurrentPages` 均为 `null` |
| moli 以 CDP server 形式启动，端口与 profile 目录均可配 | `MoliBinaryResolver.kt:185-210`：`moli serve --host <h> --port <p> --layout [--profile-dir <abs>]` |
| 每个 browser context = 一个带独立 `--profile-dir` 的 moli 进程 | `MoliBinaryResolver.kt:195-197`；两个进程共用同一 profile 会因锁竞态起不来（§16.1 探针） |
| context 内多 tab：一条 browser 级 WebSocket + `Target.attachToTarget(flatten)` | `MoliBinaryResolver.connectCdp`（`:95`）走 `openSingleSocketChromeService`；`MoliChromeService`（HTTP 端点 + per-tab 连接）仅作无 browser WS URL 时的 fallback |
| 同进程多 tab **可以并行**（推翻了「只能一页」的旧结论） | §16.1 探针：1 context × 4 tab ≈1.7 s 全部完成；8 tab 3242 ms 8/8；4 contexts × 8 tabs 3260 ms 32/32。上限不是 tab 数，而是 `--http-max-host-connections`（默认 6/主机） |
| 6–12 并发 tab 出空页、单 tab 37–40 s/页 | **仅限 moli 1.1.28 + 重页面（Amazon, #664 I4）**；1.1.32 本地探针未复现，真实站点仍需观察 |
| 产品层**不再**把 moli 钳制到 1 页 | `clampSwarmConcurrency`（`PulsarSessionManager.kt:1983`）仅在引擎声明上限时收敛；moli 不声明 → 请求的 `4×8` 原样落地（§16.3 实测） |
| CLI 已有 tab 原语 | `commands.rs:3681-3770`：`tab list` / `tab-new` / `tab-close` / `tab-select`（均映射 `browser_tabs` 的 action） |

结论（已由探针回答，不再是待验项）：**多 tab 在协议上存在且能并行**，产品也已按
「1 context = 1 进程 + N tabs」实现。剩下的风险不是「能不能并行」，而是
**真实站点上单进程多 tab 的捕获稳定性**（空页）——这属于 §17.3 的闸门/池容量一致性范畴。

> §4 的三档模拟形态（T1/T2/T3）与选择规则是**探针之前**的方案分支，现已被产品实现取代：
> 当前形态是「4 contexts × 8 tabs = 32 in-flight」（§16.3），不需要在 T1/T2/T3 之间选择。
> 保留该节仅用于理解历史取舍与 in-flight 口径。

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

> 说明：§5–§9 是探针之前的设计分支与待确认项，均已执行或被 §10–§16 取代，仅作为历史取舍保留。

## 5. 前置探针 P0（历史：已由 §10 执行）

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
| P0 探针 | 新增 `bin/tests/moli/probe-moli-tabs.ps1` | 纯 CDP + 产品层交叉验证，不改产品代码 |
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

> 说明：§10–§15 是按时间记录的调研/修复日志，部分结论已被后续章节推翻：§10–§12 为 CDP 直连对照；§13–§15 的「每进程 1 页」约束已在 §16 移除；§15.2 的因果链已被 §15.4 撤回。

脚本：[probe-moli-tabs.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/probe-moli-tabs.ps1)
产物：`target/probe/moli-tabs/mocksite/tabs.json`、`target/probe/moli-tabs/mocksite/tabs.md`（`target/` 为构建产物目录，可能已被清理，可按脚本重跑重建）。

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

T1 已实现在 [run-swarm-throughput.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/run-swarm-throughput.ps1)：
`-MoliTopology parallel-tabs -MoliBrowsers 4 -MoliTabsPerBrowser 8`，CDP 辅助函数抽到
[moli-cdp.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/moli-cdp.ps1)。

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

产物：`target/throughput/mock-160-cdp/throughput.json`、`target/throughput/mock-160-cdp/throughput.md`（构建产物目录，可能已清理，可按脚本重跑重建）。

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
4. moli 的墙钟耗时是 Chrome 的 0.30（47.1 / 157.4），吞吐约为 Chrome 的 3.3 倍，内存约为 1/5.6。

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

`bin/tests/moli/run-swarm-throughput.ps1`：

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
请求已在上限内不动）、`ChannelAwareBrowserFetcherTest`（11 个，§16.4 新增配置链用例后为
12 个，含每进程 × contexts 与引擎整体上限优先级）、CLI `swarm_effective_limits_*`（6 个，含 per-process 文案）。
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

### 14.5 环境注意（本轮踩到，根因见 §16.4）

给 moli 关掉私网阻断需要**两条路都设**：只设服务端参数 `--moli.block-private-networks=false`
时，本轮实测 moli 启动命令仍带 `--block-private-networks`（16:10 的进程命令行），页面 60 s
`Timeout to wait for document ready`；只设环境变量 `MOLI_BLOCK_PRIVATE_NETWORKS=false` 时，
上一轮同样失败。两者同时设置后页面正常。

> 修正（§16.4）：只设服务端参数不生效，根因不是 moli 的环境变量语义，而是
> `ChannelAwareBrowserFetcher.channelConfFor` 拷贝配置时丢掉了整个 fallback 链（session →
> server config → system properties），服务端 `moli.*` 配置根本没到 resolver。该缺陷已修，
> channel conf 改为以会话配置链为 fallback 的 volatile 层；修复后服务端属性应能单独生效
> （真实运行需复核，见 §17.2 验证项）。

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

### 15.2 根因链（已被 §15.4 撤回，仅保留记录）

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

### 15.3 结论与建议修复（已实现，见 §17.8.15，2026-12-19）

- 等待可用容量**不应消耗爬取重试预算**，也不应用固定 10 s × 4 猜冷启动时长。
  已在 `runWithPrivacyContextChecked` 引入与 `FetchWaitListener` 一致的等待心跳，
  按时间预算 `browser.task.wait.max` 等待 promise，超时后才回落到 `crawlRetry`；
  预算未显式配置时跟随非 SPA 每页超时 `fetch.task.timeout`（典型抓取默认 `PT10M`），
  SPA 模式（1000 天）回退 10 分钟，见 §17.8.16。
- 该改动位于核心（所有引擎共享）；已于 2026-12-19 经用户明确指令实现（§17.8.15），
  补了虚拟时钟单测与 moli 产品链路回归（Chrome 默认路径未改变，仅池暂未 promise 时等待）。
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

> 2026-12-27 修正：本节的多 tab 能力与 profile 语义仍然成立，但"8 tab 并行完成"只是墙钟成立——实测每页 `navigate` 被拉长 4–5 倍，且当时的"N 在飞"受 CLI 提交节拍限制。数据、归因与使用建议见 **§18**。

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
   `maxConcurrentPagesPerContext == null` 与 `maxConcurrentPages == null`；原有
   `MoliProtocolBridgeTest` / `SingleSocketChromeServiceTest` 通过。

### 16.3 验证

- 命令：`swarm create --channel moli --max-browser-contexts 4 --max-open-tabs 8 --profile-mode TEMPORARY`
  输出 `Swarm session created: SWARM (display=HEADLESS, contexts=4, max-tabs=8)`，无 clamp 说明。
- 全新后端提交 32 个 `example.com` 页面：32/32 成功；同时存在 4 个 moli 进程，命令行各自带
  不同的 `--profile-dir`，每个进程 8–9 个 page target（8 tabs/context，另 1 个 spare）；
  端到端跑通多 context × 多 tab。

### 16.4 配置层修复：channel conf 保留会话/服务端配置链

复查发现 §14.3 的 `channelConfFor` 仍会丢配置：`MutableConfig(conf)`（以及
`pageConf.toMutableConfig()`）构造时委托 `MultiSourceProperties(props)`，后者只保留
`loadDefaults` 标志，既不复制内存值也不保留 fallback 链。任务 conf → 会话 conf → 服务器
配置 → 系统属性这条链整体丢失，只剩显式物化的 7 个会话池键；服务端 `moli.*`
（如 `moli.block-private-networks`，即 §14.5 的现象）、`moli.path` 等引擎配置因此到不了
`MoliBinaryResolver`。

修复：`channelConfFor` 改为构造以会话配置链为 fallback 的 `VolatileConfig`
（`VolatileConfig(sessionConf ?: pageConf)`，并继承 `environment`），只在顶层覆写
`BROWSER_CHANNEL` 与显式物化的会话池键，其余键按原链路解析。单测新增
`the channel conf resolves the server config behind the session layer`（服务器 → 会话 →
任务三层），断言 `moli.block-private-networks=false` 与 `moli.path` 可读；
`ChannelAwareBrowserFetcherTest` 增至 12 个。修复后服务端属性应能单独生效（真实运行仍按
§17.2 验证）。

## 17. 测试方案（与最新代码对应，2026-12-18）

§16 的代码把 moli 从「每进程 1 页」放开到「4 contexts × 8 tabs」，下面这张清单是**针对当前代码**
的验证方案，不是 §13–§15 时期（声明 1 页）的方案。四处此前遗漏、现在补全：

### 17.1 单测回归清单（改动任一项即全跑）

| 改动点 | 套件 | 关键断言 |
|---|---|---|
| `clampSwarmConcurrency` | `SwarmConcurrencyClampTest` | 未声明上限时形状不变；per-process 上限只压 tabs；请求已在上限内返回 null |
| `pageLoadLimit` / `channelConfFor` / `ChannelGate` | `ChannelAwareBrowserFetcherTest` | `perContext × contexts`；会话键物化；服务器配置链保留（§16.4）；无声明时 `Int.MAX_VALUE` |
| moli resolver 声明 | `MoliServiceLoaderTest` | `moliResolverAllowsMultipleTabsPerContext`：`maxConcurrentPagesPerContext` 与 `maxConcurrentPages` 均为 `null` |
| 单 socket flatten CDP | `SingleSocketChromeServiceTest` / `MoliProtocolBridgeTest` | 会话复用与事件修补 |
| CLI 回显文案 | `cargo test --bin browser4-cli swarm_effective_limits` | per-process / engine-wide / reuse 三种文案互斥 |

```powershell
.\mvnw.cmd -o test -pl browser4-core/browser4-protocol "-Dtest=ChannelAwareBrowserFetcherTest" "-Djacoco.skip=true"
.\mvnw.cmd -o test -pl browser4-rest "-Dtest=SwarmConcurrencyClampTest" "-Djacoco.skip=true"
.\mvnw.cmd -o test -pl browser4-plugins/browser4-browser-moli "-Dtest=MoliServiceLoaderTest" "-Djacoco.skip=true"
cargo test --manifest-path cli/browser4-cli/Cargo.toml --bin browser4-cli swarm_effective_limits
```

> 已修正：原注记提到的测试旧注释已在 §16 更新为「Contract, not moli's current
> declaration」；§16.4 另新增服务端配置链回归用例；§17.8 修复实际形状后
> `ChannelAwareBrowserFetcherTest` 现为 19 个（新增会话形状作用域、系统属性遮蔽、任务层覆盖优先与 attached 共享路径等用例），
> `BrowserProfileGeneratorFactoryTest` 新增 JVM 系统属性无污染回归用例（4 个），
> `PulsarSettingsTest` 新增会话级 context 数量、系统属性隔离与覆盖校验用例（28 个）；
> `SwarmConcurrencyClampTest` 仍为 11 个，CLI `swarm_effective_limits_*` 仍为 6 个。

### 17.2 形状证活（三件套齐了才算数）

| 观测点 | 期望（当前代码） | 不期望 |
|---|---|---|
| `swarm create` 回显 | `contexts=4, max-tabs=8`，**无** clamp / `Effective concurrency` 说明 | 出现 max-tabs=1 或 per-process 文案（说明旧声明还在） |
| `Get-Process moli` | 4 个进程；命令行各自带**不同** `--profile-dir` | 1 个进程，或 4 个进程共用同一 profile（第二进程会因 profile 锁起不来） |
| 后端日志 | `allowed: 4`；每个进程 8–9 个 page target | 只有 `browser:001 | isFullCapacity` |
| `open_session` 上报 | 不含 `engineMaxConcurrentPagesPerContext` 字段 | 出现该字段（声明确实移除干净） |
| 服务器配置透传（§16.4） | 只设服务端 `--moli.block-private-networks=false` 时 moli 命令行**不含** `--block-private-networks` | 仍带该参数（配置链又断了） |

启动前后各采样一次（每 2 s 连续 60 s），因为 context 是按需创建的，单点采样会把「还没建」误读成「建不出来」。

### 17.3 闸门与池容量一致性（§16 放开声明后的新增风险）

moli 现在**不声明**上限 → `pageLoadLimit` 返回 `Int.MAX_VALUE`，fetcher 闸门对 moli 完全放开，
只剩池的 `tabs × contexts` 兜底。因此必须验证：

1. 32 页并发提交时 in-flight 达到 32（4×8），且**不出现** `No driver available`。
   in-flight 的观测方法需固定：按后端 `LoadComponent` 起止时间戳回放，或同时段 2 s 采样各
   moli 进程的 page target 数，二选一写进报告，不能只看提交页数。
   口径提醒：同主机同进程的 HTTP 连接池默认 6/主机（§16.1 探针已观测 8 tab 分两波），
   因此「32 in-flight」是**页面级**并发；Chrome 每进程同受 6 连接/主机约束，报告中注明这是
   同口径比较。
2. 若出现 `Channel fetch finished | waited=…ms` 或 `No driver available`，说明闸门与池容量不一致
   （§15 的老症状），要回查 `channelConfFor` 物化的会话键与服务端配置链（§16.3/§16.4）；
3. 池满时的等待语义已实现（§15.3 / §17.8.15）：池暂未 promise 时按 `browser.task.wait.max` 等待并发送心跳，超时才回落 crawl retry；高负载下仍应把 `No driver available` 与空捕获分开计数；
   通过标准：32 页波次中 `No driver available` = 0、`0 bytes` 空页 = 0。

跨会话 gate 扩容（`gateFor` 中 `needed > existing.permits` 替换信号量）在“无引擎声明上限”的现状下
不会走到，当前仅由单测与代码审查覆盖；将来若有引擎重新声明 per-process 上限，需要补一条
「2 contexts 会话 → 4 contexts 会话，第二轮不被旧信号量卡住」的实测。

### 17.4 改动 → 验证点映射

| 最新改动 | 验证方式 |
|---|---|
| moli 移除 per-process 声明 | 17.1 的 `MoliServiceLoaderTest` + 17.2 回显 |
| `buildCdpStartCommand` 四参数 + `--profile-dir` | 17.2 进程命令行互不相同 |
| 单 socket flatten CDP | 17.1 两个桥接测试 + 32 页 32/32（§16.3） |
| `channelConfFor` 会话键物化 + 配置链保留（§16.4） | 17.1 服务端配置链用例 + 17.2 的 `allowed: 4`、进程数与服务器属性透传 |
| `pageLoadLimit` / `ChannelGate` | 17.1 纯算术；moli 走 MAX 分支，由 17.3 兜底 |
| CLI / 上报文案 | 17.1 CLI 用例 + 17.2 回显与字段缺失 |

### 17.5 已验 / 未验边界

- 已验：§16.3 的 4 contexts × 8 tabs、32/32 成功、每进程独立 `--profile-dir`；moli 启动 1.3–4.9 s（§15.4）；§16.4 的配置链修复（单测）；§17.7 的真实站点空页回归（Quotes to Scrape L3 `/js/` 与 ScrapeMe Live L2 商品页，1/2/4/8 tab 均 0 空页、0 超时）；§17.8.3 修复实际形状后的产品路径 4×8 形状证活（32 页 × 1 波：Chrome 4 个顺序上下文、moli 4 个进程各自独立 `--profile-dir`，峰值 in-flight 30/31，32/32，0 空页、`No driver available` 0）；§17.8.4 修复后完整 160 页（5 波）产品路径 4×8 复跑：Chrome 160/160（182.8 s，52.5 页/min，p50/p90 18.4/25.2 s，RSS 峰值 16453 MiB），moli 160/160（447.6 s，21.4 页/min，p50/p90 18.1/25.3 s，RSS 峰值 695.7 MiB），两臂 0 bytes 空页 = 0、`No driver available` = 0、单波峰值 in-flight 26–31（任务起止区间回放）；**根因修复（单 socket 发送串行化 + 臂间清理）后的干净复跑 §17.8.6**：moli 160/160、163.6 s、58.7 页/min（0 重试、`Illegal web driver` 0、`Send pending` 0），Chrome 160/160、188 s、51.1 页/min，两臂稳态波次均约 28–32 s；**会话关闭释放通道作用域浏览器池 §17.8.7**：`swarm close` 后 Chrome/moli 进程均归零，冒烟双臂 16/16（4×8，27.3/26.9 s）；**真站超时验证 §17.8.8（闸门 5）**：moli `Target.createTarget(url)` 对真实慢页 9.4–10.2 ms 返回（不等待导航），attach 2.5–5.5 ms，产品链路 12 个真实慢页（23.7–40.8 s）全部 200、无任何超时/重试；**多站点多轮稳定性 §17.8.9**：5 轮 × 32 页（Quotes 静态/JS、Books、ScrapeMe 四站混合、每轮新建会话）共 160 页全部 200、内容选择器命中 160/160、0 重试/0 空页/0 超时，moli RSS 峰值 960–976 MiB 无增长；**小时级长跑 §17.8.14**：MockSite 4×8 连续 23 轮 × 160 页 = 3680 页 / 62.3 分钟全部 200、0 失败/0 空页/0 错误信号，RSS 峰值 729 MiB、每 10 分钟平台期 714–729 MiB 无增长。
- 未验：真实站点小时级长跑（MockSite 小时级长跑已补：§17.8.14 62.3 分钟 / 3680 页；真实站点仍为 §17.8.9 的 5 轮 / 160 页 ≈ 3 分钟）；
  跨会话 gate 扩容（当前无引擎声明，无法实测）；
  Amazon #664 现场的原始空页症状（本轮 moli 收到 Amazon 反爬 interstitial，非有效商品样本，见 §17.7）；
  single-socket 主路径的 transport 连接重试已补齐（§17.8.12：与 fallback 一致，3 次独立 transport + 250 ms×次数退避；`createTarget` 10 s 超时在慢站上的表现见 §17.8.8）；moli 4×8 下的 `Page fetch is being retried: Illegal web driver` 根因已定位并修复（§17.8.5/§17.8.6：单 socket 并发 `sendText` 撞 JDK `Send pending`，干净复跑 0 次）；`swarm close` 不释放通道作用域浏览器池的问题已修复（§17.8.7：最后使用该池的会话关闭时释放 Chrome/moli 进程）。

### 17.6 复跑验收闸门与已知阻塞项

**闸门（全部满足才算「与 Chrome 对齐」）**

1. **形状**：§17.2 全部满足（4 进程、独立 `--profile-dir`、`contexts=4, max-tabs=8`、无 clamp 回显、服务器配置透传）。
2. **产品路径 4×8 复跑**：§13.1 的同一条 `swarm create/submit` 命令，Chrome 与 moli 各跑完整 160 页
   （MockSite），报告请求形状/生效形状/in-flight/墙钟/页每分/成功率/空页率/p50/p90/RSS；
   moli 要求 `0 bytes` 空页 = 0，`No driver available` 计数单独列出。§13.2 是在声明仍为 1×1 时测的，
   这是 §16 之后的首次同参数对照，也是本方案「32 路并发与 Chrome 对齐」目标的唯一证据。
   > 状态（2026-12-19）：2026-12-18 首轮因实际只有 1 permanent context（1×8）形状闸门失败，见 §17.8.1；
   > 修复后 32 页 × 1 波已验证真实 4×8（§17.8.3）；**完整 160 页（5 波）复跑已于 2026-12-19 完成**
   > （§17.8.4）：两臂 160/160、0 失败、`0 bytes` 空页 = 0、`No driver available` = 0，闸门 1–3 通过。
   > 同日进一步还原 moli 吞吐差距为单 socket 发送竞态，修复后干净复跑见 §17.8.6：moli 160/160、163.6 s、58.7 页/min，
   > 0 重试、`Illegal web driver` 0、`Send pending` 0、`Critical memory` 0，与 Chrome 稳态波次持平。
3. **闸门/池**：按 §17.3 的观测方法与通过标准执行（`No driver available` = 0、`0 bytes` = 0）。
4. **真实站点回归门**：按 `docs-dev/test-scraping-sites.md` 选已验证的 L3 站点（Quotes to Scrape `/js/` 等；
   Amazon 属第三梯队反爬站点，本轮 moli 只拿到反爬 interstitial，见 §17.7），
   1→2→4→8 tab 递增、每档 ≥1 波，以内容选择器命中数为判据（不是只看 body 非空），空页率与超时率均为 0
   （或给出明确可接受阈值并留档）。本轮执行记录见 §17.7。
   复发时的回滚手段：临时恢复 `MoliBinaryResolver.maxConcurrentPagesPerContext = 1`（或配置覆盖）
   并回滚 §16 的声明移除。
5. **真站超时验证**：确认 `Target.createTarget`（默认 10 s 超时）与 single-socket attach 在慢站/重站上不先超时；
   若 moli 的 `createTarget(url)` 会等待导航，需要评估并放宽超时。
   > 状态（2026-12-19）：已通过，见 §17.8.8。moli `Target.createTarget({url})` 对真实慢页 9.4–10.2 ms 返回、
   > 不等待导航；attach 2.5–5.5 ms；产品 single-socket 链路 12 个真实页面（单页 23.7–40.8 s，全部 >10 s）
   > 12/12 成功且 0 超时/0 重试，无需放宽超时。

**已知阻塞/前置项（不处理会制造假失败）**

- §13.4-1：`swarm close` 不终止 moli 进程 → 已于 §17.8.7 修复（`closeSession` 释放通道作用域池 + 非 Chromium 关闭修复）。
- §13.4-2：杀掉存活 Chrome 后重建会话会复用死浏览器 → 已于 §17.8.11 修复（检测到通道作用域池浏览器死亡后重建会话并释放死池）。
- §15.3：池满等待语义 → 已于 §17.8.15 实现（`browser.task.wait.max`，默认 120 s，FetchWaitListener 心跳，超时回落 crawl retry）；32 并发统计仍应将 `No driver available` / `0 bytes` 分开归因。
- 验证目前主要靠单测 + 手动脚本，PR/CI 门禁不含 moli 二进制回归；「1 进程 × 8 tab 并行且全部非空」已有
  可重复脚本 `bin/tests/moli/probe-moli-tabs.ps1` / `run-moli-regression.ps1`（§17.7），关键基线已归档到
  `docs-dev/copilot/moli/moli-multi-browser-tab-baselines-2026-12-19.json`（§17.8.13）；PR/CI 门禁接入 moli 回归仍未做。
- 已知实现风险（已修复，2026-12-19，见 §17.8.10）：`SingleSocketChromeService.createDevTools`/`closeTab`
  原先在全局 `devToolsLock` 内做同步 CDP RPC（10 s 超时），同进程一个 tab 卡住会阻塞其余 tab 的
  attach/close；已改为读写锁 + 每个 tab 独立锁，并补并发测试。

### 17.7 真实站点空页回归执行记录（2026-12-18）

环境：moli 1.1.32（`Chrome/156.0.8078.74`），Windows 11，单个 `moli serve --profile-dir <tmp>` 进程；
探针 `bin/tests/moli/probe-moli-tabs.ps1` 每档新建 N 个 target、并发 `Page.navigate`，档间用唯一
`?b4probe=<stamp>` 避免跨档 HTTP 缓存。探针已增强：记录每个 target 的 `title`、`bodyLength`、
内容选择器命中数 `matches`，并支持 `-ContentSelector`（命中数 > 0 才算有内容；body 非空不再足够）。

| 站点 | 级别 / 判据 | N=1 | N=2 | N=4 | N=8 | 空页 / 超时 |
|---|---|---|---|---|---|---|
| Quotes to Scrape `/js/` | L3（已验站），`.quote` 应命中 10 条 | 1/1，p50 7.2s，RSS 59.4 MiB | 2/2，p50 2.45s，RSS 65.2 MiB | 4/4，p50 2.7s，p90 2.72s，RSS 76.6 MiB | 8/8，p50 2.75s，p90 3.37s，RSS 95.6 MiB | **0 / 0** |
| ScrapeMe Live `/shop/Bulbasaur/` | L2 电商详情，`.product_title` 命中 1 | 1/1，p50 11.06s，RSS 72.2 MiB | 2/2，p50 11.05s，RSS 89.9 MiB | 4/4，p50 13.74s，p90 15.13s，RSS 108.5 MiB | 8/8，p50 13.26s，p90 20.6s，RSS 147.9 MiB | **0 / 0** |
| Amazon `/dp/B0CHWRXH8B` | #664 现场（第三梯队反爬站） | body≈142 chars，title=`Amazon.com` | 同左 | 同左 | 同左 | 非空但为 **interstitial** |

判定：

1. **通过（真实站点空页回归）**：在已验证的 L3（Quotes to Scrape `/js/`，JS 渲染 10 条 quote）
   与 L2 电商详情页（ScrapeMe Live 商品页）上，moli 1.1.32 单进程 1→2→4→8 并行 tab 全部命中内容
   选择器，空页率 0、超时 0，8 tab 的 p90 分别为 3.37 s / 20.6 s，RSS 95.6 / 147.9 MiB。
2. **Amazon 不作为有效样本**：moli 收到的页面 `document.title=Amazon.com`、
   `body.innerText` 仅约 142–146 字符（"Click the button below to continue shopping / Continue shopping"），
   HTML 约 3.5 KB —— 是 Amazon 反爬 interstitial，不是商品页。若只看「body 非空」会误判为 8/8 通过，
   所以判据必须是内容选择器（商品页可用 `#productTitle`）。#664 在 Amazon 的原始空页现象本轮**未复核**，
   需要在带会话/代理/反爬处理的环境另行验证；自身不是 `0 bytes` 空页。
3. 口径限制：本探针走 per-tab CDP socket（legacy fallback 传输），且每档同 URL 并发（档间唯一 query 防缓存）；
   产品链路的 single-socket flatten 与 4×8 swarm 仍按 §17.6-2 用真实站点/ MockSite 复核。

产物（`target/` 为构建产物目录，可能被清理，可用脚本重跑重建）：
`target/probe/moli-tabs/quotes-l3-2026-12-18/tabs.json`、
`target/probe/moli-tabs/scrapeme-l2-2026-12-18/tabs.json`、
`target/probe/moli-tabs/amazon-2026-12-18/tabs.json`。

### 17.8 §16 后产品路径 4×8 复跑与形状修复（2026-12-18/19）

按 §13.1 同一条命令（`swarm create --channel <chrome|moli> --max-browser-contexts 4 --max-open-tabs 8 --clear-stale` + 每波 32 页 `swarm submit --seed-file ... --load-options '-scrollCount 1 -waitAfterLoad 2s'`）在隔离数据目录、当前源码重建的 runtime bundle、Windows 11、moli 1.1.32 上执行；后端 `-Dmoli.block-private-networks=false` 且进程环境 `MOLI_BLOCK_PRIVATE_NETWORKS=false`，MockSite 端口 18080。

#### 17.8.1 修复前首轮（2026-12-18，形状闸门失败）

| 项 | Chrome | moli |
|---|---|---|
| `swarm create` 回显 | contexts=4, max-tabs=8 | contexts=4, max-tabs=8 |
| 各波墙钟（5 波） | 186.5 / 151.6 / 172.2 / 166.6 / 172.7 s | 172.2 / 667.7 / 163.3 / 201.5 / 659.7 s |
| 完成 / 失败 / 待定 | 160 / 0 / 0 | 159 / 0 / 1（wave-05 超时时有 1 页仍 pending） |
| `swarm submit --wait` 退出码 | 全 0 | wave-02、wave-05 为 6（PartialFailure，但最终 failed=0） |
| 实际浏览器上下文 | **1 permanent**（日志仅 1 次 `DevTools listening ws://127.0.0.1:4096`，profile 仅 `default`） | **1 permanent**（仅 1 个 `moli serve --profile-dir ...\browser\chrome\default\PULSAR_CHROME`） |
| `0 bytes` 空页 / `No driver available` | 0 / 0 | 0 / 0 |

- 两臂实际都是 **1×8（in-flight≈8）**，不是请求的 4×8；§17.2 进程数闸门不通过，首轮数字不能作为 §17.6-2 的 4×8 证据。
- moli 在单进程 8 tab 下出现较多 `Failed to send a CDP message`、`Page fetch is being retried: Illegal web driver`、`Driver N is unhealthy`、`Transitioned ... hung swarm task(s) to TIMEOUT`，是 wave-02 / wave-05 从 ~165 s 拉长到 ~660 s 的原因；但最终成功页面 `pageContentBytes` 最小 9418 B，0 字节空页为 0，后端无 `No driver available`。

#### 17.8.2 根因与修复（2026-12-19）

根因有三处：

1. **默认通道走共享池，忽略会话形状**：`ChannelAwareBrowserFetcher.fetchContentDeferred` 只在请求通道 ≠ 服务器通道时创建通道作用域组件集；`--channel chrome` 与服务器默认通道一致，于是使用按服务器配置构建的共享池（`browser.profile.mode` 未设置 → permanent 单上下文），会话的 `profileMode=SEQUENTIAL` / `contexts=4` / `max-tabs=8` 从未进入池。
2. **JVM 系统属性遮蔽会话配置**：创建任意浏览器池时，基类 `BrowserProfileGeneratorFactory.getGenerator()` 调用 `BrowserSettings.overrideBrowserContextMode(conf, null)`，把 `browser.profile.mode=DEFAULT` 写成 JVM 级 `System` 属性；`MutableConfig.get` 先查系统属性再走 `VolatileConfig.fallbackConfig`，所以 `pageConf.get(BROWSER_PROFILE_MODE)` 返回被污染的 `DEFAULT` 而不是会话层的 `SEQUENTIAL`，moli 通道池也退化为 permanent 单进程。
3. **`maxBrowserContexts` 漏传会话配置**：`PulsarSettings.overrideConfigurationInternal` 调用 `maxBrowserContexts(maxBrowsers)` 时未传 `conf`，上下文数量被写到全局系统属性而不是会话配置层。

修复：

- `ChannelAwareBrowserFetcher`：构造时快照共享池形状；新增 `poolScopeFor` —— 请求通道不同**或**会话池形状与共享池不同都创建按形状作用域化的组件池（`attached` 会话保留共享路径，不额外建池）；`channelConfFor` / `channelOverrideFor` / `sessionPoolShape` / `sessionBrowserContexts` 统一按「任务层自身 volatile → 会话层自身 volatile → fallback 链」解析，任务级 `-channel` 等覆盖优先于会话层（池键补充 `BROWSER_CONTEXT_DIR`）。
- `BrowserProfileGeneratorFactory`：`generator` 不再调用 `BrowserSettings.overrideBrowserContextMode(conf)`，根除其把 `browser.profile.mode`、`browser.context.number=1`、`browser.max.open.tabs=50` 等写进 JVM 级 `System` 属性的污染源。
- `PulsarSettings`：`maxBrowserContexts(maxBrowsers, conf)`；`profileMode` 的 DEFAULT 系分支不再把 `browser.max.open.tabs=50` 写入全局 `System` 属性，而是写入会话配置；未提供 `interactSettings`/`interactLevel` 时不再强制写入默认交互配置；`maxOpenTabs` 两侧统一 1..50 校验；`spa=false` 可显式覆盖；displayMode 严格解析，非法值不再静默回退 GUI，能力字符串统一 trim。
- 测试：`ChannelAwareBrowserFetcherTest` 新增会话形状作用域、匹配共享形状走共享路径、污染系统属性下仍取会话形状、任务层覆盖优先、`attached` 共享路径等用例（19/19 通过）；`BrowserProfileGeneratorFactoryTest` 新增 generator 不写 JVM 系统属性回归用例（4/4 通过）；`PulsarSettingsTest` 新增会话级 context 数量、系统属性隔离、默认交互配置不覆盖、maxOpenTabs 校验、spa=false、displayMode 严格解析等用例（28/28 通过）；`AbstractPulsarSessionTest` 19/19 通过。

#### 17.8.3 修复后形状证活（2026-12-19，32 页 × 1 波）

用同一脚本同参数（`-Arm both -Site mock -Pages 32 -Concurrency 32 -Waves 1`，跳过预热）验证；后端隔离数据目录 `app-data-fix`。

| 观测项 | Chrome | moli |
|---|---|---|
| `swarm create` 回显 | contexts=4, max-tabs=8（无 clamp 说明） | contexts=4, max-tabs=8（无 clamp 说明） |
| 后端作用域日志 | `channel=chrome \| scope=...browser.profile.mode=SEQUENTIAL\|browser.context.number=4\|...browser.max.open.tabs=8` | `channel=moli \| scope=...` 同左 |
| 实际上下文 / 进程 | 4 个顺序上下文 `cx.001–cx.004`，各自独立 `--user-data-dir` | 4 个 `moli serve` 进程，各自独立 `--profile-dir cx.005–cx.008` |
| 完成 / 失败 / 待定 | 32 / 0 / 0 | 32 / 0 / 0（2 页经历 `Illegal web driver` 重试后转 200） |
| 墙钟 / 页每分 | 87.9 s / 21.1 | 81.8 s / 22.7 |
| 单页 p50 / p90（任务起止） | 44.6 s / 54.9 s | 18.2 s / 24.6 s |
| 峰值 in-flight（任务起止区间回放） | 30 | 31 |
| `0 bytes` 空页 / `No driver available` | 0 / 0 | 0 / 0 |
| 成功页最小 `pageContentBytes` | 9421 B | 9418 B |

判定：

- §17.6 闸门 1（形状）通过：Chrome 与 moli 均实际创建 4 个独立浏览器实例（moli 进程 profile 互不相同、`allowed: 4`），回显无 clamp；
- §17.6 闸门 3（闸门/池）在该 32 页波次通过：`No driver available` = 0、`0 bytes` 空页 = 0；
- §17.6 闸门 2 的完整 160 页（5 波）复跑已在 §17.8.4 完成：两臂 160/160、0 失败、0 空页、0 `No driver available`，RSS 与完整 p50/p90 口径见该节。
- moli 在真实 4×8 下仍偶发 `Illegal web driver` 重试（本波 2 页，最终成功），属于 single-socket CDP 稳定性问题，与形状修复分开跟踪。

产物：`target/throughput/shape-fix-2026-12-19/throughput.md`、`throughput.json`（`target/` 可能被清理，可按命令重跑重建）。

#### 17.8.4 修复后完整 160 页复跑（2026-12-19）

命令与 §17.8.1 相同（`-Arm both -Site mock -Pages 160 -Concurrency 32 -Waves 5`，含每臂 8 页预热、预热批次不计入下表），后端隔离数据目录 `app-data-full`，MockSite 18080；每个臂结束 `swarm close` 后重新 `swarm create` 再跑另一臂。

形状（两臂运行期核对）：

- `DevTools listening` 日志 4 次（Chrome 4 个浏览器实例）；作用域日志 chrome / moli 均为 `browser.profile.mode=SEQUENTIAL | browser.context.number=4 | privacy.context.number=4 | browser.max.open.tabs=8 | browser.display.mode=HEADLESS`，回显 `contexts=4, max-tabs=8` 且无 clamp；
- 顺序上下文创建 8 次（Chrome 4 + moli 4，每次 `allowed: 4`），permanent 上下文创建 0 次；moli 运行期 4 个 `moli serve` 进程，`--profile-dir` 各自独立（`cx.009`、`cx.010`、`cx.001`、`cx.002`）。

| 指标 | Chrome 4×8 | moli 4×8 |
|---|---|---|
| 完成 / 失败 / 待定 | 160 / 0 / 0 | 160 / 0 / 0 |
| 总墙钟（5 波） | 182.8 s | 447.6 s |
| 吞吐 | 52.5 页/min | 21.4 页/min |
| 各波墙钟 | 39.8 / 31.9 / 29.6 / 33.8 / 32.2 s | 79.8 / 80.0 / 71.8 / 108.4 / 92.2 s |
| 单页 p50 / p90（任务起止） | 18.4 s / 25.2 s | 18.1 s / 25.3 s |
| 排队 p50 | 518 ms | 801 ms |
| 单波峰值 in-flight（任务起止区间回放） | 28 / 28 / 28 / 26 / 28 | 31 / 29 / 29 / 31 / 29 |
| 进程峰值 / RSS 峰值 / RSS 均值 | 236 / 16453 MiB / 7008 MiB | 4 / 695.7 MiB / 314.6 MiB |
| `0 bytes` 空页 / `No driver available` | 0 / 0 | 0 / 0 |
| 成功页最小 `pageContentBytes` | 9421 B | 9418 B |
| 落盘 HTML（数据目录） | — | — |

- 落盘 HTML：数据目录 `*.html/*.htm` 计数 0 → 360（delta 360，含两臂预热 16 页；360 = 160+160 测量页 + 16 预热页 + 24 其他持久化 HTML）。
- 后端日志信号：`No driver available` 0、`empty page content` 0、`Channel fetch finished | waited=` 0、`hung swarm task TIMEOUT` 0、`Illegal web driver` 日志 44 次。
- 任务终态消息：Chrome 160 页全部空消息；moli 149 页空消息 + 11 页最终 200 且消息为 `Page fetch is being retried: Illegal web driver`（重试后成功，计为完成，不是失败）。

判定与读数注意：

1. **通过**：§17.6 闸门 1（形状）、闸门 2（完整 160 页 4×8 产品路径复跑）、闸门 3（`0 bytes` = 0、`No driver available` = 0）在 MockSite 上全部满足；闸门 4 真实站点回归见 §17.7；闸门 5（真站超时）仍未验。
2. **in-flight 口径**：按 `swarm-tasks.jsonl` / batch API 的 `startedTime`–`finishTime` 区间回放单波峰值 26–31（接近 32，略低来自任务编排启动抖动与同主机 HTTP 6 连接/主机约束）；跨波直接聚合会出现 43（Chrome）/49（moli）的跨波重叠伪影，不作为 in-flight 结论。
3. **吞吐对比**：Chrome 182.8 s / 52.5 页每分，moli 447.6 s / 21.4 页每分；两者单页 p50/p90 几乎一致（18.4/25.2 s vs 18.1/25.3 s）。差距并非 moli 正常页更慢，归因分解见 §17.8.5：moli 11/160 页的 `Illegal web driver` 重试尾延迟被同步波次屏障放大（约 +262 s），叠加 Chrome 臂遗留内存造成的排队（约 +28 s）。
4. **RSS 口径**：Chrome 为采样时刻宿主全部 `chrome.exe` 的 WorkingSet 之和（含运行前遗留的 ~9 个 Temp profile 进程约 1.2 GiB 基线），因此是偏高的观测上限；moli 为 4 个 `moli.exe` 进程之和（峰值 695.7 MiB）。
5. **残留风险**：moli 仍有 11/160 页经历 `Illegal web driver` 重试（日志 44 次），已由 §17.8.6 修复；Chrome 上下文在 `swarm close` 后残留的问题于 §17.8.7 修复（通道作用域池随最后一个会话关闭释放）。

产物：`target/throughput/swarm-4x8-fixed-2026-12-19/throughput.md`、`throughput.json`（`target/` 可能被清理，可按命令重跑重建）。

#### 17.8.5 吞吐差距归因复核（2026-12-19）

对 §17.8.4 同一次运行逐任务分解（`swarm-tasks.jsonl` 终态、`pulsar.log`、RSS 采样）：

- **正常路径 moli 并不慢**：剔除重试任务后，moli 各波从首个任务创建到最后一个非重试任务完成约 26.5 / 27.0 / 25.8 / 22.6 / 30.1 s（wave-04 已扣除 22.3 s 启动排队），Chrome 同口径为 36.5 / 27.4 / 25.9 / 29.2 / 28.8 s；两臂每波平均并发度均约 20。
- **moli 侧真实问题**：160 页中 11 页（6.9%，每波 1–3 页）在 4×8 并发下命中 `Driver ... is unhealthy | CheckState(code=503, WebDriver service unavailable - the target page is not alive)` 与 `Closing driver that doesn't work unexpectedly ...: RETIRED`，协议状态 `Retry(1601) rs: Illegal web driver`，随后任务重试机制记录 `Trying 1th 35s later` 延迟重试；这些任务单页耗时 61.3–83.2 s，把对应当波任务窗口拉长到 77.2 / 77.0 / 68.7 / 105.5 / 87.7 s（约多出 262 s）。日志同时显示 `Page content arrived (11854 bytes) ... extracting anyway`——内容其实已到达仍触发重试。
- **测试框架/生命周期污染**：Chrome 臂 `swarm close`（00:46:06）后 4 个通道作用域 Chrome 上下文未释放，moli 臂全程仍有约 207–238 个 `chrome.exe`、14–16 GiB RSS 存活（宿主总内存 31.7 GB）；00:51:04 出现 `LoadingWebDriverPool - Critical memory: 1 GiB ... will not create new driver`，对应 moli wave-04 22.3 s、wave-05 5.4 s 的启动排队（约 28 s）。Chrome 的 RSS 峰值 16453 MiB 也包含运行前遗留进程，且 Chrome 臂自身多波累积到 16 GiB。
- **差额分解**（两臂波浪墙钟差约 265 s）：重试尾延迟 ≈ +262 s，遗留 Chrome 造成的内存排队 ≈ +28 s，moli 正常路径相对 Chrome 略快 ≈ −21 s（余差来自 CLI 轮询/取整）。
- **结论**：447.6 s vs 182.8 s 不能解读为「moli 单页渲染比 Chrome 慢」，正常页耗时两臂相当。差距主体是 moli 在 4×8 下的 driver/target 存活与重试问题，被同步波次屏障成倍放大；同时双臂未隔离（Chrome 残余 14–16 GiB 在 moli 臂占半内存）构成复跑污染。后续需：(1) 定位并修复 4×8 下 `Illegal web driver` / driver retire 竞态，避免已到达内容仍等待 35 s 重试；(2) 每臂之间清理浏览器上下文或使用独立后端，消除内存污染；(3) 同参数复跑，并同时报告「全部任务墙钟」与「剔除重试后的正常路径墙钟」。

#### 17.8.6 根因修复与干净复跑（2026-12-19）

**根因**：上一轮 44 次 `Illegal web driver`（日志 117 处 `Send pending`）全部来自 moli 单 socket 端口。`JdkWebSocketTransport.send()` 在 4 contexts × 8 tabs 下被同一 moli 进程的 8 个标签并发调用；JDK `WebSocket.sendText` 在一个发送未完成时再次调用会抛 `IllegalStateException: Send pending`。发送失败后 `RobustRPC` 触发 `checkHealthy` 的 `Target.getTargets`，同样撞上 `Send pending` → 误判 "target page is not alive" → 正常 driver 被 retire → 任务 35 s 后协议重试。

**修复**：

1. `browser4-core/browser4-protocol/.../SingleSocketCdpTransport.kt`：`JdkWebSocketTransport.send()` 用 `kotlinx.coroutines.sync.Mutex` 串行化 `sendText(...).get(...)`，保证同一 socket 只有一个未完成发送（协议本身已是单请求流）。新增测试 `JdkWebSocketTransportTest`（16 个并发发送在严格模拟 JDK `Send pending` 的假 socket 上全部成功，峰值并发发送 = 1）；`JdkWebSocketTransportTest`、`SingleSocketChromeServiceTest`、`SingleSocketCdpMuxTest`、`SingleSocketCdpConnectorTest` 共 23 个测试全部通过。
2. `bin/tests/moli/run-swarm-throughput.ps1`：在两组之间和收尾执行 `swarm close` + `Stop-StaleBrowsers`（进程按 PULSAR/`.browser4` 命令行匹配，`Stop-Process` 两轮清扫，不再逐个 `taskkill` 以免 200+ 进程时卡住），消除 Chrome 臂 16 GiB 残余对 moli 臂的内存污染；另起干净后端数据目录 `app-data-full3` 与 RSS 监控复跑。

**修复后干净复跑**（`-Arm both -Site mock -Pages 160 -Concurrency 32 -Waves 5`，每臂 8 页预热）：

| 指标 | Chrome 4×8 | moli 4×8 |
|---|---|---|
| 完成 / 失败 / 待定 | 160 / 0 / 0 | 160 / 0 / 0 |
| 总墙钟 | 188.0 s | 163.6 s |
| 吞吐 | 51.1 页/min | 58.7 页/min |
| 各波墙钟 | 52.3 / 28.1 / 29.7 / 32.2 / 30.0 s | 31.9 / 27.7 / 30.2 / 28.0 / 30.2 s |
| 单页 p50 / p90 | 18.7 s / 29.3 s | 17.9 s / 22.3 s |
| 排队 p50 | 517 ms | 522 ms |
| 单波峰值 in-flight | 31 / 29 / 27 / 30 / 31 | 29 / 28 / 28 / 29 / 31 |
| 进程峰值 / RSS 峰值 / 均值 | 226 / 15330 MiB / 6113 MiB | 4 / 697 MiB / 217 MiB |
| `0 bytes` 空页 / `No driver available` | 0 / 0 | 0 / 0 |
| 成功页最小 `pageContentBytes` | 9421 B | 9418 B |

- 形状：`DevTools listening` 4 次；chrome/moli 作用域均为 `SEQUENTIAL | context.number=4 | max.open.tabs=8`；顺序上下文创建 8 次（各 `allowed: 4`），permanent 0；moli 启动 4 个进程、4 个独立 `--profile-dir`。
- 后端日志信号：`Illegal web driver` 0、`Send pending` 0、`is unhealthy` 0、`Critical memory` 0、`No driver available` 0、`empty page content` 0、`Channel fetch finished | waited=` 0、`hung swarm task` 0。任务消息：两臂 160 页全部空消息（moli 上轮 11 个重试消息降为 0）。
- 落盘 HTML：数据目录 0 → 356（含 16 预热页）；持久化 JSONL 两臂各 160 条 status 200，最小 9421/9418 B，0 条 0 字节。
- 臂间清理生效：Chrome 臂结束 `swarm close` 后清扫 229 个 Chrome 进程；moli 臂运行期间 `chrome=0`、`moli=4`，系统空闲内存约 9.85 GiB。
- 解读注意：Chrome wave-01 的 52.3 s 包含 4 个 Chrome 上下文冷启动，波 2–5 为 28–32 s，与 moli 的 27.7–31.9 s 持平；单页 p50 两臂接近（18.7 vs 17.9 s），Chrome p90 被 wave-01 冷启动抬高（29.3 vs 22.3 s）。因此结论是 **moli 4×8 正常路径与 Chrome 持平，上轮低吞吐是单 socket 发送竞态 + 臂间内存污染所致**，不是 moli 渲染本身慢。
- 生命周期项：`swarm close` 不释放应用级 `ChannelAwareBrowserFetcher` 的通道作用域浏览器池，已于 §17.8.7 修复。

产物：`target/throughput/swarm-4x8-fixed-2026-12-19c/throughput.md`、`throughput.json`（`target/` 可能被清理，可按命令重跑重建）。

#### 17.8.7 会话关闭释放通道作用域浏览器池（2026-12-19）

**修复**：

1. `browser4-core/browser4-protocol/.../ChannelAwareBrowserFetcher.kt`：
   - 抽出 `scopeKeyFor(conf)` 统一页面/会话的形状解析（`poolScopeFor(page)` 委托给它），并新增 `closeScope(scope)`：从 `channelFetchers` 移除并调用该组件集 `close()`；共享池（scope key 为 null）不受影响。
   - `ChannelAwareBrowserFetcherTest` 新增 2 条：session scope key 与页面 scope key 一致、`closeScope` 关闭并移除匹配组件（二次调用 no-op）；该测试类 21 条全部通过。
2. `browser4-rest/.../PulsarSessionManager.kt`：`closeSession()` 在会话清理后调用 `releaseChannelScopedPool`，仅对 `kind.ownsBrowser` 的会话计算 scope；若还有其他存活会话映射同一 scope 则保留池，否则 `closeScope` 并记录 `Closed channel-scoped browser pool for session ...`。
3. `browser4-core/browser4-protocol/.../BrowserAccompaniedDriverPoolCloser.kt`：去掉 `require(browser is AbstractBrowser)`。非 Chromium 引擎（moli）的浏览器是 `NonChromiumBrowser`（`Browser by delegate`），原先该 require 抛 `IllegalArgumentException: Failed requirement.` 导致 moli 进程从未真正关闭；`Browser` 接口已提供所需的 `id/settings/instanceId/readableState`。`BrowserAccompaniedDriverPoolCloserTest` 新增 1 条（普通 `Browser` 包装也能关池并调用 `browserManager.closeBrowser`），该测试类 10 条全部通过。
4. 为让 `browser4-rest` 测试编译，补齐既有未提交用例引用的 `PulsarSessionManager.canonicalizeMaxBrowserContexts`（把 `maxBrowsers`/`maxBrowserContexts` 归一并互相镜像）；该用例通过。`PulsarSessionManagerTest` 仍有 2 条既有未完成用例失败（`serverDefaultProfileModeAppliesWhenCapabilityIsOmitted`、`namedSessionWithProfilePathDoesNotGenerateContextDir`），与本次池释放无关，未改其行为。

**冒烟验证**（`-Arm both -Site mock -Pages 16 -Concurrency 16 -Waves 1`，干净后端数据目录 `app-data-full5`）：

- 形状不变：chrome/moli 均为 `SEQUENTIAL | context.number=4 | max.open.tabs=8`，顺序上下文创建 8 次（各 allowed: 4），moli 启动 4 个进程。
- Chrome 臂 `swarm close` 后日志出现 `Closed channel-scoped browser pool for session SWARM`，基准脚本 `Stop-StaleBrowsers` **未再输出**任何 "Stopping N leftover ..." 行（上一轮为 229 个 Chrome 进程）。
- moli 臂 `swarm close` 后同样出现 `Closed channel-scoped browser pool for session SWARM`，无 `Failed requirement` / `IllegalArgumentException`，脚本收尾同样无 "Stopping 4 leftover moli"；结束进程数 `chrome=0, moli=0`。
- 结果：Chrome 16/16、27.3 s；moli 16/16、26.9 s；`No driver available` 0、`Illegal web driver`/`Send pending`/`Critical memory` 0。

产物：`target/throughput/pool-release-smoke2-2026-12-19/throughput.md`、`throughput.json`。

#### 17.8.8 真站超时验证（闸门 5，2026-12-19）

环境：moli 1.1.32（`Chrome/156.0.8078.74`）、Windows 11、最新 bundle（含 §17.8.6 发送串行化与 §17.8.7 池释放）。

1. **直接探针**（单 `moli serve` 进程 + browser socket；`Target.createTarget` / `attachToTarget(flatten=true)` 与产品 single-socket 同语义；脚本 `C:\Users\pereg\.browser4\swarm-rerun\probe-moli-create-target.ps1`，JSON 归档 `target/probe/moli-timeout/2026-12-19/create-target-probe.json`）：

| 页面 | createTarget | attach | attach → 选择器命中 | 命中 |
|---|---|---|---|---|
| about:blank（基线） | 151.9 ms（冷连接） | 12.8 ms | 0.05 s | body=1 |
| ScrapeMe Live `/shop/Bulbasaur/` | 9.7 ms | 3.4 ms | 4.39 s | `.product_title`=1 |
| Quotes to Scrape `/js-delayed/` | 10.2 ms | 5.5 ms | 11.96 s | `.quote`=10 |
| ScrapeMe Live `/shop/Charmander/` | 9.4 ms | 2.5 ms | 3.19 s | `.product_title`=1 |

- moli 的 `Target.createTarget({url})` 对真实慢页在 **9.4–10.2 ms** 返回，与 about:blank 同量级，**不等待导航**；attach 2.5–5.5 ms。
- 即使 `/js-delayed/` 的内容 11.96 s 后才渲染完（超过默认 10 s 超时），createTarget/attach 仍为 ms 级、无超时。默认 10 s 超时余量约 1000×，**无需放宽**。

2. **产品链路**（single-socket flatten，moli 4×8）：
   `run-swarm-throughput.ps1 -Arm moli -Site amazon -Seeds gate5-seeds.txt -Pages 12 -Concurrency 12 -Waves 1 -MoliTopology swarm -ChromeContexts 4 -ChromeTabs 8 -ChromeWarmupPages 0 -SkipWarmup`，
   12 个真实 URL（8×ScrapeMe 商品页 Bulbasaur/Charmander + 4×Quotes `/js-delayed/`，各自唯一 query）：
   - 1 波 45.2 s，`submit exit 0`，12/12 status 200、0 失败、0 待定；单页 duration **23.7–40.8 s**（全部 >10 s）。
   - 日志：`Target.createTarget`/`attachToTarget` 超时 0、`Failed to send a CDP message` 0、`Illegal web driver` 0、`Send pending` 0、`No driver available` 0、`empty page content` 0、fetch retry 0、`hung swarm task` 0、`Critical memory` 0。
   - 形状/生命周期：顺序上下文 4 个（`allowed: 4`），moli 进程 2 个（端口 52594/52600，懒启动、约 6 tabs/进程共享 single socket）；`swarm close` 记录 `Closed channel-scoped browser pool for session SWARM`，结束后 `moli=0`。
   - 结果：持久化 JSONL 12 条 `pageContentBytes` 8159–72291 B、0 条 0 字节、0 条消息；落盘 HTML 12 个：8 个 ScrapeMe 约 72 KB 均含 `product_title`；4 个 Quotes 约 8.1–8.3 KB 暂未含 `quote`（提取发生在延迟 JS 注入完成前；直接探针确认 `.quote` 在约 12 s 后出现 10 条，属提取等待口径，不是超时/空页）。
- **判定**：闸门 5 通过。慢站/重站下 single-socket attach 与 `Target.createTarget` 不会先超时；moli 的 `createTarget(url)` 不等待导航，无须调整超时。

产物：`target/probe/moli-timeout/2026-12-19/`（探针 JSON、seeds、运行日志）、
`target/throughput/moli-timeout-gate5-2026-12-19/throughput.md`、`throughput.json`。

#### 17.8.9 moli 4×8 多站点多轮长期稳定性（2026-12-19）

环境：最新 bundle（含 §17.8.6 发送串行化、§17.8.7 池释放、§17.8.8 超时验证），moli 1.1.32，独立后端 19282 / 数据目录 `app-data-full7`，RSS 监控 `rss-stability.csv`。

**设计**：每个 wave 32 页混合 4 个已验证站点（`docs-dev/test-scraping-sites.md`），每页唯一 query `?b4stab=<stamp>-r<轮>&n=<序号>` 避免跨轮缓存；每轮为独立 `swarm create → submit 32 页（32 并发）→ swarm close`，请求形状 4×8（`-MoliTopology swarm -ChromeContexts 4 -ChromeTabs 8 -ChromeWarmupPages 0 -SkipWarmup`）：

- Quotes to Scrape 静态首页 L3 站点：8 页，判据 `class="quote"`
- Quotes to Scrape `/js/` L3 JS 渲染：8 页，判据 `div.quote`（10 条）
- Books to Scrape `index.html` L1：8 页，判据 `product_pod`（`.product_pod h3 a`）
- ScrapeMe Live 商品详情 L2（Bulbasaur ×4 + Charmander ×4）：8 页，判据 `.product_title`

**逐轮结果（5 轮 = 160 真实页）**：

| 轮 | 会话总墙钟 | wave 墙钟 | 完成/失败/待定 | wave 吞吐 | 单页 p50 | p90 | max | 排队 p50 | 结束后 moli |
|---|---|---|---|---|---|---|---|---|---|
| 1 | 61.2 s | 48.7 s | 32/0/0 | 39.4 页/min | 26.8 s | 31.2 s | 45.4 s | 484 ms | 0 |
| 2 | 51.5 s | 38.6 s | 32/0/0 | 49.7 页/min | 22.6 s | 29.4 s | 34.8 s | 356 ms | 0 |
| 3 | 51.8 s | 38.5 s | 32/0/0 | 49.9 页/min | 20.6 s | 31.4 s | 35.5 s | 832 ms | 0 |
| 4 | 52.4 s | 38.6 s | 32/0/0 | 49.7 页/min | 22.3 s | 31.4 s | 34.2 s | 503 ms | 0 |
| 5 | 54.6 s | 40.5 s | 32/0/0 | 47.4 页/min | 20.6 s | 29.3 s | 36.4 s | 675 ms | 0 |

- 第 1 轮含 4 个 moli 上下文冷启动；第 2–5 轮 wave 墙钟稳定在 38.5–40.5 s，无逐轮退化。
- **内容/成功**：160/160 status 200、0 失败、0 待定、0 条任务消息；持久化 `pageContentBytes` 11927–72333 B，0 条 0 字节；落盘 HTML 160 个、0 缺失、0 空：`class="quote"` 80、`product_pod` 40、`product_title` 40，HTML 大小 11972–72391 B。
- **错误/超时信号全 0**：`No driver available`、`Illegal web driver`、`Send pending`、`Failed to send a CDP message`、`is unhealthy`、fetch retried、`Critical memory`、`empty page content`、`hung swarm task`、`Target.createTarget timed out`、attach timeout、close failure（`Failed requirement`/`IllegalArgumentException`）、transport retry。
- **形状/生命周期**：`Creating channel-scoped browser components` 5 次、`Closed channel-scoped browser pool` 5 次（每轮 1 次）；顺序上下文 20 个（4/轮，`allowed: 4`）；moli 启动 20 次（4/轮），每轮 4 个 `--profile-dir` 互不相同（跨轮共 10 个目录复用）；每轮结束后 `moli=0, chrome=0`，5 份轮次日志中 `Stopping N leftover ...` 均为 0 行。
- **RSS/内存**：活跃期间 moli 进程峰值恒为 4、RSS 峰值 975.7 MiB、活跃样本均值 646 MiB；逐轮峰值约 963 / 976 / 962 / 962 / 960 MiB（持平无增长）；`chrome=0`；无 `Critical memory`。
- **结论**：moli 4×8 在 4 个真实站点、5 轮独立会话、160 页混合压测下稳定：无空页、无重试、无超时、无驱动/连接错误、无进程残留，吞吐与延迟在轮次间稳定，RSS 无累积增长。限制：总时长约 3 分钟（非小时级长跑），第三方站点耗时存在波动。

产物：`target/throughput/moli-stability-2026-12-19/round-01..05/throughput.md`、`throughput.json`；轮次日志 `C:\Users\pereg\.browser4\swarm-rerun\stability-round-0*.log`、RSS `rss-stability.csv`。

#### 17.8.10 single-socket attach/close 锁粒度修复（2026-12-19）

**问题（§17.6 已知实现风险）**：`SingleSocketChromeService.createDevTools` 与 `closeTab` 在单个全局 `devToolsLock` 内执行同步 CDP RPC（默认 10 s 超时）。同一 moli 进程的 8 个 tab 共用一个 socket，一个 tab 的 attach/detach 响应慢或被卡住会阻塞其余 tab 的 attach/close。

**修复**（`browser4-core/browser4-protocol/.../attach/single/SingleSocketChromeService.kt`）：

- `devToolsLock` 拆为 `stateLock = ReentrantReadWriteLock()` 与 `tabLocks: ConcurrentHashMap<String, ReentrantLock>`：
  - `createDevTools` / `closeTab` 持读锁 + 当前 tab 的独立锁；不同 tab 可并行 attach/detach/close，同一 tab 的操作仍串行；`closeTab` 的 `Target.closeTarget` 在锁外执行。
  - `close()` 持写锁等待在途操作后清空 maps（保证并发创建不会漏关），`tabLocks` 一并清理；关闭后 `createDevTools` 明确抛 `Chrome service is closed`。
- 单测（`SingleSocketChromeServiceTest`，8 条全通过，新增 2 条）：
  - `slowAttachOnOneTabDoesNotBlockAnother`：T-A 的 `Target.attachToTarget` 响应延迟 1.5 s，T-B attach 须在 <800 ms 内完成，随后 T-A 仍成功。
  - `slowDetachOnOneTabDoesNotBlockAnotherClose`：T-A 的 `Target.detachFromTarget` 延迟 1.5 s，T-B `closeTab` 须 <800 ms，且 T-A 仍会收到 `Target.closeTarget`。
- 产品冒烟（moli 4×8，MockSite 16 页、1 波、16 并发）：16/16 成功、0 failed、0 pending，wave 31.4 s，`Closed channel-scoped browser pool` 1 次，`No driver available`/`Illegal web driver`/`Send pending`/`Failed requirement` 0，脚本无 "Stopping 4 leftover"，结束后 `moli=0, chrome=0`。
- 相关同步测试：`SingleSocketCdpMuxTest`、`SingleSocketCdpConnectorTest`、`JdkWebSocketTransportTest`、`ChannelAwareBrowserFetcherTest` 同批通过。

产物：`target/throughput/lock-fix-smoke-2026-12-19/throughput.md`、`throughput.json`。

#### 17.8.11 杀掉存活 Chrome 后重建会话复用死浏览器修复（§13.4-2，2026-12-19）

**复现（修复前）**：`swarm create --channel chrome --max-browser-contexts 4 --max-open-tabs 8 --clear-stale` → 提交 16 页（Chrome 4 个上下文、50 个自动化进程）→ 外部杀掉全部自动化 Chrome → 再次同参数 `swarm create`，CLI 回显 `Swarm session reused`，随后提交 16 页全部 `status 417 / Page fetch failed with status 408 (empty page content: the fetch returned 0 bytes)`。日志无 `Rebuilding swarm session`。

**根因**：swarm 会话的任务走隐私上下文浏览器池，`ManagedSession.agenticSession.boundBrowser` 始终为 null；`PulsarSessionManager.swarmSessionRebuildReason` 在 boundBrowser 为 null 时直接返回 null（视为懒启动会话可复用），从未检查池内浏览器是否已被外部杀死。于是同一形状的 `swarm create` 复用已死浏览器池 → 空页。

**修复**：

- `browser4-core/browser4-protocol/.../ChannelAwareBrowserFetcher.kt`：新增 `isSessionPoolHealthy(sessionConf): Boolean?`——scope 未建/无池返回 null（视为新会话可复用），池存在但 browsers 为空返回 true（懒启动可复用），否则要求池内全部浏览器 `Browser.healthy().isOK`；任一死亡返回 false。
- `browser4-rest/.../PulsarSessionManager.kt`：`swarmSessionRebuildReason` 对 `SessionKind.SWARM` 调用 `browserFetcherOrNull()?.isSessionPoolHealthy(sessionConfig)`，返回 false 时给出原因 `"its browser pool is no longer healthy (swarm browsers are dead)"` → 触发 `deleteSession`（`closeSession` 通过 §17.8.7 的 `releaseChannelScopedPool`/`closeScope` 释放并移除死池）→ 新建会话/池；同时将 fetcher bean 获取抽为 `browserFetcherOrNull()` 复用。
- `ChannelAwareBrowserFetcherTest` 新增 1 条（无池 null / 空池 true / 健康 true / 死亡 false），该类 22 条全部通过。

**验证（修复后，干净后端 `app-data-full10`）**：

1. 创建 Chrome 4×8 → 提交 8 页 `rebuild3-1`：8/8 成功，40 s，自动化 Chrome 50 进程；
2. 杀掉全部自动化 Chrome（`chrome=0`）→ 同参数 `swarm create`：回显 `Swarm session created`（未复用），后端日志：
   - `Rebuilding swarm session SWARM: its browser pool is no longer healthy (swarm browsers are dead)`
   - `Closed channel-scoped browser pool for session SWARM | scope=channel=chrome|...`
   - 随后 `Creating channel-scoped browser components | channel=chrome`
3. 再提交 8 页 `rebuild3-2`：8/8 成功，30 s，无 408/417；结束时新 Chrome 自动化进程 29 个；两批共 16/16 status 200、0 failed、0 消息、0 零字节，`minBytes=9421`。
4. 全程信号：`empty page content` 0、`No driver available` 0、`Illegal web driver` 0、`Send pending` 0；`swarm close` 后 `chrome=0, moli=0`。

**结论**：§13.4-2 已修复；会话存活期间外部杀掉浏览器后，同参数重建会检测到死池、释放并启动全新浏览器，无需重启后端。

#### 17.8.12 single-socket 主路径 transport 连接重试（2026-12-19）

**背景**：§17.5 已知未验风险——fallback `MoliChromeService` 的 `createDevTools` 已有 3 次 transport connect 重试（`TRANSPORT_CONNECT_ATTEMPTS=3`、`TRANSPORT_CONNECT_BACKOFF_MILLIS=250`，每次 fresh transport），而产品主路径 single-socket 的 `SingleSocketChromeService.createMux()` 只调用一次 `transport.connect(uri)`，初次握手瞬态失败（例如并发 attach 瞬间 provider/moli 尚未接受升级）会直接抛 `ChromeServiceException` 并让 driver pool 重试/重拉浏览器。

**修复**（`browser4-core/browser4-protocol/.../attach/single/SingleSocketChromeService.kt`）：

- `createMux()` 增加 `CONNECT_ATTEMPTS = 3`、`CONNECT_BACKOFF_MILLIS = 250L`；
- 每次尝试使用 `transportFactory.create(uri)` 创建全新 transport；失败时 `transport.close()` 避免泄漏 HttpClient/selector 线程，记录 `WARN CDP single-socket connect attempt N/3 failed, retrying | <endpoint> | <message>`，并按 `250 ms × attempt` 退避（`InterruptedException` 恢复中断位并中止重试）；
- 3 次都失败后抛 `ChromeServiceException`，消息包含失败端点与最后原因；
- 正常首次成功路径不变（无额外开销）；对共享 `connectionLock` 的持锁重试最多增加约 0.75 s 退避（仅在握手失败时）。

**测试**（`SingleSocketChromeServiceTest`，10 条全通过，新增 2 条）：

- `transientConnectFailureIsRetried`：前两次 connect 抛瞬态 `ChromeIOException`，第 3 次成功；断言 `listTabs()` 成功且 transport 共被创建/尝试 3 次；
- `connectFailureExhaustsAttemptsAndReportsEndpoint`：三次都失败；断言尝试 3 次且 `ChromeServiceException` 消息包含端点 URL。
- 同批 `SingleSocketCdpMuxTest`、`SingleSocketCdpConnectorTest`、`JdkWebSocketTransportTest` 通过。

说明：单测覆盖主路径成功与重试/耗尽边界；真实网络瞬态握手失败难以稳定复现，未做专门端到端注入。runtime bundle 已重建。

#### 17.8.13 基线归档与基准度量口径修正（2026-12-19）

- **基线归档**：新增 `docs-dev/copilot/moli/moli-multi-browser-tab-baselines-2026-12-19.json`，把分散在 `target/throughput` 与临时目录的关键基线压缩为可长期保存的 JSON：
  - `mock_4x8_160_pages_clean`（§17.8.6 干净复跑：Chrome 188.0 s / 51.1 页每分，moli 163.6 s / 58.7 页每分；p50/p90、WS 波次、峰值 in-flight、RSS、最小成功字节、0 空页/0 No driver）
  - `real_sites_timeout_gate5`（§17.8.8 直接探针与产品链路 12 页真实慢站）
  - `real_sites_stability_5_rounds`（§17.8.9 5 轮 × 32 页 / 160 真实页逐轮墙钟、延迟、RSS 与选择器计数）
  - `fixes_included`（本轮已合入的形状、池释放、发送串行化、锁粒度、连接重试、死池重建）
- **in-flight 口径修正**（`summarize.ps1`）：臂级 `maxInFlight` 改为「各 wave 峰值中的最大值」，不再对跨 wave 全部任务做全局区间重叠。旧口径会把上一 wave 的尾任务与下一 wave 叠加，32 并发 160 页曾报出 Chrome 46 / moli 40 的伪影；修正后为 Chrome 31 / moli 31（与逐波 27–31、28–31 一致）。
- **RSS 口径修正**（`monitor-rss.ps1`）：Chrome 仅统计自动化进程（`Win32_Process` 命令行匹配 `\.browser4|PULSAR`，与 harness 的 `Stop-StaleBrowsers` 同规则）并按 `WorkingSetSize` 求和，避免宿主机个人 Chrome 污染基线；moli 仍统计 `moli.exe`。两个脚本语法校验通过。
- **验证脚本现状**：「1 进程 × 8 tab 并行且全部非空」已有 `bin/tests/moli/probe-moli-tabs.ps1` 与 `bin/tests/moli/run-moli-regression.ps1`；PR/CI 门禁仍未接入 moli 二进制回归（仍为手动/发布前验证）。

#### 17.8.14 小时级长时间稳定性（MockSite 4×8，2026-12-19）

**设计**：最新 bundle（含 §17.8.6/§17.8.7/§17.8.10/§17.8.11/§17.8.12），moli 1.1.32，独立后端 19282 / 数据目录 `app-data-soak`，MockSite 18080，RSS 监控使用修正后的 `monitor-rss.ps1`（Chrome 仅统计自动化进程）。脚本 `C:\Users\pereg\.browser4\swarm-rerun\run-soak-1h.ps1` 连续运行独立会话轮次，每轮 `run-swarm-throughput.ps1 -Arm moli -Site mock -Pages 160 -Concurrency 32 -Waves 5 -MoliTopology swarm -ChromeContexts 4 -ChromeTabs 8 -ChromeWarmupPages 0 -SkipWarmup`，直到 ≥61 分钟，逐轮把结果追加到 `soak-cycles.jsonl`。

**结果（23 轮 = 3680 页，62.3 分钟，13:33:48 → 14:36:07）**：

- **完成率**：23/23 轮 `exit 0`、`completed=160`、`failed=0`、`pending=0`；总计 **3680/3680** 成功。
- **耗时稳定**：单轮 harness 墙钟 151.1–166.1 s（均值 157.1 s）；arm wave 合计 137.9–152.4 s（均值 143.4 s，约 67 页/分）；无逐轮退化。
- **形状**：23/23 轮 `4×8`、`EffectiveInFlight=32`；顺序上下文 92 个（4×23）、moli 启动 92 次（4×23）、通道作用域池创建 23 次 / 关闭 23 次；每轮结束 `moliLeft=0, chromeAutoLeft=0`，23 份轮次日志中 `Stopping N leftover ...` 0 行。
- **任务/内容**：持久化 JSONL 3680 条最终记录全部 status 200，0 条任务消息、0 条 0 字节，`pageContentBytes` 9418–15508 B；MockSite 每轮复用同一批 160 个 URL，存储覆盖为 160 个非空 HTML（共 2.1 MiB），0 个空文件。
- **错误/超时信号全 0**：`No driver available`、`Illegal web driver`、`Send pending`、`Failed to send a CDP message`、`is unhealthy`、`Page fetch is being retried`、`Critical memory`、`empty page content`、`hung swarm task`、`Target.createTarget timed out`、`Failed requirement`、`IllegalArgumentException`。
- **RSS/内存**：1221 个采样（活跃 1013），moli 进程峰值恒为 4、RSS 峰值 729.2 MiB、活跃均值 607.8 MiB；按 10 分钟活跃窗口峰值 729 / 716 / 718 / 714 / 718 / 721 / 716 MiB，呈平台期无累积增长；Chrome 0；空闲内存 7157–9877 MiB，无泄漏迹象。
- **结论**：moli 4×8 产品链路在小时级连续压测下稳定：3680 页全部成功，无空页、无重试、无超时、无驱动/连接错误、无进程残留、RSS 无增长。范围：MockSite 本地页；真实站点长跑仍为 §17.8.9 的 5 轮 / 160 页。

产物：`target/throughput/moli-soak-2026-12-19/cycle-01..23/throughput.md|throughput.json`；轮次记录 `C:\Users\pereg\.browser4\swarm-rerun\soak-cycles.jsonl`、`soak-driver.log`、`rss-soak.csv`、`soak-cycle-*.log`。基线已同步到 `docs-dev/copilot/moli/moli-multi-browser-tab-baselines-2026-12-19.json` 的 `mock_4x8_hour_soak`。

#### 17.8.15 池满等待语义实现（§15.3，2026-12-19）

**背景**：§15.3 指出 `MultiPrivacyContextManager.runWithPrivacyContextChecked` 在所选隐私上下文暂时没有 promised web driver 时立即返回 `FetchResult.crawlRetry(..., delay=10s, "No driver available")`，把容量等待算进爬取重试预算，并用固定 10 s × 4 猜冷启动时长；高负载下表现为 `No driver available` 失败或 408。

**实现**（`browser4-core/browser4-protocol/.../emulator/context/MultiPrivacyContextManager.kt`）：

- 新配置 **`browser.task.wait.max`**（支持 `3s`/`1500ms` 等 `getDuration` 格式；`0` 禁用等待，恢复旧的立即 crawl retry 行为）；默认预算随后按非 SPA 页面超时对齐，见 §17.8.16。
- 新增内部挂起函数 `awaitWebDriverPromise(page, maxWaitMillis, hasPromise, isUsable, ...)`：
  - 立即通过 `page.getBeanOrNull(FetchWaitListener::class.java)` 上报 `onWaiting(0)`，之后每 30 s 发一次心跳（每 1 s 轮询 promise），与 `ChannelAwareBrowserFetcher` 的 waiting 心跳一致，避免任务被 stale-task reaper 误杀；
  - promise 出现立即返回等待耗时；耗尽预算、任务取消、管理器失活或隐私上下文被关闭/不可用则提前结束；
  - 超时后重新 `checkPrivacyContext`：若上下文已不可用按该错误 crawl retry，否则记录 `No driver available after waiting X ms` 并回落原来的 `crawlRetry(..., 10s, "No driver available")`；
  - 等待期间不调用 `crawlRetry`，不消耗爬取重试预算；promise 在等待期间到达时记录 `Web driver became available after waiting X ms` 后正常 `doRunAndUpdate`。
- 开始等待用 `DEBUG` 日志，避免高并发池满时刷屏；获得 driver 用 `INFO`，超时才 `WARN`。

**测试**（`MultiPrivacyContextManagerRetryTest`，7 条全通过；同批 `MultiPrivacyContextManagerTest`、`PrivacyContextManagerTests`、`ChannelAwareBrowserFetcherTest` 通过）：

- `pool full wait uses the configured budget and defaults to 120 seconds`：`ImmutableConfig()` 默认 120000 ms，`MutableConfig` `"3s"` → 3000 ms；
- `waiting for a driver promise reports heartbeats and returns as soon as it appears`：虚拟时钟 5 s 时 promise 出现，返回 5000 ms，收到初始 `onWaiting(0)` 及 ≥2 s 周期心跳；
- `waiting for a driver promise stops at the budget when none appears`：5 s 预算耗尽返回 5000 ms；
- `waiting stops early when an already promised or disabled budget is seen`：已有 promise/预算 0 时返回 0 且不睡眠；
- `waiting stops early when the context becomes unusable`：上下文 2 s 不可用，提前返回 2000 ms。

**产品回归（最新 bundle，moli 1.1.32，独立后端 `app-data-full11` + MockSite 18080）**：

- 故意用超额负载触发等待路径：moli `4 contexts × 2 tabs`（容量 8）+ 32 页 / 并发 32 / 1 波。
- 结果：**32/32 成功**，0 failed、0 pending，墙钟 101.1 s（有效并发 8，约 18.8 页/分）；`No driver available, waiting`、`No driver available`、`empty page content`、`Illegal web driver`、`Send pending`、`Critical memory`、`hung swarm task`、`Failed requirement` 全部 0；形状 4 个顺序上下文、通道作用域池关闭 1 次、结束后 `moli=0, chromeAuto=0`。
- 说明：产品端并发被限制为会话有效并发（4×2→8），因此该冒烟没有触发 `hasWebDriverPromise=false` 的实际等待分支；等待分支由上述虚拟时钟单测直接覆盖。真实运行中该分支覆盖“上下文背景预热/驱动暂时重分配”等暂无 promise 的窗口。

runtime bundle 已重建；文档与基线 `fixes_included` 已同步。

#### 17.8.16 池满等待预算对齐非 SPA 页面超时（2026-12-19）

**查证（非 SPA 每网页超时）**：

- 非 SPA 抓取的任务级/页面级超时是 **`fetch.task.timeout`**，基线库默认 `AppConstants.FETCH_TASK_TIMEOUT_DEFAULT = PT10M`（10 分钟）；`PulsarSettings.applySPA(false)` 会 `unset(fetch.task.timeout)` 并清除系统属性，因此非 SPA 走默认 10 分钟。
- SPA 模式（`BrowserSettings.withSPA`）把 `fetch.task.timeout` 与 `privacy.idle.timeout` 设为 `PT24000H`（1000 天）并置 `browser.spa.mode=true`——这不是典型抓取页超时。
- 网页超时释放 WebDriver 的链路：`WebDriverPoolManager.runCancelableWithTimeout` 以 `driver.browser.settings.fetchTaskTimeout`（即 `fetch.task.timeout`）包裹 `withTimeout`，超时取消任务后 `runWithDriverPool` 的 `finally { driverPool.put(driver) }` 把 WebDriver 归还池；`ConcurrentStatefulDriverPoolPool.promisedDriverCount` 随之恢复 >0，等待页面的 `hasWebDriverPromise()` 才会变为 true。因此等待预算必须覆盖“占用页最长持有一个 driver 的时间”，而不是拍脑袋的 120 s。

**调整**（`MultiPrivacyContextManager.kt`）：

- `waitBudgetMillis(conf)`：
  - 显式配置 `browser.task.wait.max` 且格式合法（数字+`ms/s/m/h/d` 或 ISO-8601 `PT…`）→ 使用该值；`0` 禁用等待；非法配置不再静默变成 0，而是回落到推导值。
  - 否则走 `defaultWaitBudgetMillis(conf)`：非 SPA 用生效的 `fetch.task.timeout`（默认 `PT10M` = 600000 ms，用户配置更短/更长时随之变化）；SPA 模式（`browser.spa.mode=true`，其 `fetch.task.timeout` 为 1000 天）回退到 `FETCH_TASK_TIMEOUT_DEFAULT`（10 分钟）；`fetch.task.timeout <= 0` 或解析失败也回退 10 分钟。
- 兜底：
  - 等待期间 `isUsable` 新增 `!privacyContext.isIdle`；上下文 idle/closed/inactive 时提前结束并由 `checkPrivacyContext` 走对应 `crawlRetry`；
  - 等待期间任务被取消 → 返回 `FetchResult.canceled(task, "Task was canceled while waiting for a web driver")`，不再错误走 crawl retry；
  - 预算耗尽仍未 promise → 记录 `No driver available after waiting X ms (budget Y ms)` 并回落原有 `crawlRetry(delay=10s, "No driver available")`（典型 10 分钟占用到期释放 driver 时，等待页最多等一个页超时；边界竞态由 10 s 后重试兜底）；
  - promise 出现则记录等待耗时并正常执行。

**测试**（`MultiPrivacyContextManagerRetryTest`，8 条全通过；同批 `MultiPrivacyContextManagerTest`、`PrivacyContextManagerTests`、`ChannelAwareBrowserFetcherTest` 通过）：

- 非 SPA 默认 → 600000 ms；显式 `3s` → 3000 ms；显式 `0` → 0（禁用）；非法字符串 → 回落 600000 ms；
- `fetch.task.timeout=3m` → 180000 ms；
- SPA `browser.spa.mode=true` + `fetch.task.timeout=PT24000H` → 回落 600000 ms；
- `fetch.task.timeout=0s` → 回落 600000 ms；
- 原有心跳/promise 到达/预算耗尽/已 promise 不睡眠/上下文不可用提前结束用例继续通过。

**文档/基线**：`docs/config.md` 更新 `browser.task.wait.max` 的推导与兜底语义；基线 JSON `fixes_included` 更新。runtime bundle 已重建。

## 18. 形状与吞吐：2026-12-27 公平并发重测（对 §16/§17 的修正）

### 18.1 为什么要重测

§16/§17「放开到 4 contexts × 8 tabs」依据的是 1.1.32 探针的**墙钟并行**结论（8 tab 或 32 tab 都"能全部完成"）与当时的吞吐数字。2026-12-27 用修复后的 CLI 复测发现两件事：

1. 当时"32 在飞"是 CLI 提交节拍（264–327 ms/URL）与单页耗时的乘积，实际并发只有 ~10–12（`b262a84c3a` 修复，详见下一轮计划的 §10.23）；
2. 真正跑到 32/32 后，8 tab 挤在一个 moli 进程里会让**每页导航**被拉长 4–5 倍。

### 18.2 数据（MockSite，160 页单波，B 档关等待，实测 32/32，两序交换）

| 形状 | `navigate` 中位 | 单页中位 | Starts/s | RSS / 进程 |
|---|---|---|---|---|
| moli 4×8，浏览器级单 socket（§16 落地形态） | 734–865 ms | 5,195–5,761 ms | 5.5–6.4 | 0.85 GB / 4 |
| moli 4×8，每 tab 独占 socket（仅 A/B，开关已移除） | 799 ms | 4,958 ms | 6.4 | 0.93 GB / 4 |
| moli 32×1（一页一进程） | **165 ms** | **3,922 ms** | **8.0** | 2.3 GB / 32 |
| Chrome 4×8（参照） | 108–115 ms | 3,793–3,995 ms | 8.0–8.4 | 17 GB / 250 |

分阶段中位（`[B4-DIAG] stage=page`，每臂 ~192 页，ms）：

| 形状 | navigate | settle | fixedWait | capture | 单页总量 |
|---|---|---|---|---|---|
| Chrome 4×8 | 108–115 | 1,122–1,181 | 1,696–1,765 | 168–223 | 3,793–3,995 |
| moli 4×8 单 socket | 734–865 | 1,280–1,323 | 1,865–1,931 | 292–336 | 5,195–5,761 |
| moli 4×8 每 tab socket | 799 | 536 | 2,106 | 389 | 4,958 |
| moli 32×1 | 165 | 1,185 | 1,724 | 234 | 3,922 |

`poolWait` 四臂都是几十毫秒；moli 4×8 的后端 CPU 仅 40–48%（在等），32×1 升到 ~117%（在算）。

### 18.3 对 §16/§17 的影响

- **功能同构成立**：4×8 能开、8 个 tab 共享同一 `--profile-dir`、160/160 无空页；§16 的 context↔profile 映射不变。
- **吞吐不同构**：moli 4×8 的 `navigate` 是 Chrome 的 6–8 倍，整页慢 30–44%；差距的来源是**引擎进程内的页面并发**——给每 tab 独占 socket 后 `navigate` 仍 799 ms，传输层不背这个锅。
- 「一页一进程」可回到 Chrome 水平，但与「多 tab 共享同一 profile」互斥（`--profile-dir` 被进程独占，第二个进程起不来，§16.1 探针）。曾在 2026-12-27 试做过该形状（会话摊平 4×8→32×1），验证后**已回退**，理由与实测见下一轮计划 §10.25。
- 因此本轮只改**使用建议**，不改默认形状：需共享登录态/存储时保持本文形状，并按 §18.2 预期单页耗时；需要吞吐且不需要共享状态时，提高 context 数、每 context 留 1–2 个 tab，跨进程用 `moli serve --cookie-jar <file>` 或 `moli fetch --profile-dir <dir>` 传状态。
- 历史数字（§13–§15 的 101–148 s、§16.1 的 3,242 ms/8 tab 等）都出自节拍压制或纯墙钟口径，不可与 §18.2 混用。

### 18.4 复现

```powershell
# chrome / moli 同一次调用、两序交换（B 档关等待）
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -ArmOrder chrome-first -Site mock `
  -Pages 160 -Concurrency 160 -Waves 1 -ChromeContexts 4 -ChromeTabs 8 `
  -LoadOptions '-scrollCount 0 -requireNotBlank' `
  -ServerOpts '-Dmoli.block-private-networks=false -Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true' `
  -Out target/throughput/disc3-a
```
产物：`target/throughput/disc3-a`、`disc3-b`（chrome/moli）、`disc4-moli-32x1`（一页一进程）、`disc5-moli-4x8-per-tab-socket`（每 tab socket，对应开关已移除）。脚本自带 `-MinInFlightRatio`（默认 0.8）门禁与按任务时间戳重建的并发曲线。





