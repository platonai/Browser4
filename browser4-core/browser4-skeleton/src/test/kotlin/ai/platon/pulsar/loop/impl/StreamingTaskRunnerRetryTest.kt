package ai.platon.pulsar.loop.impl

import ai.platon.pulsar.browser.privacy.BlockedChallengeException
import ai.platon.pulsar.browser.privacy.BlockedResponseArgs
import ai.platon.pulsar.browser.privacy.RateLimitedException
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.urls.PlainUrl
import ai.platon.pulsar.common.urls.UrlAware
import ai.platon.pulsar.core.api.WebPage
import ai.platon.pulsar.persist.ProtocolStatus
import ai.platon.pulsar.persist.RetryScope
import ai.platon.pulsar.persist.metadata.ProtocolStatusCodes
import ai.platon.pulsar.persist.model.GoraWebPage
import ai.platon.pulsar.skeleton.context.support.AbstractPulsarContext
import ai.platon.pulsar.skeleton.session.BasicPulsarSession
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/**
 * Regression tests for issue #577: the streaming task loop retried tasks
 * without any bound because `page.fetchRetries` was never advanced in the
 * streaming path (the WebDB fetch schedule that increments it is not used by
 * [StreamingTaskRunner]). A PrivacyException-driven crawl retry therefore ran
 * forever ("Trying 1th 43s later" in the logs).
 */
class StreamingTaskRunnerRetryTest {

    private val context = mockk<AbstractPulsarContext>(relaxed = true)
    private val session = BasicPulsarSession(context, ImmutableConfig().toVolatileConfig())
    private val runner = StreamingTaskRunner(emptySequence<UrlAware>(), session, autoClose = false)

    private fun invokeHandleRetry0(url: UrlAware, page: WebPage?) {
        val method = StreamingTaskRunner::class.java
            .getDeclaredMethod("handleRetry0", UrlAware::class.java, WebPage::class.java)
        method.isAccessible = true
        method.invoke(runner, url, page)
    }

    private fun retryPage(url: String = "https://example.com"): GoraWebPage {
        val page = GoraWebPage.newWebPage(url, ImmutableConfig().toVolatileConfig())
        page.protocolStatus = ProtocolStatus.retry(RetryScope.CRAWL, "PrivacyException")
        return page
    }

    @Test
    fun `retry within budget advances the retry counter`() {
        val page = retryPage()
        page.fetchRetries = 0
        page.maxRetries = 3

        invokeHandleRetry0(PlainUrl("https://example.com"), page)

        assertEquals(1, page.fetchRetries, "The streaming loop must advance the retry counter")
        assertTrue(page.protocolStatus.isRetry)
        verify(exactly = 1) { context.persist(page) }
    }

    @Test
    fun `retry budget exhaustion stops the retry loop and marks the page as failed`() {
        val page = retryPage()
        page.fetchRetries = 3
        page.maxRetries = 3

        invokeHandleRetry0(PlainUrl("https://example.com"), page)

        // No more retries: the page must reach a terminal (failed) state so
        // downstream consumers can report the failure instead of retrying forever.
        assertTrue(
            page.protocolStatus.isFailed,
            "Expected a failed protocol status but got ${page.protocolStatus}"
        )
        assertEquals(ProtocolStatusCodes.SC_REQUEST_TIMEOUT, page.protocolStatus.minorCode)
        assertTrue(
            page.protocolStatus.reason.toString().contains("PrivacyException"),
            "the last retry reason must survive exhaustion: ${page.protocolStatus.reason}"
        )
        // The terminal status is written back, otherwise the next attempt is rebuilt
        // from the store in the retry state and loops again (issue #678).
        verify(exactly = 1) { context.persist(match { it.protocolStatus.isFailed }) }
    }

    private fun blockedRetryPage(): GoraWebPage {
        val page = GoraWebPage.newWebPage("https://example.com/blocked", ImmutableConfig().toVolatileConfig())
        val status = ProtocolStatus.retry(
            RetryScope.PRIVACY,
            BlockedChallengeException("header:cf-mitigated", "HTTP 403 blocked by anti-bot header: cf-mitigated"),
        )
        status.args[ProtocolStatus.ARG_HTTP_CODE] = "403"
        status.args[BlockedResponseArgs.KIND] = "challenge"
        status.args[BlockedResponseArgs.RULE] = "header:cf-mitigated"
        status.args[BlockedResponseArgs.MESSAGE] = "HTTP 403 blocked by anti-bot header: cf-mitigated"
        page.protocolStatus = status
        return page
    }

    @Test
    fun `blocked challenge retry exhaustion keeps the anti-bot cause`() {
        val page = blockedRetryPage()
        page.fetchRetries = 3
        page.maxRetries = 3

        invokeHandleRetry0(PlainUrl("https://example.com/blocked"), page)

        val status = page.protocolStatus
        assertTrue(status.isFailed, "expected terminal failure, got $status")
        assertFalse(status.isRetry, "budget exhaustion must stop retrying")
        assertEquals(403, status.minorCode, "a blocked 403 must not collapse into a bare 408 timeout")
        assertEquals("403", status.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
        assertEquals("challenge", status.getArgOrElse(BlockedResponseArgs.KIND, ""))
        assertEquals("header:cf-mitigated", status.getArgOrElse(BlockedResponseArgs.RULE, ""))
        val reason = status.reason.toString()
        assertTrue(reason.contains("anti-bot header"), reason)
        assertTrue(reason.contains("[challenge: header:cf-mitigated]"), reason)
        assertTrue(reason.contains("retry budget exhausted"), reason)
        assertTrue(reason.contains("after 4 attempts"), reason)
        verify(exactly = 1) { context.persist(match { it.protocolStatus.isFailed }) }
    }

    @Test
    fun `rate limited retry exhaustion keeps the 429 cause and retry delay`() {
        val page = GoraWebPage.newWebPage("https://example.com/limited", ImmutableConfig().toVolatileConfig())
        val status = ProtocolStatus.retry(
            RetryScope.PRIVACY,
            RateLimitedException(120_000L, "http-429", "HTTP 429 rate limited", 429),
        )
        status.args[ProtocolStatus.ARG_HTTP_CODE] = "429"
        status.args[BlockedResponseArgs.KIND] = "rate_limited"
        status.args[BlockedResponseArgs.RULE] = "http-429"
        status.args[BlockedResponseArgs.MESSAGE] = "HTTP 429 rate limited, retryAfter=120000ms"
        status.args[BlockedResponseArgs.RETRY_AFTER] = "120000"
        page.protocolStatus = status
        page.fetchRetries = 3
        page.maxRetries = 3

        invokeHandleRetry0(PlainUrl("https://example.com/limited"), page)

        val result = page.protocolStatus
        assertTrue(result.isFailed, "expected terminal failure, got $result")
        assertEquals(429, result.minorCode)
        assertEquals("429", result.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
        assertEquals("rate_limited", result.getArgOrElse(BlockedResponseArgs.KIND, ""))
        assertEquals("120000", result.getArgOrElse(BlockedResponseArgs.RETRY_AFTER, ""))
        val reason = result.reason.toString()
        assertTrue(reason.contains("HTTP 429 rate limited"), reason)
        assertTrue(reason.contains("[rate_limited: http-429]"), reason)
        assertTrue(reason.contains("retryAfter=120000ms"), reason)
        assertEquals(1, Regex("retryAfter=").findAll(reason).count(), "retryAfter duplicated: $reason")
    }

    @Test
    fun `maxRetries fallback protects pages without an explicit budget`() {
        val page = retryPage()
        page.fetchRetries = 3
        page.maxRetries = 0 // not set — must fall back to a sane default (3)

        invokeHandleRetry0(PlainUrl("https://example.com"), page)

        assertTrue(page.protocolStatus.isFailed, "A page without maxRetries must still be bounded")
    }

    @Test
    fun `null page retry is bounded by the link retry budget`() {
        val link = PlainUrl("https://example.com/null-page")

        // No page at all: the first two attempts are re-queued...
        invokeHandleRetry0(link, null)
        invokeHandleRetry0(link, null)
        invokeHandleRetry0(link, null)

        // ... the fourth attempt (3 = default budget) stops the loop.
        val attempts = readNullPageRetryCount(runner, link)
        assertEquals(3, attempts)
    }

    private fun readNullPageRetryCount(runner: StreamingTaskRunner, url: UrlAware): Int? {
        val field = StreamingTaskRunner::class.java.getDeclaredField("nullPageRetryCounts")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val map = field.get(runner) as MutableMap<UrlAware, Int>
        return map[url]
    }

    private fun invokeHandleNullPageRetry(url: UrlAware): Boolean {
        val method = StreamingTaskRunner::class.java
            .getDeclaredMethod("handleNullPageRetry", UrlAware::class.java)
        method.isAccessible = true
        return method.invoke(runner, url) as Boolean
    }

    @Test
    fun `null page retry reports whether another attempt was scheduled`() {
        val link = PlainUrl("https://example.com/null-page-exhausted")

        // The first three attempts are re-queued...
        assertTrue(invokeHandleNullPageRetry(link))
        assertTrue(invokeHandleNullPageRetry(link))
        assertTrue(invokeHandleNullPageRetry(link))

        // ...the fourth stops the loop, so the caller can report the null page.
        assertFalse(invokeHandleNullPageRetry(link), "an exhausted budget must let the task report the null page")
        assertNull(
            readNullPageRetryCount(runner, link),
            "an exhausted budget is cleared so a later submission of the same url starts fresh"
        )
    }
}
