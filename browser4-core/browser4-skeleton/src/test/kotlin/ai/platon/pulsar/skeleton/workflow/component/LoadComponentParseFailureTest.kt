package ai.platon.pulsar.skeleton.workflow.component

import ai.platon.pulsar.core.api.WebPage
import ai.platon.pulsar.persist.ProtocolStatus
import ai.platon.pulsar.persist.RetryScope
import ai.platon.pulsar.persist.metadata.ProtocolStatusCodes
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Regression tests for issue #678: a page that fetched zero bytes could never be parsed, and the
 * parse failure put it back into the CRAWL retry state. Because a retry parses the same empty
 * bytes again, the url was re-queued forever — pages kept being persisted while every swarm task
 * stayed `processing`, so `swarm submit --wait` only ever timed out.
 */
@DisplayName("parse failure on an empty page ends the load instead of retrying")
class LoadComponentParseFailureTest {

    private fun page(
        contentLength: Long,
        protocolStatus: ProtocolStatus = ProtocolStatus.STATUS_SUCCESS,
    ): WebPage = mockk {
        every { this@mockk.contentLength } returns contentLength
        every { this@mockk.protocolStatus } returns protocolStatus
    }

    @Test
    fun `an empty page is failed, not retried`() {
        val status = LoadComponent.protocolStatusForParseFailure(page(0L))

        assertTrue(status.isFailed, "an empty page cannot parse, so the load must be terminal")
        assertFalse(status.isRetry, "retrying an empty page re-parses the same empty bytes forever")
        assertEquals(ProtocolStatusCodes.SC_REQUEST_TIMEOUT, status.minorCode)
        assertEquals("empty page content: the fetch returned 0 bytes", status.reason)
    }

    @Test
    fun `a page with content keeps the retry`() {
        val status = LoadComponent.protocolStatusForParseFailure(page(2048L))

        assertTrue(status.isRetry, "a non-empty page may parse on a later attempt")
        assertEquals("parse failed", status.reason)
    }

    @Test
    fun `a retry status from the fetch layer is preserved`() {
        val fetchRetry = ProtocolStatus.retry(RetryScope.PRIVACY, "No driver available")

        val status = LoadComponent.protocolStatusForParseFailure(page(0L, fetchRetry))

        assertSame(fetchRetry, status, "a zero-byte retry is the expected symptom, not a terminal failure")
    }

    @Test
    fun `a cancel status from the fetch layer is preserved`() {
        val canceled = ProtocolStatus.cancel("task canceled")

        val status = LoadComponent.protocolStatusForParseFailure(page(0L, canceled))

        assertSame(canceled, status, "a cancel status must not be turned into a terminal failure")
    }
}
