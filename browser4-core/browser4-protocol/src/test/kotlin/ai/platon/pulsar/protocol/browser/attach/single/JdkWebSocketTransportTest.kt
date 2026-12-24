package ai.platon.pulsar.protocol.browser.attach.single

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class JdkWebSocketTransportTest {

    /**
     * Models the JDK WebSocket contract that broke moli under 4 contexts x 8 tabs: a second
     * `sendText` before the previous future completes throws `IllegalStateException: Send pending`.
     */
    private class StrictSendWebSocket : WebSocket {
        private val sendPending = AtomicBoolean()
        private val activeSends = AtomicInteger()
        val peakConcurrentSends = AtomicInteger()
        val sent = CopyOnWriteArrayList<String>()

        override fun sendText(data: CharSequence, last: Boolean): CompletableFuture<WebSocket> {
            check(sendPending.compareAndSet(false, true)) { "Send pending" }
            val active = activeSends.incrementAndGet()
            peakConcurrentSends.accumulateAndGet(active) { current, candidate -> maxOf(current, candidate) }
            sent.add(data.toString())

            val completed = CompletableFuture<WebSocket>()
            CompletableFuture.delayedExecutor(15, TimeUnit.MILLISECONDS).execute {
                sendPending.set(false)
                activeSends.decrementAndGet()
                completed.complete(this)
            }
            return completed
        }

        override fun sendBinary(data: ByteBuffer, last: Boolean): CompletableFuture<WebSocket> =
            throw UnsupportedOperationException()

        override fun sendPing(message: ByteBuffer): CompletableFuture<WebSocket> =
            throw UnsupportedOperationException()

        override fun sendPong(message: ByteBuffer): CompletableFuture<WebSocket> =
            throw UnsupportedOperationException()

        override fun sendClose(code: Int, reason: String?): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)

        override fun request(n: Long) = Unit

        override fun getSubprotocol(): String = ""

        override fun isOutputClosed(): Boolean = false

        override fun isInputClosed(): Boolean = false

        override fun abort() = Unit

        override fun toString(): String = "StrictSendWebSocket"

        @Suppress("unused")
        fun onText(listener: WebSocket.Listener, text: String): CompletionStage<*>? =
            listener.onText(this, text, true)
    }

    @Test
    @DisplayName("concurrent sends on one socket are serialized so the JDK send never reports Send pending")
    fun concurrentSendsAreSerialized() = runBlocking {
        val socket = StrictSendWebSocket()
        val transport = JdkWebSocketTransport(
            URI.create("ws://127.0.0.1:1/devtools/browser/test"),
            socket,
            2_000,
        )

        val total = 16
        val results = (1..total).map { i ->
            async(Dispatchers.Default) { transport.send("""{"id":$i}""") }
        }.awaitAll()

        assertTrue(results.all { it == Unit }, "every send must succeed")
        assertEquals(total, socket.sent.size, "every message must reach the socket")
        assertEquals(1, socket.peakConcurrentSends.get(), "only one sendText may be outstanding at a time")
    }

    /** A socket whose send never completes until the test releases it. */
    private class BlockingSendWebSocket : WebSocket {
        val pending = CompletableFuture<WebSocket>()
        val sendCalls = AtomicInteger()

        override fun sendText(data: CharSequence, last: Boolean): CompletableFuture<WebSocket> {
            sendCalls.incrementAndGet()
            return pending
        }

        override fun sendBinary(data: ByteBuffer, last: Boolean): CompletableFuture<WebSocket> =
            throw UnsupportedOperationException()

        override fun sendPing(message: ByteBuffer): CompletableFuture<WebSocket> =
            throw UnsupportedOperationException()

        override fun sendPong(message: ByteBuffer): CompletableFuture<WebSocket> =
            throw UnsupportedOperationException()

        override fun sendClose(code: Int, reason: String?): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)

        override fun request(n: Long) = Unit

        override fun getSubprotocol(): String = ""

        override fun isOutputClosed(): Boolean = false

        override fun isInputClosed(): Boolean = false

        override fun abort() = Unit

        override fun toString(): String = "BlockingSendWebSocket"
    }

    @Test
    @DisplayName("a send waiting for the send lock stays cancellable instead of surfacing as ChromeIOException")
    fun waitingSendStaysCancellable() = runBlocking {
        val socket = BlockingSendWebSocket()
        val transport = JdkWebSocketTransport(
            URI.create("ws://127.0.0.1:1/devtools/browser/test"),
            socket,
            5_000,
        )

        val first = async(Dispatchers.Default) { transport.send("""{"id":1}""") }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (socket.sendCalls.get() == 0 && System.nanoTime() < deadline) {
            delay(5)
        }
        assertTrue(socket.sendCalls.get() > 0, "the first send must reach the socket before the second is queued")

        val second = withTimeoutOrNull(100) { transport.send("""{"id":2}""") }

        assertNull(second, "the queued send must time out as cancellation, not fail with an I/O error")
        socket.pending.complete(socket)
        first.await()
        assertEquals(1, socket.sendCalls.get(), "the timed-out send must never reach the socket")
    }
}
