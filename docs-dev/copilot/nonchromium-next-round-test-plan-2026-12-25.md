# 非 Chromium 引擎下一轮对比测试计划（2026-12-25，待审查）

- 状态：已审查（2026-12-25）。审查结论：两引擎都跑完整 4 个 stage；fair 计时正式轮次用 5 轮；批准 P4 所需的 CPU/MockSite 采样脚本改动；新增 `-Site custom` 跑 L5-b 小批产品链路。P4 采样与 `-Site custom` 脚本能力已完成并验证，参照本文件顺序执行。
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

仍未做、不在本轮批准范围：D 档分阶段耗时打点（需改产品代码）、Chrome 腿裸 CDP 同构探针、基线证据归档。

---

## 1. 测试框架与现有能力（沿用）

| 问题 | 层 / 档 | 资产 | 现状 |
|---|---|---|---|
| 两引擎是否功能等价、差异归谁 | L0 | `run-channel-comparison.ps1` + `summarize-channel-comparison.ps1` | 可用；每阶段 1 轮 |
| 测试框架内单页用例成本（含产品默认等待） | L1a / A 档 | `run-fair-comparison.ps1` | 可用；修复了 RSS 采样与聚合 |
| 关闭产品等待后的单页引擎成本 | L1a/B 档 | 同上 + `-ExtraMavenArgs '-Dbrowser4.diagnosis=true,-Dbrowser4.diag.skipRpaWait=true'` | 脚本已支持透传；moli 与 lightpanda 均未按本档出过完整 3+ 轮报告 |
| 单页耗时分解（排队/取前等待/导航/就绪/后处理） | L2 / D 档 | 无结构化字段，依赖临时诊断 | **缺口**：需要后端打点或日志时间戳方案（改动产品代码，需批准） |
| 端到端吞吐与资源（MockSite） | L3 / A 档 | `run-swarm-throughput.ps1` | 可用；已补 provenance、CPU/后端 CPU/MockSite 延迟采样；支持 `-ArmOrder`、完整性/形状校验、三档 RSS |
| 端到端吞吐（去等待） | L3 / B 档 | 同上 + `-ServerOpts` 诊断开关 + `-LoadOptions '-scrollCount 0 -requireNotBlank'` | 脚本能力已在，尚未作为正式一轮执行；噪声带需重测 |
| 瓶颈归属（并发梯度 + 整机 CPU） | E 档 | 采样 job 已采集整机 CPU、后端 CPU、MockSite 延迟 | 能力已补齐（2026-12-25）；并发梯度按 P4 参数手动/循环跑 |
| 引擎容量上界（裸 CDP 并发标签页） | C 档 | `probe-moli-tabs.ps1` / `probe-lightpanda-tabs.ps1` | 可用；Chrome 腿同构探针仍缺（方法论缺口 #2） |
| 真实站点抽样 | L5 | 两个探针 + `-Site custom` 产品链路 | moli 有历史真站基线（2026-12-19）；lightpanda 仅在 MockSite 验证过；详见 §3 |

---

## 2. 下一轮测试计划（MockSite，按序执行）

### P0 环境与框架自检（必须，先于任何结论）

目的：证明本轮拿到的数字来自当前源码、格式正确、采样不再静默缺失。

1. 清理工作区与残留：`git status --short` 确认无与本轮无关的改动（当前有 1 个与测试框架无关的
   `coverage-exclusions.psd1` 改动，需确认保留或还原以免 `provenance.dirty=true`）；`b4w.ps1 stop`；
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
  JVM GC 采样未做（JVM GC 不在 Windows perf 计数器内，需 jcmd/JMX，本轮不引入）。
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
