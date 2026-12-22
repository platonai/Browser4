package ai.platon.pulsar.browser.compat.patch.moli

import ai.platon.pulsar.chrome.Transport
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * Drives [MoliRuntimeInjectionTransport] over a scripted transport.
 *
 * The product path no longer produces the defect this layer repairs — the base library now
 * evaluates every runtime-dependent expression with the isolated world's `contextId`, so the
 * routing branch is not entered by a real swarm run (verified 2026-12-22: 0 routing lines and 0
 * `ReferenceError`s in a full batch). These tests force the path here, so a future dependency
 * change that drops the `contextId` again cannot silently reintroduce the 60-round
 * `waitForReady` timeout without at least one red test.
 */
class MoliRuntimeInjectionTransportTest {

    private val mapper = ObjectMapper()

    /** Request ids at or above this are issued by the transport under test, not by the session. */
    private val transportRequestIdBase = 1_000_000_000

    /** A transport that answers the probes the way moli does, and records what was sent. */
    private class FakeTransport(private val transportRequestIdBase: Int) : Transport {
        private val mapper = ObjectMapper()
        private val handlers = CopyOnWriteArrayList<Consumer<String>>()

        val sent = CopyOnWriteArrayList<String>()

        /** What the isolated world reports for `typeof(window.__pulsar_utils__)`. */
        var probeValue = "function"

        /** Whether `Page.createIsolatedWorld` fails (a driver with no runtime world). */
        var createWorldFails = false

        /** Runtime scripts the transport re-injected into the isolated world. */
        var injections = 0

        override val isOpen: Boolean = true

        override fun connect(uri: URI) = Unit

        override suspend fun send(message: String) {
            sent.add(message)
            val frame = mapper.readTree(message)
            val id = frame.path("id").asInt()
            when (frame.path("method").asText()) {
                "Page.getFrameTree" -> reply(id, """{"frameTree":{"frame":{"id":"MAIN"}}}""")
                "Page.createIsolatedWorld" ->
                    if (createWorldFails) {
                        reply(id, error = """{"code":-32601,"message":"wasn't found"}""")
                    } else {
                        reply(id, """{"executionContextId":7}""")
                    }
                "Runtime.evaluate" -> {
                    if (id < transportRequestIdBase) {
                        // A session command: forwarded, never answered by this fake.
                        return
                    }
                    val expression = frame.path("params").path("expression").asText("")
                    if (expression == "typeof(window.__pulsar_utils__)") {
                        // `reply` adds the outer `result`, so this is result.result.value.
                        reply(id, """{"result":{"type":"string","value":"$probeValue"}}""")
                    } else {
                        // A re-injection: the world now holds the runtime.
                        injections++
                        probeValue = "function"
                        reply(id, """{"result":{"result":{"type":"object"}}}""")
                    }
                }
            }
        }

        override fun addMessageHandler(consumer: Consumer<String>) {
            handlers.add(consumer)
        }

        override suspend fun reconnect(): Boolean = true

        override fun close() = Unit

        fun emit(raw: String) = handlers.forEach { it.accept(raw) }

        private fun reply(id: Int, result: String = "", error: String? = null) {
            emit(if (error != null) """{"id":$id,"error":$error}""" else """{"id":$id,"result":$result}""")
        }
    }

    @Test
    @DisplayName("a contextId-less runtime evaluate is routed into the isolated world")
    fun routesIntoIsolatedWorld() = runBlocking {
        val fake = FakeTransport(transportRequestIdBase)
        val transport = MoliRuntimeInjectionTransport(fake)
        val forwarded = CopyOnWriteArrayList<String>()
        transport.addMessageHandler(Consumer { forwarded.add(it) })

        transport.send(runtimeEvaluate())

        val sessionCommands = fake.sent.map { mapper.readTree(it) }
            .filter { it.path("method").asText() == "Runtime.evaluate" }
            .filter { it.path("params").path("expression").asText().startsWith("__pulsar_utils__") }
        assertEquals(1, sessionCommands.size, "the session command must be forwarded exactly once")
        assertEquals(7, sessionCommands.single().path("params").path("contextId").asInt())
        assertTrue(forwarded.isEmpty(), "probe replies belong to the transport, not the session: $forwarded")
    }

    @Test
    @DisplayName("the world is resolved and probed once per document")
    fun probesOncePerDocument() = runBlocking {
        val fake = FakeTransport(transportRequestIdBase)
        val transport = MoliRuntimeInjectionTransport(fake)
        transport.addMessageHandler(Consumer { })

        transport.send(runtimeEvaluate())
        transport.send(runtimeEvaluate())

        assertEquals(1, sentCount(fake, "Page.getFrameTree"), "the frame tree must be resolved once")
        assertEquals(1, sentCount(fake, "Page.createIsolatedWorld"), "the world must be resolved once")
        assertEquals(1, probeCount(fake), "the world must be probed once per document")

        fake.emit("""{"method":"Page.frameNavigated","params":{"frame":{"id":"MAIN"}}}""")
        transport.send(runtimeEvaluate())

        assertEquals(2, sentCount(fake, "Page.createIsolatedWorld"), "a new document must re-resolve the world")
        assertEquals(2, probeCount(fake), "a new document must re-probe the world")
    }

    @Test
    @DisplayName("an empty isolated world is re-injected with the observed runtime script")
    fun reInjectsEmptyWorld() = runBlocking {
        val fake = FakeTransport(transportRequestIdBase).apply { probeValue = "undefined" }
        val transport = MoliRuntimeInjectionTransport(fake)
        transport.addMessageHandler(Consumer { })

        // The base library's own injection, as it appears on the wire.
        transport.send(injectionScript())

        assertEquals(0, fake.injections, "the session's own injection must not be counted as a repair")

        transport.send(runtimeEvaluate())

        assertEquals(1, fake.injections, "the empty world must be re-injected before the command is routed")
    }

    @Test
    @DisplayName("a driver without a runtime world leaves the command untouched")
    fun leavesCommandUntouchedWithoutWorld() = runBlocking {
        val fake = FakeTransport(transportRequestIdBase).apply { createWorldFails = true }
        val transport = MoliRuntimeInjectionTransport(fake)
        transport.addMessageHandler(Consumer { })

        transport.send(runtimeEvaluate())

        val forwarded = fake.sent.map { mapper.readTree(it) }
            .single { it.path("params").path("expression").asText().startsWith("__pulsar_utils__") }
        assertFalse(forwarded.path("params").path("contextId").isNumber, "no world means no routing")
        assertEquals(0, fake.injections)
    }

    @Test
    @DisplayName("commands that do not touch the runtime are forwarded as-is")
    fun forwardsUnrelatedCommands() = runBlocking {
        val fake = FakeTransport(transportRequestIdBase)
        val transport = MoliRuntimeInjectionTransport(fake)
        transport.addMessageHandler(Consumer { })

        transport.send("""{"id":9,"method":"Runtime.evaluate","params":{"expression":"1+1"}}""")

        assertEquals(1, fake.sent.size, "no probe may be issued for a command that needs no runtime")
        assertFalse(mapper.readTree(fake.sent.single()).path("params").path("contextId").isNumber)
    }

    private fun runtimeEvaluate() =
        """{"id":42,"method":"Runtime.evaluate","params":{"expression":""" +
            """"__pulsar_utils__.waitForReady(5)","returnByValue":true}}"""

    private fun injectionScript() =
        """{"id":3,"method":"Runtime.evaluate","params":{"expression":""" +
            """"window.__browser4_runtime__={};__pulsar_utils__={}","contextId":2}}"""

    private fun sentCount(fake: FakeTransport, method: String) =
        fake.sent.count { mapper.readTree(it).path("method").asText() == method }

    private fun probeCount(fake: FakeTransport) = fake.sent.count {
        val frame = mapper.readTree(it)
        frame.path("method").asText() == "Runtime.evaluate" &&
            frame.path("params").path("expression").asText() == "typeof(window.__pulsar_utils__)"
    }
}
