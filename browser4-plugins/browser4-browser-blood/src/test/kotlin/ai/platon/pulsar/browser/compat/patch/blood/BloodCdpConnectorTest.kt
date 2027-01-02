package ai.platon.pulsar.browser.compat.patch.blood

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.protocol.browser.attach.CdpBrowserConnectorRegistry
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress

/**
 * `attach --cdp <ws>` reaches Blood through [BloodCdpConnector] so the DevTools session is
 * wrapped in [BloodChromeService] and answers `Security.enable` locally.
 *
 * Claiming is gated on identity: Chrome also publishes `/devtools/browser/<uuid>` URLs and
 * must keep the default transport.
 */
@Tag("Unit")
@Tag("Fast")
class BloodCdpConnectorTest {

    private fun connectorClaiming(isBlood: Boolean) = BloodCdpConnector { isBlood }

    private val blood = connectorClaiming(true)
    private val chromium = connectorClaiming(false)

    @Test
    @DisplayName("connector claims only unauthenticated ws browser-level sockets")
    fun supportsOnlyBloodSocketShapes() {
        assertTrue(blood.supports("ws://127.0.0.1:9222/devtools/browser/abc"))
        assertTrue(blood.supports("ws://127.0.0.1:9222/devtools/browser/abc?foo=bar"))

        assertFalse(blood.supports("wss://example.com/devtools/browser/abc"))
        assertFalse(blood.supports("ws://user:pass@127.0.0.1:9222/devtools/browser/abc"))
        assertFalse(blood.supports("ws://127.0.0.1:9222/devtools/browser/abc?token=secret"))
        assertFalse(blood.supports("ws://127.0.0.1:9222/devtools/browser/abc?foo=1&token=secret"))
        assertFalse(blood.supports("ws://127.0.0.1:9222/"))
        assertFalse(blood.supports("ws://127.0.0.1:9222"))
        assertFalse(blood.supports("ws://127.0.0.1:9222/devtools/page/ABC"))
        assertFalse(blood.supports("http://127.0.0.1:9222/json/version"))
        assertFalse(blood.supports("not a url"))
    }

    @Test
    @DisplayName("connector refuses a browser socket that is not Blood")
    fun refusesNonBloodEndpoint() {
        assertFalse(
            chromium.verify("ws://127.0.0.1:9222/devtools/browser/abc"),
            "A Chromium endpoint must keep the default transport, never be driven by this patch",
        )
        assertTrue(blood.verify("ws://127.0.0.1:9222/devtools/browser/abc"))
    }

    @Test
    @DisplayName("the identity probe requires the Blood /json/version marker and a supported WebSocket")
    fun identityProbeRequiresBloodHttpMarker() {
        assertFalse(claimsBloodEndpoint("ws://127.0.0.1:1/devtools/browser/abc", timeoutMillis = 500))

        withVersionServer("127.0.0.1", body = { port -> bloodVersionJson(port) }) { port ->
            val ws = "ws://127.0.0.1:$port/devtools/browser/abc"
            assertTrue(claimsBloodEndpoint(ws))
        }
    }

    @Test
    @DisplayName("probe rejects token-protected, wss-advertised and missing endpoints")
    fun probeRejectsUnsupportedBloodServers() {
        withVersionServer("127.0.0.1", status = 401, body = { port -> bloodVersionJson(port) }) { port ->
            assertNull(probeBloodVersion("127.0.0.1", port, timeoutMillis = 1_000))
            assertFalse(claimsBloodEndpoint("ws://127.0.0.1:$port/devtools/browser/abc", timeoutMillis = 1_000))
        }
        withVersionServer("127.0.0.1", body = { port -> bloodVersionJson(port, scheme = "wss") }) { port ->
            assertNull(resolveBloodBrowserWebSocketUrl("127.0.0.1", port))
            assertFalse(claimsBloodEndpoint("ws://127.0.0.1:$port/devtools/browser/abc"))
        }
        withVersionServer("127.0.0.1", body = { port -> bloodVersionJson(port, query = "?token=secret") }) { port ->
            assertNull(resolveBloodBrowserWebSocketUrl("127.0.0.1", port))
            assertFalse(claimsBloodEndpoint("ws://127.0.0.1:$port/devtools/browser/abc"))
        }
        withVersionServer("127.0.0.1", body = { port -> bloodVersionJson(port).replace("blood-browser", "NotBlood") }) { port ->
            assertNull(resolveBloodBrowserWebSocketUrl("127.0.0.1", port))
        }
    }

    @Test
    @DisplayName("connect builds a PulsarBrowser driven by BloodChromeService")
    fun connectBuildsBloodBrowser() {
        val pulsarBrowser = blood.connect(
            "ws://127.0.0.1:9405/devtools/browser/abc",
            BrowserId.external("blood-attach-test"),
            BrowserSettings(),
        )

        assertEquals(9405, pulsarBrowser.port)
        assertEquals("127.0.0.1", pulsarBrowser.host)
        assertTrue(
            pulsarBrowser.chrome is BloodChromeService,
            "Expected BloodChromeService, got ${pulsarBrowser.chrome::class.qualifiedName}",
        )
    }

    @Test
    @DisplayName("the registry discovers the Blood connector and claims no dead or disallowed endpoint")
    fun registryDiscoversConnectorAndClaimsOnlyLiveBlood() {
        CdpBrowserConnectorRegistry.resetForTest()

        assertTrue(
            CdpBrowserConnectorRegistry.all().any { it.id == "blood" && it is BloodCdpConnector },
            "Blood connector must be discovered via ServiceLoader",
        )
        assertNull(
            CdpBrowserConnectorRegistry.find("ws://127.0.0.1:1/devtools/browser/abc"),
            "A dead endpoint must not be claimed",
        )
        assertNull(
            CdpBrowserConnectorRegistry.find("ws://127.0.0.1:1/"),
            "A root socket must not be claimed",
        )
        assertNull(
            CdpBrowserConnectorRegistry.find("ws://127.0.0.1:1/devtools/browser/abc?token=secret"),
            "A token URL must not be claimed",
        )
    }
}

internal fun bloodVersionJson(
    port: Int,
    host: String = "127.0.0.1",
    scheme: String = "ws",
    path: String = "/devtools/browser/test",
    query: String = "",
): String = """{"Browser":"Chrome/151.0.0.0","User-Agent":"Mozilla/5.0 blood-browser/0.1","webSocketDebuggerUrl":"$scheme://$host:$port$path$query"}"""

internal fun <T> withVersionServer(
    bindHost: String = "127.0.0.1",
    status: Int = 200,
    body: (Int) -> String,
    block: (Int) -> T,
): T {
    val server = HttpServer.create(InetSocketAddress(bindHost, 0), 0)
    val port = server.address.port
    server.createContext("/json/version") { exchange ->
        val bytes = body(port).toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
    server.executor = null
    server.start()
    try {
        return block(port)
    } finally {
        server.stop(0)
    }
}
