package ai.platon.pulsar.protocol.browser

import ai.platon.browser4.common.B4Constants.BROWSER_CHANNEL
import ai.platon.pulsar.api.BrowserManager
import ai.platon.pulsar.browser.privacy.PrivacyManager
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_CONTEXT_NUMBER
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_MAX_OPEN_TABS
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_PROFILE_MODE
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.persist.WebPage
import ai.platon.pulsar.persist.model.GoraWebPage
import ai.platon.pulsar.skeleton.workflow.common.FetchWaitListener
import ai.platon.pulsar.skeleton.workflow.protocol.browser.BrowserEmulator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The single product browser fetcher must honour a session-level `browser.channel`.
 *
 * `page.conf` inherits the session config, so the requested engine is readable at fetch time;
 * pages naming a different engine are routed to channel-scoped components, while pages without a
 * channel (or naming the server's own engine / an alias of it) keep the shared path. These tests
 * pin the routing decision — the component construction is covered by the moli end-to-end run.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("channel-aware browser fetcher routing")
class ChannelAwareBrowserFetcherTest {

    @Test
    fun `a page without a channel keeps the shared path`() {
        assertNull(fetcher().channelOverrideFor(page(null)))
    }

    @Test
    fun `a page naming the server engine keeps the shared path`() {
        assertNull(fetcher().channelOverrideFor(page("chrome")))
        assertNull(fetcher("chrome").channelOverrideFor(page("chrome")))
        assertNull(fetcher().channelOverrideFor(page(" chrome ")))
    }

    @Test
    fun `an alias of the server engine keeps the shared path`() {
        // `google-chrome` resolves to the same resolver as `chrome`; a second component set
        // would open a second Chrome pool for no reason.
        assertNull(fetcher("chrome").channelOverrideFor(page("google-chrome")))
    }

    @Test
    fun `a page naming another engine is routed to that engine`() {
        assertEquals("moli", fetcher().channelOverrideFor(page("moli")))
        assertEquals("moli", fetcher("chrome").channelOverrideFor(page(" moli ")))
    }

    @Test
    fun `the server engine may itself be a non-Chromium engine`() {
        assertNull(fetcher("moli").channelOverrideFor(page("moli")))
        assertEquals("chrome", fetcher("moli").channelOverrideFor(page("chrome")))
    }

    @Test
    fun `an engine without a declared ceiling is not gated`() {
        // Chrome declares no maxConcurrentPages, so the per-channel gate must never block a
        // batch; only engines that publish a ceiling are serialized.
        assertEquals(Int.MAX_VALUE, fetcher().concurrencyLimit("chrome"))
        assertEquals(Int.MAX_VALUE, fetcher().concurrencyLimit("no-such-engine"))
        assertEquals(Int.MAX_VALUE, fetcher().pageLoadLimit("chrome", realPage("chrome")))
    }

    @Test
    fun `a per-process ceiling admits one page per browser context`() {
        // moli declares maxConcurrentPagesPerContext = 1; each context is a separate browser
        // process, so a 4-context session may run 4 pages at once instead of a 1x1 pool.
        assertEquals(4, fetcher().pageLoadLimit(null, 1, 4))
        assertEquals(1, fetcher().pageLoadLimit(null, 1, 1))
    }

    @Test
    fun `an engine-wide ceiling is used as the total`() {
        assertEquals(4, fetcher().pageLoadLimit(4, null, 8))
        // A per-process declaration takes precedence when an engine declares both.
        assertEquals(6, fetcher().pageLoadLimit(4, 2, 3))
        assertEquals(Int.MAX_VALUE, fetcher().pageLoadLimit(null, null, 4))
        assertEquals(Int.MAX_VALUE, fetcher().pageLoadLimit(0, 0, 4), "non-positive caps mean no cap")
    }

    @Test
    fun `the channel conf carries the session pool keys`() {
        // The task conf is a volatile layer over the session config; a plain copy dropped the
        // session values and the pool fell back to the server defaults (one permanent context,
        // eight tabs), so a four-context swarm ran in one browser process.
        val sessionConf = MutableConfig()
        sessionConf.set(BROWSER_PROFILE_MODE, "SEQUENTIAL")
        sessionConf.set(BROWSER_CONTEXT_NUMBER, "4")
        sessionConf.set(BROWSER_MAX_OPEN_TABS, "1")

        val channelConf = fetcher().channelConfFor("moli", sessionConf.toVolatileConfig())

        assertEquals("moli", channelConf.get(BROWSER_CHANNEL))
        assertEquals("SEQUENTIAL", channelConf.get(BROWSER_PROFILE_MODE), "the profile mode decides multi-context")
        assertEquals("4", channelConf.get(BROWSER_CONTEXT_NUMBER))
        assertEquals("1", channelConf.get(BROWSER_MAX_OPEN_TABS))
    }

    @Test
    fun `a page queued for an engine slot reports progress and then gets the slot`() = runBlocking {
        // A single-page engine is busy: the next page has to wait, and the timer that detects
        // hung tasks is already running (the load pipeline stamped startedTime before the
        // fetch). Without the heartbeat the reaper would fail that healthy page as a timeout.
        val gate = Semaphore(1)
        gate.acquire()
        val page = realPage("moli")
        val beats = AtomicInteger()
        page.putBean(FetchWaitListener { beats.incrementAndGet() })

        val waiter = async(Dispatchers.Default) { fetcher().acquireSlot(gate, page) }
        withTimeout(5_000) {
            while (beats.get() == 0) {
                delay(10)
            }
        }
        gate.release()

        val waited = waiter.await()
        assertTrue(waited >= 0, "the waiter must acquire the slot once the engine is free")
        assertTrue(
            beats.get() >= 1,
            "a queued page must report progress, otherwise the stale-task reaper fails it"
        )
    }

    @Test
    fun `a closed fetcher refuses to create channel-scoped components`() {
        // Regression: a fetch already in flight when the fetcher is closed used to
        // create a channel-scoped component set *after* the close loop had run, so
        // that browser manager was never closed and leaked for the process lifetime.
        val fetcher = fetcher()
        fetcher.close()

        assertFailsWith<IllegalStateException> {
            fetcher.channelFetcher("moli", page("moli"))
        }
        assertFailsWith<IllegalStateException> {
            runBlocking { fetcher.fetchContentDeferred(page("moli")) }
        }
    }

    // ---- helpers ------------------------------------------------------------------------

    private fun fetcher(serverChannel: String? = null): ChannelAwareBrowserFetcher {
        val conf = MutableConfig()
        if (serverChannel != null) {
            conf.set(BROWSER_CHANNEL, serverChannel)
        }
        return ChannelAwareBrowserFetcher(
            mock<BrowserManager>(),
            mock<PrivacyManager>(),
            mock<BrowserEmulator>(),
            conf,
            closeCascaded = false,
        )
    }

    private fun realPage(channel: String?): WebPage {
        val pageConf = MutableConfig()
        if (channel != null) {
            pageConf.set(BROWSER_CHANNEL, channel)
        }
        return GoraWebPage.newWebPage("https://example.com/", pageConf.toVolatileConfig())
    }

    private fun page(channel: String?): WebPage {
        val pageConf = MutableConfig()
        if (channel != null) {
            pageConf.set(BROWSER_CHANNEL, channel)
        }
        val page = mock<WebPage>()
        whenever(page.conf).thenReturn(pageConf.toVolatileConfig())
        return page
    }
}
