package ai.platon.pulsar.protocol.browser.attach.single

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.Browser4WebDriver
import ai.platon.pulsar.chrome.PulsarWebDriver
import ai.platon.pulsar.chrome.invoke
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.URI

/**
 * Opt-in end-to-end check of the single-socket transport against a real browser-level socket.
 *
 * Chrome always serves page sockets, so this cannot reproduce a provider that serves only the
 * browser socket; what it proves is that discovery, flattened attach and page commands all work
 * over one socket on a real engine.
 *
 * ```
 * ./mvnw -pl browser4-core/browser4-protocol -Dtest=SingleSocketLiveChromeTest \
 *     -Dsurefire.excludedGroups= \
 *     -Dbrowser4.cdp.single.ws=ws://127.0.0.1:9222/devtools/browser/<uuid> test
 * ```
 *
 * `-Dsurefire.excludedGroups=` is needed because the class carries `ManualOnly`, which every
 * build profile excludes by default.
 */
@Tag("ManualOnly")
@Tag("RequiresBrowser")
class SingleSocketLiveChromeTest {

    @Test
    @DisplayName("evaluates a page command over one browser-level WebSocket")
    fun evaluatesOverASingleSocket() {
        val url = System.getProperty("browser4.cdp.single.ws")
        assumeTrue(!url.isNullOrBlank(), "Set -Dbrowser4.cdp.single.ws to run the single-socket live test")

        assertTrue(
            claimsChromiumBrowserSocket(url),
            "The endpoint did not identify itself as a Chromium browser over its WebSocket: $url",
        )

        val uri = URI.create(url)
        val port = when {
            uri.port > 0 -> uri.port
            uri.scheme == "wss" -> 443
            else -> 80
        }
        val service = SingleSocketChromeService(uri.host, port, url)
        try {
            val tab = service.listTabs().firstOrNull()
            assumeTrue(tab != null, "The attached browser must expose at least one page target")

            val devTools = service.createDevTools(tab!!, DevToolsConfig())
            val evaluation = runBlocking {
                devTools.invoke<Map<String, Any?>>(
                    "Runtime.evaluate",
                    mapOf("expression" to "1+1", "returnByValue" to true),
                )
            }
            assertNotNull(evaluation, "Runtime.evaluate must answer over the flattened session")
            val value = (evaluation?.get("result") as? Map<*, *>)?.get("value")
            assertEquals(2, (value as? Number)?.toInt(), "got: $evaluation")

            // The attach path used by PulsarSessionManager: connector → PulsarBrowser → driver for an
            // existing tab, all over one browser-level socket.
            val browser = SingleSocketCdpConnector().connect(
                url, BrowserId.external("single-socket-live"), BrowserSettings(),
            )
            var rawDriver: PulsarWebDriver? = null
            try {
                val attachTab = browser.chrome.listTabs().first()
                val raw = browser.newDriverForTab(attachTab)
                rawDriver = raw
                val driver = Browser4WebDriver.from(raw)
                val driverValue = runBlocking { driver.evaluate("40+2") }
                assertEquals(42, (driverValue as? Number)?.toInt(), "got: $driverValue")
            } finally {
                runCatching { rawDriver?.close() }
                browser.close()
            }
        } finally {
            service.close()
        }
    }
}