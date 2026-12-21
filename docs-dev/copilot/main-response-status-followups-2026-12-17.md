# mainResponseStatus 修复：观察阶段与待讨论事项（2026-12-17）

## 已完成（阶段 A：只采集观测，不改决策）

- `NetworkObserver` 增加主文档响应跟踪：`markNavigationStart` / `markNavigationFailed` /
  `mainDocumentResponse`（`MainDocumentResponse` 快照，按 `generation` 区分导航，校验
  `frameId` 与 `requestId`，跟随重定向到最终响应，记录 `loadingFailed.errorText`，
  tracker 内部异常写入 `lastError`）。
- `Browser4WebDriver` 暴露 `mainDocumentResponse` 与 `markMainDocumentNavigationStart`，
  在 `navigate` / `reload` / `goBack` / `goForward` 开始时标记新导航，导航命令抛异常时
  `markNavigationFailed`。
- `InteractiveBrowserEmulator.browseAndCreateResponse` 只做观测日志：
  `observeMainDocumentResponse` 对比 tracker 的 HTTP 状态与旧决策，可能改变成功/失败
  结论时打 INFO，其余 DEBUG；`finalProtocolStatus` 决策保持不变。
- 单测：`NetworkObserverTest` 新增 7 个主文档跟踪用例。

## 已完成（阶段 B：切决策，2026-12-17）

- 新增 `MainDocumentStatusResolver.resolveFinalProtocolStatus`：
  - `interactStatus.minorCode >= INCOMPATIBLE_CODE_START`（retry/cancel/timeout）优先保留；
  - 非 capture 且 `Browser4WebDriver.mainDocumentResponse.hasNavigation` 时用 tracker：
    - `hasResponse` → `ProtocolStatusTranslator.translateHttpCode(status, statusText)`；
    - `failed`（`loadingFailed.errorText`）→ `retry(RetryScope.PRIVACY, ...)`；
    - `isUnknown` 且 http(s) → `retry(RetryScope.PRIVACY, "no main document response observed ...")`，
      由任务运行器按 `maxRetries` 约束重试；非 http（about:blank/local file/chrome://）保持 success；
  - capture 模式、非 Browser4 裸 driver、未 mark 的 tracker 快照保持旧 `httpCode`/`interactResult` 回退。
- `ProtocolStatusTranslator.translateHttpCode`：5xx 改为保留自身 HTTP 码
  （`failed(httpCode, ARG_HTTP_CODE, httpCode, ARG_REASON, "HTTP $code $statusText")`），
  不再折叠为 `failed(1462)`；403/429 保持现状待单独讨论。
- 移除阶段 A 的观测日志 `observeMainDocumentResponse`。
- 单测：`MainDocumentStatusResolverTest`（9 用例）、`ProtocolStatusTranslatorTest`（3 用例）。

## 已完成（真实浏览器 e2e，2026-12-17）

- 新增 `MainDocumentResponseE2ETest`（ManualOnly / RequiresBrowser / E2E）：
  JDK `HttpServer` + 真实 Chrome 覆盖 200 / 404 / 500 / 503 / 301→200 / 302→200 /
  空 200 / iframe 内 500 / 连接拒绝 / `reload` 新 generation，8 用例全部通过。
- e2e 暴露并修复 tracker 并发竞态：`updateMainDocumentOnResponse` 曾把 `completed`
  重置为 `false`，而 `loadingFinished` 可能先于 `responseReceived` 被处理导致
  `completed` 被覆盖回 false；现在响应更新只写响应字段，`completed` 仅由
  `loadingFinished`/`loadingFailed`/新文档请求重置维护。

## 已完成（真实 fetch 工作流 e2e，2026-12-18）

- 新增 `MainDocumentFetchStatusE2ETest`（ManualOnly / RequiresBrowser / E2E）：
  经 `DefaultBrowserEmulator.visit`（真实 Chrome + JDK `HttpServer`）覆盖 200 / 空 200 /
  404 / 500 / 503 / 301→200 / 302→200 / 连接拒绝 / 同一 driver 复用跨重定向，断言最终
  `Response.protocolStatus`，8 用例全部通过。
- 修复 e2e 暴露的快照 origin guard 复用问题：同一 `Browser4WebDriver` 连续 fetch 两个最终
  落到同一文档的 URL（301→`/ok` 后再 302→`/ok`）时，base `NavigateEntry` 未记录后续导航
  （与 base #23 同源），原 guard 会抛 `TabOriginMismatchException`；现在
  `captureNavigationSnapshot` 在 Browser4 会话上同时接受 tracker 作为 commit 证据
  （`tracked.requestedUrl` 匹配 taskUrl 且 tracker 响应 url 与 `document.URL` 同文档）。

## 已完成（真实站点验证 + 非 200 的 2xx 映射，2026-12-18）

- `MainDocumentFetchStatusE2ETest.realSiteResolvesToSuccess`：经真实 fetch 工作流抓取
  `https://example.com/`，确认 200 正常页仍为 success 且内容非空（已跑通）。
- `ProtocolStatusTranslator`：201/202/203/205 等 2xx 映射为 success；204（No Content）保留
  自身 HTTP 码 `failed(204)` 并带 reason（浏览器不会提交该导航，文档仍是上一页）；
  206（Partial Content）映射为 success，并在 args 中写 `httpCode=206` 与
  `partialContent=true`（部分文档在抓取场景仍可用，但可能被截断，调用方可据此判断）；
  `ProtocolStatusTranslatorTest` 新增用例通过。

## 已完成（真实 L1/L2 站点验证，2026-12-18）

- `MainDocumentFetchStatusE2ETest.realL1L2SitesResolveToSuccess`：经真实 fetch 工作流抓取
  `https://books.toscrape.com/`（L1）与 `https://scrapeme.live/shop/`（L2），两者均为
  success 200 且内容非空（已跑通）；`MainDocumentStatusResolverTest` 仍全部通过。

## 已完成（Browser4 侧就地收敛，2026-12-18）

- `InteractiveBrowserEmulator.captureNavigationSnapshot`：把 base `NavigateEntry` 与
  Browser4 tracker 两路提交证据收敛为 `collectCommitEvidence` +
  `NavigationCommitEvidence`（`navigates` / `provesCommitted`），行为不变、分支减少；
  tracker 字段集中标注 `Browser4base#23` 的移除条件（基库修复后删除 tracker 字段，
  仅保留 entry 检查）。
- 基库 #23 仍 OPEN（2026-12-17 创建，此后基库无新提交，最新 v4.12.0 未包含相关修复），
  上游修复前保留 tracker / origin guard 兼容逻辑。

## 待办

- 基库 issue [Browser4base#23](https://github.com/platonai/Browser4base/issues/23) 跟踪；
  上游修复并发布后，按 `collectCommitEvidence` 处的标注删除 Browser4 侧 tracker / origin
  guard 兼容逻辑，并复核 `MainDocumentStatusResolver` 的 legacy 回退分支。

## 已完成（waitForNetworkIdle 优化，2026-12-17）

- `NetworkObserver` 记录 in-flight 请求集合与最近 Network 事件时间，新增
  `isNetworkIdle(idleTimeoutMillis)`（默认 1s 静默窗口；无事件时返回 true）。
- `Browser4WebDriver.isNetworkActivityIdle(idleTimeoutMillis)` 暴露该状态。
- `InteractiveBrowserEmulator.waitForNetworkIdle`：Browser4 driver 使用
  `isNetworkActivityIdle(1000ms)`，裸 driver 保持 `driver.isNetworkIdle`；
  默认 `DomSettlePolicy.FIELDS_SETTLE` 不走该路径，影响面可控。
- 单测：`NetworkObserverTest` 新增 3 个用例（无事件 idle、in-flight/静默窗口、loadingFailed 释放）。

## 已完成（403 / 429 分类 + capture 条件式快照，2026-12-18）

- 新增 `BlockedResponseClassifier` / `BlockedResponsePolicy`（`browser4-protocol`）：
  只对 403/429 分类；429 恒为 `RATE_LIMITED`，解析 `Retry-After`（秒或 HTTP-date）与
  `X-RateLimit-Reset`，按 `browser.http.429.retryAfterMaxMillis`（默认 300000）截断；
  403 先匹配高频反爬/限流响应头指纹，再匹配页面 challenge marker、blocked keyword、
  access-denied keyword，无任何信号则为 `UNKNOWN`。
- 新增 `BlockedResponseException` / `BlockedChallengeException` / `RateLimitedException`
  （`browser4-skeleton`，`ai.platon.pulsar.browser.privacy`）作为 403/429 retry 的 reason。
- `MainDocumentStatusResolver`：
  - 429 → `retry(PRIVACY, RateLimitedException)`，`args[ARG_HTTP_CODE]=429`，并按解析结果写
    `args["retryAfter"]`；emulator 据此设置 `page.retryDelay` 驱动 `StreamingTaskRunner` 延迟重试；
  - 403 + challenge 指纹/关键词 → `retry(PRIVACY, BlockedChallengeException)`；
  - 403 + access denied → `failed(403)`；403 未知默认 `failed(403)`，可用
    `browser.http.403.unknownPolicy=retry` 切回 PRIVACY 重试；
  - capture 模式：仅当 tracker 快照有 HTTP 响应且 URL 与 `driver.currentUrl()` 同文档一致
    （`UrlDocumentMatcher.referToSamePageIgnoringQuery`）时采用（含 403/429 分类），
    否则保持 legacy 回退（原 `STATUS_SUCCESS` 语义）。
- `AbstractPrivacyContext.afterRun`：`BlockedChallengeException` → `markLeaked()`，
  `RateLimitedException` → `markWarning(2)`。
- 配置键：`browser.http.blocked.enabled`（默认 `true`）、
  `browser.http.blocked.challengeHeaders` / `rateLimitHeaders` / `challengeMarkers` /
  `blockedKeywords` / `accessDeniedKeywords`（逗号/换行分隔，覆盖默认词表）、
  `browser.http.403.unknownPolicy`（`failed`|`retry`，默认 `failed`）、
  `browser.http.429.retryAfterMaxMillis`（默认 300000）。
- 单测：`BlockedResponseClassifierTest`（15 用例）、`MainDocumentStatusResolverTest`
  （扩展至 19 用例，覆盖 403/429 与 capture 同文档匹配）。

## 已完成（重试耗尽保留反爬/限流原因，2026-12-18）

- `ProtocolStatusTranslator.translateExhaustedRetry(status, attempts)`：重试预算耗尽时
  不再覆写成无 reason 的 `failed(SC_REQUEST_TIMEOUT)`：
  - `BlockedChallengeException` / `RateLimitedException` → `failed(httpCode)`（403/429），
    reason 保留分类 message、kind/rule、`retryAfter` 与尝试次数（如
    `HTTP 403 blocked by anti-bot header: cf-mitigated [challenge: header:cf-mitigated] after 4 attempts (retry budget exhausted)`）；
    同时复制 `httpCode`、`blockedKind`、`blockedRule`、`blockedMessage`、`retryAfter` args；
  - 其他 retry → 仍是 `failed(SC_REQUEST_TIMEOUT)`，但 reason 记录原 retry reason 与尝试次数。
- `MainDocumentStatusResolver` 在 403/429 retry status 上写入 `BlockedResponseArgs`
  （kind/rule/message），使上述信息跨重试可用。
- `ProtocolStatusTranslator.describeRetryReason(status)` + `XSQLScrapeHyperlink`：swarm
  重试中的 `response.message` 现在展示分类细节（如 `HTTP 403 blocked by anti-bot header: cf-mitigated [challenge: header:cf-mitigated]`），
  不再只有异常类名。
- 单测：`ProtocolStatusTranslatorTest`、`StreamingTaskRunnerRetryTest`、
  `XSQLScrapeHyperlinkTest`、`MainDocumentStatusResolverTest` 覆盖耗尽后的 403/429 与通用重试场景。

## 基库（pulsar-browser）改进（已提 issue，待单独讨论）

- 基库 issue：https://github.com/platonai/Browser4base/issues/23
  - `EventDispatcher` 一事件一监听（`ConcurrentSkipListSet` 只按 key 比较，第二次注册
    静默失败）→ 需要多监听或显式槽位 API。
  - `ChromeNavigateEntry.isMajorResponseReceived` 未校验 `frameId` / `requestId`，
    且 `!mainFrameReceived` 依赖 `Page.frameNavigated` 到达顺序（竞态/重定向）。
  - `NavigateEntry.mainResponseStatus` 等字段非 `@Volatile`、`updateMainResponse` 无锁写。
  - `PulsarWebDriver.onRequestWillBeSent` 使用字段 `navigateEntry` 而非捕获的 `entry`。
  - `navigateInvaded` 每次导航重复注册 `onFrameNavigated` / `onDocumentOpened` /
    `onWindowOpen`（单槽只保留首个，后续导航回调失效）且 `networkManager.on1` 累积泄漏。
  - `Page.navigate` 返回的 `Navigate.errorText` 被忽略；`reload`/`goBack`/`goForward`
    不重置 `NavigateEntry`。
  - `NetworkManager` 因监听槽被 `NetworkObserver` / `RouteManager` 占用而收不到事件，
    `lastActiveTime` 恒 EPOCH 导致 `driver.isNetworkIdle` 恒 true。
