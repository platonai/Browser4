package ai.platon.pulsar.browser.compat.patch.moli

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode

/**
 * Routing rules that keep the Browser4 runtime (`__pulsar_utils__`) reachable on moli.
 *
 * The runtime is injected into an isolated world only (`IsolatedWorldManager`); the base
 * library's `JsHandler` therefore evaluates every runtime-dependent expression with the
 * isolated world's `contextId`. When that lookup yields no context — a driver bound to a
 * pooled `tab-new` target that has not navigated yet — the command goes out with `contextId`
 * absent and CDP resolves it against the document's default (main) world, where
 * `__pulsar_utils__` never exists. Chrome tolerates that only because the caller retries after
 * the world exists; on moli the retry is the whole fetch budget: `waitForDocumentSettle1`
 * evaluates `__pulsar_utils__.waitForReady(5)` 60 times, throws `ReferenceError` each time,
 * times out, is classified as a PRIVACY retry and burns four attempts plus a context relaunch
 * (~450 s per swarm batch, measured 2026-12-22 against moli 1.1.32).
 *
 * The repair mirrors Chrome's semantics instead of polluting the page world: a runtime-dependent
 * `Runtime.evaluate` without a `contextId` is routed into the isolated world (probed and, when
 * empty, re-injected), and the injected runtime script observed on the wire is kept as the
 * re-injection payload. moli does honour `contextId` — the base library's own injection
 * verification (`typeof(__pulsar_utils__)` evaluated with the isolated context) reports
 * `function`, which is why the world is the right target and the main world is not.
 *
 * On the current dependency set the rules below match nothing: the base library passes the
 * isolated `contextId` for every runtime-dependent evaluation, so a real batch exercises none of
 * this (0 matches, 2026-12-22). They remain as a defensive net for a base that does not, and
 * [MoliRuntimeInjectionTransportTest] drives them directly.
 */
internal object MoliRuntimeInjectionPatch {

    private val mapper = ObjectMapper()

    /** The isolated world the base library creates for the Browser4 runtime. */
    const val RUNTIME_WORLD_NAME = "__browser4_runtime__"

    /**
     * Symbols that only resolve inside the isolated world: `__pulsar_utils__` is the runtime
     * entry point, `__browser4_runtime__` is the version metadata the injection wrapper defines.
     */
    private val RUNTIME_MARKERS = listOf("__pulsar_utils__", "__browser4_runtime__")

    /** The one command whose realm moli resolves against the session default. */
    private const val EVALUATE = "Runtime.evaluate"

    /** True when [expression] dereferences (or probes) the Browser4 runtime. */
    fun isRuntimeDependent(expression: String): Boolean = RUNTIME_MARKERS.any { expression.contains(it) }

    /**
     * True when [message] is a `Runtime.evaluate` that dereferences the runtime but carries no
     * `contextId`, i.e. the command that moli would resolve against the main world.
     *
     * Cheap pre-filter first: the whole frame is only parsed when the raw text mentions the
     * runtime, so ordinary commands (the overwhelming majority) never reach Jackson.
     */
    fun needsWorldRouting(message: String): Boolean {
        if (!message.contains(EVALUATE) || !RUNTIME_MARKERS.any { message.contains(it) }) {
            return false
        }
        val frame = parse(message) ?: return false
        if (frame.path("method").asText() != EVALUATE) {
            return false
        }
        val params = frame.path("params")
        if (params.path("contextId").isNumber) {
            return false
        }
        return isRuntimeDependent(params.path("expression").asText(""))
    }

    /** [message] with `params.contextId` set to [contextId]; everything else is preserved. */
    fun withContextId(message: String, contextId: Int): String {
        val frame = parse(message)
        val params = frame?.path("params")
        if (frame == null || params !is ObjectNode) {
            return message
        }
        params.put("contextId", contextId)
        return mapper.writeValueAsString(frame)
    }

    /**
     * The runtime installation script carried by [message], or null when [message] is not an
     * injection.
     *
     * The base library injects through `Runtime.evaluate` with the isolated world's `contextId`;
     * keeping that exact expression lets a lost world be restored byte-for-byte without this
     * layer knowing where the runtime JavaScript lives.
     */
    fun runtimeScriptOf(message: String): String? {
        if (!message.contains(EVALUATE) || !message.contains("__browser4_runtime__")) {
            return null
        }
        val frame = parse(message) ?: return null
        if (frame.path("method").asText() != EVALUATE) {
            return null
        }
        val params = frame.path("params")
        if (!params.path("contextId").isNumber) {
            return null
        }
        return params.path("expression").asText("").takeIf { isRuntimeDependent(it) }
    }

    /**
     * True when [message] commits a main-frame document, i.e. the isolated world (and whatever
     * was injected into it) is gone and must be re-established before the next evaluation.
     */
    fun startsNewDocument(message: String): Boolean {
        if (!message.contains("Page.frameNavigated") || message.contains("\"parentId\"")) {
            return false
        }
        val frame = parse(message) ?: return false
        return frame.path("method").asText() == "Page.frameNavigated"
    }

    /** The main frame's id from a `Page.frameTree` reply, or null when it is absent. */
    fun mainFrameIdOfFrameTree(reply: String): String? {
        val frame = parse(reply) ?: return null
        val id = frame.path("result").path("frameTree").path("frame").path("id").asText("")
        return id.ifBlank { null }
    }

    /** The context id from a `Page.createIsolatedWorld` reply, or null when the call failed. */
    fun contextIdOfCreateWorldReply(reply: String): Int? {
        val frame = parse(reply) ?: return null
        if (frame.path("error").isObject) {
            return null
        }
        val contextId = frame.path("result").path("executionContextId")
        return contextId.takeIf { it.isNumber }?.asInt()
    }

    /** The boolean result of a probe/re-injection `Runtime.evaluate` reply. */
    fun valueOfEvaluateReply(reply: String): String? {
        val frame = parse(reply) ?: return null
        if (frame.path("error").isObject || frame.path("result").path("exceptionDetails").isObject) {
            return null
        }
        val value = frame.path("result").path("result").path("value")
        return if (value.isTextual) value.asText() else null
    }

    private fun parse(message: String): JsonNode? = runCatching { mapper.readTree(message) }.getOrNull()
}
