package ai.platon.pulsar.protocol.browser.attach.single

import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.invoke
import ai.platon.pulsar.chrome.util.ChromeIOException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * The single-socket service must keep discovery, attach and page commands on **one** socket:
 * the reported provider exposes no `/devtools/page/<id>` route, so a second socket can only
 * time out.
 */
class SingleSocketChromeServiceTest {

    private val mapper = ObjectMapper()

    /** A provider-only CDP endpoint: a browser socket with one page target and no page routes. */
    private fun providerResponder(message: String): List<String> {
        val node = runCatching { mapper.readTree(message) }.getOrNull() ?: return emptyList()
        val id = node.get("id")?.asLong() ?: return emptyList()
        val method = node.get("method")?.asText() ?: return emptyList()
        val result: ObjectNode = when (method) {
            "Browser.getVersion" -> mapper.createObjectNode().apply {
                put("product", "Chrome/158.0.8127.88")
                put("protocolVersion", "1.3")
                put("userAgent", "Mozilla/5.0 Chrome/158.0.8127.88")
                put("jsVersion", "15.8")
            }
            "Target.getTargets" -> mapper.createObjectNode().apply {
                putArray("targetInfos").apply {
                    addObject().apply {
                        put("targetId", "T-1")
                        put("type", "page")
                        put("title", "Owned QA fixture")
                        put("url", "data:text/html,<title>Owned QA fixture</title>")
                    }
                    addObject().apply {
                        put("targetId", "SW-1")
                        put("type", "service_worker")
                        put("url", "https://example.com/sw.js")
                    }
                }
            }
            "Target.attachToTarget" -> mapper.createObjectNode().apply { put("sessionId", "S-1") }
            else -> mapper.createObjectNode()
        }
        val response = mapper.createObjectNode().apply {
            put("id", id)
            set<JsonNode>("result", result)
        }
        return listOf(mapper.writeValueAsString(response))
    }

    private fun service(transport: FakeCdpTransport) = SingleSocketChromeService(
        host = "provider.example.com",
        port = 443,
        browserWebSocketUrl = "wss://provider.example.com/browser-run?token=test",
        transportFactory = SingleSocketTransportFactory { transport },
    )

    @Test
    @DisplayName("listTabs returns page targets from the shared socket and synthesizes no page socket")
    fun listTabsUsesTargetGetTargets() {
        val transport = FakeCdpTransport(::providerResponder)
        val service = service(transport)
        try {
            val tabs = service.listTabs()
            assertEquals(1, tabs.size, "only the page target is a tab")
            assertEquals("T-1", tabs[0].id)
            assertEquals("Owned QA fixture", tabs[0].title)
            assertNull(
                tabs[0].webSocketDebuggerUrl,
                "there is no per-page socket; a synthesized URL would send callers back to the broken route",
            )
        } finally {
            service.close()
        }
    }

    @Test
    @DisplayName("a page command goes over the same socket with the flattened sessionId")
    fun pageCommandsStayOnTheSingleSocket() {
        var connections = 0
        val transport = FakeCdpTransport(::providerResponder)
        val service = SingleSocketChromeService(
            host = "provider.example.com",
            port = 443,
            browserWebSocketUrl = "wss://provider.example.com/browser-run?token=test",
            transportFactory = SingleSocketTransportFactory {
                connections++
                transport
            },
        )
        try {
            val tab = service.listTabs().single()
            val devTools = service.createDevTools(tab, DevToolsConfig())
            assertNotNull(devTools)

            runBlocking {
                devTools.invoke<Map<String, Any?>>("Page.enable", emptyMap())
            }

            assertEquals(1, connections, "one connection must carry discovery, attach and page commands")

            val attach = transport.sent.first { methodOf(it) == "Target.attachToTarget" }
            assertTrue(attach.contains("\"flatten\":true"), attach)

            val pageEnable = transport.sent.first { methodOf(it) == "Page.enable" }
            assertEquals("S-1", sessionIdOf(pageEnable), "a page command must name its flattened session")
            assertFalse(
                transport.sent.any { it.contains("/devtools/page") },
                "no page socket may be opened or named",
            )
        } finally {
            service.close()
        }
    }

    @Test
    @DisplayName("closeTab detaches the flattened session before closing the target")
    fun closeTabDetachesFirst() {
        val transport = FakeCdpTransport(::providerResponder)
        val service = service(transport)
        try {
            val tab = service.listTabs().single()
            service.createDevTools(tab, DevToolsConfig())
            service.closeTab(tab)

            val detachIndex = transport.sent.indexOfFirst { methodOf(it) == "Target.detachFromTarget" }
            val closeIndex = transport.sent.indexOfFirst { methodOf(it) == "Target.closeTarget" }
            assertTrue(detachIndex >= 0, "the flattened session must be detached: ${transport.sent}")
            assertTrue(closeIndex > detachIndex, "detach must happen before the target is closed")
            assertEquals(
                "S-1",
                paramsOf(transport.sent[detachIndex])?.get("sessionId")?.asText(),
                "the detached session must be the one this service attached",
            )
        } finally {
            service.close()
        }
    }

    @Test
    @DisplayName("version comes from Browser.getVersion over the socket")
    fun versionIsReadOverTheSocket() {
        val service = service(FakeCdpTransport(::providerResponder))
        try {
            assertEquals("Chrome/158.0.8127.88", service.version.browser)
            assertTrue(service.canConnect())
        } finally {
            service.close()
        }
    }

    @Test
    @DisplayName("a lost connection fails loudly instead of being silently rebuilt under the drivers")
    fun lostConnectionIsNotRebuilt() {
        var connections = 0
        val transport = FakeCdpTransport(::providerResponder)
        val service = SingleSocketChromeService(
            host = "provider.example.com",
            port = 443,
            browserWebSocketUrl = "wss://provider.example.com/browser-run?token=test",
            transportFactory = SingleSocketTransportFactory {
                connections++
                transport
            },
        )
        try {
            service.listTabs()
            assertTrue(service.canConnect())

            // The provider drops the socket: a new connection would not carry the flattened
            // sessions of the old one, so the service must report the loss instead.
            transport.close()
            assertFalse(service.canConnect(), "a dead socket must not be reported as healthy")
            val failure = assertThrows(ChromeIOException::class.java) { service.listTabs() }
            assertTrue(
                failure.message.orEmpty().contains("re-run attach"),
                "the error must tell the operator to re-attach: ${failure.message}",
            )
            assertEquals(1, connections, "the lost connection must not be replaced silently")
        } finally {
            service.close()
        }
    }

    @Test
    @DisplayName("createDevTools reuses the client of an open tab")
    fun createDevToolsIsIdempotent() {
        val service = service(FakeCdpTransport(::providerResponder))
        try {
            val tab = service.listTabs().single()
            val first = service.createDevTools(tab, DevToolsConfig())
            val second = service.createDevTools(tab, DevToolsConfig())
            assertTrue(first === second, "one tab must have exactly one devtools client")
        } finally {
            service.close()
        }
    }
}