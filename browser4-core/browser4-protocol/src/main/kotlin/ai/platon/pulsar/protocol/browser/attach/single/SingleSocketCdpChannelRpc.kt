package ai.platon.pulsar.protocol.browser.attach.single

import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.util.ChromeIOException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer

/**
 * Minimal request/response CDP client over one browser channel of a [SingleSocketCdpMux].
 *
 * Discovery, liveness and the flattened attach handshake (`Target.attachToTarget`) all have to
 * run before any `ChromeDevToolsImpl` exists — this class is that pre-devtools client. It adds
 * nothing but id correlation; domain proxies and event listeners belong to the devtools session.
 */
internal class SingleSocketCdpChannelRpc(
    private val channel: Transport,
    private val url: String,
    private val defaultTimeoutMillis: Long = 10_000,
) : AutoCloseable {

    private val logger = LoggerFactory.getLogger(SingleSocketCdpChannelRpc::class.java)
    private val ids = AtomicLong()
    private val pending = ConcurrentHashMap<Long, CompletableFuture<JsonNode>>()
    private val closed = AtomicBoolean()

    init {
        channel.addMessageHandler(Consumer { text -> onMessage(text) })
    }

    val isOpen: Boolean get() = !closed.get() && channel.isOpen

    /**
     * Send one CDP command and wait for its reply.
     *
     * @throws ChromeIOException when the channel is closed, the reply does not arrive in time,
     *   or CDP returns an `error` object
     */
    fun command(
        method: String,
        params: Map<String, Any?> = emptyMap(),
        timeoutMillis: Long = defaultTimeoutMillis,
    ): JsonNode {
        if (!isOpen) {
            throw ChromeIOException("CDP session channel is not open | $method | $url", null, false)
        }

        val id = ids.incrementAndGet()
        val future = CompletableFuture<JsonNode>()
        pending[id] = future
        val payload = MAPPER.writeValueAsString(mapOf("id" to id, "method" to method, "params" to params))

        try {
            // Run the send on the caller's blocking event loop, not on Dispatchers.IO: this
            // method is invoked from coroutine workers that hold the browser-manager monitor,
            // and during a swarm startup dozens of sibling workers block on that monitor.
            // Dispatching the send to the same scheduler then starves/never resumes (observed as
            // a hung moli swarm: every worker BLOCKED on DefaultBrowserManager, the creator
            // parked in runBlocking(Dispatchers.IO)). JdkWebSocketTransport needs no dispatcher
            // and never suspends — it serializes on a plain monitor around a bounded blocking
            // send — so the inline event loop runs the send to completion on this thread and no
            // other worker is required to make progress.
            runBlocking { channel.send(payload) }
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw ChromeIOException("Timed out waiting for $method | $url", e, isOpen)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ChromeIOException("Interrupted waiting for $method | $url", e, isOpen)
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause ?: e
            throw ChromeIOException("$method failed: ${cause.message} | $url", cause, isOpen)
        } finally {
            pending.remove(id)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            pending.values.forEach {
                it.completeExceptionally(ChromeIOException("CDP session closed | $url"))
            }
            pending.clear()
            runCatching { channel.close() }
                .onFailure { logger.debug("Failed to close the CDP session channel | {} | {}", url, it.message) }
        }
    }

    private fun onMessage(text: String) {
        val node = runCatching { MAPPER.readTree(text) }.getOrNull() ?: return
        val id = node.get("id")?.takeIf { it.isNumber }?.asLong() ?: return
        val future = pending.remove(id) ?: return

        val error = node.get("error")
        if (error != null && !error.isNull) {
            val code = error.get("code")?.asLong() ?: 0
            val message = error.get("message")?.asText() ?: "unknown CDP error"
            future.completeExceptionally(ChromeIOException("CDP error $code: $message | $url"))
        } else {
            future.complete(node.get("result") ?: MAPPER.createObjectNode())
        }
    }

    companion object {
        private val MAPPER = ObjectMapper()
    }
}