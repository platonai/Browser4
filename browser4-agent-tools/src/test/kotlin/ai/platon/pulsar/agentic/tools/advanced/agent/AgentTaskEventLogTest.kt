package ai.platon.pulsar.agentic.tools.advanced.agent

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("Unit")
@Tag("Fast")
class AgentTaskEventLogTest {

    @Test
    @DisplayName("append assigns strictly increasing sequence numbers from 1")
    fun appendAssignsMonotonicSequenceNumbers() {
        val log = AgentTaskEventLog()
        val first = log.append(AgentTaskEvent.TYPE_CREATED)
        val second = log.append(AgentTaskEvent.TYPE_STARTED, text = "task")
        val third = log.append(AgentTaskEvent.TYPE_TOOL_CALL, tool = "coding.read", arguments = "{}")

        assertEquals(1L, first.seq)
        assertEquals(2L, second.seq)
        assertEquals(3L, third.seq)
        assertEquals(3L, log.lastSeq())
        assertEquals(3, log.size())
    }

    @Test
    @DisplayName("eventsAfter returns only newer events, oldest first")
    fun eventsAfterFiltersByCursor() {
        val log = AgentTaskEventLog()
        repeat(5) { index -> log.append("event.$index") }

        val page = log.eventsAfter(2)
        assertEquals(listOf(3L, 4L, 5L), page.map { it.seq })
        assertEquals(listOf("event.2", "event.3", "event.4"), page.map { it.type })
        assertTrue(log.eventsAfter(5).isEmpty(), "a caught-up cursor sees nothing")
        assertEquals(5, log.eventsAfter(0, limit = 100).size)
    }

    @Test
    @DisplayName("eventsAfter honors the page limit")
    fun eventsAfterHonorsLimit() {
        val log = AgentTaskEventLog()
        repeat(10) { log.append("event") }

        assertEquals(3, log.eventsAfter(0, limit = 3).size)
        assertEquals(listOf(9L, 10L), log.eventsAfter(8, limit = 3).map { it.seq })
        assertTrue(log.eventsAfter(0, limit = 0).isEmpty(), "limit 0 must return nothing")
    }

    @Test
    @DisplayName("the buffer drops the oldest events but keeps the cursor moving")
    fun bufferEvictsOldestEvents() {
        val log = AgentTaskEventLog(capacity = 3)
        repeat(5) { log.append("event.$it") }

        assertEquals(3, log.size())
        assertEquals(2L, log.droppedCount())
        assertEquals(5L, log.lastSeq(), "the cursor keeps growing past the buffer")
        // The retained tail is what a late follower gets — the gap is reported
        // through droppedCount(), never as an error.
        assertEquals(listOf(3L, 4L, 5L), log.eventsAfter(0).map { it.seq })
        assertEquals(listOf(4L, 5L), log.eventsAfter(3).map { it.seq })
    }

    @Test
    @DisplayName("full events keep their payload and timestamp")
    fun appendKeepsPayloadAndTimestamp() {
        val log = AgentTaskEventLog()
        val event = log.append(
            type = AgentTaskEvent.TYPE_TOOL_RESULT,
            tool = "coding.shell",
            arguments = """{"cmd":"ls"}""",
            ok = false,
            durationMs = 1_200,
            text = "exit 1",
            turn = 3,
            epochMillis = 1_700_000_000_000,
        )

        assertEquals(AgentTaskEvent.TYPE_TOOL_RESULT, event.type)
        assertEquals("coding.shell", event.tool)
        assertEquals(false, event.ok)
        assertEquals(1_200L, event.durationMs)
        assertEquals("exit 1", event.text)
        assertEquals(3, event.turn)
        assertEquals(1_700_000_000_000, event.epochMillis)
    }

    @Test
    @DisplayName("a non-positive capacity is rejected loudly")
    fun rejectsNonPositiveCapacity() {
        assertFailsWith<IllegalArgumentException> { AgentTaskEventLog(capacity = 0) }
    }

    @Test
    @DisplayName("an unpaired surrogate can never reach the wire, whichever field carries it")
    fun logKeepsEveryFieldStrictlySerializable() {
        val log = AgentTaskEventLog()
        // A provider can hand back a lone surrogate in any string it produced;
        // `text`/`arguments` are previewed by the sanitizer, `type`/`tool` are not.
        val event = log.append(
            type = "tool.call\uD83D",
            tool = "coding.write\uDE00",
            text = "half an emoji \uD83D",
        )

        assertEquals("tool.call\uFFFD", event.type)
        assertEquals("coding.write\uFFFD", event.tool)
        assertEquals("half an emoji \uFFFD", event.text, "a previewed field is repaired too")

        val json = String(
            ai.platon.pulsar.common.serialize.json.pulsarObjectMapper().writeValueAsBytes(event),
            Charsets.UTF_8,
        )
        assertFalse(
            Regex("""\\u[dD][89abAB][0-9a-fA-F]{2}""").containsMatchIn(json),
            "an unpaired surrogate escape breaks strict JSON readers (issue #620): $json",
        )
    }

    // ---- aggregate run statistics (the interactive `/stats` command) --------

    @Test
    @DisplayName("stats aggregate rounds, requests, tools, failures, steering and tokens")
    fun statsAggregateTheRunCounters() {
        val log = AgentTaskEventLog()
        log.append(AgentTaskEvent.TYPE_CREATED)
        log.append(AgentTaskEvent.TYPE_STARTED, text = "walk the site")
        log.append(AgentTaskEvent.TYPE_ROUND)
        log.append(
            AgentTaskEvent.TYPE_USAGE,
            inputTokens = 1_000,
            outputTokens = 200,
            totalTokens = 1_200,
        )
        log.append(AgentTaskEvent.TYPE_TOOL_CALL, tool = "b4.run")
        log.append(AgentTaskEvent.TYPE_TOOL_RESULT, tool = "b4.run", ok = true, durationMs = 20)
        log.append(AgentTaskEvent.TYPE_ROUND)
        // A provider that reports input/output but no total: accounted as their sum.
        log.append(AgentTaskEvent.TYPE_USAGE, inputTokens = 500, outputTokens = 50)
        // A provider that reports no usage at all: the request still happened.
        log.append(AgentTaskEvent.TYPE_USAGE)
        log.append(AgentTaskEvent.TYPE_TOOL_CALL, tool = "b4.run")
        log.append(AgentTaskEvent.TYPE_TOOL_RESULT, tool = "b4.run", ok = false, text = "boom")
        log.append(AgentTaskEvent.TYPE_TOOL_CALL, tool = "browser_snapshot")
        log.append(AgentTaskEvent.TYPE_STEER, text = "also the enterprise tier")

        val stats = log.stats()

        assertEquals(13, stats.events)
        assertEquals(0, stats.droppedEvents)
        assertEquals(2, stats.rounds)
        assertEquals(3, stats.modelRequests)
        assertEquals(3, stats.toolCalls)
        assertEquals(1, stats.toolFailures, "only the failed tool counts")
        assertEquals(1, stats.steerMessages)
        assertEquals(1_500, stats.inputTokens)
        assertEquals(250, stats.outputTokens)
        assertEquals(1_750, stats.totalTokens, "1200 + (500+50) + 0 for the usage-less request")
        assertEquals(mapOf("b4.run" to 2L, "browser_snapshot" to 1L), stats.toolCounts)
        assertTrue(stats.tokensReported)
    }

    @Test
    @DisplayName("stats accumulate the prompt-cache breakdown and expose a hit ratio")
    fun statsAccumulatePromptCacheBreakdown() {
        val log = AgentTaskEventLog()
        log.append(
            AgentTaskEvent.TYPE_USAGE,
            inputTokens = 1_000,
            outputTokens = 100,
            totalTokens = 1_100,
            cachedInputTokens = 800,
            cacheWriteInputTokens = 0,
        )
        log.append(
            AgentTaskEvent.TYPE_USAGE,
            inputTokens = 500,
            outputTokens = 20,
            totalTokens = 520,
            cachedInputTokens = 450,
        )
        // A request whose provider disclosed nothing must not reset the counters.
        log.append(AgentTaskEvent.TYPE_USAGE, inputTokens = 100, outputTokens = 10)

        val stats = log.stats()

        assertEquals(1_600, stats.inputTokens)
        assertEquals(1_250, stats.cachedInputTokens)
        assertEquals(0, stats.cacheWriteInputTokens)
        assertTrue(stats.cacheReported)
        assertEquals(1_250.0 / 1_600.0, stats.cacheHitRatio!!, 1e-9)
    }

    @Test
    @DisplayName("an unreported prompt cache stays unknown instead of becoming a 0% hit ratio")
    fun unreportedPromptCacheIsNotZeroPercent() {
        val log = AgentTaskEventLog()
        log.append(AgentTaskEvent.TYPE_USAGE, inputTokens = 700, outputTokens = 70, totalTokens = 770)

        val stats = log.stats()

        assertFalse(stats.cacheReported)
        assertEquals(0, stats.cachedInputTokens)
        assertNull(stats.cacheHitRatio, "unknown is not 0%")
    }

    @Test
    @DisplayName("stats keep counting steps the bounded buffer already evicted")
    fun statsOutliveTheBuffer() {
        val log = AgentTaskEventLog(capacity = 2)
        repeat(5) { log.append(AgentTaskEvent.TYPE_TOOL_CALL, tool = "coding.read") }

        val stats = log.stats()

        assertEquals(5, stats.toolCalls, "the counters are not bounded by the retained events")
        assertEquals(5, stats.events)
        assertEquals(3, stats.droppedEvents)
        assertEquals(2, log.size())
        assertEquals(mapOf("coding.read" to 5L), stats.toolCounts)
    }

    @Test
    @DisplayName("a report with no provider usage says so instead of claiming zero tokens")
    fun statsReportWhetherTokensWereReported() {
        val log = AgentTaskEventLog()
        log.append(AgentTaskEvent.TYPE_USAGE)

        val stats = log.stats()

        assertEquals(1, stats.modelRequests)
        assertEquals(0, stats.totalTokens)
        assertFalse(stats.tokensReported, "0 tokens and 'the provider said nothing' differ")
    }

    @Test
    @DisplayName("stats track the first and newest step timestamps")
    fun statsTrackTheRunTimeSpan() {
        val log = AgentTaskEventLog()
        log.append(AgentTaskEvent.TYPE_CREATED, epochMillis = 1_700_000_000_000)
        log.append(AgentTaskEvent.TYPE_DONE, epochMillis = 1_700_000_041_300)

        val stats = log.stats()

        assertEquals(1_700_000_000_000, stats.firstEpochMillis)
        assertEquals(1_700_000_041_300, stats.lastEpochMillis)
    }

    // ---- decision events, progress gauges and cursor honesty (issue #652) ----

    @Test
    @DisplayName("a decision step keeps its structured detail and the model schema version")
    fun appendKeepsDecisionPayload() {
        val log = AgentTaskEventLog()
        val event = log.append(
            type = AgentTaskEvent.TYPE_GATE_EVALUATED,
            detail = mapOf(
                "passed" to false,
                "strict" to true,
                "violations" to listOf("filesChanged lists 1 file(s) neither git nor the trace shows"),
            ),
        )

        assertEquals(AgentTaskEvent.TYPE_GATE_EVALUATED, event.type)
        assertEquals(false, event.detail!!["passed"])
        assertEquals(AgentTaskEvent.SCHEMA_VERSION, event.schemaVersion)
        @Suppress("UNCHECKED_CAST")
        val violations = event.detail!!["violations"] as List<String>
        assertEquals(1, violations.size)
    }

    @Test
    @DisplayName("a tool step keeps the call id that pairs it with its result")
    fun appendKeepsCallId() {
        val log = AgentTaskEventLog()
        val call = log.append(AgentTaskEvent.TYPE_TOOL_CALL, tool = "coding.read", callId = "call-7")
        val result = log.append(AgentTaskEvent.TYPE_TOOL_RESULT, tool = "coding.read", ok = true, callId = "call-7")

        assertEquals("call-7", call.callId)
        assertEquals(call.callId, result.callId, "call and result share one id, not one tool name")
        assertNull(log.append(AgentTaskEvent.TYPE_ROUND).callId, "non-tool steps carry no call id")
    }

    @Test
    @DisplayName("round gauges overwrite instead of accumulating")
    fun progressGaugesAreGauges() {
        val log = AgentTaskEventLog()
        log.append(AgentTaskEvent.TYPE_ROUND, mutations = 1, readOnlyRounds = 0)
        log.append(AgentTaskEvent.TYPE_ROUND, mutations = 3, readOnlyRounds = 1)
        log.append(AgentTaskEvent.TYPE_ROUND, mutations = 3, readOnlyRounds = 2)

        val stats = log.stats()

        assertEquals(3L, stats.mutations, "a gauge is the newest value, not the sum (1+3+3)")
        assertEquals(2, stats.readOnlyRounds)
    }

    @Test
    @DisplayName("a run that never reported mutations says unknown, not zero")
    fun progressGaugesStayNullWhenUnreported() {
        val log = AgentTaskEventLog()
        log.append(AgentTaskEvent.TYPE_ROUND)

        assertNull(log.stats().mutations)
        assertNull(log.stats().readOnlyRounds)
    }

    @Test
    @DisplayName("budget progress is the newest reported gauge, not the sum of repeated values")
    fun budgetProgressIsAGauge() {
        val log = AgentTaskEventLog()
        log.append(AgentTaskEvent.TYPE_USAGE, budgetTokens = 5_000_000, cumulativeTokens = 1_200_000)
        log.append(AgentTaskEvent.TYPE_USAGE, budgetTokens = 5_000_000, cumulativeTokens = 1_500_000)
        // A step that omits both must not blank the gauges (an older engine event).
        log.append(AgentTaskEvent.TYPE_USAGE)

        val stats = log.stats()

        assertEquals(5_000_000L, stats.budgetTokens, "the budget is repeated per request, never summed")
        assertEquals(1_500_000L, stats.consumedTokens, "the newest charge is the run's progress")
    }

    @Test
    @DisplayName("a run that never reported a budget says unknown, not zero")
    fun budgetGaugesStayNullWhenUnreported() {
        val log = AgentTaskEventLog()
        log.append(AgentTaskEvent.TYPE_USAGE, inputTokens = 100, outputTokens = 10)

        assertNull(log.stats().budgetTokens)
        assertNull(log.stats().consumedTokens)
    }

    @Test
    @DisplayName("lastOfType finds the newest decision step from the retained tail")
    fun lastOfTypeFindsTheNewestDecision() {
        val log = AgentTaskEventLog()
        log.append(AgentTaskEvent.TYPE_VERIFY_VERDICT, detail = mapOf("passed" to false))
        log.append(AgentTaskEvent.TYPE_VERIFY_VERDICT, detail = mapOf("passed" to true))

        assertEquals(true, log.lastOfType(AgentTaskEvent.TYPE_VERIFY_VERDICT)!!.detail!!["passed"])
        assertNull(log.lastOfType(AgentTaskEvent.TYPE_GATE_EVALUATED), "an unrecorded decision is absent")
    }

    @Test
    @DisplayName("a page reports its retained window so a late follower cannot miss a gap")
    fun pageReportsTheRetainedWindow() {
        val log = AgentTaskEventLog(capacity = 3)
        repeat(5) { log.append("event.$it") }

        val tail = log.page(afterSeq = 0)
        assertEquals(listOf(3L, 4L, 5L), tail.events.map { it.seq })
        assertEquals(3L, tail.firstRetainedSeq)
        assertEquals(2L, tail.dropped)
        assertEquals(false, tail.resynced, "a caller that asked from the start never claims continuity")
        assertEquals(5L, tail.nextSeq)

        // Cursor 1 fell behind the retained window (oldest retained is 3): the page is a
        // tail, not a continuation — the caller must re-read rather than append silently.
        val behind = log.page(afterSeq = 1)
        assertEquals(true, behind.resynced)
        assertEquals(3L, behind.firstRetainedSeq)

        // Cursor 2 is the insertion point: nothing was dropped between 2 and 3.
        assertEquals(false, log.page(afterSeq = 2).resynced)

        // A caught-up cursor gets an empty page whose cursor does not move backwards.
        val caughtUp = log.page(afterSeq = 5)
        assertTrue(caughtUp.events.isEmpty())
        assertEquals(5L, caughtUp.nextSeq)
        assertEquals(false, caughtUp.resynced)
    }

    @Test
    @DisplayName("firstSeq is 0 for an empty log and reports the oldest retained step")
    fun firstSeqTracksTheRetainedWindow() {
        val log = AgentTaskEventLog(capacity = 2)
        assertEquals(0L, log.firstSeq())

        log.append("a")
        log.append("b")
        assertEquals(1L, log.firstSeq())
        log.append("c")
        assertEquals(2L, log.firstSeq(), "the retained window moved past the evicted step")
    }
}
