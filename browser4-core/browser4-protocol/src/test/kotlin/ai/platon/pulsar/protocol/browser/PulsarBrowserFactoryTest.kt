package ai.platon.pulsar.protocol.browser

import ai.platon.pulsar.chrome.manage.PulsarBrowserFactory
import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.common.AppPaths
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Tag("RequiresBrowser")
class PulsarBrowserFactoryTest {

    private lateinit var browserFactory: PulsarBrowserFactory
    private val browsers = mutableListOf<Browser>()
    private lateinit var savedSystemProperties: Map<String, String?>

    @BeforeEach
    fun setUp() {
        // Creating browser ids/profiles through the base factory writes JVM-wide system
        // properties (browser.profile.mode, browser.spa.mode, browser.context.number, ...).
        // Snapshot them so the launch tests do not leak their shape into later tests in this
        // shared surefire fork.
        savedSystemProperties = browserSystemProperties().associateWith { System.getProperty(it) }
        browserFactory = PulsarBrowserFactory()
    }

    @AfterEach
    fun tearDown() {
        browsers.forEach { it.close() }
        val current = browserSystemProperties()
        current.forEach { key ->
            if (key !in savedSystemProperties) System.clearProperty(key)
        }
        savedSystemProperties.forEach { (key, value) ->
            if (value == null) System.clearProperty(key) else System.setProperty(key, value)
        }
    }

    private fun browserSystemProperties(): Set<String> = System.getProperties().stringPropertyNames().filter { key ->
        key.startsWith("browser.") || key.startsWith("privacy.") || key.startsWith("fetch.") ||
            key.startsWith("max.sequential.")
    }.toSet()

    @Test
    fun testConnect() {

    }

    @Disabled("Chrome DevTools remote debugging requires a non-default data directory.")
    @Test
    fun testLaunchSystemDefaultBrowser() {
        val browser = browserFactory.launchSystemDefaultBrowser()
        browsers.add(browser)
        assertEquals(BrowserId.createSystemDefault(), browser.id)
        assertEquals(BrowserId.createSystemDefault().contextDir, browser.id.contextDir)
    }

    @Test
    fun testLaunchDefaultBrowser() {
        val browser = browserFactory.launchDefaultBrowser()
        browsers.add(browser)
        assertEquals(BrowserId.createDefault(), browser.id)
        assertEquals(BrowserId.createDefault().contextDir, browser.id.contextDir)
    }

    @Test
    fun testLaunchPrototypeBrowser() {
        val browser = browserFactory.launchPrototypeBrowser()
        browsers.add(browser)
        assertEquals(BrowserId.createPrototype(), browser.id)
        assertEquals(BrowserId.createPrototype().contextDir, browser.id.contextDir)
    }

    @Test
    @Tag("Slow")
    fun testLaunchNextSequentialBrowser() {
        val browser1 = browserFactory.launchNextSequentialBrowser()
        browsers.add(browser1)

        val browser2 = browserFactory.launchNextSequentialBrowser()
        browsers.add(browser2)

        assertTrue { browser1.id.contextDir.toString().replace("\\", "/").contains("context/groups/default") }
        assertTrue(
            "Context dir should be start with AppPaths.CONTEXT_GROUP_BASE_DIR\n" +
                    "${browser1.id.contextDir}\n${AppPaths.CONTEXT_GROUP_BASE_DIR}"
        )
        {
            browser1.id.contextDir.startsWith(AppPaths.CONTEXT_GROUP_BASE_DIR)
        }
        assertTrue(
            "Context dir should be start with AppPaths.getContextGroupDir(\"default\")\n" +
                    "${browser1.id.contextDir}\n" +
                    "${AppPaths.getContextGroupDir("default")}"
        )
        {
            browser1.id.contextDir.startsWith(AppPaths.getContextGroupDir("default"))
        }
    }

    @Test
    fun testLaunchRandomTempBrowser() {
        val browser = browserFactory.launchRandomTempBrowser()
        browsers.add(browser)

        assertTrue { browser.id.contextDir.toString().replace("\\", "/").contains("context/tmp/groups/rand") }
        assertTrue("Context dir should be start with AppPaths.CONTEXT_TMP_DIR\n${browser.id.contextDir}\n${AppPaths.CONTEXT_TMP_DIR}") {
            browser.id.contextDir.startsWith(AppPaths.CONTEXT_TMP_DIR)
        }
        assertTrue(
            "Context dir should be start with AppPaths.getTmpContextGroupDir(\"rand\")\n" +
                    "${browser.id.contextDir}\n" +
                    "${AppPaths.getTmpContextGroupDir("rand")}"
        ) {
            browser.id.contextDir.startsWith(AppPaths.getTmpContextGroupDir("rand"))
        }
    }
}
