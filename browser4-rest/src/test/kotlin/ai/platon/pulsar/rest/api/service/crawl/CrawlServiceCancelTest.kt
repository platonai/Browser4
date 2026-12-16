package ai.platon.pulsar.rest.api.service.crawl

import ai.platon.pulsar.rest.session.PulsarSessionManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.mockito.Mockito
import org.mockito.kotlin.whenever

/**
 * What a *cancelled* crawl reports.
 *
 * Cancellation is a choice, not a loss: the terminal record must say the task was
 * cancelled, must not claim pages a round never finished publishing, and must leave the
 * checkpoint in place so `crawl resume` can continue.  This path is unreachable from
 * the rest of the unit suite — every other test lets its task finish — and it is the
 * one that replaced "a record that stayed PROCESSING forever" (see
 * `CrawlService.writeCancelled`).
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("CrawlService cancellation")
class CrawlServiceCancelTest {

    private val sessionManager: PulsarSessionManager = Mockito.mock(PulsarSessionManager::class.java)

    private val crawlService = CrawlService(sessionManager)

    @AfterEach
    fun tearDown() {
        runCatching { crawlService.shutdown() }
    }

    @Test
    @Timeout(10)
    @DisplayName("cancelling a running crawl writes a terminal record that claims no page")
    fun cancelWritesATerminalRecord() {
        // Hold the worker inside its first browser-facing call so the job is genuinely in
        // flight when cancel() runs: an unreachable site makes the crawl finish in a few
        // milliseconds, and a task that has already finished cannot exercise this path.
        whenever(sessionManager.agenticContext).thenAnswer {
            Thread.sleep(400)
            throw IllegalStateException("no agentic context in this test")
        }

        val taskId = crawlService.submit(CrawlRequest(url = "https://example.com/portal", depth = 1))
        Thread.sleep(50)

        assertTrue(crawlService.cancel(taskId), "a running task must be cancellable")

        val record = crawlService.getResult(taskId)
        assertEquals(CrawlStatus.REQUEST_TIMEOUT, record.status)
        assertTrue(
            record.error.orEmpty().contains("Cancelled by user"),
            "the record must say the caller cancelled it, got: ${record.error}"
        )
        assertEquals(0, record.pagesFound, "a round killed by the cancellation claims no page")
        assertTrue(record.pages.isNullOrEmpty(), "partial pages of a cancelled round are not claimed: ${record.pages}")
        assertTrue(record.finishTime != null, "a cancelled task is terminal, not left PROCESSING")
    }
}