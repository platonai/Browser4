package ai.platon.pulsar.agentic.tools.advanced.agent

import ai.platon.browser4.common.B4Constants.DEFAULT_SESSION_ID
import ai.platon.pulsar.agentic.agents.AgentRunEvent
import ai.platon.pulsar.agentic.model.AgentHistory
import ai.platon.pulsar.agentic.tools.advanced.common.JsonlPersistence
import ai.platon.pulsar.common.ResourceStatus
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import dev.langchain4j.data.message.AiMessage
import dev.langchain4j.data.message.ChatMessage
import dev.langchain4j.data.message.ToolExecutionResultMessage
import dev.langchain4j.data.message.UserMessage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** Heading of the block [SessionConversation.renderForPrompt] produces. */
internal const val SESSION_BLOCK_MARKER = "## Session context"

/** Heading of the model-written memory that replaced compressed-away turns. */
internal const val SESSION_MEMORY_MARKER = "### Session memory (compressed earlier context)"

/**
 * The cross-task conversation of one agent session.
 *
 * ## What is inherited, and why it is the whole conversation
 *
 * Every `agent run` task used to start from zero: the runner executed task after task
 * on the same companion agent, but `agent.run(instruction)` builds a fresh
 * conversation, so task N had no idea what task N-1 had done. The first fix summarized
 * each finished task into a one-line bullet; a bullet cannot answer "which selector did
 * we settle on", "what did the tool actually print", or "which file did that run
 * write". The session therefore keeps the **actual transcript** — task instructions,
 * the model's own messages, every tool call with its result, every steering line — and
 * appends it to the next task's instruction, i.e. the next run really does inherit the
 * previous runs' context.
 *
 * ## The log, not a snapshot (pi's session model)
 *
 * Everything this class remembers is an append-only log of [SessionLogRow] entries:
 * one row per task start, transcript turn, real conversation message, compaction,
 * branch summary and context edit. Nothing is a mutable list that has to be re-written
 * as a whole. The context the next task inherits is a **projection** of that log
 * ([SessionProjection]), which is what makes the session restart-safe: the real
 * conversation (tool calls and their results included), the model-written memory and
 * the rewind points can all be rebuilt from the file.
 *
 * ## Compression (the "compression instruction")
 *
 * The transcript rides in every prompt of the next run, so it must stay bounded no
 * matter how long the session runs. [needsCompression] fires when the rendered
 * transcript crosses `browser4.agent.session.contextTokens`, and the runner then asks
 * the model to compact it using [compressionSystemInstruction] — a dedicated
 * instruction that asks for a factual record of the transcript — what was asked, what
 * the tools returned, how each task ended. It states nothing about which goal is
 * current or what to prioritize: the meaning of the history is the model's to judge.
 * The result is appended as a `compaction` row that shadows the rows it replaced;
 * [adoptCompressed] keeps the newest task's turns raw.
 *
 * If the model call fails the runner sends the transcript uncompressed (bounded by the
 * caller's model window, not by this class): losing the context is worse than sending a
 * long prompt, and the failure is logged.
 *
 * A session that never ran a task renders nothing, so a one-shot `agent run` is
 * completely unaffected.
 *
 * ## Threading
 *
 * Not thread-safe, and does not need to be: the runner executes one task at a time
 * ([StatefulAgentRunner]'s `runMutex`), so [beginTask]/[endTask]/[renderForPrompt] never
 * overlap. The runner rebuilds the conversation when it rebuilds the session.
 *
 * ## Durability
 *
 * The log is written to [SessionConversationStore] (one row per entry, with a TTL), so a
 * backend restart no longer silently wipes the context of a live `agent run -i`
 * session: the CLI keeps submitting to the same session id, and the next task re-reads
 * what the session already did — including the real conversation, which is why a
 * restarted session continues the message list instead of being told about it in a text
 * block. Only named sessions are persisted; the backend's anonymous DEFAULT pool stays
 * in memory ([SessionConversationStore.open] has no durable home for it), because
 * unrelated session-less callers must not inherit each other's context across restarts.
 *
 * @param budgetChars hard cap on the rendered transcript, in characters (floored at
 *   [MIN_BUDGET_CHARS]); the runner compresses when it is crossed
 * @param memoryChars target size of the compressed memory block, in characters; it is
 *   stated in the compression instruction
 */
internal class SessionConversation(
    budgetChars: Int = DEFAULT_CONTEXT_TOKENS * CHARS_PER_TOKEN,
    private val memoryChars: Int = DEFAULT_MEMORY_TOKENS * CHARS_PER_TOKEN,
) {
    private val logger = getLogger(SessionConversation::class)

    private val budgetChars = budgetChars.coerceAtLeast(MIN_BUDGET_CHARS)

    /**
     * The durable home of this session's log, or `null` to stay in memory.
     *
     * Attached once at construction ([SessionConversationStore.open]); every later entry
     * ([beginTask], [noteEvent], [endTask], [noteUserInput], [clear], …) is written
     * through it.
     */
    private var store: SessionConversationStore? = null

    /** The rows this session wrote in this process, oldest first — the log's live copy. */
    private val entries = mutableListOf<SessionLogRow>()

    /** The seq the next appended row takes; per session, monotonic. */
    private var nextSeq = 1L

    /**
     * The timestamp of the newest row, kept non-decreasing.
     *
     * Rows are replayed in `(updatedAt, seq)` order, and `System.currentTimeMillis()` can
     * step backwards (NTP, a restored VM). Pinning the clock to the newest row keeps the
     * replay in write order, which is what the rewind markers and the compaction boundary
     * are addressed by.
     */
    private var lastUpdatedAt = 0L

    /** The projection of [entries], rebuilt on demand after any append. */
    private var cachedProjection: SessionProjection? = null

    /**
     * Rewind points forgotten in this process ([removeRewindCheckpoint]).
     *
     * The log is append-only, so forgetting cannot delete the row; the checkpoint is
     * hidden for the rest of the process instead, which is the lifetime the in-memory
     * checkpoints had before they became durable.
     */
    private val forgottenRewindPoints = mutableSetOf<String>()

    /** The current projection; always consistent with [entries]. */
    private fun projection(): SessionProjection {
        cachedProjection?.let { return it }
        return SessionProjector.project(entries).also { cachedProjection = it }
    }

    /** True when this session still carries the in-process conversation. */
    fun hasConversationMessages(): Boolean = projection().hasConversation

    /** The conversation the next task should continue. */
    fun messageHistory(): List<ChatMessage> = projection().messages

    /**
     * Adopt the conversation a run produced; `null`/empty leaves the previous one in
     * place (a run that produced nothing must not erase the session's memory).
     *
     * The produced list normally EXTENDS the projection (the agent continued it), so only
     * the new suffix becomes `message` rows — that is what keeps the log linear. When the
     * produced list does not extend it (an inner-loop compaction rewrote the base), one
     * `rewrite` row records the new base instead.
     */
    fun adoptConversationMessages(messages: List<ChatMessage>?) {
        if (messages.isNullOrEmpty()) return
        val current = projection().messages
        if (messages.size >= current.size && messages.subList(0, current.size) == current) {
            messages.drop(current.size).forEach { appendMessage(it) }
        } else {
            appendRewrite(messages)
        }
    }

    /**
     * Replace the conversation unconditionally — the rewind path.
     *
     * An empty list is meaningful here ("back to before the first task"), which is why
     * this is separate from [adoptConversationMessages]. The abandoned tail is recorded
     * as a `context_edit` per message and the branch note as a `branch_summary`, so the
     * rewind is durable: a restart projects the same rewound conversation.
     */
    fun replaceConversationMessages(messages: List<ChatMessage>) {
        val projection = projection()
        val current = projection.messages
        var common = 0
        while (common < current.size && common < messages.size && current[common] == messages[common]) {
            common++
        }
        val extra = messages.drop(common)
        val branchNote = extra.size == 1 && extra[0] is UserMessage
        // The new base is recorded FIRST. A rewrite the log refuses (over its bound) must
        // leave the conversation untouched — dropping the abandoned tail first would
        // truncate the session without ever recording what replaced it.
        if (extra.isNotEmpty() && !branchNote && !appendRewrite(messages)) return
        current.indices.drop(common).forEach { index ->
            append(
                SessionLogRow(
                    kind = SessionLogKind.CONTEXT_EDIT,
                    targetSeq = projection.messageSeqs[index],
                    omit = true,
                )
            )
        }
        if (branchNote) {
            append(
                SessionLogRow(
                    kind = SessionLogKind.BRANCH_SUMMARY,
                    summary = (extra[0] as UserMessage).singleText() ?: "",
                    fromSeq = projection.messageSeqs.getOrNull(common - 1),
                )
            )
        }
    }

    /**
     * The conversation as it was when [taskId] began, or `null` when the session does not
     * know that task — the rewind point `agent run --rewind <task-id>` restores.
     *
     * A checkpoint is the session's message list exactly as it was when that task began
     * (pi's `navigateTree`): the user goes back to an earlier point of the session and
     * continues from there, instead of starting a new session or re-running the aborted
     * branch. Because the checkpoint is a position in the log (the seq of the last message
     * before that task's `task_start`), it survives a backend restart.
     *
     * Bounded to [MAX_REWIND_CHECKPOINTS]; the oldest checkpoint is dropped first.
     */
    fun rewindStartOf(taskId: String): List<ChatMessage>? {
        if (taskId in forgottenRewindPoints) return null
        return projection().rewindStartOf(taskId)
    }

    /** Forget the checkpoint of [taskId] for the rest of this process — for diagnostics and tests. */
    fun removeRewindCheckpoint(taskId: String): List<ChatMessage>? {
        val checkpoint = rewindStartOf(taskId) ?: return null
        forgottenRewindPoints += taskId
        return checkpoint
    }

    /** How many rewind checkpoints this session currently offers. */
    val rewindCheckpointCount: Int
        get() = projection().rewindPoints.keys.count { it !in forgottenRewindPoints }

    /**
     * The branch-summary instruction for `agent run --rewind <task-id>`.
     *
     * The user goes back to an earlier point of the session; the branch being left is not
     * lost, it is folded into this summary and attached to the rewound conversation
     * (pi's `BRANCH_SUMMARY_PROMPT`), so the next task knows what the branch tried and
     * what not to repeat.
     */
    fun branchSummaryInstruction(): String = """
        You summarize ONE abandoned branch of a long agent session.
        The user rewound the session to an earlier point, and the transcript below is what
        that branch did after that point: attempts, tool calls and their results.

        State only what the transcript states. Preserve exact paths, commands, URLs,
        selectors, error strings and ids. Output only these sections, "(none)" for an
        empty one:

        ## What this branch tried
        ## What it learned
        ## Why it was abandoned (only what the conversation states)
    """.trimIndent()

    /**
     * Render a conversation (or a tail of one) as text for the branch summary.
     *
     * This is the input of [compressionSystemInstruction]-style summarization: the
     * abandoned branch is folded into one user message so the rewound conversation
     * keeps what the branch learned without carrying its tool traffic.
     */
    fun renderMessagesForSummary(messages: List<ChatMessage>): String = messages.mapNotNull { message ->
        val role = when (message) {
            is UserMessage -> "user"
            is AiMessage -> "assistant"
            is ToolExecutionResultMessage -> "tool"
            else -> "system"
        }
        val text = when (message) {
            is UserMessage -> message.singleText() ?: ""
            is AiMessage -> buildString {
                append(message.text() ?: "")
                message.toolExecutionRequests()?.forEach { request ->
                    append(" [tool ").append(request.name()).append(' ')
                    append((request.arguments() ?: "{}").take(ARGS_CHARS)).append(']')
                }
            }

            is ToolExecutionResultMessage -> message.text()
            else -> message.toString()
        }.trim()
        if (text.isEmpty()) null else "[$role] ${text.take(SUMMARY_MESSAGE_CHARS)}"
    }.joinToString("\n")

    /** The remembered turns, oldest first — for tests and diagnostics. */
    fun snapshot(): List<SessionTurn> = projection().turns

    /** Number of remembered turns. */
    val size: Int get() = projection().turns.size

    /** How many tasks this conversation remembers having begun. */
    val tasks: Int get() = projection().taskCount

    /** The model-written memory of the turns folded away so far, or `null`. */
    val compressed: String? get() = projection().compressed

    /**
     * Truncate the session: every row this conversation wrote before now stops counting.
     *
     * A cleared session neither restores nor renders; an empty baseline row is what makes
     * that durable, because the projection starts from the newest baseline.
     */
    fun clear() {
        append(SessionLogRow(kind = SessionLogKind.LEGACY_SNAPSHOT))
        forgottenRewindPoints.clear()
    }

    /**
     * Attach the durable store and adopt what it remembers for this session.
     *
     * Called once, right after construction ([SessionConversationStore.open]); the rows
     * read here are the ones this session id wrote before a backend restart. Expired rows
     * never reach the projection ([SessionConversationStore.restore] drops them), and an
     * expired session is truncated on attach so a reused id cannot resurrect it later.
     */
    internal fun attach(store: SessionConversationStore) {
        this.store = store
        val rows = store.rows()
        store.compactIfNeeded()
        val expired = rows.isNotEmpty() &&
            System.currentTimeMillis() - rows.maxOf { it.updatedAt } > store.ttlMillis

        entries.clear()
        cachedProjection = null
        forgottenRewindPoints.clear()
        nextSeq = (rows.maxOfOrNull { it.seq } ?: 0L) + 1
        lastUpdatedAt = rows.maxOfOrNull { it.updatedAt } ?: 0L
        if (!expired && rows.isNotEmpty()) {
            entries += rows
        }
        if (expired) {
            // A reused session id must not resurrect a dead session: truncate the log the
            // same way `clear()` does, so no later restart can fold the expired rows back in.
            // The row keeps the old timestamp — reviving a session must not make a week-old
            // conversation look like the newest activity in the console sidebar.
            append(SessionLogRow(kind = SessionLogKind.LEGACY_SNAPSHOT), updatedAt = lastUpdatedAt)
        }
    }

    /**
     * Append one entry to the in-process log and, when attached, to the durable one.
     *
     * @param updatedAt the write time; it is never allowed below the newest row, so the
     *   log's replay order stays the append order
     */
    private fun append(row: SessionLogRow, updatedAt: Long = System.currentTimeMillis()): SessionLogRow {
        val stamp = maxOf(updatedAt, lastUpdatedAt)
        lastUpdatedAt = stamp
        val stamped = row.copy(
            sessionId = store?.sessionId ?: row.sessionId,
            updatedAt = stamp,
            seq = nextSeq++,
        )
        entries += stamped
        cachedProjection = null
        store?.append(stamped)
        return stamped
    }

    /** One transcript line. */
    private fun turn(role: String, text: String) =
        SessionLogRow(kind = SessionLogKind.TURN, role = role, text = text)

    /** One real conversation message. */
    private fun appendMessage(message: ChatMessage) {
        val stored = SessionLogCodec.encode(message)
        if (stored == null) {
            logger.debug(
                "Session conversation: not persisting an unsupported message type {}",
                message.javaClass.simpleName,
            )
            return
        }
        append(SessionLogRow(kind = SessionLogKind.MESSAGE, messages = listOf(stored)))
    }

    /**
     * Record the whole message list as the new base.
     *
     * @return false when the list is too large to be worth resending
     *   ([SessionLogCodec.REWRITE_MAX_CHARS]) and nothing was written, so the caller can
     *   keep the previous base instead of leaving the session half-updated.
     */
    private fun appendRewrite(messages: List<ChatMessage>): Boolean {
        val stored = messages.mapNotNull { message ->
            SessionLogCodec.encode(message).also { stored ->
                if (stored == null) {
                    logger.warn(
                        "Session conversation: dropping an unsupported {} message from the conversation base",
                        message.javaClass.simpleName,
                    )
                }
            }
        }
        val chars = stored.sumOf { message ->
            (message.text?.length ?: 0) + message.toolCalls.sumOf { it.arguments.length }
        }
        if (chars > SessionLogCodec.REWRITE_MAX_CHARS) {
            logger.warn(
                "Session conversation: the produced conversation is {} chars, over the {} char rewrite bound — " +
                    "keeping the previous base and the transcript instead",
                chars, SessionLogCodec.REWRITE_MAX_CHARS,
            )
            return false
        }
        append(SessionLogRow(kind = SessionLogKind.REWRITE, messages = stored))
        return true
    }

    /**
     * Start a task: label it and make everything before it foldable.
     *
     * The instruction is the user's own text (never the `## Session context` block the
     * runner appends), so the transcript carries what was actually asked. The row also
     * opens the rewind point for [taskId]: the projection records where the conversation
     * stood when the task began.
     */
    fun beginTask(instruction: String, taskId: String? = null) {
        val index = projection().taskCount + 1
        // Same redaction and line-collapsing as the live event log: this text is
        // persisted and re-sent to the model, so a credential that reaches a tool
        // argument must not survive in it.
        val text = AgentTaskEventSanitizer.preview(instruction, INSTRUCTION_CHARS) ?: "(no instruction)"
        append(
            SessionLogRow(
                kind = SessionLogKind.TASK_START,
                taskId = taskId?.takeIf { it.isNotBlank() },
                taskIndex = index,
                text = "#$index $text",
            )
        )
    }

    /**
     * Remember one live step of the running task.
     *
     * The runner feeds every event of the run through here, so the transcript is the
     * run's real conversation and not a post-hoc summary: the model's messages, the
     * tools it called with their arguments, what the tools answered, and steering lines.
     * Usage and round markers are deliberately dropped — they are statistics, not
     * context. Every field goes through [AgentTaskEventSanitizer], exactly like the live
     * event log, because the transcript is persisted and sent back to the model.
     */
    fun noteEvent(event: AgentRunEvent) {
        when (event.type) {
            AgentRunEvent.MODEL_TEXT -> AgentTaskEventSanitizer.preview(event.text, MODEL_CHARS)
                ?.let { append(turn(MODEL, it)) }

            AgentRunEvent.TOOL_CALL -> {
                val tool = event.tool?.takeIf { it.isNotBlank() } ?: "tool"
                val arguments = AgentTaskEventSanitizer.arguments(event.tool, event.arguments) ?: "{}"
                append(turn(TOOL, "$tool(${arguments.take(ARGS_CHARS)})"))
            }

            AgentRunEvent.TOOL_RESULT -> {
                val tool = event.tool?.takeIf { it.isNotBlank() } ?: "tool"
                val detail = AgentTaskEventSanitizer.preview(event.text, RESULT_CHARS)
                val outcome = when {
                    event.ok == false -> detail?.let { "FAILED: $it" } ?: "FAILED"
                    else -> detail ?: "ok"
                }
                val duration = event.durationMs?.takeIf { it >= 1_000 }?.let { " in ${formatElapsed(it)}" }.orEmpty()
                append(turn(RESULT, "$tool: $outcome$duration"))
            }

            AgentRunEvent.STEER -> AgentTaskEventSanitizer.preview(event.text, STEER_CHARS)
                ?.let { append(turn(USER, "steering: $it")) }
        }
    }

    /**
     * Remember a steering line that arrived after the last model round.
     *
     * It was never delivered to the model, so it is not part of the transcript as a
     * steering turn would be; it is kept here as an explicit user instruction so the
     * next task still honors it (and the live view reports it, see
     * [AgentTaskEvent.TYPE_STEER_UNDELIVERED]).
     *
     * @param kind what was typed — `steering` (mid-run) or `follow-up` (at the stop
     *   point); the transcript names it so the next task can tell them apart
     */
    fun noteUserInput(messages: List<String>, kind: String = "steering") {
        messages.forEach { message ->
            val text = AgentTaskEventSanitizer.preview(message, STEER_CHARS) ?: return@forEach
            append(turn(USER, "$kind (not delivered — the task ended first): $text"))
        }
    }

    /**
     * Close the running task with its outcome.
     *
     * The turn carries what the next task needs to reuse the work: the terminal word,
     * the duration, the files the run changed and — when it still exists — the
     * workspace directory they live in. Every task of a session runs in its OWN
     * workspace, so a bare relative name would point at an empty directory.
     */
    fun endTask(status: AgentTaskStatus) {
        append(turn(OUTCOME, describeOutcome(status)))
    }

    private fun describeOutcome(status: AgentTaskStatus): String {
        val finalState = status.agentHistory?.finalResult
        val elapsed = status.startedTime?.let { started ->
            status.finishTime?.let { finished ->
                java.time.Duration.between(started, finished).toMillis()
            }
        }
        val files = (finalState?.filesChanged?.takeIf { it.isNotEmpty() } ?: status.deliverables)
            .orEmpty()
            .filter { it.isNotBlank() }
            .take(MAX_FILES)
            .map { if (it.length > FILE_CHARS) it.take(FILE_CHARS) + "…" else it }
        val workspace = workspaceStillThere(status.workspace)
        return buildString {
            append(statusWordOf(status))
            elapsed?.takeIf { it >= 1_000 }?.let { append(" in ").append(formatElapsed(it)) }
            // A failed/cancelled run has no model closing report worth relying on, so
            // the reason is what the next task must know (redacted like the event log).
            val reason = if (status.statusCode == ResourceStatus.SC_OK) null
            else AgentTaskEventSanitizer.preview(status.failureReason ?: status.message, OUTCOME_REASON_CHARS)
            reason?.let { append(" — ").append(it) }
            if (files.isNotEmpty()) append(" · files: ").append(files.joinToString(", "))
            workspace?.let { append(" · workspace: ").append(it) }
        }.take(OUTCOME_CHARS)
    }

    /**
     * [path] when it is still a readable directory, else `null`.
     *
     * A merged coding worktree is gone by the time the next task starts; a dead path
     * is worse than none.
     */
    private fun workspaceStillThere(path: String?): String? = path
        ?.takeIf { it.isNotBlank() }
        ?.takeIf { runCatching { Files.isDirectory(Path.of(it)) }.getOrDefault(false) }
        ?.let { if (it.length > WORKSPACE_CHARS) it.take(WORKSPACE_CHARS) + "…" else it }

    /** True when the rendered transcript crossed the configured budget. */
    fun needsCompression(): Boolean = renderTranscript().length > budgetChars

    /**
     * The transcription the model must compact — everything foldable plus the memory
     * already produced by earlier folds, so a second compression never loses what the
     * first one kept.
     */
    fun compressionInput(): String = buildString {
        compressed?.takeIf { it.isNotBlank() }?.let {
            appendLine("## Session memory already compressed")
            appendLine()
            appendLine(it)
            appendLine()
        }
        appendLine("## Transcript to compact")
        appendLine()
        append(renderFoldable())
    }.trimEnd()

    /**
     * The compression instruction (the "compression prompt").
     *
     * It asks for a factual record of the transcript and states nothing about which
     * goal is current, what to keep first, or what must not be lost: the transcript is
     * the evidence and the meaning of it belongs to the model that reads the record.
     * A deployment that wants a policy here supplies one externally
     * (`browser4.agent.systemPrompt.*`, see `CliAgentPrompt`).
     */
    fun compressionSystemInstruction(): String = """
        You compact the transcript of an agent session.

        The input is the session's actual conversation: what the user asked, the agent's
        messages, the tool calls with their results, and the steering lines typed into it.

        Write a compact factual record of that conversation. State only what the transcript
        states: the instructions as they were worded, the decisions, paths, URLs, selectors,
        ids, formats, error strings and numbers, and how each task ended. Do not add goals,
        priorities, recommendations or conclusions that the transcript does not contain.

        Output only the record, at most about ${(memoryChars / CHARS_PER_TOKEN).coerceAtLeast(200)} tokens.
    """.trimIndent()

    /**
     * Replace the folded rows with [memory].
     *
     * The newest task's turns are kept raw: they are what the next instruction most
     * likely refers to. When the session has only one task (nothing began after it),
     * everything is foldable and only the memory remains. The `compaction` row records
     * the boundary (the seq of the first kept turn), so the projection folds exactly the
     * same region on every later read and after a restart.
     */
    fun adoptCompressed(memory: String) {
        val projection = projection()
        val firstKeptSeq = if (projection.currentTaskStart in 1 until projection.turns.size) {
            projection.turnSeqs[projection.currentTaskStart]
        } else {
            SessionProjector.SHADOW_ALL
        }
        append(
            SessionLogRow(
                kind = SessionLogKind.COMPACTION,
                summary = memory.trim().takeIf { it.isNotBlank() },
                firstKeptSeq = firstKeptSeq,
                taskCount = projection.taskCount,
            )
        )
    }

    /**
     * The `## Session context` block for the next task's instruction, or `""` when this
     * session has nothing to remember yet.
     */
    fun renderForPrompt(): String {
        val turns = projection().turns
        val compressed = compressed
        if (turns.isEmpty() && compressed.isNullOrBlank()) return ""
        return buildString {
            appendLine(SESSION_BLOCK_MARKER)
            appendLine()
            appendLine(
                "This session already ran ${tasks} task(s). The transcript below is the actual " +
                    "conversation of those tasks: what was asked, the agent's messages, the tool calls " +
                    "with their results, the steering lines typed into them, and how each task ended."
            )
            compressed?.takeIf { it.isNotBlank() }?.let {
                appendLine()
                appendLine(SESSION_MEMORY_MARKER)
                appendLine()
                appendLine(it.trim())
            }
            if (turns.isNotEmpty()) {
                appendLine()
                appendLine("### Transcript")
                appendLine()
                append(renderTurns(turns))
            }
        }.trimEnd()
    }

    /** The turns that a compression would fold (everything before the newest task). */
    private fun renderFoldable(): String {
        val projection = projection()
        val turns = projection.turns
        val foldable = if (projection.currentTaskStart in 1..turns.size) {
            turns.take(projection.currentTaskStart)
        } else {
            turns
        }
        return renderTurns(foldable)
    }

    private fun renderTranscript(): String = buildString {
        compressed?.takeIf { it.isNotBlank() }?.let { appendLine(it); appendLine() }
        append(renderTurns(projection().turns))
    }

    private fun renderTurns(items: List<SessionTurn>): String = items.joinToString("\n") { turn ->
        when (turn.role) {
            TASK -> turn.text
            OUTCOME -> "  → ${turn.text}"
            MODEL -> "  model: ${turn.text}"
            TOOL -> "  tool: ${turn.text}"
            RESULT -> "  result: ${turn.text}"
            USER -> "  user: ${turn.text}"
            else -> "  ${turn.role}: ${turn.text}"
        }
    }

    companion object {
        /** Process-wide switch: `browser4.agent.session.contextEnabled` (default true). */
        const val ENABLED_KEY = "browser4.agent.session.contextEnabled"

        /**
         * Transcript budget in estimated tokens:
         * `browser4.agent.session.contextTokens` (default 24000).
         *
         * Over budget the runner compacts the older turns with
         * [compressionSystemInstruction] instead of dropping them.
         */
        const val TOKENS_KEY = "browser4.agent.session.contextTokens"

        /**
         * Size of the compressed memory block in estimated tokens:
         * `browser4.agent.session.memoryTokens` (default 2000).
         */
        const val MEMORY_TOKENS_KEY = "browser4.agent.session.memoryTokens"

        /**
         * How long a persisted conversation stays readable, in minutes:
         * `browser4.agent.session.contextTtlMinutes` (default 720).
         *
         * A restart is what the persistence is for, and that is seconds to minutes
         * away from the last task. Without an expiry, reusing a session id next week
         * (a `-s work` the user types again) would inherit a completely unrelated
         * session's tasks. `0` (or a negative value) keeps the conversation in memory
         * only.
         */
        const val TTL_KEY = "browser4.agent.session.contextTtlMinutes"

        /** The conventional chars-per-token estimate used everywhere in this engine. */
        const val CHARS_PER_TOKEN = 4

        /** Default transcript budget (~96 KB of prompt). */
        const val DEFAULT_CONTEXT_TOKENS = 24_000

        /** Default compressed-memory budget (~8 KB). */
        const val DEFAULT_MEMORY_TOKENS = 2_000

        /** Default lifetime of a persisted conversation (12 hours). */
        const val DEFAULT_TTL_MINUTES = 720L

        /**
         * Smallest transcript budget the injection honours (≈500 tokens).
         *
         * Below this a single task's transcript would immediately be compressed on
         * every turn, which costs more than it saves.
         */
        const val MIN_BUDGET_CHARS = 2_000

        /** Bound on the remembered instruction of one task. */
        internal const val INSTRUCTION_CHARS = 200

        /** Bound on one remembered model message. */
        internal const val MODEL_CHARS = 600

        /** Bound on one remembered tool-call argument JSON. */
        internal const val ARGS_CHARS = 300

        /** Bound on one message line inside a branch summary's input. */
        internal const val SUMMARY_MESSAGE_CHARS = 800

        /**
         * How many rewind checkpoints a session keeps (oldest dropped first).
         *
         * A handful is enough to go back a few tasks; an unbounded set would keep every
         * intermediate point of a long session addressable for no benefit.
         */
        const val MAX_REWIND_CHECKPOINTS = 8

        /** Bound on one remembered tool result. */
        internal const val RESULT_CHARS = 300

        /** Bound on one remembered steering line. */
        internal const val STEER_CHARS = 300

        /** Bound on the outcome turn. */
        internal const val OUTCOME_CHARS = 400

        /** Bound on the failure reason inside the outcome turn. */
        internal const val OUTCOME_REASON_CHARS = 200

        internal const val MAX_FILES = 8
        internal const val FILE_CHARS = 120

        /** Bound on the rendered workspace path. */
        internal const val WORKSPACE_CHARS = 200

        internal const val TASK = "task"
        internal const val MODEL = "model"
        internal const val TOOL = "tool"
        internal const val RESULT = "result"
        internal const val USER = "user"
        internal const val OUTCOME = "outcome"

        /**
         * The conversation a session should keep, or `null` when the feature is
         * switched off (`browser4.agent.session.contextEnabled=false`).
         *
         * @param sessionKey the transport session id this runner serves (the CLI's
         *   `-s` name / the interactive session's own id). When it is non-blank the
         *   conversation is persisted under it; `null` — or `contextTtlMinutes<=0` —
         *   keeps it in memory only.
         */
        fun fromConf(conf: ImmutableConfig, sessionKey: String? = null): SessionConversation? {
            val conversation = fromSettings(
                enabled = conf.getBoolean(ENABLED_KEY, true),
                tokens = conf.get(TOKENS_KEY)?.trim()?.toIntOrNull(),
                memoryTokens = conf.get(MEMORY_TOKENS_KEY)?.trim()?.toIntOrNull(),
            ) ?: return null
            val ttl = conf.get(TTL_KEY)?.trim()?.toLongOrNull() ?: DEFAULT_TTL_MINUTES
            SessionConversationStore.open(sessionKey, ttl)?.let { conversation.attach(it) }
            return conversation
        }

        /**
         * [fromConf] as a pure function of the settings, so the switch and the budgets
         * can be unit-tested without an [ImmutableConfig].
         *
         * A non-positive transcript budget disables the injection instead of shipping a
         * block that is compressed on arrival.
         */
        fun fromSettings(enabled: Boolean, tokens: Int?, memoryTokens: Int? = null): SessionConversation? {
            if (!enabled) return null
            val resolved = tokens ?: DEFAULT_CONTEXT_TOKENS
            if (resolved <= 0) return null
            val memory = memoryTokens ?: DEFAULT_MEMORY_TOKENS
            return SessionConversation(
                budgetChars = resolved * CHARS_PER_TOKEN,
                memoryChars = memory.coerceAtLeast(0) * CHARS_PER_TOKEN,
            )
        }
    }
}

/**
 * The instruction without the `## Session context` block this session appended.
 *
 * The block is appended after the task text (and after a resume block), so it is
 * always a suffix: cutting at its heading recovers what the user actually asked
 * for. Storing the block as the submitted task would nest blocks on a later resume
 * and misreport the task in `agent status`.
 */
internal fun stripSessionBlock(instruction: String): String {
    val index = instruction.indexOf("\n$SESSION_BLOCK_MARKER")
    if (index >= 0) return instruction.substring(0, index).trimEnd()
    return if (instruction.startsWith(SESSION_BLOCK_MARKER)) "" else instruction
}

/**
 * Strip the session block from every recorded instruction of [history].
 *
 * The prompt that RAN carried the block; the record must not. It is a per-run
 * prelude of up to a few tens of KB, and left in place it multiplies into every
 * published history snapshot — `command_result.agentHistory`, the JSONL task rows and
 * the next run's rendered Execution History — while `status.submittedTask` already
 * holds the real task text.
 */
internal fun stripSessionBlockFromHistory(history: AgentHistory?) {
    history?.states?.forEach { state ->
        if (state.instruction.contains(SESSION_BLOCK_MARKER)) {
            state.instruction = stripSessionBlock(state.instruction)
        }
    }
}

/**
 * Durable home of one session's log, so a backend restart no longer wipes the context of
 * a live session.
 *
 * ## Why a file, why an entry log
 *
 * The conversation used to live only in the runner's memory, and then as one full
 * session snapshot per task start/end. A snapshot row has to be rewritten as a whole
 * (so it grows quadratically with the conversation and cannot replay a compaction), and
 * it could not carry the real messages. This store keeps the **entry log** instead: one
 * row per [SessionLogRow], appended, folded through [SessionProjection]. Rows are written
 * to the same `agent` data directory as the task registry, and every row is bounded
 * before it is stored, so the file stays proportional to the conversation.
 *
 * ## Expiry and compaction
 *
 * [restore] drops a session whose newest row is older than the configured TTL, so a
 * reused session id cannot resurrect a dead session. Once the file crosses
 * [COMPACTION_SIZE_THRESHOLD_BYTES] a restore folds it per session
 * ([SessionProjector.fold]): the rows a compaction shadowed are dropped and the newest
 * baseline is kept. Folding never ages a session out — the sidebar lists this log as
 * history, and only [restore]'s window decides what a next task inherits.
 */
internal class SessionConversationStore(
    val sessionId: String,
    private val persistence: JsonlPersistence<SessionLogRow>,
    private val ttlMinutes: Long,
) {
    /** The TTL window in millis; `SessionConversation.attach` needs it to detect expiry. */
    internal val ttlMillis: Long get() = ttlMinutes * 60_000L

    /** Every row of this session, in append order. */
    fun rows(): List<SessionLogRow> = persistence.readAll().filter { it.sessionId == sessionId }

    /**
     * The projection of this session's rows, or `null` when there is nothing (or nothing
     * recent enough) to restore.
     *
     * Never throws to the caller: a corrupt row is skipped by [JsonlPersistence] and an
     * unreadable file means "nothing to restore", so the conversation starts empty
     * instead of failing the run.
     */
    fun restore(now: Long = System.currentTimeMillis()): SessionProjection? {
        val rows = rows()
        compactIfNeeded()
        if (rows.isEmpty()) return null
        if (now - rows.maxOf { it.updatedAt } > ttlMillis) return null
        return SessionProjector.project(rows)
    }

    /** Append one entry; appends are serialized by [JsonlPersistence]. */
    fun append(row: SessionLogRow) {
        persistence.append(row)
    }

    /**
     * Fold the log per session when it grew too big.
     *
     * Every session keeps the rows its newest compaction did not shadow
     * ([SessionProjector.fold]), so the file shrinks without changing what any session
     * projects. Folding keeps every session, whatever its age: the log is the history the
     * console's sidebar lists, and history is not aged out — the TTL only decides what
     * the *next task* inherits ([restore]).
     *
     * Runs inside the persistence's own lock ([JsonlPersistence.rewrite] with a supplier),
     * so a row appended by a peer session is re-read and kept instead of vanishing between
     * the scan and the replacement.
     */
    internal fun compactIfNeeded() {
        if (persistence.sizeInBytes() <= COMPACTION_SIZE_THRESHOLD_BYTES) return
        persistence.rewrite {
            persistence.readAll().groupBy { it.sessionId }.values.flatMap { SessionProjector.fold(it) }
        }
    }

    companion object {
        /** Above this size a restore folds the file (see [compactIfNeeded]). */
        const val COMPACTION_SIZE_THRESHOLD_BYTES = 4L * 1024 * 1024

        private val sharedPersistences = ConcurrentHashMap<Path, JsonlPersistence<SessionLogRow>>()

        /** `agent-session-context.jsonl`, beside the task registry. */
        fun defaultPath(): Path = StatefulAgentRunner.agentPersistencePath()
            .resolveSibling("agent-session-context.jsonl")

        /** The one persistence instance per file in this process. */
        fun shared(persistencePath: Path = defaultPath()): JsonlPersistence<SessionLogRow> =
            sharedPersistences.computeIfAbsent(persistencePath) { path ->
                JsonlPersistence(
                    file = path,
                    clazz = SessionLogRow::class,
                    objectMapper = pulsarObjectMapper(),
                )
            }

        /**
         * The store for [sessionKey], or `null` when there is nothing to persist to.
         *
         * `null` for a blank key, for a non-positive TTL (persistence switched off) and
         * for the backend's anonymous DEFAULT session: every session-less caller
         * (`agent run --coding`, an MCP client that sends no `sessionId`) shares that
         * pool, so persisting it would make unrelated one-shot tasks inherit each
         * other's context across restarts — the exact surprise the per-session context
         * exists to avoid. It keeps its in-memory conversation as before.
         *
         * @param persistencePath overridable so tests never touch the real data dir
         */
        fun open(
            sessionKey: String?,
            ttlMinutes: Long,
            persistencePath: Path = defaultPath(),
        ): SessionConversationStore? {
            val key = sessionKey
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it != DEFAULT_SESSION_ID }
                ?: return null
            if (ttlMinutes <= 0) return null
            return SessionConversationStore(key, shared(persistencePath), ttlMinutes)
        }
    }
}

/** How a terminal status is remembered in the transcript. */
private fun statusWordOf(status: AgentTaskStatus): String = when {
    status.cancelled -> "cancelled"
    status.statusCode == ResourceStatus.SC_OK -> "done"
    else -> "failed"
}

/** `2m 13s` / `45s` — short, because it rides in a transcript turn. */
internal fun formatElapsed(elapsedMs: Long): String {
    val totalSeconds = (elapsedMs / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return if (minutes > 0) "${minutes}m ${seconds}s" else "${seconds}s"
}
