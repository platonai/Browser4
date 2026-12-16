package ai.platon.pulsar.agentic.tools.advanced.agent

import dev.langchain4j.data.message.ChatMessage
import dev.langchain4j.data.message.UserMessage

/**
 * The context one session inherits, folded out of its [SessionLogRow] entries.
 *
 * This is the read side of the session log: the log is append-only, and everything the
 * next task receives — the real conversation, the console transcript, the model-written
 * memory, the rewind points — is a *projection* of the rows, never a stored snapshot.
 * The consequence that matters: a backend restart can rebuild the same projection from
 * the file, so the next task continues the real conversation (tool calls and their
 * results included) instead of being told about it, and a rewind still works.
 *
 * @property messages the conversation the next task continues, system prompt excluded
 * @property messageSeqs the log seq of each message, parallel to [messages]; a rewind
 *   point and a `context_edit` address messages by these
 * @property turns the transcript the prompt renders, oldest first
 * @property turnSeqs the log seq of each turn, parallel to [turns]
 * @property compressed the model-written memory that replaced folded-away rows
 * @property taskCount how many tasks this session already began
 * @property currentTaskStart index in [turns] of the newest task's first turn
 * @property rewindPoints task id → the message seq the conversation ended at before that
 *   task started, so `agent run --rewind <task-id>` can go back to it
 * @property updatedAt epoch millis of the newest row
 * @property nextSeq the seq the next appended row of this session must use
 * @property hasConversation true when the session carries (or deliberately emptied) a
 *   real conversation, so the runner continues it instead of rendering the transcript
 */
internal data class SessionProjection(
    val messages: List<ChatMessage> = emptyList(),
    val messageSeqs: List<Long> = emptyList(),
    val turns: List<SessionTurn> = emptyList(),
    val turnSeqs: List<Long> = emptyList(),
    val compressed: String? = null,
    val taskCount: Int = 0,
    val currentTaskStart: Int = 0,
    val rewindPoints: Map<String, Long> = emptyMap(),
    val updatedAt: Long = 0L,
    val nextSeq: Long = 1L,
    val hasConversation: Boolean = false,
) {
    /**
     * The conversation as it was when [taskId] began, or `null` when the session has no
     * checkpoint for it.
     *
     * An empty list is a real answer ("before the first task"), which is why an unknown
     * task id is `null` and not `emptyList()`: a rewind to an empty conversation must
     * stay distinguishable from a rewind to an unknown one.
     */
    fun rewindStartOf(taskId: String): List<ChatMessage>? {
        val marker = rewindPoints[taskId] ?: return null
        return messages.filterIndexed { index, _ -> messageSeqs[index] <= marker }
    }
}

/**
 * Folds [SessionLogRow] entries into a [SessionProjection].
 *
 * Application order (see `.trae/specs/agent-session-log-projection/spec.md`):
 *
 * 1. order the session's rows by `(updatedAt, seq)`;
 * 2. take the newest baseline row ([SessionLogKind.LEGACY_SNAPSHOT]) as the starting
 *    point; rows before it belong to a truncated session and are ignored;
 * 3. replay the entries: `task_start` opens a rewind point and a `#N` turn, `turn`
 *    appends a transcript line, `message` appends a real message, `rewrite` resets the
 *    message base, `compaction` replaces the memory and shadows everything older than
 *    its `firstKeptSeq`, `branch_summary` appends a user message, `context_edit` drops
 *    or replaces one addressed message;
 * 4. derive `currentTaskStart` from the turns that survived, so a region the model
 *    compacted away is never folded twice.
 */
internal object SessionProjector {

    /**
     * `firstKeptSeq` value meaning "shadow everything that came before this row".
     *
     * A compaction that happens before the next task starts folds *every* turn it can
     * see, and the row cannot know its own seq yet; binding the boundary to the row
     * itself keeps the append order authoritative.
     */
    const val SHADOW_ALL = Long.MAX_VALUE

    /** Rows are replayed in write order; `seq` breaks a tie inside one millisecond. */
    private val ORDER = compareBy<SessionLogRow>({ it.updatedAt }, { it.seq })

    /**
     * The projection of [rows] (the rows of ONE session).
     *
     * @param includeMessages false when the caller only needs the transcript
     *   (`AgentSessionIndex` for the console sidebar): the messages are still counted for
     *   [SessionProjection.hasConversation], they are just not decoded into
     *   [ChatMessage]s.
     */
    fun project(rows: Collection<SessionLogRow>, includeMessages: Boolean = true): SessionProjection {
        if (rows.isEmpty()) return SessionProjection()

        val ordered = rows.sortedWith(ORDER)
        val baselineIndex = ordered.indexOfLast { it.effectiveKind() == SessionLogKind.LEGACY_SNAPSHOT }
        val baseline = if (baselineIndex >= 0) ordered[baselineIndex] else null
        val entries = if (baselineIndex >= 0) ordered.subList(baselineIndex + 1, ordered.size) else ordered

        var compressed = baseline?.compressed?.takeIf { it.isNotBlank() }
        var taskCount = baseline?.taskCount ?: 0
        val legacyTaskStart = baseline?.currentTaskStart ?: 0
        var updatedAt = baseline?.updatedAt ?: 0L
        var maxSeq = baseline?.seq ?: 0L
        var hasConversation = false
        val rewindPoints = LinkedHashMap<String, Long>()
        val turns = mutableListOf<Pair<Long, SessionTurn>>()
        val messages = mutableListOf<Pair<Long, ChatMessage>>()

        baseline?.turns?.forEachIndexed { index, turn ->
            // Negative seqs keep the baseline's turns ordered before every persisted row
            // while staying addressable: a compaction written after a restart points its
            // `firstKeptSeq` at one of these when the boundary falls inside the baseline.
            turns += (index - baseline.turns.size).toLong() to turn
        }

        for (row in entries) {
            updatedAt = maxOf(updatedAt, row.updatedAt)
            maxSeq = maxOf(maxSeq, row.seq)
            when (row.effectiveKind()) {
                SessionLogKind.TASK_START -> {
                    val index = row.taskIndex.takeIf { it > 0 } ?: (taskCount + 1)
                    taskCount = maxOf(taskCount, index)
                    turns += row.seq to SessionTurn(SessionConversation.TASK, row.text ?: "#$index")
                    val taskId = row.taskId?.takeIf { it.isNotBlank() } ?: continue
                    rewindPoints[taskId] = messages.lastOrNull()?.first ?: 0L
                }

                SessionLogKind.TURN -> {
                    turns += row.seq to SessionTurn(row.role ?: SessionConversation.MODEL, row.text.orEmpty())
                }

                SessionLogKind.MESSAGE -> {
                    hasConversation = true
                    if (includeMessages) SessionLogCodec.decode(row)?.let { messages += row.seq to it }
                }

                SessionLogKind.REWRITE -> {
                    hasConversation = true
                    if (includeMessages) {
                        messages.clear()
                        row.messages.forEach { stored ->
                            // The whole list shares the row's seq: it was written as one
                            // unit, and a rewind point recorded after it must include all
                            // of it.
                            SessionLogCodec.decode(stored)?.let { messages += row.seq to it }
                        }
                    }
                    // A rewind point recorded before this row addressed the OLD base, which
                    // no longer projects (the rewritten messages all carry this row's seq).
                    // Keep it and `rewindStartOf` resolves to an EMPTY list, which the
                    // runner reads as "before the first task" — `--rewind` would then
                    // replace the whole session with a branch summary. Dropping the point
                    // makes the rewind fail loudly, exactly like a compaction does below.
                    val stale = rewindPoints.filterValues { it < row.seq }.keys
                    rewindPoints.keys.removeAll(stale)
                }

                SessionLogKind.COMPACTION -> {
                    compressed = row.summary?.takeIf { it.isNotBlank() }
                    taskCount = maxOf(taskCount, row.taskCount)
                    val boundary = firstKeptOf(row)
                    turns.removeAll { it.first < boundary }
                    messages.removeAll { it.first < boundary }
                    // A rewind point whose conversation was shadowed can no longer be
                    // restored. Dropping it makes `--rewind` fail loudly instead of
                    // restoring an EMPTY conversation and wiping the session
                    // (`StatefulAgentRunner` treats an empty checkpoint as "before the
                    // first task"). `fold` removes the same points by removing their rows.
                    val stale = rewindPoints.filterValues { it < boundary }.keys
                    rewindPoints.keys.removeAll(stale)
                }

                SessionLogKind.BRANCH_SUMMARY -> {
                    val summary = row.summary.orEmpty()
                    if (summary.isNotBlank()) {
                        hasConversation = true
                        if (includeMessages) messages += row.seq to UserMessage.from(summary)
                        val preview = AgentTaskEventSanitizer.preview(summary, SessionConversation.STEER_CHARS)
                        turns += row.seq to SessionTurn(
                            SessionConversation.USER,
                            "branch summary: ${preview ?: "(empty)"}",
                        )
                    }
                }

                SessionLogKind.CONTEXT_EDIT -> {
                    val target = row.targetSeq ?: continue
                    val index = messages.indexOfFirst { it.first == target }
                    if (index < 0) continue
                    if (row.omit) {
                        messages.removeAt(index)
                    } else {
                        val text = row.replacementText ?: continue
                        val existing = messages[index].second
                        val replacement = SessionLogCodec.decode(
                            SessionLogMessage(
                                role = row.role ?: SessionLogCodec.roleOf(existing),
                                text = text,
                            )
                        )
                        if (replacement != null) messages[index] = target to replacement
                    }
                }

                SessionLogKind.LEGACY_SNAPSHOT -> {
                    // Only the newest baseline is applied; every earlier one is before
                    // `baselineIndex` and never reaches this loop.
                }

                else -> {
                    // A kind written by a newer build: ignored rather than failing the run.
                }
            }
        }

        val keptTurns = turns.map { it.second }
        val lastTaskStart = turns.indexOfLast { it.second.role == SessionConversation.TASK }
        val currentTaskStart = if (lastTaskStart >= 0) {
            lastTaskStart
        } else {
            legacyTaskStart.coerceIn(0, keptTurns.size)
        }

        return SessionProjection(
            messages = messages.map { it.second },
            messageSeqs = messages.map { it.first },
            turns = keptTurns,
            turnSeqs = turns.map { it.first },
            compressed = compressed,
            taskCount = taskCount,
            currentTaskStart = currentTaskStart,
            rewindPoints = rewindPoints.entries
                .toList()
                .takeLast(SessionConversation.MAX_REWIND_CHECKPOINTS)
                .associate { it.key to it.value },
            updatedAt = updatedAt,
            nextSeq = maxSeq + 1,
            hasConversation = hasConversation,
        )
    }

    /**
     * The rows worth keeping when the log is folded: the newest baseline, plus every row
     * the newest compaction did not shadow.
     *
     * Shadowed rows can no longer influence the projection, so dropping them shrinks the
     * file without changing a single answer of [project]. Rows of other sessions are
     * folded independently by the caller.
     */
    fun fold(rows: Collection<SessionLogRow>): List<SessionLogRow> {
        if (rows.isEmpty()) return emptyList()
        val ordered = rows.sortedWith(ORDER)
        val baselineIndex = ordered.indexOfLast { it.effectiveKind() == SessionLogKind.LEGACY_SNAPSHOT }
        val baseline = if (baselineIndex >= 0) ordered[baselineIndex] else null
        val entries = if (baselineIndex >= 0) ordered.subList(baselineIndex + 1, ordered.size) else ordered
        val compaction = entries.lastOrNull { it.effectiveKind() == SessionLogKind.COMPACTION }
        val boundary = compaction?.let { firstKeptOf(it) } ?: Long.MIN_VALUE
        return buildList {
            baseline?.let { add(it) }
            addAll(entries.filter { it.seq >= boundary })
        }
    }

    /** The seq above which a `compaction` row keeps entries. */
    private fun firstKeptOf(row: SessionLogRow): Long =
        row.firstKeptSeq?.takeUnless { it == SHADOW_ALL } ?: row.seq
}
