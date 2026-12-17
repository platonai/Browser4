package ai.platon.pulsar.protocol.browser.emulator.util

import ai.platon.pulsar.common.config.ImmutableConfig
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Kind of an HTTP 403 / 429 blocked response. */
enum class BlockedKind {
    /** Anti-bot challenge / captcha / JS challenge page. */
    CHALLENGE,

    /** Server-side rate limiting (HTTP 429 or rate-limit headers). */
    RATE_LIMITED,

    /** Explicit access denial / permission error. */
    ACCESS_DENIED,

    /** HTTP 403 without recognized anti-bot or access-denied signals. */
    UNKNOWN,
}

/**
 * Result of classifying an HTTP 403 / 429 main-document response.
 *
 * @property kind the classification kind.
 * @property httpCode the main-document HTTP status code.
 * @property rule the matched header/marker/keyword (or `http-429` / `unknown-403`) for diagnostics.
 * @property message human-readable summary.
 * @property retryAfterMillis parsed `Retry-After` / `X-RateLimit-Reset` delay in millis, if any.
 */
data class BlockedClassification(
    val kind: BlockedKind,
    val httpCode: Int,
    val rule: String,
    val message: String,
    val retryAfterMillis: Long? = null,
)

/**
 * Configurable rules for classifying HTTP 403 / 429 responses.
 *
 * Header fingerprints use either `name` (header presence) or `name:value` (the header
 * value contains `value`, case-insensitive). Challenge markers and keywords are matched
 * case-insensitively against the document source, and only for HTTP 403.
 *
 * Configuration keys:
 * - `browser.http.blocked.enabled` (default `true`)
 * - `browser.http.blocked.challengeHeaders` / `rateLimitHeaders` / `challengeMarkers` /
 *   `blockedKeywords` / `accessDeniedKeywords` — comma/newline separated, override the defaults
 * - `browser.http.403.unknownPolicy` — `failed` (default) or `retry`
 * - `browser.http.429.retryAfterMaxMillis` — upper bound for the parsed retry delay (default 300000)
 */
data class BlockedResponsePolicy(
    val enabled: Boolean = true,
    val challengeHeaders: List<String> = DEFAULT_CHALLENGE_HEADERS,
    val rateLimitHeaders: List<String> = DEFAULT_RATE_LIMIT_HEADERS,
    val challengeMarkers: List<String> = DEFAULT_CHALLENGE_MARKERS,
    val blockedKeywords: List<String> = DEFAULT_BLOCKED_KEYWORDS,
    val accessDeniedKeywords: List<String> = DEFAULT_ACCESS_DENIED_KEYWORDS,
    val unknown403Policy: String = UNKNOWN_403_FAILED,
    val retryAfterMaxMillis: Long = DEFAULT_RETRY_AFTER_MAX_MILLIS,
) {
    /** Whether an unrecognized HTTP 403 should be retried with PRIVACY scope. */
    val unknown403ShouldRetry: Boolean get() = unknown403Policy == UNKNOWN_403_RETRY

    companion object {
        const val CONF_ENABLED = "browser.http.blocked.enabled"
        const val CONF_CHALLENGE_HEADERS = "browser.http.blocked.challengeHeaders"
        const val CONF_RATE_LIMIT_HEADERS = "browser.http.blocked.rateLimitHeaders"
        const val CONF_CHALLENGE_MARKERS = "browser.http.blocked.challengeMarkers"
        const val CONF_BLOCKED_KEYWORDS = "browser.http.blocked.blockedKeywords"
        const val CONF_ACCESS_DENIED_KEYWORDS = "browser.http.blocked.accessDeniedKeywords"
        const val CONF_UNKNOWN_403_POLICY = "browser.http.403.unknownPolicy"
        const val CONF_RETRY_AFTER_MAX_MILLIS = "browser.http.429.retryAfterMaxMillis"

        const val UNKNOWN_403_FAILED = "failed"
        const val UNKNOWN_403_RETRY = "retry"
        const val DEFAULT_RETRY_AFTER_MAX_MILLIS = 300_000L

        /** High-confidence anti-bot headers (presence, or `name:value` substring). */
        val DEFAULT_CHALLENGE_HEADERS = listOf(
            "cf-mitigated",
            "x-px-blocked",
            "x-px-original-blocked",
            "x-datadome-asked-captcha",
        )

        /** Rate-limit headers. `name:value` matches a header value containing `value`. */
        val DEFAULT_RATE_LIMIT_HEADERS = listOf(
            "x-ratelimit-remaining:0",
            "x-rate-limit-remaining:0",
            "ratelimit-remaining:0",
        )

        /** High-confidence challenge scripts/domains in the document source. */
        val DEFAULT_CHALLENGE_MARKERS = listOf(
            "/cdn-cgi/challenge-platform",
            "cf-browser-verification",
            "__cf_chl",
            "cf_chl_",
            "challenges.cloudflare.com",
            "g-recaptcha",
            "h-captcha",
            "cf-turnstile",
            "captcha-delivery.com",
            "px-captcha",
            "perimeterx",
            "px-cdn.net",
        )

        /** Blocked/challenge page keywords (title/body), multi-language. */
        val DEFAULT_BLOCKED_KEYWORDS = listOf(
            "just a moment",
            "attention required",
            "verify you are human",
            "verify that you are human",
            "unusual traffic",
            "too many requests",
            "captcha",
            "robot check",
            "human verification",
            "security check",
            "人机验证",
            "验证码",
            "安全验证",
            "访问受限",
            "访问过于频繁",
            "请求过于频繁",
            "请稍后再试",
            "您的访问请求异常",
            "请输入验证码",
        )

        /** Explicit access-denial keywords. */
        val DEFAULT_ACCESS_DENIED_KEYWORDS = listOf(
            "permission denied",
            "access denied",
            "forbidden",
            "无权限",
            "没有权限",
            "无权访问",
            "禁止访问",
            "登录后查看",
        )

        val DEFAULT = BlockedResponsePolicy()

        /** Build a policy from configuration; blank list entries fall back to the defaults. */
        fun from(config: ImmutableConfig): BlockedResponsePolicy {
            val enabled = config.getBoolean(CONF_ENABLED, true)
            val unknownPolicy = config.get(CONF_UNKNOWN_403_POLICY)?.trim()?.lowercase()
                ?.takeIf { it == UNKNOWN_403_FAILED || it == UNKNOWN_403_RETRY } ?: UNKNOWN_403_FAILED
            val retryAfterMaxMillis = config.get(CONF_RETRY_AFTER_MAX_MILLIS)?.trim()?.toLongOrNull()
                ?.takeIf { it > 0 } ?: DEFAULT_RETRY_AFTER_MAX_MILLIS
            return BlockedResponsePolicy(
                enabled = enabled,
                challengeHeaders = configList(config, CONF_CHALLENGE_HEADERS, DEFAULT_CHALLENGE_HEADERS),
                rateLimitHeaders = configList(config, CONF_RATE_LIMIT_HEADERS, DEFAULT_RATE_LIMIT_HEADERS),
                challengeMarkers = configList(config, CONF_CHALLENGE_MARKERS, DEFAULT_CHALLENGE_MARKERS),
                blockedKeywords = configList(config, CONF_BLOCKED_KEYWORDS, DEFAULT_BLOCKED_KEYWORDS),
                accessDeniedKeywords = configList(config, CONF_ACCESS_DENIED_KEYWORDS, DEFAULT_ACCESS_DENIED_KEYWORDS),
                unknown403Policy = unknownPolicy,
                retryAfterMaxMillis = retryAfterMaxMillis,
            )
        }

        private fun configList(config: ImmutableConfig, key: String, defaults: List<String>): List<String> {
            val raw = config.get(key)?.trim()
            if (raw.isNullOrEmpty()) return defaults
            val parsed = raw.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
            return parsed.ifEmpty { defaults }
        }
    }
}

/**
 * Classifies an HTTP 403 / 429 main-document response into a [BlockedKind].
 *
 * Only 403 and 429 are classified; any other status returns null so a normal 200
 * page whose body merely mentions "captcha" or "access denied" is never misclassified.
 * 429 is always rate limiting. 403 is classified from high-confidence response headers,
 * then challenge scripts / blocked-page keywords, then access-denied keywords; without
 * any recognized signal it stays [BlockedKind.UNKNOWN] (the caller decides the policy,
 * defaulting to failed).
 */
object BlockedResponseClassifier {

    fun classify(
        status: Int,
        headers: Map<String, Any?>,
        pageSource: String? = null,
        policy: BlockedResponsePolicy = BlockedResponsePolicy.DEFAULT,
    ): BlockedClassification? {
        if (!policy.enabled) return null
        return when (status) {
            429 -> classifyRateLimited(status, headers, policy)
            403 -> classifyForbidden(status, headers, pageSource, policy)
            else -> null
        }
    }

    private fun classifyRateLimited(
        status: Int,
        headers: Map<String, Any?>,
        policy: BlockedResponsePolicy,
    ): BlockedClassification {
        val normalized = normalizeHeaders(headers)
        val ruleHit = policy.rateLimitHeaders.firstOrNull { matchesHeaderFingerprint(normalized, it) }
        val retryAfterMillis = parseRetryAfterMillis(normalized, policy.retryAfterMaxMillis)
        val rule = ruleHit ?: "http-429"
        val message = buildString {
            append("HTTP $status rate limited")
            if (retryAfterMillis != null) append(", retryAfter=${retryAfterMillis}ms")
        }
        return BlockedClassification(
            kind = BlockedKind.RATE_LIMITED,
            httpCode = status,
            rule = rule,
            message = message,
            retryAfterMillis = retryAfterMillis,
        )
    }

    private fun classifyForbidden(
        status: Int,
        headers: Map<String, Any?>,
        pageSource: String?,
        policy: BlockedResponsePolicy,
    ): BlockedClassification {
        val normalized = normalizeHeaders(headers)
        policy.challengeHeaders.firstOrNull { matchesHeaderFingerprint(normalized, it) }?.let { rule ->
            return BlockedClassification(
                kind = BlockedKind.CHALLENGE,
                httpCode = status,
                rule = "header:$rule",
                message = "HTTP $status blocked by anti-bot header: $rule",
            )
        }
        policy.rateLimitHeaders.firstOrNull { matchesHeaderFingerprint(normalized, it) }?.let { rule ->
            return BlockedClassification(
                kind = BlockedKind.RATE_LIMITED,
                httpCode = status,
                rule = "header:$rule",
                message = "HTTP $status rate limited by header: $rule",
                retryAfterMillis = parseRetryAfterMillis(normalized, policy.retryAfterMaxMillis),
            )
        }

        val html = pageSource.orEmpty()
        if (html.isNotEmpty()) {
            policy.challengeMarkers.firstOrNull { html.contains(it, ignoreCase = true) }?.let { marker ->
                return BlockedClassification(
                    kind = BlockedKind.CHALLENGE,
                    httpCode = status,
                    rule = "marker:$marker",
                    message = "HTTP $status anti-bot challenge marker: $marker",
                )
            }
            policy.blockedKeywords.firstOrNull { html.contains(it, ignoreCase = true) }?.let { keyword ->
                return BlockedClassification(
                    kind = BlockedKind.CHALLENGE,
                    httpCode = status,
                    rule = "keyword:$keyword",
                    message = "HTTP $status blocked-page keyword: $keyword",
                )
            }
            policy.accessDeniedKeywords.firstOrNull { html.contains(it, ignoreCase = true) }?.let { keyword ->
                return BlockedClassification(
                    kind = BlockedKind.ACCESS_DENIED,
                    httpCode = status,
                    rule = "keyword:$keyword",
                    message = "HTTP $status access-denied keyword: $keyword",
                )
            }
        }

        return BlockedClassification(
            kind = BlockedKind.UNKNOWN,
            httpCode = status,
            rule = "unknown-403",
            message = "HTTP $status without recognized anti-bot or access-denied signals",
        )
    }

    private fun normalizeHeaders(headers: Map<String, Any?>): Map<String, String> =
        headers.entries.associate { (name, value) -> name.lowercase() to (value?.toString() ?: "") }

    private fun matchesHeaderFingerprint(headers: Map<String, String>, fingerprint: String): Boolean {
        val separator = fingerprint.indexOf(':')
        return if (separator > 0) {
            val name = fingerprint.substring(0, separator).trim().lowercase()
            val value = fingerprint.substring(separator + 1).trim().lowercase()
            val actual = headers[name] ?: return false
            if (value.isEmpty()) actual.isNotEmpty() else actual.lowercase().contains(value)
        } else {
            val name = fingerprint.trim().lowercase()
            if (name.isEmpty()) false else headers.containsKey(name)
        }
    }

    private fun parseRetryAfterMillis(headers: Map<String, String>, maxMillis: Long): Long? {
        headers["retry-after"]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            parseRetryAfterValue(raw)?.let { return it.coerceIn(0L, maxMillis) }
        }
        headers["x-ratelimit-reset"]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            val seconds = raw.toLongOrNull() ?: return@let
            val delayMillis = if (seconds > 1_000_000_000L) {
                seconds * 1000L - System.currentTimeMillis()
            } else {
                seconds * 1000L
            }
            return delayMillis.coerceIn(0L, maxMillis)
        }
        return null
    }

    private fun parseRetryAfterValue(raw: String): Long? {
        raw.toLongOrNull()?.let { return (it * 1000L).coerceAtLeast(0L) }
        return runCatching {
            val target = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli()
            (target - System.currentTimeMillis()).coerceAtLeast(0L)
        }.getOrNull()
    }
}
