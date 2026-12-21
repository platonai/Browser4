package ai.platon.pulsar.protocol.browser.emulator.impl

import ai.platon.pulsar.browser.privacy.BlockedChallengeException
import ai.platon.pulsar.browser.privacy.BlockedResponseArgs
import ai.platon.pulsar.browser.privacy.RateLimitedException
import ai.platon.pulsar.chrome.network.MainDocumentResponse
import ai.platon.pulsar.persist.ProtocolStatus
import ai.platon.pulsar.persist.RetryScope
import ai.platon.pulsar.persist.metadata.ProtocolStatusCodes
import ai.platon.pulsar.protocol.browser.emulator.util.BlockedResponsePolicy
import ai.platon.pulsar.skeleton.workflow.protocol.http.ProtocolStatusTranslator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("MainDocumentStatusResolver")
class MainDocumentStatusResolverTest {

    private fun trackedResponse(
        generation: Long = 1L,
        requestedUrl: String = "https://example.com/page",
        status: Int = -1,
        statusText: String = "",
        headers: Map<String, Any?> = emptyMap(),
        errorText: String? = null,
        canceled: Boolean = false,
    ) = MainDocumentResponse(
        generation = generation,
        requestedUrl = requestedUrl,
        requestId = if (generation > 0) "req-1" else "",
        url = if (status > 0) requestedUrl else "",
        status = status,
        statusText = statusText,
        headers = headers,
        errorText = errorText,
        canceled = canceled,
        completed = status > 0 || errorText != null || canceled,
    )

    @Test
    @DisplayName("a Browser4-level retry status wins over a tracked HTTP status")
    fun interactRetryWinsOverHttpStatus() {
        val interact = ProtocolStatus.retry(RetryScope.PRIVACY, "Timeout to wait for document ready")
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(status = 404, statusText = "Not Found"),
            capture = false,
            interactStatus = interact,
            legacyHttpCode = -1,
        )
        assertTrue(resolved.isRetry(RetryScope.PRIVACY))
        assertEquals("Timeout to wait for document ready", resolved.reason)
    }

    @Test
    @DisplayName("a tracked 404 maps to a failed 404")
    fun tracked404MapsToFailed404() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(status = 404, statusText = "Not Found"),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
        )
        assertTrue(resolved.isFailed)
        assertEquals(ProtocolStatusCodes.SC_NOT_FOUND, resolved.minorCode)
        assertEquals("404", resolved.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
    }

    @Test
    @DisplayName("tracked 5xx responses keep their own HTTP code and reason")
    fun tracked5xxKeepOwnCode() {
        listOf(500 to "Internal Server Error", 502 to "Bad Gateway", 503 to "Service Unavailable", 504 to "Gateway Timeout")
            .forEach { (code, text) ->
                val resolved = resolveFinalProtocolStatus(
                    trackedResponse = trackedResponse(status = code, statusText = text),
                    capture = false,
                    interactStatus = ProtocolStatus.STATUS_SUCCESS,
                    legacyHttpCode = -1,
                )
                assertTrue(resolved.isFailed)
                assertEquals(code, resolved.minorCode)
                assertEquals("HTTP $code $text", resolved.reason)
                assertEquals(code.toString(), resolved.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
            }
    }

    @Test
    @DisplayName("a tracked loadingFailed navigation retries with PRIVACY")
    fun trackedLoadingFailedRetries() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(errorText = "net::ERR_NAME_NOT_RESOLVED"),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
        )
        assertTrue(resolved.isRetry(RetryScope.PRIVACY))
        assertTrue(resolved.reason.toString().contains("net::ERR_NAME_NOT_RESOLVED"))
    }

    @Test
    @DisplayName("a tracked http(s) navigation without any response retries with PRIVACY")
    fun trackedUnknownHttpNavigationRetries() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
        )
        assertTrue(resolved.isRetry(RetryScope.PRIVACY))
        assertTrue(resolved.reason.toString().contains("no main document response"))
    }

    @Test
    @DisplayName("unknown non-http navigations keep success")
    fun trackedUnknownNonHttpNavigationKeepsSuccess() {
        listOf("about:blank", "file:///C:/tmp/page.html", "C:\\tmp\\page.html", "chrome://settings/").forEach { url ->
            val resolved = resolveFinalProtocolStatus(
                trackedResponse = trackedResponse(requestedUrl = url),
                capture = false,
                interactStatus = ProtocolStatus.STATUS_SUCCESS,
                legacyHttpCode = -1,
            )
            assertTrue(resolved.isSuccess, "expected success for $url")
            assertFalse(resolved.isRetry)
        }
    }

    @Test
    @DisplayName("capture mode ignores the tracked snapshot and keeps the legacy fallback")
    fun captureKeepsLegacyFallback() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(status = 404, statusText = "Not Found"),
            capture = true,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
        )
        assertTrue(resolved.isSuccess)

        val legacy404 = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(status = 404, statusText = "Not Found"),
            capture = true,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = 404,
        )
        assertTrue(legacy404.isFailed)
        assertEquals(404, legacy404.minorCode)
    }

    @Test
    @DisplayName("non-Browser4 drivers and unmarked snapshots keep the legacy fallback")
    fun legacyFallbackForBareDrivers() {
        val noTracker = resolveFinalProtocolStatus(
            trackedResponse = null,
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
        )
        assertTrue(noTracker.isSuccess)

        val legacyCode = resolveFinalProtocolStatus(
            trackedResponse = null,
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = 503,
        )
        assertTrue(legacyCode.isFailed)
        assertEquals(503, legacyCode.minorCode)

        val unmarked = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(generation = 0L, status = 404),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
        )
        assertTrue(unmarked.isSuccess)
    }

    @Test
    @DisplayName("a 403 with an anti-bot challenge marker retries with PRIVACY")
    fun tracked403ChallengeMarkerRetries() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(status = 403, statusText = "Forbidden"),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
            pageSource = "<html><head><title>Just a moment...</title></head>" +
                "<body><script src=\"/cdn-cgi/challenge-platform/scripts/jsd/main.js\"></script></body></html>",
        )
        assertTrue(resolved.isRetry(RetryScope.PRIVACY))
        assertTrue(resolved.isRetry(RetryScope.PRIVACY, BlockedChallengeException::class.java))
        assertEquals("403", resolved.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
        assertEquals("challenge", resolved.getArgOrElse(BlockedResponseArgs.KIND, ""))
        assertTrue(resolved.getArgOrElse(BlockedResponseArgs.RULE, "").isNotBlank())
    }

    @Test
    @DisplayName("a 403 with an anti-bot response header retries with PRIVACY")
    fun tracked403ChallengeHeaderRetries() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(
                status = 403,
                headers = mapOf("cf-mitigated" to "challenge"),
            ),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
        )
        assertTrue(resolved.isRetry(RetryScope.PRIVACY))
        assertTrue(resolved.isRetry(RetryScope.PRIVACY, BlockedChallengeException::class.java))
    }

    @Test
    @DisplayName("an unrecognized 403 fails with its own HTTP code by default")
    fun tracked403UnknownFailsByDefault() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(status = 403, statusText = "Forbidden"),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
            pageSource = "<html><body><p>nope</p></body></html>",
        )
        assertTrue(resolved.isFailed)
        assertFalse(resolved.isRetry)
        assertEquals(403, resolved.minorCode)
        assertEquals("403", resolved.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
        assertTrue(resolved.reason.toString().contains("HTTP 403 Forbidden"))
    }

    @Test
    @DisplayName("an unrecognized 403 can be configured to retry with PRIVACY")
    fun tracked403UnknownCanRetryWhenConfigured() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(status = 403),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
            pageSource = "<html><body><p>nope</p></body></html>",
            blockedPolicy = BlockedResponsePolicy(unknown403Policy = BlockedResponsePolicy.UNKNOWN_403_RETRY),
        )
        assertTrue(resolved.isRetry(RetryScope.PRIVACY))
        assertTrue(resolved.isRetry(RetryScope.PRIVACY, BlockedChallengeException::class.java))
    }

    @Test
    @DisplayName("a 403 with access-denied content fails with its own HTTP code")
    fun tracked403AccessDeniedFails() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(status = 403, statusText = "Forbidden"),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
            pageSource = "<html><body>Permission denied: you may not view this resource</body></html>",
        )
        assertTrue(resolved.isFailed)
        assertEquals(403, resolved.minorCode)
        assertTrue(resolved.reason.toString().contains("access_denied"))
    }

    @Test
    @DisplayName("a 429 retries with PRIVACY and carries the parsed Retry-After delay")
    fun tracked429RetriesWithRetryAfter() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(
                status = 429,
                statusText = "Too Many Requests",
                headers = mapOf("Retry-After" to "120"),
            ),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
        )
        assertTrue(resolved.isRetry(RetryScope.PRIVACY))
        assertTrue(resolved.isRetry(RetryScope.PRIVACY, RateLimitedException::class.java))
        assertEquals("429", resolved.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
        assertEquals("120000", resolved.getArgOrElse(ARG_RETRY_AFTER, ""))
        assertEquals("rate_limited", resolved.getArgOrElse(BlockedResponseArgs.KIND, ""))
        assertEquals("http-429", resolved.getArgOrElse(BlockedResponseArgs.RULE, ""))
        assertTrue(resolved.getArgOrElse(BlockedResponseArgs.MESSAGE, "").contains("HTTP 429"))
    }

    @Test
    @DisplayName("a 429 Retry-After delay is clamped by the configured maximum")
    fun tracked429ClampsRetryAfter() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(
                status = 429,
                headers = mapOf("retry-after" to "120"),
            ),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
            blockedPolicy = BlockedResponsePolicy(retryAfterMaxMillis = 5_000L),
        )
        assertTrue(resolved.isRetry(RetryScope.PRIVACY))
        assertEquals("5000", resolved.getArgOrElse(ARG_RETRY_AFTER, ""))
    }

    @Test
    @DisplayName("a tracked 200 document that merely mentions captcha is not classified")
    fun tracked200WithCaptchaTextIsNotClassified() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(status = 200, statusText = "OK"),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
            pageSource = "<html><head><title>How captcha works</title></head><body>captcha tutorial</body></html>",
        )
        assertTrue(resolved.isSuccess)
    }

    @Test
    @DisplayName("a tracked 206 resolves to success marked as partial content")
    fun tracked206ResolvesToPartialSuccess() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(status = 206, statusText = "Partial Content"),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
        )
        assertTrue(resolved.isSuccess)
        assertEquals("206", resolved.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
        assertEquals("true", resolved.getArgOrElse(ProtocolStatusTranslator.ARG_PARTIAL_CONTENT, ""))
    }

    @Test
    @DisplayName("a tracked 204 stays failed without content")
    fun tracked204StaysFailed() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(status = 204, statusText = "No Content"),
            capture = false,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
        )
        assertTrue(resolved.isFailed)
        assertEquals(204, resolved.minorCode)
        assertEquals("204", resolved.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
    }

    @Test
    @DisplayName("capture adopts a matching snapshot's HTTP status")
    fun captureAdoptsMatchingSnapshotStatus() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(
                requestedUrl = "https://example.com/page?x=1",
                status = 404,
                statusText = "Not Found",
            ),
            capture = true,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
            currentUrl = "https://example.com/page",
        )
        assertTrue(resolved.isFailed)
        assertEquals(404, resolved.minorCode)
    }

    @Test
    @DisplayName("capture keeps success when the snapshot belongs to another document")
    fun captureIgnoresOtherDocumentSnapshot() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(
                requestedUrl = "https://example.com/old",
                status = 404,
                statusText = "Not Found",
            ),
            capture = true,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
            currentUrl = "https://example.com/new",
        )
        assertTrue(resolved.isSuccess)
    }

    @Test
    @DisplayName("capture classifies a matching 403 challenge snapshot")
    fun captureClassifiesMatching403Challenge() {
        val resolved = resolveFinalProtocolStatus(
            trackedResponse = trackedResponse(
                requestedUrl = "https://example.com/page",
                status = 403,
                statusText = "Forbidden",
            ),
            capture = true,
            interactStatus = ProtocolStatus.STATUS_SUCCESS,
            legacyHttpCode = -1,
            currentUrl = "https://example.com/page",
            pageSource = "<html><title>Attention Required! | Cloudflare</title><body>challenges.cloudflare.com</body></html>",
        )
        assertTrue(resolved.isRetry(RetryScope.PRIVACY))
        assertTrue(resolved.isRetry(RetryScope.PRIVACY, BlockedChallengeException::class.java))
    }
}
