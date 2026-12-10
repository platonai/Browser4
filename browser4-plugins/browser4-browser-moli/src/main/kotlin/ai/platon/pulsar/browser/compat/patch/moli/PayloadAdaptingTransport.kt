package ai.platon.pulsar.browser.compat.patch.moli

import ai.platon.pulsar.chrome.Transport
import java.net.URI
import java.util.function.Consumer

/**
 * A [Transport] that rewrites every incoming CDP frame before the event dispatcher sees it.
 *
 * The base library's DevTools session registers its dispatcher directly on the transport it
 * was given, so the only place a compatibility layer can repair an engine's payloads without
 * touching the shared decoder is the transport boundary. Outgoing commands and the connection
 * lifecycle are delegated unchanged.
 *
 * @param delegate the real WebSocket transport
 * @param adapt the repair applied to each received frame; must be idempotent and total
 *   (return the input for frames it does not understand)
 */
internal class PayloadAdaptingTransport(
    private val delegate: Transport,
    private val adapt: (String) -> String,
) : Transport {

    override val isOpen: Boolean get() = delegate.isOpen

    override fun connect(uri: URI) = delegate.connect(uri)

    override suspend fun send(message: String) = delegate.send(message)

    override fun addMessageHandler(consumer: Consumer<String>) {
        delegate.addMessageHandler(Consumer { message -> consumer.accept(adapt(message)) })
    }

    override suspend fun reconnect(): Boolean = delegate.reconnect()

    override fun close() = delegate.close()
}