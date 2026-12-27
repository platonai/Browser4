package ai.platon.pulsar.browser.compat.patch.lightpanda

import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.util.ChromeIOException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import java.util.function.Consumer
import kotlin.concurrent.withLock

internal val CDP_JSON: ObjectMapper = ObjectMapper()

/**
 * Add a CDP `sessionId` to a JSON-RPC message.
 *
 * Lightpanda exposes exactly one WebSocket endpoint — the root path — and every page command
 * on it must name the target session returned by `Target.attachToTarget(flatten = true)`.
 * Non-object payloads are returned untouched (there is nothing to tag).
 */
internal fun injectSessionId(raw: String, sessionId: String): String {
    val node = runCatching { CDP_JSON.readTree(raw) }.getOrNull()
    if (node !is ObjectNode) return raw
    node.put("sessionId", sessionId)
    return CDP_JSON.writeValueAsString(node)
}

/**
 * Lightpanda only returns the whole document for `DOM.getDocument(depth = -1)`; any positive
 * depth — including the `1000` the base snapshot sends — yields a 3-node stub (document, html,
 * body, no descendants). The base DOM tree collector then sees an empty DOM tree and
 * `ariaSnapshot` fails with "no accessibility tree". Rewriting a multi-level depth request to
 * `-1` restores the full tree on lightpanda; shallow requests and other commands pass through.
 */
internal fun rewriteDomGetDocumentDepth(raw: String): String {
    if (!raw.contains("DOM.getDocument")) return raw
    val node = runCatching { CDP_JSON.readTree(raw) }.getOrNull() as? ObjectNode ?: return raw
    if (node.path("method").asText("") != "DOM.getDocument") return raw
    val params = node.path("params") as? ObjectNode ?: return raw
    val depth = params.path("depth")
    if (!depth.isNumber || depth.asInt() <= 1) return raw
    params.put("depth", -1)
    return CDP_JSON.writeValueAsString(node)
}

/** The `sessionId` a CDP message carries, or null for browser-level messages. */
internal fun sessionIdOf(raw: String): String? =
    runCatching { CDP_JSON.readTree(raw) }
        .getOrNull()
        ?.get("sessionId")
        ?.takeIf { it.isTextual }
        ?.asText()

/**
 * A single CDP connection to a lightpanda server, addressed by its **root** WebSocket URL.
 *
 * Chrome's transport (`ChromeImpl`) drives a browser over HTTP (`/json/list`, `PUT /json/new`)
 * and gives every tab its own page socket (`/devtools/page/<id>`). Lightpanda has neither:
 * `/json/new`, `/devtools/page/...` and `/devtools/browser/...` all answer 404, and the only
 * socket is `ws://host:port/`. Page commands on that socket are routed by
 * `Target.attachToTarget(flatten = true)`'s `sessionId`.
 *
 * The socket is a JDK [WebSocket] rather than the base `KtorTransport`:
 *
 * - the base transport classes are `internal` to `pulsar-browser`, so a plugin cannot use
 *   them at compile time (see [BaseChromeBridge]);
 * - a JDK socket needs no coroutine dispatcher, so control commands can block on their
 *   response from whatever thread the backend happens to be on. A `runBlocking` bridge over
 *   a coroutine-based transport deadlocks when it runs on the same dispatcher that has to
 *   deliver the response (observed as `Target.createTarget timed out` during `open`).
 *
 * Control commands (`Target.getTargets`, `Target.createTarget`, `Target.attachToTarget`)
 * issued here use ids far above the range a client library (which starts at 1) would
 * allocate, so the two id spaces never collide on the shared socket.
 */
internal class LightpandaCdpConnection(
    private val browserWebSocketUrl: String,
    private val defaultTimeoutMillis: Long = 20_000,
    /**
     * Test seam for the WebSocket handshake; production leaves it `null` and uses [client].
     * It lets a test drive send serialization and delivery threading with a fake socket.
     */
    private val openSocket: ((URI, WebSocket.Listener) -> CompletableFuture<WebSocket>)? = null,
) : AutoCloseable {
    private companion object {
        /**
         * Control-command ids start here instead of at 1: the same socket also carries
         * `ChromeDevToolsImpl`'s requests, whose ids are allocated from 1 upward.
         */
        const val FIRST_CONTROL_ID = 1_000_000_000L
        const val EVENT_DELIVERY_THREAD_NAME = "lightpanda-cdp-events"
        const val RESPONSE_DELIVERY_THREAD_NAME = "lightpanda-cdp-response"
    }

    private val logger = LoggerFactory.getLogger(LightpandaCdpConnection::class.java)
    private val client: HttpClient = HttpClient.newBuilder().build()
    private val controlIds = AtomicLong(FIRST_CONTROL_ID)
    private val pending = ConcurrentHashMap<Long, CompletableFuture<JsonNode>>()
    private val consumers = CopyOnWriteArrayList<MessageConsumer>()

    /**
     * Serializes writes on the single root WebSocket. A JDK [WebSocket] allows **one**
     * in-flight send and throws `IllegalStateException: Send pending` when a second
     * [WebSocket.sendText] overlaps the first. One lightpanda socket carries page commands,
     * their events and `Target.*` control commands, so concurrent callers used to collide
     * here; the retry then wedged until the client read timeout (interaction tests failed at
     * ~182 s / 360 s). [lastSend] remembers a send that timed out so the next one can wait for
     * it instead of tripping the same `Send pending`; both are guarded by [sendLock].
     */
    private val sendLock = ReentrantLock()
    private var lastSend: CompletableFuture<*>? = null

    /**
     * Runs event-frame consumers off the WebSocket reader thread, in arrival order.
     *
     * Consumers include the devtools dispatcher, whose `accept` completes a deferred and
     * resumes the awaiting coroutine on the calling thread when that coroutine uses
     * `Dispatchers.Unconfined` (Spring MVC suspend controllers do). The resumed tool code can
     * then synchronously wait with `runBlocking` (e.g. `PulsarSessionManager.checkHealthyBlocking`
     * → `driver.healthy()`), so doing this on the reader thread blocks the only reader that
     * could deliver the awaited response. A dedicated delivery thread keeps the reader free.
     */
    private val eventDelivery: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, EVENT_DELIVERY_THREAD_NAME).apply { isDaemon = true }
    }

    /**
     * Runs response-frame consumers on an elastic pool.
     *
     * A resumed coroutine may block its delivery thread in `runBlocking` while waiting for one
     * more CDP response (`checkHealthyBlocking`, `recoverLostDriverLink`). A single delivery
     * thread would then deadlock: the awaited response frame would queue behind the blocked
     * thread. An elastic pool always has another thread to deliver that response from; keeping
     * responses off the ordered event thread cost nothing because each response is matched to
     * its own invocation id and is independent of frame order.
     */
    private val responseDelivery: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, RESPONSE_DELIVERY_THREAD_NAME).apply { isDaemon = true }
    }

    @Volatile
    private var socket: WebSocket? = null

    fun isOpen(): Boolean = socket?.let { !it.isOutputClosed } == true

    /**
     * Open the socket. Idempotent; every later call is a no-op.
     *
     * Throws [ChromeIOException] when the server refuses the upgrade (lightpanda rejects
     * unknown paths and unexpected `Origin` headers), so callers fail loudly instead of
     * driving a dead connection.
     */
    fun connect() {
        if (isOpen()) return
        val listener = Listener()
        val handshake = openSocket?.invoke(URI.create(browserWebSocketUrl), listener)
            ?: client.newWebSocketBuilder().buildAsync(URI.create(browserWebSocketUrl), listener)
        val opened = handshake.get(defaultTimeoutMillis, TimeUnit.MILLISECONDS)
        socket = opened
        sendLock.withLock { lastSend = null }
        opened.request(1)
    }

    /**
     * Attach to [targetId] on this connection and return the CDP session id.
     *
     * The returned id belongs to **this** socket: CDP sessions are connection-scoped, so it
     * cannot be used from another connection (which is why the page transport is built from
     * the same socket, never from `/devtools/page/<id>`).
     */
    fun attach(targetId: String, timeoutMillis: Long = defaultTimeoutMillis): String {
        val result = command(
            "Target.attachToTarget",
            mapOf("targetId" to targetId, "flatten" to true),
            timeoutMillis = timeoutMillis,
        )
        return result.get("sessionId")?.takeIf { it.isTextual }?.asText()
            ?: throw ChromeIOException(
                "Target.attachToTarget returned no sessionId for target '$targetId': $result",
                null,
                isOpen(),
            )
    }

    /** Send [method] and wait for its response. Browser-level unless [sessionId] is given. */
    fun command(
        method: String,
        params: Map<String, Any?> = emptyMap(),
        sessionId: String? = null,
        timeoutMillis: Long = defaultTimeoutMillis,
    ): JsonNode {
        connect()

        val id = controlIds.incrementAndGet()
        val request = CDP_JSON.createObjectNode().apply {
            put("id", id)
            put("method", method)
            set<JsonNode>("params", CDP_JSON.valueToTree(params))
            if (sessionId != null) put("sessionId", sessionId)
        }

        val future = CompletableFuture<JsonNode>()
        pending[id] = future
        try {
            sendBlocking(CDP_JSON.writeValueAsString(request), timeoutMillis)
            val response = try {
                future.get(timeoutMillis, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                throw ChromeIOException("$method timed out after ${timeoutMillis}ms", e, isOpen())
            }
            val error = response.get("error")
            if (error != null && !error.isNull) {
                throw ChromeIOException("$method failed: $error", null, isOpen())
            }
            return response.get("result") ?: CDP_JSON.createObjectNode()
        } finally {
            pending.remove(id)
        }
    }

    /** Browser-level traffic: no `sessionId` on the way out, no session-tagged message back. */
    fun browserTransport(): Transport = FilteredTransport(null)

    /** Page traffic for one target: tags outgoing commands and filters incoming messages. */
    fun sessionTransport(sessionId: String): Transport = FilteredTransport(sessionId)

    override fun close() {
        val current = socket
        socket = null
        val closed = ChromeIOException("CDP connection closed: $browserWebSocketUrl", null, false)
        pending.values.forEach { it.completeExceptionally(closed) }
        pending.clear()
        consumers.clear()
        runCatching { current?.sendClose(WebSocket.NORMAL_CLOSURE, "closing") }
        runCatching { client.close() }
        eventDelivery.shutdown()
        responseDelivery.shutdown()
        sendLock.withLock { lastSend = null }
    }

    private fun dispatch(raw: String) {
        val node = runCatching { CDP_JSON.readTree(raw) }.getOrNull()

        // A control-command response is consumed here; everything else belongs to the
        // client library, including responses to its own (low-numbered) ids.
        val id = node?.get("id")?.takeIf { it.isNumber }?.asLong()
        if (id != null) {
            pending.remove(id)?.let { future ->
                future.complete(node)
                return
            }
        }

        val sessionId = node?.get("sessionId")?.takeIf { it.isTextual }?.asText()
        // A frame with an id that is not ours is a devtools response: deliver it on the
        // elastic pool, since the coroutine it resumes may block its delivery thread in
        // `runBlocking` while waiting for one more response. Event frames keep their order
        // on the single event thread.
        val target = if (id != null) responseDelivery else eventDelivery
        try {
            target.execute { deliverToConsumers(raw, sessionId) }
        } catch (e: RejectedExecutionException) {
            logger.debug("Dropped a CDP frame after the connection closed: {}", e.message)
        }
    }

    private fun deliverToConsumers(raw: String, sessionId: String?) {
        consumers.forEach { consumer ->
            val matches = if (consumer.sessionId == null) {
                sessionId == null
            } else {
                consumer.sessionId == sessionId
            }
            if (matches) {
                // A throwing consumer must not kill the delivery thread and with it every
                // later frame on this connection.
                runCatching { consumer.accept(raw) }
                    .onFailure { logger.debug("A lightpanda CDP consumer failed: {}", it.message) }
            }
        }
    }

    private fun sendBlocking(raw: String, timeoutMillis: Long = defaultTimeoutMillis) {
        // Single outbound choke point: lightpanda compatibility rewrites apply to every frame,
        // whether it is a session command or a browser-level control command. On Windows
        // lightpanda is a WSL shim, so a host path in DOM.setFileInputFiles is unreadable to it
        // until translated to /mnt/<drive>/... (see WslPaths).
        val payload = rewriteDomGetDocumentDepth(WslPaths.rewriteFileInputPaths(raw))
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        sendLock.lock()
        try {
            val target = socket ?: throw ChromeIOException(
                "CDP connection is not open: $browserWebSocketUrl", null, false
            )
            awaitLastSend(deadlineNanos)
            val future = target.sendText(payload, true)
            lastSend = future
            future.get(remainingNanos(deadlineNanos), TimeUnit.NANOSECONDS)
        } catch (e: ChromeIOException) {
            throw e
        } catch (e: Exception) {
            throw ChromeIOException("Failed to send a CDP message to $browserWebSocketUrl: ${e.message}", e, isOpen())
        } finally {
            sendLock.unlock()
        }
    }

    /**
     * Wait for a send that timed out earlier (its future is still in [lastSend]) so the next
     * send does not hit `Send pending`. Bounded by the caller's deadline; a previous send that
     * failed is ignored here so the caller's own send surfaces the real error.
     */
    private fun awaitLastSend(deadlineNanos: Long) {
        val previous = lastSend ?: return
        if (previous.isDone) return
        try {
            previous.get(remainingNanos(deadlineNanos), TimeUnit.NANOSECONDS)
        } catch (e: TimeoutException) {
            throw ChromeIOException(
                "Timed out waiting for the previous CDP send to $browserWebSocketUrl to finish",
                e,
                isOpen(),
            )
        } catch (e: Exception) {
            // The previous send failed; try this send and let it report its own failure.
        }
    }

    private fun remainingNanos(deadlineNanos: Long): Long =
        (deadlineNanos - System.nanoTime()).coerceAtLeast(0L)

    private fun sendWithSession(raw: String, sessionId: String?) {
        sendBlocking(if (sessionId == null) raw else injectSessionId(raw, sessionId))
    }

    private inner class Listener : WebSocket.Listener {
        private val partial = StringBuilder()

        override fun onOpen(webSocket: WebSocket) {
            webSocket.request(1)
        }

        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            partial.append(data)
            if (last) {
                val raw = partial.toString()
                partial.setLength(0)
                dispatch(raw)
            }
            webSocket.request(1)
            return null
        }

        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
            socket = null
            return null
        }

        override fun onError(webSocket: WebSocket, error: Throwable) {
            socket = null
        }
    }

    private inner class FilteredTransport(private val sessionId: String?) : Transport {
        override val isOpen: Boolean get() = this@LightpandaCdpConnection.isOpen()

        override fun connect(uri: URI) {
            // Wrappers share the owning connection; a second socket would lose the CDP session.
            connect()
        }

        override suspend fun send(message: String) = sendWithSession(message, sessionId)

        override fun addMessageHandler(consumer: Consumer<String>) {
            consumers += MessageConsumer(sessionId, consumer)
        }

        override fun close() {
            // The owning connection closes the socket; a wrapper must never do it.
        }
    }

    private class MessageConsumer(val sessionId: String?, val consumer: Consumer<String>) :
        Consumer<String> {
        override fun accept(message: String) = consumer.accept(message)
    }
}
