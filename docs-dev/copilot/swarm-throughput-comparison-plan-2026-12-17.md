# Swarm 吞吐对比测试方案（Chrome vs moli）

> **2026-12-27 口径更新**：本方案里的"在飞"与"页/分"受两个陷阱影响，已在本轮修正——(1) `swarm submit` 曾每 URL 一次跨进程锁 + 整表读改写（264–327 ms/URL），请求 32 在飞实测只有 ~10–12（`b262a84c3a` 修复，整批一次写入）；(2) 臂墙钟页/分含引擎启动（chrome/lightpanda 可达 37–41 s 落在首任务前）。因此吞吐结论必须记录起跑速率/按任务时间戳的并发峰值，跨引擎用 `Starts/s` 或 task span。公平并发重测与分阶段归因见 [nonchromium 下一轮测试计划](nonchromium-next-round-test-plan-2026-12-25.md) §10.23–10.24，moli 形状取舍见 [多 tab 模拟方案](moli/moli-multi-browser-tab-simulation-plan-2026-12-17.md) §18。

> 方法部分已由 [Chrome × moli 测试方法论（统一版）](moli/moli-vs-chrome-test-methodology-2026-12-19.md) 取代；本文保留为方案与脚本说明，实际结果以方法论文档 §7.6 的基线为准。

- 日期：2026-12-17
- 状态：方案 + 脚本，未执行
- 关联：[moli 公平性能对比计划](moli/moli-vs-chrome-fair-test-plan-2026-12-12.md)、[moli 适用性矩阵](moli/moli-browser-test-matrix-2026-12-10.md)、issue #664 / #677
- 脚本：[run-swarm-throughput.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/run-swarm-throughput.ps1)

## 1. 目标

测 32 路并发下的整站吞吐：每次测试抓 **160 个商品详情页**（32 并发 × 5 波），每页打开后向下滚动一次，HTML 落盘。两个站点各跑一遍：本地 MockSite 电商站、真实 amazon.com。

与已有的单页对比（#677，63 个单页用例，moli/Chrome = 0.389）互补：那个结论只覆盖顺序单页，不涉及并发。

## 2. 必须先决策的约束：swarm 无法表达「32 个 moli 进程」

方案里「Chrome 4 实例 × 8 页 = 32，moli 32 进程 = 32」这两条腿，**第二条在当前产品里走不通**，原因是三处代码的叠加：

1. swarm 是**全局单例会话**：`PulsarSessionManager.ensureSwarmSession()` 固定用 `SWARM_SESSION_ID`，再 `sessions.computeIfAbsent(sessionId)`（`browser4-rest/.../PulsarSessionManager.kt:237-290`）。开不出 32 个独立 swarm 会话。
2. 建会话时按引擎钳制并发：`clampSwarmConcurrency(capabilities, engineMaxConcurrentPages(channel))`（同文件 `:252-262`），规则是 `maxOpenTabs × maxBrowserContexts ≤ maxConcurrentPages`（`:1889-1933`）。
3. moli 的 `MoliBinaryResolver` 声明 `maxConcurrentPages = 1`，所以 `--max-browser-contexts 32 --max-open-tabs 1` 会被钳制成 `1 × 1`。测试 `MCPToolControllerOpenSessionTest.kt:51-88` 就是这个断言（传入 6×2 期望 1×1）。

结论：**一个 swarm 会话最多只能让 moli 跑 1 页**。要 32 个 moli 进程，只能是 32 个互相独立的会话/进程，而 CLI 里唯一「每次调用各自建会话」的入口是 `crawl`（`swarm` 系列工具不满足）。

### 三个可选路径

| 方案 | Chrome 腿 | moli 腿 | 代价 |
|---|---|---|---|
| **A（推荐）** | swarm，4 contexts × 8 tabs = 32 | 32 个并发 `crawl` 进程，后端以 `-Dbrowser.channel=moli` 启动 | 两侧驱动方式不同；moli 腿不经过 swarm |
| B | swarm 4×8 | swarm，实际被钳制为 1 页串行 | 两腿都用 swarm，但 moli 只能 1 路，160 页约 100 分钟，测的是「实际产能」而非 32 路并发 |
| C | swarm 4×8 | 加一个禁用钳制的开关后再用 swarm 开 32 contexts | 要改核心语义，按仓库规则需先批准；且与 moli 声明的能力上限冲突，测出来的失败大概率是引擎真实缺陷 |

下文与脚本按 **方案 A** 实现，`-Arm` 可单独跑任一侧。若你选 B，脚本用 `-Arm moli -MoliMode swarm`；若选 C，需要先落地那个开关。

## 3. 拓扑与参数

| 项 | Chrome 腿 | moli 腿 |
|---|---|---|
| 驱动入口 | `swarm create` / `swarm submit` | 32 × `crawl` |
| 并发 | `--max-browser-contexts 4 --max-open-tabs 8` | 32 个进程，每个 1 页 |
| 每轮页数 | 32 | 32 |
| 波次 | 5 | 5 |
| 合计 | 160 | 160 |
| 频道 | `--channel chrome` | 后端 `-Dbrowser.channel=moli` |

每波 Chrome 提交一个 32 条种子的 `--seed-file`；moli 的 32 个 worker 各自持有 5 条种子顺序执行，5 轮跑完正好 160 页。

## 4. 页面动作

- 滚动一次：`-scrollCount 1`（`LoadOptions.kt:313-330`，别名 `-sc`），配合 `-waitAfterLoad 2s`（`:365-368`）让懒加载内容落地。
- Chrome 腿通过 `swarm submit --load-options "-scrollCount 1 -waitAfterLoad 2s"` 透传；moli 腿通过 `crawl --args "-scrollCount 1 -waitAfterLoad 2s"` 透传。
- HTML 落盘：`storeContent` 默认 true（`LoadOptions.kt:515-541`），不需要额外开关；跑完用数据目录下文件数增量核对，而不是假定固定路径。

## 5. 预热

两个站点都必须先预热，否则第一波会混入冷启动与反爬惩罚。

**MockSite**

1. 拉 `http://localhost:18080/ec/sitemap.xml`，取商品详情页作为种子；
2. 顺序访问 3 个详情页，确认 200 且 `#productTitle` 非空；
3. 再并发 4 页试跑，确认无失败后才进正式波次。

**amazon.com**

1. 访问主页，滚动一次，确认语言/货币与账号一致（沿用 issue #675 里记录的流程）；
2. 访问一个榜单页，滚动一次；
3. 顺序访问 3 个商品详情页，确认 `#productTitle` 非空、未被反爬拦截；
4. 并发 4 页试跑。任何一步失败即中止，不进入正式测量。

## 6. 指标

| 指标 | 口径 |
|---|---|
| 总墙钟 | 从第一波提交到最后一批完成 |
| 吞吐 | 成功页数 / 总墙钟（页/秒、页/分钟）；**跨引擎比较以 `Starts/s` 或 task span 为准**——页/分含引擎启动（chrome/lightpanda 可达 37–41 s 落在首任务前），不可跨臂直接比 |
| 成功率 | 成功页 / 160，失败按原因分类（超时、空内容、非 200、反爬拦截） |
| 单页耗时 | Chrome：`swarm list` 的每任务时间；moli：每个 `crawl` 进程的墙钟 |
| 落盘核对 | 数据目录 HTML 文件数增量 ≥ 成功页数 |

## 7. 风险与控制

| 风险 | 控制 |
|---|---|
| Amazon 反爬（32 并发几乎必然触发） | 预热 + 4 页 ramp；一旦 ramp 失败就中止并记录，不硬刷；必要时降低并发或走代理（`browser.proxy`） |
| 32 个 moli 进程内存 | 约 0.2 GB/进程 ≈ 6.4 GB，脚本启动前检查可用内存 ≥ 10 GB |
| 缓存导致假快 | 两个腿都带 `--refresh` / `-refresh`，种子 URL 每轮追加一次性查询参数或使用不同 ASIN |
| 重复种子被去重 | 160 条种子必须是 160 个不同 URL |
| 残留 Chrome/moli 进程 | 脚本启动前清理，结束后核对残留数 |
| 磁盘 | 160 页 HTML 约几十 MB，脚本检查剩余空间 ≥ 5 GB |

## 8. 脚本用法

```powershell
# 本地 MockSite，两腿都跑
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 32 -Waves 5

# 真实 Amazon，需要先准备 160 条 ASIN 种子
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site amazon -Seeds .\target\amazon-seeds.txt

# 只跑一侧
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm chrome -Site mock
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm moli -Site mock

# 不实际执行，只打印计划
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -DryRun
```

产物：`target/throughput/<timestamp>/` 下的 `throughput.json`、`throughput.md`、`waves/*.txt`（每波种子）、`worker-logs/`（moli 腿 32 份日志）。

## 9. 待确认

1. 选方案 A / B / C。A 是脚本当前实现；B 不需要改脚本结构；C 需要先批准并实现开关。
2. Amazon 种子来源：从榜单页/搜索页现采 160 个 ASIN 是否可接受（会额外产生请求），还是由你提供固定清单。
3. 是否接受 moli 腿用 `crawl` 而不是 swarm（这是方案 A 的必然结果）。
