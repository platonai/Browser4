package ai.platon.pulsar.agentic.inference.chat

import ai.platon.pulsar.agentic.context.ChannelRunToken
import ai.platon.pulsar.agentic.inference.RequestTokenLimiter
import ai.platon.pulsar.agentic.model.ToolSpec
import ai.platon.pulsar.agentic.tools.langchain4j.ToolExecutionCoordinator
import ai.platon.pulsar.agentic.tools.langchain4j.ToolSpecificationConverter
import ai.platon.pulsar.coding.Effect
import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.external.BrowserChatModel
import ai.platon.pulsar.external.ModelResponse
import ai.platon.pulsar.external.ResponseState
import ai.platon.pulsar.external.TokenUsage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import dev.langchain4j.agent.tool.ToolExecutionRequest
import dev.langchain4j.agent.tool.ToolSpecification as LangChain4jToolSpec
import dev.langchain4j.data.message.AiMessage
import dev.langchain4j.data.message.ChatMessage
import dev.langchain4j.data.message.SystemMessage
import dev.langchain4j.data.message.ToolExecutionResultMessage
import dev.langchain4j.data.message.UserMessage
import dev.langchain4j.model.chat.request.ChatRequest
import dev.langchain4j.model.chat.response.ChatResponse

/**
 * A single LLM inference call exceeded the per-call timeout
 * ([AgentToolCallLoop.inferenceTimeoutMs]). Deliberately NOT a
 * [kotlinx.coroutines.CancellationException]: callers must be able to tell an
 * inference timeout (a task failure worth reporting as such) apart from an
 * outer cancellation (overall resolve timeout or user interrupt).
 */
class LlmInferenceTimeoutException(
    val timeoutMs: Long,
    cause: Throwable? = null,
) : Exception("LLM inference timed out after $timeoutMs ms", cause)

/**
 * Attribution of one tool round (plan P0-0).
 *
 * `build` / `tool` / "gap" could not tell model inference apart from the loop's own
 * per-call plumbing, and the two have different fixes. This splits a round into what it
 * actually spent:
 *
 * - [modelMs] — the provider round-trip that produced this round's tool requests;
 * - [toolsMs] — the tool bodies (`ToolExecutionCoordinator.execute`);
 * - [callbacksMs] — the loop's per-call observers (request/result hooks, page-view
 *   decoration, run tracing and memory writes) plus result-message bookkeeping.
 *
 * The three sum to the round's measured wall clock, so a report can say "60% model,
 * 35% bookkeeping, 5% work" instead of guessing.
 *
 * [outTokens] / [cachedInTokens] are the round's token accounting: measured on 4 real
 * coding tasks, model time is ~1 s of fixed latency plus ~3.4 ms per OUTPUT token, while a
 * 90%+ prompt-cache hit rate makes input size nearly free. Without the token fields a
 * four-bucket report cannot tell "the model is slow" from "the model is being asked to
 * write too much".
 */
data class RoundTiming(
    /** 1-based round number inside the loop. */
    val round: Int,
    /** Tool calls the model asked for in this round. */
    val calls: Int,
    val modelMs: Long,
    val toolsMs: Long,
    val callbacksMs: Long,
    /** Output tokens the provider reported for this round (`0` when it reported none). */
    val outTokens: Int = 0,
    /** Input tokens served from the provider's prompt cache. */
    val cachedInTokens: Int = 0,
    /** Full prompt token count for this round (cached + uncached). */
    val inTokens: Int = 0,
) {
    val totalMs: Long get() = modelMs + toolsMs + callbacksMs
}

/**
 * Manages multi-turn tool-calling via LangChain4j's native function-calling
 * protocol.
 *
 * The loop:
 * 1. Sends [initialMessages] + [toolSpecifications] to the model.
 * 2. If the response contains [ToolExecutionRequest]s, executes each via
 *    [ToolExecutionCoordinator] and appends the
 *    [AiMessage] + [ToolExecutionResultMessage]s to the conversation.
 * 3. Repeats until the model returns a text-only response or
 *    [maxIterations] is reached.
 *
 * @param model             The [BrowserChatModel] (uses [langChainChat]).
 * @param toolSpecifications INITIAL native tool specs to expose to the LLM —
 *   with [allToolSpecifications] this is the curated starter set; without it,
 *   the full set (legacy behavior).
 * @param coordinator       Executes individual tool-call requests.
 * @param maxIterations     Hard cap on model↔tool round-trips (default 40).
 * @param allToolSpecifications Full tool registry for on-demand disclosure.
 *   When non-empty, the loop additionally exposes the `system.listTools` /
 *   `system.exposeTools` meta tools and lets the model expand the exposed
 *   set at runtime (see [ToolDisclosureTools]).
 * @param disclosureListingLimit Cap on `system.listTools` result lines.
 */
class AgentToolCallLoop(
    private val model: BrowserChatModel,
    private val toolSpecifications: List<LangChain4jToolSpec>,
    private val coordinator: ToolExecutionCoordinator,
    /**
     * Reverse registry of the executable tools (LC4j tool name to [ToolSpec]).
     * Used to decide which calls requested in the SAME round are independent
     * read-only reads that may run concurrently: only tools that DECLARE
     * `effects` and whose effects are all [Effect.FS_READ] (or empty, a pure
     * tool) qualify. Undeclared tools (e.g. browser interactions), meta tools
     * and anything that writes/executes stay sequential barriers.
     */
    private val toolRegistry: Map<String, ToolSpec> = emptyMap(),
    /** Upper bound for concurrently executing read-only tool calls in one batch. */
    private val maxConcurrentReadOnlyTools: Int = 4,
    private val maxIterations: Int = 40,
    private val requestTokenLimiter: RequestTokenLimiter = RequestTokenLimiter(),
    /**
     * Per-LLM-call timeout in milliseconds. `0` = no timeout (legacy
     * behavior). Applied to EACH [model.langChainChat] round-trip — NOT to the
     * whole [generate] loop — so a slow/hung provider call fails fast while
     * long multi-round tool chains keep making progress. Callers that used to
     * wrap the whole loop in `withTimeout` get the same per-call safety with
     * the semantics fixed.
     */
    private val inferenceTimeoutMs: Long = 0L,
    /**
     * Explicit `maxOutputTokens` for the main model request. `null` leaves the
     * provider default untouched; setting it bounds runaway output (e.g. long
     * taskComplete reports) deterministically.
     */
    private val maxOutputTokens: Int? = null,
    private val compressor: ToolLoopCompressor? = null,
    /**
     * Web-context optimization: folds repeated page content (identical
     * snapshots → references, changed views → diffs) at append time so the
     * same page never enters the conversation twice. See
     * [PageViewDeduper] / docs-dev/copilot/web-page-context-optimization-design.md.
     */
    private val pageViewDeduper: PageViewDeduper? = null,
    /**
     * Full tool registry for progressive disclosure. When non-empty, the
     * initial [toolSpecifications] act as a curated starter set and the model
     * can pull in more tools via the always-exposed `system.listTools` /
     * `system.exposeTools` meta tools. When empty, disclosure is off and
     * [toolSpecifications] is the complete set (legacy behavior).
     */
    private val allToolSpecifications: List<LangChain4jToolSpec> = emptyList(),
    private val disclosureListingLimit: Int = 200,
    private val onToolExecuted: () -> Unit = {},
    /**
     * Called for every tool request before execution (name, arguments JSON, request id).
     *
     * The third parameter is [ToolExecutionRequest.id] — the stable id the provider
     * assigns to one tool call and repeats in the result message. Reporters store it
     * on the `tool.call` event so a consumer can pair call and result exactly; pairing
     * by tool name is a heuristic that breaks for parallel calls of the same tool
     * (issue #652, P1-2).
     */
    private val onToolRequest: (String, String, String?) -> Unit = { _, _, _ -> },
    /**
     * Called after every executed tool with its request, result message and
     * execution duration — feeds complete run tracing (name, arguments, full
     * result text).
     */
    private val onToolResult: (ToolExecutionRequest, ToolExecutionResultMessage, Long) -> Unit = { _, _, _ -> },
    /**
     * Called with the EXACT message list and the EXACT tool specifications
     * right before each model request — feeds complete prompt logging (system
     * prompt, history, tool results, tool-call messages and tool specs exactly
     * as sent to the LLM: the exposed set plus the disclosure meta tools).
     */
    private val onBeforeGenerate: (List<ChatMessage>, List<LangChain4jToolSpec>) -> Unit = { _, _ -> },
    /**
     * Called right after every model response with the 1-based round number
     * and the raw [ChatResponse] — feeds token-usage persistence (the loop's
     * [onBeforeGenerate] only sees the request; provider usage arrives here).
     */
    private val onModelResponse: (Int, ChatResponse) -> Unit = { _, _ -> },
    /**
     * Context-overflow recovery budget: when the provider rejects a request
     * with a context-window-exceeded error, the loop prunes + compacts once
     * per retry and re-issues the request. Reset to zero on every successful
     * response. 0 disables recovery (deepseek-harness `maxOverflowRetries`).
     */
    private val maxOverflowRetries: Int = 1,
    /**
     * Shared compaction traceability ledger; pass the same instance given to
     * [compressor] and [pageViewDeduper] so references survive compression.
     */
    private val compactionLedger: CompactionLedger? = null,
    /**
     * Called for every executed tool after page-view decoration, with the
     * request, the RAW result and the DECORATED message actually appended to
     * the conversation (identical when no fold/diff happened). Feeds the
     * disk-side page timeline (`page-timeline.jsonl`): URL/title/fingerprint
     * per view survive even after the conversation is compacted.
     */
    private val onToolDecorated: (
        ToolExecutionRequest,
        ToolExecutionResultMessage,
        ToolExecutionResultMessage,
    ) -> Unit = { _, _, _ -> },
    /**
     * Called at the very top of every loop iteration with the loop's LIVE
     * message list, before compression and before the model request. The caller
     * uses it to inject user steering: a message appended here reaches the next
     * inference of the SAME round instead of waiting for the round to finish (a
     * coding round may run up to 60 tool calls).
     */
    private val onBeforeIteration: (MutableList<ChatMessage>) -> Unit = {},
    /**
     * Stop-point injection: called when the model answered without tool calls and the
     * loop is about to return. Returning `true` means "a message was appended, keep
     * looping" — the caller delivers a queued follow-up as a real user message here, so
     * it continues the SAME conversation instead of becoming a second task (pi drains
     * its `followUp` queue at exactly this point).
     */
    private val onStop: (MutableList<ChatMessage>) -> Boolean = { false },
    /**
     * Called once per tool round with its measured attribution (plan P0-0): the provider
     * call, the tool bodies, and the loop's own per-call plumbing. Default is a no-op, so
     * callers that do not measure are unaffected.
     */
    private val onRoundTiming: (RoundTiming) -> Unit = {},
) {
    private val logger = getLogger(AgentToolCallLoop::class)

    /** Progressive disclosure state: grows as the model calls system.exposeTools. */
    private val exposedToolSpecs: MutableList<LangChain4jToolSpec> = toolSpecifications.toMutableList()

    /**
     * The conversation the last [generate] call ended with, system prompt included:
     * the assistant messages carrying tool calls and their tool results are still
     * there, in order.
     *
     * Empty before the first call (and when the call threw). The CLI engine uses it
     * to carry the REAL conversation into the next outer round instead of re-deriving
     * a digest of it — pi's loop keeps one message list for the whole run. Keeping the
     * tool-call/tool-result pairs also lets [ToolLoopCompressor] compact that history
     * at round boundaries, which is impossible on a digest-only list.
     */
    var finalMessages: List<ChatMessage> = emptyList()
        private set

    /**
     * Snapshot of the currently exposed tool specifications.
     *
     * Callers that rebuild the loop every outer round (the CLI engine does)
     * can carry the exposed set across rounds instead of resetting to the
     * curated core — pass it back as [toolSpecifications] on the next round
     * so `system.exposeTools` results survive past the round that made them.
     */
    fun exposedSpecsSnapshot(): List<LangChain4jToolSpec> = exposedToolSpecs.toList()

    private val allToolSpecsByName: Map<String, LangChain4jToolSpec> =
        allToolSpecifications.associateBy { it.name() }

    private val disclosureEnabled: Boolean = allToolSpecifications.isNotEmpty()

    /**
     * Tool names proven read-only by their declared effects. Undeclared
     * effects (`null`) are NOT assumed read-only — a browser click and a file
     * read are indistinguishable without the declaration, so only an explicit
     * FS_READ-only/pure declaration opts into concurrent execution. Disclosure
     * meta tools are excluded because exposeTools mutates the exposed set.
     */
    private val readOnlyToolNames: Set<String> = toolRegistry.filterValues { spec ->
        val effects = spec.effects
        effects != null && effects.all { it == Effect.FS_READ }
    }.keys - ToolDisclosureTools.META_NAMES

    private val readOnlyPermits = Semaphore(maxConcurrentReadOnlyTools.coerceAtLeast(1))

    /** Always-exposed meta tools that drive the disclosure protocol. */
    private val metaSpecs: List<LangChain4jToolSpec> =
        if (disclosureEnabled) ToolDisclosureTools.metaSpecs() else emptyList()

    /**
     * Compaction traceability ledger. When the caller shares one instance
     * with [compressor] and [pageViewDeduper] (see
     * docs-dev/copilot/compaction-traceability-design.md), historical
     * references stay resolvable after compression; otherwise a private
     * instance backs only the overflow digest.
     */
    private val ledger: CompactionLedger = compactionLedger ?: CompactionLedger()

    /**
     * Run the tool-calling loop and return a [ModelResponse] containing the
     * final assistant text (still in JSON ActionDescription format, so
     * downstream parsing is unchanged).
     */
    suspend fun generate(initialMessages: List<ChatMessage>): ModelResponse {
        val messages = initialMessages.toMutableList()
        var response: ChatResponse? = null
        // Accumulate real usage across all rounds — previously only the final
        // response's usage was reported, undercounting consumption by every
        // intermediate tool-calling round.
        //
        // Each response is normalized before it is added: prompt-cache reads (and
        // Anthropic-style cache writes) become part of the prompt count exactly
        // once, whichever protocol reported them, so the returned [ModelResponse]
        // never double counts a cache hit.
        var totalUsage = TokenUsage()
        val executedTools = mutableListOf<String>()
        // Provider-confirmed context-window overflow recovery budget: reset on
        // every successful response, consumed by prune+compact retries.
        var overflowRetries = 0

        for (iteration in 0 until maxIterations) {
            // Steering injection point (see [onBeforeIteration]): a user message
            // appended here is part of the compressed, token-checked context the
            // model sees on this very round-trip.
            onBeforeIteration(messages)
            // Automatic context compression: prune over-budget tool results,
            // then compact the oldest rounds into a checkpoint when pressure
            // exceeds the threshold. Keeps the loop's O(N²) re-send cost
            // bounded without discarding the recent tail.
            //
            // Runs BEFORE the token-limit check: the limiter must validate the
            // post-compression context, otherwise a halting exception would
            // fire on a list the compressor could have fixed.
            if (compressor != null) {
                val pruned = compressor.pruneToolResults(messages)
                val budgeted = compressor.enforceResultTokenBudget(messages)
                val compacted = compressor.compressIfNeeded(messages)
                if (pruned || budgeted || compacted) {
                    logger.info("🧹 tool-loop compression applied (pruned={}, budgeted={}, compacted={})", pruned, budgeted, compacted)
                    // Compression rewrote history: the deduper's recorded
                    // message indices may be stale — rebuild from the
                    // post-compression conversation on the next decorate().
                    pageViewDeduper?.reset()
                }
            }

            // Halt the task when the accumulated messages would exceed the
            // per-request token limit — tool results can grow the context
            // beyond the model's limit across multi-round loops.
            requestTokenLimiter.enforce(messages)

            // Complete-prompt hook: the message list at this point is EXACTLY
            // what the model will see on this round-trip (post-compression,
            // pre-request), and the specs are EXACTLY the ones the request
            // carries (exposed set + always-on meta tools). Dumping both here
            // preserves the full prompt even when the round later overflows or
            // the caller discards the list.
            onBeforeGenerate(messages, exposedToolSpecs + metaSpecs)

            val requestBuilder = ChatRequest.builder()
                .messages(messages)
                .toolSpecifications(exposedToolSpecs + metaSpecs)
            // Explicit output cap (P3-7); null keeps the provider default.
            this.maxOutputTokens?.let { requestBuilder.maxOutputTokens(it) }
            val request = requestBuilder.build()

            // P0-0: attribution of this round starts at the provider call.
            val modelStartedAt = System.nanoTime()
            response = try {
                // Per-call timeout: a hung provider call fails fast, while a
                // long multi-tool round keeps progressing (P1-1).
                val chat: suspend () -> ChatResponse = { model.langChainChat(request, "cta") }
                if (inferenceTimeoutMs > 0) {
                    withTimeout(inferenceTimeoutMs) { chat() }
                } else {
                    chat()
                }
            } catch (e: TimeoutCancellationException) {
                // Distinguish THIS loop's per-call deadline from an outer
                // cancellation (overall resolve timeout / user interrupt):
                // when the surrounding coroutine is still active, our own
                // inference deadline fired — surface a dedicated,
                // non-cancellation error so callers never misreport an
                // inference timeout as a cancellation (or vice versa).
                if (currentCoroutineContext().isActive) {
                    throw LlmInferenceTimeoutException(inferenceTimeoutMs, e)
                }
                throw e
            } catch (e: Exception) {
                // Provider-confirmed context-window overflow: recover by
                // pruning + compacting, then retry the SAME request. Any other
                // failure propagates unchanged.
                if (compressor != null && overflowRetries < maxOverflowRetries && isContextOverflowError(e)) {
                    logger.warn(
                        "🧹 context-window overflow on round {} (attempt {}): compacting and retrying",
                        iteration + 1, overflowRetries + 1,
                    )
                    val recovered = compressor.compactForOverflow(messages)
                    if (recovered) {
                        overflowRetries += 1
                        continue
                    }
                    logger.warn("🧹 context-window overflow: compaction produced no reduction; propagating the error")
                }
                throw e
            }
            // A successful response resets the overflow-recovery budget.
            overflowRetries = 0
            val modelMs = (System.nanoTime() - modelStartedAt) / 1_000_000
            onModelResponse(iteration + 1, response)
            val aiMessage = response.aiMessage()
            messages.add(aiMessage)

            // P0-0: per-round token accounting rides the same attribution. Output tokens
            // are what the round actually costs (measured: ~1 s fixed latency + ~3.4 ms per
            // output token), so a four-bucket report that cannot see them cannot explain
            // model time.
            val roundUsage = response.tokenUsage()?.let { TokenUsage.from(it).normalized() }
            roundUsage?.let { totalUsage += it }
            val outTokens = roundUsage?.outputTokenCount ?: 0
            val cachedInTokens = roundUsage?.cachedInputTokenCount ?: 0
            val inTokens = roundUsage?.inputTokenCount ?: 0

            // Provider-measured context size for the request that just ran (pi's
            // `calculateContextTokens`: prompt + completion, cache reads included).
            // The compressor prefers it over its char estimate and falls back to the
            // estimate once it rewrites the list; `messages` already ends with the
            // assistant message this usage describes, so nothing is double counted.
            if (inTokens > 0 || outTokens > 0) {
                compressor?.noteMeasuredContext(messages.size, (inTokens + outTokens).toLong())
            }

            val toolRequests = aiMessage.toolExecutionRequests()
            if (toolRequests.isNullOrEmpty()) {
                // The model would stop here. A queued follow-up (typed while the run was
                // in flight, `deliverAs=followUp`) is delivered NOW as a real user
                // message; the loop continues the same conversation with it, exactly as
                // pi's follow-up queue does at its stop point.
                if (onStop(messages)) {
                    logger.info("↪ follow-up delivered at the stop point; continuing the run")
                    continue
                }
                // No more tool calls — return the final response.
                //
                // P0-0: the closing round is measured too (calls = 0). It is often the
                // most expensive one (the model writes the whole report against the full
                // context), and dropping it would leave "model time" systematically short
                // in every four-bucket report.
                runCatching {
                    onRoundTiming(RoundTiming(iteration + 1, 0, modelMs, 0L, 0L, outTokens, cachedInTokens, inTokens))
                }.onFailure { logger.warn("round timing observer failed: {}", it.message) }
                logger.debug("Tool loop finished after ${iteration + 1} round(s)")
                finalMessages = messages.toList()
                return chatResponseToModelResponse(response, totalUsage)
            }

            logger.debug("Tool loop round ${iteration + 1}: executing ${toolRequests.size} tool(s)")

            // P0-0: the round's other two buckets. `toolsMs` is the part that does the
            // work; `callbacksMs` is the loop's own plumbing (observers, page-view
            // decoration, result-message bookkeeping) — the number that decides whether
            // "reduce per-call overhead" or "fewer rounds" is the lever worth pulling.
            var toolsMs = 0L
            var callbacksMs = 0L
            fun observed(block: () -> Unit) {
                val startedAt = System.nanoTime()
                try {
                    block()
                } finally {
                    callbacksMs += (System.nanoTime() - startedAt) / 1_000_000
                }
            }

            // Execute each tool request and append results. Contiguous
            // read-only calls in the same round (tools that explicitly declare
            // FS_READ-only or pure effects) run concurrently, bounded by
            // [maxConcurrentReadOnlyTools]; meta tools, mutating tools and
            // tools with undeclared effects stay sequential barriers.
            // Request/result callbacks and message appends still run in request
            // order on the loop coroutine, so observers see the exact same
            // sequence as a sequential loop.
            fun executeToolBody(
                request: ToolExecutionRequest,
                channelRunToken: String?,
            ): ToolExecutionResultMessage = when {
                !disclosureEnabled -> coordinator.execute(request, channelRunToken)
                // Progressive disclosure: system.listTools / system.exposeTools
                // are intercepted here — exposeTools mutates exposedToolSpecs,
                // so the very next request carries the expanded specs.
                // Carry the task run id into the tool body: the shared AgentToolManager
                // resolves its channel-selection gate by this token, so a chat or another
                // run cannot see (or unlock) this task's gate.
                request.name() == ToolDisclosureTools.LIST_TOOLS_NAME -> ToolDisclosureTools.listToolsResult(
                    request.id() ?: "", allToolSpecsByName,
                    exposedToolSpecs.map { it.name() }.toSet(),
                    ToolDisclosureTools.parseStringArg(request.arguments(), "domain"),
                    disclosureListingLimit,
                )
                request.name() == ToolDisclosureTools.EXPOSE_TOOLS_NAME -> ToolDisclosureTools.exposeToolsResult(
                    request.id() ?: "", request.arguments(), allToolSpecsByName, exposedToolSpecs,
                )
                else -> coordinator.execute(request, channelRunToken)
            }

            fun recordToolResult(
                request: ToolExecutionRequest,
                resultMessage: ToolExecutionResultMessage,
                executionMs: Long,
            ) {
                toolsMs += executionMs
                observed { onToolResult(request, resultMessage, executionMs) }
                observed {
                    // Web-context optimization: fold repeated page content at
                    // append time (identical → reference, changed → diff). The
                    // raw result still reaches onToolResult for run tracing.
                    val decorated = pageViewDeduper?.decorate(resultMessage, messages) ?: resultMessage
                    onToolDecorated(request, resultMessage, decorated)
                    messages.add(decorated)
                    // Meta tools are protocol plumbing, not task progress: keep
                    // them out of the overflow digest AND out of onToolExecuted,
                    // otherwise a listTools-only round would count as real work
                    // and bypass the caller's finish gate ("≥1 tool executed").
                    if (request.name() !in ToolDisclosureTools.META_NAMES) {
                        executedTools += request.name()
                        onToolExecuted()
                    }
                }
            }

            fun executeToolInline(request: ToolExecutionRequest, channelRunToken: String?) {
                observed { onToolRequest(request.name(), request.arguments() ?: "{}", request.id()) }
                val executedAt = System.nanoTime()
                val resultMessage = executeToolBody(request, channelRunToken)
                val executionMs = (System.nanoTime() - executedAt) / 1_000_000
                recordToolResult(request, resultMessage, executionMs)
            }

            val channelRunToken = currentCoroutineContext()[ChannelRunToken]?.runId
            var requestIndex = 0
            while (requestIndex < toolRequests.size) {
                val first = toolRequests[requestIndex]
                if (first.name() !in readOnlyToolNames) {
                    executeToolInline(first, channelRunToken)
                    requestIndex++
                    continue
                }
                var batchEnd = requestIndex + 1
                while (batchEnd < toolRequests.size && toolRequests[batchEnd].name() in readOnlyToolNames) {
                    batchEnd++
                }
                val batch = toolRequests.subList(requestIndex, batchEnd)
                if (batch.size == 1) {
                    executeToolInline(first, channelRunToken)
                } else {
                    // Fire request callbacks in order before launching; the
                    // tool bodies overlap, then results are recorded in the
                    // same request order.
                    for (request in batch) {
                        observed { onToolRequest(request.name(), request.arguments() ?: "{}", request.id()) }
                    }
                    val results = coroutineScope {
                        batch.map { request ->
                            async(Dispatchers.IO) {
                                val startedAt = System.nanoTime()
                                val resultMessage = readOnlyPermits.withPermit {
                                    executeToolBody(request, channelRunToken)
                                }
                                resultMessage to ((System.nanoTime() - startedAt) / 1_000_000)
                            }
                        }.awaitAll()
                    }
                    for (i in batch.indices) {
                        val (resultMessage, executionMs) = results[i]
                        recordToolResult(batch[i], resultMessage, executionMs)
                    }
                }
                requestIndex = batchEnd
            }
            // Measurement must never fail a task: a broken observer is logged, not thrown.
            runCatching {
                onRoundTiming(RoundTiming(iteration + 1, toolRequests.size, modelMs, toolsMs, callbacksMs, outTokens, cachedInTokens, inTokens))
            }.onFailure { logger.warn("round timing observer failed: {}", it.message) }
        }

        // Max iterations exhausted — return last response with error. The error
        // carries the executed-tool names PLUS a bounded digest of the newest
        // results, so the caller can persist real progress instead of discarding
        // a whole step's work (the results list itself dies with the loop).
        logger.warn("Tool loop exceeded max iterations ($maxIterations)")
        val executed = executedTools.distinct().joinToString(", ")
        // The round-limit hand-off keeps the conversation: the next `generate` call
        // resumes from these exact messages instead of replaying a digest.
        finalMessages = messages.toList()
        return chatResponseToModelResponse(response!!, totalUsage).let { mr ->
            mr.copy(modelError = OVERFLOW_ERROR_PREFIX + " ($maxIterations)" +
                (if (executed.isNotBlank()) "; executed: $executed" else "") +
                overflowProgressSummary(messages))
        }
    }

    /**
     * Bounded progress digest of the newest tool results for the overflow error:
     * up to [OVERFLOW_SUMMARY_RESULTS] results, each a head+tail excerpt (see
     * [ToolResultDigest] — the old first-line-only form reduced every
     * `coding.shell` result to `Session: devshell-N` and forced a re-run of the
     * whole round), whole digest capped at [OVERFLOW_SUMMARY_MAX_CHARS].
     */
    private fun overflowProgressSummary(messages: List<ChatMessage>): String {
        val entries = messages.filterIsInstance<ToolExecutionResultMessage>()
            .takeLast(OVERFLOW_SUMMARY_RESULTS)
            .map { m ->
                // Reference/diff forms resolve to their original content
                // through the ledger when it is still live in the conversation.
                val text = if (PageViewDeduper.isCompactForm(m.text())) {
                    // The ledger is run-scoped while its indices address ONE message list:
                    // an entry recorded in an earlier outer round may now point at an
                    // unrelated message. Accept the resolution only when it still carries
                    // this very call id; otherwise keep the compact form the model has.
                    val resolved = (ledger.resolve(m.id()) as? CompactionLedger.Resolution.Live)
                        ?.let { messages.getOrNull(it.messageIndex) }
                        ?.takeIf { it is ToolExecutionResultMessage && it.id() == m.id() }
                    if (resolved != null) messageText(resolved) ?: m.text() else m.text()
                } else {
                    m.text()
                }
                m.toolName() to text
            }
        val digest = ToolResultDigest.digest(entries, OVERFLOW_SUMMARY_MAX_CHARS)
        return if (digest.isEmpty()) "" else "; results: $digest"
    }

    /** Best-effort text of any [ChatMessage] for digesting. */
    private fun messageText(message: ChatMessage?): String? = when (message) {
        null -> null
        is SystemMessage -> message.text()
        is UserMessage -> message.singleText()
        is AiMessage -> message.text()
        is ToolExecutionResultMessage -> message.text()
        else -> message.toString()
    }

    private fun chatResponseToModelResponse(
        response: ChatResponse,
        summedUsage: TokenUsage = TokenUsage(),
    ): ModelResponse {
        val content = response.aiMessage().text() ?: ""
        // Prefer the summed usage when the loop saw any (multi-round); fall back to
        // the single response's usage for the trivial single-round case. Both are
        // already normalized (prompt-cache tokens folded into the prompt count).
        val single = response.tokenUsage()?.let { TokenUsage.from(it).normalized() } ?: TokenUsage()
        val usage = if (summedUsage.inputTokenCount > 0 || summedUsage.outputTokenCount > 0) {
            summedUsage
        } else {
            single
        }
        return ModelResponse(
            content = content,
            state = ResponseState.STOP,
            tokenUsage = usage,
        )
    }

    companion object {
        /** Prefix of the modelError set when the loop exhausts [maxIterations]. */
        const val OVERFLOW_ERROR_PREFIX = "Tool call loop exceeded max iterations"

        /** How many newest tool results the overflow digest summarizes. */
        const val OVERFLOW_SUMMARY_RESULTS = 6

        /** Hard cap on the whole overflow result digest. */
        const val OVERFLOW_SUMMARY_MAX_CHARS = 2_000

        /**
         * Loose detection of provider-confirmed context-window overflow across
         * the exception chain. Browser4 has no unified LLM error-code seam, so
         * the check matches provider error strings (case-insensitive).
         *
         * Deliberately NARROW: only phrases tied to the model's context window
         * match. Generic rate-limit terminology ("too many tokens", "token
         * limit exceeded") is excluded — those errors are NOT recoverable by
         * compaction and would only waste the retry budget on a meaningless
         * compress+retry cycle.
         */
        fun isContextOverflowError(error: Throwable): Boolean {
            val haystack = buildString {
                var current: Throwable? = error
                while (current != null) {
                    append(current.message ?: current.javaClass.name).append('\n')
                    current = current.cause
                }
            }.lowercase()
            return CONTEXT_OVERFLOW_KEYWORDS.any { haystack.contains(it) }
        }

        private val CONTEXT_OVERFLOW_KEYWORDS = listOf(
            "context window exceeded",
            "context window is exceeded",
            "exceeds the context window",
            "maximum context window",
            "context window length",
            "context window of",
            "context length",
            "context_length_exceeded",
            "maximum context length",
            "exceeds the context length",
            "maximum context",
            "exceeds the context",
            "too many tokens in the context",
            "input is longer than the model's maximum context",
            "prompt is too long",
        )
    }
}

/**
 * Thrown when the tool-calling loop exhausts its iteration budget AND the
 * operator enabled `browser4.agent.toolLoop.failOnOverflow` — converts the
 * "success with no action" overflow step into an explicit step failure.
 */
class ToolLoopOverflowException(message: String) : IllegalStateException(message)
