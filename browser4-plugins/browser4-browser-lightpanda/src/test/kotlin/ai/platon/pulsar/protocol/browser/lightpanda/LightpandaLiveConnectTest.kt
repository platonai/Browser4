package ai.platon.pulsar.protocol.browser.lightpanda

import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.invoke
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.net.URI

/**
 * Opt-in end-to-end check against a real lightpanda server.
 *
 * Run with:
 * ```
 * lightpanda serve --host 0.0.0.0 --port 9405 &
 * ./mvnw test -pl browser4-plugins/browser4-browser-lightpanda \
 *     -Dtest=LightpandaLiveConnectTest -Dlightpanda.cdp.url=ws://127.0.0.1:9405/
 * ```
 *
 * Without `-Dlightpanda.cdp.url` the test is skipped: lightpanda has no Windows build, so CI
 * cannot provide a server.
 */
class LightpandaLiveConnectTest {

    @Test
    @DisplayName("drives lightpanda over its root CDP socket (session transport, no page socket)")
    fun navigatesOverRootSocket() {
        val url = System.getProperty("lightpanda.cdp.url")
        assumeTrue(!url.isNullOrBlank(), "Set -Dlightpanda.cdp.url to run the lightpanda live test")

        val uri = URI.create(url)
        val service = LightpandaChromeService(uri.host, uri.port, url)
        try {
            val tab = service.createTab("about:blank")
            assertNotNull(tab.id, "Target.createTarget must return a target id")

            val devTools = service.createDevTools(tab, DevToolsConfig())

            val title = runBlocking {
                // Page.navigate returns an object, Runtime.evaluate returns {result: {value: ...}}
                devTools.invoke<Map<String, Any?>>(
                    "Page.navigate", mapOf("url" to "https://example.com"),
                )
                val evaluation = devTools.invoke<Map<String, Any?>>(
                    "Runtime.evaluate",
                    mapOf("expression" to "document.title", "returnByValue" to true),
                )
                (evaluation?.get("result") as? Map<*, *>)?.get("value") as? String
            }
            assertEquals("Example Domain", title)
        } finally {
            service.close()
        }
    }
}
