package ai.platon.pulsar.protocol.browser.emulator.util

import ai.platon.pulsar.common.config.ImmutableConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

@DisplayName("BlockedResponseClassifier")
class BlockedResponseClassifierTest {

    @Test
    @DisplayName("only 403/429 are classified")
    fun only403And429AreClassified() {
        listOf(200, 204, 301, 404, 500, 503).forEach { status ->
            val result = BlockedResponseClassifier.classify(
                status,
                mapOf("cf-mitigated" to "challenge"),
                "<html><body>captcha access denied</body></html>",
            )
            assertNull(result, "status $status must not be classified")
        }
    }

    @Test
    @DisplayName("a disabled policy classifies nothing")
    fun disabledPolicyClassifiesNothing() {
        val result = BlockedResponseClassifier.classify(
            403,
            mapOf("cf-mitigated" to "challenge"),
            policy = BlockedResponsePolicy(enabled = false),
        )
        assertNull(result)
    }

    @Test
    @DisplayName("429 is always rate limited and parses Retry-After seconds")
    fun rateLimitedRetryAfterSeconds() {
        val result = BlockedResponseClassifier.classify(429, mapOf("Retry-After" to "120"))
        assertNotNull(result)
        assertEquals(BlockedKind.RATE_LIMITED, result!!.kind)
        assertEquals(429, result.httpCode)
        assertEquals("http-429", result.rule)
        assertEquals(120_000L, result.retryAfterMillis)
    }

    @Test
    @DisplayName("Retry-After HTTP-date is parsed")
    fun rateLimitedRetryAfterDate() {
        val target = ZonedDateTime.now().plusSeconds(90)
        val header = target.format(DateTimeFormatter.RFC_1123_DATE_TIME)
        val result = BlockedResponseClassifier.classify(429, mapOf("retry-after" to header))
        assertNotNull(result)
        assertEquals(BlockedKind.RATE_LIMITED, result!!.kind)
        val delay = result.retryAfterMillis
        assertNotNull(delay)
        assertTrue(delay!! in 60_000L..90_000L, "unexpected delay $delay for $header")
    }

    @Test
    @DisplayName("429 without Retry-After still retries without a delay")
    fun rateLimitedWithoutRetryAfter() {
        val result = BlockedResponseClassifier.classify(429, emptyMap())
        assertNotNull(result)
        assertEquals(BlockedKind.RATE_LIMITED, result!!.kind)
        assertNull(result.retryAfterMillis)
    }

    @Test
    @DisplayName("429 Retry-After is clamped by the configured maximum")
    fun rateLimitedRetryAfterClamped() {
        val result = BlockedResponseClassifier.classify(
            429,
            mapOf("Retry-After" to "3600"),
            policy = BlockedResponsePolicy(retryAfterMaxMillis = 30_000L),
        )
        assertEquals(30_000L, result?.retryAfterMillis)
    }

    @Test
    @DisplayName("X-RateLimit-Reset drives the delay when Retry-After is absent")
    fun rateLimitedByRateLimitResetHeader() {
        val result = BlockedResponseClassifier.classify(429, mapOf("X-RateLimit-Reset" to "45"))
        assertEquals(45_000L, result?.retryAfterMillis)
    }

    @Test
    @DisplayName("a challenge response header classifies 403 as CHALLENGE")
    fun forbiddenChallengeHeader() {
        val result = BlockedResponseClassifier.classify(403, mapOf("CF-Mitigated" to "challenge"))
        assertNotNull(result)
        assertEquals(BlockedKind.CHALLENGE, result!!.kind)
        assertEquals("header:cf-mitigated", result.rule)
    }

    @Test
    @DisplayName("a 403 with a rate-limit header classifies as RATE_LIMITED")
    fun forbiddenRateLimitHeader() {
        val result = BlockedResponseClassifier.classify(
            403,
            mapOf("X-RateLimit-Remaining" to "0", "Retry-After" to "60"),
        )
        assertNotNull(result)
        assertEquals(BlockedKind.RATE_LIMITED, result!!.kind)
        assertEquals("header:x-ratelimit-remaining:0", result.rule)
        assertEquals(60_000L, result.retryAfterMillis)
    }

    @Test
    @DisplayName("a challenge script marker classifies 403 as CHALLENGE")
    fun forbiddenChallengeMarker() {
        val result = BlockedResponseClassifier.classify(
            403,
            emptyMap(),
            "<html><body><script src=\"/cdn-cgi/challenge-platform/scripts/jsd/main.js\"></script></body></html>",
        )
        assertNotNull(result)
        assertEquals(BlockedKind.CHALLENGE, result!!.kind)
        assertTrue(result.rule.startsWith("marker:"))
    }

    @Test
    @DisplayName("blocked-page keywords classify 403 as CHALLENGE")
    fun forbiddenBlockedKeyword() {
        val result = BlockedResponseClassifier.classify(
            403,
            emptyMap(),
            "<html><head><title>Just a moment...</title></head><body>Checking your browser</body></html>",
        )
        assertNotNull(result)
        assertEquals(BlockedKind.CHALLENGE, result!!.kind)
        assertTrue(result.rule.startsWith("keyword:"))
    }

    @Test
    @DisplayName("access-denied keywords classify 403 as ACCESS_DENIED")
    fun forbiddenAccessDeniedKeyword() {
        val result = BlockedResponseClassifier.classify(
            403,
            emptyMap(),
            "<html><body>Permission denied</body></html>",
        )
        assertNotNull(result)
        assertEquals(BlockedKind.ACCESS_DENIED, result!!.kind)
        assertTrue(result.rule.startsWith("keyword:"))
    }

    @Test
    @DisplayName("a 403 without any recognized signal stays UNKNOWN")
    fun forbiddenUnknown() {
        val result = BlockedResponseClassifier.classify(
            403,
            emptyMap(),
            "<html><body><p>nope</p></body></html>",
        )
        assertNotNull(result)
        assertEquals(BlockedKind.UNKNOWN, result!!.kind)
        assertEquals("unknown-403", result.rule)
    }

    @Test
    @DisplayName("a custom policy overrides the built-in vocabularies")
    fun customPolicyOverridesVocabularies() {
        val policy = BlockedResponsePolicy(
            challengeHeaders = listOf("x-custom-block"),
            challengeMarkers = listOf("custom-challenge.js"),
            blockedKeywords = listOf("custom-blocked-word"),
            accessDeniedKeywords = listOf("custom-denied-word"),
        )
        val byHeader = BlockedResponseClassifier.classify(403, mapOf("x-custom-block" to "1"), policy = policy)
        assertEquals(BlockedKind.CHALLENGE, byHeader?.kind)

        val byMarker = BlockedResponseClassifier.classify(403, emptyMap(), "<script src=custom-challenge.js>", policy)
        assertEquals(BlockedKind.CHALLENGE, byMarker?.kind)

        val byDenied = BlockedResponseClassifier.classify(403, emptyMap(), "custom-denied-word", policy)
        assertEquals(BlockedKind.ACCESS_DENIED, byDenied?.kind)

        // The built-in defaults no longer match once overridden.
        val builtIn = BlockedResponseClassifier.classify(403, mapOf("cf-mitigated" to "challenge"), policy = policy)
        assertEquals(BlockedKind.UNKNOWN, builtIn?.kind)
    }

    @Test
    @DisplayName("policy defaults load from ImmutableConfig")
    fun policyFromConfigDefaults() {
        val policy = BlockedResponsePolicy.from(ImmutableConfig())
        assertTrue(policy.enabled)
        assertEquals(BlockedResponsePolicy.UNKNOWN_403_FAILED, policy.unknown403Policy)
        assertTrue(policy.unknown403ShouldRetry.not())
        assertEquals(BlockedResponsePolicy.DEFAULT_RETRY_AFTER_MAX_MILLIS, policy.retryAfterMaxMillis)
        assertEquals(BlockedResponsePolicy.DEFAULT_CHALLENGE_HEADERS, policy.challengeHeaders)
        assertEquals(BlockedResponsePolicy.DEFAULT_BLOCKED_KEYWORDS, policy.blockedKeywords)
    }
}
