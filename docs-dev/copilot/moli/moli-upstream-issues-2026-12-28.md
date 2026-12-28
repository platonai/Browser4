# moli 引擎侧问题与待确认事项（2026-12-28）

> 本文随 issue [#664](https://github.com/platonai/Browser4/issues/664) 提交，供 Moli（Lexmount）团队直接阅读并逐条答复。
> 每条给出 **现象 / 两侧实测 / 最小复现 / 归属 / Browser4 侧临时规避 / 期望答复**；
> 归属只写实测支持的结论，验证不足的写「待区分」并附判别实验，不做事后解释。
>
> **致谢**：感谢 Moli（Lexmount）团队在 issue [#664](https://github.com/platonai/Browser4/issues/664) 中的讨论、逐条回复，以及提供的支持包。
>
> 依据文档：`docs-dev/copilot/nonchromium-next-round-test-plan-2026-12-25.md`
> §10.23–§10.25、§11；`docs-dev/copilot/moli-vs-chrome-throughput-comparison-2026-12-23.md`；
> `bin/tests/moli/README.md` 差异表；仓库内摘要 `docs-dev/copilot/baselines/{20261226,20261227}/` + `manifest-20261227.json`。

## 0. 测试环境与口径

| 项 | 值 |
|---|---|
| 引擎 | moli 1.1.32（`moli serve --host … --port … --layout --profile-dir …`） |
| 对照 | Chrome 159.0.8154.113（同一 Browser4 自动化实例） |
| 产品 | Browser4 4.17.10-SNAPSHOT，2026-12-27 修复后 bundle（`b262a84c3a` 起） |
| 机器 | Windows 11 10.0.26300，20 核 / 31.7 GB；JDK 25（GraalVM） |
| 站点 | MockSite `http://localhost:18080`，商品页 `/ec/dp/*`，判据 `#productTitle` |
| 计时 | 任务时间戳（`swarm list` 的 `Batch window`），不用 CLI 墙钟 |

**测量档位（A / B / C 三档）**：三档走的是不同的执行链路，回答的问题不同，**不能跨档比较**：

| 档位 | 链路 | 关键参数 | 回答的问题 | 用途与限制 |
|---|---|---|---|---|
| **A 档** | 产品默认链路 | 默认 `-scrollCount 1 -waitAfterLoad 2s` | 用户体感耗时 | 单页 ~17–18 s 中约 90% 是产品等待（fetch 前 1–10 s 随机等待 + 2 s 固定等待），**不能**用于引擎排名 |
| **B 档** | 产品链路，跳过产品内建等待 | `-Dbrowser4.diag.skipRpaWait=true` + `-LoadOptions '-scrollCount 0 -requireNotBlank'` | 引擎成本 | 跨引擎只比 `Starts/s` 与任务跨度；E1 并发对比与 §5 单页计时均取此档 |
| **C 档** | 裸 CDP，绕过 Browser4 产品链路 | `probe-moli-tabs.ps1` 等直接建连接与标签页 | 容量上界（单 profile N 标签页、内存等） | 只作上界参考，不与 A/B 档同表比较；§5 容量行、E1 裸 CDP 观察为此档 |

- 不引用旧口径「moli 比 Chrome 稳定快 10–13%」（出自 [吞吐对比 2026-12-23](../moli-vs-chrome-throughput-comparison-2026-12-23.md)）：该数字采集于 Browser4 侧 `swarm submit` 提交节拍缺陷（实际在飞仅约 10–12，低于目标并发）下，已撤回；详见 §8。

## 0.1 答复状态（基于 [#664](https://github.com/platonai/Browser4/issues/664) 评论，2026-12-28 核对）

| 条目 | 状态 | 答复摘要 |
|---|---|---|
| E1 | **部分答复** | 只答复推荐形状「一个 moli 进程一个活动页，并行就每 worker 一个进程」；**是否支持多个 tab/网页共享同一 profile 目录**、连接池默认 6/主机、per-target 配额、判别实验结果均未答 |
| E2 | 未答复 | — |
| E3 | **已答复 · 已修复** | 1.1.32 补齐 `initialPriority` / `referrerPolicy`（lexmount/moli#4632）；Browser4 侧 270 请求实测缺失 0，兼容补丁在 1.1.32 上为空转 |
| E4 | 未答复 | — |
| E5 | 未答复 | 仅「每 worker 一个进程」隐含一进程一 profile，未回答锁能否放宽 |
| E6 | 未答复 | 含 E8 #1、#2 |
| E7 | 未答复 | — |
| E8 #1–#2 | 未答复 | 与 E6 同源 |
| E8 #3–#5 | 未答复 | — |
| E8 #6 | **已答复（Browser4 侧）** | `maxConcurrentPages=1` clamp（`58b6a4e94f`）+ fetcher 按上限串行（`bb265cc688`） |
| E9 | **待 Browser4 答复** | `--profile-mode TEMPORARY` 在 `swarm close` 后残留 4 个临时 profile 目录，是否有延迟清理机制（见 §2 E9） |
| E10 | **待区分** | 两页 Amazon swarm batch 在 1.1.28/1.1.32 均超时，单页 `open` 正常；Moli 侧要可复现示例（见 §2 E10） |
| §3 问题 1 | 已答复 | 一进程一页 |
| §3 问题 2–5 | 未答复 | — |

以下各条标题后的括号即按此表标注；状态为「未答复」的条目仍期待 Moli 侧确认。

## 1. 一句话

moli 1.1.32 在功能等价（L0 75 例与 Chrome 同判）、容量（单 profile 1248 标签页 1248/1248 有内容）、
内存（0.70–0.85 GiB / 4 进程，Chrome 16.9–17.1 GiB / 250 进程）三项上表现好；
**唯一影响我们产品决策的差距是「同一 profile 目录下多 tab 并发时，单页时延随 tab 数上升」**（E1），
另有 3 项 CDP 协议差异（E2–E4）与 2 项设计约束（E5、E7）需要 Moli 侧确认或修复。

## 2. 问题清单

### E1 [P0 · 性能] 同一 profile 目录下多 tab 并发时单页时延上升，起跑速率比 Chrome 低 27–31%（答复状态：部分答复，仅推荐形状）

**口径**：这里的「多 tab 并发」指**同一 context 的多个 tab/网页共享同一个 profile 目录**。测试形状按 profile 计：`4 上下文 × 8 tab` 是 4 个 profile 各 8 tab，`32 × 1` 是 32 个 profile 各 1 tab；Chrome 臂同为 4 个 profile 各 8 tab。我们关心的是同一 profile 被多个 tab 共享，不把「进程数」当作变量——moli 当前由一个 `moli serve` 进程承载一个 profile 的多个 tab，但无论引擎内部用几个进程，问题都是「同一 profile 目录下多个 tab 并发时的单页时延与起跑速率」。

**现象（产品路径，B 档，160 页单波，实测在飞 32/32，AB 两序交换）**

| 臂 | 形状 | `Starts/s` | 任务跨度 | 单页总量 | `navigate` | RSS / 进程 |
|---|---|---|---|---|---|---|
| Chrome（chrome 先） | 4 上下文 × 8 tab | 8.42 | 25 s | 3,793 ms | 108 ms | 17.1 GB / 250 |
| Chrome（moli 先） | 4 × 8 | 8.00 | 23 s | 3,995 ms | 115 ms | 17.0 GB / 248 |
| moli（chrome 先） | 4 × 8 | 6.15 | 30 s | 5,195 ms | 734 ms | 850 MB / 4 |
| moli（moli 先） | 4 × 8 | 5.52 | 33 s | 5,761 ms | 865 ms | 847 MB / 4 |
| moli，每 tab 独占一条 socket | 4 × 8 | 6.40 | 29 s | 4,958 ms | **799 ms** | 934 MB / 4 |
| moli，一页一进程 | 32 × 1（32 contexts × 1 tab） | **8.00** | **24 s** | **3,922 ms** | **165 ms** | 2.3 GB / 32 |

注：`RSS`（Resident Set Size）指进程实际驻留的物理内存；`RSS / 进程` 列为测量时刻该引擎全部相关进程的 RSS 合计与进程数（如 `17.1 GB / 250` 即 250 个进程合计 17.1 GB）。

同序配对：moli 4×8 的起跑速率比 Chrome 低 27%（chrome 先 6.15 vs 8.42）/ 31%（moli 先 5.52 vs 8.00）；
一页一进程（32×1）回到 Chrome 区间（3,922 vs 3,793–3,995 ms，`Starts/s` 8.0）。

**已排除的原因**

| 嫌疑 | 实测 | 结论 |
|---|---|---|
| CDP 传输（单 socket 复用） | 改成每 tab 一条 socket 后 `navigate` 仍 799 ms，总量只降 4% | 不是 |
| Browser4 驱动池等待 | `poolWait` 两臂都只有几十毫秒（p50 8 ms） | 不是 |
| CLI 提交节拍 | 修复后同参数在飞 32/32（修复前只有 10–12） | 不是（已计入公平条件） |
| JVM GC | 各臂 GC 占总墙钟 0.06–0.15% | 不是 |
| 并发未达请求值 | 每 2 s 采样 + 任务时间戳重建，峰值均 32/32 | 不是 |

**尚未区分、需要 moli 侧的机制（这是本条的真正请求）**

1. **多个 tab/网页共享同一 profile 目录是否为受支持的用法**：请确认同一 `--profile-dir` 被多个 tab/网页同时使用是否为官方支持或推荐的形状，单个 profile 下多 tab 并发的设计上限与建议值是什么。这一条与进程数无关：无论引擎内部用几个进程承载，我们只关心多个 tab 共享同一 profile 目录的语义与上限；
2. **同一 profile 内多 tab 共享的 HTTP 连接池**：`MoliBinaryResolver` 的 KDoc 与
   `moli-multi-browser-tab-simulation-plan-2026-12-17.md` §16.1 记录 `--http-max-host-connections`
   默认 **6/主机**。同一 profile 下 8 个 tab 访问同一主机时，该主机的请求要分两波完成；
   按 profile 计，4×8 是「4 个 profile × 6 条连接」服务 32 个在飞页面，32×1 是「32 个 profile × 6 条连接」。
   若连接池以 profile 为粒度共享（当前一 profile 一进程的实现下即如此），这与观测到的差距量级一致；
3. **同一 profile 内多 tab 的渲染/JS 执行串行程度**：同一 profile 下的并发 tab 是否共享渲染/JS 调度；若是，单页 `navigate` 是否会随同 profile 内的 tab 数上升（实测 1 tab/页约 165 ms → 8 tab/profile 约 734–865 ms）。

以上按当前实现（一 profile 对应一个 `moli serve` 进程）描述；若 moli 内部进程模型不同，请按「同一 profile 下多 tab 共享」的实际语义对应回答。

**判别实验（任一侧即可完成）**

产品侧目前只透传 `moli.resource` / `moli.block-private-networks` / `moli.http-proxy` /
`moli.user-agent` 四个键，没有透传任意引擎参数的入口，因此两条路：

```powershell
# 方式 A（moli 侧自测，最快）：同一台机器、同一页面，只把每主机连接数调高
moli serve --host 127.0.0.1 --port <p> --layout --http-max-host-connections 32 --profile-dir <dir>
# 对该实例做 8 tab 并发加载（探针的判定口径：document.body 非空或 #productTitle 命中），
# 与默认 6/主机 的同一测量对比单页时延与完成波次

# 方式 B（Browser4 侧）：临时在 MoliBinaryResolver.buildCdpStartCommand 追加该参数后，
# 按 §6 的命令重跑 4×8 的 B 档并对比 navigateMs
```

- `navigate` 回落到 ~165 ms → 主因是连接池；
- 仍 ~700 ms → 主因是同一 profile 内多 tab 的渲染并发，需要引擎侧优化。

**裸 CDP 侧观察（方向性，不作结论）**：`probe-moli-tabs.ps1` 在外部站点上，轻页无劣化
（books.toscrape N=1→8：0.79→0.44 s，静态），重页随 tab 数上升（scrapeme.live N=1/2/4/8：
3.31/3.75/6.47/11.16 s）。该组数据**未排除站点侧限流**，只作与产品路径同向的参考。

**Browser4 侧现状**：不改产品默认形状。「每 tab 独立 profile（一页一进程）」试做后已回退（原因见 E5：一个 `--profile-dir`
只能被一个进程占用，二者互斥）。当前产品形状固定为「一 context 一 profile + 多 tab（moli 当前实现为「一 `moli serve` 进程 + 多 tab」）」。

**期望答复**：① **是否支持多个 tab/网页共享同一 profile 目录**（同一 `--profile-dir`）：官方是否支持这种形状、同一 profile 下允许多少 tab 并发、并发上限由什么决定（连接池 / 渲染线程 / 内存），以及是否建议每 tab/worker 使用独立 profile；② 上述判别实验结果；
③ 若连接池是主因，是否有计划改成 per-target 配额或更高默认值。

---

### E2 [P1 · 命令支持] `PUT /json/close/{id}` 返回 405，标签页关不掉（答复状态：未答复）

**现象**：同一命令下 Chrome 正常关闭；moli 返回 405，标签页仍留在 `/json/list`，
重试报 `tab still exists`。归属：**引擎差异**（命令未实现）。

```powershell
# 最小复现：起一个 moli，拿一个 target id，然后
Invoke-WebRequest -Method Put "http://127.0.0.1:<port>/json/close/<targetId>"   # 405
Invoke-RestMethod "http://127.0.0.1:<port>/json/list"                            # 该 id 仍在
```

**Browser4 侧临时规避**：compat 层改走 `Target.closeTarget`（`MoliChromeService.closeTab`）。

**期望答复**：实现该端点，或明确声明不支持并写进文档（我们保留兼容层，但需要知道这是永久差异）。

---

### E3 [P1 · 事件字段] `Network.requestWillBeSent.request` 缺 `initialPriority`（答复状态：已答复，1.1.32 已修复）

**现象**：严格按 CDP schema 生成的 DTO 把 `initialPriority` 当非空参数，缺字段即
`ValueInstantiationException`，**每个网络事件一条堆栈**；单会话记录 **3,282** 条，
事件被整条丢弃 → 网络空闲判定、响应状态判定缺数据，并淹没其它真实错误。

```json
// moli 实际发送（节选）：request 里没有 initialPriority
{"method":"Network.requestWillBeSent","params":{"request":{"url":"…","method":"GET","headers":{…}}}}
```

**归属**：引擎差异（字段缺失），放大项是基库的严格解码（Browser4 侧已按兼容层规范处理，不改基座 schema）。

**Browser4 侧临时规避**：`MoliCdpEventPatch` 在 transport 层补齐字段，并有单测
（缺字段输入 → 事件可用、不再每事件告警）。

**期望答复**：按 CDP schema 输出该字段；或提供一份「与 Chromium 的事件字段差异清单」，
让我们不必逐个引擎试错。

---

### E4 [P1 · realm 语义] `Runtime.callFunctionOn` 把函数编译在主 frame realm（答复状态：未答复）

**现象**：iframe 内 `click` 静默无效——函数体内 `this instanceof HTMLElement` 恒为 `false`
（函数在主 frame 的 realm 编译，元素属于 iframe 的 realm）；Chrome 按元素自身 realm 编译，
同一命令正常。归属：**引擎差异**（realm/context 语义）。

```js
// 命令里被编译的函数（moli 上守卫恒 false，click 不执行）
function() { if (!(this instanceof HTMLElement)) return; this.click(); }
```

**Browser4 侧临时规避**：`MoliCdpCommandPatch` 把守卫改写为 `this.ownerDocument.defaultView.HTMLElement`。

**期望答复**：与 Chromium 对齐（在 target 元素所属 realm 编译），或说明这是刻意的设计约束。

---

### E5 [P1 · 设计约束] `--profile-dir` 是排他锁，无法「一页一进程」共享同一 profile（答复状态：未答复）

**现象**：同一个 profile 目录起第二个 `moli serve` 立刻退出：

```
Error: browser profile '<dir>' is already locked by '<dir>\moli-profile.lock'   (exit 1)
```

硬杀旧进程后，同一 profile 重启到就绪只需 502 ms。

**影响**：E1 的「每 tab 独立 profile（一页一进程）」是把 `Starts/s` 拉回 Chrome 水位的唯一已知手段，但它需要每页一个进程；
排他锁使「多进程共享 profile」不可行，只能每页一个独立 profile（32 进程 / 2.3 GB）。

**Browser4 侧临时规避**：产品固定「一 context 一 profile + 多 tab」（当前 moli 实现为一进程）；试做的「每 tab 独立 profile」改动已回退。

**期望答复**：**是否支持多个 tab/网页共享同一 profile 目录**（同一 `--profile-dir`），以及排他锁能否放宽为多进程共享或锁协商（若共享只能发生在单进程内多 tab，也请明确）；若不可，请给官方推荐的并发形状。

---

### E6 [P1 · 待区分] 主世界注入与 world 语义（答复状态：未答复）

**现象（2026-12-22～23，moli 1.1.32 上复现，现已不复现）**：不带 `contextId` 的
`Runtime.evaluate` 看不到 `Page.addScriptToEvaluateOnNewDocument` 注入的脚本，就绪探针每轮抛
`ReferenceError: __pulsar_utils__ is not defined`；8 页批次共 7,680 次 ReferenceError、
32 次就绪超时（8×4）、28 次 privacy leak、8 次 retry budget exhausted，首个任务 453 s、
8/8 于 497 s；同参数 Chrome 0 次 ReferenceError。

**归属：待区分**——可能是引擎的 world 解析差异，也可能是「Browser4 驱动未先建 isolated world 就求值」
（Chrome 臂恰好都带 `contextId`，未暴露）。按规则不得先用补丁把症状盖住，因此这里只作为问题提出。

**当前状态**：compat 层改为「探测 + 主世界补注入 + 无 contextId 的 evaluate 改道到 isolated world」
（`MoliRuntimeInjectionPatch` / `MoliRuntimeInjectionTransport`）；刷新 bundle 后症状消失，
且真实批次里改道分支命中 **0 次**，说明它是降级组合的防御网，不是常态路径。

**判别脚本（3 条命令，请 moli 侧给出预期结果）**

1. `Page.addScriptToEvaluateOnNewDocument` 注入 `window.__probe_marker = 42`；
2. 新开 target，先 `Runtime.evaluate`（**不带** `contextId`）读 `window.__probe_marker`；
3. 再 `Page.createIsolatedWorld` 拿到 `executionContextId`，带 `contextId` 读同一个值。

**期望答复**：无 `contextId` 的 evaluate 应落在哪个 world；`addScriptToEvaluateOnNewDocument`
是否只对默认 world 生效；`createIsolatedWorld` 的 world 复用语义（每 target 一个还是可多开）。

---

### E7 [P2 · 配置粒度] `--block-private-networks` 只能进程级关闭（答复状态：未答复）

**现象**：默认阻断私网（localhost 也在内）。已知两种关闭方式都是**进程级**：`moli serve` 不带
`--block-private-networks`，或设环境变量 `MOLI_BLOCK_PRIVATE_NETWORKS=false`（Browser4 探针在用后者）。
产品侧只能通过服务端配置 `-Dmoli.block-private-networks=false` 落地（重启生效），session 级无法覆盖。
同一后端因此无法同时服务「公网采集」与「本地 MockSite 验证」。

**Browser4 侧临时规避**：基准脚本默认带该 `-D`，重启后用 `jcmd <pid> VM.system_properties` 回读校验；
验收以引擎命令行不含 `--block-private-networks` 为准。产品默认仍保持阻断。

**期望答复**：支持 host 允许列表（如 `--allow-private-host localhost,127.0.0.1`）或 per-context 开关。

---

### E8 [P3 · 待确认 / 低优先]（答复状态：仅 #6 已答复，其余未答复）

| # | 事项 | 现状 | 需要的答复 | 答复状态 |
|---|---|---|---|---|
| 1 | `Page.addScriptToEvaluateOnNewDocument` 是否真生效 | 与 E6 同源，未单独验证 | 生效范围（world、新 target、iframe） | 未答复 |
| 2 | `Page.createIsolatedWorld` world 复用语义 | 未验证 | 每 target 可建几个、是否跨导航复用 | 未答复 |
| 3 | 主框架 `Page.frameNavigated` 在重定向链上是否稳定发送 | Browser4 侧用它做快照归属的第二证据（仅靠 `requestWillBeSent` 会把重定向页误判为归属不符） | 事件时序与 requestId 对应关系 | 未答复 |
| 4 | 错误页无 `errorText` 字段 | 受限端口/不可达时 moli 渲染 `chrome-error://chromewebdata/`，但没有 Chromium 的 `errorText`，产品只能靠 `href` 识别 | 是否可补该字段 | 未答复 |
| 5 | `mainResponseStatus`（HTTP 状态码）可用性 | 探针未覆盖所有路径 | 是否在所有响应上提供 | 未答复 |
| 6 | 真站高并发空页（历史 issue #664） | 1.1.28 在真站 6–12 并发 tab 时返回 200 空页；1.1.32 探针（含 MockSite 1248 标签页）未复现 | 是否有相关修复记录、当前边界 | 已答复（Browser4 侧处理：`maxConcurrentPages=1` clamp + fetcher 串行化） |

---

### E9 [P2 · 待 Browser4 答复] Swarm 模式 `--profile-mode TEMPORARY` 在 `swarm close` 后残留临时 profile 目录

**现象（Moli 团队反馈，issue #664 后续评论；macOS Apple Silicon，Browser4 v4.17.9 + moli 1.1.35）**：
`--profile-mode TEMPORARY` 下，`swarm close` 后仍残留 **4 个**临时 profile 目录，关闭 Browser4 后端 2 分钟后仍存在；
目录内含部分测试存储数据，但后续会话未继承。同一次测试中常规命名会话的临时 profile 已按预期删除，
10 个 Moli 进程与监听端口也全部释放；多 tab 爬取（2 contexts × up to 4 tabs，16 动态页）与会话隔离均正常。

**归属**：**Browser4 产品侧**，由 Moli 团队在 issue 中提出，不是引擎问题。
**待确认**：这是有意的延迟清理（deferred cleanup）机制，还是预期应在 `swarm close` 时删除。

**后续**：Browser4 侧明确清理语义；若属缺陷则修复并在 `swarm close` 时删除临时 profile 目录。

---

### E10 [P2 · 待区分] 两页 Amazon swarm 批量任务超时，单页 `open` 正常

**现象（galaxyeye，issue #664 后续评论；Windows 11）**：
同一两页 Amazon swarm batch 在 **1.1.28 与 1.1.32 上均未完成**：首个页面反复出现
`Runtime.evaluate` "No response"（每次 30 s），任务被 120 s stale-task timeout 判失败，第二个 URL 一直排队；
同一页面的单次 `open --channel moli` 正常（DOM 可读、title 返回）。

**定位**：1.1.28 上同样复现，与 1.1.32 的元数据修复无关；疑似环境因素（重页面在该网络下让 renderer
忙过 evaluate 预算），归属**待区分**，暂不作引擎结论。
**Moli 侧回应**：注意到 1.1.28/1.1.32 均出现且单页正常，愿意在拿到可复现示例后交工程团队进一步排查。

**后续**：Browser4 侧补齐可复现示例；双方对照，判定是引擎 budget/调度问题还是环境因素。

## 3. 需要 moli 团队回答的设计问题（汇总）

1. **是否支持多个 tab/网页共享同一 profile 目录**（同一 `--profile-dir`）？——不关心进程数：单进程多 tab 或多进程多 tab 均可。官方是否支持这种共享形状、同一 profile 下多 tab 并发的上限由什么决定（连接池 / 渲染线程 / 内存）？——**仅答复推荐形状（一进程一页）；「共享同一 profile 目录是否受支持」与上限决定因素未答**
2. `--http-max-host-connections` 默认 6/主机能否按站点或全局调高，代价是什么？——未答复
3. 是否以「完整 CDP schema」为目标？能否提供事件必填字段差异清单？——**部分答复：已修 request 事件的 `initialPriority` / `referrerPolicy`，未给差异清单**
4. 同一 profile 目录被多处同时使用时，排他锁是否可放宽为共享（如多进程只读共享）或锁协商？——未答复（与问题 1 同源）
5. 私网阻断能否提供 host 允许列表或 per-context 粒度？——未答复

## 4. 不属于引擎问题的部分（Browser4 侧已修，避免误判）

这些现象曾在 moli 通道上出现，但根因在 Browser4 产品侧，**不属于引擎问题**：

| 现象 | 根因 | 修复 |
|---|---|---|
| 3 个批量交互用例稳定失败（190.4 / 153.9 / 192 s；Chrome 同用例 3–6 s） | 单 socket 路径的投递死锁：读线程上同步投递，与「等响应的持锁线程」互等 | `cff8354c84`；修复后 18.87 s 通过 |
| 失败被放大成每步 ~15 s 空等 | 子进程控制台被丢弃、工厂不看退出码，只剩误导性的 `did not become ready within 15s` | `ad799117c7`：控制台落盘（有界截断）+ 非 0 退出立即失败并带出尾部 |
| `close` 后引擎进程残留、占着 profile 锁 | 非 Chromium 启动路径只有 JVM 退出钩子持有进程句柄，`close()` 杀不掉 OS 子进程 | `a34d56d482`（会话关闭时回收） |
| `Active,Disconnected` 会话被当成"还活着" | 回收判据只看状态位，不做真实探活 | watcher 每 2 s `Browser.getVersion`，连续 2 次失败即回收（见 `bin/tests/moli/README.md` #9） |
| 慢引擎被误判为死亡（Browser4base #29） | 基库契约问题 | Browser4 新增通用扩展点 `CdpLivenessProbe`，仅单 socket 路径生效（`85a69ecfcb`） |
| 160 页批次只登记 152–159 个任务 | `swarm submit` 每 URL 一次跨进程锁 + 整表读改写，且登记有竞态 | `b262a84c3a`（整批一次注册，264 → 2 ms/URL）；脚本改以种子页数为分母校验 `unaccounted` |
| 并发启动时控制 RPC 挂起 | 产品侧单 socket 控制通道 | `45aaa694e8` |

## 5. 正向数据（与 Moli 团队共享）

| 维度 | moli 1.1.32 | Chrome 159 |
|---|---|---|
| 内存 / 进程（4×8，32 在飞） | 0.70–0.85 GiB / 4 进程 | 16.9–17.1 GiB / 250 进程 |
| 每在飞标签页内存 | ≈22 MiB | ≈466 MiB |
| 浏览器主进程基线 | ≈179 MiB / 进程 | ≈216 MiB / 进程 |
| 容量（裸 CDP，MockSite N=1248） | 1248/1248 有内容，p50 16.78 s、p90 29.89 s、max 33.04 s | 未测 1248（4×8 已约 17 GiB，不具可行性） |
| 单页计时（B 档，moli / Chrome 比值） | 0.878（moli 约为 Chrome 的 88%） | 1.0 |
| 功能等价（L0） | 75 例与 Chrome 同判 | — |
| 真站稳定性（L5） | 3 站 × N=1/2/4/8 全部 `content=N/N` | 同 |

结论定位：moli 用约 1/20 的内存换来单页计时略优；**代价集中在上表的 4×8 并发扩展性**（E1），
一页一进程即可与 Chrome 持平，但受 E5 限制不能作为产品默认形状。

## 6. 复现与证据

```powershell
# 环境
pwsh ./bin/test.ps1 mock-site -Dmock.site.port=18080
$env:BROWSER4_SERVER_OPTS = '-Dbrowser.channel=moli -Dmoli.block-private-networks=false'

# C 档：裸 CDP 并发探针（同 schema，两引擎可直接对比）
pwsh bin/tests/moli/probe-moli-tabs.ps1 -Url http://localhost:18080/ec/dp/B0E000001 -ContentSelector '#productTitle' -Targets 1,2,4,8
pwsh bin/tests/chrome/probe-chrome-tabs.ps1 -Url http://localhost:18080/ec/dp/B0E000001 -ContentSelector '#productTitle' -Targets 1,2,4,8

# B 档：公平并发吞吐（ABBA 两序，含在飞峰值门禁 -MinInFlightRatio 0.8）
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder chrome-first
pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 160 -Waves 1 -ArmOrder moli-first

# 单页公平计时（5 轮 + 1 轮 warmup，剔除 skipped）
pwsh bin/tests/moli/run-fair-comparison.ps1 -Rounds 5 -Warmup 1
```

| 材料 | 位置 |
|---|---|
| 结论与方法论 | [plan §11（按层总表）](../nonchromium-next-round-test-plan-2026-12-25.md#L834-L865)、[方法论文档](moli-vs-chrome-test-methodology-2026-12-19.md) |
| 差异清单（11 条，含归属） | [bin/tests/moli/README.md](../../../bin/tests/moli/README.md) §已探明差异 |
| 吞吐/内存专项结论 | [吞吐对比结论](../moli-vs-chrome-throughput-comparison-2026-12-23.md) |
| 归档摘要 | `docs-dev/copilot/baselines/20261226/`、`20261227/`、`manifest-20261227.json`（107 文件 ≈761 KB） |
| 完整原始产物 | 逐轮 CSV/XML、`tabs.json`、`[B4-DIAG]` 行（如需可另行提供） |
| 引擎控制台 | `<profile>/browser4-engine-console.log`（本产品落盘，供双方对照） |

## 7. 建议推进顺序与验收

| 顺序 | 事项 | 负责方 | 验收 | 状态 |
|---|---|---|---|---|
| 1 | E1 判别实验（`--http-max-host-connections` 调高后重跑 4×8） | Moli 或双方 | `navigate` 是否回落到 ~165 ms，给出「连接池 / 渲染并发」结论 | 未开始 |
| 2 | E3、E2、E4 作为协议兼容 issue | Moli | 字段/命令/realm 任一项对齐后，Browser4 兼容层补丁可删并有回归测试 | E3 已完成（1.1.32）；E2、E4 未答复 |
| 3 | E5、E7 作为设计问题 | Moli | 明确答复「支持 / 不支持 + 理由」，Browser4 侧据此定产品形状与测试脚本默认值 | 未答复 |
| 4 | E6 判别脚本（3 条命令） | 双方 | 三个 world 的预期行为有书面结论 | 未答复 |
| 5 | E8 清单逐条确认 | Moli | 每条得到「支持 / 不支持 / 计划」三态答复 | 仅 #6 已答复 |
| 6 | E9 临时 profile 残留清理语义 | Browser4 侧 | 给出延迟清理或会话关闭即删的结论 | 待 Browser4 答复 |
| 7 | E10 Amazon 批量超时可复现示例 | 双方 | 给出可复现示例并定位归属 | 待区分 |

## 8. 数据口径说明

1. 「moli 比 Chrome 稳定快 10–13%」的旧口径已撤回：该数字采集于 Browser4 侧 `swarm submit`
   提交节拍缺陷（实际在飞仅约 10–12，低于目标并发）下；公平并发（B 档）下 moli 4×8 的
   `Starts/s` 比 Chrome 低 27–31%。
2. A 档不用于引擎排名：A 档单页 ~17–18 s 中约 90% 是产品等待，引擎段 <10%
   （moli ≈1.42 s、Chrome ≈1.43 s、lightpanda ≈1.11 s）。
3. 跨引擎只比 `Starts/s` 与任务跨度：含引擎启动的 `页/分`（墙钟）在 Chrome/lightpanda 侧
   有 37–41 s 落在首任务之前，不可横向比较。
4. 每条差异附 commit + dirty + 日期 + 证据路径。
