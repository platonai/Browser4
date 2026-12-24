package ai.platon.pulsar.browser.compat.patch.lightpanda

import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.util.ChromeIOException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

/**
 * Pure-message tests for the lightpanda CDP bridge: session tagging and the reflection bridge
 * that reaches the base library's `internal` transport classes.
 */
class LightpandaCdpConnectionTest {

    @Test
    @DisplayName("injectSessionId tags a command and keeps its payload intact")
    fun injectSessionIdTagsCommand() {
        val tagged = injectSessionId(
            """{"id":1000000001,"method":"Runtime.evaluate","params":{"expression":"1+1"}}""",
            "SID-1",
        )

        val node = com.fasterxml.jackson.databind.ObjectMapper().readTree(tagged)
        assertEquals("SID-1", node.get("sessionId").asText())
        assertEquals(1000000001L, node.get("id").asLong())
        assertEquals("Runtime.evaluate", node.get("method").asText())
        assertEquals("1+1", node.get("params").get("expression").asText())
    }

    @Test
    @DisplayName("injectSessionId leaves non-JSON payloads untouched")
    fun injectSessionIdLeavesNonJsonUntouched() {
        assertEquals("not-json", injectSessionId("not-json", "SID-1"))
    }

    @Test
    @DisplayName("sessionIdOf reads the session tag and ignores browser-level messages")
    fun sessionIdOfReadsSessionTag() {
        assertEquals("SID-7", sessionIdOf("""{"id":1,"sessionId":"SID-7","result":{}}"""))
        assertNull(sessionIdOf("""{"id":1,"result":{}}"""))
        assertNull(sessionIdOf("not-json"))
    }

    @Test
    @DisplayName("BaseChromeBridge can build a devtools session over caller-supplied transports")
    fun bridgeBuildsDevTools() {
        val devTools = BaseChromeBridge.newChromeDevTools(
            StubTransport(), StubTransport(), DevToolsConfig(),
        )
        assertNotNull(devTools, "The base devtools session must accept the two transports")
    }

    /** The devtools session must not require a live socket to be constructed. */
    private class StubTransport : Transport {
        override val isOpen: Boolean get() = true

        override fun connect(uri: URI) = Unit

        override suspend fun send(message: String) = Unit

        override fun addMessageHandler(consumer: Consumer<String>) = Unit

        override fun close() = Unit
    }

    @Test
    @DisplayName("concurrent sends on one connection are serialized instead of tripping Send pending")
    fun concurrentSendsAreSerialized() {
        val (connection, fake) = connection(sendDelayMillis = 15)
        val transport = connection.sessionTransport("SID-1")
        val senders = 8
        val barrier = CyclicBarrier(senders)
        val failures = ConcurrentLinkedQueue<Throwable>()

        val threads = (1..senders).map { index ->
            Thread({
                barrier.await(3, TimeUnit.SECONDS)
                try {
                    runBlocking {
                        transport.send(
                            """{"id":$index,"method":"Runtime.evaluate","params":{"expression":"1+1"}}"""
                        )
                    }
                } catch (t: Throwable) {
                    failures += t
                }
            }, "sender-$index").apply { start() }
        }
        threads.forEach { it.join(10_000) }

        assertTrue(threads.none { it.isAlive }, "every sender thread must finish")
        assertTrue(failures.isEmpty(), "sends must not fail: ${failures.map { it.message }}")
        assertEquals(senders, fake.sent.size, "every frame must reach the socket")
        assertEquals(
            1,
            fake.maxConcurrentSends.get(),
            "the JDK socket allows one in-flight send at a time",
        )
        assertTrue(
            fake.sent.all { it.contains("\"sessionId\":\"SID-1\"") },
            "page commands must still carry their sessionId",
        )
        connection.close()
    }

    @Test
    @DisplayName("a send that timed out does not wedge the next send with Send pending")
    fun timedOutSendDoesNotWedgeNextSend() {
        val (connection, fake) = connection(timeoutMillis = 2_500, sendDelayMillis = 250)
        val failure = assertThrows(ChromeIOException::class.java) {
            connection.command("Browser.getVersion", timeoutMillis = 50)
        }
        assertTrue(failure.message.orEmpty().contains("Failed to send"), "unexpected error: ${failure.message}")

        // The timed-out send is still in flight inside the fake socket; the next send has to
        // wait for it (bounded by its own timeout) instead of hitting "Send pending".
        runBlocking {
            connection.sessionTransport("SID-1").send(
                """{"id":1,"method":"Runtime.evaluate","params":{"expression":"1"}}"""
            )
        }
        assertEquals(2, fake.sent.size, "the follow-up frame must be sent after the stalled one")
        connection.close()
    }

    @Test
    @DisplayName("a frame reaches its consumer off the WebSocket reader thread")
    fun consumersRunOffTheReaderThread() {
        val (connection, fake) = connection()
        val received = CopyOnWriteArrayList<Pair<String, String>>()
        val delivered = CountDownLatch(1)
        connection.sessionTransport("SID-1").addMessageHandler { message ->
            received += message to Thread.currentThread().name
            delivered.countDown()
        }

        val frame = """{"method":"Page.loadEventFired","sessionId":"SID-1"}"""
        Thread({ fake.emit(frame) }, "fake-lightpanda-reader").apply {
            start()
            join(3_000)
        }

        assertTrue(delivered.await(3, TimeUnit.SECONDS), "the consumer must receive the frame")
        assertEquals(listOf(frame), received.map { it.first })
        assertNotEquals(
            "fake-lightpanda-reader",
            received[0].second,
            "consumers must not run on the socket reader thread (a resumed coroutine would block it)",
        )
        assertTrue(
            received[0].second.startsWith("lightpanda-cdp-events"),
            "event frames keep their order on the dedicated event thread: ${received[0].second}",
        )
        connection.close()
    }

    @Test
    @DisplayName("a response consumer blocked in runBlocking does not starve the next response")
    fun blockedResponseConsumerDoesNotStarveTheNextResponse() {
        val (connection, fake) = connection()
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondDelivered = CountDownLatch(1)
        connection.sessionTransport("SID-1").addMessageHandler { message ->
            if (message.contains("\"id\":1")) {
                firstEntered.countDown()
                // Simulates a resumed Unconfined coroutine blocking its delivery thread in
                // runBlocking { driver.healthy() } while it waits for the next response.
                releaseFirst.await(5, TimeUnit.SECONDS)
            } else if (message.contains("\"id\":2")) {
                secondDelivered.countDown()
                releaseFirst.countDown()
            }
        }

        Thread { fake.emit("""{"id":1,"sessionId":"SID-1","result":{}}""") }.start()
        assertTrue(firstEntered.await(3, TimeUnit.SECONDS), "first response must be delivered")
        Thread { fake.emit("""{"id":2,"sessionId":"SID-1","result":{}}""") }.start()

        assertTrue(
            secondDelivered.await(3, TimeUnit.SECONDS),
            "the second response must come from another thread while the first consumer blocks",
        )
        assertTrue(releaseFirst.await(3, TimeUnit.SECONDS))
        connection.close()
    }

    @Test
    @DisplayName("a control command still resolves its response by id")
    fun controlCommandResolvesResponse() {
        val (connection, _) = connection { request, listener, socket ->
            val id = com.fasterxml.jackson.databind.ObjectMapper().readTree(request).get("id").asLong()
            listener.onText(socket, """{"id":$id,"result":{"product":"Lightpanda/1.0"}}""", true)
        }

        val result = connection.command("Browser.getVersion")

        assertEquals("Lightpanda/1.0", result.get("product").asText())
        connection.close()
    }

    @Test
    @DisplayName("a session DOM.setFileInputFiles command rewrites Windows paths to WSL paths")
    fun fileInputPathsAreRewrittenForWsl() {
        val (connection, fake) = connection()

        runBlocking {
            connection.sessionTransport("SID-1").send(
                """{"id":7,"method":"DOM.setFileInputFiles",""" +
                    """"params":{"files":["C:\\Users\\me\\upload.txt"],"nodeId":12}}"""
            )
        }

        assertEquals(1, fake.sent.size)
        val frame = fake.sent.first()
        assertTrue(frame.contains("/mnt/c/Users/me/upload.txt"), frame)
        assertTrue(frame.contains("\"sessionId\":\"SID-1\""), frame)
        assertFalse(frame.contains("C:\\\\Users"), frame)
        connection.close()
    }

    @Test
    @DisplayName("a multi-level DOM.getDocument depth request becomes -1 for lightpanda")
    fun domGetDocumentDepthIsRewritten() {
        val deep = """{"id":3,"sessionId":"SID-1","method":"DOM.getDocument","params":{"depth":1000,"pierce":true}}"""
        val rewritten = rewriteDomGetDocumentDepth(deep)
        assertTrue(rewritten.contains("\"depth\":-1"), rewritten)
        assertTrue(rewritten.contains("\"pierce\":true"), rewritten)

        val shallow = """{"id":4,"method":"DOM.getDocument","params":{"depth":1}}"""
        assertEquals(shallow, rewriteDomGetDocumentDepth(shallow))
        val other = """{"id":5,"method":"DOM.describeNode","params":{"depth":2}}"""
        assertEquals(other, rewriteDomGetDocumentDepth(other))
    }

    @Test
    @DisplayName("browser-level control commands pass through the same rewrite path")
    fun controlCommandsAreRewritten() {
        val (connection, fake) = connection { request, listener, socket ->
            val id = com.fasterxml.jackson.databind.ObjectMapper().readTree(request).get("id").asLong()
            listener.onText(socket, """{"id":$id,"result":{}}""", true)
        }

        connection.command("DOM.getDocument", mapOf("depth" to 1000))
        connection.command(
            "DOM.setFileInputFiles",
            mapOf("files" to listOf("""D:\tmp\upload.txt"""), "nodeId" to 12)
        )

        assertEquals(2, fake.sent.size)
        assertTrue(fake.sent[0].contains("\"depth\":-1"), fake.sent[0])
        assertTrue(fake.sent[1].contains("/mnt/d/tmp/upload.txt"), fake.sent[1])
        connection.close()
    }

    private fun connection(
        timeoutMillis: Long = 2_000,
        sendDelayMillis: Long = 5,
        respond: ((String, WebSocket.Listener, WebSocket) -> Unit)? = null,
    ): Pair<LightpandaCdpConnection, FakeWebSocket> {
        lateinit var fake: FakeWebSocket
        val connection = LightpandaCdpConnection("ws://127.0.0.1:0/", timeoutMillis) { _, listener ->
            fake = FakeWebSocket(listener, sendDelayMillis, respond)
            CompletableFuture.completedFuture(fake)
        }
        connection.connect()
        return connection to fake
    }

    /**
     * Mimics the one JDK [WebSocket] guarantee this connection relies on: a second
     * [sendText] while the previous send is still pending throws `IllegalStateException:
     * Send pending`. Sends complete asynchronously after [sendDelayMillis], so overlapping
     * senders race deterministically unless the connection serializes them.
     */
    private class FakeWebSocket(
        private val listener: WebSocket.Listener,
        private val sendDelayMillis: Long,
        private val respond: ((String, WebSocket.Listener, WebSocket) -> Unit)?,
    ) : WebSocket {
        val sent = CopyOnWriteArrayList<String>()
        val maxConcurrentSends = AtomicInteger()

        private val activeSends = AtomicInteger()
        private val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "fake-ws-sender").apply { isDaemon = true }
        }

        @Volatile
        private var inFlight: CompletableFuture<*>? = null

        @Volatile
        private var outputClosed = false

        fun emit(text: String) {
            listener.onText(this, text, true)
        }

        override fun sendText(data: CharSequence, last: Boolean): CompletableFuture<WebSocket> {
            val previous = inFlight
            if (previous != null && !previous.isDone) {
                throw IllegalStateException("Send pending")
            }
            val active = activeSends.incrementAndGet()
            maxConcurrentSends.accumulateAndGet(active) { max, value -> maxOf(max, value) }
            val text = data.toString()
            sent += text
            val result = CompletableFuture<WebSocket>()
            inFlight = result
            scheduler.schedule({
                activeSends.decrementAndGet()
                result.complete(this)
                respond?.invoke(text, listener, this)
            }, sendDelayMillis, TimeUnit.MILLISECONDS)
            return result
        }

        override fun sendBinary(data: ByteBuffer, last: Boolean): CompletableFuture<WebSocket> =
            throw UnsupportedOperationException("binary frames are not used by CDP")

        override fun sendPing(message: ByteBuffer): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)

        override fun sendPong(message: ByteBuffer): CompletableFuture<WebSocket> =
            CompletableFuture.completedFuture(this)

        override fun sendClose(statusCode: Int, reason: String): CompletableFuture<WebSocket> {
            outputClosed = true
            scheduler.shutdown()
            return CompletableFuture.completedFuture(this)
        }

        override fun request(n: Long) = Unit

        override fun getSubprotocol(): String = ""

        override fun isOutputClosed(): Boolean = outputClosed

        override fun isInputClosed(): Boolean = false

        override fun abort() {
            outputClosed = true
            scheduler.shutdownNow()
        }
    }
}
