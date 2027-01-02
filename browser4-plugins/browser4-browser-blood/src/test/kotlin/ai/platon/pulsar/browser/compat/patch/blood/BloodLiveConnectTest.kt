package ai.platon.pulsar.browser.compat.patch.blood

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.util.CDPReturnError
import ai.platon.pulsar.protocol.browser.attach.CdpBrowserConnectorRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * Opt-in end-to-end check against a real Blood server.
 *
 * Start Blood and read its browser-level WebSocket URL from `/json/version`:
 * ```
 * blood-browser serve --cdp --port 9222 &
 * ./mvnw test -pl browser4-plugins/browser4-browser-blood \
 *     -Dtest=BloodLiveConnectTest -Dsurefire.excludedGroups= \
 *     -Dblood.cdp.url=ws://127.0.0.1:9222/devtools/browser/<uuid>
 * ```
 *
 * Without `-Dblood.cdp.url` the test is skipped.
 */
@Tag("Integration")
@Tag("Fast")
@Tag("RequiresBrowser")
class BloodLiveConnectTest {

    @Test
    @DisplayName("the connector registry claims a live Blood browser-level WebSocket")
    fun registryClaimsLiveBlood() {
        val url = System.getProperty("blood.cdp.url")
        assumeTrue(!url.isNullOrBlank(), "Set -Dblood.cdp.url to run the Blood live test")

        CdpBrowserConnectorRegistry.resetForTest()
        val connector = CdpBrowserConnectorRegistry.find(url)
        assertEquals("blood", connector?.id, "A live Blood endpoint must be claimed by the Blood connector: $url")
    }

    @Test
    @DisplayName("Blood answers Security.enable locally and passes another -32601 error through")
    fun answersSecurityEnableLocallyAndPassesOtherProtocolErrors() {
        val url = System.getProperty("blood.cdp.url")
        assumeTrue(!url.isNullOrBlank(), "Set -Dblood.cdp.url to run the Blood live test")

        val browser = BloodCdpConnector().connect(
            url,
            BrowserId.external("blood-live-test"),
            BrowserSettings(),
        )
        try {
            val service = browser.chrome as BloodChromeService
            val tab = service.createTab("about:blank")
            assertNotNull(tab.id, "Target.createTarget must return a target id")
            val devTools = service.createDevTools(tab, DevToolsConfig())
            try {
                runBlocking {
                    devTools.execute("Security.enable", null, Map::class)
                }

                val error = assertThrows(CDPReturnError::class.java) {
                    runBlocking {
                        devTools.execute("Security.enableExtra", null, Map::class)
                    }
                }
                assertEquals(-32601L, error.errorCode, "Unknown CDP methods must keep Blood's -32601 error")

                val pageUrl = "data:text/html,<title>Blood Live</title><h1 id='ok'>ok</h1>"
                val title = runBlocking {
                    devTools.execute(
                        "Page.navigate",
                        mapOf("url" to pageUrl),
                        Map::class,
                    )
                    var observed: String? = null
                    for (attempt in 0 until 50) {
                        val evaluation = devTools.execute(
                            "Runtime.evaluate",
                            mapOf("expression" to "document.title", "returnByValue" to true),
                            Map::class,
                        )
                        @Suppress("UNCHECKED_CAST")
                        val evaluationMap = evaluation as? Map<String, Any?>
                        observed = (evaluationMap?.get("result") as? Map<*, *>)?.get("value") as? String
                        if (observed == "Blood Live") break
                        delay(100)
                    }
                    observed
                }
                assertEquals("Blood Live", title)
            } finally {
                runCatching { devTools.close() }
                runCatching { service.closeTab(tab) }
            }
        } finally {
            runCatching { browser.close() }
        }
    }
}
