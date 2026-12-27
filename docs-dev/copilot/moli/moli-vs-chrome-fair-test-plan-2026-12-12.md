# moli × Chrome 公平性能对比测试计划

> 方法部分已由 [Chrome × moli 测试方法论（统一版）](moli-vs-chrome-test-methodology-2026-12-19.md) 取代；本文保留为执行记录，其结果属于 L1a（用例级单页成本），不能外推吞吐。
>
> **2026-12-27 口径提醒**：本文的任何并发/吞吐数字都早于 CLI 提交节拍修复（`b262a84c3a`：`swarm submit` 每 URL 一次跨进程锁 + 整表读改写，请求 32 在飞实测只有 ~10–12）。单页计时（L1a）不受该缺陷影响；吞吐结论请改用 [nonchromium 下一轮计划](../nonchromium-next-round-test-plan-2026-12-25.md) §10.23–10.24 的公平重测。

- 日期：2026-12-12 03:00（Asia/Shanghai）执行
- 代码基线：`4.17.x`（`4.17.7-SNAPSHOT`）
- 关联：[总对比计划](moli-vs-chrome-comparison-test-plan-2026-12-11.md)、[moli 适用性矩阵](moli-browser-test-matrix-2026-12-10.md)
- 脚本：[run-fair-comparison.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/run-fair-comparison.ps1)

## 1. 目的

回答一个比「一次跑下来谁快」更严格的问题：**在消除冷启动、并发差异、执行顺序和机器负载干扰后，moli 与 Chrome 在单页/单会话路径上的稳态耗时差异是多少，且这个差异是否稳定。**

首轮（B1/B2/B3）已经给出方向性观察：moli 在本地 fixture 上合计耗时约为 Chrome 的 61%–66%。但那一轮是单次采样、未预热、Chrome 先跑，不能作为结论。本计划只做公平化后的重复测量。

## 2. 首轮中的不公平因素

| 不公平因素 | 首轮表现 | 本计划的处理 |
|---|---|---|
| 冷启动 | Chrome 每轮第一个测试类包含驱动/页面初始化成本 | 每通道预热 1 轮并丢弃 |
| 单次采样 | 每用例只有 1 个样本，无法区分噪声与差异 | 每通道 5 轮，报告中位数与 P90 |
| 执行顺序 | 先跑完 Chrome 再跑 moli，机器状态可能漂移 | 交替执行 chrome → moli → chrome → moli |
| 并发差异 | 执行当时 moli 声明 `maxConcurrentPages=1`，Chrome 默认并行；**当前 moli 已不声明上限**，实测 32/32 在飞 | `fair` stage 只包含单页/单会话用例；多页 crawl 归入 `throughput`，只报告不判定 |
| 构建时间污染 | Maven 墙钟包含 15 模块 reactor 构建 | 主指标用 Surefire `testcase time`；墙钟单独记录 |
| 环境干扰 | 26 个残留自动化 Chrome、用户后端占内存 | 运行前清理残留 Chrome、停止 18182 后端、记录 CPU/内存/电源计划 |
| 测试自身波动 | `RequiresAI` 用例依赖模型与外部 CLI | 默认排除 `ManualOnly,RequiresAI` |

## 3. 被测范围

### 3.1 公平档（`fair` stage，判定快慢）

| 测试类 | 说明 | 首轮单轮耗时（Chrome / moli） |
|---|---|---|
| `CommandXSqlTest` | 单页 X-SQL 提取 | 22.6s / 13.8s |
| `HtmlSnapshotScenariosE2ETest` | 39 个单页 snapshot 场景 | 226.2s / 106.5s |
| `StorageStateCookiePathE2ETest` | 会话/cookie 状态 | 23.3s / 11.4s |
| `MCPToolControllerE2ETest` | 18 个单页交互用例（排除 2 个 RequiresAI） | 82.9s / 52.9s |

选择标准：一个用例只驱动一个页面或一个会话，不触发多 tab 并发。这样两边的并发设置相同，测到的是引擎本身而不是调度器。

### 3.2 产能档（`throughput` stage，只报告）

| 测试类 | 为什么单独报告 |
|---|---|
| `CrawlLinkDiscoveryTest` | 多页链接发现，Chrome 侧 `parallelTabs` 可能 >1，moli 被钳制为 1 |
| `CrawlXSqlE2ETest` | 多页 crawl，同上 |

产能档的结论必须写成「相同批次规模下的总耗时」，并注明「moli 串行、Chrome 并行」，不能直接换算成单页快慢；跨引擎的吞吐结论以 `Starts/s` 与 task span 为准，不用含引擎启动的页/分（公平并发重测见 [nonchromium 下一轮计划](../nonchromium-next-round-test-plan-2026-12-25.md) §10.23–10.24）。

## 4. 采样设计

| 项 | 值 |
|---|---|
| 预热 | 每通道 1 轮，丢弃 |
| 测量轮次 | 每通道 5 轮 |
| 顺序 | 交替：chrome → moli → chrome → moli … |
| 主指标 | 每用例每轮的 Surefire `testcase time`（秒） |
| 汇总指标 | 跨轮中位数、P90、min/max、moli/chrome 中位数比值 |
| 参考指标 | 每轮 Maven 墙钟（含构建，仅用于发现异常） |

每一轮都是独立的 Maven 进程、独立的 Spring 测试上下文、独立的浏览器进程，避免状态跨轮残留。

## 5. 判定规则

1. **用例级**：用跨轮中位数计算 `ratio = moli / chrome`。
   - `ratio < 0.90` → moli 更快
   - `ratio > 1.10` → Chrome 更快
   - `0.90 ≤ ratio ≤ 1.10` → 持平（噪声带）
2. **稳定差异**：5 轮中至少 4 轮的 moli 中位数落在同一侧，才算「稳定」；否则只写「方向一致但波动」。
3. **汇总级**：报告两侧「用例中位数之和」的比值，但不把它当作单一分数——它会被耗时长的大用例（HtmlSnapshot）主导。
4. **异常优先**：任一轮基线失败，本轮结果作废并停止；任一轮候选出现失败用例，该用例标记为异常，不参与快慢统计。
5. **不做外推**：结论只覆盖 `fair` stage 的单页路径；多页并发、启动时间、内存占用不在本计划结论内。

## 6. 环境控制

运行前（脚本自动执行）：

- 停止命令行含 `.browser4|PULSAR` 的残留自动化 Chrome（`-KeepStaleChrome` 可跳过）。
- 停止监听 18182 的 Browser4 后端（`-KeepBackend` 可跳过），避免其 JVM 与浏览器和被测 JVM 争抢 CPU/内存。
- 记录 CPU 型号/逻辑核数、总内存/空闲内存、电源计划、OS 版本、Chrome/moli/Java 版本。

运行期间的人工约束：

- 不在同一台机器上跑其他构建、测试或浏览器任务。
- 使用同一电源计划与同一网络环境；只用本地 MockSite fixture，不访问公网。
- 笔记本接通电源（电池模式的 CPU 调度会改变结果）。

已知不可控因素：Windows Defender 实时扫描、系统更新、后台索引。若某一轮墙钟明显偏离其余轮次，报告中标注该轮可疑，但不自动剔除（剔除规则需事先固定，不能事后挑选）。

## 7. 执行

```powershell
pwsh bin/tests/moli/run-fair-comparison.ps1 `
  -Stage fair `
  -Warmup 1 `
  -Rounds 5 `
  -Out target/comparison/fair-20261212-0300
```

时间预算（基于首轮单轮耗时）：

| 阶段 | 估算 |
|---|---|
| 预热（chrome + moli） | ~13 分钟 |
| 5 轮测量（每轮 chrome ~7.5 分钟 + moli ~4.7 分钟） | ~61 分钟 |
| 环境准备与汇总 | ~3 分钟 |
| **合计** | **约 75–90 分钟** |

产物：

- `target/comparison/fair-20261212-0300/fair-metrics.json` / `.md` —— 每用例中位数/P90、比值、汇总
- `comparison.json` / `.md` —— 由 `summarize-channel-comparison.ps1` 生成的逐用例对齐与差异表
- `comparison-meta.json` —— 版本、环境快照、每轮墙钟
- `runs/<channel>/fair/round-NN/` —— 原始 Surefire XML

失败处理：基线（Chrome）任一轮失败会立即中止并保留现场；候选失败只记录不中止。中止后不自动重试，避免在异常机器状态下刷数据。

## 8. 凌晨三点调度

一次性任务，2026-12-12 03:00（Asia/Shanghai）执行上面命令，输出固定到 `target/comparison/fair-20261212-0300`。任务完成后读取 `fair-metrics.md` 与 `comparison.md`，按 §5 的规则给出结论，并明确标注「仅覆盖单页路径」。

调度状态：已创建，任务 ID `e576873e`，名称「moli vs Chrome 公平性能对比」，下次运行 `2026-12-12T03:00:00+08:00`。

调度不改变上述协议；若机器在 03:00 不可用或 moli 缺失，任务失败并保留原因，不自动重试。

## 9. 结果记录模板

```text
Run: fair-20261212-0300
Rounds: 5 measured / 1 warmup discarded / alternating
Environment: <CPU>, <RAM>, <power plan>, Chrome <ver>, moli <ver>

Fair (single-page) cases: N
Chrome median sum: X s | moli median sum: Y s | moli/chrome = Z
moli faster: a cases | Chrome faster: b cases | tie: c cases

Stable moli wins:
  - <test>: chrome median A s (P90 A') vs moli median B s (P90 B'), ratio R

Stable Chrome wins:
  - <test>: ... ratio R

Caveats:
  - single-page only; multi-page throughput reported separately
  - one round deviated by >2x? <yes/no + round id>
```

## 10. 执行记录

### 10.1 2026-12-12 03:00 定时运行（产物已丢失）

任务 `e576873e` 执行 1 次，04:20 完成，63 个用例全部通过：

- 中位数之和：Chrome 352.04s，moli 186.59s，`moli/chrome = 53%`
- 57 个 moli 更快、5 个持平、1 个 Chrome 更快
- Chrome 第 4 轮有轻度长尾，已标注未剔除
- 环境：moli 1.1.28、Chrome 159、Win11 / i9-13900H

`target/comparison/fair-20261212-0300` 之后随 `target/` 清理被删除，未保留原始 XML，无法复核 P90。

### 10.2 2026-12-16 重跑（3/5 轮完成，第 4 轮中止）

脚本与 stage 清单完好（语法校验通过），`fair` stage 的 4 个测试类仍在 `browser4-rest-tests` 中，moli 已升级到 1.1.32，代码基线 4.17.9-SNAPSHOT（`4.17.x` @ `508b34b127`）。

**尝试一（`fair-20261216`）：Chrome 预热即失败。** 日志显示 `Failed to start chrome process. alive: false, exit code: 21` 连续 3 次，伴随 `FAILED TO START BROWSER — Chrome processes: 10 | Edge processes: 37`。`CommandXSqlTest#testPageVisitWithXSqlReturnsRows` 因此报 `expected: <200> but was: <0>`。判定为环境污染（残留浏览器进程 + 内存压力），非引擎差异；`git log v4.17.7..HEAD` 显示浏览器模块无改动。

**尝试二（`fair-20261216-r2`）：预热与 1–3 轮完成，第 4 轮 Chrome 中止。**

中止原因：`StorageStateCookiePathE2ETest#deepPathCookieIsScopedByPath` 的 `POST /mcp/call-tool` 读取超时，单用例耗时 2575s（43 分钟），Maven 报 `BUILD FAILURE`。Chrome 第 4 轮合计 3912.5s，是其余轮次（791/815/848s）的 4.7 倍，属明确异常轮。

有效数据（排除 Chrome 第 4 轮，其余各 3 轮）：

| 通道 | round-01 | round-02 | round-03 | 均值 |
|---|---|---|---|---|
| Chrome | 791.5s | 815.2s | 847.5s | ~818s |
| moli | 283.1s | 284.7s | 289.8s | ~286s |

按用例跨轮中位数汇总：

| 项 | 值 |
|---|---|
| 用例数 | 63 |
| Chrome 中位数之和 | 797.35s |
| moli 中位数之和 | 285.14s |
| moli/chrome | **35.8%** |
| moli 更快（ratio<0.9） | 55 |
| Chrome 更快（ratio>1.1） | 4 |
| 持平 | 4 |

分测试类：

| 测试类 | 用例数 | Chrome | moli | 比值 |
|---|---|---|---|---|
| `StorageStateCookiePathE2ETest` | 4 | 49.86s | 14.96s | 0.30 |
| `HtmlSnapshotScenariosE2ETest` | 39 | 527.28s | 169.25s | 0.32 |
| `MCPToolControllerE2ETest` | 18 | 172.80s | 67.91s | 0.39 |
| `CommandXSqlTest` | 2 | 47.41s | 33.03s | 0.70 |

Chrome 更快的 4 项均为亚秒级微用例或噪声带边界：`testToolsEndpointCoversAllCliCommands` 0.08→0.12s、`testOpenUsesTemporaryProfileMode` 0.10→0.13s、`whenSayHelloThenReturnsHello` 0.06→0.07s、`CommandXSqlTest#whenSayHelloThenReturnsHello` 4.86→5.37s。

**与 12-12 的差异不能直接比较**：当日 Chrome 合计 791–848s，12-12 为 352s，慢约 2.3 倍；moli 285s vs 186s，慢约 1.5 倍。即本机当日整体变慢且 Chrome 降幅更大，绝对秒数跨日不可比，只能用同一次运行内的比值。比值从 53% 降到 35.8% 也混入了 moli 1.1.28→1.1.32 的版本变量，不能单独归因于引擎。

**未完成项**：Chrome 第 4 轮为异常轮（43 分钟挂起），moli 第 4、5 轮与 Chrome 第 5 轮未执行，因此本结果只有 3 轮，未达到 §4 规定的 5 轮。

### 10.3 2026-12-16 23:50 完整 5 轮运行（有效基准结果）

输出目录 `target/comparison/fair-20261216-r3`，命令：

```powershell
pwsh -NoProfile -File bin/tests/moli/run-fair-comparison.ps1 -Stage fair -Warmup 1 -Rounds 5 -Out target/comparison/fair-20261216-r3
```

#### 环境

| 项 | 值 |
|---|---|
| 开始 / 结束 | 2026-12-16 23:50:49 → 2026-12-17 02:46:26（2h55m） |
| 代码基线 | `4.17.x` @ `508b34b127`（4.17.9-SNAPSHOT） |
| CPU / 逻辑核 | 13th Gen Intel Core i9-13900H / 20 |
| 内存 | 32492 MiB 总，14061 MiB 空闲 |
| OS | Windows 11 家庭版 中文版（10.0.26300） |
| 电源计划 | 平衡（381b4222） |
| Chrome | 159.0.8154.107 |
| moli | 1.1.32 |
| Java | 25.0.3 LTS |
| 运行前残留自动化 Chrome | 0 |
| 运行前 18182 后端 | 未监听 |

#### 逐轮过程

每轮为独立 Maven 进程 + 独立 Spring 上下文 + 独立浏览器进程。`墙钟` 含 Maven 构建与 JVM 启动，`用例耗时` 为 Surefire `testcase time` 合计（不含构建），二者分开记录。

| 通道 | 阶段 | 墙钟 | 用例耗时 | XSql | Snapshot | MCP | Storage | 失败 |
|---|---|---|---|---|---|---|---|---|
| chrome | warmup（丢弃） | 1372.4s | 796.5s | 68.6 | 511.9 | 169.8 | 46.2 | 0 |
| moli | warmup（丢弃） | 620.6s | 307.9s | 58.7 | 166.5 | 67.8 | 15.0 | 0 |
| chrome | R1 | 1091.2s | 761.2s | 49.6 | 496.7 | 171.8 | 43.1 | 0 |
| moli | R1 | 627.4s | 291.5s | 36.8 | 170.9 | 68.9 | 14.9 | 0 |
| chrome | R2 | 1081.2s | 749.6s | 43.4 | 493.9 | 170.7 | 41.5 | 0 |
| moli | R2 | 618.6s | 287.4s | 34.8 | 168.6 | 69.2 | 14.8 | 0 |
| chrome | R3 | 1089.3s | 753.3s | 54.2 | 486.6 | 168.9 | 43.6 | 0 |
| moli | R3 | 619.1s | 285.4s | 33.7 | 167.7 | 69.1 | 15.0 | 0 |
| chrome | R4 | 1083.0s | 753.9s | 41.7 | 498.1 | 173.0 | 41.2 | 0 |
| moli | R4 | 624.7s | 290.5s | 38.4 | 168.3 | 69.2 | 14.6 | 0 |
| chrome | R5 | 1073.5s | 740.1s | 49.8 | 473.0 | 174.9 | 42.5 | 0 |
| moli | R5 | 622.8s | 295.4s | 40.5 | 170.9 | 68.9 | 15.1 | 0 |

稳定性：Chrome 5 轮用例耗时 740.1–761.2s（极差 2.8%），moli 285.4–295.4s（极差 3.5%）。12 次运行全部 `exitCode=0`，63 个用例零失败、零跳过。没有任何一轮偏离其余轮次 2 倍以上，按 §5 无需标注可疑轮。

#### 结果

| 项 | 值 |
|---|---|
| 用例数 | 63 |
| Chrome 中位数之和 | 747.29s |
| moli 中位数之和 | 290.75s |
| **moli / Chrome** | **0.389（38.9%）** |
| 判定 moli 更快（ratio<0.9） | **55** |
| 判定 Chrome 更快（ratio>1.1） | 3 |
| 持平（0.9–1.1） | 5 |

按「5 轮中至少 4 轮同侧」的稳定性标准：

| 分类 | 用例数 | 说明 |
|---|---|---|
| moli 稳定更快 | **55** | 5 轮中 ≥4 轮 moli 更快 |
| Chrome 稳定更快 | 2 | `testToolsEndpointCoversAllCliCommands` 0.07→0.12s（1.74×）、`testSessionLifecycle` 0.18→0.21s（1.14×），均为毫秒级固定开销 |
| 无稳定方向 | 6 | 全部为亚秒级微用例；唯一例外 `CommandXSqlTest#whenSayHelloThenReturnsHello` 5.51→5.27s，实际 moli 略快 |

分测试类（中位数之和）：

| 测试类 | 用例数 | Chrome | moli | 比值 |
|---|---|---|---|---|
| `HtmlSnapshotScenariosE2ETest` | 39 | 483.24s | 169.70s | 0.351 |
| `MCPToolControllerE2ETest` | 18 | 172.19s | 69.21s | 0.402 |
| `StorageStateCookiePathE2ETest` | 4 | 42.34s | 14.82s | 0.350 |
| `CommandXSqlTest` | 2 | 49.52s | 37.01s | 0.747 |

单例差距最大与最重要的几项：

| 用例 | Chrome 中位数（P90） | moli 中位数（P90） | 比值 |
|---|---|---|---|
| `test1k_anInvalidExpiresValueIsRejectedByName` | 12.59（15.22） | 2.89（2.99） | 0.23 |
| `test4b_queryMultipleUrls` | 21.09（28.04） | 11.12（12.14） | 0.53 |
| `testPageVisitWithXSqlReturnsRows` | 44.00（48.64） | 31.74（35.28） | 0.72 |
| `deepPathCookieIsScopedByPath` | 15.09（16.53） | 6.07（6.10） | 0.40 |
| `testInteractionCommands` | 17.20（17.98） | 9.77（9.90） | 0.57 |

#### 结论与边界

1. 在单页/单会话路径上，moli 1.1.32 的稳态耗时约为 Chrome 159 的 **39%**，且结论在 5 轮内高度稳定（55/63 用例稳定同侧）。
2. Chrome 唯一「稳定更快」的两项都是毫秒级固定开销，不影响吞吐判断。
3. 结论仅覆盖 `fair` stage 的单页路径，不能由 38.9% 外推多页并发；`throughput` stage 本次未执行。公平并发重测（`b262a84c3a` 后 32/32 在飞）的并发侧数字为：moli 4 contexts × 8 tabs `Starts/s` 5.5–6.4、一页一进程（32×1）8.0，对照 Chrome 8.0–8.4 —— 即并发要靠多进程，单进程内的页面并发才是 moli 的瓶颈。
4. 本次与 12-12（53%）不可直接比较：机器状态不同（Chrome 352s→747s、moli 186s→291s）且 moli 版本从 1.1.28 升到 1.1.32。38.9% 只能作为同一环境内、同一日的比值使用。
5. 12 次运行均无失败，未触发 §5 第 4 条的异常处理，因此本轮没有作废轮次，也没有事后剔除。