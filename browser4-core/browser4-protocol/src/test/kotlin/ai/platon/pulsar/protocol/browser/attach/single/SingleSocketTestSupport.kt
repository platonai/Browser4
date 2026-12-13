package ai.platon.pulsar.protocol.browser.attach.single

import ai.platon.pulsar.chrome.Transport
import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * In-memory [Transport] for the single-socket tests: it records what was sent and answers
 * synchronously through [responder], so no real socket is involved.
 */
internal class FakeCdpTransport(
    private val responder: (String) -> List<String> = { emptyList() },
) : Transport {

    private val handlers = CopyOnWriteArrayList<Consumer<String>>()
    private val sentMessages = CopyOnWriteArrayList<String>()
    private val open = AtomicBoolean(true)

    val sent: List<String> get() = sentMessages.toList()

    override val isOpen: Boolean get() = open.get()

    override fun connect(uri: URI) {
        open.set(true)
    }

    override suspend fun send(message: String) {
        sentMessages += message
        responder(message).forEach { push(it) }
    }

    override suspend fun reconnect(): Boolean {
        open.set(true)
        return true
    }

    override fun addMessageHandler(consumer: Consumer<String>) {
        handlers.addIfAbsent(consumer)
    }

    override fun close() {
        open.set(false)
    }

    fun push(text: String) {
        handlers.forEach { it.accept(text) }
    }
}

private val TEST_JSON = ObjectMapper()

/** `method` of a recorded CDP message, or null when the frame is not JSON. */
internal fun methodOf(message: String): String? =
    runCatching { TEST_JSON.readTree(message).get("method")?.asText() }.getOrNull()

/** `sessionId` of a recorded CDP message, or null for browser-level frames. */
internal fun sessionIdOf(message: String): String? =
    runCatching { TEST_JSON.readTree(message).get("sessionId")?.asText() }.getOrNull()

/** `id` of a recorded CDP message, or null when the frame is not JSON. */
internal fun idOf(message: String): Long? =
    runCatching { TEST_JSON.readTree(message).get("id")?.asLong() }.getOrNull()

internal fun paramsOf(message: String): com.fasterxml.jackson.databind.JsonNode? =
    runCatching { TEST_JSON.readTree(message).get("params") }.getOrNull()

/**
 * Answer one request with a result, echoing its id (and the request's `sessionId` inside the
 * result so a test can tell which channel a response was routed to).
 */
internal fun respondEcho(message: String): List<String> {
    val node = runCatching { TEST_JSON.readTree(message) }.getOrNull() ?: return emptyList()
    val id = node.get("id") ?: return emptyList()
    val session = node.get("sessionId")?.asText()
    val response = TEST_JSON.createObjectNode().apply {
        put("id", id.asLong())
        putObject("result").put("session", session ?: "browser")
    }
    return listOf(TEST_JSON.writeValueAsString(response))
}

/** Answer every request with an empty result object. */
internal fun respondEmpty(message: String): List<String> {
    val node = runCatching { TEST_JSON.readTree(message) }.getOrNull() ?: return emptyList()
    val id = node.get("id") ?: return emptyList()
    val response = TEST_JSON.createObjectNode().apply {
        put("id", id.asLong())
        putObject("result")
    }
    return listOf(TEST_JSON.writeValueAsString(response))
}