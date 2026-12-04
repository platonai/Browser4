package ai.platon.pulsar.agentic.tools.advanced.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@DisplayName("channel selection stats")
class ChannelSelectionStatsTest {

    @TempDir
    lateinit var dir: Path

    @Test
    @DisplayName("aggregates selections by action/target and login verdict, tolerating bad lines")
    fun aggregatesPersistedSelections() {
        val shard = dir.resolve("task-1.jsonl")
        Files.writeString(
            shard,
            listOf(
                """{"type":"task.started","text":"ignored"}""",
                """{"type":"browser.channel.selected","epochMillis":1000,"detail":{"action":"attach","target":"cdp:9222","command":"attach --cdp 9222","durationMs":100,"discoverMs":10,"login":{"host":"x.com","verdict":"verified","confidence":"high","level":"L0"}}}""",
                """{"type":"browser.channel.selected","epochMillis":2000,"detail":{"action":"reuse","target":null,"command":"reuse","durationMs":0,"discoverMs":5}}""",
                """not-json""",
            ).joinToString("\n"),
        )

        val report = ChannelSelectionStatsReader.read(dir)

        assertEquals(1, report.shardsScanned)
        assertEquals(2, report.selections)
        assertEquals(2, report.channels.size)
        assertEquals(1, report.byAction["attach"])
        assertEquals(1, report.byAction["reuse"])
        assertEquals(1, report.byLoginVerdict["verified"])
        assertEquals(1, report.byLoginVerdict["not_checked"])

        val attach = report.channels.single { it.action == "attach" }
        assertEquals("cdp:9222", attach.target)
        assertEquals(1, attach.loginVerified)
        assertEquals(100, attach.avgDurationMs)
        assertEquals(10, attach.avgDiscoverMs)
        assertTrue(attach.lastSelectedAt != null, "the event time must be retained")

        val reuse = report.channels.single { it.action == "reuse" }
        assertEquals(0, reuse.loginVerified)
        assertEquals(1, reuse.noLoginCheck)
    }

    @Test
    @DisplayName("a missing event directory is an empty report, not an error")
    fun missingDirectoryIsEmpty() {
        val report = ChannelSelectionStatsReader.read(dir.resolve("does-not-exist"))

        assertEquals(0, report.shardsScanned)
        assertEquals(0, report.selections)
        assertTrue(report.channels.isEmpty())
    }
}
