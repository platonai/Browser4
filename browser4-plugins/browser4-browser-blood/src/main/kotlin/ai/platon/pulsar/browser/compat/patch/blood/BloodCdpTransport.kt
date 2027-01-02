package ai.platon.pulsar.browser.compat.patch.blood

import ai.platon.pulsar.chrome.Transport
import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * A [Transport] that answers Blood's one rejected CDP command locally and forwards every
 * other frame untouched.
 *
 * Blood intentionally rejects `Security.enable` with `-32601` (its CDP surface keeps that
 * command unsupported rather than adding a no-op). Browser4's base browser protocol always
 * sends `Security.enable` while enabling the network domain, so without a compat layer every
 * navigation fails before it starts. This transport intercepts **only** a command frame whose
 * method is exactly `Security.enable`, suppresses the send, and feeds a synthetic
 * `{"id":<same id>,"result":{}}` reply to the registered message handlers.
 *
 * Incoming frames and outgoing frames for every other method — including `Security.disable`,
 * `Security.setIgnoreCertificateErrors`, and errors such as `-32601` — are passed through
 * byte-for-byte. This mirrors the Moli plugin's payload boundary: the base DevTools session
 * registers its dispatcher on the transport, so the transport is the one seam that can
 * answer a command without touching the base library.
 */
internal class BloodCdpTransport(private val delegate: Transport) : Transport {

    private companion object {
        const val LOCAL_COMMAND = "Security.enable"
        val MAPPER = ObjectMapper()
    }

    private val handlers = CopyOnWriteArrayList<Consumer<String>>()

    override val isOpen: Boolean get() = delegate.isOpen

    override fun connect(uri: URI) = delegate.connect(uri)

    override suspend fun send(message: String) {
        val synthetic = localReplyFor(message)
        if (synthetic != null) {
            handlers.forEach { it.accept(synthetic) }
            return
        }
        delegate.send(message)
    }

    override fun addMessageHandler(consumer: Consumer<String>) {
        handlers.add(consumer)
        delegate.addMessageHandler(consumer)
    }

    override suspend fun reconnect(): Boolean = delegate.reconnect()

    override fun close() = delegate.close()

    /**
     * Return the synthetic reply for an exact `Security.enable` command, or null when
     * [message] must be forwarded unchanged.
     */
    private fun localReplyFor(message: String): String? {
        val frame = runCatching { MAPPER.readTree(message) }.getOrNull() ?: return null
        if (!frame.isObject) return null
        val method = frame.get("method")?.takeIf { it.isTextual }?.asText() ?: return null
        if (method != LOCAL_COMMAND) return null
        val id = frame.get("id")?.takeIf { it.isNumber } ?: return null
        return """{"id":${id.asText()},"result":{}}"""
    }
}
