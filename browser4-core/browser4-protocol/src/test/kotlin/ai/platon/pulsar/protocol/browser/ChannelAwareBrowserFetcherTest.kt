package ai.platon.pulsar.protocol.browser

import ai.platon.browser4.common.B4Constants.BROWSER_CHANNEL
import ai.platon.pulsar.api.BrowserManager
import ai.platon.pulsar.browser.privacy.PrivacyManager
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.persist.WebPage
import ai.platon.pulsar.skeleton.workflow.protocol.browser.BrowserEmulator
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
        // batch; only engines that publish a ceiling (moli: 1) are serialized.
        assertEquals(Int.MAX_VALUE, fetcher().concurrencyLimit("chrome"))
        assertEquals(Int.MAX_VALUE, fetcher().concurrencyLimit("no-such-engine"))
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
