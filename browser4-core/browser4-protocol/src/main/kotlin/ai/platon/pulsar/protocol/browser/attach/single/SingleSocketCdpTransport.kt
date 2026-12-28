package ai.platon.pulsar.protocol.browser.attach.single

import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.util.ChromeIOException
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * Opens the physical socket of a [SingleSocketCdpMux].
 *
 * Extracted as a seam so the multiplexer and the service can be exercised in unit tests over an
 * in-memory transport: production always uses [JdkWebSocketTransport].
 */
fun interface SingleSocketTransportFactory {
    fun create(uri: URI): Transport
}

/** The production factory: one plain WebSocket, no coroutine dispatcher involved. */
object JdkWebSocketTransportFactory : SingleSocketTransportFactory {
    override fun create(uri: URI): Transport = JdkWebSocketTransport(uri)
}

/**
 * A [Transport] over one JDK [WebSocket], used by the single-socket CDP transport.
 *
 * Why the JDK client instead of the base library's Ktor transport:
 *
 * - the base transport classes are `internal` to `pulsar-browser`, so Browser4 code cannot use
 *   them at compile time (the devtools session itself is still built through
 *   [SingleSocketDevToolsBridge]);
 * - a JDK socket needs no coroutine dispatcher, so control commands such as
 *   `Target.attachToTarget` can block on their response from whatever thread the backend happens
 *   to be on. A `runBlocking` bridge over a coroutine-based transport deadlocks when it runs on
 *   the same dispatcher that has to deliver the response (observed as
 *   `Target.createTarget timed out` in the lightpanda plugin).
 *
 * A transport owns exactly one message consumer slot — the mux registers the only one.
 */
internal class JdkWebSocketTransport(
    private val uri: URI,
    private val connectTimeoutMillis: Long = 20_000,
    private val sendTimeoutMillis: Long = 20_000,
) : Transport {

    private companion object {
        val logger = LoggerFactory.getLogger(JdkWebSocketTransport::class.java)
    }

    /** Test seam: drive an already-connected socket without a handshake. */
    internal constructor(uri: URI, socket: WebSocket, sendTimeoutMillis: Long = 20_000) : this(
        uri, 20_000, sendTimeoutMillis
    ) {
        this.socket = socket
    }

    private val client: HttpClient = HttpClient.newBuilder().build()
    private val consumers = CopyOnWriteArrayList<Consumer<String>>()
    private val closed = AtomicBoolean()

    /**
     * The JDK WebSocket allows only one outstanding send: a concurrent `sendText` throws
     * `IllegalStateException: Send pending`. Every tab of a single-socket browser shares this
     * socket, so under concurrent page loads (e.g. 8 tabs per moli process) a raw `sendText`
     * randomly fails, and the failed health check then retires healthy drivers. Serialize the
     * sends; the wire protocol is already one request stream.
     *
     * A plain monitor (not a kotlinx Mutex): every caller of [send] reaches it from a blocking
     * bridge (`runBlocking`) and the body itself blocks in `get(timeout)`. A suspending mutex
     * parked those bridges without any thread or holder to show in a thread dump when the
     * browser-manager monitor was contended during a moli swarm startup; a monitor blocks the
     * caller visibly and can never outlive the 20 s send timeout.
     */
    private val sendLock = Any()

    @Volatile
    private var socket: WebSocket? = null

    override val isOpen: Boolean
        get() = socket?.let { !it.isOutputClosed } == true

    /**
     * Open the socket. Idempotent.
     *
     * @throws ChromeIOException when the upgrade is refused or times out, so the caller fails
     *   with the endpoint in the message instead of driving a dead connection.
     */
    override fun connect(uri: URI) {
        if (isOpen || closed.get()) {
            return
        }
        val listener = Listener()
        val opened = try {
            client.newWebSocketBuilder()
                .buildAsync(uri, listener)
                .get(connectTimeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            throw ChromeIOException(
                "CDP WebSocket handshake failed | $uri | ${e.message ?: e.javaClass.simpleName}",
                e,
                false,
            )
        }
        socket = opened
        opened.request(1)
    }

    override suspend fun send(message: String) {
        val target = socket ?: throw ChromeIOException(
            "CDP WebSocket is not open | $uri", null, false
        )
        try {
            synchronized(sendLock) {
                target.sendText(message, true).get(sendTimeoutMillis, TimeUnit.MILLISECONDS)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Waiting for the send lock is a cancellation point; cancellation is not an I/O failure.
            throw e
        } catch (e: Exception) {
            throw ChromeIOException(
                "Failed to send a CDP message | $uri | ${e.message ?: e.javaClass.simpleName}",
                e,
                isOpen,
            )
        }
    }

    override fun addMessageHandler(consumer: Consumer<String>) {
        consumers.addIfAbsent(consumer)
    }

    /**
     * Re-open the socket after it was lost.
     *
     * A reconnected socket is a new browser connection: every flattened session belongs to the
     * old one, so the mux drops them and callers re-list/re-attach (see
     * [SingleSocketCdpMux.reconnect]).
     */
    override suspend fun reconnect(): Boolean {
        if (closed.get()) {
            return false
        }
        runCatching { socket?.abort() }
        socket = null
        return runCatching {
            connect(uri)
            isOpen
        }.onFailure {
            logger.debug("Failed to reconnect the CDP WebSocket | {} | {}", uri, it.message)
        }.getOrDefault(false)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        val current = socket
        socket = null
        consumers.clear()
        runCatching { current?.sendClose(WebSocket.NORMAL_CLOSURE, "closing") }
        runCatching { client.close() }
    }

    override fun toString(): String = "JdkWebSocketTransport($uri, open=$isOpen)"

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
                for (consumer in consumers) {
                    runCatching { consumer.accept(raw) }
                        .onFailure { logger.debug("CDP frame consumer failed | {} | {}", uri, it.message) }
                }
            }
            webSocket.request(1)
            return null
        }

        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
            if (socket === webSocket) {
                socket = null
                // 一条丢掉的 CDP 连接会让整个会话被判死（非 Chromium 引擎尤其致命：进程还活着、
                // 还占着 profile 锁），而关闭原因只有这里知道。按 INFO 记录一次，不是噪声。
                logger.info("CDP WebSocket closed | {} | status={} reason={}", uri, statusCode, reason)
            }
            return null
        }

        override fun onError(webSocket: WebSocket, error: Throwable) {
            if (socket === webSocket) {
                socket = null
                logger.info("CDP WebSocket failed | {} | {}", uri, error.message)
            } else {
                logger.debug("CDP WebSocket error on a stale socket | {} | {}", uri, error.message)
            }
        }
    }
}