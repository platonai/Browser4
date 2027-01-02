package ai.platon.pulsar.browser.compat.patch.blood

import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.util.CDPReturnError
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.URI
import java.util.function.Consumer

@Tag("Unit")
@Tag("Fast")
class BloodCdpTransportTest {

    private class RecordingTransport(
        private val onSend: ((String, List<Consumer<String>>) -> Unit)? = null,
    ) : Transport {
        val handlers = mutableListOf<Consumer<String>>()
        val sent = mutableListOf<String>()
        var connectedUri: URI? = null
        var reconnects = 0
        var closed = false
        override var isOpen = true

        override fun connect(uri: URI) {
            connectedUri = uri
        }

        override suspend fun send(message: String) {
            sent += message
            onSend?.invoke(message, handlers)
        }

        override fun addMessageHandler(consumer: Consumer<String>) {
            handlers += consumer
        }

        override suspend fun reconnect(): Boolean {
            reconnects++
            return true
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    @DisplayName("exact Security.enable is answered locally without reaching Blood")
    fun answersExactSecurityEnableLocally() {
        val delegate = RecordingTransport()
        val transport = BloodCdpTransport(delegate)
        val received = mutableListOf<String>()
        transport.addMessageHandler(Consumer { received += it })

        runBlocking {
            transport.send("""{"id":7,"method":"Security.enable"}""")
            transport.send("""{"id":42,"method":"Security.enable","params":{}}""")
        }

        assertTrue(delegate.sent.isEmpty(), "Security.enable must not be sent to Blood: ${delegate.sent}")
        assertEquals(
            listOf("""{"id":7,"result":{}}""", """{"id":42,"result":{}}"""),
            received,
        )
    }

    @Test
    @DisplayName("every other command and malformed frame passes through unchanged")
    fun forwardsEveryOtherCommandUnchanged() {
        val delegate = RecordingTransport()
        val transport = BloodCdpTransport(delegate)
        val received = mutableListOf<String>()
        transport.addMessageHandler(Consumer { received += it })

        val messages = listOf(
            """{"id":8,"method":"Security.disable"}""",
            """{"id":9,"method":"Security.setIgnoreCertificateErrors","params":{"ignore":true}}""",
            """{"id":10,"method":"Network.enable"}""",
            """{"id":11,"method":"Target.getTargets"}""",
            """{"id":12,"method":"Security.enableExtra"}""",
            """{"id":13,"method":"security.enable"}""",
            """{"method":"Security.enable"}""",
            """{"id":"not-a-number","method":"Security.enable"}""",
            """not json""",
        )

        runBlocking { messages.forEach { transport.send(it) } }

        assertEquals(messages, delegate.sent)
        assertTrue(received.isEmpty(), "Only exact Security.enable commands get a local reply: $received")
    }

    @Test
    @DisplayName("incoming engine errors including other -32601 errors pass through unchanged")
    fun forwardsIncomingErrorsUnchanged() {
        val delegate = RecordingTransport()
        val transport = BloodCdpTransport(delegate)
        val received = mutableListOf<String>()
        transport.addMessageHandler(Consumer { received += it })

        val error = """{"id":9,"error":{"code":-32601,"message":"'Security.disable' wasn't found"}}"""
        assertEquals(1, delegate.handlers.size)
        delegate.handlers.single().accept(error)

        assertEquals(listOf(error), received)
    }

    @Test
    @DisplayName("connect, reconnect, close and isOpen are delegated")
    fun delegatesLifecycle() {
        val delegate = RecordingTransport()
        val transport = BloodCdpTransport(delegate)

        val uri = URI.create("ws://127.0.0.1:9222/devtools/page/1")
        transport.connect(uri)
        assertTrue(transport.isOpen)
        assertTrue(runBlocking { transport.reconnect() })
        transport.close()

        assertEquals(uri, delegate.connectedUri)
        assertEquals(1, delegate.reconnects)
        assertTrue(delegate.closed)
    }

    @Test
    @DisplayName("the bridge builds a devtools session that answers Security.enable locally and preserves other errors")
    fun bridgeAnswersSecurityEnableAndPreservesOtherErrors() {
        val mapper = ObjectMapper()
        val browserDelegate = RecordingTransport()
        val pageDelegate = RecordingTransport { message, handlers ->
            val frame = mapper.readTree(message)
            val id = frame.path("id").asText()
            val method = frame.path("method").asText()
            handlers.forEach {
                it.accept("""{"id":$id,"error":{"code":-32601,"message":"'$method' wasn't found"}}""")
            }
        }

        val browserTransport = BloodCdpTransport(browserDelegate)
        val pageTransport = BloodCdpTransport(pageDelegate)
        assertFalse(BloodProtocolBridge.newTransport().isOpen, "A fresh transport must not report itself open")

        val devTools = BloodProtocolBridge.newChromeDevTools(
            browserTransport,
            pageTransport,
            DevToolsConfig(),
        )
        assertNotNull(devTools, "The base devtools session must accept caller-supplied transports")
        try {
            val securityResult = runBlocking {
                devTools.execute("Security.enable", null, Map::class)
            }
            assertTrue(securityResult == null || securityResult.isEmpty(), "Unexpected result: $securityResult")
            assertTrue(pageDelegate.sent.isEmpty(), "Security.enable must not be sent: ${pageDelegate.sent}")

            val error = assertThrows(CDPReturnError::class.java) {
                runBlocking {
                    devTools.execute("Security.disable", null, Map::class)
                }
            }
            assertEquals(-32601L, error.errorCode)
            assertEquals(1, pageDelegate.sent.size, "Security.disable must still reach Blood")
            assertTrue(pageDelegate.sent.single().contains("Security.disable"))
        } finally {
            runCatching { devTools.close() }
        }
    }
}
