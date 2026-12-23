package ai.platon.pulsar.protocol.browser

import ai.platon.browser4.common.B4Constants.BROWSER_CHANNEL
import ai.platon.browser4.common.B4Constants.BROWSER_LAUNCH_POLICY
import ai.platon.browser4.common.B4Constants.BROWSER_LAUNCH_POLICY_ATTACHED
import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.BrowserManager
import ai.platon.pulsar.common.CheckState
import ai.platon.pulsar.browser.privacy.PrivacyManager
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_CONTEXT_NUMBER
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_MAX_OPEN_TABS
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_PROFILE_MODE
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.common.config.VolatileConfig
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
import kotlin.test.assertFalse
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
        // Contract, not moli's current declaration: moli 1.1.32 no longer declares a per-process
        // ceiling (it runs the requested tabs per context, see the plan doc §16). The arithmetic
        // still has to hold for any engine that does declare one: a context is a separate browser
        // process, so 1 page per process with 4 contexts admits 4 pages, not a 1x1 pool.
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
    fun `the channel conf resolves the server config behind the session layer`() {
        // Regression: copying a layered config with MutableConfig(conf) drops the whole fallback
        // chain, so server-side keys (engine flags, binary paths) disappeared from the channel
        // pool. A server property such as moli.block-private-networks therefore never reached
        // MoliBinaryResolver.buildCdpStartCommand.
        val serverConf = MutableConfig().apply {
            set("moli.block-private-networks", "false")
            set("moli.path", "/opt/moli/moli")
        }
        val sessionConf = VolatileConfig(serverConf).apply {
            set(BROWSER_MAX_OPEN_TABS, "8")
        }
        val taskConf = sessionConf.toVolatileConfig() // task layer -> session -> server config

        val channelConf = fetcher().channelConfFor("moli", taskConf)

        assertEquals("moli", channelConf.get(BROWSER_CHANNEL))
        assertEquals("false", channelConf.get("moli.block-private-networks"), "server engine flags must survive")
        assertFalse(channelConf.getBoolean("moli.block-private-networks", true), "the resolver reads the boolean form")
        assertEquals("/opt/moli/moli", channelConf.get("moli.path"), "server binary lookup keys must survive")
        assertEquals("8", channelConf.get(BROWSER_MAX_OPEN_TABS), "session overrides must still resolve")
    }

    @Test
    fun `a session asking for a multi-context shape gets its own pool`() {
        // The shared pool is built from the server config (permanent single context). A swarm
        // session asking for 4 contexts x 8 tabs must not be routed to it just because the
        // channel matches the server's engine.
        val sessionConf = MutableConfig().apply {
            set(BROWSER_CHANNEL, "chrome")
            set(BROWSER_PROFILE_MODE, "SEQUENTIAL")
            set(BROWSER_CONTEXT_NUMBER, "4")
            set(BROWSER_MAX_OPEN_TABS, "8")
        }
        val scoped = pageWithSession(sessionConf)

        assertNull(fetcher().channelOverrideFor(scoped), "chrome is the server engine")
        val scope = fetcher().poolScopeFor(scoped)
        assertTrue(
            scope != null && scope.startsWith("channel=chrome|"),
            "a non-default shape needs a scoped pool: $scope"
        )
        assertTrue(scope!!.contains("$BROWSER_PROFILE_MODE=SEQUENTIAL"), scope)
        assertTrue(scope.contains("$BROWSER_CONTEXT_NUMBER=4"), scope)
        assertTrue(scope.contains("$BROWSER_MAX_OPEN_TABS=8"), scope)
    }

    @Test
    fun `a session matching the shared shape keeps the shared path`() {
        // Isolate the pool shape keys: other tests in this fork launch browsers through the
        // base factory, which writes browser.profile.mode/context numbers to System properties.
        val shapeKeys = listOf(
            BROWSER_PROFILE_MODE,
            "browser.profile.path",
            "browser.context.dir",
            BROWSER_CONTEXT_NUMBER,
            "privacy.context.number",
            BROWSER_MAX_OPEN_TABS,
            "browser.display.mode",
            BROWSER_LAUNCH_POLICY,
        )
        val previous = shapeKeys.associateWith { System.getProperty(it) }
        shapeKeys.forEach { System.clearProperty(it) }
        try {
            val sessionConf = MutableConfig().apply {
                set(BROWSER_PROFILE_MODE, "DEFAULT")
            }
            assertNull(fetcher().poolScopeFor(pageWithSession(sessionConf)))
            assertNull(fetcher().scopeKeyFor(sessionConf.toVolatileConfig()))
        } finally {
            previous.forEach { (key, value) ->
                if (value == null) System.clearProperty(key) else System.setProperty(key, value)
            }
        }
    }

    @Test
    fun `a session scope key matches the scope its pages use`() {
        val sessionConf = MutableConfig().apply {
            set(BROWSER_CHANNEL, "moli")
            set(BROWSER_PROFILE_MODE, "SEQUENTIAL")
            set(BROWSER_CONTEXT_NUMBER, "4")
            set(BROWSER_MAX_OPEN_TABS, "8")
        }
        val fetcher = fetcher()
        val pageScope = fetcher.poolScopeFor(pageWithSession(sessionConf))
        val sessionScope = fetcher.scopeKeyFor(sessionConf.toVolatileConfig())

        assertTrue(pageScope != null)
        assertEquals(pageScope, sessionScope, "closing the session must find the pool its pages created")
    }

    @Test
    fun `closeScope closes and forgets the matching channel-scoped components`() {
        val fetcher = fetcher()
        val scope = "channel=moli|$BROWSER_PROFILE_MODE=SEQUENTIAL"
        var closed = false
        val child = object : ai.platon.pulsar.protocol.browser.emulator.impl.PrivacyManagedBrowserFetcher(
            mock(), mock(), mock(), MutableConfig(), closeCascaded = false,
        ) {
            override fun close() {
                closed = true
            }
        }
        fetcher.channelFetchers[scope] = child

        assertTrue(fetcher.closeScope(scope), "the matching pool must be found")
        assertTrue(closed, "the pool's own close must run")
        assertFalse(fetcher.channelFetchers.containsKey(scope), "the closed pool must be forgotten so it can be rebuilt")
        assertFalse(fetcher.closeScope(scope), "a second close must be a no-op")
    }

    @Test
    fun `a scoped pool reports healthy only when all its browsers are healthy`() {
        val sessionConf = MutableConfig().apply {
            set(BROWSER_CHANNEL, "moli")
            set(BROWSER_PROFILE_MODE, "SEQUENTIAL")
            set(BROWSER_CONTEXT_NUMBER, "4")
            set(BROWSER_MAX_OPEN_TABS, "8")
        }.toVolatileConfig()
        val fetcher = fetcher()
        val scope = fetcher.scopeKeyFor(sessionConf)!!
        assertNull(fetcher.isSessionPoolHealthy(sessionConf), "no pool yet = fresh session")

        val manager = mock<BrowserManager>()
        val child = ai.platon.pulsar.protocol.browser.emulator.impl.PrivacyManagedBrowserFetcher(
            manager, mock(), mock(), MutableConfig(), closeCascaded = false,
        )
        fetcher.channelFetchers[scope] = child
        whenever(manager.browsers).thenReturn(emptyMap())
        assertEquals(true, fetcher.isSessionPoolHealthy(sessionConf), "lazily unlaunched pool is reusable")

        val live = mock<Browser>()
        whenever(live.healthy()).thenReturn(CheckState(0, "ok"))
        whenever(manager.browsers).thenReturn(mapOf(BrowserId.createRandomTemp() to live))
        assertEquals(true, fetcher.isSessionPoolHealthy(sessionConf))

        val dead = mock<Browser>()
        whenever(dead.healthy()).thenReturn(CheckState(503, "dead"))
        whenever(manager.browsers).thenReturn(mapOf(BrowserId.createRandomTemp() to dead))
        assertEquals(false, fetcher.isSessionPoolHealthy(sessionConf), "a dead browser makes the pool stale")
    }

    @Test
    fun `a task level channel override wins over the session channel`() {
        // LoadOptions carries a per-load `-channel` in the task's own volatile layer; a session
        // channel (`swarm create --channel ...`, a crawl's copied session channel) must not
        // shadow it.
        val sessionConf = MutableConfig().apply {
            set(BROWSER_CHANNEL, "chrome")
        }
        val taskConf = sessionConf.toVolatileConfig().apply {
            set(BROWSER_CHANNEL, "moli")
        }
        val page = mock<WebPage>()
        whenever(page.conf).thenReturn(taskConf)

        assertEquals("moli", fetcher().channelOverrideFor(page))
    }

    @Test
    fun `a task level pool key wins over the session value`() {
        val sessionConf = MutableConfig().apply {
            set(BROWSER_PROFILE_MODE, "SEQUENTIAL")
            set(BROWSER_CONTEXT_NUMBER, "4")
            set(BROWSER_MAX_OPEN_TABS, "8")
        }
        val taskConf = sessionConf.toVolatileConfig().apply {
            set(BROWSER_PROFILE_MODE, "TEMPORARY")
            set(BROWSER_CONTEXT_NUMBER, "2")
        }

        val channelConf = fetcher().channelConfFor("moli", taskConf)

        assertEquals("TEMPORARY", channelConf.get(BROWSER_PROFILE_MODE))
        assertEquals("2", channelConf.get(BROWSER_CONTEXT_NUMBER))
        assertEquals("8", channelConf.get(BROWSER_MAX_OPEN_TABS), "untouched task keys fall back to the session")
    }

    @Test
    fun `a poisoned system property does not hide the session pool shape`() {
        val modeKey = "browser.profile.mode"
        val tabsKey = "browser.max.open.tabs"
        val contextKey = "browser.context.number"
        val previous = mapOf(
            modeKey to System.getProperty(modeKey),
            tabsKey to System.getProperty(tabsKey),
            contextKey to System.getProperty(contextKey),
        )
        System.setProperty(modeKey, "DEFAULT")
        System.setProperty(tabsKey, "50")
        System.setProperty(contextKey, "1")
        try {
            val sessionConf = MutableConfig().apply {
                set(BROWSER_PROFILE_MODE, "SEQUENTIAL")
                set(BROWSER_CONTEXT_NUMBER, "4")
                set(BROWSER_MAX_OPEN_TABS, "8")
            }
            val scope = fetcher().poolScopeFor(pageWithSession(sessionConf))
            assertTrue(scope != null, "a multi-context session must not fall back to the shared pool")
            assertTrue(scope!!.contains("$BROWSER_PROFILE_MODE=SEQUENTIAL"), scope)
            assertTrue(scope.contains("$BROWSER_CONTEXT_NUMBER=4"), scope)
            assertTrue(scope.contains("$BROWSER_MAX_OPEN_TABS=8"), scope)
        } finally {
            previous.forEach { (key, value) ->
                if (value == null) System.clearProperty(key) else System.setProperty(key, value)
            }
        }
    }

    @Test
    fun `an attached session keeps the shared path`() {
        val sessionConf = MutableConfig().apply {
            set(BROWSER_LAUNCH_POLICY, BROWSER_LAUNCH_POLICY_ATTACHED)
            set(BROWSER_PROFILE_MODE, "SEQUENTIAL")
            set(BROWSER_CONTEXT_NUMBER, "4")
        }
        assertNull(fetcher().poolScopeFor(pageWithSession(sessionConf)))
    }

    @Test
    fun `the channel conf prefers the session profile mode over a poisoned system property`() {
        // Creating any browser pool calls BrowserProfileGeneratorFactory ->
        // overrideBrowserContextMode, which writes `browser.profile.mode` as a JVM-wide system
        // property. MutableConfig.get consults system properties before
        // VolatileConfig.fallbackConfig, so reading the task layer returned DEFAULT for a
        // SEQUENTIAL session and the pool fell back to one permanent browser context.
        val key = "browser.profile.mode"
        val previous = System.getProperty(key)
        System.setProperty(key, "DEFAULT")
        try {
            val sessionConf = MutableConfig().apply {
                set(key, "SEQUENTIAL")
                set("browser.context.number", "4")
            }
            val taskConf = sessionConf.toVolatileConfig()
            assertEquals("DEFAULT", taskConf.get(key), "the poisoned system property shadows the task layer")

            val channelConf = fetcher().channelConfFor("moli", taskConf)

            assertEquals("SEQUENTIAL", channelConf.get(key))
            assertEquals("4", channelConf.get("browser.context.number"))
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
        }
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

    private fun pageWithSession(sessionConf: MutableConfig): WebPage {
        val taskConf = sessionConf.toVolatileConfig()
        val page = mock<WebPage>()
        whenever(page.conf).thenReturn(taskConf)
        return page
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
