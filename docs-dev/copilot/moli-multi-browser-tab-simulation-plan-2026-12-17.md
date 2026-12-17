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
