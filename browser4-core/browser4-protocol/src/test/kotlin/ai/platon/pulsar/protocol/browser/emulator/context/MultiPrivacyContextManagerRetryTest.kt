package ai.platon.pulsar.protocol.browser.emulator.context

import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.persist.model.GoraWebPage
import ai.platon.pulsar.skeleton.workflow.common.FetchWaitListener
import kotlinx.coroutines.runBlocking
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MultiPrivacyContextManagerRetryTest {
    @Test
    fun `privacy retry limit accepts zero and defaults invalid values to five`() {
        assertEquals(0, MultiPrivacyContextManager.maxPrivacyRetries("0"))
        assertEquals(1, MultiPrivacyContextManager.maxPrivacyRetries("1"))
        assertEquals(5, MultiPrivacyContextManager.maxPrivacyRetries("5"))
        assertEquals(5, MultiPrivacyContextManager.maxPrivacyRetries("-1"))
        assertEquals(5, MultiPrivacyContextManager.maxPrivacyRetries("invalid"))
        assertEquals(5, MultiPrivacyContextManager.maxPrivacyRetries(null))
    }

    @Test
    fun `privacy retry limit allows exactly the configured number of retries`() {
        assertFalse(MultiPrivacyContextManager.isPrivacyRetryAllowed(1, 0))
        assertTrue(MultiPrivacyContextManager.isPrivacyRetryAllowed(1, 1))
        assertFalse(MultiPrivacyContextManager.isPrivacyRetryAllowed(2, 1))
        assertTrue(MultiPrivacyContextManager.isPrivacyRetryAllowed(5, 5))
        assertFalse(MultiPrivacyContextManager.isPrivacyRetryAllowed(6, 5))
    }

    @Test
    fun `pool full wait follows the non-SPA per-page timeout unless explicitly configured`() {
        // Non-SPA default: fetch.task.timeout is PT10M.
        assertEquals(600_000L, MultiPrivacyContextManager.waitBudgetMillis(ImmutableConfig()))
        val configured = MutableConfig().apply {
            set(MultiPrivacyContextManager.TASK_WAIT_MAX_KEY, "3s")
        }
        assertEquals(3_000L, MultiPrivacyContextManager.waitBudgetMillis(configured))
        val disabled = MutableConfig().apply {
            set(MultiPrivacyContextManager.TASK_WAIT_MAX_KEY, "0")
        }
        assertEquals(0L, MultiPrivacyContextManager.waitBudgetMillis(disabled))
        val invalid = MutableConfig().apply {
            set(MultiPrivacyContextManager.TASK_WAIT_MAX_KEY, "not-a-duration")
        }
        assertEquals(600_000L, MultiPrivacyContextManager.waitBudgetMillis(invalid), "invalid config falls back")
    }

    @Test
    fun `pool full wait derives from the configured non-SPA page timeout and SPA falls back`() {
        val shorterPageTimeout = MutableConfig().apply {
            // Pin non-SPA mode so a leaked JVM-wide system property cannot shadow it.
            set("browser.spa.mode", "false")
            set("fetch.task.timeout", "3m")
        }
        assertEquals(180_000L, MultiPrivacyContextManager.waitBudgetMillis(shorterPageTimeout))

        val spa = MutableConfig().apply {
            set("browser.spa.mode", "true")
            set("fetch.task.timeout", Duration.ofDays(1000).toString())
        }
        assertEquals(
            600_000L, MultiPrivacyContextManager.waitBudgetMillis(spa),
            "SPA's 1000-day fetch timeout must fall back to the crawl default"
        )

        val zeroPageTimeout = MutableConfig().apply {
            set("fetch.task.timeout", "0s")
        }
        assertEquals(600_000L, MultiPrivacyContextManager.waitBudgetMillis(zeroPageTimeout))
    }

    @Test
    fun `waiting for a driver promise reports heartbeats and returns as soon as it appears`() = runBlocking {
        val page = GoraWebPage.newWebPage("https://example.com/", MutableConfig().toVolatileConfig())
        val beats = mutableListOf<Long>()
        page.putBean(FetchWaitListener { beats.add(it) })
        var virtualNow = 0L
        val promiseAt = 5_000L
        val waited = MultiPrivacyContextManager.awaitWebDriverPromise(
            page = page,
            maxWaitMillis = 10_000L,
            hasPromise = { virtualNow >= promiseAt },
            pollIntervalMillis = 1_000L,
            heartbeatIntervalMillis = 2_000L,
            nowMillis = { virtualNow },
            sleep = { virtualNow += it }
        )
        assertEquals(5_000L, waited)
        assertTrue(beats.firstOrNull() == 0L, "the first heartbeat must be reported immediately: $beats")
        assertTrue(beats.any { it >= 2_000L }, "heartbeats must continue while waiting: $beats")
    }

    @Test
    fun `waiting for a driver promise stops at the budget when none appears`() = runBlocking {
        var virtualNow = 0L
        val waited = MultiPrivacyContextManager.awaitWebDriverPromise(
            page = null,
            maxWaitMillis = 5_000L,
            hasPromise = { false },
            pollIntervalMillis = 1_000L,
            heartbeatIntervalMillis = 30_000L,
            nowMillis = { virtualNow },
            sleep = { virtualNow += it }
        )
        assertEquals(5_000L, waited)
    }

    @Test
    fun `waiting stops early when an already promised or disabled budget is seen`() = runBlocking {
        var sleeps = 0
        val immediate = MultiPrivacyContextManager.awaitWebDriverPromise(
            page = null,
            maxWaitMillis = 10_000L,
            hasPromise = { true },
            sleep = { sleeps++ }
        )
        assertEquals(0L, immediate)
        val disabled = MultiPrivacyContextManager.awaitWebDriverPromise(
            page = null,
            maxWaitMillis = 0L,
            hasPromise = { false },
            sleep = { sleeps++ }
        )
        assertEquals(0L, disabled)
        assertEquals(0, sleeps, "an immediate promise or disabled budget must not sleep")
    }

    @Test
    fun `waiting stops early when the context becomes unusable`() = runBlocking {
        var virtualNow = 0L
        val waited = MultiPrivacyContextManager.awaitWebDriverPromise(
            page = null,
            maxWaitMillis = 10_000L,
            hasPromise = { false },
            isUsable = { virtualNow < 2_000L },
            pollIntervalMillis = 1_000L,
            heartbeatIntervalMillis = 30_000L,
            nowMillis = { virtualNow },
            sleep = { virtualNow += it }
        )
        assertEquals(2_000L, waited)
    }
}
