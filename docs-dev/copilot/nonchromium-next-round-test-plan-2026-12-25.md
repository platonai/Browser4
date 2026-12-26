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

> `build-runtime-bundle.ps1` 内部会执行根 `mvn clean`，已清掉 `target/` 下旧产物（含 `comparison`/`abba`/`btier`）；`probe/`、`throughput/` 与若干探针脚本已先备份并恢复至 `target/legacy-20261225/`。归档到 baselines 的建议仍未做。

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

机制：图片是子资源，`document.readyState` 在图片请求结束前一直是 `loading`；两个等待者都以 `complete` 为判据、上限 30 s——[Browser4WebDriver.kt#L2342](file:///d:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-browser/src/main/kotlin/ai/platon/pulsar/chrome/Browser4WebDriver.kt#L2342) 的 `waitForNavigationSettled` 与 [AgentToolManager.kt#L1193](file:///d:/workspace/Browser4/Browser4-4.17/browser4-agentic/src/main/kotlin/ai/platon/pulsar/agentic/tools/AgentToolManager.kt#L1193) 的 `onDidNavigate`。图片最终失败（Windows 连接超时约 21 s，picsum 还有 CDN 跳转，实测 28–30 s）后 readyState 才变成 `complete`，所以大多数慢导航**不打 WARN**；日志里 3 条 `document never became ready`（16:45:59、17:36:40、17:37:13）是极少数超过 30 s 上限的情形。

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
| A | 商品图回落改为本地 `/ec/static/img/placeholder.png`，同时去掉「placeholder 也回落」的过滤（商品本来就用这张图）；`ListPageRenderer.resolveImage` 同改，夹具页零外网依赖 | [HtmlRenderer.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-tests/pulsar-tests-common/src/main/kotlin/ai/platon/pulsar/test/server/ec/HtmlRenderer.kt#L85-L98)、[EcControllers.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-tests/pulsar-tests-common/src/main/kotlin/ai/platon/pulsar/test/server/ec/EcControllers.kt#L105-L115)、[ec/README.md](file:///d:/workspace/Browser4/Browser4-4.17/browser4-tests/pulsar-tests-common/src/main/kotlin/ai/platon/pulsar/test/server/ec/README.md#L338-L342) |
| B | 三处等待者都把 `interactive` 视为就绪（`complete` 仍优先立即返回）：规范实现 `waitForNavigationSettled`、legacy 回退 `waitForPotentialNavigation`、`onDidNavigate`；仅在 `interactive` 时打一条 debug（不再 WARN，因其已不是导航失败）；body 等待与 DOM-quiet 保留 | [Browser4WebDriver.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-core/browser4-browser/src/main/kotlin/ai/platon/pulsar/chrome/Browser4WebDriver.kt#L2316-L2426)、[BrowserTabToolExecutor.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-agentic/src/main/kotlin/ai/platon/pulsar/agentic/tools/builtin/BrowserTabToolExecutor.kt#L1186-L1262)、[AgentToolManager.kt](file:///d:/workspace/Browser4/Browser4-4.17/browser4-agentic/src/main/kotlin/ai/platon/pulsar/agentic/tools/AgentToolManager.kt#L1193-L1240) |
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
- `placeholder.png` 是否补成有效 1×1 PNG（当前 0 字节，见 §8.1）。
- Chrome 腿裸 CDP 同构探针（C 档，方法论缺口 #2，本轮批准范围外）。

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

备注：① 功能结论：两引擎在 3 站 × 4 档全部 `content=N/N`、`empty=0`；`/js/` 客户端渲染页两引擎都能命中 `div.quote`。② `books.toscrape.com` 上 lightpanda 探针单页 17.8–22.8 s，而 WSL `curl` 到该站仅 1.3–1.5 s，属引擎侧（疑似等待子资源/空闲判定），非网络；仅记录不作为对比。③ moli 探针 `-Targets 1,2,4,8` 用 `pwsh -File probe-moli-tabs.ps1` 调用时会被折叠成单值 `1248`（PowerShell `-File` 对数组参数的已知行为），本轮首次调用意外得到 N=1248：`content 1248/1248, empty 0, p50 30.06 s, p90 50.13 s, max 55.1 s, RSS 2601.1 MiB`（单独可作为单进程容量观察，不入正式 1/2/4/8 结果；正式结果用 `pwsh -Command "& 'bin/tests/moli/probe-moli-tabs.ps1' -Targets 1,2,4,8 ..."` 重跑）。lightpanda 探针 `-Targets` 用 `[string[]]` 规避了该问题。

**L5-b 产品链路小批**（`-Site custom -Seeds target/seeds/<site>-4.txt -Pages 4 -Concurrency 4 -Waves 1`，每站 ≤4 页、并发 4；两引擎各跑一次 `-Arm both`，站点间交替臂顺序；产物 `target/throughput/l5-<moli|lp>-<site>/`）。`throughput.json` 记录 `site=custom`、`seedSource=target/seeds/...`；lightpanda 侧未启动 WSL relay（直连公网）。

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
| P5 归档 | 完成 | `C:/Users/pereg/.browser4/evidence/20261226/`：`comparison`（4 个 P2 目录）、`throughput`（32 个运行目录，含修复前诊断样本与无效轮 g1）、`probe`（7 个探针目录）、`seeds`、`p3-deadlock-evidence`（4 份 `jcmd Thread.print` 线程转储 `m2/m3/m3b/f4-threads.txt`）、`partial-p3-target-throughput`（重建前备份） |
| 提交 | **未提交**（用户未要求） | `git status` 未提交改动含协议修复 2 文件、navigate 修复、harness 采样器修复、文档 |

口径提醒：所有吞吐数字均属 L3/B 档/4×8（或 §10.8 指定形状）/MockSite/当日 bundle（10:55 zip，commit `c79517a8b3` + dirty）/2026-12-26；P2 公平计时属 L1a（00:37 bundle）；L5 只作功能可达性；跨档不得换算或并列。§10.5 的两处协议修复在 10:24/10:55 bundle 中，P2 未在修复后重跑（见 §10.5 口径影响）。
