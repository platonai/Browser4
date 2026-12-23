package ai.platon.pulsar.browser.compat.patch.moli

import ai.platon.pulsar.chrome.Transport
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

/**
 * A [Transport] that keeps the Browser4 runtime reachable on moli by routing runtime-dependent
 * evaluations into the isolated world the runtime was injected into.
 *
 * See [MoliRuntimeInjectionPatch] for the defect this repairs and for the routing rules. The
 * transport additionally owns the runtime state the rules need:
 *
 * - the isolated world's context id, resolved lazily per document with `Page.getFrameTree` +
 *   `Page.createIsolatedWorld` (idempotent per frame + world name, so it reuses the world the
 *   base library already created and never duplicates a runtime);
 * - the runtime installation script observed on the wire, kept as the re-injection payload for
 *   a world whose injection was lost;
 * - a document counter driven by main-frame `Page.frameNavigated`, invalidating both at once.
 *
 * Everything here is bounded and non-fatal: a probe that times out, a world that cannot be
 * resolved or an engine that rejects the re-injection leaves the frame untouched (the caller
 * then behaves exactly as it does today) and never fails the session. Probe replies are owned by
 * this transport and are not forwarded to the session dispatcher, so the base library never sees
 * request ids it did not issue.
 *
 * **Status on the current dependency set.** The base library's `JsHandler` now evaluates every
 * runtime-dependent expression with the isolated world's `contextId`, so a real swarm run never
 * enters the routing branch: a full 160-page moli batch produced 0 routing lines and 0
 * `ReferenceError`s (2026-12-22), while the pre-rebuild bundle produced 7 680 of them and timed
 * out at 60 rounds per attempt. This layer is therefore a defensive net for degraded combinations
 * — an older base, or a driver bound before the runtime world was registered — not the fix for
 * the current tree. Because the product path no longer reaches it, the repair is driven directly
 * by [MoliRuntimeInjectionTransportTest]; that test is what fails if a dependency change drops the
 * `contextId` again.
 *
 * @param delegate the transport that owns the real connection; commands and frames are passed
 *   through it unchanged apart from the routing described above
 */
internal class MoliRuntimeInjectionTransport(
    private val delegate: Transport,
) : Transport {

    private companion object {
        /**
         * Request ids for the probes issued here start above any id the session allocates, so a
         * reply can never be delivered to a session request by mistake.
         */
        const val REQUEST_ID_BASE = 1_000_000_000

        /** How long to wait for a probe/re-injection reply before giving up on this call. */
        const val REPLY_TIMEOUT_MILLIS = 5_000L

        const val PROBE_EXPRESSION = "typeof(window.__pulsar_utils__)"
        const val PROBE_READY_VALUE = "function"
    }

    private val logger = LoggerFactory.getLogger(MoliRuntimeInjectionTransport::class.java)

    private val mapper = ObjectMapper()

    /** Serializes sends: moli rejects a second `send` while one is in flight. */
    private val sendMutex = Mutex()

    private val nextRequestId = AtomicInteger(REQUEST_ID_BASE)

    /** Replies to the probes issued here, keyed by request id. */
    private val pendingReplies = ConcurrentHashMap<Int, CompletableDeferred<String>>()

    private val consumers = CopyOnWriteArrayList<Consumer<String>>()

    private val closed = AtomicBoolean()

    private val missingWorldWarned = AtomicBoolean()

    /** Guards the one-time routing line that makes this repair observable in the log. */
    private val routedOnce = AtomicBoolean()

    /** The runtime installation script last seen on the wire. */
    @Volatile
    private var runtimeScript: String? = null

    /** Increments on every main-frame commit; the isolated world is gone at each new document. */
    @Volatile
    private var documentGeneration = 0

    /** The generation whose isolated world was already probed (and re-injected when needed). */
    @Volatile
    private var preparedGeneration = -1

    /** The isolated world's context id; cleared on every new document. */
    @Volatile
    private var runtimeContextId: Int? = null

    override val isOpen: Boolean get() = !closed.get() && delegate.isOpen

    override fun connect(uri: URI) = delegate.connect(uri)

    override suspend fun send(message: String) {
        if (closed.get()) {
            return
        }
        rememberRuntimeScript(message)

        if (!MoliRuntimeInjectionPatch.needsWorldRouting(message)) {
            sendMutex.withLock { delegate.send(message) }
            return
        }

        sendMutex.withLock {
            val contextId = prepareRuntimeWorld()
            if (contextId == null) {
                if (missingWorldWarned.compareAndSet(false, true)) {
                    logger.warn(
                        "moli did not expose the Browser4 isolated world ({}); runtime-dependent " +
                            "evaluations stay in the main world and will fail with " +
                            "ReferenceError until the world exists",
                        MoliRuntimeInjectionPatch.RUNTIME_WORLD_NAME
                    )
                }
                delegate.send(message)
                return
            }
            delegate.send(MoliRuntimeInjectionPatch.withContextId(message, contextId))
            if (routedOnce.compareAndSet(false, true)) {
                // One line per tab, so the repair is visible in the log instead of being
                // inferable only from the absence of ReferenceErrors.
                logger.info(
                    "moli resolves a runtime-dependent Runtime.evaluate without contextId in the " +
                        "main world; routing it into the Browser4 isolated world {} | tab repair",
                    contextId
                )
            }
        }
    }

    @Synchronized
    override fun addMessageHandler(consumer: Consumer<String>) {
        consumers.add(consumer)
        if (consumers.size == 1) {
            delegate.addMessageHandler(Consumer { onFrame(it) })
        }
    }

    override suspend fun reconnect(): Boolean = delegate.reconnect()

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            pendingReplies.values.forEach { runCatching { it.cancel() } }
            pendingReplies.clear()
            runCatching { delegate.close() }
        }
    }

    /** Correlate a probe reply, learn the document lifecycle, then forward the frame. */
    private fun onFrame(raw: String) {
        if (correlateReply(raw)) {
            return
        }
        if (MoliRuntimeInjectionPatch.startsNewDocument(raw)) {
            documentGeneration++
            runtimeContextId = null
        }
        consumers.forEach { runCatching { it.accept(raw) } }
    }

    /** Complete the pending probe for [raw] and report whether the frame was ours. */
    private fun correlateReply(raw: String): Boolean {
        if (pendingReplies.isEmpty()) {
            return false
        }
        val id = runCatching { mapper.readTree(raw) }.getOrNull()
            ?.path("id")
            ?.takeIf { it.isNumber }
            ?.asInt() ?: return false
        val reply = pendingReplies.remove(id) ?: return false
        reply.complete(raw)
        return true
    }

    private fun rememberRuntimeScript(message: String) {
        val script = MoliRuntimeInjectionPatch.runtimeScriptOf(message) ?: return
        runtimeScript = script
    }

    /**
     * Resolve the isolated world for the current document, probe it once and re-inject the
     * runtime when the probe reports it missing.
     *
     * @return the context id to route the current command into, or null when no world could be
     *   resolved (the caller must then send the command unchanged)
     */
    private suspend fun prepareRuntimeWorld(): Int? {
        val generation = documentGeneration
        val contextId = runtimeContextId ?: resolveIsolatedWorld() ?: return null
        runtimeContextId = contextId

        if (preparedGeneration == generation) {
            return contextId
        }
        if (probe(contextId)) {
            preparedGeneration = generation
            return contextId
        }

        val script = runtimeScript
        if (script.isNullOrBlank()) {
            // Nothing to re-inject yet: the base library may not have injected on this driver at
            // all. Route the command anyway so the next call, after the runtime arrives, works.
            return contextId
        }

        if (inject(script, contextId) && probe(contextId)) {
            logger.info(
                "Re-injected the Browser4 runtime ({} chars) into moli isolated world {}: " +
                    "the world was empty for this document",
                script.length, contextId
            )
            preparedGeneration = generation
        } else {
            logger.warn(
                "The Browser4 runtime could not be restored in moli isolated world {}; " +
                    "runtime-dependent evaluations may fail until the next navigation",
                contextId
            )
        }
        return contextId
    }

    private suspend fun resolveIsolatedWorld(): Int? {
        val frameTree = exchange("Page.getFrameTree", mapper.createObjectNode()) ?: return null
        val frameId = MoliRuntimeInjectionPatch.mainFrameIdOfFrameTree(frameTree) ?: return null
        val params = mapper.createObjectNode().apply {
            put("frameId", frameId)
            put("worldName", MoliRuntimeInjectionPatch.RUNTIME_WORLD_NAME)
            // The CDP parameter is misspelled in the protocol itself.
            put("grantUniveralAccess", true)
        }
        val reply = exchange("Page.createIsolatedWorld", params) ?: return null
        return MoliRuntimeInjectionPatch.contextIdOfCreateWorldReply(reply)
    }

    private suspend fun probe(contextId: Int): Boolean {
        val params = mapper.createObjectNode().apply {
            put("expression", PROBE_EXPRESSION)
            put("contextId", contextId)
            put("returnByValue", true)
            put("awaitPromise", true)
        }
        val reply = exchange("Runtime.evaluate", params) ?: return false
        return MoliRuntimeInjectionPatch.valueOfEvaluateReply(reply) == PROBE_READY_VALUE
    }

    private suspend fun inject(script: String, contextId: Int): Boolean {
        val params = mapper.createObjectNode().apply {
            put("expression", script)
            put("contextId", contextId)
            put("returnByValue", true)
            put("awaitPromise", true)
        }
        val reply = exchange("Runtime.evaluate", params) ?: return false
        val frame = runCatching { mapper.readTree(reply) }.getOrNull() ?: return false
        return !frame.path("error").isObject && !frame.path("result").path("exceptionDetails").isObject
    }

    /**
     * Send [method] on the underlying transport and return its raw reply.
     *
     * The caller holds [sendMutex]; this method bypasses [send] deliberately so a probe can never
     * recurse into the routing logic that issued it.
     */
    private suspend fun exchange(method: String, params: JsonNode): String? {
        val id = nextRequestId.incrementAndGet()
        val reply = CompletableDeferred<String>()
        pendingReplies[id] = reply
        val frame = mapper.createObjectNode().apply {
            put("id", id)
            put("method", method)
            set<JsonNode>("params", params)
        }
        return try {
            delegate.send(mapper.writeValueAsString(frame))
            withTimeout(REPLY_TIMEOUT_MILLIS) { reply.await() }
        } catch (e: Exception) {
            logger.debug("moli runtime probe '{}' did not complete | {}", method, e.message)
            null
        } finally {
            pendingReplies.remove(id)
        }
    }
}
