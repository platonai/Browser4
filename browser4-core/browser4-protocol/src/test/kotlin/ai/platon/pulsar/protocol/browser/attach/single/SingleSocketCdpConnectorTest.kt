package ai.platon.pulsar.protocol.browser.attach.single

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.Transport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.net.URI
import java.util.function.Consumer

/**
 * The connector must claim only provider routes that **prove** they drive Chromium, so Chrome's
 * canonical routes and lightpanda's root socket keep their existing transports.
 */
class SingleSocketCdpConnectorTest {

    private fun connector(claims: Boolean) = SingleSocketCdpConnector { claims }

    @Test
    @DisplayName("supports provider routes and leaves Chrome's canonical routes alone")
    fun supportsProviderRoutesOnly() {
        val connector = connector(true)

        assertTrue(connector.supports("wss://provider.example.com/browser-run?token=abc"))
        assertTrue(connector.supports("ws://127.0.0.1:9405/cdp"))
        assertTrue(
            connector.supports("wss://provider.example.com/browser-run/devtools/browser?browser=kitesurf"),
            "a provider prefix in front of a /devtools/browser segment is still a provider route",
        )
        assertTrue(
            connector.supports("wss://provider.example.com/devtools/browser-run"),
            "only the canonical /devtools/browser/<uuid> route is excluded, not a lookalike",
        )

        // Chrome's browser and page routes, and lightpanda's root socket, keep their transports.
        assertFalse(connector.supports("ws://127.0.0.1:9222/devtools/browser/abc"))
        assertFalse(connector.supports("ws://127.0.0.1:9222/devtools/page/ABC"))
        assertFalse(connector.supports("ws://127.0.0.1:9405/"))
        assertFalse(connector.supports("ws://127.0.0.1:9405"))
        assertFalse(connector.supports("http://127.0.0.1:9222"))
        assertFalse(connector.supports("not a url"))
    }

    @Test
    @DisplayName("a Chromium product is recognized even behind a provider prefix")
    fun chromiumProductMatchingIsBroad() {
        assertTrue(isChromiumProduct("Chrome/158.0.8127.88"))
        assertTrue(isChromiumProduct("HeadlessChrome/158.0.8127.88"))
        assertTrue(isChromiumProduct("Chromium/158.0.8127.88"))
        assertTrue(isChromiumProduct("Edg/158.0.8127.88"))
        assertFalse(isChromiumProduct("Lightpanda/1.0"))
        assertFalse(isChromiumProduct(""))
    }

    @Test
    @DisplayName("a positive verdict is reused within one attach instead of re-probing the ticket")
    fun positiveVerdictIsCached() {
        var probes = 0
        val connector = SingleSocketCdpConnector {
            probes++
            true
        }

        assertTrue(connector.verify("wss://provider.example.com/browser-run?token=t"))
        assertTrue(connector.verify("wss://provider.example.com/browser-run?token=t"))
        assertEquals(1, probes, "the second verify of the same endpoint must reuse the verdict")
    }

    @Test
    @DisplayName("verify is the identity gate that stops a non-Chromium route being taken over")
    fun verifyDelegatesToTheProbe() {
        assertTrue(connector(true).verify("wss://provider.example.com/browser-run"))
        assertFalse(connector(false).verify("wss://provider.example.com/browser-run"))
    }

    @Test
    @DisplayName("an endpoint that does not answer Browser.getVersion is not claimed")
    fun deadEndpointIsNotClaimed() {
        // Nothing listens on this port: the probe must fail fast and return false, not hang.
        assertFalse(claimsChromiumBrowserSocket("ws://127.0.0.1:1/browser-run", timeoutMillis = 500))
    }

    @Test
    @DisplayName("connect builds a PulsarBrowser driven by the single-socket ChromeService")
    fun connectBuildsSingleSocketBrowser() {
        val browser = connector(true).connect(
            "wss://provider.example.com:9443/browser-run?token=abc",
            BrowserId.external("single-socket-attach-test"),
            BrowserSettings(),
        )

        assertEquals(9443, browser.port)
        assertEquals("provider.example.com", browser.host)
        assertTrue(
            browser.chrome is SingleSocketChromeService,
            "Expected SingleSocketChromeService, got ${browser.chrome::class.qualifiedName}",
        )
    }

    @Test
    @DisplayName("a wss URL without a port defaults to 443")
    fun missingPortUsesTheTlsDefault() {
        val browser = connector(true).connect(
            "wss://provider.example.com/browser-run",
            BrowserId.external("single-socket-attach-test"),
            BrowserSettings(),
        )
        assertEquals(443, browser.port)
    }

    @Test
    @DisplayName("the devtools bridge builds a session over caller-supplied transports")
    fun bridgeBuildsDevTools() {
        val devTools = SingleSocketDevToolsBridge.newChromeDevTools(
            StubTransport(), StubTransport(), DevToolsConfig(),
        )
        assertNotNull(devTools, "the base devtools session must accept the two channels")
        devTools.close()
    }

    /** The devtools session must not require a live socket to be constructed. */
    private class StubTransport : Transport {
        override val isOpen: Boolean get() = true

        override fun connect(uri: URI) = Unit

        override suspend fun send(message: String) = Unit

        override fun addMessageHandler(consumer: Consumer<String>) = Unit

        override fun close() = Unit
    }
}