# 登录验证 L0–L2 设计（#14）

> 状态：**P1+P2+P3 已实现**（L0/L1/L2 判定器、`auth check` CLI/MCP、controller no-launch、
> `selectChannel(requireLogin=…)` 与任务级 `agent run --require-login` 产出
> `AUTH_UNVERIFIED`/`AUTH_INSUFFICIENT`，`--strict-login` 拒绝未验证的解锁；门禁/缓存/测试）。
> L2 默认关闭且必须显式 `--probe-url`；核心引擎的真实 Chrome e2e 已补（6 场景）；`browser.login.*`
> 配置与每 host 限流已实现；核心/CLI/agent 真实浏览器 e2e 均已补（CLI/agent 需重建 bundle）。
> 日期：2026-12-03；
> 范围：`auth check` 与登录态判定引擎。
> 前作：`docs-dev/copilot/agent-browser-channel-selection.md` §6（旧版 L0–L3 方案，字段与接口已随 4.17.x 合并变化）。
> 本文取代其实现细节，保留“低干扰优先、证据分级、unknown 不折叠”的原则。

## 0. 决策摘要

| 决策 | 选择 | 理由 |
|---|---|---|
| 级别顺序 | L0 已打开页面的被动信号 → L1 cookie 罐元数据 → L2 同源主动 GET | 沿用旧 §6 顺序；先看页面，避免一上来就读 cookie；L2 有站点侧请求，必须最后 |
| 命令 | `auth check --url <url>`（内部 `auth-check`，MCP `browser_auth_check`） | 沿用 backlog 名称；输出统一称 `verdict`，明确它描述**登录态**，不是 `discover` 的 `AUTH`（授权维度） |
| 默认级别 | `auto`：L0→L1，L2 仅显式 `--probe-url` 时 | L2 会发一次 GET，可能计费/触发风控，默认关闭 |
| 置信度上限 | L0/L1 最高 `medium`；`high` 只来自 L2 或明确的复合证据 | cookie 存在 ≠ 有效会话；页面有 logout ≠ 会话未过期 |
| 无浏览器绑定 | 返回 `unknown / no-browser-bound`，**绝不惰性拉起** | `auth check` 是只读探针；拉起浏览器会违反预检语义 |
| 与门禁 | `auth check` 加入选择前只读探针；只认 `auth` + `check` 两个 token | 其它 `auth *` 子命令不得借道；门禁解析只看首个 token |
| `AUTH_UNVERIFIED` | 已实现：`selectChannel(requireLogin=…)` 绑定后自动测量，unknown/低置信 absent → 警告，不拒绝 | 让“任务需要登录”成为 `selectChannel` 的结构化输入，而不是靠提示词猜测 |
| 缓存 | v1 只做 TTL + `--refresh`；导航钩子后续补 | 先控制复杂度；L0 30 s / L1 60 s / L2 300 s 足够 |

## 1. 背景与约束（4.17.x 合并后）

1. **`discover` 的 `AUTH` 列不是登录态。** 它表示浏览器归属/授权档位（🟢 ok / 🟡 risky / 🟡 unknown），上游 4.17.x 已移除 `SITE_AUTH` 与逐行 `open:` URL。本文的登录判定必须使用独立字段 `verdict`，不得复用 `AUTH` 这个词。
2. **`discover` 必须保持约 2 秒的预检预算。** 不在每个 CDP 行上跑登录探测；登录验证是选定通道后的独立探针，或用户/agent 显式调用的命令。
3. **已有原语：**
   - `Browser4WebDriver.getCookies()` / `readAllCookiesViaCdp()`：`Network.getAllCookies`，已处理 extension relay 的 `LinkedHashMap` 形状；`normalizeStorageStateCookie` 保留 `domain/expires/httpOnly/secure/sameSite`，**含 value**，验证器必须在边界处丢弃 value。
   - `evaluateValue` / `invokeOnPage`：只读页面 DOM/JS。
   - CLI `DEFAULT_LOGIN_WALL_PATTERNS` / `is_login_wall_redirect`：重定向级登录墙模式（Rust 侧）。
   - `AUTH_INSUFFICIENT`：现有 channel-failure 码，语义是“这个浏览器没有到达登录的路径”（如 extension relay 未安装）。
4. **门禁现状：** `b4CliChannelRefusal` 只把首个 token 当命令；`auth check` 的首 token 是 `auth`，因此必须单独识别，不能简单把 `auth` 丢进白名单。
5. **后端 driver 现状：** `AgentToolManager.driver` 会 `getOrCreateBoundDriver()`（可能拉起）；`MCPToolController` 已有多处 `managed.agenticSession.boundDriver` 的“不拉起”访问方式。`auth check` 必须走后者。

## 2. 术语与不变量

- **登录态（login state）**：某个浏览器（session + profile）在目标 host 上是否持有一个“看起来可用”的会话。
- **验证级别**：L0 页面被动信号、L1 cookie 罐、L2 同源主动 GET。L3（任务内落地页观察）不在本文范围。
- **verdict**：`verified` / `absent` / `unknown`。`verified` 表示“证据与已登录一致”，不是安全保证；`absent` 只有在足够证据时才能说“没有登录”；`unknown` 永远不折叠成另外两者。
- **confidence**：`high` / `medium` / `low`，描述证据强度，不描述站点重要性。

不变量（违反即实现错误）：

1. 不导航、不刷新、不提交表单、不点击、不截图；验证本身不改变页面状态。
2. 不输出 cookie 值、`document.cookie`、localStorage 快照；只输出计数、布尔标志、signal 名称。
3. 证据不足返回 `unknown`，不得猜成 `absent` 或 `verified`。
4. 低干扰步骤能定论时不执行更高干扰步骤；`--full` 是显式例外。
5. L2 不默认开启；没有 `--probe-url` 时不发任何网络请求。
6. L2 只允许**同源、只读 GET**；不跟随跨域、不带自定义头/body、不把浏览器变成任意 URL 探测工具。
7. 没有已绑定 driver 时只返回 `unknown / no-browser-bound`，不触发惰性启动。

## 3. 判定模型

```json
{
  "host": "x.com",
  "url": "https://x.com/home",
  "verdict": "verified",
  "confidence": "high",
  "level": "L2",
  "levels_run": ["L0", "L1", "L2"],
  "evidence": [
    {"kind": "cookie", "count": 7, "http_only": 5, "secure": 7},
    {"kind": "fetch", "probe": "/api/me", "status": 200, "redirected": false}
  ],
  "session_id": "work",
  "cached": false,
  "checked_at": "2026-12-03T15:00:00Z",
  "ttl_seconds": 300,
  "notes": null
}
```

- `level`：本次实际执行的最高级别；`levels_run` 便于审计短路。
- `evidence` 只含类别与计数/signal，不含 value/name（`--verbose` 才带 cookie 名字，且仍不含 value）。
- `notes`：解释 `unknown` 或低置信度的原因（例如 `no-page-on-host`、`no-probe-url`、`probe-timeout`）。
- 缓存命中时 `cached=true`，`checked_at` 保持原时间。

## 4. 验证阶梯

### L0 — 已打开页面的被动信号（零请求）

**前提**：当前 driver 已有一个页面，且页面 host 与目标 host 匹配（注册域相同）。没有页面则跳过 L0，直接 L1。

**手段**：一次只读 JS 扫描（`evaluateValue`/`invokeOnPage`），不导航：

- 登录墙信号：可见的 `input[type=password]`；含 `login/signin/auth` 的可见表单；可见的“Sign in / Log in / 登录 / 登陆”主按钮。
- 已登录信号：可见的“Logout / Sign out / 退出 / 注销”链接/按钮；账户菜单/头像/“My account / Profile / Settings”入口。
- URL 信号：当前 URL 命中登录墙模式列表（Kotlin 侧维护一份精简列表，与 CLI 的 `DEFAULT_LOGIN_WALL_PATTERNS` 对齐；跨语言无法直接共享，注释里注明来源）。
- 可见性检查：`getClientRects().length > 0` 且 `getComputedStyle(el).visibility !== 'hidden'`；不做全页文本扫描。
- 返回布尔/signal 枚举，不返回页面文本或 DOM。

**判定**：

| 观测 | verdict | confidence |
|---|---|---|
| 有登录墙信号，无已登录信号 | `absent` | `medium` |
| 有已登录信号，无登录墙信号 | `verified` | `medium` |
| 两者都有，或都没有 | `unknown` | `low` |

**成本**：一次页面 eval，约 10–100 ms；零网络请求。

> L0 的 `verified` 是“页面看起来已登录”，不是“会话仍有效”。需要 `high` 时用 `--full --probe-url` 走 L2。

### L1 — cookie 罐元数据（零网络请求）

**前提**：有已绑定 driver（不要求当前页在目标 host）。没有 driver → `unknown / no-browser-bound`。

**手段**：`Network.getAllCookies`（extension relay 同样可用），在 driver 边界立即投影为 `CookieFact`：

```kotlin
data class CookieFact(
    val name: String,          // 仅内部/--verbose 输出
    val domain: String,
    val expiresAtEpochSeconds: Long?, // null = session cookie
    val httpOnly: Boolean,
    val secure: Boolean,
    val sameSite: String?,
) // 没有 value 字段：值在读到时即被丢弃
```

Host 匹配规则：

- 小写归一；domain 去掉前导 `.`。
- `host == domain` 或 `host.endsWith(".$domain")`；用公共后缀保护避免 `co.uk` 之类被当成可匹配后缀。
- IP host 只做精确匹配。
- 过期 cookie（`expires > 0 && expires < now`）不计；session cookie 计。
- 统计总数、`httpOnly` 数、`secure` 数；默认不输出 cookie 名字。

**判定**：

| 观测 | verdict | confidence | 说明 |
|---|---|---|---|
| 目标 host 无任何未过期 cookie | `absent` | `medium` | 不是 `high`：SPA 可能把 token 放 localStorage/IndexedDB，或 HTTP auth/第三方 SSO |
| 有 cookie | `unknown` | `medium` | cookie 存在不代表有效；仍需 L0/L2 |

L1 永远不产出 `verified`。没有 L0 页面时，L1 的 `absent` 就是 `auto` 的终点（medium）。

### L2 — 同源主动 GET（一次请求，opt-in）

**前提**：

- 有一个同源页面（当前页 host 匹配目标 host 的 origin）；没有则返回 `unknown / no-page-on-host`，**不打开新页面**。
- 有 `--probe-url`（v1 只支持显式参数，不做 host 映射配置）。
- 探针 URL 与 `--url` 同源（scheme + host + port 完全一致）；只接受 http(s)，拒绝 userinfo、`javascript:`/`data:`。

**手段**：在页面上下文执行一次 `fetch`：

```js
async function probe(url, timeoutMs) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const r = await fetch(url, {
      method: "GET",
      credentials: "include",
      redirect: "manual",
      cache: "no-store",
      signal: ctrl.signal,
    });
    return { ok: r.ok, status: r.status, type: r.type, redirected: r.redirected, url: r.url };
  } finally {
    clearTimeout(timer);
  }
}
```

- 不读 body；不带自定义头/body；不点击、不导航。
- 单次超时 3000 ms（`browser.login.probe.timeoutMs`）；同一 host 默认 30 s 内最多一次（`browser.login.probe.minIntervalSeconds`，0 关闭）。

**判定**：

| 观测 | verdict | confidence |
|---|---|---|
| 2xx | `verified` | `high` |
| 401 / 403 | `absent` | `high` |
| `type == "opaqueredirect"`（manual 重定向，通常去登录页） | `absent` | `medium` |
| 0 / abort / timeout / 5xx / 网络错误 | `unknown` | `medium` |
| 其它 3xx/4xx | `unknown` | `low` |

> L2 只证明“这个探针 URL 返回了什么”，不证明整个站点所有页面；探针 URL 必须是只读、无副作用、由调用方确认过的端点。

### L0–L2 与旧设计的差异

| 项 | 旧 §6 | 本文 |
|---|---|---|
| L0 | 只看登录墙，正常 → unknown | 加正向“已登录”信号；正常但有 logout → verified medium |
| L1 | 无 cookie → absent **high** | 无 cookie → absent **medium**；说明 localStorage/JWT 例外 |
| L2 | 默认开（`authProbe.fetchProbe=true`） | 默认关；`--probe-url` 显式启用；manual redirect |
| 工具名 | `site_auth` / `browser_site_auth` | `auth_check` / `browser_auth_check`（`SITE_AUTH` 已移除，避免混淆） |
| 配置 | `browser.authProbe.*` | `browser.login.*` |
| 无浏览器 | 未定义 | `unknown / no-browser-bound`，不拉起 |
| `AUTH_UNVERIFIED` | 与验证一起产出 | 已实现：`selectChannel(requireLogin=…)` 产出警告；严格拒绝仍待任务需求模式 |

## 5. 组合与 `auto` 策略

```text
auto:
  if has bound driver and page host matches target:
      r0 = L0()
      if r0 decisive (verified/absent): return r0
  r1 = L1()
  if r1 == absent: return r1            # medium, 终点
  if probeUrl available and r1 != verified:
      r2 = L2()
      if r2 != unknown: return r2
      return r2 with notes
  return unknown (reason: no-probe-url / no-page-on-host)
```

- **decisive** 只指 `verified`/`absent`，`unknown` 继续。
- `--level l0|l1|l2` 是**最高级别**，仍然先跑更低级（短路）；`--full` 跑完所有可用级别。
- `--full` 的优先级：L2 > L0 > L1。L2 是主动且更新，覆盖页面/cookie 的旧证据；L0 的页面信号比 L1 的 cookie 存在性更具体。
- 矛盾示例：L0 显示登录墙（absent）但 L1 有 cookie → `auto` 停在 L0 absent；`--full` 若 L2 返回 200 则 `verified high`（页面可能是过期缓存/另一个账号）。
- 所有级别都 `unknown` → `unknown low`，`notes` 合并原因。

## 6. 接口

### 6.1 CLI

```bash
browser4-cli auth check --url https://x.com/home \
  [--level auto|l0|l1|l2] [--probe-url /api/me] [--full] [--refresh] \
  [--json] [--verbose] [-s <session>]
```

- `--url` 必填；用于确定 host，以及 L0 的当前页匹配。`--probe-url` 可给同源绝对 URL 或路径。
- 人读输出：

```text
Login: verified (L2, high) — x.com
  evidence: cookie count=7 (httpOnly=5); fetch /api/me -> 200
```

```text
Login: absent (L1, medium) — x.com
  evidence: login wall on /login; no cookies for host
```

```text
Login: unknown (L1, low) — x.com
  evidence: 7 cookies; page /home has neither login form nor account menu
  hint: pass --probe-url /api/me for an active check
```

- 退出码：`0` 表示测量完成（`verified`/`absent`/`unknown` 都是 0）；`2` 参数错误；`3` 无 session/会话冲突；`4` 后端不可达。测量本身失败（如浏览器消失）按 CLI 既有错误码处理。
- `Category::Browsers`，`batch_supported = false`；注册 spaced 形式 `auth check` → 内部 `auth-check`，并加入 `preferred_spaced_command_form`。

### 6.2 MCP 与后端

- 前端工具名：`browser_auth_check`；显式别名到内部 `auth_check`。
- `MCPToolController` 在通用 dispatch **之前**拦截 `auth_check`：
  1. 解析 `sessionId`（`-s` 或当前 session）；
  2. `managed.agenticSession.boundDriver as? Browser4WebDriver`；为 null → 返回 `verdict=unknown, notes="no-browser-bound"`（HTTP 200），**不调用 `getOrCreateBoundDriver`**；
  3. 有 driver → `LoginStateVerifier(driver).check(request)`。
- 这样 `auth check` 在 `selectChannel` 之前调用也安全：任务 session 存在但没绑定浏览器时，得到 unknown，不会拉起 Chrome。
- 不走 `BrowserTabToolExecutor`/`AgentToolManager.driver`，避免惰性启动；也避免为 verifier 新增 WebDriver 公共 API。
- `AgenticCliRunner.normalizeFrontendToolCall` 同步别名（`McpToolAliasParityTest` 会检查）。

### 6.3 结果 DTO 与 JSON

- Kotlin：`LoginVerdict`、`LoginConfidence`、`LoginLevel`、`LoginEvidence`、`LoginCheckResult`。
- JSON 使用 snake_case：`verdict/confidence/level/levels_run/evidence/session_id/cached/checked_at/ttl_seconds/notes`。
- 稳定 schema 版本字段可在后续加 `schema: "browser4.login-check/1"`；v1 先不加以免过度设计。

## 7. 与通道选择、门禁、提示词的集成

1. **顺序：绑定 → 验证 → 决策。** `b4.selectChannel(command=…, reason=…, requireLogin="<task-url>")` 在绑定成功后自动跑一次只读 `auth check`，把 `[login-check code=…]` 附在结果里；未声明时 agent 仍可手动 `b4.run("auth check --url …")`。`absent` 才考虑 `close` + 换通道，`unknown` 不自动升级到更重的通道。
2. **门禁白名单**：`b4CliChannelRefusal` 里加 `(command == "auth" && rest.firstOrNull() == "check")` 只读分支；不要加 `auth` 前缀白名单。提示词/refusal hint 里的 probe 列表加 `auth check`。
3. **选择前调用**：允许，但通常返回 `unknown / no-browser-bound`；这是明确结果，不是错误。真正有意义的验证在绑定之后。
4. **决策记录**：`selectChannel.requireLogin` 的结果写入 `ChannelSelection.login`（`host/verdict/confidence/level`），并进入 `browser.channel.selection` JSON 行与任务 step log；没有声明时该字段缺省。任务级 `agent run --require-login <url>` 会在工具未传时自动应用该 URL；`--strict-login` 在未验证（`verified` 以外）时拒绝记录选择并保持门禁关闭。
5. **提示词**（`CliAgentPrompt.channelSelection`）：
   - 任务依赖既有登录时，选定通道后运行一次 `auth check --url <task url>`；
   - `unknown` 不是 “logged out”，不要为了让 unknown 变 verified 而导航/刷新/提表单；
   - `absent` 且任务确实需要登录时，不要静默换浏览器：报告或 `close` 后换通道，并说明证据；
   - 不在 `discover` 阶段为每个浏览器跑登录检查（保护 2 s 预算）。
6. **`AUTH_INSUFFICIENT` / `AUTH_UNVERIFIED`**（已接 `selectChannel.requireLogin` 与 `agent run --require-login`）：
   - `AUTH_INSUFFICIENT`：extension relay 缺失等“没有到达登录的路径”，或 `absent` + `high` + 任务明确需要登录；
   - `AUTH_UNVERIFIED`：任务需要登录，但验证为 `unknown`（或低置信度 absent）；默认附加 `[login-check code=…]` 警告、不重复上锁；`--strict-login` 时改为拒绝并保持门禁关闭；
   - 不要把“还没绑定浏览器”误报成 `AUTH_UNVERIFIED`（那是顺序问题，提示词应先 selectChannel）。

## 8. 缓存、失效与并发

- 键：`(sessionId, driverGuid, host, maxLevel, probeUrl)`；`driverGuid` 防止重绑后复用旧结论。
- TTL：L0 30 s、L1 60 s、L2 300 s；`unknown` 也缓存（15 s），避免探针被反复打；传输错误不缓存。
- `--refresh` 绕过缓存但仍受 L2 每 host 30 s 限流。
- 失效钩子（后续）：`goto`/`reload`/`state load`/`attach`/`close` 后清空该 session 的所有条目；v1 用短 TTL 兜底。
- 并发：`ConcurrentHashMap` + 单条 `computeIfAbsent` 防击穿；同一 host 的 L2 用 per-key 锁。

## 9. 安全与隐私

- `CookieFact` 无 value；`LoginCheckResult`/日志/JSON/提示词都不含 value、`document.cookie`、localStorage 内容。
- L0 只返回 signal 布尔/枚举，不返回页面文本、账号名、头像 URL。
- L2 同源白名单 + 只读 GET + 无自定义头/body + manual redirect + 3 s 超时；拒绝 userinfo、非 http(s)、跨源；每 host 限流。
- 默认不输出 cookie 名字；`--verbose` 最多 5 个名字，且经 `SecretRedactor`。
- 审计事件：`browser.login.check {host, verdict, confidence, level, elapsedMs}`，不含 cookie 内容。
- 不做凭据输入、登录自动化、表单提交、验证码处理。

## 10. 配置（已实现）

| key | 默认 | 说明 |
|---|---|---|
| `browser.login.probe.enabled` | `true` | L2 主动探针总开关；`false` 返回 `unknown / probe-disabled` |
| `browser.login.probe.timeoutMs` | `3000` | 单次 L2 超时（250–30000） |
| `browser.login.probe.minIntervalSeconds` | `30` | 每 host 冷却，0 关闭；限流结果 `unknown / probe-rate-limited`，不当作 `absent`，TTL 0 不缓存 |

L2 仍需显式 `--probe-url`；配置不会替任务挑探针 URL。`browser.login.check.enabled`、
按 host 选择器覆盖、`probe_urls` 映射与缓存 TTL 覆盖未实现（列入后续）。已同步
`docs/config.md`。

## 11. 测试计划

| 层 | 内容 |
|---|---|
| 单元（纯函数） | cookie host 匹配/公共后缀/过期/HttpOnly 计数；L0 分类（登录墙/已登录/两者都有/隐藏元素）；L2 状态映射（200/401/opaque redirect/timeout/5xx）；组合函数与短路；`unknown` 不折叠 |
| 序列化 | 结果 JSON/日志不含 `value`/`cookie` 值；`--verbose` 名字上限与 redaction |
| 控制器 | `boundDriver == null` → `unknown/no-browser-bound` 且不触发 `getOrCreateBoundDriver`；有 driver → 结果；extension relay 的 `LinkedHashMap` cookie 形状不抛 `ClassCastException` |
| CLI | `auth check` 命令映射/参数校验/退出码/人读+`--json`；选择前门禁放行 `auth check`，其它 `auth` 子命令仍拒；L2 same-origin 校验 |
| 夹具 | 已加 `site-auth-in.html`（logout）、`site-auth-out.html`（登录表单）、`site-auth-probe.html`（中性 + noise cookie）、`site-auth-api-me.json`（200 探针）；CLI 夹具服务器已注册这些路由 |
| e2e | 核心：`LoginStateVerifierE2ETest`（本地 HttpServer + 真实 Chrome，L0/L1/L2 200/401/redirect，6 场景）。CLI 全链路：`test_e2e_auth_check_login_verification`（真实 bundle/backend/Chrome：L0 verified、L0 absent、L2 happy）。agent 全链路：`test_e2e_agent_run_mock_llm_select_channel_require_login`（file-backed LLM + 真实 backend/Chrome，断言 `browser.channel.selected` 的 `login.verdict=verified/L0`）。两个 CLI 场景均需先重建 runtime bundle |
| 性能 | L0 <50 ms、L1 <100 ms、L2 <3.5 s；验证前后页面 URL 不变 |

## 12. 分阶段落地

| 阶段 | 内容 | 风险 |
|---|---|---|
| P1 | L0+L1 纯分类器 + `LoginStateVerifier` + 控制器 no-launch 路径 + `auth check` CLI/MCP + 门禁白名单 + 缓存 + 单测 | 低：零网络、不导航 |
| P2 | L2 opt-in + 缓存（已完成）；核心/CLI/agent 真实 e2e 已补；`browser.login.probe.*` 配置与每 host 限流已实现 | 中：站点侧一次 GET |
| P3 | `selectChannel.requireLogin` + 任务级 `agent run --require-login` + `--strict-login` 拒绝 + login 证据写入决策记录 + `AUTH_UNVERIFIED`/`AUTH_INSUFFICIENT`（已完成） | 中：需要任务需求输入 |
| P4 | L3 任务内 `landed_on_login_wall` 回写；按 host 适配器 | 低 |

### 验收标准（P1）

- 已绑定浏览器 + 夹具：登录页 → `absent medium`；已登录页 → `verified medium`；无 probe → `unknown`。
- 未绑定浏览器：`unknown / no-browser-bound`，且测试断言没有调用 `getOrCreateBoundDriver`。
- 输出/日志/JSON 中不存在 cookie value。
- `auth check` 在选择前被门禁放行；`auth whoami` 之类未定义子命令仍被拒绝。
- `--json` 可解析且字段与本文一致；人读输出附 evidence 与 unknown 的 hint。

## 13. 开放问题（需确认）

1. **`auth check` 与 `AUTH` 列重名**：本文保留 backlog 的命令名，但输出用 `verdict`，文档明确“auth check 问登录态，AUTH 列问授权”。是否改名 `login check`？
2. **L0 正向信号**：是否允许 L0 的 “logout/account 可见” 直接给 `verified medium`？本文建议允许（否则 L0 只能产出 absent/unknown，价值太低）。
3. **L1 无 cookie 的结论**：本文给 `absent medium`，因为 localStorage/JWT 可能承载登录。是否更保守地给 `unknown`（即只有 L2 能判 absent）？
4. **L2 默认关闭**：需要 `--probe-url` 或显式配置；是否接受“默认永远不发请求”？
5. **选择前验证**：本文允许但通常无 driver → unknown；是否只允许绑定后验证，选择前直接报错？
6. **`AUTH_UNVERIFIED`**：默认通过 `selectChannel.requireLogin` / `agent run --require-login` 产出警告；`--strict-login` 已实现拒绝。是否把 strict 作为任务默认值，仍需产品决策。

## 14. 代码落点

| 内容 | 位置 |
|---|---|
| 纯分类器/组合器 | 新增 `browser4-core/browser4-browser/src/main/kotlin/ai/platon/pulsar/chrome/LoginStateVerifier.kt`（或同包拆分 `LoginDomClassifier`/`CookieJarAnalyzer`/`ProbeResponseClassifier`） |
| cookie 元数据投影 | `Browser4WebDriver.kt` 新增 `cookieFacts(): List<LoginCookieFact>`（复用 `readAllCookiesViaCdp`，投影即丢 value；host 过滤在 verifier；extension relay 兼容） |
| 控制器 no-launch 入口 | `MCPToolController.kt` 在通用 dispatch 前拦截 `auth_check`，用 `managed.agenticSession.boundDriver` |
| MCP 别名 | `FRONTEND_TOOL_NAME_ALIASES["browser_auth_check"]="auth_check"`；`AgenticCliRunner.normalizeFrontendToolCall` 镜像 |
| CLI 命令 | `cli/browser4-cli/src/commands.rs` 新增 `auth-check`；`main.rs` 的 `rewrite_prefixed_command`/`preferred_spaced_command_form` |
| 门禁 | `browser4-agentic/.../B4CliToolExecutor.kt` `b4CliChannelRefusal` 识别 `auth check`；`B4_CHANNEL_PROBE_COMMANDS` 注释/测试同步 |
| 提示词 | `browser4-agentic/.../CliAgentPrompt.kt` 增加“绑定后验证、unknown 不等于未登录、不导航去验证” |
| 文档 | 本文；`agent-browser-channel-selection.md` §6 加指针；`docs/config.md`、`SKILL.md`、`agent.md`、`attach.md`（后续实现时） |
