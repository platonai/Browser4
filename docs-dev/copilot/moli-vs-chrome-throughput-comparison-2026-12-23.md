# moli 与 Chrome 吞吐/内存对比结论（2026-12-23）

测试对象：moli 1.1.32、Chrome（Browser4 自动化实例）、Browser4 4.17.9-SNAPSHOT，
MockSite（`localhost:18080`），后端 `browser.channel=moli`。

## 结论摘要

1. **产品路径端到端吞吐无实质差距。** 160 页、32 并发单波，两臂任务跨度均在 **101–109 s**；
   折算 88–95 页/分，差异在轮次噪声内。**这不等于「引擎性能相同」**——本口径含 Browser4
   流水线与自动等待，二者占据每页耗时的主要部分，见下节。（开关修复后的配对复跑为
   moli 122 s vs chrome 146 s，见「开关修复后的配对复跑」。）
2. **内存差 21–24 倍。** chrome 峰值 16.9–17.0 GiB / 248 进程，
   moli 峰值 0.70–0.72 GiB / 4 进程。
3. **顺序效应可忽略。** moli 先跑 105 s、后跑 101–105 s；chrome 先跑 107–109 s、
   后跑 105 s。
4. **两臂都出现任务丢失。** `swarm submit` 退出码 0，但批次只登记 152–159/160 个任务，
   见下文缺陷一节。（该缺陷已由 CLI 任务账本修复；修复后的 chrome 复跑与
   `20261223-221741` moli 复跑 `unaccounted` 均为 0。）

## 这个结论测到了什么、没测到什么

105 s 完成任务跨度 / 32 个槽位 / 160 页 ≈ **每页每槽位 21 s**。其中：

| 组成 | 每页耗时 | 依据 |
|---|---|---|
| `-waitAfterLoad 2s` | 2.0 s（固定） | LoadOptions，产品参数 |
| fetch 前随机等待 | 1–10 s，均值 ≈5.5 s | `DefaultBrowseEventHandlers.onWillFetch` |
| 其余（Browser4 流水线 + 引擎） | ≈13.5 s | 21 s 减去上述两项 |
| 引擎本身（参考上界） | 0.3–2 s | `probe-moli-tabs.ps1`：moli 裸 CDP 8 页 2.4 s |

因此本口径下 ≥36% 的每页耗时是产品配置的显式等待，引擎占比不足 10%。若两引擎相差 6 倍
（0.3 s vs 2 s），端到端差异也只有约 8%——**落在观测噪声（101–109 s）之内**。即：这个实验的
分辨率不足以区分引擎差异，只能回答「用户按默认配置感知不到差别」。

要测引擎差距，需要 B 档（`-Dbrowser4.diag.skipRpaWait=true`、`-LoadOptions '-scrollCount 0
-requireNotBlank'`）或 C 档（绕过产品链路），并同时采集整机 CPU 以排除共享瓶颈。

## 未能排除的 Browser4 侧因素

1. **两臂的 Browser4 开销并不完全同构**：moli 通道额外经过 `MoliChromeService` 与
   `compat.patch.moli` 的 transport 包装，chrome 没有这层；「同一个 Browser4」只是名义上成立。
2. **共享资源未采样**：未记录 MockSite 与后端的 CPU/队列深度，无法判断两臂是否同时撞上
   同一个非引擎瓶颈。
3. **未做分阶段耗时分解**：没有 fetch 开始 → 导航 → 就绪 → 解析 → 落库的时间戳拆分，
   无法把 13.5 s 中的引擎部分与流水线部分分开。
4. **任务丢失缺陷**（见下节）会让分母失真，使「吞吐」本身带 ±5% 的不确定度。

## 口径

| 项 | 值 |
|---|---|
| 输入 | 同一 wave 文件；MockSite 仅 101 个商品，超出部分以 `?b4run=2` 变体唯一化 |
| 形状 | `4 contexts x 8 tabs`，实测在飞峰值 **32/32**（每 2 s 采样 `swarm list` 的 processing） |
| LoadOptions | `-scrollCount 1 -waitAfterLoad 2s`（A 档：产品默认配置，含自动等待） |
| 计时 | 任务时间戳（`Batch window`）而非 CLI 墙钟；后者多出 4.7–18.2 s 轮询尾巴 |
| warmup | 32 页（= 有效槽位），整批丢弃 |
| 顺序 | ABBA：`-ArmOrder chrome-first` / `moli-first` 各跑 |
| 完整性 | `unaccounted` 以种子页数为分母，非 0 拒绝上报 |

## 采样明细

| 运行目录 | 顺序 | chrome 跨度 | moli 跨度 | 备注 |
|---|---|---|---|---|
| `20261223-000729` | chrome 先 | 107 s | 101 s | moli 158/160（缺 2） |
| `20261223-001312` | moli 先 | 105 s | 103 s | chrome 159/160（缺 1） |
| `20261223-010257` | chrome 先 | 109 s | 105 s | 两臂均 160/160，唯一完整对照 |
| `20261223-011240` | moli 先 | 弃用（152/160） | 105 s | chrome 缺 8 |
| `20261223-221741` | moli 单臂 | – | 122 s | 开关修复后的单臂复跑：160/160，0 failed/pending/unaccounted，在飞峰值 32/32，墙钟 154.1 s，62.3 页/分，峰值 701 MiB / 4 进程 |
| `20261223-222735` | chrome 单臂 | 146 s | – | 同一后端、同一 wave 文件：160/160，0 unaccounted，在飞峰值 32/32，墙钟 166.8 s，57.6 页/分，峰值 17 380.6 MiB / 252 进程 |

### 开关修复后的配对复跑

| 项 | moli `20261223-221741` | chrome `20261223-222735` |
|---|---|---|
| 完成 | 160/160，0 failed / 0 pending / 0 unaccounted | 160/160，0 failed / 0 pending / 0 unaccounted |
| 任务跨度 | 122 s | 146 s |
| 吞吐 | 62.3 页/分 | 57.6 页/分 |
| 峰值 RSS | 701 MiB / 4 进程 | 17 380.6 MiB / 252 进程 |
| 每标签页渲染内存 | ≈22 MiB | ≈477 MiB |

读数：本轮 moli 的任务跨度快约 16%，内存差距约 24.8×，与此前结论一致，且证明**开关修复后 moli
不再带系统性劣势**。但两轮是同一环境下先后各跑一次（chrome 后跑）、非 ABBA，单轮也不足以区分
引擎差异，只能作为「同一口径下的量级对照」。

## 内存（`20261223-010257`，warmup 之后采样，2 s 一次）

| Arm | 档位 | 峰值 MiB | 均值 MiB | 进程峰值 |
|---|---|---|---|---|
| chrome | total | 16 980.1 | 11 550.8 | 248 |
| chrome | renderer (`--type=renderer`) | 14 917.1 | 9 595.3 | 228 |
| chrome | browser/UI（无 `--type=`） | 862.9 | – | 4 |
| moli | total | 715.6 | 669.3 | 4 |
| moli | renderer | n/a（进程内渲染） | n/a | 0 |
| moli | browser/UI | 715.6 | – | 4 |

读数：

- 页面渲染内存 chrome 14.9 GiB vs moli 0.72 GiB ≈ **21×**；
- 折算每个在飞标签页：chrome ≈ 466 MiB/tab，moli ≈ 22 MiB/tab；
- 浏览器主进程基线接近（chrome 862.9/4 ≈ 216 MiB，moli 715.6/4 ≈ 179 MiB），
  差距几乎全部来自「每标签页一渲染进程」的进程模型。

## 已知口径边界

1. MockSite（JVM）、后端、两臂浏览器同机，存在共享瓶颈的可能；两臂吞吐一致也可能是同时撞顶。
2. Windows Defender 对 chrome 大量 profile 文件的扫描不对称。
3. `-waitAfterLoad 2s`（每页固定）与 fetch 前 1–10 s 随机等待合计约 37 s/160 页/32 并发，
   约占墙钟三分之一；本结论属「产品默认配置」口径，**不代表引擎上限**，也无法分辨小于
   ~8% 的引擎差异（见「这个结论测到了什么」）。
4. 随机等待无种子，单轮不可比，结论依赖多轮中位数。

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
