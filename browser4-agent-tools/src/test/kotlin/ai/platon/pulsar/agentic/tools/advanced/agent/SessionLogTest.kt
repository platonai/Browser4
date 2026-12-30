package ai.platon.pulsar.agentic.tools.advanced.agent

import ai.platon.pulsar.agentic.tools.advanced.common.JsonlPersistence
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import dev.langchain4j.agent.tool.ToolExecutionRequest
import dev.langchain4j.data.message.AiMessage
import dev.langchain4j.data.message.ChatMessage
import dev.langchain4j.data.message.ToolExecutionResultMessage
import dev.langchain4j.data.message.UserMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The persisted shape of the session log: every entry kind survives a write/read round
 * trip, a row written by an older build is read as a legacy baseline, and a corrupt line
 * is skipped instead of taking the file down.
 */
@DisplayName("session log rows")
class SessionLogTest {

    private fun persistence(dir: Path): JsonlPersistence<SessionLogRow> = JsonlPersistence(
        file = dir.resolve("agent-session-context.jsonl"),
        clazz = SessionLogRow::class,
        objectMapper = pulsarObjectMapper(),
    )

    @Test
    @DisplayName("every entry kind round-trips through the JSONL file")
    fun everyKindRoundTrips(@TempDir dir: Path) {
        val rows = listOf(
            SessionLogRow(
                sessionId = "s1", updatedAt = 1, seq = 1, kind = SessionLogKind.TASK_START,
                taskId = "t1", taskIndex = 1, text = "#1 open the page",
            ),
            SessionLogRow(
                sessionId = "s1", updatedAt = 2, seq = 2, kind = SessionLogKind.TURN,
                role = SessionConversation.MODEL, text = "model: I will open it",
            ),
            SessionLogRow(
                sessionId = "s1", updatedAt = 3, seq = 3, kind = SessionLogKind.MESSAGE,
                messages = listOf(SessionLogMessage(SessionLogCodec.ROLE_USER, "open it")),
            ),
            SessionLogRow(
                sessionId = "s1", updatedAt = 4, seq = 4, kind = SessionLogKind.REWRITE,
                messages = listOf(
                    SessionLogMessage(SessionLogCodec.ROLE_ASSISTANT, "a"),
                    SessionLogMessage(SessionLogCodec.ROLE_USER, "b"),
                ),
            ),
            SessionLogRow(
                sessionId = "s1", updatedAt = 5, seq = 5, kind = SessionLogKind.COMPACTION,
                summary = "memory", firstKeptSeq = 3, taskCount = 2,
            ),
            SessionLogRow(
                sessionId = "s1", updatedAt = 6, seq = 6, kind = SessionLogKind.BRANCH_SUMMARY,
                summary = "the branch tried X", fromSeq = 4,
            ),
            SessionLogRow(
                sessionId = "s1", updatedAt = 7, seq = 7, kind = SessionLogKind.CONTEXT_EDIT,
                targetSeq = 3, omit = true,
            ),
            SessionLogRow(
                sessionId = "s1", updatedAt = 8, seq = 8, kind = SessionLogKind.LEGACY_SNAPSHOT,
                taskCount = 1, currentTaskStart = 0, compressed = "old memory",
                turns = listOf(SessionTurn(SessionConversation.TASK, "#1 old")),
            ),
        )
        val store = persistence(dir)
        rows.forEach { store.append(it) }

        assertEquals(rows, store.readAll())
    }

    @Test
    @DisplayName("a row written without a kind is a legacy whole-session snapshot")
    fun aLegacyRowIsReadAsABaseline(@TempDir dir: Path) {
        val file = dir.resolve("agent-session-context.jsonl")
        Files.writeString(
            file,
            """{"sessionId":"s1","updatedAt":123,"taskCount":2,"currentTaskStart":1,"compressed":"mem",""" +
                """"turns":[{"role":"task","text":"#1 hello"},{"role":"outcome","text":"done"}]}""" + "\n",
        )

        val row = persistence(dir).readAll().single()

        assertEquals(SessionLogKind.LEGACY_SNAPSHOT, row.effectiveKind())
        assertEquals("s1", row.sessionId)
        assertEquals(2, row.taskCount)
        assertEquals(1, row.currentTaskStart)
        assertEquals("mem", row.compressed)
        assertEquals(listOf("#1 hello", "done"), row.turns.map { it.text })
    }

    @Test
    @DisplayName("a corrupt line is skipped, the rest of the log is still read")
    fun aCorruptLineIsSkipped(@TempDir dir: Path) {
        val file = dir.resolve("agent-session-context.jsonl")
        Files.writeString(
            file,
            """{"sessionId":"s1","updatedAt":1,"kind":"turn","role":"task","text":"#1 ok"}""" + "\n" +
                "not a json row\n",
        )

        val rows = persistence(dir).readAll()

        assertEquals(1, rows.size)
        assertEquals("#1 ok", rows.single().text)
    }

    @Test
    @DisplayName("a conversation message round-trips with its tool calls and its result")
    fun messagesRoundTrip() {
        val messages = listOf<ChatMessage>(
            UserMessage.from("open the page"),
            AiMessage.from(
                "calling",
                listOf(
                    ToolExecutionRequest.builder()
                        .id("call-1")
                        .name("b4.open")
                        .arguments("""{"url":"https://example.com"}""")
                        .build()
                ),
            ),
            ToolExecutionResultMessage.from("call-1", "b4.open", "opened"),
        )

        val restored = messages.map { SessionLogCodec.decode(requireNotNull(SessionLogCodec.encode(it))) }

        assertEquals(messages, restored)
    }

    @Test
    @DisplayName("a text-less assistant tool call keeps its null text")
    fun aToolCallWithoutTextRoundTrips() {
        val message = AiMessage.from(
            listOf(
                ToolExecutionRequest.builder().id("call-1").name("b4.open").arguments("{}").build()
            )
        )

        val restored = SessionLogCodec.decode(requireNotNull(SessionLogCodec.encode(message)))

        assertEquals(message, restored)
    }

    @Test
    @DisplayName("a long message keeps its head and its tail, and says how much was cut")
    fun aLongMessageIsBounded() {
        val text = "A".repeat(30_000)

        val bounded = SessionLogCodec.bound(text, 100)

        assertTrue(bounded.length < 200, bounded)
        assertTrue(bounded.startsWith("A".repeat(50)), bounded)
        assertTrue(bounded.endsWith("A".repeat(50)), bounded)
        assertTrue(bounded.contains("chars elided"), bounded)
        // A short text is not touched at all.
        assertEquals("short", SessionLogCodec.bound("short", 100))
    }
}
