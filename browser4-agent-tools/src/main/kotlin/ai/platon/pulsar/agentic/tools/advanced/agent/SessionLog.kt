package ai.platon.pulsar.agentic.tools.advanced.agent

import dev.langchain4j.agent.tool.ToolExecutionRequest
import dev.langchain4j.data.message.AiMessage
import dev.langchain4j.data.message.ChatMessage
import dev.langchain4j.data.message.SystemMessage
import dev.langchain4j.data.message.ToolExecutionResultMessage
import dev.langchain4j.data.message.UserMessage

/**
 * One turn of a session's conversation, as the next task reads it.
 *
 * The session keeps the ACTUAL conversation of its earlier tasks instead of a
 * per-task summary: what the user asked (and every steering line typed into it), what
 * the model said, which tools it called and what they answered, and how each task
 * ended. That is what the next task receives, so it can pick up the work instead of
 * being told about it.
 *
 * @property role one of [SessionConversation.TASK] / [MODEL] / [TOOL] / [RESULT] /
 *   [USER] / [OUTCOME]
 * @property text the turn, already collapsed to one bounded line
 */
internal data class SessionTurn(
    val role: String,
    val text: String,
)

/**
 * The `kind` discriminator of a [SessionLogRow].
 *
 * Rows written before the entry log existed have no `kind` at all; they are read as
 * [LEGACY_SNAPSHOT] so an old `agent-session-context.jsonl` keeps listing and rendering
 * its sessions.
 */
internal object SessionLogKind {
    /** A task was submitted: it opens a rewind point and contributes `#N <instruction>`. */
    const val TASK_START = "task_start"

    /** One line of the console transcript (model text, tool call, result, steering, outcome). */
    const val TURN = "turn"

    /** One real conversation message (system / user / assistant / tool result). */
    const val MESSAGE = "message"

    /** The message base was rewritten wholesale (inner-loop compaction, divergence). */
    const val REWRITE = "rewrite"

    /** The model compacted the transcript into a memory block. */
    const val COMPACTION = "compaction"

    /** A rewound branch was summarized and appended to the conversation. */
    const val BRANCH_SUMMARY = "branch_summary"

    /** One projected message is dropped or replaced. */
    const val CONTEXT_EDIT = "context_edit"

    /**
     * A whole-session baseline snapshot.
     *
     * Written by older builds (one full snapshot row per task start/end). The newest one
     * is the baseline of the projection; [SessionConversation.clear] writes an empty one
     * to truncate a session logically, so a cleared session neither restores nor renders.
     */
    const val LEGACY_SNAPSHOT = "legacy_snapshot"
}

/**
 * One tool call carried by a persistent conversation message.
 *
 * @property id the provider-assigned call id, used to pair the call with its result
 * @property name the tool name the model asked for
 * @property arguments the raw JSON arguments, bounded before it is stored
 */
internal data class SessionLogToolCall(
    val id: String = "",
    val name: String = "",
    val arguments: String = "",
)

/**
 * A conversation message in its persisted form.
 *
 * @property role one of [SessionLogCodec.ROLE_SYSTEM] / `ROLE_USER` / `ROLE_ASSISTANT` /
 *   `ROLE_TOOL`
 * @property text the message text, bounded before it is stored
 * @property toolCalls the assistant's tool calls, empty for every other role
 * @property toolCallId the call id a tool result answers
 * @property toolName the tool name a tool result answers
 */
internal data class SessionLogMessage(
    val role: String = "",
    val text: String? = null,
    val toolCalls: List<SessionLogToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
)

/**
 * One row of the session log (`agent-session-context.jsonl`).
 *
 * The file is an append-only log of **entries**, not a series of whole-session
 * snapshots: every task start, transcript turn, real conversation message, compaction,
 * branch summary and context edit is its own row. The context the next task inherits is
 * a projection of those rows ([SessionProjection]), so a backend restart restores the
 * real conversation instead of folding a text transcript, and a rewind survives the
 * restart too.
 *
 * A row is one flat record whose meaning is selected by [kind]. The legacy fields
 * ([taskCount], [currentTaskStart], [compressed], [turns]) exist so a row written by a
 * previous build deserializes into this class unchanged and is read as
 * [SessionLogKind.LEGACY_SNAPSHOT].
 *
 * @property sessionId the transport session id this row belongs to
 * @property updatedAt epoch millis of the write, also the TTL's clock
 * @property seq per-session monotonic counter assigned at append time; ordering is
 *   `(updatedAt, seq)` so concurrent writers stay deterministic
 * @property kind the discriminator, see [SessionLogKind]; blank means a legacy row
 * @property taskId the task id a `task_start` opened a rewind point for
 * @property taskIndex the `#N` label of a task
 * @property text the instruction of a `task_start`, the line of a `turn`
 * @property role the turn role (`task`/`model`/...) of a `turn`
 * @property messages the payload of a `message` row (exactly one) or of a `rewrite` row
 * @property summary the memory of a `compaction`, the note of a `branch_summary`
 * @property firstKeptSeq rows older than this are shadowed by a `compaction`;
 *   [SessionProjector.SHADOW_ALL] means "everything before this row"
 * @property fromSeq the message seq a `branch_summary` abandons
 * @property targetSeq the message seq a `context_edit` addresses
 * @property omit true drops the targeted message, false replaces it with [replacementText]
 * @property replacementText the text a `context_edit` substitutes
 * @property taskCount the task count at the time of a baseline/compaction row
 * @property currentTaskStart the newest task's first turn, for a baseline row
 * @property compressed the memory a baseline row already carried
 * @property turns the transcript a baseline row carried
 */
internal data class SessionLogRow(
    val sessionId: String = "",
    val updatedAt: Long = 0L,
    val seq: Long = 0L,
    val kind: String = "",
    val taskId: String? = null,
    val taskIndex: Int = 0,
    val text: String? = null,
    val role: String? = null,
    val messages: List<SessionLogMessage> = emptyList(),
    val summary: String? = null,
    val firstKeptSeq: Long? = null,
    val fromSeq: Long? = null,
    val targetSeq: Long? = null,
    val omit: Boolean = false,
    val replacementText: String? = null,
    val taskCount: Int = 0,
    val currentTaskStart: Int = 0,
    val compressed: String? = null,
    val turns: List<SessionTurn> = emptyList(),
) {
    /**
     * [kind], with a missing discriminator resolved to [SessionLogKind.LEGACY_SNAPSHOT].
     *
     * A function rather than a property: a synthetic getter would be serialized into
     * every row by Jackson.
     */
    fun effectiveKind(): String = kind.ifBlank { SessionLogKind.LEGACY_SNAPSHOT }
}

/**
 * [ChatMessage] ↔ [SessionLogMessage] conversion, with the storage bounds.
 *
 * The persisted conversation must not grow without bound: one tool result can be
 * megabytes, and it rides in the next task's prompt. [MESSAGE_CHARS] keeps the head and
 * the tail of a long text (the middle is what a model rarely needs) and
 * [TOOL_ARGUMENTS_CHARS] bounds one tool-call argument JSON.
 *
 * The bound is applied on the way IN, and the bounded projection is what the agent
 * receives, so what the agent produces still extends the projection by value and the log
 * only has to append the new suffix ([SessionConversation.adoptConversationMessages]).
 */
internal object SessionLogCodec {
    const val ROLE_SYSTEM = "system"
    const val ROLE_USER = "user"
    const val ROLE_ASSISTANT = "assistant"
    const val ROLE_TOOL = "tool"

    /** Persisted size of one message text (head + elision marker + tail). */
    const val MESSAGE_CHARS = 20_000

    /** Persisted size of one tool-call argument JSON. */
    const val TOOL_ARGUMENTS_CHARS = 4_000

    /**
     * Largest `rewrite` row worth keeping: above this the row is dropped and the session
     * keeps its previous message base plus the transcript, because resending that many
     * characters is exactly what the compaction exists to avoid.
     */
    const val REWRITE_MAX_CHARS = 1_000_000

    /** [message] in its persisted form, or `null` for a message kind the log does not carry. */
    fun encode(message: ChatMessage): SessionLogMessage? = when (message) {
        is SystemMessage -> SessionLogMessage(ROLE_SYSTEM, bound(message.text() ?: ""))

        is UserMessage -> SessionLogMessage(ROLE_USER, bound(message.singleText() ?: ""))

        is AiMessage -> SessionLogMessage(
            role = ROLE_ASSISTANT,
            text = message.text()?.let { bound(it) },
            toolCalls = message.toolExecutionRequests().orEmpty().map { request ->
                SessionLogToolCall(
                    id = request.id() ?: "",
                    name = request.name() ?: "",
                    arguments = bound(request.arguments() ?: "", TOOL_ARGUMENTS_CHARS),
                )
            },
        )

        is ToolExecutionResultMessage -> SessionLogMessage(
            role = ROLE_TOOL,
            text = bound(message.text() ?: ""),
            toolCallId = message.id(),
            toolName = message.toolName(),
        )

        else -> null
    }

    /** The chat message a `message` row carries, or `null` when the row carries none. */
    fun decode(row: SessionLogRow): ChatMessage? = row.messages.firstOrNull()?.let { decode(it) }

    /** A stored message back to its [ChatMessage]. */
    fun decode(message: SessionLogMessage): ChatMessage? = when (message.role) {
        ROLE_SYSTEM -> SystemMessage.from(message.text.orEmpty())

        ROLE_USER -> UserMessage.from(message.text.orEmpty())

        ROLE_ASSISTANT -> {
            val requests = message.toolCalls.map { call ->
                ToolExecutionRequest.builder()
                    .id(call.id)
                    .name(call.name)
                    .arguments(call.arguments)
                    .build()
            }
            if (message.text == null && requests.isNotEmpty()) {
                AiMessage.from(requests)
            } else {
                AiMessage.from(message.text.orEmpty(), requests)
            }
        }

        ROLE_TOOL -> ToolExecutionResultMessage.from(
            message.toolCallId.orEmpty(),
            message.toolName.orEmpty(),
            message.text.orEmpty(),
        )

        else -> null
    }

    /** The persisted role of [message], used when a `context_edit` replaces its text. */
    fun roleOf(message: ChatMessage): String = when (message) {
        is SystemMessage -> ROLE_SYSTEM
        is UserMessage -> ROLE_USER
        is AiMessage -> ROLE_ASSISTANT
        is ToolExecutionResultMessage -> ROLE_TOOL
        else -> ROLE_USER
    }

    /**
     * [text] cut to [max] characters, keeping the head and the tail.
     *
     * The elision marker states how much was dropped, so a model reading the persisted
     * conversation knows the middle is missing instead of believing a truncated tool
     * output is complete.
     */
    fun bound(text: String, max: Int = MESSAGE_CHARS): String {
        if (text.length <= max) return text
        val head = max / 2
        val tail = max - head
        val elided = text.length - head - tail
        return buildString(max + 64) {
            append(text, 0, head)
            append("\n…[").append(elided).append(" chars elided]…\n")
            append(text, text.length - tail, text.length)
        }
    }
}
