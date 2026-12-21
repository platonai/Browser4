package ai.platon.pulsar.rest.api.service.crawl

import ai.platon.pulsar.rest.session.PulsarSessionManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.mockito.Mockito

/**
 * When a crawl round may stop waiting for the pages it submitted.
 *
 * A round has two deadlines, and the order matters:
 *
 *  1. its own budget ([resolveRoundTimeoutMs]) — the point where it stops *accepting*
 *     new work;
 *  2. one bounded grace window ([resolveSettleGraceMs]) — the point where it stops
 *     *waiting* for the work already handed to the session.
 *
 * Skipping the second window made a round report a page as lost and then drop the parse
 * event that proved otherwise: the loads it was waiting for keep running after the wait
 * returns, and a closed ledger refuses their late events.  The tests below pin that the
 * grace window is really used, really bounded, and that the URL it gives up on is
 * reported as [CrawlRound.outstanding] (work for a resume), never silently dropped.
 *
 * The wait is driven against a real [CrawlLedger] — no browser, no session — because
 * that is the only state the decision reads.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("CrawlRoundRunner settle wait")
class CrawlRoundSettleWaitTest {

    private val runner = CrawlRoundRunner(Mockito.mock(PulsarSessionManager::class.java))

    @Test
    @Timeout(10)
    @DisplayName("a round whose URLs already settled returns without spending a single grace millisecond")
    fun settledRoundDoesNotWait() = runBlocking {
        val ledger = CrawlLedger("t-already-settled")
        ledger.submit("https://example.com/a", 1)
        ledger.recordSuccess("https://example.com/a")

        val started = System.nanoTime()
        assertTrue(runner.awaitRoundSettled("t-already-settled", ledger, 5_000L, 5_000L, "test"))

        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs < 1_000, "a settled round must not wait at all; took ${elapsedMs}ms")
    }

    @Test
    @Timeout(10)
    @DisplayName("a page that lands inside the grace window settles the round instead of becoming a loss")
    fun pageLandingInTheGraceWindowSettlesTheRound() = runBlocking {
        val ledger = CrawlLedger("t-grace-window")
        ledger.submit("https://example.com/a", 1)
        // The load that was still running when the budget expired: it arrives late, which
        // is exactly the event the old timeout path had already stopped listening for.
        launch {
            delay(120)
            ledger.recordSuccess("https://example.com/a")
        }

        val started = System.nanoTime()
        assertTrue(
            runner.awaitRoundSettled("t-grace-window", ledger, 100L, 2_000L, "test"),
            "the round must keep waiting past its budget while the grace window holds"
        )

        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs >= 90, "the budget had to expire first; took ${elapsedMs}ms")
        assertTrue(ledger.isComplete, "the late page settled the round")
        assertTrue(ledger.outstanding().isEmpty(), "nothing may be reported as outstanding once the page arrived")
    }

    @Test
    @Timeout(10)
    @DisplayName("the grace window is bounded: an URL that never arrives is reported as outstanding work")
    fun unsettledUrlIsReportedWhenTheGraceExpires() = runBlocking {
        val ledger = CrawlLedger("t-grace-expired")
        ledger.submit("https://example.com/a", 1)

        val started = System.nanoTime()
        assertFalse(
            runner.awaitRoundSettled("t-grace-expired", ledger, 100L, 300L, "test"),
            "both windows must expire before the round reports what it has"
        )

        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs >= 350, "budget + grace must both be spent; took ${elapsedMs}ms")
        assertFalse(ledger.isComplete, "an unsettled round is not complete")
        assertEquals(
            listOf("https://example.com/a"), ledger.outstanding().map { it.url },
            "the URL is work for a resume, not a settled loss"
        )
        assertTrue(ledger.failedPages().isEmpty(), "a URL that never settled is not a terminal failure")
    }

    @Test
    @Timeout(10)
    @DisplayName("without a grace window the round reports the moment its budget expires")
    fun noGraceWindowReportsAtTheBudget() = runBlocking {
        val ledger = CrawlLedger("t-no-grace")
        ledger.submit("https://example.com/a", 1)

        val started = System.nanoTime()
        assertFalse(runner.awaitRoundSettled("t-no-grace", ledger, 100L, 0L, "test"))

        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs >= 90, "the budget still has to expire; took ${elapsedMs}ms")
        assertTrue(elapsedMs < 1_000, "a zero grace window must not wait; took ${elapsedMs}ms")
        assertEquals(1, ledger.outstanding().size)
    }

    @Test
    @Timeout(10)
    @DisplayName("a page that lands inside the budget settles the round before the grace is touched")
    fun pageInsideTheBudgetSettlesEarly() = runBlocking {
        val ledger = CrawlLedger("t-in-budget")
        ledger.submit("https://example.com/a", 1)
        launch {
            delay(80)
            ledger.recordSuccess("https://example.com/a")
        }

        val started = System.nanoTime()
        assertTrue(runner.awaitRoundSettled("t-in-budget", ledger, 2_000L, 5_000L, "test"))

        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs < 1_500, "the page arrived well inside the budget; took ${elapsedMs}ms")
        assertTrue(ledger.isComplete)
    }
}