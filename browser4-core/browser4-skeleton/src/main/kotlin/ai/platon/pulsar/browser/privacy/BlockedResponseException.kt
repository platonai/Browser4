package ai.platon.pulsar.browser.privacy

/**
 * Base type for retry reasons caused by the remote site refusing or throttling
 * the main document (HTTP 403 anti-bot/challenge, HTTP 429 rate limiting).
 *
 * Carried as the `ProtocolStatus.retry(RetryScope.PRIVACY, exception)` reason so the
 * privacy context can mark itself appropriately after the fetch attempt, and the
 * emulator can schedule the retry with a delay when the server sends `Retry-After`.
 *
 * Note: [ai.platon.pulsar.persist.ProtocolStatus.retry] stores the exception's simple
 * class name in `ARG_REASON`, which is what `isRetry(scope, Class)` matches on.
 */
open class BlockedResponseException(
    val httpCode: Int,
    val rule: String,
    message: String,
) : Exception(message)

/**
 * The main document returned HTTP 403 with a high-confidence anti-bot / challenge
 * fingerprint (response headers, challenge script, or blocked-page keyword).
 */
class BlockedChallengeException(
    rule: String,
    message: String,
    httpCode: Int = 403,
) : BlockedResponseException(httpCode, rule, message)

/**
 * The main document was rate limited (HTTP 429, or a rate-limit response header on 403).
 *
 * @property retryAfterMillis parsed `Retry-After` / `X-RateLimit-Reset` delay, clamped
 *   by the configured maximum, or null when the server did not provide one.
 */
class RateLimitedException(
    val retryAfterMillis: Long?,
    rule: String = "http-429",
    message: String = "HTTP 429 rate limited",
    httpCode: Int = 429,
) : BlockedResponseException(httpCode, rule, message)
