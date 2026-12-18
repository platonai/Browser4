package ai.platon.pulsar.skeleton.workflow.protocol.http

import ai.platon.pulsar.browser.privacy.BlockedChallengeException
import ai.platon.pulsar.browser.privacy.BlockedResponseArgs
import ai.platon.pulsar.browser.privacy.RateLimitedException
import ai.platon.pulsar.persist.ProtocolStatus
import ai.platon.pulsar.persist.RetryScope
import ai.platon.pulsar.persist.metadata.ProtocolStatusCodes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("ProtocolStatusTranslator")
class ProtocolStatusTranslatorTest {

    @Test
    @DisplayName("200 maps to success and 404 maps to a failed 404")
    fun basicStatuses() {
        val ok = ProtocolStatusTranslator.translateHttpCode(200)
        assertTrue(ok.isSuccess)

        val notFound = ProtocolStatusTranslator.translateHttpCode(404)
        assertTrue(notFound.isFailed)
        assertEquals(ProtocolStatusCodes.SC_NOT_FOUND, notFound.minorCode)
        assertEquals("404", notFound.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
    }

    @Test
    @DisplayName("5xx keep their own HTTP code and reason instead of EXCEPTION")
    fun serverErrorsKeepOwnCode() {
        listOf(
            500 to "Internal Server Error",
            502 to "Bad Gateway",
            503 to "Service Unavailable",
            504 to "Gateway Timeout",
        ).forEach { (code, text) ->
            val status = ProtocolStatusTranslator.translateHttpCode(code, text)
            assertTrue(status.isFailed)
            assertEquals(code, status.minorCode)
            assertEquals("HTTP $code $text", status.reason)
            assertEquals(code.toString(), status.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
        }

        val noText = ProtocolStatusTranslator.translateHttpCode(503)
        assertTrue(noText.isFailed)
        assertEquals(503, noText.minorCode)
        assertEquals("HTTP 503", noText.reason)
    }

    @Test
    @DisplayName("2xx resolve to success except 204; 206 is success marked as partial content")
    fun other2xxStatuses() {
        listOf(201, 202, 203, 205).forEach { code ->
            assertTrue(ProtocolStatusTranslator.translateHttpCode(code).isSuccess, "expected success for $code")
        }

        val noContent = ProtocolStatusTranslator.translateHttpCode(204, "No Content")
        assertTrue(noContent.isFailed, "expected failed for 204")
        assertEquals(204, noContent.minorCode)
        assertEquals("HTTP 204 No Content", noContent.reason)

        val partial = ProtocolStatusTranslator.translateHttpCode(206, "Partial Content")
        assertTrue(partial.isSuccess, "expected success for 206")
        assertEquals(
            "true",
            partial.getArgOrElse(ProtocolStatusTranslator.ARG_PARTIAL_CONTENT, ""),
            "206 must be marked as partial content"
        )
        assertEquals("206", partial.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
        assertEquals("HTTP 206 Partial Content", partial.reason)
    }

    @Test
    @DisplayName("206 leaves the shared STATUS_SUCCESS untouched")
    fun partialContentDoesNotMutateSharedSuccess() {
        val before = ProtocolStatus.STATUS_SUCCESS.args.toMap()
        ProtocolStatusTranslator.translateHttpCode(206, "Partial Content")
        assertEquals(before, ProtocolStatus.STATUS_SUCCESS.args.toMap())
        assertTrue(ProtocolStatus.STATUS_SUCCESS.isSuccess)
    }

    @Test
    @DisplayName("unspecified client errors still collapse to EXCEPTION")
    fun otherStatusesUnchanged() {
        val forbidden = ProtocolStatusTranslator.translateHttpCode(403)
        assertTrue(forbidden.isFailed)
        assertEquals(ProtocolStatusCodes.EXCEPTION, forbidden.minorCode)
        assertFalse(forbidden.isSuccess)
    }

    @Test
    @DisplayName("retry exhaustion preserves a blocked challenge cause instead of a bare timeout")
    fun exhaustedBlockedChallengePreservesCause() {
        val retry = ProtocolStatus.retry(
            RetryScope.PRIVACY,
            BlockedChallengeException("header:cf-mitigated", "HTTP 403 blocked by anti-bot header: cf-mitigated"),
        )
        retry.args[ProtocolStatus.ARG_HTTP_CODE] = "403"
        retry.args[BlockedResponseArgs.KIND] = "challenge"
        retry.args[BlockedResponseArgs.RULE] = "header:cf-mitigated"
        retry.args[BlockedResponseArgs.MESSAGE] = "HTTP 403 blocked by anti-bot header: cf-mitigated"

        val failed = ProtocolStatusTranslator.translateExhaustedRetry(retry, 4)

        assertTrue(failed.isFailed)
        assertFalse(failed.isRetry)
        assertEquals(403, failed.minorCode)
        assertEquals("403", failed.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
        assertEquals("challenge", failed.getArgOrElse(BlockedResponseArgs.KIND, ""))
        assertEquals("header:cf-mitigated", failed.getArgOrElse(BlockedResponseArgs.RULE, ""))
        val reason = failed.reason.toString()
        assertTrue(reason.contains("blocked by anti-bot header"), reason)
        assertTrue(reason.contains("[challenge: header:cf-mitigated]"), reason)
        assertTrue(reason.contains("after 4 attempts"), reason)
        assertTrue(reason.contains("retry budget exhausted"), reason)
    }

    @Test
    @DisplayName("retry exhaustion preserves a rate-limited cause and retryAfter")
    fun exhaustedRateLimitPreservesCause() {
        val retry = ProtocolStatus.retry(
            RetryScope.PRIVACY,
            RateLimitedException(120_000L, "http-429", "HTTP 429 rate limited", 429),
        )
        retry.args[ProtocolStatus.ARG_HTTP_CODE] = "429"
        retry.args[BlockedResponseArgs.KIND] = "rate_limited"
        retry.args[BlockedResponseArgs.RULE] = "http-429"
        retry.args[BlockedResponseArgs.MESSAGE] = "HTTP 429 rate limited, retryAfter=120000ms"
        retry.args[BlockedResponseArgs.RETRY_AFTER] = "120000"

        val failed = ProtocolStatusTranslator.translateExhaustedRetry(retry, 4)

        assertTrue(failed.isFailed)
        assertEquals(429, failed.minorCode)
        assertEquals("429", failed.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
        assertEquals("rate_limited", failed.getArgOrElse(BlockedResponseArgs.KIND, ""))
        assertEquals("120000", failed.getArgOrElse(BlockedResponseArgs.RETRY_AFTER, ""))
        val reason = failed.reason.toString()
        assertTrue(reason.contains("HTTP 429 rate limited"), reason)
        assertTrue(reason.contains("[rate_limited: http-429]"), reason)
        assertEquals(
            1,
            Regex("retryAfter=").findAll(reason).count(),
            "retryAfter must not be duplicated in the reason: $reason",
        )
        assertTrue(reason.contains("after 4 attempts"), reason)
    }

    @Test
    @DisplayName("retry exhaustion falls back to the reason class when blocked args are absent")
    fun exhaustedBlockedWithoutArgsFallsBack() {
        val retry = ProtocolStatus.retry(
            RetryScope.PRIVACY,
            BlockedChallengeException("marker:captcha", "blocked"),
        )

        val failed = ProtocolStatusTranslator.translateExhaustedRetry(retry, 2)

        assertTrue(failed.isFailed)
        assertEquals(403, failed.minorCode)
        val reason = failed.reason.toString()
        assertTrue(reason.contains("[challenge]"), reason)
        assertTrue(reason.contains("after 2 attempts"), reason)
    }

    @Test
    @DisplayName("retry exhaustion keeps a generic retry timeout but preserves its reason")
    fun exhaustedGenericRetryPreservesReason() {
        val retry = ProtocolStatus.retry(RetryScope.CRAWL, "PrivacyException")

        val failed = ProtocolStatusTranslator.translateExhaustedRetry(retry, 4)

        assertTrue(failed.isFailed)
        assertEquals(ProtocolStatusCodes.SC_REQUEST_TIMEOUT, failed.minorCode)
        val reason = failed.reason.toString()
        assertTrue(reason.contains("retry budget exhausted"), reason)
        assertTrue(reason.contains("after 4 attempts"), reason)
        assertTrue(reason.contains("PrivacyException"), reason)
    }

    @Test
    @DisplayName("describeRetryReason formats blocked retries and falls back to the raw reason")
    fun describeRetryReasonFormatsBlockedRetry() {
        val retry = ProtocolStatus.retry(
            RetryScope.PRIVACY,
            BlockedChallengeException("header:cf-mitigated", "blocked"),
        )
        retry.args[ProtocolStatus.ARG_HTTP_CODE] = "403"
        retry.args[BlockedResponseArgs.KIND] = "challenge"
        retry.args[BlockedResponseArgs.RULE] = "header:cf-mitigated"
        retry.args[BlockedResponseArgs.MESSAGE] = "HTTP 403 blocked by anti-bot header: cf-mitigated"

        val described = ProtocolStatusTranslator.describeRetryReason(retry)
        assertTrue(described.contains("HTTP 403 blocked by anti-bot header: cf-mitigated"), described)
        assertTrue(described.contains("[challenge: header:cf-mitigated]"), described)

        val generic = ProtocolStatus.retry(RetryScope.CRAWL, "PrivacyException")
        assertEquals("PrivacyException", ProtocolStatusTranslator.describeRetryReason(generic))
    }
}
