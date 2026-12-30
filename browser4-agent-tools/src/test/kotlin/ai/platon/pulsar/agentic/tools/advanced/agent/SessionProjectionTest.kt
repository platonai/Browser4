package ai.platon.pulsar.agentic.tools.advanced.agent

import dev.langchain4j.data.message.UserMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * The projection of the session log: which rows survive a compaction, how a rewrite and a
 * context edit change the message base, where a rewind point falls, and what the log fold
 * is allowed to drop.
 *
 * Every row is built with `updatedAt == seq`, so the write order is explicit.
 */
@DisplayName("session projection")
class SessionProjectionTest {

    private fun taskStart(seq: Long, index: Int, taskId: String? = null, text: String = "#$index task") =
        SessionLogRow(
            updatedAt = seq, seq = seq, kind = SessionLogKind.TASK_START,
            taskId = taskId, taskIndex = index, text = text,
        )

    private fun turn(seq: Long, role: String, text: String) =
        SessionLogRow(updatedAt = seq, seq = seq, kind = SessionLogKind.TURN, role = role, text = text)

    private fun message(seq: Long, role: String, text: String) =
        SessionLogRow(
            updatedAt = seq, seq = seq, kind = SessionLogKind.MESSAGE,
            messages = listOf(SessionLogMessage(role, text)),
        )

    private fun user(seq: Long, text: String) = message(seq, SessionLogCodec.ROLE_USER, text)

    private fun texts(projection: SessionProjection) = projection.turns.map { it.text }

    @Test
    @DisplayName("turns and messages are projected in write order, with rewind points and counts")
    fun entriesAreProjectedInOrder() {
        val projection = SessionProjector.project(
            listOf(
                taskStart(1, 1, "t1", "#1 first"),
                turn(2, SessionConversation.MODEL, "model: hi"),
                user(3, "open it"),
                taskStart(4, 2, "t2", "#2 second"),
            )
        )

        assertEquals(listOf("#1 first", "model: hi", "#2 second"), texts(projection))
        assertEquals(listOf(UserMessage.from("open it")), projection.messages)
        assertEquals(2, projection.taskCount)
        assertEquals(2, projection.currentTaskStart, "the newest task's first turn")
        // The rewind point of a task is the conversation before it, addressed by message seq.
        assertEquals(0L, projection.rewindPoints["t1"])
        assertEquals(3L, projection.rewindPoints["t2"])
        assertEquals(listOf(UserMessage.from("open it")), projection.rewindStartOf("t2"))
        assertTrue(projection.rewindStartOf("t1")!!.isEmpty())
        assertNull(projection.rewindStartOf("unknown"))
        assertEquals(4L, projection.updatedAt)
        assertEquals(5L, projection.nextSeq)
    }

    @Test
    @DisplayName("a compaction shadows the tested rows and keeps the newest task raw")
    fun aCompactionShadowsOlderRows() {
        val projection = SessionProjector.project(
            listOf(
                taskStart(1, 1, "t1", "#1 first"),
                turn(2, SessionConversation.MODEL, "model: first task"),
                user(3, "old message"),
                taskStart(4, 2, "t2", "#2 second"),
                SessionLogRow(
                    updatedAt = 5, seq = 5, kind = SessionLogKind.COMPACTION,
                    summary = "memory", firstKeptSeq = 4, taskCount = 2,
                ),
            )
        )

        assertEquals(listOf("#2 second"), texts(projection))
        assertTrue(projection.messages.isEmpty(), "the shadowed message must not come back")
        assertEquals("memory", projection.compressed)
        assertEquals(2, projection.taskCount, "the count survives the fold")
        assertEquals(0, projection.currentTaskStart)
    }

    @Test
    @DisplayName("SHADOW_ALL folds every row the compaction could see")
    fun shadowAllFoldsEverything() {
        val projection = SessionProjector.project(
            listOf(
                taskStart(1, 1, "t1", "#1 only"),
                turn(2, SessionConversation.OUTCOME, "done"),
                SessionLogRow(
                    updatedAt = 3, seq = 3, kind = SessionLogKind.COMPACTION,
                    summary = "memory", firstKeptSeq = SessionProjector.SHADOW_ALL, taskCount = 1,
                ),
            )
        )

        assertTrue(projection.turns.isEmpty())
        assertTrue(projection.messages.isEmpty())
        assertEquals("memory", projection.compressed)
    }

    @Test
    @DisplayName("a context edit drops or replaces exactly the message it addresses")
    fun aContextEditDropsOrReplacesOneMessage() {
        val dropped = SessionProjector.project(
            listOf(
                user(1, "a"),
                user(2, "b"),
                SessionLogRow(updatedAt = 3, seq = 3, kind = SessionLogKind.CONTEXT_EDIT, targetSeq = 1, omit = true),
            )
        )
        assertEquals(listOf(UserMessage.from("b")), dropped.messages)

        val replaced = SessionProjector.project(
            listOf(
                user(1, "a"),
                user(2, "b"),
                SessionLogRow(
                    updatedAt = 3, seq = 3, kind = SessionLogKind.CONTEXT_EDIT,
                    targetSeq = 2, replacementText = "B",
                ),
            )
        )
        assertEquals(listOf(UserMessage.from("a"), UserMessage.from("B")), replaced.messages)
    }

    @Test
    @DisplayName("a branch summary appends a user message and a transcript turn")
    fun aBranchSummaryAppendsAUserMessage() {
        val projection = SessionProjector.project(
            listOf(
                user(1, "open it"),
                SessionLogRow(
                    updatedAt = 2, seq = 2, kind = SessionLogKind.BRANCH_SUMMARY,
                    summary = "the branch tried X", fromSeq = 1,
                ),
            )
        )

        assertEquals(
            listOf(UserMessage.from("open it"), UserMessage.from("the branch tried X")),
            projection.messages,
        )
        assertEquals(SessionConversation.USER, projection.turns.last().role)
        assertTrue(projection.turns.last().text.contains("branch summary: the branch tried X"))
        assertTrue(projection.hasConversation)
    }

    @Test
    @DisplayName("a rewrite replaces the message base instead of appending to it")
    fun aRewriteReplacesTheBase() {
        val projection = SessionProjector.project(
            listOf(
                user(1, "a"),
                user(2, "b"),
                SessionLogRow(
                    updatedAt = 3, seq = 3, kind = SessionLogKind.REWRITE,
                    messages = listOf(SessionLogMessage(SessionLogCodec.ROLE_USER, "c")),
                ),
            )
        )

        assertEquals(listOf(UserMessage.from("c")), projection.messages)
        assertTrue(projection.turns.isEmpty(), "a rewritten conversation changes messages, not turns")
    }

    @Test
    @DisplayName("the newest baseline resets everything written before it")
    fun aNewerBaselineResetsEarlierRows() {
        val projection = SessionProjector.project(
            listOf(
                SessionLogRow(
                    updatedAt = 1, seq = 0, taskCount = 1,
                    turns = listOf(SessionTurn(SessionConversation.TASK, "#1 old")),
                ),
                turn(2, SessionConversation.MODEL, "model: forgotten"),
                SessionLogRow(updatedAt = 3, seq = 3, kind = SessionLogKind.LEGACY_SNAPSHOT),
            )
        )

        assertTrue(projection.turns.isEmpty())
        assertEquals(0, projection.taskCount)
        assertEquals(3L, projection.updatedAt)
    }

    @Test
    @DisplayName("a baseline's own turns are addressable by a later compaction boundary")
    fun aCompactionCanKeepPartOfALegacyBaseline() {
        // Three legacy turns get the seqs -3, -2, -1; keeping from -1 keeps the last one.
        val projection = SessionProjector.project(
            listOf(
                SessionLogRow(
                    updatedAt = 1, seq = 0, taskCount = 3, currentTaskStart = 2,
                    turns = listOf(
                        SessionTurn(SessionConversation.TASK, "#1 one"),
                        SessionTurn(SessionConversation.TASK, "#2 two"),
                        SessionTurn(SessionConversation.TASK, "#3 three"),
                    ),
                ),
                SessionLogRow(
                    updatedAt = 2, seq = 1, kind = SessionLogKind.COMPACTION,
                    summary = "memory", firstKeptSeq = -1, taskCount = 3,
                ),
            )
        )

        assertEquals(listOf("#3 three"), texts(projection))
        assertEquals(0, projection.currentTaskStart)
        assertEquals("memory", projection.compressed)
    }

    @Test
    @DisplayName("a compaction drops the rewind points whose conversation it folded away")
    fun aCompactionDropsShadowedRewindPoints() {
        // A rewind to a task restores the conversation BEFORE it; a compaction shadows
        // everything before the newest task, so those checkpoints cannot be restored any
        // more. They must be reported unknown (null) — an empty list would make
        // `--rewind` replace the whole session with a branch summary.
        val projection = SessionProjector.project(
            listOf(
                taskStart(1, 1, "t1", "#1 first"),
                user(2, "old message"),
                taskStart(3, 2, "t2", "#2 second"),
                SessionLogRow(
                    updatedAt = 4, seq = 4, kind = SessionLogKind.COMPACTION,
                    summary = "memory", firstKeptSeq = 3, taskCount = 2,
                ),
            )
        )

        assertNull(projection.rewindStartOf("t1"))
        assertNull(projection.rewindStartOf("t2"))
        assertTrue(projection.rewindPoints.isEmpty())
    }

    @Test
    @DisplayName("a rewrite drops the rewind points it replaced instead of resolving them empty")
    fun aRewriteDropsRewindPointsRecordedBeforeIt() {
        // An inner-loop compaction ends the run with a rewritten base: every message of the
        // new base carries the rewrite row's seq, so a checkpoint recorded before it would
        // resolve to an EMPTY list — `--rewind` would replace the session with a branch
        // summary. The point must be reported unknown instead.
        val projection = SessionProjector.project(
            listOf(
                taskStart(1, 1, "t1", "#1 first"),
                user(2, "old message"),
                taskStart(3, 2, "t2", "#2 second"),
                SessionLogRow(
                    updatedAt = 4, seq = 4, kind = SessionLogKind.REWRITE,
                    messages = listOf(SessionLogMessage(SessionLogCodec.ROLE_USER, "compacted base")),
                ),
                taskStart(5, 3, "t3", "#3 third"),
            )
        )

        assertNull(projection.rewindStartOf("t1"), "a checkpoint before the rewrite is gone")
        assertNull(projection.rewindStartOf("t2"))
        assertEquals(
            listOf(UserMessage.from("compacted base")),
            projection.rewindStartOf("t3"),
            "a task that began after the rewrite still rewinds to it",
        )
    }

    @Test
    @DisplayName("the fold keeps the baseline and the rows after the compaction boundary")
    fun theFoldDropsOnlyShadowedRows() {
        val baseline = SessionLogRow(
            updatedAt = 1, seq = 0, taskCount = 1,
            turns = listOf(SessionTurn(SessionConversation.TASK, "#1 old")),
        )
        val shadowed = turn(2, SessionConversation.MODEL, "model: folded away")
        val compaction = SessionLogRow(
            updatedAt = 3, seq = 3, kind = SessionLogKind.COMPACTION,
            summary = "memory", firstKeptSeq = 3, taskCount = 1,
        )
        val kept = turn(4, SessionConversation.MODEL, "model: kept")

        val folded = SessionProjector.fold(listOf(baseline, shadowed, compaction, kept))

        assertEquals(listOf(baseline, compaction, kept), folded)
        // Folding must not change what the session projects.
        assertEquals(
            texts(SessionProjector.project(listOf(baseline, shadowed, compaction, kept))),
            texts(SessionProjector.project(folded)),
        )
    }
}
