package ai.platon.pulsar.protocol.browser.attach.single

import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.util.ChromeIOException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.slf4j.LoggerFactory
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer

/**
 * Multiplexes several logical CDP sessions over one browser-level WebSocket.
 *
 * A flattened CDP session (`Target.attachToTarget` with `flatten = true`) belongs to the
 * connection that attached it, and a hosted provider may publish **no** page sockets at all.
 * Every tab of such a provider therefore has to share the same socket, while each tab still has
 * its own `ChromeDevToolsImpl` and its own request id space:
 *
 * ```text
 * transport (one socket)
 *    └── connection (one inbound loop)
 *          └── mux
 *                ├── id: global request id → (channel, original id)
 *                ├── sessionId → session channel
 *                └── primary browser channel (no sessionId)
 * ```
 *
 * Routing rules (mirrors the base library's flattened transport):
 * - a frame with `id` is a response, routed to the channel that owns the global id;
 * - a frame with `method` and a `sessionId` is a session event, delivered to that session only;
 * - a frame with `method` and no `sessionId` is a browser event, delivered to the **primary**
 *   browser channel only — never broadcast to every tab;
 * - `Target.detachedFromTarget` closes the named session and fails its pending requests
 *   immediately instead of letting them hit the read timeout.
 *
 * @param transport the physical browser-level socket
 * @param ownsTransport when `true`, [close] also closes [transport]
 */
internal class SingleSocketCdpMux(
    private val transport: Transport,
    private val ownsTransport: Boolean = false,
    private val name: String = "cdp-single",
) : AutoCloseable {

    private companion object {
        const val ID_PROPERTY = "id"
        const val METHOD_PROPERTY = "method"
        const val PARAMS_PROPERTY = "params"
        const val SESSION_ID_PROPERTY = "sessionId"
        const val ERROR_PROPERTY = "error"
        const val DETACHED_FROM_TARGET = "Target.detachedFromTarget"

        /** The CDP "server error" code; callers treat it as a failed invocation. */
        const val SESSION_LOST_ERROR_CODE = -32000

        /**
         * How long a sent request may stay unanswered before the next send prunes it.
         *
         * The devtools client has its own timeout and never tells the mux to forget a request,
         * so a response lost while the socket stays open would otherwise pin the entry (and its
         * channel) forever.
         */
        const val PENDING_TTL_MS = 10 * 60 * 1000L
    }

    private data class PendingRequest(
        val channel: SingleSocketSessionChannel,
        val originalId: Long,
        val createdAt: Long = System.currentTimeMillis(),
    )

    private val logger = LoggerFactory.getLogger(SingleSocketCdpMux::class.java)
    private val mapper = ObjectMapper()
    private val ids = AtomicLong()
    private val pending = ConcurrentHashMap<Long, PendingRequest>()
    private val sessions = ConcurrentHashMap<String, SingleSocketSessionChannel>()
    private val browserChannels = CopyOnWriteArrayList<SingleSocketSessionChannel>()
    private val closed = AtomicBoolean()
    private val droppedFrames = AtomicLong()

    @Volatile
    private var primaryBrowserChannel: SingleSocketSessionChannel? = null

    init {
        transport.addMessageHandler(Consumer { text -> onFrame(text) })
    }

    val isOpen: Boolean get() = !closed.get() && transport.isOpen

    /** Frames dropped because their target channel was unknown; exposed for diagnostics/tests. */
    val droppedFrameCount: Long get() = droppedFrames.get()

    /** Sessions currently attached through this mux. */
    val attachedSessionIds: Set<String> get() = sessions.keys.toSet()

    /**
     * Create a browser-level view of the connection.
     *
     * Several `ChromeDevToolsImpl` instances may hold a view; only the primary view receives
     * browser events, so `Target.targetCreated` is not duplicated per tab. Any view can still
     * send `Target.*` commands.
     *
     * @param control a control-RPC view (version/discovery/attach) must not become primary: it
     *   drops events without an `id`, so if it were elected primary every devtools client would
     *   silently stop receiving browser-level events. Control views are not registered for
     *   event delivery at all — their responses are routed by request id.
     */
    fun browserChannel(control: Boolean = false): SingleSocketSessionChannel {
        val channel = SingleSocketSessionChannel(this, null)
        if (!control) {
            browserChannels.add(channel)
            if (primaryBrowserChannel == null || primaryBrowserChannel?.isOpen != true) {
                primaryBrowserChannel = channel
            }
        }
        return channel
    }

    /** The session channel for [sessionId], creating it on first use. */
    fun sessionChannel(sessionId: String): SingleSocketSessionChannel =
        sessions.computeIfAbsent(sessionId) { SingleSocketSessionChannel(this, sessionId) }

    /** Remove [channel] from the mux without touching the shared connection. */
    fun detach(channel: SingleSocketSessionChannel) {
        if (channel.sessionId != null) {
            sessions.remove(channel.sessionId, channel)
            failPendingOf(channel, "The CDP session channel was closed")
            return
        }
        browserChannels.remove(channel)
        if (primaryBrowserChannel === channel) {
            primaryBrowserChannel = browserChannels.firstOrNull { it.isOpen }
        }
    }

    /**
     * Send [message] on behalf of [channel].
     *
     * The request id is rewritten into the connection's global id space and recorded against
     * the channel; a session channel additionally carries its `sessionId`.
     */
    suspend fun send(channel: SingleSocketSessionChannel, message: String) {
        pruneStalePending()
        val node = runCatching { mapper.readTree(message) }.getOrNull()
        if (node !is ObjectNode) {
            // Not a JSON object: nothing to rewrite, forward as-is.
            connectionSend(message)
            return
        }

        val originalId = node.get(ID_PROPERTY)?.takeIf { it.isNumber }?.asLong()
        if (originalId == null) {
            channel.sessionId?.let { node.put(SESSION_ID_PROPERTY, it) }
            connectionSend(node.toString())
            return
        }

        val globalId = ids.incrementAndGet()
        pending[globalId] = PendingRequest(channel, originalId)
        node.put(ID_PROPERTY, globalId)
        channel.sessionId?.let { node.put(SESSION_ID_PROPERTY, it) }
        try {
            connectionSend(node.toString())
        } catch (e: Throwable) {
            pending.remove(globalId)
            throw e
        }
    }

    /**
     * Forget requests whose response never arrived while the socket stayed open.
     *
     * The devtools client times out on its own and has no way to cancel a request in the mux, so
     * this keeps [pending] bounded on a long-lived connection.
     */
    private fun pruneStalePending() {
        val cutoff = System.currentTimeMillis() - PENDING_TTL_MS
        pending.entries.removeIf { it.value.createdAt < cutoff }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        failAllPending("The CDP connection is closed")
        detachAllSessions()
        browserChannels.forEach { it.markDetached() }
        browserChannels.clear()
        primaryBrowserChannel = null
        if (ownsTransport) {
            runCatching { transport.close() }
                .onFailure { logger.debug("Failed to close the CDP transport | {} | {}", name, it.message) }
        }
    }

    override fun toString(): String =
        "SingleSocketCdpMux($name, open=$isOpen, sessions=${sessions.size}, pending=${pending.size})"

    private suspend fun connectionSend(message: String) {
        if (closed.get() || !transport.isOpen) {
            throw ChromeIOException("The CDP connection is not open | $name", null, false)
        }
        transport.send(message)
    }

    private fun onFrame(text: String) {
        if (closed.get()) {
            return
        }
        val node = runCatching { mapper.readTree(text) }.getOrNull() ?: return
        val method = node.get(METHOD_PROPERTY)
        if (method != null && method.isTextual) {
            onEvent(method.asText(), node)
            return
        }

        val idNode = node.get(ID_PROPERTY)
        if (idNode != null && idNode.isNumber) {
            onResponse(idNode.asLong(), node)
            return
        }

        droppedFrames.incrementAndGet()
        logger.debug("Dropped an unroutable CDP frame | {} | {}", name, text.take(200))
    }

    private fun onResponse(globalId: Long, node: JsonNode) {
        val request = pending.remove(globalId)
        if (request == null) {
            droppedFrames.incrementAndGet()
            logger.debug("Dropped a response with an unknown id #{} | {}", globalId, name)
            return
        }

        val rewritten = (node as? ObjectNode)?.deepCopy()
        if (rewritten == null) {
            droppedFrames.incrementAndGet()
            logger.debug("Dropped a non-object response for id #{} | {}", globalId, name)
            return
        }
        rewritten.put(ID_PROPERTY, request.originalId)
        request.channel.deliver(rewritten.toString())
    }

    private fun onEvent(method: String, node: JsonNode) {
        val sessionId = node.get(SESSION_ID_PROPERTY)?.takeIf { it.isTextual }?.asText()

        if (method == DETACHED_FROM_TARGET) {
            val detached = node.get(PARAMS_PROPERTY)
                ?.get(SESSION_ID_PROPERTY)?.takeIf { it.isTextual }?.asText()
                ?: sessionId
            if (detached != null) {
                failSession(detached, "The target was detached from the browser")
            }
        }

        if (sessionId != null) {
            val channel = sessions[sessionId]
            if (channel == null) {
                droppedFrames.incrementAndGet()
                logger.debug("Dropped an event for an unknown session | {} | {} | {}", method, sessionId, name)
                return
            }
            channel.deliver(node.toString())
            return
        }

        val target = primaryBrowserChannel?.takeIf { it.isOpen }
            ?: browserChannels.firstOrNull { it.isOpen }
        if (target == null) {
            droppedFrames.incrementAndGet()
            logger.debug("Dropped a browser event without a browser channel | {} | {}", method, name)
            return
        }
        if (target !== primaryBrowserChannel) {
            primaryBrowserChannel = target
        }
        target.deliver(node.toString())
    }

    /**
     * Close [sessionId] and fail every request still waiting on it, so callers see a clear
     * "session lost" error immediately instead of a read timeout.
     */
    private fun failSession(sessionId: String, reason: String) {
        val channel = sessions.remove(sessionId) ?: return
        failPendingOf(channel, reason)
        channel.markDetached()
    }

    private fun failAllPending(reason: String) {
        pending.values.map { it.channel }.toSet().forEach { failPendingOf(it, reason) }
        pending.clear()
    }

    private fun detachAllSessions() {
        sessions.values.forEach { it.markDetached() }
        sessions.clear()
    }

    private fun failPendingOf(channel: SingleSocketSessionChannel, reason: String) {
        val owned = pending.entries.filter { it.value.channel === channel }
        for ((globalId, request) in owned) {
            if (!pending.remove(globalId, request)) {
                continue
            }
            val error = mapper.createObjectNode()
            error.put(ID_PROPERTY, request.originalId)
            val body = error.putObject(ERROR_PROPERTY)
            body.put("code", SESSION_LOST_ERROR_CODE)
            body.put("message", reason)
            channel.deliver(error.toString())
        }
    }
}

/**
 * A logical CDP channel on top of one [SingleSocketCdpMux].
 *
 * A channel behaves like a [Transport] but only sees its own frames:
 * - [send] delegates to the mux, which rewrites the request id and adds the channel's
 *   `sessionId` (session channels only);
 * - [addMessageHandler] consumers receive only responses addressed to this channel and events
 *   carrying this channel's `sessionId`;
 * - [close] detaches the channel without killing the shared connection, so one tab closing does
 *   not break its siblings.
 *
 * A channel with a `null` [sessionId] is a browser-level view: it sends `Target.*` commands and
 * (when primary) receives browser events.
 */
internal class SingleSocketSessionChannel(
    private val mux: SingleSocketCdpMux,
    val sessionId: String?,
) : Transport {

    private val consumers = CopyOnWriteArrayList<Consumer<String>>()
    private val closed = AtomicBoolean(false)

    /** 本通道的帧投递线程（见 [deliver]）：守护线程，通道关闭即结束。 */
    private val delivery: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "cdp-deliver-${sessionId ?: "browser"}").apply { isDaemon = true }
    }

    override val isOpen: Boolean get() = !closed.get() && mux.isOpen

    /** True once this channel was detached locally or by the browser. */
    val isClosed: Boolean get() = closed.get()

    override fun connect(uri: URI) {
        throw UnsupportedOperationException("A session channel reuses the connection of its mux")
    }

    override suspend fun send(message: String) {
        if (!isOpen) {
            throw ChromeIOException("The CDP session channel is closed | session=$sessionId")
        }
        mux.send(this, message)
    }

    override fun addMessageHandler(consumer: Consumer<String>) {
        consumers.addIfAbsent(consumer)
    }

    /**
     * A flattened session cannot survive a reconnect: it is bound to the socket that attached
     * it and the browser drops it when that socket closes. Nor may one tab's reconnect attempt
     * tear down its siblings, so the reconnect is always false here — a lost connection is
     * recovered by re-attaching the session, not by rebuilding the shared socket underneath the
     * other tabs' drivers.
     */
    override suspend fun reconnect(): Boolean = false

    override fun close() {
        if (closed.get()) {
            return
        }
        // Detach first: the mux may still deliver "session lost" errors for this channel's
        // pending requests, which closes their futures instead of leaving them to time out.
        mux.detach(this)
        closed.set(true)
        // 排空而不是丢弃：`detach` 会把在飞请求以错误帧的形式投递过来（见
        // closingChannelFailsPendingRequests），把它们留在等待状态就等于让调用方等到超时。
        delivery.shutdown()
    }

    /** Mark the channel closed without calling back into the mux (the mux already detaches it). */
    fun markDetached() {
        closed.set(true)
        delivery.shutdown()
    }

    /**
     * 把一帧交给本通道自己的投递线程，而不是在 WebSocket 读线程上直接调用消费者。
     *
     * 消费者里有 devtools 的响应分发器：它用 `CompletableDeferred.complete` 唤醒等待中的协程，
     * 而协程会在**当前线程**恢复（`resumeUnconfined`）。一旦该协程接着调用被同步保护的方法
     * （`PulsarBrowser.healthy()` → `Browser.getVersion`），它就会在 WebSocket 读线程上等一个
     * 只有这个读线程才能送来的响应——自死锁。现场证据（线程转储）：
     *
     * ```
     * "HttpClient-2-Worker-2" ... BLOCKED
     *   at PulsarBrowser.healthy
     *   at PulsarSessionManager.recoverLostDriverLink
     *   at MCPToolController.executeAgentToolText      <- batch 步骤
     *   at EventDispatcher.accept                      <- 协程在读线程上恢复
     *   at SingleSocketSessionChannel.deliver
     *   at WebSocketImpl$ReceiveTask.run
     * ```
     *
     * 独立投递线程只让"慢消费者"堵住自己这条通道，读线程继续解析和路由其它通道的帧；顺序仍由
     * 单线程保证（响应与事件的相对顺序不变）。
     */
    fun deliver(text: String) {
        if (closed.get()) {
            return
        }
        runCatching {
            delivery.execute {
                for (consumer in consumers) {
                    runCatching { consumer.accept(text) }
                }
            }
        }
    }

    override fun toString(): String =
        "SingleSocketSessionChannel(session=${sessionId ?: "browser"}, open=$isOpen)"
}