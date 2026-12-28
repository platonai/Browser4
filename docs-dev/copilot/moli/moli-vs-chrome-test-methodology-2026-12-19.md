# Chrome × moli 测试方法论（统一版）

> **2026-12-27 口径补充（吞吐类结论必须遵守）**
> 1. **在飞不是受控变量**：CLI 的 `swarm submit` 曾每提交一个 URL 就取一次跨进程锁并整表读改写任务登记文件（264–327 ms/URL，随登记表增大而变慢），使"请求 32 在飞"实际只有 ~10–12；`b262a84c3a` 已修复（整批一次写入，2 ms/URL）。吞吐结论必须记录**起跑速率**或按任务时间戳重建的并发峰值，并声明达到的并发数。
> 2. **臂墙钟 `页/分` 不可跨臂比较**：它含引擎启动，chrome/lightpanda 臂可有 37–41 s 落在首任务之前。跨引擎只用 `Starts/s` 或 task span，或把启动耗时单列。
> 3. **多 tab 共享 profile ≠ 每页速度不变**：moli 一个进程内 8 tab 并行（墙钟成立）时，每页 `navigate` 是中位 734–865 ms，一页一进程 165 ms、与 Chrome 108–115 ms 持平；差距在引擎进程内并发，不在 CDP 传输（每 tab 独占 socket 仍 799 ms）。
>
> 公平并发重测：见 [nonchromium 下一轮测试计划](../nonchromium-next-round-test-plan-2026-12-25.md) §10.23–10.24；形状取舍与实测表：见 [moli 多 tab 模拟方案](moli-multi-browser-tab-simulation-plan-2026-12-17.md) §18。本文以下方法与脚本用法不变。

- 日期：2026-12-19（2026-12-20 一致性校正）
- 状态：方法论基线 v1.1（2026-12-20 一致性校正；同日补齐 `-ExtraMavenArgs` 与 moli 回归脚本注释）。此前三份文档的「方法」部分由本文取代，其执行记录仍以原文为准：
  - [B4 框架下 moli × Chrome 对照测试计划](moli-vs-chrome-comparison-test-plan-2026-12-11.md)
  - [moli × Chrome 公平性能对比测试计划](moli-vs-chrome-fair-test-plan-2026-12-12.md)
  - [Swarm 吞吐对比测试方案](../swarm-throughput-comparison-plan-2026-12-17.md)
- 能力边界与用例池：[moli 测试适用性矩阵](moli-browser-test-matrix-2026-12-10.md)、[moli 未验证项补充计划](moli-supplementary-test-plan-2026-12-11.md)
- 多 tab / 4×8 形态：[moli 多套浏览器 × 多标签模拟方案](moli-multi-browser-tab-simulation-plan-2026-12-17.md)（§16–§17.8 为当前实现与验证记录）
- 执行资产：`bin/tests/moli/` 下的 6 个脚本、1 个阶段清单与 1 个 CDP 库（`moli-cdp.ps1`，见 §13）

---

## 1. 为什么重新梳理

三份旧文档各回答一个问题，产出的数字却被反复并列引用，看起来互相矛盾：

| 来源 | 表面数字 | 实际测量对象 | 不能用来回答 |
|---|---|---|---|
| 2026-12-11 功能对照 | 70/70 `SAME-PASS`（core 50 + interaction/boundary 20） | 同一断言、同一 fixture 下两引擎是否等价 | 任何性能问题 |
| 2026-12-16 公平档 | `moli/Chrome = 0.389`（63 个单页用例；2026-12-12 同日方向为 53%） | 测试框架内「一个用例从启动到断言完成」的成本，含每个用例的驱动/浏览器生命周期与产品默认等待 | 抓取吞吐、单页真实耗时、引擎页面速度 |
| 2026-12-19 4×8 吞吐 | Chrome 51.1 页/min，moli 58.7 页/min | 同形状下整条产品链路的端到端产量（含调度、取前等待、解析、持久化） | 引擎本身快慢、单页时延 |

这些数字并不冲突，它们位于不同测量层。旧方法的问题不是算错了，而是**没有把层写进结论**，于是任何一层的结果都可能被当成另一层的答案。本文的重构目标只有一条：

> 每个数字都必须携带「测的是哪一层、什么形状、哪一次运行」，并且只在该层内下结论。

---

## 2. 十条规则

| # | 规则 | 反面案例 |
|---|---|---|
| R1 | 一个结论只在其测量层成立；跨层外推一律作废 | 用 `0.389` 推断「moli 抓取吞吐是 Chrome 的 39%」 |
| R2 | 形状必须报三份：**请求形状 / 生效形状 / 实测 in-flight**，缺一不可；生效形状同时注明 profile mode（`swarm create` 默认 SEQUENTIAL，也接受 TEMPORARY） | 2026-12-18 首轮请求 `4×8`、实际 `1×8`，仍被当成 4×8 数据 |
| R3 | 归因到引擎之前，必须剥离产品侧固定成本（RPA 取前等待、`-waitAfterLoad`、自动滚动、后处理） | 用含 4.5–5.0 s 自动等待的端到端耗时比较引擎 |
| R4 | 保留产品默认等待的对比 = 「产品默认行为」对比，必须单独成表，不得与引擎结论混写 | 把 `-scrollCount 1 -waitAfterLoad 2s` 的结果当成引擎单页成本 |
| R5 | 只有**同一次运行内**的比值可比较；跨日、跨版本只比方向，不比绝对秒数 | 12-12 的 53% 与 12-16 的 38.9% 被直接对比 |
| R6 | 冷启动与稳态分离：预热丢弃、双臂交替、≥5 轮、报中位数与 P90、差异稳定需 ≥4/5 轮同侧 | 单次采样得出「moli 快 34%」 |
| R7 | 失败必须分类计数：`0 bytes` 空页、`No driver available`、超时、重试、驱动不健康各自独立 | 把池耗尽与空页合并成「失败」 |
| R8 | 守恒校验：成功 + 失败 + pending = 提交数；落盘文件增量 ≥ 成功页数 | 只看提交页数判断吞吐 |
| R9 | 判定读 Surefire XML / 任务终态 / 任务事件，不读单一 Maven 或 CLI 退出码 | Maven JVM 被杀仍留下 `exitCode=0` |
| R10 | 结论措辞必须绑定层、形状、样本量、运行日期（见 §12.3） | 「moli 比 Chrome 快」这类无层声明 |

---

## 3. 分层模型

| 层 | 回答的问题 | 驱动方式 | 最小样本 | 主指标 | 判定 | 不得外推到 |
|---|---|---|---|---|---|---|
| **L0 功能等价** | 同一断言下两引擎是否等价？不等价归谁？ | Maven / JUnit（`run-channel-comparison.ps1`） | 每 stage 1 轮 | 通过/失败 + 四分类 | `SAME-PASS` / `DIFF-EXPECTED` / `ENGINE-GAP` / `PRODUCT-BUG` | 任何性能结论 |
| **L1 引擎层单页** | 只留页面路径时，两引擎的页面耗时差多少？ | L1a 用例级：`run-fair-comparison.ps1`；L1b 纯引擎：专用微基准（缺口，见 §13.2） | 预热 1 + 5 轮交替 | 单页 P50/P90 比值 | 0.9/1.1 阈值 + ≥4/5 轮同侧 | 吞吐、产品默认体验 |
| **L2 时延分解** | 一页的 N 秒花在哪几段？引擎占多少？ | 单波 32 页 × 3 轮 + 诊断开关 A/B | 每臂每配置 ≥3 轮 | 各阶段占比 | 引擎可归因份额 ≥50% 才下引擎结论 | 不同站点、不同 LoadOptions |
| **L3 端到端吞吐** | 同形状下整站产量差多少？ | `swarm create/submit`（`run-swarm-throughput.ps1`） | 160 页 × 5 波；每臂 ≥1 轮，臂间清理或独立后端 | 页/min、成功率、空页、P50/P90、RSS | 同形状且守恒才可直比；持平带 ±10% | 引擎单页速度 |
| **L4 稳定性长跑** | 小时级是否泄漏、退化、残留？ | 同 L3 连续轮次 | ≥20 轮 × 160 页 | 失败/空页/重试、RSS 平台期、进程归零 | 全零失败 + RSS 无增长 + 进程归零 | 吞吐排名 |
| **L5 真实站点** | 真站上能否稳定拿到内容？ | `probe-moli-tabs.ps1` + 产品链路 | 已验证站 2–4 个 × N=1/2/4/8（探针）+ 4 站 × 32 并发（产品链路） | 内容选择器命中率、空页、超时 | 命中 = N、空页/超时 = 0 | 不用来给性能排名 |

执行顺序固定：**先 L0 证明能用，再 L2 解释时间，再 L1/L3 比较，最后 L4/L5 证稳定**。跳过 L2 直接比 L3，是过去几轮误判的共同原因。

---

## 4. L0 功能等价

### 4.1 目的与范围

只回答「同一份断言、同一份 fixture，两引擎是否给出相同结果」。用例池沿用适用性矩阵的 A/B/C/D 分档，不在此重复设计。

### 4.2 执行

```powershell
pwsh bin/tests/moli/run-channel-comparison.ps1 `
  -Baseline chrome -Candidate moli `
  -Stage smoke,core,interaction,boundary `
  -Repeat 1 -Out target/comparison/<timestamp>
```

- 阶段定义在 [channel-comparison-stages.psd1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/channel-comparison-stages.psd1)：`smoke` / `core` / `interaction` / `swarm` / `boundary` / `fair` / `throughput`。
- 每次 Maven 前清空 `target/surefire-reports`；判定读 XML 的 `failures/errors`，无报告即失败。
- 基线失败立即中止并保留现场；候选失败只记录，不中止。
- 默认排除 `ManualOnly,RequiresAI`；默认 `-Dcritical.memory.threshold.MiB=600`，避免 15 模块 reactor 把测试 JVM 推到驱动池拒绝服务的门槛。

### 4.3 四分类（含最严重的一类）

| 判定 | 含义 | 关闭条件 |
|---|---|---|
| `SAME-PASS` | 两侧断言都通过且语义等价 | 用例入库 |
| `DIFF-EXPECTED` | 差异由已声明能力边界导致（并发、headed、扩展、资源默认关闭等） | 文档写明 + CLI 显式降级或提示 + 断言改为验证边界 |
| `ENGINE-GAP` | moli 不提供该能力，且当前是静默成功/静默无效果 | compat 层或命令层改为显式非零退出 + 可操作消息 |
| `PRODUCT-BUG` | Chrome 对照同样失败，或 Chrome 失败而 moli 通过 | 与引擎无关地修复 + 单测/E2E |

`SILENT-NOOP`（命令成功但页面无效果）比 `ENGINE-GAP` 更危险，必须升级为显式失败后才能关闭。

### 4.4 归因链

任何 `DIFF-EXPECTED` / `ENGINE-GAP` 必须落到以下链路的某一节点，否则视为未完成归因：

```
命令 → MCP 工具 → WebDriver 方法 → CDP domain.method → 引擎实现/能力声明
```

可引用的能力声明源：`MoliBinaryResolver`（启动参数、并发声明）、`MoliCdpEventPatch`（事件字段补全）、`MoliCdpCommandPatch`（realm 守卫）、`MoliChromeService` / `SingleSocketChromeService`（tab 关闭与单 socket 传输）。

### 4.5 通过标准

计划内每条用例都有四分类之一并附 XML 证据路径；所有 `ENGINE-GAP` 有显式失败语义；无 `SILENT-NOOP`。

---

## 5. L1 引擎层单页

### 5.1 目的

L1b（纯引擎层）把「浏览器页面路径」从产品流水线中剥离，只比较：打开同一页面 → 导航完成 → 内容可见/提取完成。L1a（用例级）做不到这一点，它保留每个用例的驱动/浏览器生命周期与产品默认等待，只能回答「测试框架内的单页用例成本」。

### 5.2 控制变量

下表是 L1b 的控制变量；L1a 只做预热、交替与多轮，不关闭任何产品默认行为。

| 变量 | 处理 |
|---|---|
| 产品默认取前等待 | 关闭：`-Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true` |
| 自动滚动与固定等待 | 不传 `-scrollCount` / `-waitAfterLoad`（或显式 `0`） |
| 后处理（解析/持久化/DOM 特征/X-SQL） | 若要纯页面路径则 `-Dbrowser4.diag.skipPostFetch=true`；要「页面 + 提取」则保留并在报告中注明 |
| fixture | 同一 MockSite 页面、同一 URL、同一内容选择器 |
| 显示模式 | 两臂统一 headless；headed 只进 L5 反检测旁证 |
| 并发 | 单页或单会话；moli 与 Chrome 都按 1 页在飞 |
| profile mode | 两臂与各轮统一并记录（`swarm create` 仅接受 SEQUENTIAL/TEMPORARY，默认 SEQUENTIAL）；不同 profile mode 的轮次不混比 |

诊断开关由 [B4Diagnosis.kt](file:///D:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-common/src/main/kotlin/ai/platon/browser4/common/B4Diagnosis.kt) 统一定义，必须主开关 + 子开关同时为 `true` 才生效，单独设置任一子开关不影响生产行为。

L1b 通过 `-ExtraMavenArgs` 把诊断属性透传给 `run-fair-comparison.ps1`（数组或逗号分隔均可）：

```powershell
pwsh bin/tests/moli/run-fair-comparison.ps1 -Stage fair -Rounds 5 `
  -ExtraMavenArgs '-Dbrowser4.diagnosis=true,-Dbrowser4.diag.skipRpaWait=true'
```

### 5.3 采样

预热 1 轮丢弃；正式 5 轮；两臂交替执行；每轮独立 Maven 进程 / 独立后端 / 独立浏览器进程；主指标为用例级 `testcase time` 的中位数与 P90；同时记录 CPU、内存、电源计划、两引擎版本、bundle commit。

### 5.4 判定

- `ratio = moli / chrome`：`<0.90` moli 更快，`>1.10` Chrome 更快，区间内持平。
- 稳定：5 轮中 ≥4 轮同侧；否则只写「方向一致但波动」。
- 任一轮基线失败即整轮作废，不做事后剔除。

### 5.5 现状与缺口

| 项 | 状态 |
|---|---|
| 「用例级单页成本」 | 已有 `run-fair-comparison.ps1`（`fair` stage，63 用例，2026-12-16 结果 0.389）。它包含每个用例的驱动/浏览器生命周期与产品默认等待，**属于 L1a，不是纯引擎层** |
| 纯引擎层（L1b） | **缺口**：缺 Chrome 侧的裸 CDP 同构探针；`run-fair-comparison.ps1` 已支持 `-ExtraMavenArgs` 注入 `-Dbrowser4.*` 诊断属性（2026-12-20）。补齐方式见 §13.2 |
| 可用的方向性证据 | 2026-12-19 反证实验：关闭自动等待后，moli/Chrome 单页 fetch P50 比值从 0.925 变为 0.765；这只说明「引擎差异被等待掩盖」，不构成产品结论 |

### 5.6 结论边界

L1a 的数字只能写成「测试框架内单页用例成本（含产品默认等待）」；L1b 的数字只能写成「在关闭产品默认等待的单页路径上」。两者都不得写成「moli 快 X%」或换算成吞吐。

---

## 6. L2 时延分解

### 6.1 时间模型

单页端到端耗时拆成九段，逐段可观测、可归因：

```
T_total = T_queue + T_preFetch + T_poolWait + T_targetCreate
        + T_navigate + T_contentReady + T_fixedWait
        + T_postProcess + T_persist
```

| 段 | 含义 | 采集手段 | 典型值（MockSite，4×8） |
|---|---|---|---|
| `T_queue` | 提交 → 任务开始 | 任务事件 `created/queued/start`；`throughput.json` 的 `queuedP50Ms` | 0.5 s 量级（517 / 522 ms） |
| `T_preFetch` | 导航前的人性化等待 | 任务事件时间差 + 诊断 A/B（无前序页面的随机等待分支**没有日志**，不能只靠 grep） | **主导项**，见 §6.2 |
| `T_poolWait` | 等驱动/池槽位 | `No driver available`、`Channel fetch finished \| waited=…ms` | 池容量足够时接近 0 |
| `T_targetCreate` | 新建 tab / `Target.createTarget` + attach | 后端日志 / 探针 | moli 真站 9.4–10.2 ms，attach 2.5–5.5 ms |
| `T_navigate` | `goto` 到导航完成 | 任务事件 + CDP 事件 | 站点相关 |
| `T_contentReady` | 到内容选择器可见 | 探针 `secondsToSelector` | 站点相关 |
| `T_fixedWait` | `-waitAfterLoad` + 自动滚动 | LoadOptions + 日志 | 约 4.5–5.0 s（`-scrollCount 1 -waitAfterLoad 2s`） |
| `T_postProcess` | 解析、DOM 特征、X-SQL | 诊断 A/B | 5–10 ms/页（<0.1%） |
| `T_persist` | WebPage 落库 + HTML 落盘 | 数据目录增量 / 日志 | 毫秒级 |

### 6.2 已测基线（2026-12-19 诊断实验）

> 该轮使用临时打点与诊断开关，实验后运行参数已复原；产物在 `target/`，不保证长期保留。

| 观测 | 值 |
|---|---|
| fetch 阶段总耗时 | 14–17 s/页 |
| 其中真正的页面内抓取 | 2.6–3.5 s/页 |
| 取前延迟 | **11–13 s/页**，主因 `waitForPreviousPage`：无前序页面时 `randomDelay(1000, 10000)`，有前序未就绪时按 1 s 轮询最多 180 次（[BrowseRPA.kt](file:///D:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-skeleton/src/main/kotlin/ai/platon/pulsar/browser/rpa/BrowseRPA.kt#L47-L70)） |
| 自动等待固定成本 | 约 4.5–5.0 s/页（`-scrollCount 1 -waitAfterLoad 2s`） |
| 关闭后处理 | 每页仅减少 5–10 ms，占比 <0.1%，**不是瓶颈** |
| 跳过 RPA 取前等待 | moli 单波 32 页从 33.6 s 降至 8.0 s（约 240 页/min 的链路上限） |
| 关闭自动等待后的引擎比 | moli/Chrome 单页 fetch P50 从 0.925 → 0.765 |

### 6.3 归因规则

1. 先出**阶段占比表**，再谈引擎。任何阶段的合计占比 >50% 且两臂共有，结论必须写成「差异主要由产品流水线/等待构成，本层不归因引擎」。
2. 只有 `T_navigate` + `T_contentReady` + `T_targetCreate` 属于可归因引擎的区间；`T_preFetch` / `T_fixedWait` / `T_postProcess` 属于产品策略。
3. 同一实验内只改一个变量（A/B）：baseline / skipRpaWait / noAutoWait / skipPostFetch，四组各自 ≥3 轮，交替执行。
4. `T_preFetch` 的两条分支要在报告中区分：无前序页面（随机 1–10 s）与前序未就绪（1 s 轮询）。前者是「新标签页必付成本」，后者是「等待上一页」，混在一起会误判。

### 6.4 诊断模式规范

- 诊断属性只允许出现在 benchmark / 诊断进程；不得进入发布配置、CI 门禁与用户文档。
- 每组实验必须同时记录「诊断模式 + 实际生效开关」，报告标题带 `[diagnostic]`。
- 诊断结果只能用于定位与解释，不能作为产品性能数字对外引用。

---

## 7. L3 端到端吞吐

### 7.1 前提

两臂必须**同形状**才允许直接比较：

```
swarm create --channel <chrome|moli> --max-browser-contexts 4 --max-open-tabs 8 --profile-mode SEQUENTIAL
每波 swarm submit --seed-file <32 条不同 URL> --load-options '-scrollCount 1 -waitAfterLoad 2s' --wait
```

moli 自 [多套浏览器 × 多标签模拟方案](moli-multi-browser-tab-simulation-plan-2026-12-17.md) §16 起不再声明任何并发上限（`maxConcurrentPages` 与 `maxConcurrentPagesPerContext` 均为 `null`），产品层不再钳制到 1 页；但**旧数据（2026-12-18 及以前）是 1×1 或 1×8**，不得与 4×8 数据并列。

`swarm create` 的 profile mode 默认 SEQUENTIAL（也接受 TEMPORARY）；§7.6 基线用的是 SEQUENTIAL，报告必须注明，不同 profile mode 的数字不并列。

### 7.2 形状三件套（必须全部记录）

| 观测 | 期望 | 采集 |
|---|---|---|
| 请求形状 | `contexts=4, max-tabs=8` | `swarm create` 回显 |
| 生效形状 | 无 clamp / 无 `Effective concurrency` 说明 | `swarm create` 回显 + 会话上报字段 |
| 实测 in-flight | 每波峰值 27–31（不是提交数；历史轮次曾见 26） | 任务起止区间回放，或每 2 s 采样各进程 page target 数，二选一并写进报告 |

同时核对：作用域日志 `browser.profile.mode=SEQUENTIAL`（或 TEMPORARY，两臂一致）、moli 进程数与独立 `--profile-dir`（4 个进程、目录互不相同）、后端日志 `allowed: 4`、`swarm close` 后进程归零。

### 7.3 预热与种子

- 两臂都先做站点预热：MockSite 取 sitemap 顺序访问 3 页 + 并发 4 页 ramp；真站按站点的稳定流程预热。ramp 失败即中止，不硬刷。
- 160 条种子必须是 160 个不同 URL；每波追加一次性查询参数或使用不同商品 ID，避免缓存命中造成假快。
- 数据目录先清空或记录前后文件数；`storeContent` 默认落盘，用增量核对页数。

### 7.4 指标定义

| 指标 | 口径 |
|---|---|
| 墙钟 | 第一波提交 → 最后一批完成；**首波单列**，不并入结论 |
| 吞吐 | 成功页数 / 墙钟（页/秒、页/min） |
| 成功率 | 成功 / 提交；失败按超时、非 200、空内容、反爬拦截、驱动不可用分类 |
| 单页耗时 | 任务 `duration` 的 P50/P90（不含排队时间）；`queuedP50` 单列 |
| 空页 | `pageContentBytes = 0`，与「内容为 interstitial」分开 |
| 池耗尽 | `No driver available` 计数，单独列，不与空页合并 |
| 资源 | 每臂 RSS 峰值/均值、进程数峰值；Chrome 只统计自动化进程（命令行匹配 `.browser4|PULSAR`），moli 统计 `moli.exe`；moli 还要记录 context 数与 launch 次数 |

### 7.5 判定

1. 形状不一致 → 只允许「按 in-flight 归一化」的观察，不给吞吐胜负。
2. 形状一致 → 直接比页/min；差异在 ±10% 内记为持平。
3. 任何一臂出现 `0 bytes` 或 `No driver available` ≠ 0，先归因环境/池，再谈快慢。
4. 首波包含上下文/进程冷启动（实测 Chrome 首波 52.3 s vs 稳态 28–32 s），总墙钟至少同时给出「含首波」与「稳态 4 波」两个口径。
5. 守恒不成立（成功 + 失败 + pending ≠ 提交数）时结果无效。

### 7.6 当前基线（2026-12-19，MockSite，4×8，160 页 × 5 波）

| 项 | Chrome | moli |
|---|---|---|
| 完成 / 失败 / pending | 160 / 0 / 0 | 160 / 0 / 0 |
| 墙钟 | 188.0 s | 163.6 s |
| 吞吐 | 51.1 页/min | 58.7 页/min |
| 每波墙钟 | 52.3 / 28.1 / 29.7 / 32.2 / 30.0 s | 31.9 / 27.7 / 30.2 / 28.0 / 30.2 s |
| 每波峰值 in-flight | 31 / 29 / 27 / 30 / 31 | 29 / 28 / 28 / 29 / 31 |
| 单页 P50 / P90 | 18.7 / 29.3 s | 17.9 / 22.3 s |
| `queuedP50` | 517 ms | 522 ms |
| `0 bytes` / `No driver available` | 0 / 0 | 0 / 0 |
| RSS 峰值 | 15330 MiB | 697 MiB |
| 进程数峰值 | 226 | 4 |

引用时必须同时写：**同一运行、4×8、MockSite、160 页、含首波**。稳态波次两臂都在 28–32 s，单看总墙钟的 24 s 差异主要来自 Chrome 首波冷启动。RSS 口径：Chrome 仅统计自动化进程（不含宿主个人 Chrome），moli 为 4 个 `moli.exe` 之和。

### 7.7 已知假象

- 跨波聚合 in-flight 会高估（曾出现 46/40 的重叠假象）；只取每波峰值。
- 同主机 HTTP 连接池默认 6 条/主机，两引擎都受约束；32 in-flight 是**页面级**并发，不是 32 条同时 HTTP 流。
- 首波冷启动、臂间未清理的残留浏览器、URL 重复导致的缓存命中，都会制造假差异。

---

## 8. L4 稳定性与资源

### 8.1 设计

- 同 L3 的 4×8 形状，连续 ≥20 轮 × 160 页，每轮可新建会话（验证池创建/释放平衡）。
- MockSite 与真站分开跑；真站轮次沿用 L5 的站点清单。
- 每轮记录：成功/失败/pending、空页、重试、`No driver available`、驱动不健康、RSS、进程数、池创建/关闭次数、残留进程。

### 8.2 通过标准

| 项 | 标准 |
|---|---|
| 失败 / 空页 / 超时 | 0 |
| 重试与错误信号 | `Illegal web driver`、`Send pending`、`is unhealthy`、`Critical memory`、`No driver available`、`hung swarm task` 均为 0 |
| 内存 | RSS 进入平台期后无单调增长（参考：MockSite 小时级 23 轮 3680 页，峰值 729 MiB，每 10 分钟 714–729 MiB） |
| 进程 | 每轮 `swarm close` 后浏览器进程归零；下一轮可重新拉起 |
| 守恒与落盘 | 每轮成功 + 失败 + pending = 提交数；HTML 文件数 = 成功页数 |

### 8.3 已归档基线

- MockSite 小时级：23 轮 × 160 页 = 3680 页，62.3 分钟，全 200，0 失败/空页/错误信号，RSS 无增长。
- 真站 5 轮：4 站混合（Quotes 静态/JS、Books、ScrapeMe 商品），160 页全部 200，内容选择器命中 160/160，RSS 960–976 MiB 无增长，每轮残留进程 0。
- 数字与证据路径见 [moli-multi-browser-tab-baselines-2026-12-19.json](moli-multi-browser-tab-baselines-2026-12-19.json)。

---

## 9. L5 真实站点抽样

### 9.1 站点选择

从 [test-scraping-sites.md](../../test-scraping-sites.md) 选已验证站点，按能力等级匹配：

| 等级 | 用途 | 示例 |
|---|---|---|
| L1 静态 HTML | 基础导航与提取 | Books to Scrape |
| L2 列表 + 详情 | 电商详情、分页 | ScrapeMe Live 商品页 |
| L3 JS 渲染 | 水合、懒加载 | Quotes to Scrape `/js/`、`/js-delayed/` |
| 第三梯队 | 反爬/登录，只作观察 | Amazon |

### 9.2 探针设计

```powershell
pwsh bin/tests/moli/probe-moli-tabs.ps1 `
  -Url '<站点 URL>' -Targets 1,2,4,8 -ContentSelector '<内容选择器>' `
  -Out target/probe/moli-tabs/<site>-<date>
```

- 每档新建 N 个 target，并发 `Page.navigate`；档间 URL 追加唯一 query 防缓存。
- 判据是**内容选择器命中数**（如 `.quote` 应命中 10、`.product_title` 命中 1），不是 `body` 非空。
- 记录每 target 的 title、bodyLength、selector matches、p50/p90、进程 RSS。

### 9.3 反爬页面判定

Amazon 反爬 interstitial（`document.title=Amazon.com`、正文约 142 字符、HTML 约 3.5 KB）既不是有效商品页，也不是 `0 bytes` 空页：必须单独归类为「反爬拦截」，既不计入通过，也不计入空页失败。要复核 #664 的原始空页，需在带会话/代理/反爬处理的环境另行验证。

### 9.4 通过标准

1→2→4→8 每档内容选择器命中 = N，空页率 0、超时率 0；或给出事先约定的可接受阈值并留档。采集类重负载任务固定 headless，并使用一次性 profile（`swarm create` 仅接受 SEQUENTIAL/TEMPORARY；基线用 SEQUENTIAL，须在报告中注明），不使用持有账号登录态的浏览器实例。

---

## 10. 环境与运行纪律

### 10.1 前置检查

| 项 | 要求 |
|---|---|
| 代码与产物 | 同一 commit、同一 runtime bundle、同一 JDK、同一 Chrome/moli 版本 |
| 残留进程 | 清理命令行含 `.browser4|PULSAR` 的 Chrome 与残留 moli；运行前记录数量，结束后核对归零 |
| 后端 | 使用隔离端口与隔离数据目录，不占用开发后端 18182；记录端口与数据目录。避开 Windows 保留段 8265–8364（曾覆盖 dev 后端默认 8282–8313），推荐 18282/19282；绑定失败时用 `netsh interface ipv4 show excludedportrange protocol=tcp` 复核 |
| moli 私网 | 以服务端 `-Dmoli.block-private-networks=false` 为准（配置链已在[方案 §16.4](moli-multi-browser-tab-simulation-plan-2026-12-17.md) 修复），进程环境 `MOLI_BLOCK_PRIVATE_NETWORKS=false` 作双保险；启动后确认命令行不含 `--block-private-networks` |
| 内存门槛 | Maven 测试默认 `-Dcritical.memory.threshold.MiB=600` |
| 电源/负载 | 接通电源、固定电源计划、同一时段不跑其他构建/浏览器任务 |
| MockSite | 固定端口（默认 18080），端口探测用 127.0.0.1 |

### 10.2 记录字段

CPU 型号/逻辑核数、总内存/空闲内存、电源计划、OS 版本、Chrome 版本、moli 版本、JDK 版本、commit、bundle 构建时间、后端端口、数据目录、MockSite 端口、两臂并发形状与 profile mode、开始/结束时间。

### 10.3 清理

每臂结束后 `swarm close`，核对浏览器进程与 profile 锁释放；测试结束停止后端。外部杀掉浏览器后，同参数重建会话会检测死池并释放重建（[方案 §17.8.11](moli-multi-browser-tab-simulation-plan-2026-12-17.md)）；若仍出现 `JavaScript is not injected` 一类假失败，说明重建未生效，应重启后端而不是继续跑。

---

## 11. 观测与判读

### 11.1 数据源优先级

1. Surefire XML 的 `testcase time` / `failure` / `error` / `skipped`（L0/L1）。
2. 后端任务事件（created/queued/start/finish）与 `throughput.json` 字段（L2/L3/L4）。
3. 后端日志信号：`No driver available`、`0 bytes`、`Page fetch is being retried`、`Illegal web driver`、`Send pending`、`is unhealthy`、`Critical memory`、`hung swarm task`。
4. 进程与 profile 目录、page target 采样（形状与 in-flight）。
5. Maven / CLI 退出码只作参考，不作判定。

### 11.2 禁止的判读

- 只看提交页数或退出码。
- 把 `body` 非空当有效页面。
- 把请求形状当生效形状。
- 把跨波重叠的 in-flight 当并发。
- 把含首波的总墙钟当稳态吞吐。
- 把 `0.389`（用例层）与页/min（吞吐层）互相换算。
- 把跨日、跨版本的绝对秒数直接对比。
- 把诊断模式（skipRpaWait / skipPostFetch）的结果当产品性能。

### 11.3 异常处理

- 基线失败：立即中止、保留现场、不自动重试，避免在异常机器状态下刷数据。
- 候选失败：记录并继续；该用例标记异常，不参与快慢统计。
- 单轮明显偏离（>2 倍）：报告中标注该轮可疑，但不事后剔除（剔除规则必须事先固定）。
- 环境导致的重试：单独归因，不计入引擎质量。

---

## 12. 结果记录规范

### 12.1 JSON 字段

沿用 [baselines JSON](moli-multi-browser-tab-baselines-2026-12-19.json) 的结构，至少包含：

```
schema, recorded, environment{os, moli, chrome, jdk, backendPort, mockSitePort, topology}
<case>{
  site, pages, concurrency, waves, loadOptions,
  shape{requested, effective, profileMode, measuredInFlightPeak},
  <arm>{wallClockSeconds, completed, failed, pending, pagesPerMinute,
        waveWallSeconds[], wavePeakInFlight[],
        durationP50Ms, durationP90Ms, queuedP50Ms,
        zeroByteSuccess, emptyZeroByteFailed, noDriverAvailable,
        minSuccessBytes, rssPeakMiB, processCountPeak, logSignalsZero[]},
  notes
}
```

### 12.2 Markdown 模板

```text
Run: <id>   Layer: <L0/L1/L2/L3/L4/L5>
Environment: <CPU>, <RAM>, <power plan>, Chrome <ver>, moli <ver>, commit <sha>
Shape: requested <4x8> | effective <4x8> | profile <SEQUENTIAL> | measured peak in-flight <31>
Site: <MockSite 18080 | real sites>
Sample: <pages/waves/rounds>   LoadOptions: <...>

Result: completed X / failed Y / pending Z; pages/min A; p50 B; p90 C
Empty 0-bytes: N   No driver available: N   Retries: N
RSS peak: R MiB   Processes: P   Leftover after close: 0

Verdict: <本层结论，一句话>
Attribution: <引擎 / 产品流水线 / 环境 / 未归因>
Boundary: <本结论不覆盖什么>
Evidence: <XML / throughput.json / 日志路径>
```

### 12.3 结论措辞

允许：

- 「L1b（诊断实验，尚非可复跑脚本）：在关闭产品默认等待的单页路径上，moli 的 P50 是 Chrome 的 0.77 倍（2026-12-19，同一运行）。」
- 「L2：单页 14–17 s 中 11–13 s 为取前等待，页面内路径 2.6–3.5 s；本层差异主要由产品等待构成，不归因引擎。」
- 「L3：4×8 同形状、MockSite、160 页下，两臂均 160/160、0 空页；moli 58.7 页/min、Chrome 51.1 页/min（同一运行，含首波）。」

禁止：

- 「moli 比 Chrome 快 61%」——无层、跨样本。
- 「moli 吞吐更高」——无站点、形状、样本。
- 「moli 支持 4×8」——没有请求/生效/in-flight 三件套证据。
- 「moli 在 Amazon 空页」——实际是反爬 interstitial。
- 把诊断模式数字写进产品性能结论。

---

## 13. 资产映射与缺口

### 13.1 现有脚本

| 资产 | 层 | 说明 |
|---|---|---|
| [run-channel-comparison.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/run-channel-comparison.ps1) + [stages.psd1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/channel-comparison-stages.psd1) | L0 | 双通道跑同一 Maven 阶段，输出 `comparison.json/md` |
| [summarize-channel-comparison.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/summarize-channel-comparison.ps1) | L0 | 按 `classname#name` 对齐两侧 XML，生成差异表 |
| [run-fair-comparison.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/run-fair-comparison.ps1) | L1a（用例级） | 预热 + 交替 + 5 轮 + 中位数/P90；含产品默认等待与用例生命周期 |
| [run-swarm-throughput.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/run-swarm-throughput.ps1) | L3（单波 32 页也作 L2/L4 的采样载体） | 双通道同形状 `swarm create/submit`，输出 `throughput.json/md`、每波种子、worker 日志 |
| [probe-moli-tabs.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/probe-moli-tabs.ps1) | L5（及 L1b 的 moli 腿） | 裸 CDP 并发 N 个 target，支持 `-ContentSelector` |
| [moli-cdp.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/moli-cdp.ps1) | L3/L5 辅助 | 裸 CDP 辅助库（空闲端口、就绪等待、`Invoke-Cdp`、socket 打开、进程树 RSS），被 `run-swarm-throughput.ps1` dot-source |
| [run-moli-regression.ps1](file:///D:/workspace/Browser4/Browser4-4.17/bin/tests/moli/run-moli-regression.ps1) | L0 最小回归 | 4 个测试类；注释已同步为「moli 1.1.32 不声明并发上限、4×8 已验证」（2026-12-20） |

### 13.2 缺口

| # | 缺口 | 影响 | 建议 |
|---|---|---|---|
| 1 | **已解决（2026-12-20）**：`run-fair-comparison.ps1` 支持 `-ExtraMavenArgs` 透传 | 可跑纯引擎层（skipRpaWait / skipPostFetch） | — |
| 2 | 没有 Chrome 腿的裸 CDP 同构探针 | L1b 只能单看 moli | 复用 `probe-moli-tabs.ps1` 的 CDP 逻辑，把端点换成 Chrome，输出同一 schema |
| 3 | L2 阶段时间未结构化输出 | 分解依赖临时打点，不可复跑 | 在任务事件中加入 `preFetchMs` / `poolWaitMs` / `targetCreateMs` / `navigateMs` / `contentReadyMs` / `postProcessMs`，或固定日志格式 |
| 4 | **已解决（2026-12-20）**：`run-moli-regression.ps1` 注释已更新 | 不再误导读者为单页引擎 | — |
| 5 | 基线 JSON 无阶段分解字段 | L2 结果无法归档 | 在 schema 增加 `phaseBreakdown` |

---

## 14. 触发矩阵

| 变更 | 必跑层 | 频率 |
|---|---|---|
| `browser4-core` / `browser4-protocol` / 并发或池逻辑 | L0 全 stage + L2 + L3（160×5）+ 如发布则 L4 | 每次合并 |
| moli 插件 / `compat.patch` / resolver / 单 socket 传输 | L0 `smoke,core,interaction` + L5（1→2→4→8）+ L3 单波冒烟；L1b 缺口补齐前用 §6.2 诊断实验代替 | 每次改动 |
| 版本升级（Chrome / moli / JDK） | L2 + L3 + L5，重采样基线 | 每次升级 |
| 测试脚本或阶段清单 | `-DryRun` + 两臂各 1 波 | 每次改动 |
| 发布前 | L0 + L3（160×5）+ L4（小时级）+ L5 | 每个版本 |
| 每周 | `run-moli-regression.ps1` 最小回归 | CI 周任务 |

L0 不进 PR 门禁的既有结论不变：`E2ETest` / `RequiresBrowser` 默认被 PR 门禁排除；moli 二进制回归不进入 PR 门禁。

---

## 15. 旧结论重读

| 旧结论 | 所属层 | 正确引用方式 | 禁止引用方式 |
|---|---|---|---|
| 70/70 `SAME-PASS`（2026-12-11，core 50 + interaction/boundary 20；另 smoke 5） | L0 | 「功能断言等价，未覆盖性能」 | 「moli 和 Chrome 一样快」 |
| `moli/Chrome = 0.389`（2026-12-16） | L1a 用例级 | 「测试框架内单页用例耗时的中位数比值」 | 「抓取吞吐是 39%」「引擎快 2.6 倍」 |
| `moli/Chrome = 53%`（2026-12-12） | L1a 用例级 | 只作同日方向参考 | 与 12-16 的 38.9% 直接比较 |
| 12-19 4×8：Chrome 51.1 / moli 58.7 页/min | L3 | 必须带 MockSite、160 页、含首波、同一次运行 | 「moli 吞吐高 15%」（未给形状/样本） |
| 关闭自动等待后 0.925 → 0.765 | L1b 方向性证据 | 「等待掩盖了引擎差异」 | 「moli 快 23.5%」作为产品结论 |
| 取前延迟 11–13 s | L2 | 「产品等待主导，引擎页面路径 2.6–3.5 s」 | 「moli 单页慢 13 s」 |
| Amazon interstitial | L5 | 「反爬拦截，非有效样本」 | 「moli 在 Amazon 空页」 |

---

## 16. 准出检查单

- [ ] 每个结论都标注了层、形状、样本量、运行日期、证据路径。
- [ ] L0 每条用例有四分类之一，无 `SILENT-NOOP`。
- [ ] L1 有预热丢弃、交替、≥5 轮、中位数/P90、≥4/5 同侧判据；注明是否关闭产品等待。
- [ ] L2 有阶段占比表，引擎归因份额不足 50% 时未下引擎结论。
- [ ] L3 有请求/生效/实测 in-flight 三件套（含 profile mode）；首波单列；守恒成立；空页与池耗尽分开。
- [ ] L4 达到失败/空页/重试全零、RSS 平台期、进程归零。
- [ ] L5 用内容选择器判据，反爬页面单独归类。
- [ ] 环境字段完整，残留进程与后端已清理。
- [ ] 基线数据写入 JSON 并归档；结论措辞符合 §12.3。
