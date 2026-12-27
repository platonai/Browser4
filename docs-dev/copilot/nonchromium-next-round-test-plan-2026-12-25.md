# 非 Chromium 引擎下一轮对比测试计划（2026-12-25，已审查）

- 状态：已审查（2026-12-25）。审查结论：两引擎都跑完整 4 个 stage；fair 计时正式轮次用 5 轮；批准 P4 所需的 CPU/MockSite 采样脚本改动；新增 `-Site custom` 跑 L5-b 小批产品链路。P4 采样与 `-Site custom` 脚本能力已完成并验证，参照本文件顺序执行。执行记录与结论见 §7–§11（更新至 2026-12-27）。
- 范围：moli、lightpanda 与 Chrome 的对比测试；**沿用当前主框架**（`bin/tests/moli/`、`bin/tests/lightpanda/` 脚本 + 分层方法论 `docs-dev/copilot/moli/moli-vs-chrome-test-methodology-2026-12-19.md` 的 L0–L5 层与 A–E 档），不重写、不替换框架。
- 结论口径：所有数字必须带「层 / 档 / 形状 / 样本量 / commit / dirty / 引擎版本 / 运行日期 / 证据路径」。

---

## 0. 本轮先修复的框架问题（已完成）

上一轮复盘确认的缺陷，在定计划前已修复并做脚本级验证：

| # | 问题（证据） | 修复 | 验证 |
|---|---|---|---|
| 1 | moli `run-fair-comparison.ps1` 用 `Measure-Object memoryPeakMiB -Maximum` 聚合 OrderedDictionary 记录，`fair-metrics.md` 的 RSS total 行空白（见 `target/comparison/fair-20261223-114451/fair-metrics.md`） | 与 lightpanda 侧对齐：先把每轮内存字段投影成值数组再 `Measure-Object` | 语法解析通过；dry-run 通过 |
| 2 | 公平对比的内存采样只按命令行含 `.browser4` / 输出目录匹配，测试用 `TEMPORARY` profile（`%TEMP%\b4-*`）时 Chrome 进程 0 采样，该轮 chrome RSS 为空（同上的 `comparison-meta.json` 里 `memorySamples=0`） | `Start-MemorySampler` 增加进程树归属判定：本脚本 pid 的子孙进程同样计入（与命令行长过滤取并集）；某轮 0 采样输出告警；通道无样本时汇总阶段再告警 | 独立验证进程树回溯可命中子进程；4 个脚本语法解析通过；dry-run 通过 |
| 3 | 公平对比 `comparison-meta.json` / `fair-metrics.md` 不记录 `ExtraMavenArgs`，无法从产物判断是 A 档还是 B 档（诊断开关透传） | meta 与 metrics JSON、markdown 均记录 `extraMavenArgs`；markdown 写明 `Extra Maven args (diagnostic tier)` | dry-run 通过 |
| 4 | 吞吐对比 `throughput.json` / `throughput.md` 没有任何构建溯源，旧 bundle 事故无法从产物发现 | 新增 `Get-Provenance`：commit、dirty、chrome/引擎版本、java、os，写入 `throughput.json` 的 `provenance` 与 md 头部；同时记录 `serverOpts` | 语法解析通过 |
| 5 | README 文档漂移：lightpanda README 计时层写「本轮 lightpanda 未跑 fair」与同文档 fair 3 轮已测冲突；探针判据只写 innerText，未说明 `-ContentSelector` | 修正两处表述；moli / lightpanda README 的测试方法补充构建溯源、进程树内存口径、汇总自检三行 | 人工核对 |

未在「修复」阶段做、经审查批准后已补的脚本能力（2026-12-25）：
- **E 档系统采样**：两边 `run-swarm-throughput.ps1` 的 2 s 采样 job 增加整机 CPU（`Win32_PerfFormattedData_PerfOS_Processor` `_Total.PercentProcessorTime`）、后端 JVM CPU（按后端监听端口 PID 的 `PerfProc` 值）、MockSite 延迟（`-Site mock` 时每 tick 一次 HTTP GET 到 `-MockBase`）；CSV 追加 `cpuPct,backendCpuPct,mockMs` 三列，`throughput.json`/`throughput.md` 输出 CPU 峰值/均值与 MockSite p50/p95/max；旧 7 列 CSV 仍可解析。
- **`-Site custom`**：两边脚本 `-Site` 接受 `mock|amazon|custom`；`custom` 必须配 `-Seeds`（每行一个已探测 URL），跳过站点专用预热（mock/amazon 预热逻辑不会触发），lightpanda 侧不启动 WSL relay（WSL 直连公网），报告记录 `seedSource`；`-ProbeUrl` 仅在 `mock` 下启用。

已补做（2026-12-27，见 §10.21–10.22）：D 档分阶段耗时打点（诊断门控 `B4DiagStages`）、Chrome 腿裸 CDP 同构探针、基线证据归档、JVM GC 采样（`jstat`）。仍未做（可选）：`skipRpaWait`/`skipPostFetch` 变体的 D 档阶段表、`T_queue`/`T_targetCreate` 单列。

---

## 1. 测试框架与现有能力（沿用）

| 问题 | 层 / 档 | 资产 | 现状 |
|---|---|---|---|
| 两引擎是否功能等价、差异归谁 | L0 | `run-channel-comparison.ps1` + `summarize-channel-comparison.ps1` | 可用；每阶段 1 轮 |
| 测试框架内单页用例成本（含产品默认等待） | L1a / A 档 | `run-fair-comparison.ps1` | 可用；修复了 RSS 采样与聚合 |
| 关闭产品等待后的单页引擎成本 | L1a/B 档 | 同上 + `-ExtraMavenArgs '-Dbrowser4.diagnosis=true,-Dbrowser4.diag.skipRpaWait=true'` | 脚本已支持透传；moli 与 lightpanda 均未按本档出过完整 3+ 轮报告 |
| 单页耗时分解（排队/取前等待/导航/就绪/后处理） | L2 / D 档 | 后端诊断门控打点 `B4DiagStages`（`-Dbrowser4.diagnosis=true` 每页一行 `[B4-DIAG] stage=page ...`） | 已补齐（2026-12-27）；moli vs Chrome（§10.21）与 lightpanda vs Chrome（§10.22）32 页单波均出阶段表 |
| 端到端吞吐与资源（MockSite） | L3 / A 档 | `run-swarm-throughput.ps1` | 可用；已补 provenance、CPU/后端 CPU/MockSite 延迟采样；支持 `-ArmOrder`、完整性/形状校验、三档 RSS |
| 端到端吞吐（去等待） | L3 / B 档 | 同上 + `-ServerOpts` 诊断开关 + `-LoadOptions '-scrollCount 0 -requireNotBlank'` | 脚本能力已在，尚未作为正式一轮执行；噪声带需重测 |
| 瓶颈归属（并发梯度 + 整机 CPU） | E 档 | 采样 job 已采集整机 CPU、后端 CPU、MockSite 延迟 | 能力已补齐（2026-12-25）；并发梯度按 P4 参数手动/循环跑 |
| 引擎容量上界（裸 CDP 并发标签页） | C 档 | `probe-moli-tabs.ps1` / `probe-lightpanda-tabs.ps1` / `bin/tests/chrome/probe-chrome-tabs.ps1` | 可用；Chrome 腿同构探针已补（§10.21，三引擎同 schema） |
| 真实站点抽样 | L5 | 两个探针 + `-Site custom` 产品链路 | moli 有历史真站基线（2026-12-19）；lightpanda 仅在 MockSite 验证过；详见 §3 |

---

## 2. 下一轮测试计划（MockSite，按序执行）

### P0 环境与框架自检（必须，先于任何结论）

目的：证明本轮拿到的数字来自当前源码、格式正确、采样不再静默缺失。

1. 清理工作区与残留：`git status --short` 确认无与本轮无关的改动（当时那 1 个与测试框架无关的
   `coverage-exclusions.psd1` 改动已单独提交为 `79a0a0edb1`，见 §4；此后每轮开跑前工作区应为干净）；`b4w.ps1 stop`；
   清理 `.browser4` / `PULSAR` 的残留 Chrome 与残留 moli/lightpanda。
2. 重建并核对 bundle：`build-runtime-bundle.ps1`（后端停止后）→ 核对
   `plugins/browser4-browser-moli-*.jar`、`plugins/browser4-browser-lightpanda-*.jar` 的 mtime/hash；
   dev bundle 失效检测不覆盖模块源码变更。
3. 框架冒烟（均用修复后的脚本）：
   - `pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 16 -Concurrency 4 -Waves 4 -Out target/throughput/p0-moli-smoke`
   - `pwsh bin/tests/lightpanda/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 16 -Concurrency 4 -Waves 4 -Out target/throughput/p0-lightpanda-smoke`
   - 验收：`throughput.json` 含 `provenance{commit,dirty,chrome,引擎版本,java}`；两臂均 16/16、0 unaccounted；
     引擎内存样本非空；形状回显为 `contexts=4, max-tabs=8`。
4. 回归：
   - `pwsh bin/tests/moli/run-moli-regression.ps1`
   - `pwsh bin/tests/lightpanda/run-lightpanda-regression.ps1`
5. （可选）`run-fair-comparison.ps1 -Rounds 1 -Warmup 0 -Stage fair -DryRun` 核对执行计划与参数。

### P1 L0 功能等价回归

- 命令（两引擎各一次，baseline 失败即中止）：
  - `pwsh bin/tests/moli/run-channel-comparison.ps1 -Stage smoke,core,interaction,boundary`
  - `pwsh bin/tests/lightpanda/run-channel-comparison.ps1 -Stage smoke,core,interaction,boundary`
- 验收：Chrome 基线全 PASS；candidate 每条用例有四分类之一（沿用 `comparison.md`）；
  lightpanda 预期仍有 #12 iframe、#13 dialog 两个引擎缺口失败，不得出现新的 `CANDIDATE-FAIL`；
  moli 预期 `SAME-PASS`（除已声明的能力边界）。
- 成本：重（两引擎 × 4 stage）。

### P2 L1a 公平计时（A 档 + B 档）

- A 档（产品默认）：两引擎各 `-Rounds 5 -Warmup 1`（若审查认为成本过高，可先跑 3 轮并明确标注「初步、未达方法论文档 R6 的 ≥5 轮稳定判据」）：
  - `pwsh bin/tests/moli/run-fair-comparison.ps1 -Rounds 5 -Warmup 1`
  - `pwsh bin/tests/lightpanda/run-fair-comparison.ps1 -Rounds 5 -Warmup 1 -ModuleOnly`（先 `install -DskipTests -DrunRestTests=true` 一次）
- B 档（引擎成本，去等待）：同样轮次，传 `-ExtraMavenArgs '-Dbrowser4.diagnosis=true,-Dbrowser4.diag.skipRpaWait=true'`；
  验收必须确认 `comparison-meta.json.extraMavenArgs` 与 `fair-metrics.md` 的 `Extra Maven args` 非空，
  且两通道 `memory.measuredRuns == Rounds`（修复后的采样必须两臂都有样本）。
- 判定（沿用方法论）：`ratio = 引擎 / Chrome`，`<0.90` 引擎更快、`>1.10` Chrome 更快、区间内持平；
  稳定需 ≥4/5 轮同侧（3 轮时只能写「方向一致」，不写稳定结论）；B 档判定阈值先以该档实测噪声带为准，不沿用 A 档数值。

### P3 B 档端到端吞吐与噪声带（L3）

- 命令（先 moli，后 lightpanda；若批准则两臂 ABBA）：
  - moli：`pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder moli-first -LoadOptions '-scrollCount 0 -requireNotBlank' -ServerOpts '-Dmoli.block-private-networks=false -Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true' -Out target/throughput/p3-moli-b-moli-first`
  - 同上 `-ArmOrder chrome-first` 再跑一轮
  - lightpanda：替换通道与 `-ServerOpts '-Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true'`
- 前置条件（见两套 README「B 档的两个前置条件」）：必须先重测 B 档噪声带（建议 3–5 轮交替，取中位数与极差）；
  必须保留 `-requireNotBlank`，否则「变快」可能只是「抓空」；后端开关生效由脚本用 `jcmd` 回读校验。
- 判定：同一档位、同一形状、同一次运行内比较；差异超过噪声带才可写「引擎成本差异」；
  仍不得换算成单页时延或与 A 档数字并列。

### P4 E 档瓶颈归属（采样能力已补，待执行）

- 已补能力（2026-12-25）：采样 job 采集整机 CPU、后端 JVM CPU、MockSite 请求延迟（一次 HTTP 计时），
  写入 `throughput.json` 的 `CpuPeakPct`/`CpuAvgPct`/`BackendCpuPeakPct`/`BackendCpuAvgPct`/`MockLatency*` 字段与 md 表；
  JVM GC 采样已于 2026-12-27 补上（每臂一个 `jstat -gc -t <后端pid> 2000`，写 `Gc*` 字段与 GC 表，见 §10.21 #4；读 hsperfdata 不 attach）。
- 执行：固定 `-Pages 160 -Waves 1`，按形状梯度各跑一轮：
  `-ChromeContexts 4 -ChromeTabs 8 -Concurrency 32`（32 在飞）、`4 x 4 -Concurrency 16`（16 在飞）、
  `4 x 2 -Concurrency 8`（8 在飞），用「吞吐随并发是否持续上升 / 整机 CPU 是否接近饱和」判定 A 档「无差距」是否属于共同撞顶。
- 验收：每个梯度输出一行「页/分 + CPU 均值/峰值 + MockSite 延迟 + 在飞峰值 + requested/effective 形状」，同轮对照。

### P5 结论归档与口径检查

- 每轮产出目录保留 `throughput.json`/`fair-metrics.json`/`comparison-meta.json`/内存 CSV，
  并在结论文档只引用带 `commit` + `dirty` + 日期的路径。
- 准出检查按方法论 §16 清单逐项勾选；A/B/C 档严格分表。

---

## 3. 真实外部站点测试评估（L5）

### 3.1 能做与不能做

| 用途 | 是否适合 | 理由 |
|---|---|---|
| 功能/内容命中/空页率/超时率/反爬分类 | **适合** | 目标站点是静态/JS 站点，与 MockSite 的 selector 判据一致；可暴露 MockSite 测不出的 TLS、重定向、压缩、真实 JS 框架、CDN 行为差异 |
| 两引擎快慢排名、吞吐对比 | **不适合** | 服务端负载、CDN、限速、地域、连接复用、两臂访问时刻不同（先跑臂可能受冷却/缓存影响）；无法控制变量，只能作 L5 稳定性/方向性观察 |
| 反爬/登录/账号站点 | **不做** | 受 ToS/robots 与风控约束，且不属于本轮引擎等价验证目标 |

### 3.2 环境可行性（已实测）

- lightpanda 跑在 WSL 内，**可直接访问公网**：实测 `wsl -e bash -lc 'curl … https://books.toscrape.com/'` 返回 200（约 2 s），
  WSL 内未设置 `HTTP_PROXY/HTTPS_PROXY`；Windows 侧 Chrome 走宿主机网络。**公网站点不需要 WSL relay**
  （relay 仅用于访问 Windows 宿主机上的 MockSite/夹具）。
- 待运行前复核：企业网络/代理、DNS、TLS 证书、目标站是否临时不可达或开始限流；每次跑前先做一次连通性与 selector 探测，
  失败即换站或中止，不硬刷。
- 两臂访问同一公网 URL；不启用 `--refresh` 之外的缓存假设（外部站点缓存不可控，报告中声明）。

### 3.3 候选站点（来自 `docs-dev/test-scraping-sites.md` 已验证列表）

| 站点 | Level | 内容判据 selector | 用途 |
|---|---|---|---|
| Books to Scrape `https://books.toscrape.com/` | L1 静态 HTML | 列表 `.product_pod h3 a` / 详情 `.product_main h1` | 基础导航、静态内容命中 |
| ScrapeMe Live `https://scrapeme.live/shop/` | L2 电商 | 详情 `.product_title`、`.woocommerce-Price-amount` | 真实 WooCommerce DOM、分页/详情 |
| Quotes to Scrape `/js/` `https://quotes.toscrape.com/js/` | L3 JS 渲染 | `div.quote` 命中 10 | 客户端渲染、水合后内容 |
| （备选）web-scraping.dev `https://web-scraping.dev/` | L2 | 以现场探测为准 | 列表/详情备选 |
| （备选）The Internet `/dynamic_loading/2` | L3 动态 | `#finish`（点击后） | 仅动态加载；该站 iframe/dialog 场景已知超出 lightpanda 能力（#12/#13），不作为失败判据 |

### 3.4 测试设计

**L5-a 裸 CDP 探针（先做，轻量）**

- 每站每引擎：
  - moli：`pwsh bin/tests/moli/probe-moli-tabs.ps1 -Url <url> -ContentSelector <selector> -Targets 1,2,4,8 -Out target/probe/moli-tabs/<site>-20261225`
  - lightpanda：`pwsh bin/tests/lightpanda/probe-lightpanda-tabs.ps1 -Url <url> -ContentSelector <selector> -Targets 1,2,4,8 -Out target/probe/lightpanda-tabs/<site>-20261225`
- 判据：每个 N 档内容 selector 命中数 = N；空页（body 空 / 命中 0）= 0；超时 = 0；
  出现 403/429/反爬 interstitial 单独归类为「反爬拦截」，不计通过也不计空页失败，记录切换站点或时段。
- 记录：每 target 的 title、bodyLength、selector matches、p50/p90、RSS、HTTP 状态（如可观测）、
  探针输出的 `tabs.json`/`tabs.md`；结果只用于框架内部功能判定，不拿两侧耗时做排名。

**L5-b 产品链路小批（可选，需先确认）**

- 已实现 `-Site custom`（要求显式 `-Seeds`，跳过站点专用预热；报告标 `site: custom` 与 `seedSource`；lightpanda 不启 WSL relay）。
  示例：
  - `pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site custom -Seeds target/seeds/real-sites.txt -Pages 4 -Concurrency 4 -Waves 1 -Out target/throughput/l5-custom-moli`
  - `pwsh bin/tests/lightpanda/run-swarm-throughput.ps1 -Arm both -Site custom -Seeds target/seeds/real-sites.txt -Pages 4 -Concurrency 4 -Waves 1 -Out target/throughput/l5-custom-lp`
- 规模与礼貌：每站 ≤ 8 个页面、并发 ≤ 4（真实站点不用 32 并发压测）；两引擎交替执行（先 A 后 B，再下一站先 B 后 A 抵消时段效应）；
  不重试失败页面超过 1 次；遇到 429/403 立即停该站。
- 指标：成功页数、selector 命中率、空页/超时/反爬拦截分类计数、每页提取非空校验；**不报吞吐胜负**。
- 预期：lightpanda 在 L1/L2 静态与 WooCommerce 页面应与 MockSite 表现一致；Quotes `/js/` 验证 JS 执行；
  若发现 MockSite 未覆盖的新差异（TLS/重定向/cookie/UA 反爬/字体等），按「差异报告原则」记入 lightpanda README 差异表并给出归属。

---

## 4. 需要审查决定的选项

| 选项 | 审查结论（2026-12-25） | 影响 |
|---|---|---|
| P1 是否对两个引擎都跑完整 L0（4 stage） | **批准：两引擎都跑完整 4 个 stage（smoke,core,interaction,boundary）** | 重；L0 结果决定后续性能结论的可信度 |
| fair 轮次：5 轮 vs 3 轮 | **批准：正式轮次用 5 轮** | 重 |
| 是否执行 P3（B 档吞吐）与 P4（E 档） | **批准：P4 所需的 CPU/MockSite 采样脚本改动已实现**；执行顺序 P2 → P3 → P4 | 采样能力已补，无需再改产品代码 |
| 真实站点范围 | **批准：新增 `-Site custom` 跑 L5-b 小批产品链路**（已实现）；L5-a 三站探针照常 | 轻到中 |
| 是否把现有 `target/` 下的关键产物复制到 `docs-dev/copilot/.../baselines/` 归档 | 建议做；`target/` 会被清理，当前文档引用的证据路径不可长期保留 | 轻 |
| `coverage-exclusions.psd1` 的既有未提交改动 | 已确认与测试无关，单独提交为 `79a0a0edb1`；测试前工作区应保持干净 | 已关闭 |

## 5. 明确不在本轮范围

- 不修引擎自身能力缺口（lightpanda iframe/对话框 #12/#13、DOMSnapshot 等）；不为主核添加浏览器专属分支。
- 不用真实外部站点给引擎做快慢排名或吞吐结论。
- 不重写测试框架；只在现有脚本上做必要的小修（如 `-Site custom`、CPU 采样）。

## 6. 建议执行顺序（审查后）

1. P0 自检 → 2. P1 L0 回归 → 3. P2 fair A/B 档 → 4. P3 B 档吞吐 →（可选）P4 E 档 → 5. L5-a 真实站点探针 →（可选）L5-b 产品链路 → 6. 归档与结论更新。

---

## 7. 执行记录（2026-12-25 第一轮，进行中，2026-12-25 19:20 更新）

| 步骤 | 状态 | 证据 |
|---|---|---|
| P0 环境自检 | 完成 | bundle 重建为 4.17.10-SNAPSHOT（`browser4-browser-lightpanda` jar mtime 2026-12-25 14:11）；两份 16 页吞吐冒烟、moli/lightpanda 最小回归全绿 |
| P1 L0（moli） | 完成：74 SAME-PASS + 1 CANDIDATE-FAIL | `target/comparison/l0-moli-20261225/comparison.md`、复跑 `target/comparison/l0-moli-boundary-retry-20261225/comparison.md` |
| P1 L0（lightpanda） | 完成：73 SAME-PASS + 2 CANDIDATE-FAIL（仅 #12 iframe、#13 dialog） | `target/comparison/l0-lightpanda-20261225/comparison.md` |
| P2 L1a fair（moli A 档） | 跑完但**结论无效**（Chrome 基线异常，见下） | `target/comparison/p2-moli-a/` |
| P2 L1a fair（moli B 档） | 19:15 中止（Chrome warmup 已复现同一异常） | `target/comparison/p2-moli-b/`（残留） |
| P2 lightpanda、P3、P4、L5 | 未开始（被 Chrome 异常阻塞） | — |

### 7.1 P0 冒烟（16 页，4 上下文 × 4 标签，4 波次，MockSite）

| 脚本 | chrome | 对照引擎 |
|---|---|---|
| moli | 16/16，0 unaccounted，wall 117.8 s，RSS 峰值 2177.4 MiB（37 采样），CPU 均 15.5/峰 36 %，MockSite p50 4.3 ms | moli 16/16，wall 113.3 s，RSS 峰值 116.6 MiB（38 采样），CPU 均 12.8/峰 41 % |
| lightpanda | 16/16，wall 132.5 s，RSS 峰值 2197.1 MiB（42 采样），CPU 均 14.8/峰 46 % | lightpanda 16/16，wall 123.4 s，RSS 峰值 60.5 MiB（40 采样），CPU 均 16.7/峰 31 % |

provenance 均为 `dirty=false`、commit 为当前 HEAD；形状 `4x8` 全部生效；未出现 0 采样。

> `build-runtime-bundle.ps1` 内部会执行根 `mvn clean`，已清掉 `target/` 下旧产物（含 `comparison`/`abba`/`btier`）；`probe/`、`throughput/` 与若干探针脚本已先备份并恢复至 `target/legacy-20261225/`。归档到 baselines 的建议已于 2026-12-27 补做（§10.21 #3：`docs-dev/copilot/baselines/{20261226,20261227}` + `manifest-20261227.json`）。

### 7.2 P1 L0

- **moli**：75 例，74 SAME-PASS，1 CANDIDATE-FAIL（`boundary` 的 `CaptureIgnoreDomFeaturesE2ETest#captureDoesNotDisableFeatureComputationForLaterLoads`，独立复跑 2/2 复现）。
  归属（产品侧路径差异，非引擎能力缺口）：`open_session` 传入的扁平 `profileMode=SEQUENTIAL` 未被 MCP 层采用（`handleOpenSession` 只读嵌套 `capabilities`），会话落到默认 profile；同一会话创建时先在 `chrome/default/PULSAR_CHROME` 启动了一次 moli 并立刻关闭（`Inactive,Disconnected`），紧接着第二次启动被 moli 的 profile 排他锁拒绝（`'moli' exited before opening CDP … moli-profile.lock … already locked`）。对应 moli README 差异 #10，需要单独排查（建议另立任务，不在本轮改产品代码）。
- **lightpanda**：75 例，73 SAME-PASS，2 CANDIDATE-FAIL = `testFrameSwitchTools`（#12 iframe）、`testMouseDialogAndTabCommands`（#13 dialog），与已声明能力边界一致，无新增。

### 7.3 P2 fair（moli A 档）与阻塞项：Chrome 侧 `browser_navigate` ~30 s 卡顿

- 配置：`-Rounds 5 -Warmup 1`，无额外 Maven 参数；`fair-metrics.json` 的 `measuredRuns` 两侧均为 5；12 个 run 的 Maven `exitCode` 均为 0，各 63 例。
- `comparison.md` 表面结果：Chrome 中位和 443.24 s vs moli 250.7 s（比值 0.566）——**不可用**：Chrome 后两轮每例多出约 25–30 s。
- 每轮用例耗时之和：chrome r1–r3 = 338.8 / 337.6 / 354.6 s，r4 = 869.3 s，r5 = 874.5 s；moli r1–r5 稳定在 247.3–255.4 s。轮次墙钟：chrome r4/r5 1085/1086 s（前 3 轮 554–568 s），moli 全部 462–503 s。
- 日志定位：r4/r5 每轮都有 **21 次** `browser_navigate durationMs≈31–36 s`（r1 平均 3.8 s、最大 23.4 s），集中在 `HtmlSnapshotScenariosE2ETest`、`StorageStateCookiePathE2ETest` 的用例；慢导航前都是“launch ok → injecting runtime”后静默至超时，随后同一测试的 `browser_evaluate`/`snapshot` 均毫秒级完成。r4、r5 与 moli B 档 warmup 的慢导航次数完全相同（21），提示由运行环境/状态决定而非随机抖动。`waitForNavigationSettled` 的 body 等待上限 10 s + settle ≤1 s，解释不了 32 s；30 s 量级更像 base 库 CDP 传输原生超时（`PulsarWebDriver` 注释里对失效执行上下文有同类 30 s 阻塞说明）。触发源未定位。
- 另发现 Chrome 侧 fair 内存采样不可信：`fair-chrome-fair-*-memory.csv` 每轮仅 3–6 行，`totalProcs=2`、`totalMiB≈16–27`（moli 轮为 102–105 行、3 进程、~178 MiB）；`fair-metrics.json` 的 Chrome avgMiB 68.4。采样循环在 Chrome 轮被拖慢/只捕到边缘进程，需要在 P2 复跑前修。
- moli 侧 5 轮自身稳定（`PagesPerMin` 等单页指标未随轮次漂移）；但缺少可信 Chrome 基线，本轮不做 moli vs Chrome 的比值结论。
- 复跑前需要：① 定位并消除 Chrome `browser_navigate` 的 ~30 s 卡顿（建议单独立项，用 `run-channel-comparison -Stage fair` 或单测复现）；② 修 fair 采样器对 Chrome 的进程归属/采样频率。两者完成后再重跑 moli A/B，并继续 lightpanda fair、P3、P4、L5。

### 7.4 根因定位：`browser_navigate` 的 ~30 s 卡顿（2026-12-25 21:5x）

**结论：不是基库 CDP 传输超时，而是夹具商品详情页引用了一个外链图片，导航等待 `document.readyState == "complete"` 被这张图片的网络超时拖住。**

证据链（全部来自本轮产物与本机复核）：

1. `browser4-tests/browser4-rest-tests/logs/pulsar.log`（覆盖 p2-moli-a 全部 12 个 run + B 档残留）中 **没有任何** `No response | …（ChromeRPCTimeoutException）`，`[navigate]` 也没有一次 RobustRPC 重试；出现的 11 次重试全是预期内的 `frameSwitch`。⇒ 基库 `DevToolsConfig.readTimeout`（默认 30 s，`browser.driver.chrome.readTimeout`）从未触发。
2. 按 URL 聚合 `tool.call done … tool=browser_navigate durationMs`：慢导航**只**发生在 `/ec/dp/*`，且按轮次全有或全无 —— 端口 17373（r4）20/20 次约 32 s、53522（r5）20/20、2747 20/20、48129 6/6；其余轮次 0/20、中位数 2.4–5 s。同一轮内 `htmlsnapshot-test/news|seo|jobs` 始终 2.5 s 左右。
3. `/ec/dp` 是唯一引用站外资源的夹具页：`HtmlRenderer.productImage()` 对 `image` 为 `/ec/static/img/placeholder.png` 的商品回落成 `https://picsum.photos/seed/<hash>/200/140`，而 `mock-amazon/data/products.json` 里**所有**商品都是 placeholder ⇒ 每个详情页都带一张外链图片。
4. 受控复核（本机，2026-12-25 21:55）：同一个本地页面 `goto` 4.3 s / 1.4 s；仅额外加一个 `<img src="http://10.255.255.1/x.png">`（不可路由地址）后变成 22.3 s，同 URL 复访 22.2 s，后端日志无任何告警。⇒ 一个挂住的子资源即可让导航多花 20–30 s。

机制：图片是子资源，`document.readyState` 在图片请求结束前一直是 `loading`；两个等待者都以 `complete` 为判据、上限 30 s——[Browser4WebDriver.kt#L2511](file:///d:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-browser/src/main/kotlin/ai/platon/pulsar/chrome/Browser4WebDriver.kt#L2511) 的 `waitForNavigationSettled` 与 [AgentToolManager.kt#L1193](file:///d:/workspace/Browser4/Browser4-4.17/browser4-agentic/src/main/kotlin/ai/platon/pulsar/agentic/tools/AgentToolManager.kt#L1193) 的 `onDidNavigate`。图片最终失败（Windows 连接超时约 21 s，picsum 还有 CDN 跳转，实测 28–30 s）后 readyState 才变成 `complete`，所以大多数慢导航**不打 WARN**；日志里 3 条 `document never became ready`（16:45:59、17:36:40、17:37:13）是极少数超过 30 s 上限的情形。

补充结论：

- r4/r5 的 Chrome 数字取决于当时的外网可达性（现测 `https://picsum.photos/...` 200 / 3.3 s，已无法复现），与轮次累加无关；同日志里 moli 的 `/ec/dp` 导航始终约 2.4 s，说明两引擎对「图片未就绪」的 readyState 语义不同，不是 Chrome 性能退化。
- 原文 §7.3 中「更像 base 库对失效上下文的 CDP 传输超时」的推测不成立，需要按本节修正。

修复方向（待批准）：

| # | 改动 | 效果 | 风险 |
|---|---|---|---|
| A | `HtmlRenderer.productImage()` 不再回落 picsum，改用本地 `/ec/static/img/placeholder.png`（MockSite 与夹具共用同一渲染器，一并生效） | 夹具页零外网依赖，测试结果与出网状态解耦 | 极低；仅夹具/展示页外观 |
| B | `onDidNavigate` / `waitForNavigationSettled` 把 `readyState == "interactive"` 也视为就绪（文档已解析），保留 body 等待与 DOM-quiet | 任意「慢图片/字体/CSS」不再给每次导航加 20–30 s | 中：对所有 `navigate` 生效，属行为变更，需单独审查 |
| C | 把「不可达图片」页面加进 e2e 夹具，作为导航耗时回归用例（对应 AGENTS.md 真实页面测试门禁） | 锁定 B 的行为 | 低 |

### 7.5 修复实施与验证（2026-12-25 23:2x）

A、B、C 全部落地。

| # | 实施 | 文件 |
|---|---|---|
| A | 商品图回落改为本地 `/ec/static/img/placeholder.png`，同时去掉「placeholder 也回落」的过滤（商品本来就用这张图）；`ListPageRenderer.resolveImage` 同改，夹具页零外网依赖 | [HtmlRenderer.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-tests/pulsar-tests-common/src/main/kotlin/ai/platon/pulsar/test/server/ec/HtmlRenderer.kt#L89-L103)、[EcControllers.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-tests/pulsar-tests-common/src/main/kotlin/ai/platon/pulsar/test/server/ec/EcControllers.kt#L106-L117)、[ec/README.md](file:///d:/workspace/Browser4/Browser4-4.17/browser4-tests/pulsar-tests-common/src/main/kotlin/ai/platon/pulsar/test/server/ec/README.md#L338-L342) |
| B | 三处等待者都把 `interactive` 视为就绪（`complete` 仍优先立即返回）：规范实现 `waitForNavigationSettled`、legacy 回退 `waitForPotentialNavigation`、`onDidNavigate`；仅在 `interactive` 时打一条 debug（不再 WARN，因其已不是导航失败）；body 等待与 DOM-quiet 保留 | [Browser4WebDriver.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-browser/src/main/kotlin/ai/platon/pulsar/chrome/Browser4WebDriver.kt#L2511-L2602)、[BrowserTabToolExecutor.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-agentic/src/main/kotlin/ai/platon/pulsar/agentic/tools/builtin/BrowserTabToolExecutor.kt#L1220-L1311)、[AgentToolManager.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-agentic/src/main/kotlin/ai/platon/pulsar/agentic/tools/AgentToolManager.kt#L1193-L1240) |
| C | 新增夹具页 `static/b4/navigation-readiness-fixture.html` + MockSite 端 `/__probe/slow-resource?delayMs=`（把请求挂住返回 PNG，故意不声明 `produces`，否则 `<img>` 的 `Accept` 会拿到 406 而永挂不住）+ `TestUrls.MOCK_PENDING_SUBRESOURCE_URL` + 真机用例 `NavigationReadinessE2ETest` | [navigation-readiness-fixture.html](file:///d:/workspace/Browser4/Browser4-4.17/browser4-tests/pulsar-tests-common/src/main/resources/static/b4/navigation-readiness-fixture.html)、[ConcurrencyProbeController.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-tests/pulsar-tests-common/src/main/kotlin/ai/platon/pulsar/test/server/ConcurrencyProbeController.kt#L100-L123)、[TestUrls.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-tests/pulsar-tests-common/src/main/kotlin/ai/platon/pulsar/test/TestUrls.kt#L35-L41)、[NavigationReadinessE2ETest.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-tests/browser4-rest-tests/src/test/kotlin/ai/platon/pulsar/rest/api/controller/NavigationReadinessE2ETest.kt) |

验证（最小范围，未跑全量）：

- `BrowserTabToolExecutorTest`：84/84 通过；新增用例「navigate treats a parsed document as ready while a sub-resource is still pending」1.26 s（旧逻辑在此输入上会空转 30 s）。
- `NavigationReadinessE2ETest`（真机 Chrome，`-pl browser4-tests/browser4-rest-tests -am -Dtest=...`）：`tests=2, failures=0, errors=0`；同 session 内先访问普通页预热，随后导航到「挂住一张图」的页面 **1448 ms** 返回（冷启动那次同路径导航 7028 ms 含浏览器启动）；用例同时断言导航后 `document.title`/body 可读、`document.readyState != "complete"`、`#pending-image` 仍未加载，即确实在「子资源未完成」状态下判定就绪。
- 全量编译（`compile test-compile`）通过。

后续影响：B 是全球导航行为变更（对本仓库所有 `navigate`/`reload`/`goBack` 生效），副作用是「图片/CSS 尚未到位即返回」——`waitForDomQuiet` 仍会在签名变化时继续等，最多 `browser.navigation.settle.ms`（默认 1 s）；截图类用例若依赖图片完全加载，应显式等待。§7.3 的 P2/P3/P4/L5 重跑阻塞项已解除（余额：fair 采样器对 Chrome 的进程归属/采样频率）。

---

## 8. 复查记录（2026-12-26 00:3x）

复查对象：工作区未提交改动（A/B/C 三组）。结论：**阻塞项 1（`browser_navigate` ~30 s 卡顿）已修复并复验通过；阻塞项 2（fair 采样器 Chrome RSS 归属）并未修复，本次定位到根因**。

### 8.1 阻塞项 1：已修复并复验

| 项 | 结果 | 证据 |
|---|---|---|
| 改动范围 | 与 §7.5 描述一致，含 `waitForNavigationSettled` / `waitForPotentialNavigation` / `onDidNavigate` 三处、夹具 `html` 与 `/__probe/slow-resource`、`TestUrls`、`HtmlRenderer`/`ListPageRenderer` 本地图、`NavigationReadinessE2ETest` | `git diff --stat`（10 个已改文件 + 2 个未跟踪文件） |
| 单测 | `BrowserTabToolExecutorTest` 84/84，0 fail / 0 error；含新增「interactive 视为就绪」用例 | `mvnw -pl browser4-agentic -am test -Dtest=BrowserTabToolExecutorTest` |
| 真机 E2E（Chrome） | `NavigationReadinessE2ETest` 2/2，0 fail / 0 error；后端日志 `browser_navigate durationMs=1437`（挂住 30 s 图片的页面），随后 `document.title` / `readyState != "complete"` / `#pending-image` 未完成断言全过 | `mvnw -pl browser4-tests/browser4-rest-tests -am test -Dtest=NavigationReadinessE2ETest -DrunRestTests=true`（内嵌 MockSite 随机端口，已重新编译 `pulsar-tests-common`） |
| 编译 | `-am` 全链编译通过（`Browser4 Boot/Rest/Rest Tests` 23/23 模块） | 同上 `/tmp` 日志 |

复查意见（非阻塞）：

- `static/ec/static/img/placeholder.png` 是仓库里的 **0 字节**文件（blob `e69de29`）。A 修复后 `/ec/dp` 商品图是坏图（无外网依赖，但不是有效 PNG），`slow-resource` 也返回 0 字节 body。现有 fair 用例只断言 `src` 非空（`HtmlSnapshotScenariosE2ETest#288`），不阻塞；建议补一张 1×1 真 PNG，或把「坏图」写进已知影响。
- 「`interactive` 即就绪」是全局导航语义变更：导航返回时图片/字体可能未到位；依赖图片完整加载的截图类用例需显式等待（§7.5 已注明）。

### 8.2 阻塞项 2：未修复，根因已定位

- 事实：`bin/tests/moli/run-fair-comparison.ps1` 与 `bin/tests/lightpanda/run-fair-comparison.ps1` 的 `Start-MemorySampler` 自 `d920e0b627` 后**没有任何改动**（`git status bin/tests` 为空），p2-moli-a 的 5 个 Chrome 轮 CSV 仍只有 2–6 行、2–3 进程、11–27 MiB（r5 偶然抓到 1 次 12 进程 / 798.9 MiB）。
- 复现方法：用与 `Start-MemorySampler` 同构的诊断循环（记录每 tick 的 `queryMs`、全部 `chrome.exe` 数、归属数、断链原因），在 `NavigationReadinessE2ETest`（Chrome 通道）运行期间采样。
- 诊断结果（443 tick）：
  - **不是采样频率问题**：单次 `Get-CimInstance Win32_Process` 330–470 ms，循环节拍正常（脚本里加 2 s 休眠后 ≈ 2.4 s/tick，与 moli 轮 102 样本/232 s 吻合）。
  - **是进程归属断链**：Chrome 运行期间每 tick 有 6–13 个 `chrome.exe`，`owned` 全程为 0。真实 browser 进程（pid 38756）的 `ParentProcessId=18608`，而 18608 正是 `DefaultBrowserFactory - Launching Chromium ... with pid 18608` 启动的进程——它在 1 s 内退出（Chrome 自身拉起了真实 browser 后退出），快照里已不存在 → 树回溯第 1 跳即断（`MISSING:18608`）。
  - 命令行规则也不命中：TEMPORARY profile 在 `%TEMP%\pulsar-pereg\context\groups\named\PULSAR_CHROME\cx.<uuid>`（`--user-data-dir=...`），既不含 `.browser4` 也不含 `$Out`。
  - moli 轮正常（单进程、parent 链完整），所以只有 Chrome 轮被饿死。

---

## 9. 后续任务计划（按序执行）

| # | 任务 | 动作 | 验收 |
|---|---|---|---|
| 1 | 修复 fair 采样器 Chrome 归属（两脚本同改） | `Start-MemorySampler` 增加归属规则并取并集：命令含 `--user-data-dir`（或 `--remote-debugging-port` / `--remote-debugging-pipe`）且进程 `CreationDate ≥ 轮次开始时间`；同时保留现有「rootPid 子孙」与 `.browser4` / `$Out` 标记规则。汇总结论处补自检：`memory.measuredRuns == Rounds`（现有）+ 每轮 `samples ≥ 阈值`（如 20），不满足时在 meta 标 `memoryAttribution=incomplete` 并告警 | 诊断循环在 Chrome 测试期 `owned > 0` 且 `browserProcs≥1`、`rendererProcs≥1`；单轮 fair 的 Chrome CSV 行数量级与 moli 相当（≥80 行、数百 MiB） |
| 2 | 重建 runtime bundle | `pwsh -NoProfile -File browser4-apps/browser4-bundle/build-runtime-bundle.ps1 -ShowMavenOutput`（内部 `mvn clean` 会清 `target/`：先把 `p2-moli-a` 产物与 `legacy-20261225` 归档到仓库外或 baselines）；核对 core/agentic/插件 jar mtime 与 hash | bundle 含本次 Kotlin 修复；后续 CLI/吞吐运行无旧 jar |
| 3 | 重启 MockSite | 当前 18080 的进程（14:40 启动）仍是旧 `pulsar-tests-common`，不带新 `HtmlRenderer`（已 curl 验证 `slow-resource`/夹具 `404`）；停掉后用 `pwsh -NoProfile -File bin/test.ps1 mock-site` 重启（勿用 `pwsh -File` 传 `-Dmock.site.port`） | `GET /__probe/slow-resource?delayMs=0` 200；`/ec/dp/*` 页面 `img src` 为 `/ec/static/img/placeholder.png` |
| 4 | P2 moli A 档（重跑） | `pwsh bin/tests/moli/run-fair-comparison.ps1 -Rounds 5 -Warmup 1 -Out target/comparison/p2-moli-a2` | Chrome 每轮 `samples≈100`、3+ 进程、数百 MiB；每轮 testSum 回到 r1–r3 水平（338–355 s）且 r4/r5 不再出现 21 次 30 s 导航；`extraMavenArgs` 为空 |
| 5 | P2 moli B 档 | 同上加 `-ExtraMavenArgs '-Dbrowser4.diagnosis=true,-Dbrowser4.diag.skipRpaWait=true'`（`-Out target/comparison/p2-moli-b2`） | `comparison-meta.json.extraMavenArgs` 与 `fair-metrics.md` 的 `Extra Maven args` 非空；两通道 `memory.measuredRuns==5` 且采样达标；B 档阈值以本档实测噪声带为准 |
| 6 | P2 lightpanda A/B | 先 `mvnw install -DskipTests -DrunRestTests=true` 一次，再 `run-fair-comparison.ps1 -Rounds 5 -Warmup 1 -ModuleOnly`（A、B 两档，各 5+1） | 同 P2 验收项；lightpanda WSL 内存口径仍走 `ps` 分支，需确认非空 |
| 7 | P3 B 档吞吐 + 噪声带 | 先 3–5 轮交替测噪声带（中位数/极差），再按 `-Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder moli-first|chrome-first -LoadOptions '-scrollCount 0 -requireNotBlank' -ServerOpts ...`（moli 加 `-Dmoli.block-private-networks=false`，lightpanda 去掉），两臂 ABBA | 差异超过噪声带才写结论；`jcmd` 回读开关生效；`-requireNotBlank` 保留 |
| 8 | P4 E 档并发梯度 | `4x8/32`、`4x4/16`、`4x2/8` 各一轮（`-Pages 160 -Waves 1`，E 档采样列已就绪） | 每档一行「页/分 + CPU 均/峰 + MockSite p50/p95/max + 在飞峰值 + requested/effective 形状」 |
| 9 | L5-a 真站探针 | Books / ScrapeMe / Quotes（`/js/`）各站两引擎：`probe-moli-tabs.ps1` / `probe-lightpanda-tabs.ps1 -Targets 1,2,4,8 -ContentSelector ... -Out target/probe/<engine>-tabs/<site>-20261226`；跑前先 curl 探活 | 每档 selector 命中 = N、空页 0、超时 0；403/429 单列「反爬拦截」不压测 |
| 10 | L5-b `-Site custom` 小批 | 每站 ≤8 页、并发 ≤4、两引擎交替（先 A 后 B / 先 B 后 A），`-Seeds` 显式 URL；遇 429/403 立即停站 | `seedSource` 与 `site: custom` 记录正确；lightpanda 不启 WSL relay |
| 11 | P5 归档与提交 | 产物归到 baselines（避免被 `mvn clean` 清掉）；更新方法论/README 口径；提交分组建议：`fix(navigate): treat parsed document as ready`（含单测/E2E/夹具）、`test(harness): fix fair sampler Chrome attribution`、`docs: next-round plan + §7–§9 record` | 方法论 §16 清单逐项勾选；数字均带层/档/形状/样本量/commit/dirty/日期/证据路径 |

遗留项（不在本轮执行，需单独立项）：

- moli `open_session` 扁平 `profileMode` 未被 MCP 层采用 → P1 遗留 CANDIDATE-FAIL（`CaptureIgnoreDomFeaturesE2ETest#captureDoesNotDisableFeatureComputationForLaterLoads`），属于产品侧路径差异，见 moli README 差异 #10。
- `placeholder.png` 是否补成有效 1×1 PNG（当前 0 字节，见 §8.1；§10.11 补充说明待办 #6 已补为有效 1×1 PNG）。
- ~~Chrome 腿裸 CDP 同构探针（C 档，方法论缺口 #2，本轮批准范围外）~~ → 已补，见 §10.21。
- 基线归档进仓库摘要（§4 建议项）与 JVM GC 采样（§2 P4 遗留）已补，见 §10.21。

---

## 10. 第二轮执行记录（2026-12-26）

前置（2026-12-26 00:45 前完成）：① `Start-MemorySampler` 两脚本加入第三条归属规则（命令行含 `--user-data-dir` 且 `CreationDate ≥ 本轮开始`，与本脚本子孙 / `.browser4` / `$Out` 标记取并集），并在每轮样本 `< 20` 时告警、`comparison-meta.json` 与 `fair-metrics.json` 增加 `memoryAttribution`（两通道均 `ok` 才算完整）；② 旧产物归档到 `C:\Users\pereg\.browser4\evidence\20261225`（`mvn clean` 前）；③ bundle 重建完成（zip `2026-12-26 00:37`，`lib/browser4-agentic-4.17.10-SNAPSHOT.jar` 00:36:32、`lib/browser4-browser-4.17.10-SNAPSHOT.jar` 00:35:54，moli/lightpanda 插件 jar 00:36:14–16）；④ MockSite 重启（00:41，端口 18080）：`/__probe/slow-resource?delayMs=0` → 200、`/b4/navigation-readiness-fixture.html` → 200、`/ec/dp/*` 首图 `src=/ec/static/img/placeholder.png`。

### 10.1 P2 L1a fair — moli A 档（`target/comparison/p2-moli-a2`）

配置：`-Rounds 5 -Warmup 1`，`extraMavenArgs=[]`，`memoryAttribution={chrome:ok, moli:ok}`。63 例 × 10 个测量轮全部 `executedTests=63, failedTests=0, exitCode=0`。

| 通道 | 每轮墙钟 (s) | 每轮 testSum (s) | 内存样本/轮 | 峰值 RSS (MiB) | 进程峰值 | renderer 峰值 (MiB) |
|---|---|---|---|---|---|---|
| chrome | 255.8–260.9 | 192.5–196.8 | 80–81 | 2641.8–2684.8 | 36–39 | 1240–1260 |
| moli | 230.9–242.0 | 166.1–175.1 | 68–73 | 184.9–199.2 | 3–4 | —（进程内渲染） |

结论：Chrome 中位和 193.73 s vs moli 170.43 s，**moli/Chrome = 0.88**，逐例 moli 更快 51 / Chrome 更快 1 / 持平 11；5/5 轮同侧（每轮 testSum 比值 0.848–0.899，满足 ≥4/5 稳定判据）。Chrome 轮无 30 s 导航卡顿，RSS 采样已覆盖完整进程树。

### 10.2 P2 L1a fair — moli B 档（`target/comparison/p2-moli-b2`）

配置：`-Rounds 5 -Warmup 1 -ExtraMavenArgs '-Dbrowser4.diagnosis=true,-Dbrowser4.diag.skipRpaWait=true'`；`comparison-meta.json.extraMavenArgs` 与 `fair-metrics.md` 的 `Extra Maven args` 均记录该开关；`memoryAttribution` 两通道 `ok`；63 例 × 10 轮全部成功。

| 通道 | 每轮墙钟 (s) | 每轮 testSum (s) | 内存样本/轮 | 峰值 RSS (MiB) | 进程峰值 |
|---|---|---|---|---|---|
| chrome | 255.0–261.2 | 190.3–195.5 | 78–79 | 2660.7–2676.4 | 36 |
| moli | 229.0–238.3 | 163.3–166.8 | 65–69 | 188.5–222.0 | 3–4 |

结论：Chrome 中位和 192.65 s vs moli 163.62 s，**moli/Chrome = 0.849**，逐例 moli 更快 57 / Chrome 更快 0 / 持平 6；5/5 轮同侧（每轮 testSum 比值 0.843–0.865）。与 A 档同向且略增大：去等待主要压缩 moli 侧（170.43 → 163.62 s），Chrome 侧基本不变（193.73 → 192.65 s）。B 档阈值须以 B 档自身噪声带（每轮 0.843–0.865）为准，不沿用 A 档数值。

### 10.3 P2 L1a fair — lightpanda A 档（`target/comparison/p2-lightpanda-a2`）

配置：`-Rounds 5 -Warmup 1 -ModuleOnly`（`~/.m2` 中 `browser4-agentic/browser4-browser/pulsar-tests-common` 为 2026-12-26 00:35–00:36 重建产物），MockSite 复用 18080；`extraMavenArgs=[]`，`memoryAttribution={chrome:ok, lightpanda:ok}`。

| 通道 | 每轮墙钟 (s) | 每轮 testSum (s) | 内存样本/轮 | 峰值 RSS (MiB) | 进程峰值 |
|---|---|---|---|---|---|
| chrome | 214.5–227.7 | 197.9–213.3 | 79–84 | 2664.6–2668.8 | 36–41 |
| lightpanda | 226.4–258.1 | 210.6→241.7（逐轮上升） | 108–123 | 234.5→597.8（逐轮上升） | 6→16 |

结论：Chrome 中位和 205.12 s vs lightpanda 225.15 s，**lightpanda/Chrome = 1.098**（落在持平带 0.90–1.10 上沿，偏 Chrome 略快）；逐例 lightpanda 更快 18 / Chrome 更快 10 / 持平 35；逐轮 testSum 比值 1.048、1.067、1.100、1.130、1.133（后两轮进入 >1.10，不同侧，不满足稳定判据）。

注意：lightpanda 侧存在轮内累积现象（峰值进程 6→8→10→13→16，峰值 RSS 234.5→597.8 MiB，墙钟 226.4→258.1 s），运行结束后 WSL 内无残留 `lightpanda serve`；`CANDIDATE-FAIL` 2 例为已知能力边界 `testFrameSwitchTools`（iframe #12）、`testMouseDialogAndTabCommands`（dialog #13）。该累积是否影响 B 档与吞吐结论需在后续轮次观察，建议另立任务检查 WSL 内 lightpanda 进程回收。

### 10.4 P2 L1a fair — lightpanda B 档（`target/comparison/p2-lightpanda-b2`）

配置：`-Rounds 5 -Warmup 1 -ModuleOnly -ExtraMavenArgs '-Dbrowser4.diagnosis=true,-Dbrowser4.diag.skipRpaWait=true'`；`extraMavenArgs` 与 `fair-metrics.md` 已记录；`memoryAttribution` 两通道 `ok`；63 例 × 10 轮全部执行，lightpanda 每轮 2 例已知能力缺口失败（#12/#13）。

| 通道 | 每轮墙钟 (s) | 每轮 testSum (s) | 内存样本/轮 | 峰值 RSS (MiB) | 进程峰值 |
|---|---|---|---|---|---|
| chrome | 229.7–247.1 | 213.8–231.5 | 87–91 | 2655.0–2672.9 | 36–37 |
| lightpanda | 251.5–262.3 | 236.5–246.1 | 120–125 | 233.4→640.2（逐轮上升） | 6→18 |

结论：Chrome 中位和 218.53 s vs lightpanda 239.74 s，**lightpanda/Chrome = 1.097**（与 A 档 1.098 同向，仍处 0.90–1.10 持平带上沿）；逐例 lightpanda 更快 10 / Chrome 更快 14 / 持平 39；逐轮 testSum 比值 1.100、1.106、1.120、1.076、1.063（3 轮 >1.10、2 轮在带内，方向不一致）。lightpanda 轮内累积（进程 6→18、RSS 233→640 MiB）在 B 档复现，且 B 档下更陡，疑与进程回收延迟有关，非采样误差（归属 `ok`、样本 120–125/轮）。

### 10.5 P3 前置阻塞项：moli 并发建 context 时单 socket 控制 RPC 挂起（2026-12-26 10:1x–10:5x，已修复）

**症状**：第一轮 P3 moli（`-Arm both -Pages 160 -Concurrency 160 -Waves 1`，B 档诊断开关）在 warm-up 阶段随机挂起——只拉起 1 个 moli 进程，32 个 warm-up 任务 26–27 个 processing 十几秒后以 request timeout (2m22s) 失败、其余 queued；`swarm list` 显示 `22–27 failed, 5–10 queued`。旧 bundle（00:37）上 6 次 moli 臂尝试中 4 次挂起（`p3-moli-b-r2-cf` chrome-first、`p3-moli-b-m2`、`p3-moli-b-m3`、`p3-moli-b-m3b`），2 次成功（`p3-moli-b-r1-mf`、`p3-moli-b-m2b`）。曾怀疑是持久化 context profile 被 Chrome 用过导致，但清空 `app-data/tmp/browser4-pereg/context/groups/default/PULSAR_CHROME` 后 m3b 仍挂起，**证伪**；引擎本身健康（`curl 127.0.0.1:<port>/json/version` 正常返回、`/json/list` 5 个 about:blank、引擎 console log `protocol server listening` 无异常）。

**根因（`jcmd <backend-pid> Thread.print` 三次取证：`m2-threads.txt`、`m3-threads.txt`、`f4-threads.txt`）**：
- 21 个 `DefaultDispatcher-worker-*` 中 19 个 `BLOCKED` 在 `LoadingWebDriverPool.resourceSafeCreateDriverIfNecessary(LoadingWebDriverPool.kt:610)` 等 `DefaultBrowserManager` 监视器（`- waiting to lock <...DefaultBrowserManager>`）。
- 持锁者是创建首个 context 的 worker：栈为 `BlockingCoroutine.joinBlocking` ← `SingleSocketCdpChannelRpc.command` ← `SingleSocketChromeService.browserCommand(267)` ← `listTabs(138)`/`createDevTools0(244)` ← `PulsarBrowser.createTab/newDriver`（持 `PulsarBrowser` + `DefaultBrowserManager` 监视器）。此时 `ChannelRpc.command` 原实现是 `runBlocking(Dispatchers.IO) { channel.send(payload) }`。
- 引擎 watcher 线程 `browser4-engine-watch-moli-<pid>` 同样停在 `command` 的 `runBlocking`（由 `NonChromiumBrowser.probeLostSession(172)` 触发），说明不是单点。
- 全 dump 中没有任何线程停在 `JdkWebSocketTransport.send`/`sendText`：挂起发生在协程调度层而非 socket 写。

**修复（2 处，仅协议模块 `browser4-core/browser4-protocol/.../attach/single/`）**：
1. `SingleSocketCdpChannelRpc.kt`：`runBlocking(Dispatchers.IO) { channel.send(payload) }` → `runBlocking { channel.send(payload) }`（去掉 `Dispatchers` 导入）。原实现从 `DefaultDispatcher` worker 内再向同一调度器派发任务，而该 worker 正持 `DefaultBrowserManager` 监视器、其余 worker 全在等它，形成调度器层面的自锁；`JdkWebSocketTransport` 本身不需要 dispatcher，改后走调用线程的 `BlockingEventLoop` 内联执行。
2. `SingleSocketCdpTransport.kt`（`JdkWebSocketTransport`）：`sendLock` 由 `kotlinx.coroutines.sync.Mutex` 改为普通 monitor（`Any()` + `synchronized`）。`send()` 全程只有阻塞的 `sendText(...).get(20s)`，用可挂起的 Mutex 在协程挂起后线程栈与持有者均不可见；monitor 等待在 thread dump 可见，且等待时间受 `.get(20s)` 上界约束。

**验证**：
- 单测：`mvnw -pl browser4-core/browser4-protocol test -Dtest=JdkWebSocketTransportTest,SingleSocketChromeServiceTest,SingleSocketCdpMuxTest,SingleSocketCdpConnectorTest` 通过（两次修复后各跑一次；`concurrentSendsAreSerialized` 仍只允许 1 个在飞 sendText）。
- 重建：`browser4-protocol` `mvn install`（10:23、10:54）→ `build-runtime-bundle.ps1 -SkipMavenInstall`（zip `10:24:59`、`10:55:00`）。
- 行为：修复 1 后同一 backend 内 chrome→moli 顺序可正常建 4 个 moli 进程（旧 bundle 上必挂）；但 `f4`（moli-first）仍复现一次挂起（在 `createDevTools0` 的 `Target.attachToTarget`），促成修复 2。修复 2 后 `g1b`（moli-first）与 `g2`（chrome-first）两臂均 160/160 完成。
- 口径影响：§10.1–10.4 的 P2 结果采集于 00:37 bundle（修复前）；两处修复只影响单 socket 控制 RPC 的发送桥接（moli/lightpanda 共用），不改页面加载/渲染路径；`g1`（`p3-moli-b-g1-mf`）因 Chrome 臂 24 页 `status 408 (empty page content)` 失败（`-requireNotBlank` 生效；moli 160/160）判为无效轮，重跑为 `g1b`。P3 采样全部在 10:55 bundle 上重采，前序修复前样本（`p3-moli-b-r1-mf`、`p3-moli-b-c2`、`p3-moli-b-m2b`、`f1–f3`）只作诊断、不计入正式结论。

### 10.6 P3 L3 B 档吞吐 + 噪声带 — moli vs Chrome（`target/throughput/p3-moli-b-g1b-mf`、`g2-cf`、`g3-cf`、`g4-mf`）

> ⚠ `页/分` 是臂墙钟（含引擎启动），按 §10.24 口径不可跨臂直接比较；跨引擎请用同批任务时间戳重建的 `Starts/s` / `Task span`（四轮 `Starts/s`：moli 6.67 / 6.96 / 6.40 / 6.67 vs Chrome 8.00 / 7.27 / 7.62 / 7.62，moli 低 4–17%）。本节归档运行的任务时间戳峰值 = 32/32（采样 `In-flight peak` 32–33），未受 §10.23 的提交节拍缺陷影响；公平条件（同一 `-Arm both` 调用、两序交换）复测见 §10.24。

配置：`-Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -LoadOptions '-scrollCount 0 -requireNotBlank' -ServerOpts '-Dmoli.block-private-networks=false -Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true'`；backend 每次调用重启并由脚本 `jcmd` 回读开关；commit `c79517a8b3` dirty；bundle zip `2026-12-26 10:55:00`；4 轮 ABBA（moli-first / chrome-first / chrome-first / moli-first）。每轮两臂均 160/160 ok、0 failed、0 unaccounted；请求形状 4×8=32 在飞（`In-flight peak` 32–33）。

| 轮次 | 顺序 | moli 页/分（墙钟 s） | Chrome 页/分（墙钟 s） | moli/Chrome | moli task span (s) | Chrome task span (s) |
|---|---|---|---|---|---|---|
| g1b | moli-first | 283.2（33.9） | 298.1（32.2） | 0.950 | 28 | 25 |
| g2 | chrome-first | 275.1（34.9） | 292.7（32.8） | 0.940 | 28 | 27 |
| g3 | chrome-first | 284.0（33.8） | 294.5（32.6） | 0.964 | 29 | 26 |
| g4 | moli-first | 285.7（33.6） | 275.9（34.8） | 1.036 | 29 | 26 |

（g4 Chrome task span 以该轮 `throughput.md` 为准；样本 4 轮/臂。）

**噪声带（本轮 B 档实测，中位数 / 极差）**：Chrome 275.9–298.1 页/分，中位 293.6，极差 8.1%；moli 275.1–285.7 页/分，中位 283.6，极差 3.9%；逐轮比值 moli/Chrome：0.940、0.950、0.964、1.036，中位 **0.957**，全距 10.1%（极差比）。**判定：四轮比值均落在自测噪声带内（中位 moli 比 Chrome 快约 4%，未超过 Chrome 极差 8.1%），B 档 4×8、160 页单波下两引擎吞吐无显著差异；不得换算成单页时延，也不与 A 档/公平计时数字并列。**

资源与 E 档采样（同一轮内，`throughput.json` 字段）：

| 轮次 | 臂 | 峰值 RSS MiB | 均值 RSS MiB | 进程峰值 | 整机 CPU 峰值/均值 % | 后端 JVM CPU 峰值/均值 % | MockSite p50/p95/max ms |
|---|---|---|---|---|---|---|---|
| g1b | chrome | 17163.9 | 11937.7 | 250 | 58 / 41.4 | 214 / 79.4 | 1.3 / 3.4 / 95.4 |
| g1b | moli | 885.8 | 806.3 | 4 | 59 / 46.1 | 190 / 120.0 | 1.1 / 2.1 / 81.0 |
| g2 | chrome | 17196.5 | 12540.5 | 251 | 62 / 45.2 | 188 / 91.8 | 1.2 / 2.4 / 85.2 |
| g2 | moli | 852.9 | 779.7 | 4 | 68 / 48.0 | 172 / 82.1 | 1.0 / 2.0 / 74.4 |
| g3 | chrome | 17060.0 | 11627.9 | 249 | 59 / 46.9 | 227 / 125.5 | 1.3 / 2.4 / 70.4 |
| g3 | moli | 896.6 | 797.2 | 4 | 56 / 44.6 | 260 / 127.6 | 1.2 / 2.2 / 77.2 |
| g4 | chrome | 16878.8 | 11743.6 | 251 | 75 / 49.3 | 182 / 87.0 | 1.4 / 2.2 / 68.3 |
| g4 | moli | 899.2 | 809.2 | 4 | 57 / 43.3 | 240 / 133.0 | 1.1 / 22.3 / 63.9 |

备注：① 整机 CPU 峰值仅 56–75%，未饱和；MockSite p50 约 1 ms（p95 2–3 ms，p99 级偶发 60–95 ms），MockSite 不是瓶颈；后端 JVM CPU 均值 80–133%（多核）。② Chrome 峰值 RSS ~17 GB、进程峰值 ~250 来自 B 档高速翻页下短暂存在的 renderer 进程群（均值 11.6–12.5 GB），moli 4 进程 ~0.9 GB。③ Chrome 臂在 g1（`p3-moli-b-g1-mf`）出现过 24 页 `Page fetch failed with status 408 (empty page content)`（`-requireNotBlank` 生效），该轮判无效。

### 10.7 P3 L3 B 档吞吐 + 噪声带 — lightpanda vs Chrome（`target/throughput/p3-lp-b-h1-lpf`、`h2-cf`、`h3-cf`、`h4-lpf`）

> ⚠ `页/分` 是臂墙钟（含引擎启动），不可跨臂直接比较。同批任务时间戳重建的 `Starts/s`：lightpanda 9.41 / 9.41 / 10.00 / 9.41 vs Chrome 7.27 / 7.62 / 7.27 / 7.62（lp 快 23–38%，与表中 `页/分` 比值 1.13–1.29 同向）。本节归档运行的任务时间戳峰值 = 32/32（采样峰值 32–34），未受 §10.23 的提交节拍缺陷影响；公平条件复测见 §10.24。

配置：`-Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder lightpanda-first|chrome-first -LoadOptions '-scrollCount 0 -requireNotBlank' -ServerOpts '-Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true'`；backend 每次重启并 `jcmd` 回读；bundle zip `2026-12-26 10:55:00`；4 轮 ABBA（lp-first / chrome-first / chrome-first / lp-first）。每轮两臂 160/160 ok、0 failed、0 unaccounted；形状 4×8=32 在飞（峰值 32–34）。

| 轮次 | 顺序 | lightpanda 页/分（墙钟 s） | Chrome 页/分（墙钟 s） | lp/Chrome | lp task span (s) | Chrome task span (s) |
|---|---|---|---|---|---|---|
| h1 | lightpanda-first | 354.2（27.1） | 280.7（34.2） | 1.262 | 20 | 26 |
| h2 | chrome-first | 375.0（25.6） | 290.0（33.1） | 1.293 | 20 | 28 |
| h3 | chrome-first | 370.7（25.9） | 289.2（33.2） | 1.282 | 19 | 27 |
| h4 | lightpanda-first | 365.0（26.3） | 323.2（29.7） | 1.129 | 20 | 25 |

**噪声带（本轮 B 档实测）**：lightpanda 354.2–375.0 页/分，中位 367.9，极差 5.7%；Chrome 280.7–323.2 页/分，中位 289.6，极差 15.1%；逐轮比值 lp/Chrome：1.129、1.262、1.282、1.293，中位 **1.272**。**判定：4/4 轮同侧且逐轮比值均 > 1.10、最小值 1.129 也高于两侧噪声带（lp 5.7% / Chrome 15.1%），B 档 4×8、160 页单波下 lightpanda 吞吐高于 Chrome，中位约 +27%（task span 19–20 s vs 25–28 s）。** 仍属同档同形状单次运行内比较，不得换算成单页时延或与 A 档并列。

资源与 E 档采样：

| 轮次 | 臂 | 峰值 RSS MiB | 均值 RSS MiB | 进程峰值 | 整机 CPU 峰值/均值 % | 后端 JVM CPU 峰值/均值 % | MockSite p50/p95/max ms |
|---|---|---|---|---|---|---|---|
| h1 | chrome | 17040.5 | 12165.2 | 248 | 68 / 53.0 | 133 / 76.4 | 1.4 / 2.2 / 68.4 |
| h1 | lightpanda | 335.6 | 319.3 | 4 | 61 / 39.8 | 169 / 76.4 | 1.3 / 1.9 / 86.3 |
| h2 | chrome | 17054.0 | 11539.0 | 248 | 63 / 40.4 | 281 / 106.0 | 1.0 / 2.2 / 103.4 |
| h2 | lightpanda | 339.9 | 318.9 | 4 | 52 / 34.6 | 352 / 123.4 | 1.1 / 2.5 / 75.8 |
| h3 | chrome | 17081.1 | 11529.7 | 249 | 65 / 45.4 | 160 / 89.6 | 1.1 / 2.3 / 85.4 |
| h3 | lightpanda | 336.2 | 319.7 | 4 | 48 / 34.7 | 315 / 99.4 | 1.3 / 2.1 / 66.3 |
| h4 | chrome | 16934.7 | 11498.3 | 247 | 61 / 46.4 | 162 / 93.8 | 1.3 / 2.1 / 83.1 |
| h4 | lightpanda | 337.0 | 318.7 | 4 | 48 / 33.2 | 236 / 116.8 | 1.3 / 2.7 / 67.4 |

备注：① lightpanda 单波内进程 4 个、RSS 稳定在 ~319–340 MiB，未复现公平计时多轮串行时的轮内累积（该累积是跨轮/多 session 现象，另行跟踪）。② 整机 CPU 峰值 48–68%，MockSite 延迟正常；后端 JVM CPU 在 lightpanda 臂偏高（均值 76–123%、峰值最高 352%），与 lightpanda 吞吐更高（单位时间更多页面经后端）方向一致。③ 两引擎的 Chrome 基线（g 系列 vs h 系列）处于同一水平（275.9–298.1 vs 280.7–323.2 页/分）。

### 10.8 P4 E 档并发梯度（MockSite，B 档诊断开关，`-Pages 160 -Concurrency 160 -Waves 1`，固定 160 页单波，改变 `-ChromeTabs` 得到 4×2=8 / 4×4=16 / 4×8=32 在飞）

> ⚠ 三档在飞由归档 `*-wave-01-list.txt` 任务时间戳重建的峰值为 8/8、16/16、32/32（与采样峰值 8/16/32–34 一致），即真的达到了请求并发，未受 §10.23 提交节拍缺陷影响；`吞吐随并发上升` 的梯度成立。跨引擎比较仍须用 `Starts/s` / `Task span`，不用含臂启动的 `页/分`（墙钟，同引擎跨档可比、跨引擎不可比）。

| 在飞 / 形状 | 运行目录 | Chrome 页/分 | moli 页/分 | moli/Chrome | Chrome CPU 峰/均 % | Chrome 后端 CPU 峰/均 % | moli CPU 峰/均 % | moli 后端 CPU 峰/均 % | MockSite p50/p95 ms（chrome / moli） |
|---|---|---|---|---|---|---|---|---|---|
| 8 / 4×2 | `target/throughput/p4-moli-b-t2` | 126.8 | 114.6 | 0.904 | 60 / 28.9 | 101 / 47.4 | 45 / 25.6 | 123 / 49.4 | 1.0/1.5 / 1.1/2.4 |
| 16 / 4×4 | `target/throughput/p4-moli-b-t4` | 215.7 | 197.1 | 0.914 | 69 / 41.4 | 106 / 45.6 | 57 / 35.4 | 149 / 82.5 | 1.5/1.9 / 1.1/2.0 |
| 32 / 4×8 | g1b–g4（§10.6） | 293.6（中位） | 283.6（中位） | 0.957（中位比） | 58–75 / 41–49 | 182–227 / 79–126 | 56–68 / 43–48 | 172–260 / 82–133 | 1.2–1.4 / 2.2–22.3 |

| 在飞 / 形状 | 运行目录 | Chrome 页/分 | lightpanda 页/分 | lp/Chrome | Chrome CPU 峰/均 % | Chrome 后端 CPU 峰/均 % | lp CPU 峰/均 % | lp 后端 CPU 峰/均 % | MockSite p50/p95 ms（chrome / lp） |
|---|---|---|---|---|---|---|---|---|---|
| 8 / 4×2 | `target/throughput/p4-lp-b-t2` | 126.3 | 126.0 | 0.998 | 53 / 30.3 | 129 / 49.6 | 47 / 28.6 | 263 / 57.5 | 1.1/2.0 / 0.9/1.6 |
| 16 / 4×4 | `target/throughput/p4-lp-b-t4` | 223.3 | 234.1 | 1.048 | 65 / 37.6 | 201 / 109.8 | 47 / 24.2 | 218 / 104.9 | 1.3/3.7 / 1.0/1.7 |
| 32 / 4×8 | h1–h4（§10.7） | 289.6（中位） | 367.9（中位） | 1.270（中位比） | 61–68 / 40–53 | 133–281 / 76–106 | 48–61 / 33–40 | 169–352 / 76–123 | 1.0–1.4 / 1.9–2.7（两臂相近） |

全部轮次两臂均 160/160 ok、0 failed、0 unaccounted；峰值在飞等于请求值（8/16/32，个别轮采样多 1–2 个）。

**判定**：① 8→16→32 在飞，三个引擎吞吐都近似随并发上升但增速递减（Chrome 126.8→215.7→293.6，×1.70→×1.36；moli 114.6→197.1→283.6，×1.72→×1.44；lightpanda 126.0→234.1→367.9，×1.86→×1.57）；② 整机 CPU 峰值全程 45–75%，从未接近饱和；MockSite p50 约 1 ms；③ 因此 32 在飞下 moli/Chrome「无显著差异」**不是**共同撞上整机硬件天花板，而是并发-单页时延权衡区（160 页/32 在飞 = 5 批，墙钟 33 s ≈ 6.6 s/页；16 在飞时 4.3 s/页；8 在飞时 3.8 s/页），每个额外在飞页在更高并发下变慢，受限的是页面加载/后端链路的并发扩展效率；lightpanda 在 32 在飞下的优势（1.27×）在 16、8 在飞时收敛到 1.05×、1.00×，说明它的优势来自高并发下的扩展性而非单页常数。④ moli 在 8/16/32 在飞下均比 Chrome 低 4–10%（0.904 / 0.914 / 0.957），方向一致。

### 10.9 L5 真实外部站点（2026-12-26 12:0x–12:3x）

跑前连通性（宿主机 + WSL `curl`，三个站点均 200，WSL 到三站 ~0.85–1.5 s）：`books.toscrape.com/`、`scrapeme.live/shop/`、`quotes.toscrape.com/js/`。探活时发现 scrapeme.live 现为静态归档式链接（`page/2/index.html`、`Bulbasaur/index.html`），已按实际 href 验证 URL（见 `target/seeds/*-4.txt`）。

**L5-a 裸 CDP 探针**（`-Targets 1,2,4,8`，产物 `target/probe/<engine>-tabs/<site>-20261226-n148/tabs.{json,md}`）。判据：每档内容命中 = N、空页 0、超时 0；本轮无 403/429。探针耗时仅记录，**不用于引擎排名**。

| 站点（内容 selector） | 引擎 | N=1 | N=2 | N=4 | N=8 | 空页/超时 |
|---|---|---|---|---|---|---|
| books.toscrape.com（`.product_pod`） | moli | 1/1，p50 0.79 s，RSS 51 MiB | 2/2，0.34 s，57 MiB | 4/4，0.37 s，65 MiB | 8/8，0.44 s（p90 0.55），82 MiB | 0 / 0 |
| books.toscrape.com（`.product_pod`） | lightpanda | 1/1，17.75 s，26 MiB | 2/2，17.95 s，31 MiB | 4/4，20.38 s，32 MiB | 8/8，22.83 s（p90 25.35），34 MiB | 0 / 0 |
| scrapeme.live/shop/（`li.product`） | moli | 1/1，3.31 s，72 MiB | 2/2，3.75 s，87 MiB | 4/4，6.47 s，113 MiB | 8/8，11.16 s（p90 12.01），163 MiB | 0 / 0 |
| scrapeme.live/shop/（`li.product`） | lightpanda | 1/1，2.95 s，33 MiB | 2/2，3.71 s，35 MiB | 4/4，4.53 s，37 MiB | 8/8，8.64 s（p90 10.22），40 MiB | 0 / 0 |
| quotes.toscrape.com/js/（`div.quote`，客户端渲染） | moli | 1/1，1.60 s，59 MiB | 2/2，0.81 s，66 MiB | 4/4，0.79 s，76 MiB | 8/8，1.07 s（p90 1.08），97 MiB | 0 / 0 |
| quotes.toscrape.com/js/（`div.quote`，客户端渲染） | lightpanda | 1/1，1.61 s，29 MiB | 2/2，2.10 s，30 MiB | 4/4，3.21 s，32 MiB | 8/8，6.56 s（p90 7.10），33 MiB | 0 / 0 |

备注：① 功能结论：两引擎在 3 站 × 4 档全部 `content=N/N`、`empty=0`；`/js/` 客户端渲染页两引擎都能命中 `div.quote`。② `books.toscrape.com` 上 lightpanda 探针单页 17.8–22.8 s，而 WSL `curl` 到该站仅 1.3–1.5 s，属引擎侧（疑似等待子资源/空闲判定），非网络；仅记录不作为对比。③ moli 探针 `-Targets 1,2,4,8` 本轮首次用 `pwsh -File probe-moli-tabs.ps1` 调用时因参数为 `[int[]]` 被折叠成单值 `1248`，意外得到 N=1248：`content 1248/1248, empty 0, p50 30.06 s, p90 50.13 s, max 55.1 s, RSS 2601.1 MiB`（单独作为单进程容量观察，不入正式 1/2/4/8 结果；正式结果用 `pwsh -Command "& 'bin/tests/moli/probe-moli-tabs.ps1' -Targets 1,2,4,8 ..."` 重跑）。已修复：moli 探针 `-Targets` 改为 `[string[]]` 并按逗号拆分（与 lightpanda 一致），`-File -Targets 1,2,4,8` 自测 `target/probe/moli-tabs/selftest-targets-20261226` 输出 N=1/2/4/8 四行、content 全命中；README 同步更新。

**L5-b 产品链路小批**（`-Site custom -Seeds target/seeds/<site>-4.txt -Pages 4 -Concurrency 4 -Waves 1`，每站 ≤4 页、并发 4；两引擎各跑一次 `-Arm both`，站点间交替臂顺序；产物 `target/throughput/l5-<moli|lp>-<site>/`）。`throughput.json` 记录 `site=custom`、`seedSource=target/seeds/...`；lightpanda 侧未启动 WSL relay（直连公网）。
下表"墙钟"是该站**单波墙钟**（`throughput.json` 的 `Waves[0].wallClockSeconds`，不含臂启动；臂墙钟再多 1.4–2.3 s），两臂均 `in-flight peak 4`（形状 4×8 下只提交 4 页）。

| 站点 | 脚本（顺序） | 引擎臂 | Chrome 臂 |
|---|---|---|---|
| books | moli 脚本（moli-first） | moli 4/4 ok，墙钟 40.1 s | Chrome 4/4 ok，29.4 s |
| books | lightpanda 脚本（lp-first） | lightpanda 4/4 ok，42.8 s | Chrome 4/4 ok，28.8 s |
| scrapeme | moli 脚本（chrome-first） | moli 4/4 ok，31.7 s | Chrome 4/4 ok，28.8 s |
| scrapeme | lightpanda 脚本（chrome-first） | lightpanda 4/4 ok，25.9 s | Chrome 4/4 ok，28.9 s |
| quotes | moli 脚本（moli-first） | moli 4/4 ok，28.7 s | Chrome 4/4 ok，26.0 s |
| quotes | lightpanda 脚本（lp-first） | lightpanda 4/4 ok，25.8 s | Chrome 4/4 ok，25.8 s |

全部 6 次运行 `completed 4 failed 0 pending 0`、`in-flight peak 4`；无 403/429。单站 4 页墙钟含 swarm 创建/启动开销，仅验证真实站点产品链路可用性，不做排名。

### 10.10 本轮进度与口径

| 项 | 状态 | 证据位置 |
|---|---|---|
| P2 L1a fair（moli A/B、lightpanda A/B，各 5+1） | 完成（00:37 bundle） | §10.1–10.4；`target/comparison/p2-*` |
| P3 L3 B 档吞吐 + 噪声带（moli、lightpanda，各 4 轮 ABBA） | 完成（10:55 bundle，含 §10.5 协议修复） | §10.6、§10.7；`target/throughput/p3-*` |
| P4 E 档梯度（并发 8/16/32，整机 CPU/后端 CPU/MockSite 延迟） | 完成 | §10.8；`target/throughput/p4-*` |
| L5-a 真站探针（3 站 × 2 引擎 × N=1,2,4,8） | 完成 | §10.9；`target/probe/*` |
| L5-b `-Site custom`（3 站 × 2 引擎脚本，4 页/并发 4） | 完成 | §10.9；`target/throughput/l5-*`；`target/seeds/*` |
| P5 归档 | 完成 | `C:/Users/pereg/.browser4/evidence/20261226/`：`comparison`（8 个 P2 目录：a2/a3/b2/b3 × 2 引擎）、`throughput`（34 个运行目录，含 p4 4、l5 6、nine-chrome-b 2、dryrun 与修复前/死锁诊断样本）、`probe`（9 个探针运行目录：moli 5、lightpanda 4）、`seeds`、`fix18-navigation`（2 份 E2E 日志）、`p3-deadlock-evidence`（4 份 `jcmd Thread.print` 线程转储 `m2/m3/m3b/f4-threads.txt`）、`partial-p3-target-throughput`（重建前备份） |
| 提交 | 已完成 | 本轮测试/代码改动均已在 `d32aab335c` 等提交中（§10.25–§10.26）；除本文件的复查修改外工作区干净 |

口径提醒：所有吞吐数字均属 L3/B 档/4×8（或 §10.8 指定形状）/MockSite/当日 bundle（10:55 zip，commit `c79517a8b3` + dirty）/2026-12-26；P2 公平计时属 L1a（00:37 bundle）；L5 只作功能可达性；跨档不得换算或并列。§10.5 的两处协议修复在 10:24/10:55 bundle 中，P2 未在修复后重跑（见 §10.5 口径影响）。

### 10.11 方法论文档 §16 准出检查单核对（2026-12-26）

| 检查项（方法论 §16） | 状态 | 说明 |
|---|---|---|
| 每个结论标注层、形状、样本量、运行日期、证据路径 | ✅ | §10.1–10.9、§10.21–10.22 逐段标注；吞吐轮次带 bundle zip 时间与运行目录 |
| L0 每条用例四分类，无 `SILENT-NOOP` | ✅（沿用 P1） | P1 L0 记录在 §7 / 上一轮结论，本轮未重跑 L0 |
| L1 预热丢弃、交替、≥5 轮、中位/P90、≥4/5 同侧，注明是否关等待 | ⚠ 部分 | P2 A/B 均 5+1、交替与中位已满足（§10.13–10.16）；moli A 0.877 / B 0.878，lightpanda A 1.078 / B 1.02（两档中位均落 0.90–1.10 持平带内）。逐轮同侧明细只在旧 bundle 轮次给出（§10.1/§10.2：moli 5/5；§10.4 lightpanda B 仅 3/5 >1.10），重跑轮未逐轮列出，故 lightpanda 只写持平、不写「稳定」 |
| L2 阶段占比表，引擎份额 <50% 不下结论 | ✅ | §10.21（moli vs Chrome）与 §10.22（lightpanda vs Chrome）D 档阶段表：可归因引擎段 8.0%/8.1%（moli/Chrome）与 6.7%/8.0%（lightpanda/Chrome），均远低于 50%，不归因引擎；当前仅 A 档等待参数、32 页单波，`skipRpaWait` 变体未跑 |
| L3 请求/生效/实测 in-flight 三件套（含 profile mode）、首波单列、守恒、空页与池耗尽分开 | ✅/⚠ | 报告含请求/生效形状（`Requested*/Effective*`、`ShapesMatch`）、实测 in-flight 峰值（采样 + 任务时间戳两路）、completed/failed/pending/unaccounted、`-requireNotBlank` 空页判失败；单波运行故无「首波单列」；**profile mode 未落入任何吞吐产物**（`provenance` 只有 commit/dirty/chrome/引擎/java/os，`*-create.txt` 只回显 contexts/max-tabs），引用时须另行记录或视为缺失 |
| L4 失败/空页/重试全零、RSS 平台期、进程归零 | ✅ | B 档轮内失败/空页全零、进程归零；lightpanda 公平计时跨轮平台化已由 §10.13 证实（5 轮峰值 RSS 131.8–131.9 MiB、峰值进程 3–4；修复前 6→16 进程 / 234→598 MiB） |
| L5 内容选择器判据，反爬页面单独归类 | ✅ | §10.9 全站 `-ContentSelector`；本轮无 403/429，未触发反爬归类 |
| 环境字段完整，残留进程与后端已清理 | ✅/⚠ | `provenance`（commit/dirty/chrome/引擎/java/os）、后端选项 `jcmd` 回读；运行结束浏览器进程 0；MockSite/后端为本轮测试主动保留 |
| 基线数据写入 JSON 并归档；措辞符合 §12.3 | ✅ | 全部运行目录、`throughput.json`/`tabs.json`、线程转储已归档到 `C:/Users/pereg/.browser4/evidence/20261226/` 与 `…/20261227/`；摘要已进仓库 `docs-dev/copilot/baselines/{20261226,20261227}`（85 文件约 695 KB，`manifest-20261227.json`），逐轮 CSV/XML 仍留在 evidence |

补充：待办 #6 `placeholder.png` 已补为有效 68 字节 1×1 PNG；待办 #11 moli 探针 `-Targets` 已统一为 `[string[]]`（见 §10.9 备注 ③）；待办 #8 已补回归测试 `SingleSocketChromeServiceTest.controlCommandCompletesWhileSiblingWorkersBlockOnBrowserManagerMonitor`（§10.5 修复场景：Default worker 持监视器、兄弟 worker 全部阻塞时控制 RPC 仍须完成；单 socket 测试集 29 例通过）。

### 10.12 lightpanda WSL 引擎进程回收修复（2026-12-26，待办 #5）

**现象**（§10.7 备注）：lightpanda 公平计时跨轮累积——峰值进程 6→8→10→13→16，峰值 RSS 234.5→597.8 MiB，墙钟随轮变长；单波吞吐（4 上下文仍在用）未见。

**根因（已实测）**：Windows 上没有原生 lightpanda，`lightpanda` 是 WSL shim（`C:\Users\pereg\bin\lightpanda.exe`）：
- 启动 `lightpanda.exe serve --host 127.0.0.1 --port 19333` 后，WSL 内是 `/home/vincent/.local/bin/lightpanda serve --host 0.0.0.0 --port 19333`（WSL 侧 pid 47736，shim pid 49320）；
- 对 shim `Stop-Process -Force` 后 2 s/8 s 复查，WSL 内 pid 47736 仍存活（监听端口保持打开）；
- `NonChromiumBrowser.terminateProcess` 只能对 `Process`（shim）`destroy/destroyForcibly`，因此每次 `close()` 都漏掉一个 Linux 侧引擎进程，直到外部 `pkill`/WSL 清理；公平计时每轮打开若干浏览器 → 跨轮累积、RSS 同步上升。

**修复（compat 层，符合 AGENTS「浏览器特定兼容代码只在 `compat.patch`」）**：
- 新增 [LightpandaWslProcess.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-plugins/browser4-browser-lightpanda/src/main/kotlin/ai/platon/pulsar/browser/compat/patch/lightpanda/LightpandaWslProcess.kt)：仅 Windows 生效，`wsl -e bash -lc "pkill -f '^/[^ ]*lightpanda serve .*--port <port>( |$)'"` 按本次分配的端口杀 WSL 内引擎；模式锚定 `^/…lightpanda serve`，不会匹配承载该模式的 `bash -lc` 自身（实测旧写法不带锚点会把 pkill 自己的 shell 一起杀掉，退出码 15），端口后加 `( |$)` 避免前缀误杀（19334 vs 193340）；pkill 退出码 0（命中）或 1（无匹配）都视为成功，超时 5 s。
- [LightpandaChromeService.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-plugins/browser4-browser-lightpanda/src/main/kotlin/ai/platon/pulsar/browser/compat/patch/lightpanda/LightpandaChromeService.kt) 的 `close()` 末尾调用 `LightpandaWslProcess.reap(cdpPort)`（`PulsarBrowser.close()/destroyForcibly()` 都会走到 `ChromeService.close()`，两条 teardown 路径都覆盖；重复调用幂等）。
- 单测 [LightpandaWslProcessTest.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-plugins/browser4-browser-lightpanda/src/test/kotlin/ai/platon/pulsar/browser/compat/patch/lightpanda/LightpandaWslProcessTest.kt) 5 例通过（模式匹配/端口前缀/不匹配自身、非 Windows 不执行、Windows 命令形状、异常吞掉不抛、非法端口忽略）；补 `isWindows()` 后共 6 例（见下文 shutdown hook 一条）。
- 真实链路验证：起 `lightpanda.exe serve --port 9405`（WSL 内 pid 可见）→ 运行 `LightpandaLiveConnectTest#navigatesOverRootSocket -Dlightpanda.cdp.url=ws://127.0.0.1:9405/` → 用例 `service.close()` 后 WSL 内 `lightpanda serve` 进程 0、shim 亦退出。

**bundle 重建与回归验证（2026-12-26 14:04）**：
- 先停掉占用 `_work` 的旧 bundle 后端（pid 50460，监听 `::` 18182，bundle 脚本报 `Cannot reset working directory … locked`），再运行 `build-runtime-bundle.ps1`；zip `14:04:11`，`plugins/browser4-browser-lightpanda-4.17.10-SNAPSHOT.jar`（14:01:26）含 `LightpandaWslProcess.class`，本地 m2 同步更新。
- `run-lightpanda-regression.ps1 -Only CommandXSqlTest` 通过（BUILD SUCCESS 1:50 min），运行结束后 WSL 内 `lightpanda serve` 进程 0（修复前该类测试会留下引擎进程）。
- 首次复测（14:10 启动，14:37 中止）确认了 `close()` 路径生效，同时暴露出第二条泄漏路径：warmup 轮结束后 WSL 内残留 2 个引擎（pid 48268/48693，14:14:23/14:15:11 启动，RSS 40.5/35.4 MiB），但在 round 1–3 期间**不再增长**（14:30–14:37 始终这 2 个）。原因：`DefaultBrowserFactory.registerShutdownHook` 在 JVM 退出时只 `destroyForcibly()` WSL shim，不调用 `ChromeService.close()`；warmup 轮中 2 个已知失败用例（#12 iframe、#13 dialog）让测试 JVM 在没有关闭会话的情况下退出，hook 只杀了 shim。
- 补 shutdown hook（compat 层）：[LightpandaChromeService.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-plugins/browser4-browser-lightpanda/src/main/kotlin/ai/platon/pulsar/browser/compat/patch/lightpanda/LightpandaChromeService.kt) 构造时（仅 Windows）注册 JVM shutdown hook 调用 `LightpandaWslProcess.reap(cdpPort)`，正常 `close()` 时 `removeShutdownHook`；`LightpandaWslProcess` 增加 `isWindows()` 供两者共用。新增 `jshell` 实测：起 `lightpanda.exe serve --port 9406` → `new LightpandaChromeService("127.0.0.1", 9406, …)` 后**不调用 `close()`** 直接 `System.exit(0)` → WSL 进程与 shim 均消失。单测 6 例通过。
- plugin `mvn install`（14:39）+ bundle 重建（zip `14:40:18`，plugin jar `14:39:50`）后，重新启动 P2 lightpanda A 档复测（`-Rounds 5 -Warmup 1 -ModuleOnly -Out target/comparison/p2-lightpanda-a3`，14:42 起）；结果写入 §10.13。
- 环境事故（14:43，与代码无关）：该次启动在 chrome warmup 因基线 25 例 503 中止——`RestAPITestBase.setUp` 调 `/actuator/health` 得到 503，日志根因 `DiskSpaceHealthIndicator - Free disk space … below threshold (Available: 144–185 MB)`，D: 剩余 0.00 GB。清理 `%TEMP%\pulsar-pereg`（46.66 GB，最后使用 2026-12-19，旧的临时应用数据/Chrome 上下文）后 D: 剩余 47.26 GB，重新启动同一命令。
- 环境事故（15:14–15:37，与代码无关）：该次运行 warmup 两臂完成后，round 1 chrome 基线 1 例报错（`StorageStateCookiePathE2ETest.rootPathCookieVisibleEverywhere` 在 `/mcp/call-tool` 读超时 1389 s，`Tests run: 63, Failures: 0, Errors: 1`）；日志在 15:14:26 起完全静默 23 分钟，Chrome 启动后 `did not publish a DevTools endpoint within PT1M`。查 Windows 事件日志：`Kernel-Power 507 系统正在退出新型待机状态 原因: Power Button` 时间 15:37:34，期间为整机空闲进入新型待机（modern standby），JVM 被挂起。处理：用 `%TEMP%\b4-keep-awake-fair.ps1` 包装运行（`SetThreadExecutionState(ES_CONTINUOUS|ES_SYSTEM_REQUIRED|ES_DISPLAY_REQUIRED)`，结束时清除），重新启动同一命令；结果见 §10.13。

### 10.13 P2 lightpanda A 档复测（修复后 bundle，`target/comparison/p2-lightpanda-a3`，2026-12-26）

- 命令：`pwsh bin/tests/lightpanda/run-fair-comparison.ps1 -Rounds 5 -Warmup 1 -ModuleOnly -Out target/comparison/p2-lightpanda-a3`，经 `%TEMP%\b4-keep-awake-fair.ps1` 包装（防待机）；15:40–16:39 完成；bundle zip `14:40:18`，`commit=d4e08cf2b6`、`dirty=true`，`extraMavenArgs` 为空（A 档）。
- 功能与计时：baseline(Chrome) 5 轮全过（`baseline-fail=0`）；candidate(lightpanda) 每轮 2 例已知能力缺口失败（`testFrameSwitchTools` #12 iframe、`testMouseDialogAndTabCommands` #13 dialog）；63 例：`same-pass=61, candidate-fail=2, candidate-skip=0`。中位合计 Chrome 273.22 s、lightpanda 294.40 s，比值 **1.078**（lightpanda 更快 9 例、Chrome 更快 6 例、持平 48）；落在 0.90–1.10 持平带内。上一轮 `p2-lightpanda-a2` 为 1.098，方向一致（lightpanda 略慢、差异未过 1.10 阈值）。
- 内存/进程（2 s 采样，5 轮实测；`memoryAttribution` 两臂均 ok，`measuredRuns=5`）：
  - lightpanda 每轮峰值进程 3/4/4/4/3、峰值 RSS 131.8/131.9/131.8/131.9/131.8 MiB；汇总 `peakMiB=131.9, avgMiB=95.3, peakProcs=4`（`renderer` 行按设计为 0）。
  - chrome 每轮峰值进程 36/36/36/36/38、峰值 RSS 2671.3/2674.7/2671.9/2663.3/2662.1 MiB；汇总 `peakMiB=2674.7, avgMiB=1932.6, peakProcs=38`（renderer peak 1263.5 MiB / browser/UI peak 542.8 MiB）。
  - 对比修复前 `p2-lightpanda-a2`：lightpanda 峰值进程逐轮 6→8→10→13→16、峰值 RSS 234.5→597.8 MiB（并伴随墙钟 226.4→258.1 s 变长）；修复后 5 轮维持在 3–4 进程、131.8–131.9 MiB（波动 ±0.1 MiB，墙钟各轮 267–320 s 不再递增）。L4「RSS 平台期」达标。
- 残留：运行结束后 WSL 内 `lightpanda serve` 0、`chrome.exe` 0。
- 产物归档：`C:/Users/pereg/.browser4/evidence/20261226/comparison/p2-lightpanda-a3`（65 个文件，含 5 轮两臂 memory CSV、`fair-metrics.json/md`、`comparison-meta.json`、`comparison.md`）。
- 口径：L1a / A 档 / MockSite / 63 例 / 5+1 轮 / 2026-12-26 / 修复后 bundle（`dirty=true`）；不得与 B 档、吞吐（L3）或 L5 数字并列。

### 10.14 P2 lightpanda B 档复测（修复后 bundle，`target/comparison/p2-lightpanda-b3`，2026-12-26）

- 命令：`pwsh bin/tests/lightpanda/run-fair-comparison.ps1 -Rounds 5 -Warmup 1 -ModuleOnly -ExtraMavenArgs '-Dbrowser4.diagnosis=true,-Dbrowser4.diag.skipRpaWait=true' -Out target/comparison/p2-lightpanda-b3`，同样经防待机包装；16:41–17:45 完成；bundle zip `14:40:18`，`commit=d4e08cf2b6`、`dirty=true`。`comparison-meta.json.extraMavenArgs = -Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`，`fair-metrics.md` 的 `Extra Maven args (diagnostic tier)` 非空（B 档核验通过）。
- 功能与计时：63 例 `same-pass=61, candidate-fail=2, candidate-skip=0, baseline-fail=0`（失败仍为 #12/#13 两个已知能力缺口）；中位合计 Chrome 296.85 s、lightpanda 302.74 s，比值 **1.02**（lightpanda 更快 12 例、Chrome 更快 1 例、持平 50 例）→ 落在 0.90–1.10 持平带内。上一轮 `p2-lightpanda-b2` 为 1.097（lightpanda 略慢），去等待后差异进一步收窄为持平；B 档判定阈值仍以本档既有噪声带为准，不沿用 A 档数值。
- 内存/进程（2 s 采样，5 轮；`memoryAttribution` 两臂均 ok，`measuredRuns=5`）：
  - lightpanda 每轮峰值进程 4/4/4/3/3、峰值 RSS 131.8/131.9/131.9/131.8/131.8 MiB；汇总 `peakMiB=131.9, avgMiB=95.1, peakProcs=4`——A/B 两档平台一致（≈132 MiB）。
  - chrome 每轮峰值进程 36/37/36/37/36、峰值 RSS 2662.5/2688.1/2637.9/2658.0/2630.4 MiB；汇总 `peakMiB=2688.1, avgMiB=1900.6, peakProcs=37`。
- 残留：运行结束后 WSL 内 `lightpanda serve` 0、`chrome.exe` 0。
- 产物归档：`C:/Users/pereg/.browser4/evidence/20261226/comparison/p2-lightpanda-b3`（65 个文件）。
- 口径：L1a / B 档（去等待，诊断开关见 `extraMavenArgs`）/ MockSite / 63 例 / 5+1 轮 / 2026-12-26 / 修复后 bundle（`dirty=true`）；不得与 A 档、吞吐（L3）或 L5 数字并列。

### 10.15 P2 moli A 档复测（修复后 bundle，`target/comparison/p2-moli-a3`，2026-12-26）

- 命令：`pwsh bin/tests/moli/run-fair-comparison.ps1 -Rounds 5 -Warmup 1 -Out target/comparison/p2-moli-a3`，经 `%TEMP%\b4-keep-awake-fair-moli-a.ps1` 防待机包装；17:46–19:03 完成；bundle zip `14:40:18`，`commit=d4e08cf2b6`、`dirty=true`；`extraMavenArgs` 为空（A 档）。
- 功能与计时：63 例全部 `same-pass=63, candidate-fail=0, baseline-fail=0, both-fail=0`；中位合计 Chrome 319.38 s、moli 280.21 s，比值 **0.877**（moli 更快 51 例、Chrome 更快 0 例、持平 12 例）→ `<0.90`，moli 更快，与上一轮 `p2-moli-a2`（0.88）一致。
- 内存/进程（2 s 采样，5 轮；`memoryAttribution` 两臂均 ok，`measuredRuns=5`）：
  - moli 每轮峰值进程 3/3/3/3/3、峰值 RSS 186.9/188.8/186.1/186.2/189.0 MiB；汇总 `peakMiB=189.0, avgMiB=137.3, peakProcs=3`。
  - chrome 每轮峰值进程 36/36/36/36/36、峰值 RSS 2648.5/2647.9/2643.4/2645.5/2641.5 MiB；汇总 `peakMiB=2648.5, avgMiB=1854.2, peakProcs=36`（renderer peak 1262.1 MiB / browser peak 541.1 MiB）。
- 残留：运行结束后 `chrome.exe` 0、`moli` 0、18182 无监听。该轮运行期间 `%TEMP%\pulsar-pereg` 增长到 7.93 GB（moli 侧临时应用数据），跑完后已清理；D: 空闲 21.42 GB → 清理后约 29 GB（下一轮 moli B 档前确认）。
- 产物归档：`C:/Users/pereg/.browser4/evidence/20261226/comparison/p2-moli-a3`（65 个文件）。
- 口径：L1a / A 档 / MockSite / 63 例 / 5+1 轮 / 2026-12-26 / 修复后 bundle（`dirty=true`）；不得与 B 档、吞吐（L3）或 L5 数字并列。

### 10.16 P2 moli B 档复测（修复后 bundle，`target/comparison/p2-moli-b3`，2026-12-26）

- 命令：`pwsh bin/tests/moli/run-fair-comparison.ps1 -Rounds 5 -Warmup 1 -ExtraMavenArgs '-Dbrowser4.diagnosis=true,-Dbrowser4.diag.skipRpaWait=true' -Out target/comparison/p2-moli-b3`，经 `%TEMP%\b4-keep-awake-fair-moli-b.ps1` 防待机包装；启动前确认 D: 空闲 29.46 GB；19:05–20:21 完成；bundle zip `14:40:18`，`commit=d4e08cf2b6`、`dirty=true`。`comparison-meta.json.extraMavenArgs = -Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`，`fair-metrics.md` 的 `Extra Maven args (diagnostic tier)` 非空（B 档核验通过）。
- 功能与计时：63 例 `same-pass=62, candidate-fail=1, candidate-skip=0, baseline-fail=0, both-fail=0`；中位合计 Chrome 310.09 s、moli 272.17 s，比值 **0.878**（moli 更快 48 例、Chrome 更快 0 例、持平 15 例）→ `<0.90`，moli 更快，与 moli A 档（0.877，§10.15）一致；B 档判定阈值仍以本档既有噪声带为准。
  - 唯一 `CANDIDATE-FAIL`：`MCPToolControllerE2ETest#testNavigationAndStorage`，仅 moli `round-02` 失败（23.628 s，断言 `Expected to be on the interactive fixture. Expected </interactive> but got </>`，`MCPToolControllerE2ETest.kt:179`），`attribution=pending`；moli 其余 4 轮该用例通过（6.076/5.998/5.867/5.802 s），Chrome 5 轮通过，该用例中位比 0.91。日志显示：`open_session`（19:44:00.816，session 3769b392）后单次 `browser_navigate`（19:44:00.824–19:44:04.360，未走 `Cannot find context` 重试路径）到 `http://127.0.0.1:5061/interactive` 返回 `outcome=OK`（3.535 s，其中前一个 moli pid 60620 在 19:44:00.918 被 reap，新 moli pid 71664 在 19:44:02.970 就绪），随后 `window.location.pathname` 在轮询约 20 s 内一直为 `/`（同源根路径，非 `/interactive`）。属修复后 bundle 上首次出现的 moli 偶发（1/5 轮；检索 20261226 已归档的 lightpanda A/B 与 moli A 产物未出现同一条断言失败）。后续诊断（2026-12-26 21:40）：用 `bin/tests/moli/moli-cdp.ps1` 直连新起的 `moli serve --layout` 页面，`location.href=about:blank` 时 moli 的 `location.pathname` 返回 `blank`（见 `%TEMP%\b4-moli-fresh-location.ps1`），因此日志中的 `/` 不是 `about:blank`，而是同源根路径的 http 文档（`http://127.0.0.1:5061/`，或被截断到 origin 的 URL），而非 `about:blank`。根因仍未确定（候选：新起 moli 首次 navigate 的 URL 应用/页面目标选择竞态），保留为待跟进项。（**已结案：根因与修复见 §10.20**）
- 内存/进程（2 s 采样，5 轮；`memoryAttribution` 两臂均 ok，`measuredRuns=5`）：
  - moli 每轮峰值进程 3/3/3/3/3、峰值 RSS 192.5/217.8/189.0/188.8/185.9 MiB；汇总 `peakMiB=217.8, avgMiB=144.3, peakProcs=3`（217.8 MiB 出现在含上述失败用例的 round-02；其余 4 轮 185.9–192.5 MiB，与 A 档 186.1–189.0 MiB 同带）。
  - chrome 每轮峰值进程 36/36/37/36/36、峰值 RSS 2652.5/2620.0/2615.6/2643.2/2652.3 MiB；汇总 `peakMiB=2652.5, avgMiB=1862.5, peakProcs=37`（renderer peak 1258.6 MiB / browser peak 539.2 MiB）。
- 残留：运行结束后 `chrome.exe` 0、`moli` 0、18182 无监听。该轮运行期间 `%TEMP%\pulsar-pereg` 增长到 7.87 GB，跑完后已清理；D: 空闲 21.44 GB → 清理后 29.43 GB。
- 产物归档：`C:/Users/pereg/.browser4/evidence/20261226/comparison/p2-moli-b3`（65 个文件）。
- 口径：L1a / B 档（去等待，诊断开关见 `extraMavenArgs`）/ MockSite / 63 例 / 5+1 轮 / 2026-12-26 / 修复后 bundle（`dirty=true`）；不得与 A 档、吞吐（L3）或 L5 数字并列。

### 10.17 待办收口：#7 moli `open_session` 扁平 `profileMode`、#13 截图/就绪语义审查（2026-12-26 20:44–20:56）

- **#7 根因**：`CaptureIgnoreDomFeaturesE2ETest.openTemporarySession()` 把 `sessionId` / `profileMode` / `interactLevel` 直接放在 `open_session` 参数顶层，而 MCP `open_session` 只读取嵌套 `capabilities`（`MCPToolController.kt:handleOpenSession`；其他 E2E 测试均用 `capabilities = mapOf(...)`，见 `MCPToolControllerE2ETest.kt:1108`、`HtmlSnapshotScenariosE2ETest.kt:87`、`NavigationReadinessE2ETest.kt:81`）。结果该测试的 `profileMode=SEQUENTIAL` 被忽略，会话落到 `profileMode=DEFAULT` 的永久 profile（`C:\Users\pereg\.pulsar\browser\chrome\default\PULSAR_CHROME`）：Chrome 恰好能复用/容忍，moli 下通道池与 session driver 同时在同一个永久 profile 启动两个 `moli serve`，后者被永久 profile 的独占锁拒绝（20261225 boundary XML：16:00:07.019 `Created session ... profileMode=DEFAULT`；16:00:21.3 `driverOf` 处 `'moli' exited before opening CDP 127.0.0.1:45771 ... profile ... is already locked ... moli-profile.lock`）。因此这是**测试调用形状错误**，不是 moli 引擎能力缺口。
- **#7 修复**：`CaptureIgnoreDomFeaturesE2ETest.kt` 改为把三个字段放进 `capabilities` 嵌套 map；`boundary` 阶段重跑 `pwsh bin/tests/moli/run-channel-comparison.ps1 -Stage boundary -Out target/comparison/fix7-moli-boundary`（20:44–20:54，bundle 14:40:18，`commit=d4e08cf2b6`、`dirty=true`）：
  - Chrome baseline：`CaptureIgnoreDomFeaturesE2ETest` `tests=2 failures=0 errors=0`；
  - moli candidate：同 `tests=2 failures=0 errors=0`（日志 `Created session ... profileMode=SEQUENTIAL, interactLevel=FASTEST`）；运行后残留 chrome/moli 0。
  - moli boundary 的 `CANDIDATE-FAIL` 清零。moli 在 `DEFAULT` 永久 profile 上多组件同时启动的锁冲突仍属产品侧能力边界（moli README 差异 #10 口径不变），但不再是任何用例的失败原因。
- **#13 审查结论**（静态审查；未发现自动化断言依赖整图加载）：
  - E2E 中唯一的截图用例在 `MCPToolControllerE2ETest`，夹具 `mcp-tool-controller-interactive-fixture.html` 无 `<img>` / `background-image`，不受 `interactive` 就绪语义影响；
  - `browser4-tests/real-world-scenarios/tasks/mock-site/advanced-mouse-interaction.md` 截图发生在多轮交互/等待之后，无整图依赖；
  - `browser4-tests/real-world-scenarios/tasks/mock-site/comprehensive-ecommerce-workflow.md` 第 14 步改为先等图片加载完成（`wait --fn "Array.from(document.images).every(i => i.complete)"`）再截图；
  - 文档补充同一语义：`skills/browser4-cli/SKILL.md` 陷阱表新增「Screenshot missing images right after `goto`」行；`skills/browser4-cli/references/quickstart.md` 就绪段补充 `goto` 在 `readyState interactive` + DOM 安静即返回、慢图/字体可能仍在加载及显式 `wait --fn` 示例；`docs/config.md` 的 `browser.navigation.settle.ms` 段补充同样说明。

### 10.18 待办收口：#9 Chrome B 档偶发 `status 408 (empty page content)` 复核（2026-12-26 20:50–20:58）

- **原始事件（仅 g1，无效轮）**：`target/throughput/p3-moli-b-g1-mf`（`commit=c79517a8b3`、`dirty=true`，10:55 bundle 之前的构建；B 档 `-ServerOpts '-Dmoli.block-private-networks=false -Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true'`，`-LoadOptions '-scrollCount 0 -requireNotBlank'`，4 contexts × 8 tabs，160 页）：moli 臂 160/160 ok；chrome 臂 136/160 ok、24 failed（全部非空判据拦截，未混入成功计数），失败消息均为 `(status 417) — Page fetch failed with status 408 (empty page content: the fetch returned 0 bytes)`。按 `wave-01.txt` 种子序号（0-based）看，24 个失败落在三段连续区间 **13–30、79–88、150–157**，不按 worker/context 均匀分布，更像若干时间窗内的瞬时失败。g1 无后端日志留存，具体根因无法回溯。
- **复核（当前修复后 bundle，14:40:18，`commit=d4e08cf2b6`、`dirty=true`）**：同一 B 档参数下 Chrome-only 连跑 2 轮（20:50–20:58）：
  - `nine-chrome-b-1`：160/160 ok，failed 0，pending 0，unaccounted 0；wall 34.7 s，task span 29.0 s，in-flight peak 30，RSS peak 17 056.8 MiB / avg 12 509.9 / 251 进程口径 248 procs / 8 samples；
  - `nine-chrome-b-2`：160/160 ok，failed 0，pending 0；wall 36.4 s，task span 29.0 s，RSS peak 17 143.6 MiB / avg 12 260.6 / 251 procs / 9 samples；
  - 两轮 `chrome-wave-01-submit.txt` 中无 `status 408` / `empty page content` 行；运行结束 chrome 进程 0。
- **结论与残余风险**：g1 的 24 个空页未在 10:55 bundle 的 8 个干净 Chrome B 档臂（g1b–g4、h1–h4，共 1 280 页）与当前 bundle 的 2 个复核臂（320 页）中复现；A 档（未开 `skipRpaWait`）历次吞吐运行 0 次出现。倾向解释：B 档诊断开关 `-Dbrowser4.diag.skipRpaWait=true` 跳过了同 tab 复用时的「等待上一页完成」，在高并发复用 tab 时导航/采集竞态导致偶发 0 字节快照（未证实）。`-requireNotBlank` 已把这类页记为 failed 而非成功，因此 B 档吞吐结论采用前必须确认 `Completed==Pages && Failed==0`；引用 B 档吞吐数字时建议至少 2 个 arm 且保留该检查。
- 产物归档：`C:/Users/pereg/.browser4/evidence/20261226/throughput/nine-chrome-b-1`、`.../nine-chrome-b-2`（各 9 个文件）。

### 10.19 待办收口：#14 N=1248 容量正式探针（2026-12-26 20:58–21:01，C 档）

- 目的与口径：把 §10.9 的事故性 moli N=1248 观察（真站 `books.toscrape.com`，moli `withContent=1248`、p50 30.06 s、p90 50.13 s、max 55.1 s、RSS 2601.1 MiB）补成两引擎同参数正式探针；为避免向公网站点同时发 1248 个标签页请求，改用 MockSite 同页（`http://localhost:18080/ec/dp/B0E000001`，selector `#productTitle`，`-TimeoutSeconds 120`，其余同默认）；仅作 C 档容量观察，不与 A/B 档计时并列。
- **moli（完成）**：`pwsh bin/tests/moli/probe-moli-tabs.ps1 -Url http://localhost:18080/ec/dp/B0E000001 -ContentSelector '#productTitle' -Targets 1248 -TimeoutSeconds 120 -Out target/probe/moli-tabs-1248-20261226`（20:58–20:59，moli 1.1.32，探针直连 CDP，不涉 bundle）→ **content 1248/1248，empty 0，p50 16.78 s，p90 29.89 s，max 33.04 s，RSS 3 180.8 MiB**；探针自行停止 moli，残留 moli 0。与 §10.9 真站事故观察（1248/1248、0 空页）方向一致：moli 单进程可承载 1248 个并发标签页且本地 MockSite 明显更快（p50 16.78 s vs 30.06 s）。
- **lightpanda（完成，先改探针再测）**：第一次按默认「每标签页一条 root WebSocket」跑 N=1248：约 77 s 只建立 16 条连接（约 4.8 s/标签页），随后第 17 个连接迟迟不返回，投影 >1.5 h 且 1248 条 root WS 并非产品实际使用的单 socket 模型；已中止并清理（残留 lightpanda 0，无产物）。随后给 `bin/tests/lightpanda/probe-lightpanda-tabs.ps1` 增加 `-SingleConnection`：所有标签页复用一条 root 连接（按 `Target.attachToTarget(flatten=true)` 返回的 sessionId 路由），`tabs.json`/`tabs.md` 记录 `connectionMode`；N=4 冒烟 4/4 通过（p50 0.07 s）后用同一 URL / selector / timeout 跑 N=1248（21:36–21:37）→ **content 1248/1248，empty 0，p50 11.14 s，p90 11.49 s，max 11.57 s，RSS 27.8 MiB**，1248 个 target 的 title 均为 `Product: 4K OLED TV 55`、`bodyLength=2148`、`#productTitle` 命中 1；探针自行停止 lightpanda，残留 0。
- 口径备注：两探针的 RSS 都在关闭 targets 之后读取（沿用既有探针实现），只能作数量级参考，不用于内存结论；连接模式与 moli 侧（单 CDP 端口、单进程多 target）不同，C 档容量对比只比「能否在 N=1248 下产出内容」与耗时量级，不比 RSS。
- 产物归档：`C:/Users/pereg/.browser4/evidence/20261226/probe/moli-tabs/mocksite-1248-20261226`（`tabs.json` 258 488 B、`tabs.md`）；`C:/Users/pereg/.browser4/evidence/20261226/probe/lightpanda-tabs/mocksite-1248-20261226`（`tabs.json` 258 926 B、`tabs.md`，`connectionMode=single-root-connection`）。

### 10.20 待办收口：#18 moli p2-moli-b3 round-02 导航停在 `/` 的根因与修复（2026-12-26 23:30–23:45）

- **根因**：`MCPToolControllerE2ETest.FixtureServer` 默认用 OS 临时端口；round-02 分到 **5061**，而 5061（sips，连同 5060 sip）在 Chromium 的受限端口表 `url::kRestrictedPorts` 里，moli 沿用该限制：对 `http://127.0.0.1:5061/interactive` 导航直接失败，渲染错误页 `chrome-error://chromewebdata/`——该页的 `location.pathname` 是 `/`、`document.title` 是主机名 `127.0.0.1`，而 `browser_navigate` 仍返回 OK（页面已 settle）。测试轮询 `window.location.pathname` 期望 `/interactive`，于是超时失败。
- **证据（手动复现，2026-12-26 23:40）**：
  - 在 `127.0.0.1:5061` 起一个真实 Java `HttpServer`（返回 200、37 字节），PowerShell 直连 `GET /interactive` 得 200；同一时刻 moli 导航到 `http://127.0.0.1:5061/interactive` 得到 `{"href":"chrome-error://chromewebdata/","pathname":"/","title":"127.0.0.1","text":"This site can’t be reached … net::ERR_FAILED"}`；5060 同样错误页；
  - 新起 moli 的 `about:blank` 在主世界与 `Page.createIsolatedWorld` 里 `pathname` 都是 `blank`（不是 `/`）；导航到正常端口（MockSite `http://localhost:18080/ec/dp/B0E000001`）返回 `pathname=/ec/dp/B0E000001`——证明 `/` 只来自 moli 的错误页；
  - round-02 XML 的失败指纹与此完全一致：`url=http://127.0.0.1:5061/interactive`、`browser_navigate outcome=OK`、随后 20 s 轮询 `pathname` 均为 `/`。
- **修复（仅测试侧）**：`FixtureServer.start()` 在未固定端口（无 `browser4.test.fixture.port`）时改用 `createEphemeralServer`：先用 `ServerSocket(0)` 取候选端口，落在 `CHROMIUM_RESTRICTED_PORTS`（Chromium 受限端口全集）就换一个，最多尝试 32 次后再 `HttpServer.create`；固定端口路径（lightpanda 的 18081）不变。同时新增快测 `fixturePortAvoidsRestrictedPorts`（5060/5061 为受限；18080/18081/当前 fixture 端口不受限）；`waitForEvalText` 超时诊断追加 `{href,pathname,title,readyState,text}`；fixture 请求日志由 `-Dbrowser4.test.fixture.log=true` 打开（默认静默）。文件：`browser4-tests/browser4-rest-tests/src/test/kotlin/ai/platon/pulsar/rest/api/controller/MCPToolControllerE2ETest.kt`。
- **验证**（当前源码，2026-12-26 23:42–23:45，`mvn -pl browser4-tests/browser4-rest-tests test -Dtest=MCPToolControllerE2ETest -DrunRestTests=true …`）：
  - moli 通道：`Tests run: 19, Failures: 0, Errors: 0`（80.88 s）；
  - Chrome baseline：`Tests run: 19, Failures: 0, Errors: 0`（87.51 s）；
  - 修复前复现尝试 3 轮 moli 18/18 均通过（临时端口未再落受限端口，与受限端口命中概率低一致）；日志归档 `C:/Users/pereg/.browser4/evidence/20261226/fix18-navigation/nav-fix-verify.log`（moli）、`nav-fix-verify-chrome.log`（Chrome）。
- **备注/残余**：`browser_navigate` 在落地页为错误页时仍返回 OK 属产品语义（Chrome 上受限端口由 CDP `errorText` 表示，moli 的错误页无此字段），本轮不改核心语义，仅记录；仓库内其余 `HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)` 的 E2E 夹具服务器也存在同类低概率受限端口风险，需要时可复用同一选端口逻辑。

### 10.21 待办收口：#2 Chrome 裸 CDP 同构探针、#4 JVM GC 采样、#3 基线归档、#1 D 档分阶段打点（2026-12-27 04:00–04:25）

#### #2 Chrome 腿裸 CDP 同构探针（C 档）

- 新增 `bin/tests/chrome/probe-chrome-tabs.ps1`：与 `probe-moli-tabs.ps1` / `probe-lightpanda-tabs.ps1` 同 schema（`tabs.json`/`tabs.md`，`Target.createTarget` 后对全部 target 一次性 `Page.navigate` 再轮询，按 `document.body.innerText` 非空或 `-ContentSelector` 命中判定，进程树 RSS），`connectionMode=browser-ws-plus-per-tab-page-ws`。Chrome 不跑 N=1248（产品形状 4×8 已约 8–17 GiB RSS，1248 标签不具可行性），`-Targets` 默认 `1,2,4,8`。
- 验证（Chrome 159.0.8154.113，2026-12-27）：
  - hermetic data URL，N=1,2,4：`1/1、2/2、4/4` 内容命中，empty 0，p50 0.03–0.05 s，RSS 480.4–491.5 MiB / 11 进程；产物 `target/probe/chrome-tabs/hermetic-smoke-20261227`；
  - MockSite `http://localhost:18080/ec/dp/B0E000001` + `#productTitle`，N=1,2,4,8：`1/1、2/2、4/4、8/8`，empty 0，p50 0.20/0.10/0.10/0.17 s，RSS 487→512.5 MiB / 11 进程（同站标签共享渲染进程，故进程数恒定）；产物 `target/probe/chrome-tabs/mocksite-20261227`。
- 证据归档：`C:/Users/pereg/.browser4/evidence/20261227/probe/chrome-tabs/{hermetic-smoke-20261227,mocksite-20261227}`；仓库摘要 `docs-dev/copilot/baselines/20261227/probe/chrome-tabs/`。口径同 moli/lightpanda：仅作 C 档容量/可达性上界，不与 A/B 档计时并列。

#### #4 JVM GC 采样（E 档采样能力补齐）

- 两套 `run-swarm-throughput.ps1` 每臂新增一个 `jstat -gc -t <后端pid> 2000` 进程（`Resolve-Jstat` / `Start-GcSampler` / `Stop-GcSampler` / `Get-GcStats`，按表头列名解析，兼容带/不带 `CGC/CGCT` 的 JDK）；读 JVM hsperfdata，不 attach、不触发 safepoint；输出 `<arm>-wave-gc.txt`，`throughput.json` 增加 `GcSamples/GcSpanSeconds/GcYoungCollections/GcYoungTimeSeconds/GcFullCollections/GcFullTimeSeconds/GcConcurrentCollections/GcConcurrentTimeSeconds/GcTotalCollections/GcTotalTimeSeconds/GcHeapUsedPeakMiB/GcHeapUsedLastMiB/GcOldUsedPeakMiB/GcMetaUsedPeakMiB`，`throughput.md` 增加 GC 表（含 `GC % of arm`）。jstat 不可用或后端 pid 不可解析时记录 `GcSamples=0` 并降级，不阻断主流程。
- 验证：
  - Chrome-only 冒烟（`-Arm chrome -Site mock -Pages 8 -Concurrency 8 -Waves 1 -ChromeContexts 2 -ChromeTabs 4`，`target/throughput/gc-sampler-smoke-20261227`）：6 样本 / 11.2 s，Young 1 次 0.003 s，Full 0，总 GC 0.003 s（占臂 0.03%），堆峰值 293.4 MiB、老年代峰值 193.2 MiB；已归档 `evidence/20261227/throughput/gc-sampler-smoke-20261227` 与 `baselines/20261227/throughput/gc-sampler-smoke-20261227`。
  - D 档轮次（下述）两臂均采样成功：moli 18 样本/35.4 s，Young 7/0.018 s、Concurrent 6/0.015 s、Full 0，总 GC 0.034 s（0.1% 臂墙钟），堆峰值 205.4 MiB / 老年代 111.3 MiB；chrome 19 样本/36.3 s，Young 5/0.013 s、Concurrent 2/0.006 s、Full 0，总 GC 0.021 s（0.06%），堆峰值 245.9 MiB / 老年代 128.8 MiB。说明该 32 页单波中 JVM GC 不是后端瓶颈（同轮后端 CPU 峰值 moli 67% / chrome 31%，整机 CPU 峰值 35% / 27%，MockSite p50 2 / 1.5 ms）。

#### #3 基线归档（进仓库的摘要）

- `docs-dev/copilot/baselines/20261226/`：4 个公平计时目录（p2-moli-a3/b3、p2-lightpanda-a3/b3；evidence 的 8 个目录含已被修复版取代的 a2/b2）只拷贝 `fair-metrics.json/md`、`comparison-meta.json`、`comparison.md`（不拷 11 MB/目录的逐轮 XML 与内存 CSV，完整产物仍在 `evidence/20261226/comparison/`）；20 个吞吐目录（p3 8 个、p4 4 个、nine-chrome-b 2 个、l5 6 个）拷贝 `throughput.json/md`；探针目录（moli 5、lightpanda 4、Chrome 2）拷贝 `tabs.md`（n148 与 Chrome 另含小体积 `tabs.json`；1248 的约 258 KB `tabs.json` 留在 evidence）。
- `docs-dev/copilot/baselines/20261227/`：Chrome 探针、GC 冒烟、D 档轮次摘要与 `b4-diag-lines.txt`。`docs-dev/copilot/baselines/manifest-20261227.json` 记录 38 个归档运行项的原 evidence 路径与被拷贝文件名；共 84 个摘要文件 + manifest = 85 文件、约 695 KB。权威完整产物仍以 `C:/Users/pereg/.browser4/evidence/20261226|20261227/` 为准。

#### #1 D 档分阶段打点（L2 时延分解）

- **产品改动（诊断门控，默认零影响）**：
  - 新增 [B4DiagStages.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-common/src/main/kotlin/ai/platon/browser4/common/B4DiagStages.kt)（`ConcurrentHashMap<pageId, marks>`，`mark`/`summary`/`isEnabled`；未开 `browser4.diagnosis=true` 时 `mark` 立即返回，生产路径行为与开销不变）。
  - 打点位置：[PrivacyManagedBrowserFetcher.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-protocol/src/main/kotlin/ai/platon/pulsar/protocol/browser/emulator/impl/PrivacyManagedBrowserFetcher.kt)（`requestStart`、取到 driver 后 `driverAcquired`）；[BrowserWebDriverFetcher](file:///d:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-protocol/src/main/kotlin/ai/platon/pulsar/protocol/browser/emulator/impl/PrivacyManagedBrowserFetcher.kt#L67-L82)（`willFetchStart/End` 包住 `onWillFetch`）；[InteractiveBrowserEmulator.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-protocol/src/main/kotlin/ai/platon/pulsar/protocol/browser/emulator/impl/InteractiveBrowserEmulator.kt)（`navigateStart/End`、`settleEnd` = `waitForJavascriptInjected` + `waitForDocumentSettle` 之后、`fixedWaitEnd` = 滚动 + `waitAfterLoad` + `requireNotBlank` 之后、`visitEnd` = `interact`/`captureLivePage` 末尾）；[LoadComponent.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-skeleton/src/main/kotlin/ai/platon/pulsar/skeleton/workflow/component/LoadComponent.kt)（`fetchDone`、`postProcessEnd`（`onLoaded` 含解析）、`persistEnd`，并在诊断模式下写一行 `[B4-DIAG] stage=page url=… totalMs=… poolWaitMs=… preFetchMs=… navigateMs=… settleMs=… fixedWaitMs=… captureMs=… visitMs=… postProcessMs=… persistMs=…`，缺标记为 -1）。
  - `T_queue`（提交→任务开始）仍由任务事件 / `queuedP50Ms` 口径提供；`poolWaitMs` 包含获池与新建/切换标签页（`T_targetCreate` 未单列，本档测得量级在 20–40 ms）。
  - 单测 [B4DiagStagesTest.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-common/src/test/kotlin/ai/platon/browser4/common/B4DiagStagesTest.kt)（关闭时不记录、开启时全字段输出且消费后清除）+ `B4DiagnosisTest`：6/6 通过；三模块 `compile` 通过；runtime bundle 重建（zip 04:19，143.36 MB）后由 harness 以 `-Dbrowser4.diagnosis=true` 重启后端并经 `jcmd` 回读校验。
- **实测**（`target/throughput/d-tier-moli-chrome-a-20261227`，`-Arm both -Site mock -Pages 32 -Concurrency 32 -Waves 1 -ChromeContexts 4 -ChromeTabs 8 -ArmOrder moli-first -LoadOptions '-scrollCount 1 -waitAfterLoad 2s' -ServerOpts '-Dmoli.block-private-networks=false -Dbrowser4.diagnosis=true'`，commit `ce95033503` + dirty，2026-12-27 04:21–04:22）：
  - 两臂各 32/32、0 failed、0 pending、0 unaccounted；墙钟 chrome 34.0 s / moli 33.1 s；新增的 GC 列 moli 0.034 s、chrome 0.021 s（见 #4）。
  - `[B4-DIAG]` 原始 384 行，去重后 128 行 = （moli warmup 32 + moli 实测波 32 + chrome warmup 32 + chrome 实测波 32）；按首次出现顺序前 64 为 moli 臂、后 64 为 chrome 臂，取各臂实测波 32 页。臂窗口 moli 04:21:11–04:21:29、chrome 04:22:27–04:22:44。

| 阶段（ms） | moli p50 | moli p90 | chrome p50 | chrome p90 | moli 均值占比 | chrome 均值占比 |
|---|---|---|---|---|---|---|
| totalMs | 17 922 | 24 513 | 17 456 | 23 745 | 100% | 100% |
| poolWaitMs | 18 | 32 | 23 | 40 | 0.1% | 0.1% |
| preFetchMs | 12 142 | 19 025 | 11 489 | 17 561 | 69.5% | 67.1% |
| navigateMs | 136 | 166 | 123 | 338 | 0.8% | 0.9% |
| settleMs | 1 128 | 1 156 | 1 103 | 1 231 | 6.3% | 6.4% |
| fixedWaitMs | 3 624 | 4 155 | 3 955 | 4 434 | 21.3% | 23.2% |
| captureMs | 158 | 183 | 132 | 222 | 0.9% | 0.8% |
| visitMs（navigate+settle+fixedWait+capture 与事件/响应开销） | 5 050 | 5 628 | 5 528 | 5 938 | 29.3% | 31.4% |
| postProcessMs | 20 | 22 | 18 | 21 | 0.1% | 0.1% |
| persistMs | 6 | 7 | 5 | 6 | <0.1% | <0.1% |

  - **归因（方法论 §6.3）**：可归因引擎的 `navigate+settle+capture` 合计 moli ≈1.42 s（8.0%）/ chrome ≈1.43 s（8.1%），远低于 50%；`preFetch`（69.5% / 67.1%）+ `fixedWait`（21.3% / 23.2%）≈90% 为产品等待，方向与 §6.2 历史实验一致。两臂阶段分布几乎一致（同形状下 ~17.5–17.9 s/页），本层**不归因引擎**；两臂 p90 同时抬到 ~24 s 来自 `preFetch` 随机等待长尾（两臂同发，非引擎差异）。
  - **口径**：L2 / D 档（[diagnostic]）/ 32 页单波 / 4×8 / A 档等待参数（未关 `skipRpaWait`）/ MockSite / 2026-12-27 / commit `ce95033503` + dirty / bundle zip 04:19 / 证据运行目录 + `b4-diag-lines.txt`（384 行原始，128 行去重），已归档 `evidence/20261227/throughput/d-tier-moli-chrome-a-20261227` 与 `baselines/20261227/throughput/d-tier-moli-chrome-a-20261227`。
- **说明与遗留**：lightpanda 侧 D 档已补测，见 §10.22；`skipRpaWait`/`skipPostFetch` 变体同法可出 A/B 阶段表；`T_queue`、`T_targetCreate` 未单列（后者含在 `poolWaitMs`，量级 20–45 ms）。当时未提交的 D 档打点代码随后并入 `d32aab335c`（§10.26）。

### 10.22 D 档补测：lightpanda vs Chrome（2026-12-27 04:30–04:34）

- **命令**：`pwsh bin/tests/lightpanda/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 32 -Concurrency 32 -Waves 1 -ChromeContexts 4 -ChromeTabs 8 -ArmOrder lightpanda-first -LoadOptions '-scrollCount 1 -waitAfterLoad 2s' -ServerOpts '-Dbrowser4.diagnosis=true' -Out target/throughput/d-tier-lightpanda-chrome-a-20261227`；bundle zip 04:19（含 `B4DiagStages` 打点），commit `ce95033503` + dirty，后端由 harness 重启并经 `jcmd` 回读校验（`-Dbrowser4.diagnosis=true`）。`-ArmOrder lightpanda-first`：先 lightpanda 后 Chrome。
- **完整性**：两臂各 32/32、0 failed、0 pending、0 unaccounted；任务跨度 lightpanda 26 s / chrome 27 s（墙钟 30.4 / 31.5 s）；实测在飞峰值 32；运行后 chrome/lightpanda（含 WSL 内 `lightpanda serve`）残留 0。
- **`[B4-DIAG]` 提取**：后端 `logs/pulsar*.log` 中运行开始后的 `[B4-DIAG] stage=page` 原始 384 行、去重 128 行（每页 3 次重复写日志）；按首次出现顺序前 64 = lightpanda 臂（warmup 32 + 实测波 32）、后 64 = Chrome 臂；取各臂实测波 32 页。臂窗口 lightpanda 04:32:21–04:32:38、chrome 04:33:38–04:33:55（与 batch id `tf-lightpanda-wave-01-043211`、`tf-chrome-wave-01-043326` 对应）。

| 阶段（ms） | lightpanda p50 | lightpanda p90 | chrome p50 | chrome p90 | lightpanda 均值占比 | chrome 均值占比 |
|---|---|---|---|---|---|---|
| totalMs | 17 566 | 19 995 | 16 909 | 24 753 | 100% | 100% |
| poolWaitMs | 21 | 34 | 22 | 38 | 0.1% | 0.1% |
| preFetchMs | 12 775 | 15 166 | 11 735 | 19 051 | 70.2% | 67.1% |
| navigateMs | 74 | 79 | 124 | 189 | 0.4% | 0.8% |
| settleMs | 1 013 | 1 016 | 1 099 | 1 184 | 6.1% | 6.4% |
| fixedWaitMs | 3 552 | 4 065 | 4 052 | 4 472 | 22.2% | 23.5% |
| captureMs | 19 | 25 | 135 | 187 | 0.1% | 0.8% |
| visitMs（navigate+settle+fixedWait+capture 与事件/响应开销） | 4 666 | 5 172 | 5 412 | 5 966 | 28.9% | 31.5% |
| postProcessMs | 17 | 20 | 18 | 22 | 0.1% | 0.1% |
| persistMs | 6 | 7 | 6 | 6 | <0.1% | <0.1% |

（均值口径：lightpanda total 16 616.8 ms、chrome 17 278.6 ms；占比 = 该阶段均值 / 本臂 total 均值；p50/p90 为 32 页分位数。）

- **归因（方法论 §6.3）**：可归因引擎的 `navigate+settle+capture` 合计 lightpanda ≈1.11 s（6.7%）/ Chrome ≈1.38 s（8.0%），远低于 50%；`preFetch`（70.2% / 67.1%）+ `fixedWait`（22.2% / 23.5%）≈92% / 91% 为产品等待，本层**不归因引擎**。细看引擎段：lightpanda `navigate` 74 ms（比 Chrome 124 ms 低 ~40%）、`capture` 19 ms（Chrome 135 ms，lightpanda 无 DOM 特征计算开销）、`settle` 1.01 s 与 Chrome 1.10 s 接近（均为 `waitForJavascriptInjected` + `waitForDocumentSettle` 固定轮询开销主导），但引擎段占总时 <10%，不足以形成单页墙钟差异。
- **跨轮一致性**：同轮 Chrome 与 §10.21（moli-first 轮）Chrome 各阶段同量级（total 17.3 vs 17.6 s、navigate 135 vs 165 ms、settle 1.11 vs 1.13 s、capture 134 vs 136 ms、preFetch 11.6 vs 11.8 s、fixedWait 4.06 vs 4.09 s），说明打点与阶段划分稳定；p90 差异（lightpanda 20.0 s vs Chrome 24.8 s）来自 `preFetch` 随机等待长尾的抽样波动（n=32），不作引擎结论。
- **同轮 GC/CPU/内存**（`throughput.json`）：lightpanda `GcSamples=17/32.4 s`，Young 10/0.022 s、Concurrent 8/0.023 s、Full 0，总 GC 0.045 s（0.15% 臂墙钟），堆峰值 182.3 MiB；chrome 17/33.6 s，Young 6/0.015 s、Concurrent 4/0.014 s、Full 0，总 GC 0.029 s（0.09%），堆峰值 204.2 MiB。整机 CPU 峰值 lightpanda 23% / chrome 28%（均值 16.4% / 18.0%），后端 CPU 峰值 lightpanda 121% / chrome 85%（均值见 json），MockSite p50 1.2 / 1.0 ms；RSS 峰值 lightpanda 303 MiB / 4 进程 vs chrome 8 075 MiB / 124 进程。
- **口径**：L2 / D 档（[diagnostic]）/ 32 页单波 / 4×8 / A 档等待参数（未关 `skipRpaWait`）/ MockSite / 2026-12-27 / commit `ce95033503` + dirty / bundle zip 04:19。证据：`C:/Users/pereg/.browser4/evidence/20261227/throughput/d-tier-lightpanda-chrome-a-20261227`（含 `b4-diag-lines.txt` 384 行原始、去重 128 行）与 `docs-dev/copilot/baselines/20261227/throughput/d-tier-lightpanda-chrome-a-20261227`。
- **结论汇总（三引擎）**：D 档两轮（§10.21 moli vs Chrome、§10.22 lightpanda vs Chrome）下，单页 ~16.6–17.9 s 中 ~88–93% 为产品等待（`preFetch` 产品人性化等待 + `fixedWait` 2 s 等待与滚动），可归因引擎段 6.7–8.1%（lightpanda 1.11 s < moli 1.42 s ≈ Chrome 1.43 s，主要在 `navigate` 与 `capture`）。本层不支持「引擎快慢」结论；lightpanda 的引擎段略低的优势被产品等待完全淹没。

### 10.23 提交节拍压制并发：CLI 侧根因与修复（2026-12-27 16:30–17:10）

**症状**：160 页单波请求 `4 contexts × 8 tabs`（32 在飞），2 s 采样并发峰值只有 10–11（`swarm list` 任务时间戳重建峰值 13–15，起跑速率 ~3.0/s），Pages/min 93.4（4×8）/ 92.4（32×1）。产物：`evidence/20261227/throughput/disc-moli-4x8`、`evidence/20261227/throughput/disc-moli-32x1`（原始目录原在 `target/throughput/`，已移出，防 `mvn clean`）。

**逐个排除**：

| 嫌疑 | 实测 | 结论 |
|---|---|---|
| CLI 逐 URL POST 太慢 | 服务端 `POST /api/swarm/submit` 单次 13–18 ms（80 URL 共 1.06 s） | 不是 |
| 后端排队积压 | `queuedMillis`（created→started）p50 460 ms、max 1.01 s | 不是 |
| 驱动池槽位不足 | 192 页 `poolWaitMs` p50 8 ms，仅占 `totalMs` 8.8% | 不是（池子整程有空槽） |
| 上下文未启动完 | 内存 CSV 全程 4 个 moli 进程存活 | 不是 |
| CDP socket 形态 | 32×1（每 tab 独立 socket）同样只有 11 在飞 | 不是 |

**根因**：`swarm submit` 每提交一个 URL 就调用一次 `track_async_task_in_batch` → `update_async_tasks`，该调用取跨进程文件锁并整表读改写 `async-tasks.json`，成本随已跟踪任务数增长。160 个 URL 的 `createdTime` 相邻间隔中位 **326 ms**，起跑速率被钉在 3.07/s；单页耗 3.8 s，于是 `并发 ≈ 3.07 × 3.8 ≈ 12`。

**修复**（`b262a84c3a`）：新增 `track_async_tasks_in_batch`（`AsyncTaskRegistration`），整批只做一次读改写；`swarm submit` / `swarm query` 在循环后一次注册。同一测试下 24 URL 提交 6,446 ms → **385 ms**（264 → 2 ms/URL）。

**效果**（同脚本、同参数、仅换 CLI）：

| 臂 | 在飞（修复前 → 后） | Pages/min（前 → 后） |
|---|---|---|
| moli 4×8（浏览器级单 socket） | 10 → **32** | 93.4 → **223.3**（+139%） |
| moli 32×1 | 11 → **32** | 92.4 → **261.6**（+183%） |

> 适用范围：该缺陷只在 2026-12-27 的 `disc-*` 运行（`disc-moli-*` 与修复后 `disc2-*`）观测到；2026-12-26 的 §10.6–§10.8 归档运行按同一批任务时间戳重建，峰值已达到请求值（32/16/8），未受压制（见各自节首说明）。

### 10.24 公平条件四臂复测与 moli 归因（2026-12-27 17:47–20:32）

修复后 CLI，B 档（`-scrollCount 0 -requireNotBlank` + `-Dbrowser4.diag.skipRpaWait=true`），MockSite，160 页单波，全部 `Completed=160 / Failed=0 / Unaccounted=0`、时间戳并发 32/32。chrome 与 moli 在**同一次 `-Arm both` 调用**内跑，两轮交换顺序；分阶段为该臂窗口内 ~192 页的 `[B4-DIAG] stage=page` 中位（ms）。

| 臂 | 形状 | 在飞 | Starts/s | Task span | 单页总量 | navigate | settle | fixedWait | capture | RSS / 进程 | 后端 CPU 均 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| chrome（A 序） | 4×8 | 32/32 | 8.42 | 25 s | 3,793 | 108 | 1,122 | 1,765 | 168 | 17.1 GB / 250 | 72.8% |
| chrome（B 序） | 4×8 | 32/32 | 8.00 | 23 s | 3,995 | 115 | 1,181 | 1,696 | 223 | 17.0 GB / 248 | 52.9% |
| moli 单 socket（A 序） | 4×8 | 32/32 | 6.15 | 30 s | 5,195 | 734 | 1,280 | 1,865 | 292 | 850 MB / 4 | 48.2% |
| moli 单 socket（B 序） | 4×8 | 32/32 | 5.52 | 33 s | 5,761 | 865 | 1,323 | 1,931 | 336 | 847 MB / 4 | 40.6% |
| moli 每 tab socket | 4×8 | 32/32 | 6.40 | 29 s | 4,958 | **799** | 536 | 2,106 | 389 | 934 MB / 4 | 109.7% |
| moli | 32×1 | 32/32 | **8.00** | **24 s** | **3,922** | **165** | 1,185 | 1,724 | 234 | 2.3 GB / 32 | 116.8% |
| lightpanda（另脚本，参考） | 4×8 | 32/32 | 10.0 | 19 s | — | — | — | — | — | 336 MB / 4 | 64% |

**结论**：

1. 同条件下排名（`Starts/s`）：lightpanda 10.0 > chrome 8.0–8.42 > moli 32×1 8.0 > moli 4×8 5.5–6.4。同序配对：moli 4×8 的起跑速率比 Chrome 低 27%（A 序 6.15 vs 8.42）/ 31%（B 序 5.52 vs 8.00），两序一致；每 tab socket 的 6.40 落在同一区间。
2. 差距归因（moli 4×8 − chrome，两序区间）：**navigate +620…+750 ms**（占 moli 多耗时间约 45%）、capture +70…+170、settle +140…+160、fixedWait +100…+235、postProcess +17…+24；`poolWait` 两臂都只有几十毫秒。
3. **传输层不是原因**：给 8 tab/进程改成每 tab 一条 socket 后 navigate 仍是 799 ms（p10 337 / p90 1,173），total 只降 4%。
4. **原因在引擎的进程内页面并发**：32×1 时 navigate 165 ms（p10 75 / p90 490）、整页 3,922 ms，回到 chrome 的 3,793–3,995 区间。4×8 的后端 CPU 只有 40–48%（在等），32×1 升到 117%（在算）。
5. `moli-multi-browser-tab-simulation-plan-2026-12-17.md` §16.1 的"1 默认 context × 8 tab → 3242 ms 8/8"是在 1.5 s 延迟的本地服务器上按总时长衡量，掩盖了每页被拉长 4–5 倍的事实。

**口径（新增）**：

- `Pages/min`（wall）含臂启动，chrome/lp 臂有 37–41 s 落在首任务之前，**不可跨臂比较**；跨引擎只用 `Starts/s` 与 `Task span`，或单列启动耗时。
- `bin/tests/moli/run-swarm-throughput.ps1` 已加：按任务时间戳重建并发曲线、`Starts/s`、`Median task`，以及 `-MinInFlightRatio`（默认 0.8）硬门禁——实测峰值低于声明并发的 80% 时该轮判无效。

### 10.25 "一页一进程"产品改动：试做后回退（2026-12-27 20:2x–20:4x）

依据 §10.24 的第 4 条，试做了"moli 一页一进程"：`BrowserBinaryResolver` 新增 `prefersProcessPerTab`，`PulsarSessionManager.clampSwarmConcurrency` 在收到该标志时把 `contexts × tabs` 保持总并发不变摊成 `(contexts × tabs) × 1`（`browser4.swarm.max-processes` 默认 32 封顶，超出部分回流成 tab）。

验证：`swarm create --channel moli --max-browser-contexts 4 --max-open-tabs 8` 回显 `contexts=32, max-tabs=1`，在飞 32/32，但 Pages/min 212.9（6.4 starts/s、单页中位 5 s），低于显式 32×1 的 277.5（8.0/s、4 s）；同形状两次测量差异属 n=1 噪声，无法据此宣称收益。

**决定：回退**。理由：moli 一个 `--profile-dir` 只能被一个进程占用（`moli-multi-browser-tab-simulation-plan-2026-12-17.md` §16.1 探针：第二个进程因 profile 锁竞态起不来），所以"多 tab 共享同一 profile"与"一页一进程"互斥；产品保持"一个 context 内多 tab 共享 profile"的语义，引擎的进程内并发特性不作为默认形状修改依据。同批移除的还有 `moli.single-socket` A/B 开关（§10.24 第 3 条已证明它不影响 navigate）。

**提交**：`b262a84c3a`（CLI 提交节拍修复 + 脚本门禁）、`59fddce921`（§11.1/§11.2 方向修正、README 差异 #16）、`1d14c81760`（moli profile/tab 语义注释）。本节数据均来自修复后的 bundle。

### 10.26 文档复查与修正（2026-12-27）

复查方式：把正文数字与仓库内 `docs-dev/copilot/baselines/`、`C:/Users/pereg/.browser4/evidence/` 的归档产物逐项对账，并核对 `git` 提交/工作区状态、当前源码行号链接、脚本参数与单测数量。

已核对无误：§10.13–10.16 的四份 `fair-metrics.json`（中位和、比值、逐例分布、RSS/进程、`extraMavenArgs`）；§10.6–10.7 与 §10.8 的每臂页/分、CPU 峰/均、MockSite 延迟、GC 列；§10.19、§10.21 的 1248/Chrome 探针 `tabs.md` 与 GC 冒烟、D 档两轮的 `throughput.json`、`b4-diag-lines.txt` 384 行；`B4DiagStagesTest` 2 例 + `B4DiagnosisTest` 4 例 = 6 例；`placeholder.png` 68 字节；两脚本 `-Site custom`、`-MinInFlightRatio`、`Resolve-Jstat` 等能力存在；`bin/tests/chrome/probe-chrome-tabs.ps1` 与已引用提交哈希均存在。第二轮续查：§7.1 P0 冒烟 4 组数字（`evidence/20261225/throughput/p0-*`，含 16/16、0 unaccounted、RSS/样本数、CPU、形状 4×8、`dirty=false`）；§10.9 L5-a 六张探针表（3 站 × 2 引擎 × N=1/2/4/8 的命中/p50/p90/RSS，含 lightpanda books 17.75–22.83 s、quotes 1.61–6.56 s）与 L5-b 六个运行的 ok/wall（数值即 `Waves[0].wallClockSeconds`，与表中 6 行逐一相符）；§3.3 站点 selector 与 `docs-dev/test-scraping-sites.md`（`.product_pod h3 a`、`.product_main h1`、`li.product`、`.product_title`、`.woocommerce-Price-amount`、`div.quote` 10 条）；`run-fair-comparison.ps1` 的 `-Rounds/-Warmup/-Stage/-Out/-ExtraMavenArgs/-DryRun` 与 lightpanda 侧 `-ModuleOnly`、`run-channel-comparison.ps1` 的 smoke/core/interaction/boundary 四 stage、两套 README 的「B 档的两个前置条件」；§10.5 两处协议修复代码（`runBlocking { channel.send(payload) }`、`sendLock = Any()` + `synchronized`）；§10.17 的 `capabilities` 嵌套与 §10.20 的 `CHROMIUM_RESTRICTED_PORTS`/`createEphemeralServer`/`fixturePortAvoidsRestrictedPorts`。

本次修正：

1. **§10.6–§10.8 的"在飞被提交节拍压制"警告与归档数据不符**：三节归档运行的 `*-wave-01-list.txt` 任务时间戳按脚本算法重建的并发峰值分别为 32/32（P3 各 8 个臂）与 8/8、16/16、32/32（P4 t2/t4），与采样峰值 32–34、8–16 一致，不存在"实际只有 ~10–12"。警告已改为口径提示（`Pages/min` 为含引擎启动的臂墙钟、跨引擎改用 `Starts/s`/`Task span`），并补上从同一批时间戳重建的 `Starts/s`：moli 6.40–6.96 vs Chrome 7.27–8.00（低 4–17%），lightpanda 9.41–10.00 vs Chrome 7.27–7.62（快 23–38%）。
2. **§10.23 症状数字更正**：`disc-moli-4x8`/`disc-moli-32x1` 的 10–11 是 2 s 采样峰值；任务时间戳重建峰值为 15/13（起跑速率 ~3.0/s）。该缺陷只影响 `disc-*` 批次，已在 §10.23 末尾注明适用范围。
3. **§10.24 / §11 的"moli 4×8 比 Chrome 慢 27–45%"改为可复算口径**：原区间混用了"moli 相对 Chrome 低多少"与"Chrome 相对 moli 高多少"两种分母；现写为同序配对低 27%（A 序 6.15 vs 8.42）/ 31%（B 序 5.52 vs 8.00），lightpanda 快 19–25%（10.0 vs 8.0–8.42）。§11.1 L3/E 行与 §11.2 同步改写：撤回"旧结论在节拍压制下测得"（该批任务时间戳峰值同为 32/32），E 档 8/16/32 并发梯度恢复为有效结论；§11.3 并发口径条目重写。
4. **§11.1 L1a/B 行更新为修复后 bundle 的重测结果**：lightpanda B 中位 1.02（落 0.90–1.10 持平带内；逐例 lp 更快 12 / Chrome 更快 1 / 持平 50），旧 1.097（b2，修复前）仅作历史记录；同时删掉误挂在该行的 L3 吞吐噪声带（Chrome 8.1% 等属 §10.6/§10.7）。引用区间由 §10.14–10.16 更正为 §10.13–10.16；§10.11 L1 准出行同步更新。
5. **归档与代码状态**：baselines 当时为 85 文件（38 个运行项、84 个摘要文件 + `manifest-20261227.json`，约 695 KB；补归档 11 个 `disc*` 运行后为 49 个运行项、107 文件约 761 KB，见 §11.3），`20261226/comparison` 在仓库内只归档 4 个公平计时目录（evidence 的 8 个含被取代的 a2/b2）；§10.21 #3 的"8 个目录 / 80 文件 / 约 0.5 MB"已更正。代码状态由"13 项未提交"更正为工作区干净：`d32aab335c` 已含 13 项改动，其后 `59fddce921` → `53710d8362` 均已提交。
6. **过期源码行号链接修正**：§7.4 `Browser4WebDriver.kt#L2342`→`#L2511`；§7.5 `Browser4WebDriver.kt#L2316-L2426`→`#L2511-L2602`、`BrowserTabToolExecutor.kt#L1186-L1262`→`#L1220-L1311`、`HtmlRenderer.kt#L85-L98`→`#L89-L103`、`EcControllers.kt#L105-L115`→`#L106-L117`（`AgentToolManager.kt#L1193-L1240` 未变）。
7. 标题由"待审查"改为"已审查"，与状态行一致。
8. **§10.11 的 "profile mode 只在 `provenance`/脚本层记录"不成立**：`throughput.json.provenance` 只有 commit/dirty/chrome/引擎/java/os，脚本也不写 profile mode，`*-create.txt` 只回显 `contexts=…, max-tabs=…`。该行已改为"profile mode 未落入任何吞吐产物，引用时须另行记录或视为缺失"，并补上 `Requested*/Effective*/ShapesMatch` 与两路 in-flight 峰值。
9. **§10.9 L5-b 的"墙钟"歧义**：表中 6 组数字（40.1/29.4、42.8/28.8、31.7/28.8、25.9/28.9、28.7/26.0、25.8/25.8）是 `Waves[0].wallClockSeconds`（单波墙钟，不含臂启动；臂墙钟多 1.4–2.3 s），与 §10.24 的"`Pages/min` 用臂墙钟"是不同口径；已在表前注明，并补两臂 `in-flight peak 4`。
10. **§2 P0 第 1 步的"当前有 1 个 `coverage-exclusions.psd1` 改动"已过时**：该改动早已单独提交为 `79a0a0edb1`（§4），改为"当时…已提交，此后每轮开跑前工作区应为干净"。
11. **§10.10 进度表的归档计数与提交状态已过期**：`evidence/20261226/comparison` 实为 8 个 P2 目录（a2/a3/b2/b3 × 2 引擎，各 65 个文件，与 §10.13–10.16 的"65 个文件"一致，原写"4 个"）、`throughput` 34 个运行目录（原写 32）、`probe` 9 个运行目录（moli 5 + lightpanda 4，原写 7），并补上漏列的 `fix18-navigation`（2 份 E2E 日志，§10.20 引用）；"提交：未提交"改为"已完成（`d32aab335c` 等）"。
12. **§10.12 单测例数前后不一**：该节第 3 条写"5 例"（补 `isWindows()` 之前），后文又写"6 例"；现按时间顺序注明"5 例…补 `isWindows()` 后共 6 例"，实测文件恰为 6 个 `@Test`。
13. **§10.24/§10.25 的 "§16.1" 是悬空引用**：本计划与方法论文档（`moli-vs-chrome-test-methodology-2026-12-19.md`，其 §16 是准出检查单，无 §16.1）都没有 §16.1；"3242 ms 8/8"与"两个进程共用同一 profile 起不来"出自 `docs-dev/copilot/moli/moli-multi-browser-tab-simulation-plan-2026-12-17.md` §16.1（第 40/559/563 行），两处已补全文档名。
14. **`target/` 里被引用的 `disc*` 产物已移出**：11 个运行目录整目录移到 `C:/Users/pereg/.browser4/evidence/20261227/throughput/`（原始 `*-wave-01-list.txt`、`*-submit.txt`、`*-memory.csv` 等一并保留），`throughput.json/md` 摘要拷入 `docs-dev/copilot/baselines/20261227/throughput/` 并在 `manifest-20261227.json` 追加 `layer=L3-DISC` 条目；§10.23 的产物路径、§10.26 遗留项与 §11.3 已同步改写。

未改动、仅部分复算的部分：

- §10.24 第 2–4 条的分阶段中位（navigate/settle/fixedWait/capture 等）来自运行期 `[B4-DIAG]` 日志，未落盘：`evidence/20261227/throughput/disc*/`（原在 `target/throughput/`）只有 `*-submit/list/gc.txt`、`*-memory.csv` 与 `throughput.json/md`，没有后端 console 日志，故无法独立复算，只能按其时终端输出引用。
- §10.1–§10.4（a2/b2，修复前 bundle）的汇总值已复核并与 `evidence/20261226/comparison/p2-*/fair-metrics.json` 一致：moli A 193.73/170.43（0.88，51/1/11）、B 192.65/163.62（0.849，57/0/6）；lightpanda A 205.12/225.15（1.098，18/10/35）、B 218.53/239.74（1.097，10/14/39）；内存峰值 moli 199.2/222.0 MiB（4 进程）、lightpanda 597.8/640.2 MiB（16/18 进程）、chrome 2668.8–2684.8 / 2672.9–2676.4 MiB。未复算的是逐轮序列（如 lightpanda 6→8→10→13→16 进程、逐轮 RSS/墙钟）：汇总只保留峰值，逐轮值需回逐轮 CSV 才能核对。
- §7.3/§7.4 的 Chrome ~30 s 卡顿诊断（21 次慢导航、`/ec/dp`、受控复现 22.3 s）依赖当时后端日志与手工复现，日志未进归档摘要；其修复与复验结论由 §7.5/§8.1 的 E2E 证据支撑，本轮不重算。

---

## 11. 总报告与结论（截至 2026-12-27 汇总）

> 本节只做跨层汇总；每个数字的完整口径（层 / 档 / 形状 / 样本量 / commit / dirty / 引擎版本 / 日期 / 证据路径）见对应小节，不在此重复。仓库内归档摘要：`docs-dev/copilot/baselines/{20261226,20261227}/` + `docs-dev/copilot/baselines/manifest-20261227.json`（107 文件约 761 KB）；完整产物（逐轮 CSV/XML、原始日志行）：`C:/Users/pereg/.browser4/evidence/{20261226,20261227}/`。测试与代码改动已全部提交：`d32aab335c`（13 项改动：Chrome 探针、GC 采样、D 档打点 + 单测、README/baselines、`MCPToolControllerE2ETest` 夹具端口修复）、`59fddce921`、`b262a84c3a`、`1d14c81760`（§10.25），以及后续文档口径提交 `3a82600999`、`3967351abb`、`d9b7a46f30`、`5cfb1421d9`、`eeb27ddba1`、`44df5704d2`、`53710d8362`（见 §10.26 复查）；§10.26 复查与 `disc*` 归档产生的本次修改尚未提交。

### 11.1 按层结论总表

| 层 | 回答的问题 | 结论 | 依据与口径 |
|---|---|---|---|
| L0 | 两引擎是否功能等价 | moli 75 例与 Chrome 同判（`open_session` 扁平 `profileMode` 系测试调用形状问题，§10.17/#7 修正后 boundary 2/2 通过）；lightpanda 73 SAME-PASS + 2 个已声明引擎缺口（#12 iframe、#13 dialog），无新增 `CANDIDATE-FAIL` | §7.2、§10.17；2026-12-25/26 |
| L1a / A 档 | 产品默认单页耗时（用户体感路径） | moli 引擎更快：比值 ≈0.88（0.877，5+1 轮）；lightpanda 与 Chrome 持平：比值 ≈1.08（1.078） | §10.13–10.16；5+1 轮，ratio = 引擎 / Chrome |
| L1a / B 档 | 关闭产品等待后的引擎计时成本 | moli 仍更快（0.878）；lightpanda 与 Chrome 持平（中位 1.02，落 0.90–1.10 带内；逐例 lightpanda 更快 12 / Chrome 更快 1 / 持平 50）。旧 bundle（WSL 进程回收修复前）lightpanda 为 1.097，仅作历史记录 | §10.13–10.16；5+1 轮，ratio = 引擎 / Chrome；B 档阈值以本档实测为准，不沿用 A 档数值 |
| L3 / B 档 | 去等待端到端吞吐（160 页） | **2026-12-27 修正（§10.24）**：公平并发（32/32）下 lightpanda 比 Chrome 快 19–25%（`Starts/s` 10.0 vs 8.0–8.42）；moli 4×8 同序配对低 27%（A 序 6.15 vs 8.42）/ 31%（B 序 5.52 vs 8.00）；moli 32×1 与 Chrome 持平（8.0）。2026-12-26 四轮 ABBA（§10.6–10.7，任务时间戳峰值同为 32/32）按同批时间戳重建 `Starts/s`：moli 6.40–6.96 vs Chrome 7.27–8.00（低 4–17%）、lightpanda 9.41–10.00 vs Chrome 7.27–7.62（快 23–38%），与 §10.24 同向；`Pages/min`（墙钟，含臂启动）不可跨臂比较 | §10.6–10.7 + §10.23–10.24；ABBA 4 轮、两序交换、`-requireNotBlank` |
| E 档 | 瓶颈归属（8/16/32 在飞） | 三档在飞峰值分别 8/8、16/16、32/32（任务时间戳与采样一致），吞吐随并发上升但增速递减（页/分：Chrome 126.8→215.7→293.6；moli 114.6→197.1→283.6，比值 0.904/0.914/0.957；lightpanda 126.0→234.1→367.9，比值 0.998/1.048/1.270），整机 CPU 峰值 45–75%、MockSite p50 ≈1 ms → **32 在飞未撞顶**；lightpanda 优势来自高并发扩展性。公平并发复测（§10.24）排名 lightpanda > Chrome > moli 32×1 > moli 4×8 | §10.8 + §10.23–10.24；160 页单波三档 |
| C 档 / L5 | 裸 CDP 容量上界与真站稳定性 | moli 探针 1248/1248（p50 16.78 s）；lightpanda 单连接探针 1248/1248（p50 11.14 s）；Chrome 同构探针 N=1/2/4/8 全命中（RSS 487→512.5 MiB / 11 进程，不跑 1248）；L5-a 3 站 N=1/2/4/8 全部 `content=N/N`，L5-b 6 次运行 4/4 ok | §10.19、§10.21 #2、§10.9 |
| L2 / D 档 | 单页耗时多少落在引擎、多少落在流水线 | moli vs Chrome：可归因引擎段 8.0% / 8.1%（≈1.42 s / 1.43 s）；lightpanda vs Chrome：6.7% / 8.0%（1.11 s / 1.38 s）；`preFetch`（67–70%）+ `fixedWait`（22–24%）≈90–93% 为产品等待 → **不归因引擎** | §10.21、§10.22；32 页单波，A 档等待参数，`-Dbrowser4.diagnosis=true` |
| 采样与工具 | 结论是否可复现、可归因 | 已补：fair 采样器 Chrome 归属修复、吞吐 provenance、E 档整机/后端 CPU 与 MockSite 延迟、`jstat` JVM GC（各臂 GC 仅 0.06–0.15% 墙钟，非瓶颈）、Chrome 裸 CDP 同构探针、D 档诊断打点（`B4DiagStages`，默认关闭零影响）、基线摘要进仓库 | §0、§10.21–10.22 |

### 11.2 汇总结论（一句话）

- **用户体感路径（A 档）**：三引擎单页 ~17–18 s 中约 90% 是产品等待（`preFetch` 随机/人性化等待 + `fixedWait` 2 s 与滚动），引擎相关阶段合计 <10%（安排：lightpanda ≈1.11 s、moli ≈1.42 s、Chrome ≈1.43 s）。因此 A 档的差异首先反映产品等待与流水线，而非引擎。
- **引擎成本路径（B 档）**：去掉等待后，moli 的单页计时（A 0.877 / B 0.878，即约为 Chrome 的 88%）快于 Chrome；但在**公平并发**（32/32，§10.24）下 4×8 的 `Starts/s` 比 Chrome 低 27%（A 序）/ 31%（B 序），差距集中在 `navigate`（+620–750 ms/页）——原因是引擎的进程内页面并发，不是传输层（每 tab 独占 socket 仍是 799 ms）；1 页/进程时整页 3.9 s、与 Chrome 的 3.8–4.0 s 持平。lightpanda 单页计时持平（A 1.078 / B 1.02，均落 0.90–1.10 带内），公平并发下端到端比 Chrome 快 19–25%（2026-12-26 四轮按 `Starts/s` 为 23–38%，同向）。
- **高并发路径（E 档）**：三档在飞 8/16/32 均达到请求值（任务时间戳峰值 8/16/32，采样峰值一致），吞吐随并发上升但增速递减，且 32 在飞仍未撞顶（整机 CPU 45–75%、MockSite ~1 ms）；公平并发排名为 lightpanda（10.0 starts/s）> Chrome（8.0–8.42）> moli 32×1（8.0）> moli 4×8（5.5–6.4），lightpanda 的优势来自扩展性而非单页速度。
- **方法层**：D 档阶段表证明「单页慢/快」必须分阶段解释；E 档证明「A 档无差距」不能在低并发下外推为引擎结论；C 档给出容量上界；L0/L5 给出功能与真站稳定性边界。

### 11.3 未决与已知限制

- **未跑（可选）**：`skipRpaWait`/`skipPostFetch` 变体的 D 档阶段表；`T_queue`、`T_targetCreate` 单列（后者含在 `poolWaitMs`，实测 20–45 ms）。
- **残余风险**：Chrome B 档偶发 408 在当前 bundle 未复现（§10.18，必须保留 `-requireNotBlank`）；`browser_navigate` 落到错误页仍返回 OK 的产品语义、其余 E2E 夹具服务器受限端口风险（§10.20，仅记录）。
- **引擎能力边界**：lightpanda #12 iframe、#13 dialog（引擎侧，不在本轮范围）。
- **D 档口径限制**：仅 A 档等待参数、32 页单波、n=32/臂；p90 差异受 `preFetch` 随机等待长尾影响，不作引擎结论；lightpanda 段 `capture` 执行了同一步 DOM 特征计算，但其 `getBoundingClientRect` 只是流式近似（`vi` 非空、坐标不可信：`h1` 为 `0 0 1920 20`，Chrome 同页为 `382.5 22 750 45.09`），该步因而便宜，其 19 ms 不可单独解释为性能优势（证据见 `bin/tests/lightpanda/README.md` 差异 #16）。
- **代码状态**：测试与代码改动均已提交：`d32aab335c`（13 项改动：Chrome 探针、GC 采样、D 档打点 + 单测、README/baselines、`MCPToolControllerE2ETest` 夹具端口修复）、`59fddce921`、`b262a84c3a`、`1d14c81760`（§10.25），以及后续文档提交 `3a82600999`、`3967351abb`、`d9b7a46f30`、`5cfb1421d9`、`eeb27ddba1`、`44df5704d2`、`53710d8362`；仅本文件的 §10.26 复查修改尚未提交。
- **并发口径（2026-12-27 修正，§10.23–10.25）**：CLI 提交节拍缺陷（`swarm submit` 每 URL 一次跨进程锁 + 整表读改写）只在 2026-12-27 的 `disc-*` 运行观测到（`disc-moli-4x8` / `disc-moli-32x1` 并发峰值 10–11、页/分 93.4/92.4；修复后 `disc2-*` 达 32/32、223.3/261.6）。§10.6–§10.8 的归档运行任务时间戳与采样峰值均为请求值（32/16/8），未受该缺陷压制；其 `Pages/min` 为含引擎启动的臂墙钟、不可跨臂比较。跨引擎一律用 `Starts/s` 或 `Task span`。
- **数据归档（2026-12-27 补做）**：§10.23–§10.25 的 11 个 `disc*` 运行（`disc-moli-4x8`、`disc-moli-32x1`、`disc2-{chrome-4x8,lightpanda-4x8,moli-4x8,moli-32x1}`、`disc3-a`、`disc3-b`、`disc4-moli-32x1`、`disc5-moli-4x8-per-tab-socket`、`disc6-moli-proc-per-tab`）已从 `target/throughput/` 整目录移到 `C:/Users/pereg/.browser4/evidence/20261227/throughput/`（含 `*-wave-01-list.txt`、`*-submit.txt`、`*-memory.csv`、`wave-01.txt` 等原始产物），`throughput.json/md` 摘要另拷入 `docs-dev/copilot/baselines/20261227/throughput/<run>/` 并在 `manifest-20261227.json` 追加 `layer=L3-DISC` 条目；仓库内 baselines 现为 107 文件约 761 KB。后端 console 日志（`[B4-DIAG]` 行）当时未保留，仍不可复算（见 §10.26）。
