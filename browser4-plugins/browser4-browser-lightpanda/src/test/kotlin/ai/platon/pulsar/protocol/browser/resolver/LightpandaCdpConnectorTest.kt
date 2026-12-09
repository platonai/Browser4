package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.chrome.PulsarBrowser
import ai.platon.pulsar.protocol.browser.attach.CdpBrowserConnectorRegistry
import ai.platon.pulsar.protocol.browser.lightpanda.LightpandaChromeService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * `attach --cdp <root ws>` uses [LightpandaCdpConnector]: the base transport cannot drive a
 * single-socket endpoint, so the connector must claim it and build its own ChromeService.
 */
class LightpandaCdpConnectorTest {

    private val connector = LightpandaCdpConnector()

    @Test
    @DisplayName("connector claims bare root sockets and leaves devtools paths alone")
    fun supportsOnlyRootSockets() {
        assertTrue(connector.supports("ws://127.0.0.1:9405/"))
        assertTrue(connector.supports("ws://127.0.0.1:9405"))
        assertTrue(connector.supports("wss://example.com"))

        // Chromium's browser/page sockets keep the default transport.
        assertFalse(connector.supports("ws://127.0.0.1:9222/devtools/browser/abc"))
        assertFalse(connector.supports("ws://127.0.0.1:9222/devtools/page/ABC"))
        assertFalse(connector.supports("http://127.0.0.1:9222"))
        assertFalse(connector.supports("not a url"))
    }

    @Test
    @DisplayName("connect builds a PulsarBrowser driven by the lightpanda ChromeService")
    fun connectBuildsLightpandaBrowser() {
        val pulsarBrowser = connector.connect(
            "ws://127.0.0.1:9405/",
            BrowserId.external("lightpanda-attach-test"),
            BrowserSettings(),
        )

        assertEquals(9405, pulsarBrowser.port)
        assertEquals("127.0.0.1", pulsarBrowser.host)
        assertTrue(
            pulsarBrowser.chrome is LightpandaChromeService,
            "Expected LightpandaChromeService, got ${pulsarBrowser.chrome::class.qualifiedName}",
        )
    }

    @Test
    @DisplayName("the ServiceLoader registry discovers the lightpanda connector")
    fun registryDiscoversConnector() {
        CdpBrowserConnectorRegistry.resetForTest()
        assertNotNull(
            CdpBrowserConnectorRegistry.find("ws://127.0.0.1:9405/"),
            "The lightpanda connector must be registered under META-INF/services",
        )
        assertNull(
            CdpBrowserConnectorRegistry.find("ws://127.0.0.1:9222/devtools/browser/abc"),
            "Chromium browser sockets must keep the default transport",
        )
    }
}
