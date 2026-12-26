package ai.platon.pulsar.protocol.browser.attach.single

import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.ChromeDevToolsService
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.invoke
import ai.platon.pulsar.chrome.util.ChromeIOException
import ai.platon.pulsar.chrome.util.ChromeServiceException
import ai.platon.pulsar.protocol.browser.CdpLivenessProbe
import java.net.URI
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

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

    private fun responseNode(id: Long, configure: (ObjectNode) -> Unit): String {
        val root = mapper.createObjectNode().apply {
            put("id", id)
            configure(putObject("result"))
        }
        return mapper.writeValueAsString(root)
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
    fun lostConnectionIsNotRebuilt() {        var connections = 0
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
    @DisplayName("probe tells a busy engine from a gone one: silence is UNRESPONSIVE, a closed socket is CLOSED")
    fun probeDistinguishesBusyFromGone() {
        // Browser4base #29：布尔 canConnect 把 2 s 超时和断线都报成 false。socket 状态在这里是已知的，
        // 因此超时只能是 UNRESPONSIVE（引擎忙），只有 socket 真没了才是 CLOSED（可以回收）。
        val silent = FakeCdpTransport { emptyList() }
        val service = service(silent)
        try {
            assertEquals(
                CdpLivenessProbe.Result.UNRESPONSIVE,
                service.probe(150),
                "a socket that never answers is slow, not dead",
            )

            silent.close()
            assertEquals(
                CdpLivenessProbe.Result.CLOSED,
                service.probe(150),
                "a closed socket is the only verdict that allows reaping the engine",
            )
        } finally {
            service.close()
        }

        val answering = service(FakeCdpTransport(::providerResponder))
        try {
            assertEquals(CdpLivenessProbe.Result.ALIVE, answering.probe(2_000))
        } finally {
            answering.close()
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

    @Test
    @DisplayName("a transient connect failure is retried with a fresh transport")
    fun transientConnectFailureIsRetried() {
        val backing = FakeCdpTransport(::providerResponder)
        var attempts = 0
        val service = SingleSocketChromeService(
            host = "provider.example.com",
            port = 443,
            browserWebSocketUrl = "wss://provider.example.com/browser-run?token=test",
            transportFactory = SingleSocketTransportFactory {
                attempts++
                if (attempts < 3) {
                    object : Transport by backing {
                        override fun connect(uri: URI) {
                            throw ChromeIOException("transient handshake failure", null, true)
                        }
                    }
                } else {
                    backing
                }
            },
        )
        try {
            assertEquals(1, service.listTabs().size, "the third connect attempt must be used")
            assertEquals(3, attempts, "two failed attempts must be retried on fresh transports")
        } finally {
            service.close()
        }
    }

    @Test
    @DisplayName("connect failures exhaust the retry budget and report the endpoint")
    fun connectFailureExhaustsAttemptsAndReportsEndpoint() {
        val backing = FakeCdpTransport(::providerResponder)
        var attempts = 0
        val url = "wss://provider.example.com/browser-run?token=test"
        val service = SingleSocketChromeService(
            host = "provider.example.com",
            port = 443,
            browserWebSocketUrl = url,
            transportFactory = SingleSocketTransportFactory {
                attempts++
                object : Transport by backing {
                    override fun connect(uri: URI) {
                        throw ChromeIOException("handshake still failing", null, true)
                    }
                }
            },
        )
        try {
            val failure = assertThrows(ChromeServiceException::class.java) { service.listTabs() }
            assertEquals(3, attempts, "three attempts must be made before failing")
            assertTrue(
                failure.message.orEmpty().contains(url),
                "the failure must name the endpoint: ${failure.message}",
            )
        } finally {
            service.close()
        }
    }

    @Test
    @DisplayName("a slow attach response on one tab does not block another tab's attach")
    fun slowAttachOnOneTabDoesNotBlockAnother() {
        val attachAStarted = CountDownLatch(1)
        lateinit var transport: FakeCdpTransport
        transport = FakeCdpTransport { message ->
            val node = runCatching { mapper.readTree(message) }.getOrNull() ?: return@FakeCdpTransport emptyList()
            val id = node.get("id")?.asLong() ?: return@FakeCdpTransport emptyList()
            when (node.get("method")?.asText()) {
                "Browser.getVersion" -> listOf(responseNode(id) { it.put("product", "Chrome/158.0") })
                "Target.getTargets" -> listOf(responseNode(id) { result ->
                    result.putArray("targetInfos").apply {
                        addObject().put("targetId", "T-A").put("type", "page").put("url", "about:blank")
                        addObject().put("targetId", "T-B").put("type", "page").put("url", "about:blank")
                    }
                })
                "Target.attachToTarget" -> {
                    val targetId = node.path("params").path("targetId").asText()
                    if (targetId == "T-A") {
                        attachAStarted.countDown()
                        Thread {
                            Thread.sleep(1_500)
                            transport.push(responseNode(id) { it.put("sessionId", "S-A") })
                        }.apply { isDaemon = true }.start()
                        emptyList()
                    } else {
                        listOf(responseNode(id) { it.put("sessionId", "S-B") })
                    }
                }
                else -> emptyList()
            }
        }
        val service = service(transport)
        try {
            val tabs = service.listTabs().associateBy { it.id }
            val aResult = AtomicReference<ChromeDevToolsService?>()
            val aFailure = AtomicReference<Throwable?>()
            val aThread = Thread {
                try {
                    aResult.set(service.createDevTools(tabs.getValue("T-A"), DevToolsConfig()))
                } catch (t: Throwable) {
                    aFailure.set(t)
                }
            }
            aThread.isDaemon = true
            aThread.start()
            assertTrue(attachAStarted.await(2, TimeUnit.SECONDS), "T-A attach must be in flight")

            val started = System.nanoTime()
            val b = service.createDevTools(tabs.getValue("T-B"), DevToolsConfig())
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertNotNull(b)
            assertTrue(elapsedMs < 800, "T-B attach waited behind T-A's slow attach: ${elapsedMs}ms")

            aThread.join(5_000)
            assertNull(aFailure.get(), "T-A attach failed: ${aFailure.get()}")
            assertNotNull(aResult.get())
        } finally {
            service.close()
        }
    }

    @Test
    @DisplayName("a slow detach response on one tab does not block closing another tab")
    fun slowDetachOnOneTabDoesNotBlockAnotherClose() {
        val detachAStarted = CountDownLatch(1)
        lateinit var transport: FakeCdpTransport
        transport = FakeCdpTransport { message ->
            val node = runCatching { mapper.readTree(message) }.getOrNull() ?: return@FakeCdpTransport emptyList()
            val id = node.get("id")?.asLong() ?: return@FakeCdpTransport emptyList()
            when (node.get("method")?.asText()) {
                "Browser.getVersion" -> listOf(responseNode(id) { it.put("product", "Chrome/158.0") })
                "Target.getTargets" -> listOf(responseNode(id) { result ->
                    result.putArray("targetInfos").apply {
                        addObject().put("targetId", "T-A").put("type", "page").put("url", "about:blank")
                        addObject().put("targetId", "T-B").put("type", "page").put("url", "about:blank")
                    }
                })
                "Target.attachToTarget" -> {
                    val targetId = node.path("params").path("targetId").asText()
                    val sessionId = if (targetId == "T-A") "S-A" else "S-B"
                    listOf(responseNode(id) { it.put("sessionId", sessionId) })
                }
                "Target.detachFromTarget" -> {
                    val sessionId = node.path("params").path("sessionId").asText()
                    if (sessionId == "S-A") {
                        detachAStarted.countDown()
                        Thread {
                            Thread.sleep(1_500)
                            transport.push(responseNode(id) { })
                        }.apply { isDaemon = true }.start()
                        emptyList()
                    } else {
                        listOf(responseNode(id) { })
                    }
                }
                else -> listOf(responseNode(id) { })
            }
        }
        val service = service(transport)
        try {
            val tabs = service.listTabs().associateBy { it.id }
            val aFailure = AtomicReference<Throwable?>()
            service.createDevTools(tabs.getValue("T-A"), DevToolsConfig())
            service.createDevTools(tabs.getValue("T-B"), DevToolsConfig())
            val aThread = Thread {
                try {
                    service.closeTab(tabs.getValue("T-A"))
                } catch (t: Throwable) {
                    aFailure.set(t)
                }
            }
            aThread.isDaemon = true
            aThread.start()
            assertTrue(detachAStarted.await(2, TimeUnit.SECONDS), "T-A detach must be in flight")

            val started = System.nanoTime()
            service.closeTab(tabs.getValue("T-B"))
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue(elapsedMs < 800, "closing T-B waited behind T-A's slow detach: ${elapsedMs}ms")

            aThread.join(5_000)
            assertNull(aFailure.get(), "T-A close failed: ${aFailure.get()}")
            assertTrue(
                transport.sent.any { methodOf(it) == "Target.closeTarget" && paramsOf(it)?.path("targetId")?.asText() == "T-A" },
                "T-A's target must still be closed after its slow detach",
            )
        } finally {
            service.close()
        }
    }

    @Test
    @DisplayName("a control command from a Default worker completes while sibling workers block on the browser-manager monitor")
    fun controlCommandCompletesWhileSiblingWorkersBlockOnBrowserManagerMonitor() {
        val transport = FakeCdpTransport(::providerResponder)
        val service = service(transport)
        val monitor = Any()
        val release = CountDownLatch(1)
        val holderInside = CountDownLatch(1)
        val go = CountDownLatch(1)
        val done = CountDownLatch(1)
        val siblingsStarted = AtomicInteger()
        val siblingsWanted = maxOf(1, Runtime.getRuntime().availableProcessors() - 1)
        val result = AtomicReference<Any?>()
        val failure = AtomicReference<Throwable?>()
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            // A swarm creates its first moli context on a Default worker that holds the
            // browser-manager monitor; every sibling worker piles up on that monitor.
            scope.launch {
                synchronized(monitor) {
                    holderInside.countDown()
                    go.await(5, TimeUnit.SECONDS)
                    try {
                        result.set(service.listTabs())
                    } catch (t: Throwable) {
                        failure.set(t)
                    } finally {
                        done.countDown()
                    }
                }
            }
            assertTrue(holderInside.await(5, TimeUnit.SECONDS), "holder must acquire the monitor first")
            val siblings = (1..siblingsWanted).map {
                scope.launch {
                    siblingsStarted.incrementAndGet()
                    synchronized(monitor) {
                        release.await(10, TimeUnit.SECONDS)
                    }
                }
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (siblingsStarted.get() < siblingsWanted && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }
            assertEquals(siblingsWanted, siblingsStarted.get(), "all sibling Default workers must be dispatched")
            go.countDown()
            assertTrue(
                done.await(5, TimeUnit.SECONDS),
                "control command hung while sibling Default workers were blocked on the browser-manager monitor",
            )
            assertNull(failure.get(), "command failed: ${failure.get()}")
            assertEquals(1, (result.get() as? Array<*>)?.size, "listTabs must return the page target")
            release.countDown()
            runBlocking { siblings.forEach { it.join() } }
        } finally {
            release.countDown()
            go.countDown()
            scope.cancel()
            service.close()
        }
    }
}