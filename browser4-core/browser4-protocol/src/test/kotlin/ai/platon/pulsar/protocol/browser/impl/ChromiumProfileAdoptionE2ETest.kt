package ai.platon.pulsar.protocol.browser.impl

import ai.platon.browser4.common.B4Constants
import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.ChromeOptions
import ai.platon.pulsar.api.LauncherOptions
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.chrome.ChromeDestroyer
import ai.platon.pulsar.chrome.ChromeLauncher
import ai.platon.pulsar.common.Runtimes
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.config.ImmutableConfig
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Real-browser check of the pre-flight in [DefaultBrowserFactory]: a profile that already has a
 * browser serving it is borrowed, not launched again.
 *
 * The unit tests around [DefaultBrowserFactory] cover the readers and the reaping wrapper; they
 * cannot prove that a second launch against the same profile actually returns a usable browser on
 * the same DevTools endpoint without starting (and later killing) another Chromium. That is what
 * this scenario does, with a throwaway profile so no real profile is touched.
 *
 * Tagged [Tag("E2E")] / [Tag("RequiresBrowser")] / [Tag("Slow")]: it starts Chrome on a throwaway
 * profile. The first launch goes through [DefaultBrowserFactory]'s own DevToolsActivePort launch
 * path, the second one borrows the browser the first one started.
 */
@Tag("E2E")
@Tag("RequiresBrowser")
@Tag("Slow")
class ChromiumProfileAdoptionE2ETest {

    private lateinit var contextDir: Path
    private lateinit var browserId: BrowserId
    private lateinit var profileDir: Path
    private val browsers = mutableListOf<Browser>()

    @BeforeEach
    fun setUp() {
        assumeTrue(
            runCatching { ChromeLauncher.searchChromeBinary() }.isSuccess,
            "Chrome/Chromium is required to run the profile-adoption scenario"
        )
        contextDir = Files.createTempDirectory("b4-profile-adoption")
        browserId = BrowserId(contextDir, BrowserType.PULSAR_CHROME)
        profileDir = browserId.userDataDir
    }

    @AfterEach
    fun tearDown() {
        browsers.forEach { runCatching { it.close() } }
        browsers.clear()
        // Whatever the assertions proved, never leave a browser holding the throwaway profile.
        if (::profileDir.isInitialized) {
            runCatching { ChromeDestroyer(profileDir).destroyForcibly() }
        }
        if (::contextDir.isInitialized) {
            runCatching { contextDir.toFile().deleteRecursively() }
        }
    }

    @Test
    @DisplayName("a second launch borrows the browser already serving the profile, and only the first one reaps it")
    fun secondLaunchBorrowsTheServingBrowser() = assertSecondLaunchBorrows(headless = true)

    @Test
    @DisplayName("the same borrowing holds when the browser runs with a GUI window")
    fun secondLaunchBorrowsTheServingBrowserInGuiMode() {
        assumeTrue(!Runtimes.hasOnlyHeadlessBrowser(), "GUI mode requires a display")
        assertSecondLaunchBorrows(headless = false)
    }

    @Test
    @DisplayName("concurrent launches of one profile serialize onto a single browser")
    fun concurrentLaunchesSerializeOntoOneBrowser() {
        // Two factory instances: launch() is synchronized per instance, so only the per-profile
        // lock can keep them apart - which is exactly what this asserts.
        val factories = listOf(newFactory(), newFactory())
        val launchOptions = ChromeOptions().apply { headless = true }
        val started = CountDownLatch(1)
        val ready = CountDownLatch(factories.size)
        val results = CopyOnWriteArrayList<Result<Browser>>()

        factories.mapIndexed { index, (factory, launcherOptions) ->
            Thread({
                started.await()
                results += runCatching { factory.launch(browserId, launcherOptions, launchOptions) }
                ready.countDown()
            }, "b4-concurrent-launch-$index").apply { isDaemon = true; start() }
        }
        started.countDown()
        assertTrue(ready.await(LAUNCH_TIMEOUT_SECONDS, TimeUnit.SECONDS), "both launches must finish")

        val launched = results.map { it.getOrThrow() }
        browsers += launched
        assertEquals(factories.size, launched.size)
        assertEquals(
            1, launched.map { it.port }.distinct().size,
            "concurrent launches of one profile must end up on one browser, got ports ${launched.map { it.port }}"
        )
        assertEquals(
            1, launched.count { it is RecoveredChromiumBrowser },
            "exactly one launch started the browser; the others must borrow it instead of owning it"
        )

        val port = launched.first().port
        launched.first { it !is RecoveredChromiumBrowser }.close()
        assertTrue(isPortOpen(port), "closing a borrowing handle must not stop the shared browser")
    }

    private fun assertSecondLaunchBorrows(headless: Boolean) {
        val (factory, launcherOptions) = newFactory()
        val launchOptions = ChromeOptions().apply { this.headless = headless }

        val owner = factory.launch(browserId, launcherOptions, launchOptions)
        browsers += owner
        assertTrue(owner.isActive, "the first launch must bring up a browser on the throwaway profile")
        val port = owner.port
        assertTrue(port > 0, "the first launch must report its DevTools port, got $port")

        val portFile = profileDir.resolve(DEVTOOLS_ACTIVE_PORT_FILE_NAME)
        assertTrue(Files.exists(portFile), "the running browser must have published $portFile")
        val publishedAt = Files.getLastModifiedTime(portFile)

        val borrowed = factory.launch(browserId, launcherOptions, launchOptions)
        browsers += borrowed

        assertNotSame(owner, borrowed, "the second launch must return its own Browser handle")
        assertEquals(
            port, borrowed.port,
            "the second launch must attach to the endpoint already serving the profile"
        )
        assertFalse(
            borrowed is RecoveredChromiumBrowser,
            "a borrowed browser must not own the process: closing it must not reap the owner's browser"
        )
        assertEquals(
            publishedAt, Files.getLastModifiedTime(portFile),
            "no second browser may be launched, which would republish $DEVTOOLS_ACTIVE_PORT_FILE_NAME"
        )

        // Closing the borrowed handle leaves the owner's browser running.
        borrowed.close()
        assertTrue(isPortOpen(port), "closing a borrowed browser must not stop the serving browser")
        assertTrue(owner.isActive, "the owner's browser must stay active after the borrowed handle is closed")

        // Closing the owner reaps the process.
        owner.close()
        assertTrue(
            awaitUntil(REAP_TIMEOUT_MILLIS) { !isPortOpen(port) },
            "closing the owner must reap the Chromium process serving port $port"
        )
    }

    private fun newFactory(): Pair<DefaultBrowserFactory, LauncherOptions> {
        System.setProperty(B4Constants.BROWSER_CHANNEL, "chrome")
        try {
            val conf = ImmutableConfig(loadDefaults = true)
            val settings = BrowserSettings(conf)
            return DefaultBrowserFactory(conf, settings) to LauncherOptions(settings)
        } finally {
            System.clearProperty(B4Constants.BROWSER_CHANNEL)
        }
    }

    private fun awaitUntil(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(100)
        }
        return condition()
    }

    private fun isPortOpen(port: Int): Boolean = try {
        Socket().use {
            it.connect(InetSocketAddress("127.0.0.1", port), 500)
            true
        }
    } catch (_: IOException) {
        false
    }

    private companion object {
        const val DEVTOOLS_ACTIVE_PORT_FILE_NAME = "DevToolsActivePort"

        /** Graceful launcher shutdown plus process exit under load. */
        const val REAP_TIMEOUT_MILLIS = 20_000L

        /** A cold start plus the wait for the per-profile lock; generous so load cannot flake it. */
        const val LAUNCH_TIMEOUT_SECONDS = 120L
    }
}
