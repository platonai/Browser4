# moli 与 Chrome 吞吐/内存对比结论（2026-12-23）

测试对象：moli 1.1.32、Chrome（Browser4 自动化实例）、Browser4 4.17.9-SNAPSHOT，
MockSite（`localhost:18080`），后端 `browser.channel=moli`。

> **2026-12-27 更新（必读）**：公平并发重测结果见
> [nonchromium-next-round-test-plan-2026-12-25.md](nonchromium-next-round-test-plan-2026-12-25.md) §10.23–10.24
> （commit `59fddce921`，2026-12-27，Browser4 4.17.10-SNAPSHOT；**B 档**等待参数
> `-scrollCount 0 -requireNotBlank` + `-Dbrowser4.diag.skipRpaWait=true`，与本文 A 档
> `-scrollCount 1 -waitAfterLoad 2s` 不同口径）。重测在 `b262a84c3a` 修复提交节拍后采集，
> 同形状在飞稳定 32/32：
>
> - moli 4×8（共享单 socket）：`navigate` 每页 734–865 ms、整页 5.2–5.8 s、起跑 5.52–6.15 页/s；chrome 4×8：108–115 ms、3.8–4.0 s、8.0–8.4 Starts/s；
> - moli 一页一进程（32×1）：165 ms、3.9 s、8.0 页/s，与 Chrome 持平（2.3 GB / 32 进程）；
> - 差距在**引擎的进程内页面并发**，不是单 socket（每 tab 独占 socket 后 `navigate` 仍 799 ms，起跑 6.40 Starts/s、整页 4,958 ms）。
>
> 旧数据口径：2026-12-23 的 A 档运行确实在 `swarm submit` 提交节拍缺陷存在期间采集
> （每 URL 一次跨进程锁 + 整表读改写，264–327 ms/URL），但当时单页耗时约 27 s，
> `3.07 URL/s × 27 s ≈ 83 > 32 槽位`，槽位仍被填满——本文记录的**在飞峰值 32/32**与跨度算术
> （`160 页 × 27.5 s ÷ 32 ≈ 138 s ≈ 144 s`）一致；该缺陷只在 2026-12-27 的 B 档 `disc-*` 运行
> （单页 3.8 s，`3.07 × 3.8 ≈ 12`）把并发压到 ~10–12，不适用于本文数据。
> 旧结论「moli 略快 10–13%」只在 A 档产品默认配置（产品等待占 ~90%，见 §10.21）下成立，不能外推为
> B 档公平并发下的对比；跨引擎请用 `Starts/s` 或任务跨度，不要用含臂启动的 `页/分`（墙钟）。

## 结论摘要

> 以下结论取自**公平并发重测**（`b262a84c3a` 修复后，同形状在飞稳定 32/32；B 档等待参数，见 §10.24）的口径。
> 下方「采样明细」「内存」两节保留当时的原始记录，标题已标注为旧口径，只作追溯。

1. **公平并发下 moli 4×8 慢于 Chrome，差距在引擎进程内页面并发。** moli 4 contexts × 8 tabs：
   `navigate` 中位 734–865 ms、单页 5,195–5,761 ms、起跑 `Starts/s` 5.52–6.15（RSS 0.85 GB / 4 进程）；
   同形状 Chrome：108–115 ms、3,793–3,995 ms、`Starts/s` 8.0–8.4（RSS 17 GB / 250 进程）。
2. **一页一进程可对齐起跑速率。** moli 32×1：`navigate` 165 ms、单页 3,922 ms、`Starts/s` 8.0，
   与 Chrome 同档；代价是 RSS 2.3 GB / 32 进程。
3. **差距不是 CDP 传输。** 让每 tab 独占一条 socket（A/B，开关已移除）后：`navigate` 799 ms、
   单页 4,958 ms、`Starts/s` 6.4、RSS 0.93 GB / 4，与共享浏览器级 socket 同档。
4. **公平并发排名（`Starts/s`，同场三臂 + lightpanda 参考）**：lightpanda 10.0（另脚本，参考）
   > Chrome 8.0–8.4 > moli 32×1 8.0 > moli 4×8 5.52–6.15。
   跨引擎不要用含引擎启动的页/分，用 `Starts/s` 或 task span。
5. **内存差仍在 20 倍量级。** Chrome ≈17 GB / 250 进程，moli 0.85 GB / 4 进程（一页一进程时 2.3 GB / 32）。
6. **旧口径的「moli 稳定快 10–13%」不再作为结论。** 它只描述 A 档产品默认配置（`-scrollCount 1 -waitAfterLoad 2s`）：
   该口径下约 90% 的每页耗时是产品等待（`preFetch` + `fixedWait`，D 档 §10.21），可归因引擎段 moli 1.42 s ≈ Chrome 1.43 s；
   在 B 档公平并发下 moli 4×8 反而慢于 Chrome（见第 1 条），故不能外推为引擎对比。
   注意：该批数据在飞实测 32/32（不是被提交节拍压到 ~10–12）；撤回的原因是口径（A 档产品等待 + B 档并发形态），不是并发未达到。

## 这个结论测到了什么、没测到什么

> 本节分析的是 2026-12-23 的 A 档旧数据（在飞峰值 32/32），其「26%」估算已被 2026-12-27 D 档（§10.21、§11.1）
> 实测取代：A 档单页 17.5–17.9 s 中 `preFetch` 67–70% + `fixedWait` 21–23% ≈ 90% 为产品等待，
> 可归因引擎段 moli 1.42 s (8.0%) / Chrome 1.43 s (8.1%)。下表只作历史记录，不可与公平重测数字混用。

ABBA 两轮的任务跨度为 chrome 144–148 s、moli 129–130 s，折算 **每页每槽位 ≈26–29 s**。其中：

| 组成 | 每页耗时 | 依据 |
|---|---|---|
| `-waitAfterLoad 2s` | 2.0 s（固定） | LoadOptions，产品参数 |
| fetch 前随机等待 | 1–10 s，均值 ≈5.5 s | `DefaultBrowseEventHandlers.onWillFetch` |
| 其余（Browser4 流水线 + 引擎） | ≈18–21 s | 26–29 s 减去上述两项 |
| 引擎本身（参考上界） | 0.3–2 s | `probe-moli-tabs.ps1`：moli 裸 CDP 8 页 2.4 s |

上述估算把「跨度 ÷ 槽位」的 26–29 s 当作单页耗时；2026-12-27 D 档实测 A 档单页为 17.5–17.9 s，
其中产品等待（`preFetch` 67–70% + `fixedWait` 21–23%）≈90%，可归因引擎段 moli≈1.42 s (8.0%)、
Chrome≈1.43 s (8.1%)（§10.21、§11.1）。因此本文原来「约 26% 是显式等待、引擎占比不足 8%」以及
「若两引擎相差 6 倍（0.3 s vs 2 s）端到端只差 6–7%」的推算已被实测取代：两引擎可归因引擎段几乎相同，
这个实验的分辨率只够回答「产品默认配置下用户感知到的差异」，不足以给引擎排名。

要测引擎差距，需要 B 档（`-Dbrowser4.diag.skipRpaWait=true`、`-LoadOptions '-scrollCount 0
-requireNotBlank'`）或 C 档（绕过产品链路），并同时采集整机 CPU 以排除共享瓶颈。
（2026-12-27 已补 B 档公平并发与 D 档阶段打点，见 §10.21、§10.24。）

## 未能排除的 Browser4 侧因素

> 以下为 2026-12-23 这批运行的局限；其中 2、3 已由 2026-12-27 的 E 档（整机/后端 CPU、MockSite 延迟）
> 与 D 档（`[B4-DIAG]` 分阶段打点）覆盖，见 §10.21、§10.24、§11.1「采样与工具」行。

1. **两臂的 Browser4 开销并不完全同构**：moli 通道额外经过 `MoliChromeService` 与
   `compat.patch.moli` 的 transport 包装，chrome 没有这层；「同一个 Browser4」只是名义上成立。
2. **共享资源未采样**：未记录 MockSite 与后端的 CPU/队列深度，无法判断两臂是否同时撞上
   同一个非引擎瓶颈。
3. **未做分阶段耗时分解**：没有 fetch 开始 → 导航 → 就绪 → 解析 → 落库的时间戳拆分，
   无法把每页耗时中的引擎部分与流水线部分分开。
4. **任务丢失缺陷**（见下节）会让分母失真，使「吞吐」本身带 ±5% 的不确定度。

## 口径

| 项 | 值 |
|---|---|
| 输入 | 同一 wave 文件；MockSite 仅 101 个商品，超出部分以 `?b4run=2` 变体唯一化 |
| 形状 | `4 contexts x 8 tabs`，实测在飞峰值 **32/32**（每 2 s 采样 `swarm list` 的 processing） |
| LoadOptions | `-scrollCount 1 -waitAfterLoad 2s`（A 档：产品默认配置，含自动等待） |
| 计时 | 任务时间戳（`Batch window`）而非 CLI 墙钟；后者多出约 21–32 s（含引擎启动与轮询尾巴；见 `20261223-221741` 154.1−122=32.1 s、`20261223-222735` 166.8−146=20.8 s） |
| warmup | 32 页（= 有效槽位），整批丢弃 |
| 顺序 | ABBA：`-ArmOrder chrome-first` / `moli-first` 各跑 |
| 完整性 | `unaccounted` 以种子页数为分母，非 0 拒绝上报 |

## 采样明细（旧口径：2026-12-23 A 档，在飞峰值 32/32；非 B 档公平并发重测）

| 运行目录 | 顺序 | chrome 跨度 | moli 跨度 | 备注 |
|---|---|---|---|---|
| `20261223-000729` | chrome 先 | 107 s | 101 s | moli 158/160（缺 2） |
| `20261223-001312` | moli 先 | 105 s | 103 s | chrome 159/160（缺 1） |
| `20261223-010257` | chrome 先 | 109 s | 105 s | 两臂均 160/160，唯一完整对照 |
| `20261223-011240` | moli 先 | 弃用（152/160） | 105 s | chrome 缺 8 |
| `20261223-221741` | moli 单臂 | – | 122 s | 开关修复后的单臂复跑：160/160，0 failed/pending/unaccounted，在飞峰值 32/32，墙钟 154.1 s，62.3 页/分，峰值 701 MiB / 4 进程 |
| `20261223-222735` | chrome 单臂 | 146 s | – | 同一后端、同一 wave 文件：160/160，0 unaccounted，在飞峰值 32/32，墙钟 166.8 s，57.6 页/分，峰值 17 380.6 MiB / 252 进程 |
| `20261223-231615` | chrome 先 | 144 s | 130 s | ABBA 第 1 轮：两臂均 160/160、0 unaccounted、在飞峰值 32/32；峰值 17 349.1 MiB / 252 进程 vs 708.4 MiB / 4 进程 |
| `20261223-232628` | moli 先 | 148 s | 129 s | ABBA 第 2 轮：两臂均 160/160、0 unaccounted、在飞峰值 32/32；峰值 17 284.2 MiB / 252 进程 vs 698 MiB / 4 进程 |

### 开关修复后的 ABBA 复跑（旧口径：2026-12-23 A 档，在飞峰值 32/32）

| 轮次 | 顺序 | chrome 跨度 | moli 跨度 | 差值 |
|---|---|---|---|---|
| `20261223-231615` | chrome 先 | 144 s | 130 s | moli 快 14 s（−9.7%） |
| `20261223-232628` | moli 先 | 148 s | 129 s | moli 快 19 s（−12.8%） |
| `20261223-221741` / `222735` | 先后单跑（非 ABBA） | 146 s | 122 s | moli 快 24 s（−16.4%） |

读数：

- 三轮都是 moli 更快（10–16%），且 ABBA 两轮把顺序效应压到 1–4 s（chrome 先/后 144/148 差 4 s，
  moli 先/后 130/129 差 1 s），说明差值不是轮次顺序造成的；
- 内存差 24.7×（ABBA 第 2 轮 17 284.2 MiB / 252 进程 vs 698 MiB / 4 进程，即 16.9 GiB vs 0.68 GiB），
  每在飞标签页 chrome ≈475 MiB、moli ≈22 MiB（与「内存」节按 `010257` 轮折算的 466 / 22 MiB
  来自不同轮次，量级一致）；
- 六次批量全部 160/160，`unaccounted=0`，台账修复在该 harness 上可重复；
- 该差值仍属**产品默认配置口径**（含 `-waitAfterLoad 2s` 与 1–10 s 随机等待），
  不能解读为引擎上限差距；要测引擎本身仍需 B/C 档（见下）。

## 内存（`20261223-010257`，warmup 之后采样，2 s 一次；旧口径：2026-12-23 A 档，在飞峰值 32/32）

| Arm | 档位 | 峰值 MiB | 均值 MiB | 进程峰值 |
|---|---|---|---|---|
| chrome | total | 16 980.1 | 11 550.8 | 248 |
| chrome | renderer (`--type=renderer`) | 14 917.1 | 9 595.3 | 228 |
| chrome | browser/UI（无 `--type=`） | 862.9 | – | 4 |
| moli | total | 715.6 | 669.3 | 4 |
| moli | renderer | n/a（进程内渲染） | n/a | 0 |
| moli | browser/UI | 715.6 | – | 4 |

读数：

- 页面渲染内存 chrome 14.9 GiB（renderer）vs moli 0.70 GiB（total，moli 无独立渲染进程，取整机总量）≈ **21×**；
- 折算每个在飞标签页：chrome ≈ 466 MiB/tab，moli ≈ 22 MiB/tab；
- 进程模型差异：chrome 的 browser/UI 进程（不含渲染）峰值 862.9 MiB、4 个，而 moli 的 715.6 MiB
  已包含全部页面渲染（4 个进程）；chrome 另有 14.9 GiB 落在 228 个 renderer 进程。二者不是
  同口径的「主进程基线」，差距主要来自「每标签页一渲染进程」的进程模型。

## 已知口径边界

1. MockSite（JVM）、后端、两臂浏览器同机，存在共享瓶颈的可能；两臂吞吐一致也可能是同时撞顶。
2. Windows Defender 对 chrome 大量 profile 文件的扫描不对称。
3. `-waitAfterLoad 2s`（每页固定）与 fetch 前 1–10 s 随机等待合计每页 ≈7.5 s，
   约占本轮墙钟（144–148 s）的四分之一；本结论属「产品默认配置」口径，**不代表引擎上限**，
   也无法分辨小于 ~6% 的引擎差异（见「这个结论测到了什么」）。
4. 随机等待无种子，单轮不可比；本轮用 ABBA 两轮 + 先后单跑一轮，三轮方向一致（moli 快 10–16%）。
5. **跨臂不要用页/分**：墙钟页/分含引擎启动（chrome/lightpanda 可达数十秒落在首任务之前），
   引擎间比较改用 `Starts/s` 或按任务时间戳的 task span；公平并发重测见
   [nonchromium-next-round-test-plan-2026-12-25.md](nonchromium-next-round-test-plan-2026-12-25.md) §10.23–10.24。

## 附带的缺陷：`swarm submit` 静默丢提交

| 批次 ID | seed | 登记任务 | 缺失 |
|---|---|---|---|
| `tf-moli-wave-01-001100` | 160 | 158 | 2 |
| `tf-chrome-wave-01-001659` | 160 | 159 | 1 |
| `tf-moli-wave-01-011032` | 160 | 159 | 1 |
| `tf-chrome-wave-01-011608` | 160 | 152 | 8 |

特征：`swarm submit` 每次 `exit 0`、无错误输出；缺失的任务不在 `swarm list` 中，
既不是 `failed` 也不是 `pending`，批次 total 随之缩小。丢失率 0.6%–5%，两臂都出现，
与引擎无关，指向提交与批次登记之间的竞态或批量上限。

影响：任何吞吐/成功率统计若以 `swarm list` 为准，会把丢失任务当作「不存在」，
分母被悄悄改小。

## 复现

```bash
pwsh ./bin/test.ps1 mock-site -Dmock.site.port=18080
$env:BROWSER4_SERVER_OPTS = '-Dbrowser.channel=moli -Dmoli.block-private-networks=false'

pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder chrome-first
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder moli-first
```

批次不完整时脚本会以
`A batch with unaccounted tasks cannot be reported as a throughput measurement` 中止，
并保留 `swarm list` 原始输出供核对。

## 私网开关：只能由服务端配置生效（2026-12-23 实测）

`moli.block-private-networks` 是**服务端引擎配置**，不是会话配置。dev 后端起自 runtime
bundle，JVM 以 `@java-args.txt` 参数文件启动，进程命令行只剩 `@…java-args.txt`：

- 用 `Get-CimInstance` 读命令行**看不到任何 -D**，据此断言「`BROWSER4_SERVER_OPTS` 被丢弃」
  是测量假象（`run-swarm-throughput.ps1` 早先的 `Assert-ServerOptsHonoured` 正是这样判的；
  该检查已改为 `jcmd <pid> VM.system_properties` 回读，命令行只作参考）；
- 权威读法是 `jcmd <pid> VM.system_properties`：实测当时后端只有 `--server.port=18182`，
  `moli.block-private-networks` 并不存在 → resolver 取默认 `true` → 子进程带
  `--block-private-networks` → MockSite(`localhost:18080`) 被拦，页面落
  `chrome-error://chromewebdata`，每页等满 scriptTimeout（231–454 s，部分 408）；
- 两条路都能关掉它，实测均有效：写成配置
  `<app-data>/config/conf-enabled/application-private.properties` 里的
  `moli.block-private-networks=false`（重启后仍生效），或给后端 JVM 传
  `BROWSER4_SERVER_OPTS='-Dmoli.block-private-networks=false'`（重启后读到该键，
  但只对这一代 JVM 有效）；
- 基准脚本已把它做成默认：`run-swarm-throughput.ps1` 的 `-ServerOpts` 默认即
  `-Dmoli.block-private-networks=false`，只在 moli 臂触发重启（只跑 chrome 时不打断后端），
  重启后自动用 jcmd 回读校验；`-ServerOpts ''` 可关闭；
- 验收只看引擎命令行：`moli.EXE serve --host … --port … --layout --profile-dir …`，
  **不含** `--block-private-networks`（单会话与 4 个 swarm context 均已核对）。

## 环境备注

dev 后端端口来自 CLI 记录的 state（本机为 `18182`）；查状态以 `browser4-cli status` 的
`Server URL` 为准。runtime bundle 的失效检测不覆盖模块源码变更，实测前须核对
`plugins/browser4-browser-moli-*.jar` 的 mtime。
