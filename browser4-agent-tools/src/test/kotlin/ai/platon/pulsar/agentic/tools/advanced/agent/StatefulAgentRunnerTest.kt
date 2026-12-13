package ai.platon.pulsar.agentic.tools.advanced.agent

import ai.platon.browser4.common.B4Constants
import ai.platon.pulsar.agentic.AgenticSession
import ai.platon.pulsar.agentic.agents.AgentGoal
import ai.platon.pulsar.agentic.context.ChannelRunToken
import ai.platon.pulsar.agentic.agents.AgentRunEvent
import ai.platon.pulsar.agentic.agents.BasicBrowserAgent
import ai.platon.pulsar.agentic.agents.GoalStep
import ai.platon.pulsar.agentic.agents.GoalStepStatus
import ai.platon.pulsar.agentic.agents.RobustBrowserAgent
import ai.platon.pulsar.agentic.inference.TokenBudgetExceededException
import ai.platon.pulsar.agentic.model.AgentHistory
import ai.platon.pulsar.agentic.model.AgentState
import ai.platon.pulsar.agentic.tools.AgentToolManager
import ai.platon.pulsar.agentic.tools.builtin.ChannelSelection
import ai.platon.pulsar.api.model.BrowserUseState
import ai.platon.pulsar.common.ResourceStatus
import ai.platon.pulsar.common.config.VolatileConfig
import ai.platon.pulsar.coding.AccessApprovalEvent
import ai.platon.pulsar.coding.AccessDecision
import ai.platon.pulsar.coding.AccessRequest
import ai.platon.pulsar.coding.Effect
import ai.platon.pulsar.coding.Target
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StatefulAgentRunnerTest {

    private lateinit var tempDir: Path

    @BeforeEach
    fun setUp(@TempDir dir: Path) {
        tempDir = dir
        // Route the runner's JSONL persistence into the temp dir
        System.setProperty("browser4.data.dir", dir.toString())
    }

    @AfterEach
    fun tearDown() {
        System.clearProperty("browser4.data.dir")
    }

    private fun mockAgent(history: AgentHistory, lastRunSessionId: String?): BasicBrowserAgent {
        val agent = mockk<BasicBrowserAgent>(relaxed = true)
        every { agent.stateHistory } returns history
        every { agent.lastRunSessionId } returns lastRunSessionId
        return agent
    }

    private fun mockSession(agent: BasicBrowserAgent): AgenticSession {
        val session = mockk<AgenticSession>(relaxed = true)
        every { session.companionAgent } returns agent
        return session
    }

    private fun state(step: Int, instruction: String, sessionId: String): AgentState =
        AgentState(step, instruction, browserUseState = BrowserUseState.DUMMY, sessionId = sessionId)

    // ─────────────────────────────────────────────────────────────────────
    // P2: status history is scoped to the task's execution session
    // ─────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("successful run stores the task-scoped history on the status")
    fun successfulRunStoresTaskScopedHistory() = runBlocking {
        // Shared accumulated history: previous task's states exist alongside the current task's
        val agent = mockAgent(
            history = AgentHistory(
                mutableListOf(state(1, "prev task", "prev-run"), state(1, "current task", "run-1"))
            ),
            lastRunSessionId = "run-1"
        )
        coEvery { agent.run(any<String>()) } returns AgentHistory(
            mutableListOf(state(1, "current task", "run-1"), state(2, "current task", "run-1"))
        )
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            val status = AgentTaskStatus()
            runner.execute("current task", status)

            val history = status.agentHistory
            assertNotNull(history, "status must carry the agent history")
            assertEquals(2, history!!.states.size)
            assertTrue(history.states.all { it.sessionId == "run-1" }, "no cross-task states allowed")
            assertEquals("current task", history.states.single { it.step == 1 }.instruction)
        } finally {
            runner.close()
        }
    }

    @Test
    @Tag("Slow")
    @DisplayName("failed run still stores a task-scoped, detached history snapshot")
    fun failedRunStoresTaskScopedDetachedSnapshot() = runBlocking {
        val agent = mockAgent(
            history = AgentHistory(
                mutableListOf(state(1, "prev task", "prev-run"), state(1, "current task", "run-2"))
            ),
            lastRunSessionId = "run-2"
        )
        coEvery { agent.run(any<String>()) } throws IllegalStateException("kaboom")
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            val status = AgentTaskStatus()
            runner.execute("current task", status)

            assertTrue(status.isDone)
            assertNotEquals(ResourceStatus.SC_OK, status.statusCode)

            val history = status.agentHistory
            assertNotNull(history, "status must carry a scoped history even on failure")
            assertEquals(1, history!!.states.size)
            assertEquals("run-2", history.states.single().sessionId)
            assertEquals("current task", history.states.single().instruction)

            // The snapshot is detached: later mutation of the live history cannot leak in.
            agent.stateHistory.states.clear()
            assertEquals(1, status.agentHistory!!.states.size)
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a budget abort keeps the files the run already wrote")
    fun budgetAbortKeepsDeliverables(@TempDir tmp: Path) = runBlocking {
        Files.writeString(tmp.resolve("amazon_microwaves.csv"), "id,title\n1,x\n")
        Files.createDirectories(tmp.resolve(".b4scratch"))
        Files.writeString(tmp.resolve(".b4scratch").resolve("ev.js"), "x")

        val agent = mockAgent(AgentHistory(), "run-budget")
        every { agent.workspaceRoot } returns tmp
        coEvery { agent.run(any<String>()) } throws TokenBudgetExceededException(5_000_001, 5_000_000)

        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            val status = AgentTaskStatus()
            runner.execute("collect 20 microwaves", status)

            assertTrue(status.isDone)
            assertEquals(ResourceStatus.SC_EXPECTATION_FAILED, status.statusCode)
            // The data is on disk; a budget abort must not hide it behind an empty
            // filesChanged (2026-10-28: complete 20×75 CSV, task failed with nothing).
            assertEquals(listOf("amazon_microwaves.csv"), status.deliverables)
            assertTrue(
                status.failureReason.orEmpty().contains("Token budget exceeded"),
                "the real reason must survive: ${status.failureReason}"
            )
        } finally {
            runner.close()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // P2.5: JSONL restore never regresses a terminal status
    // ─────────────────────────────────────────────────────────────────────
    @Test
    @DisplayName("restoreFromDisk keeps a terminal status when a later JSONL row is non-terminal")
    fun restoreFromDiskKeepsTerminalStatus() {
        val agent = mockAgent(AgentHistory(), "run-r")
        val runner1 = StatefulAgentRunner(mockSession(agent))
        try {
            // Out-of-order append glitch: the done row lands before a stale
            // created row for the same id.
            val done = AgentTaskStatus(id = "t-prio", statusCode = ResourceStatus.SC_OK, processState = "done").apply {
                startedTime = null; lastModifiedTime = null; finishTime = null
            }
            runner1.persistence.append(done)
            val created = AgentTaskStatus(id = "t-prio", statusCode = ResourceStatus.SC_CREATED, processState = "created").apply {
                startedTime = null; lastModifiedTime = null; finishTime = null
            }
            runner1.persistence.append(created)
        } finally {
            runner1.close()
        }

        // A fresh runner (simulated restart) restores from the same JSONL.
        val runner2 = StatefulAgentRunner(mockSession(agent))
        try {
            val restored = runner2.getStatus("t-prio")
            assertNotNull(restored, "terminal task must be restored from the JSONL")
            assertEquals("done", restored!!.processState,
                "a non-terminal row must not overwrite the restored terminal status")
        } finally {
            runner2.close()
        }
    }

    @Test
    @DisplayName("restore keeps the terminal row instead of rewriting the submit-time row")
    fun restoreKeepsTerminalRowOverSubmitRow() {
        val agent = mockAgent(AgentHistory(), "run-term")
        val runner1 = StatefulAgentRunner(mockSession(agent))
        try {
            // The real append order of a run: created (no workspace) → progress →
            // terminal. Restore used to rewrite the created row as "interrupted" and
            // append it LAST, so every later read lost `workspace`/`toolExecutions` and
            // `agent run --resume` could not find the deliverables (2026-10-28).
            runner1.persistence.append(AgentTaskStatus(id = "t-term", processState = "created"))
            runner1.persistence.append(
                AgentTaskStatus(id = "t-term", processState = "in_progress").apply {
                    workspace = "C:/ws"
                    toolExecutions = 20
                }
            )
            runner1.persistence.append(
                AgentTaskStatus(id = "t-term", statusCode = 417, processState = "done").apply {
                    workspace = "C:/ws"
                    toolExecutions = 240
                    failureReason = "TokenBudgetExceededException"
                }
            )
        } finally {
            runner1.close()
        }

        val runner2 = StatefulAgentRunner(mockSession(agent))
        try {
            val restored = runner2.getStatus("t-term")

            assertNotNull(restored, "the terminal row must be restored")
            assertEquals("done", restored!!.processState)
            assertEquals(240, restored.toolExecutions, "the terminal row's counters must survive")
            assertEquals("C:/ws", restored.workspace, "the workspace is what a resume reads")
            assertEquals("TokenBudgetExceededException", restored.failureReason)
        } finally {
            runner2.close()
        }
    }

    @Test
    @DisplayName("a generic restart correction never shadows a specific terminal row")
    fun genericCorrectionDoesNotShadowTerminal() {
        val agent = mockAgent(AgentHistory(), "run-poisoned")
        val runner1 = StatefulAgentRunner(mockSession(agent))
        try {
            runner1.persistence.append(
                AgentTaskStatus(id = "t-poisoned", statusCode = 417, processState = "done").apply {
                    workspace = "C:/ws"
                    toolExecutions = 240
                    failureReason = "TokenBudgetExceededException"
                }
            )
            // What an older build's restore appended: a correction derived from the
            // submit-time row, with no workspace and no counters. It must not win.
            runner1.persistence.append(
                AgentTaskStatus(id = "t-poisoned", statusCode = 417, processState = "done").apply {
                    failureReason = "Interrupted by server restart"
                    message = "Agent task did not complete before the server restarted"
                }
            )
        } finally {
            runner1.close()
        }

        val runner2 = StatefulAgentRunner(mockSession(agent))
        try {
            val restored = runner2.getStatus("t-poisoned")

            assertNotNull(restored)
            assertEquals("TokenBudgetExceededException", restored!!.failureReason)
            assertEquals("C:/ws", restored.workspace)
            assertEquals(240, restored.toolExecutions)
        } finally {
            runner2.close()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // P6: concurrent task submissions are serialized per session
    // ─────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("concurrent task executions on the same session never overlap")
    fun concurrentExecutionsAreSerialized() = runBlocking {
        val agent = mockAgent(history = AgentHistory(), lastRunSessionId = "run-x")
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        coEvery { agent.run(any<String>()) } coAnswers {
            val current = active.incrementAndGet()
            maxActive.accumulateAndGet(current) { a, b -> maxOf(a, b) }
            delay(50)
            active.decrementAndGet()
            AgentHistory()
        }
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            val statuses = (1..3).map { AgentTaskStatus() }
            coroutineScope {
                statuses.forEach { status ->
                    launch(Dispatchers.Default) { runner.execute("task", status) }
                }
            }
            assertEquals(1, maxActive.get(), "agent runs must not overlap")
            statuses.forEach { assertTrue(it.isDone) }
        } finally {
            runner.close()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // P0: cancelling a queued task must leave a terminal status, not a zombie
    // ─────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("cancelling a queued task marks its status terminal failed")
    fun cancelQueuedTaskMarksStatusTerminal() = runBlocking {
        val agent = mockAgent(history = AgentHistory(), lastRunSessionId = "run-q")
        coEvery { agent.run(any<String>()) } coAnswers {
            delay(3_000)
            AgentHistory()
        }
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            val running = runner.create()
            runner.submit("long running task", running)
            // Let the first task enter its run and hold the mutex.
            delay(200)
            val queued = runner.create()
            runner.submit("queued task", queued)
            delay(100)

            assertTrue(runner.cancel(queued.id), "the queued task's job must be tracked")
            assertTrue(queued.isDone, "a cancelled queued task must not stay 'created'")
            assertEquals(ResourceStatus.SC_EXPECTATION_FAILED, queued.statusCode)
            assertTrue(queued.cancelled, "a user-requested cancel must be flagged as cancelled")
            assertTrue(
                queued.failureReason!!.contains("cancel", ignoreCase = true),
                "the failure reason must say the task was cancelled",
            )
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("close aborts in-flight and queued tasks and marks their statuses terminal")
    fun closeAbortsInFlightAndQueuedTasks() = runBlocking {
        val agent = mockAgent(history = AgentHistory(), lastRunSessionId = "run-c")
        coEvery { agent.run(any<String>()) } coAnswers {
            delay(5_000)
            AgentHistory()
        }
        val runner = StatefulAgentRunner(mockSession(agent))
        val running = runner.create()
        val queued = runner.create()
        runner.submit("running task", running)
        runner.submit("queued task", queued)
        // Let the first task enter its run; the second stays queued on the mutex.
        delay(200)

        runner.close()

        assertTrue(running.isDone, "close must not leave a running task's status non-terminal")
        assertTrue(queued.isDone, "a task queued at shutdown must not stay 'created' forever")
        assertEquals(ResourceStatus.SC_EXPECTATION_FAILED, queued.statusCode)
        assertTrue(queued.cancelled, "a shutdown abort is reported as cancelled, not failed")
    }

    // ─────────────────────────────────────────────────────────────────────
    // P2.5: restore must not revive interrupted tasks as zombie queued rows
    // ─────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("restoreFromDisk reports an interrupted non-terminal task as failed")
    fun restoreFromDiskMarksInterruptedNonTerminalAsFailed() {
        val agent = mockAgent(AgentHistory(), "run-z")
        val runner1 = StatefulAgentRunner(mockSession(agent))
        val createdId = try {
            // A task created but never executed: what a mid-flight crash leaves on disk.
            runner1.create().id
        } finally {
            runner1.close()
        }

        // A fresh runner (simulated restart) restores from the same JSONL.
        val runner2 = StatefulAgentRunner(mockSession(agent))
        try {
            val restored = runner2.getStatus(createdId)
            assertNotNull(restored, "the interrupted task must still be restorable")
            assertTrue(restored!!.isDone, "an interrupted task must not be restored as a live 'created' status")
            assertEquals(ResourceStatus.SC_EXPECTATION_FAILED, restored.statusCode)
            assertEquals("Interrupted by server restart", restored.failureReason)
            assertFalse(restored.cancelled, "a restart interruption is a failure, not a user cancel")
        } finally {
            runner2.close()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Compaction TTL must be measured from the row's last activity, not createdTime
    // ─────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("compaction keeps a recently finished task even when it was created long ago")
    fun compactionKeepsRecentlyFinishedTask() {
        val agent = mockAgent(AgentHistory(), "run-t")
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            runner.persistence.append(
                AgentTaskStatus(id = "t-old-created", statusCode = ResourceStatus.SC_OK, processState = "done").apply {
                    createdTime = Instant.now().minusSeconds(3 * 3600)
                    // A real finish goes through done()/failed(), whose refresh()
                    // bumps lastModifiedTime — exactly what lastActivity() judges.
                    finishTime = Instant.now().minusSeconds(60)
                    lastModifiedTime = finishTime
                }
            )
            runner.restoreFromDisk()
            runner.compactPersistence()

            assertNotNull(
                runner.getStatus("t-old-created"),
                "a task finished within the TTL must survive compaction despite its old createdTime",
            )
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("compaction removes a task whose finish is past the TTL")
    fun compactionRemovesTaskPastTheFinishTtl() {
        val agent = mockAgent(AgentHistory(), "run-e")
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            runner.persistence.append(
                AgentTaskStatus(id = "t-expired", statusCode = ResourceStatus.SC_OK, processState = "done").apply {
                    createdTime = Instant.now().minusSeconds(2 * 3600)
                    finishTime = Instant.now().minusSeconds(2 * 3600)
                }
            )
            // A large TTL during restore so the row is loaded; a small TTL for compaction.
            runner.taskTtlMinutes = 10_000
            runner.restoreFromDisk()
            assertNotNull(runner.getStatus("t-expired"))
            runner.taskTtlMinutes = 1
            runner.compactPersistence()

            assertNull(runner.getStatus("t-expired"), "a task finished past the TTL must be compacted out")
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("statusFromDisk reports the last row for an id without building a runner")
    fun statusFromDiskReportsLastRowWithoutBuildingARunner() {
        val agent = mockAgent(AgentHistory(), "run-d")
        val runner = StatefulAgentRunner(mockSession(agent))
        val createdId: String = try {
            runner.create().id
        } finally {
            runner.close()
        }

        // Two calls: the first scans the file, the second must hit the
        // fingerprint cache and return the same snapshot.
        val first = StatefulAgentRunner.statusFromDisk(createdId)
        val second = StatefulAgentRunner.statusFromDisk(createdId)

        assertNotNull(first, "a row on disk must be answerable without a runner")
        assertEquals(first!!.id, second!!.id)
        assertTrue(first.isDone, "an interrupted row is reported as a terminal failure")
        // No restart is known to have happened at this point — only that nobody owns the
        // task. The old wording claimed one and sent supervision runs chasing a phantom
        // backend restart (2026-10-28).
        assertEquals("Interrupted before the task reported completion", first.failureReason)
        assertFalse(first.cancelled, "an interruption is a failure, not a user cancel")

        // Unknown ids stay unknown; repeated polls reuse the cached snapshot
        // (same file fingerprint) instead of rescanning the file each time.
        assertNull(StatefulAgentRunner.statusFromDisk("no-such-id"))
        assertNull(StatefulAgentRunner.statusFromDisk("no-such-id"))
    }

    @Test
    @DisplayName("statusFromDisk prefers a live runner's status over a stale disk row")
    fun statusFromDiskPrefersLiveRunner() {
        val agent = mockAgent(AgentHistory(), "run-live")
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            val status = runner.create()

            // The caller is a different session's runner in production (the CLI polls
            // `command_status` with no session). A task a live runner still owns must be
            // answered from memory, not converted to an interrupted failure from disk.
            val resolved = StatefulAgentRunner.statusFromDisk(status.id)

            assertNotNull(resolved, "a live task must resolve")
            assertEquals(status.id, resolved!!.id)
            assertFalse(resolved.isDone, "a live runner's task must not be reported as interrupted")
        } finally {
            runner.close()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // pageStatusCode: the PAGE's HTTP status, or unknown — never 201
    // ─────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a task whose page loaded with 200 reports the page's 200, not 201")
    fun taskReportsTheObservedPageStatus() = runBlocking {
        val agent = mockAgent(history = AgentHistory(), lastRunSessionId = "run-p")
        coEvery { agent.run(any<String>()) } returns AgentHistory()
        val driver = mockk<ai.platon.pulsar.api.WebDriver>(relaxed = true)
        coEvery { driver.evaluateValue(DocumentHttpStatus.RESPONSE_STATUS_EXPRESSION) } returns 200
        val session = mockSession(agent)
        every { session.boundDriver } returns driver
        val runner = StatefulAgentRunner(session)
        try {
            val status = AgentTaskStatus()
            runner.execute("read the page", status)

            assertEquals(200, status.pageStatusCode, "the page's own status must be reported")
            assertNotEquals(
                ResourceStatus.SC_CREATED,
                status.pageStatusCode,
                "201/'created' is a task-lifecycle code, not the page's HTTP status",
            )
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a task whose page status cannot be observed reports unknown, never 201")
    fun taskReportsUnknownWhenThePageCannotBeRead() = runBlocking {
        val agent = mockAgent(history = AgentHistory(), lastRunSessionId = "run-u")
        coEvery { agent.run(any<String>()) } returns AgentHistory()
        val driver = mockk<ai.platon.pulsar.api.WebDriver>(relaxed = true)
        coEvery { driver.evaluateValue(any<String>()) } returns null
        val session = mockSession(agent)
        every { session.boundDriver } returns driver
        val runner = StatefulAgentRunner(session)
        try {
            val status = AgentTaskStatus()
            runner.execute("coding task", status)

            assertEquals(B4Constants.PAGE_STATUS_UNKNOWN, status.pageStatusCode)
            assertNotEquals(ResourceStatus.SC_CREATED, status.pageStatusCode)
        } finally {
            runner.close()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Coding vs browser is explicit — never guessed from task text
    // ─────────────────────────────────────────────────────────────────────

    /**
     * A runner whose agent is a [RobustBrowserAgent] (the runner casts explicitly to it
     * to apply per-task overrides), recording the coding mode the agent observed while
     * its task ran.
     */
    private fun mockRobustAgent(history: AgentHistory, lastRunSessionId: String?): RobustBrowserAgent {
        val agent = mockk<RobustBrowserAgent>(relaxed = true)
        every { agent.stateHistory } returns history
        every { agent.lastRunSessionId } returns lastRunSessionId
        return agent
    }

    @Test
    @DisplayName("an explicit coding flag is in force while the task runs, reset after")
    fun explicitCodingFlagIsInForceWhileTheTaskRuns() = runBlocking {
        val agent = mockRobustAgent(history = AgentHistory(), lastRunSessionId = "run-coding")
        // Property writes on a relaxed mock are not stored in a backing field —
        // capture them explicitly so the test can observe the exact assignments
        // (the last write wins, mirroring real field semantics).
        val codingWrite = slot<Boolean>()
        every { agent.codingMode = capture(codingWrite) } just Runs
        every { agent.codingMode } answers { codingWrite.captured }
        var codingDuringRun: Boolean? = null
        coEvery { agent.run(any<String>()) } coAnswers {
            codingDuringRun = agent.codingMode
            AgentHistory()
        }
        val runner = StatefulAgentRunner(mockSession(agent))
        // The coding path would otherwise isolate this test's task in a real worktree of
        // the checkout it runs in (`<repo>/.browser4/worktrees/<taskId>`, with a stash
        // baseline) — a test must not create checkouts in the developer's repository.
        // A throwaway workspace plus the documented opt-out keeps it in the temp dir.
        val workspace = Files.createDirectories(tempDir.resolve("coding-workspace"))
        every { agent.baseDir } returns workspace
        val previousWorkspace = System.getProperty("browser4.agent.workspace")
        val previousIsolation = System.getProperty("browser4.agent.workspace.isolation")
        System.setProperty("browser4.agent.workspace", workspace.toString())
        System.setProperty("browser4.agent.workspace.isolation", "off")
        try {
            val status = AgentTaskStatus()
            runner.execute("fix pom.xml", status, coding = true)

            assertEquals(true, codingDuringRun, "the coding flag must be in force while the agent runs")
            assertEquals(false, agent.codingMode, "the coding-mode override must reset when the task ends")
        } finally {
            if (previousWorkspace == null) System.clearProperty("browser4.agent.workspace")
            else System.setProperty("browser4.agent.workspace", previousWorkspace)
            if (previousIsolation == null) System.clearProperty("browser4.agent.workspace.isolation")
            else System.setProperty("browser4.agent.workspace.isolation", previousIsolation)
            runner.close()
        }
    }

    @Test
    @DisplayName("an unset coding flag means a browser task — never guessed from text")
    fun unsetCodingFlagMeansABrowserTask() = runBlocking {
        val agent = mockRobustAgent(history = AgentHistory(), lastRunSessionId = "run-browse")
        val codingWrite = slot<Boolean>()
        every { agent.codingMode = capture(codingWrite) } just Runs
        every { agent.codingMode } answers { codingWrite.captured }
        var codingDuringRun: Boolean? = null
        coEvery { agent.run(any<String>()) } coAnswers {
            codingDuringRun = agent.codingMode
            AgentHistory()
        }
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            val status = AgentTaskStatus()
            // A task that LOOKS like file/build work must still be a browser task
            // when the caller does not pass the explicit coding flag.
            runner.execute("read src/main/kotlin/App.kt and write a.md, mvn compile", status)

            assertEquals(false, codingDuringRun, "task text must never trigger coding mode")
            assertFalse(agent.codingMode)
        } finally {
            runner.close()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Restore TTL is measured from last activity, not creation
    // ─────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("restore keeps a long-running task whose last activity is recent")
    fun restoreKeepsRecentlyActiveTask() {
        val agent = mockAgent(AgentHistory(), "run-long")
        val runner1 = StatefulAgentRunner(mockSession(agent))
        try {
            // Created three hours ago, still writing progress a minute ago: judging
            // this row by createdTime would drop the newest state of a live task.
            val running = AgentTaskStatus(
                id = "t-long",
                statusCode = ResourceStatus.SC_PROCESSING,
                processState = "in_progress",
            ).apply {
                createdTime = Instant.now().minusSeconds(3 * 60 * 60)
                lastModifiedTime = Instant.now().minusSeconds(60)
                startedTime = createdTime.plusSeconds(5)
                toolExecutions = 42
            }
            runner1.persistence.append(running)
        } finally {
            runner1.close()
        }

        val runner2 = StatefulAgentRunner(mockSession(agent))
        try {
            val restored = runner2.getStatus("t-long")
            assertNotNull(restored, "TTL must be measured from last activity, not creation")
            assertEquals(42, restored!!.toolExecutions, "the live tool counter survives a restart")
        } finally {
            runner2.close()
        }
    }

    @Test
    @DisplayName("restore drops a task with no activity for the TTL")
    fun restoreDropsStaleTask() {
        val agent = mockAgent(AgentHistory(), "run-stale")
        val runner1 = StatefulAgentRunner(mockSession(agent))
        try {
            val stale = AgentTaskStatus(
                id = "t-stale",
                statusCode = ResourceStatus.SC_PROCESSING,
                processState = "in_progress",
            ).apply {
                createdTime = Instant.now().minusSeconds(3 * 60 * 60)
                lastModifiedTime = createdTime
            }
            runner1.persistence.append(stale)
        } finally {
            runner1.close()
        }

        val runner2 = StatefulAgentRunner(mockSession(agent))
        try {
            assertNull(runner2.getStatus("t-stale"), "a task silent for the whole TTL must not revive")
        } finally {
            runner2.close()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Live step log and steering (the interactive `agent run` data source)
    // ─────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("create records a created step that a follower can read from cursor 0")
    fun createRecordsCreatedStep() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()

            val events = runner.events(status.id)
            assertEquals(1, events.size)
            assertEquals(AgentTaskEvent.TYPE_CREATED, events[0].type)
            assertEquals(1L, events[0].seq)

            // A follower that already consumed seq 1 sees nothing until the run
            // starts; the cursor must never rewind.
            assertTrue(runner.events(status.id, afterSeq = 1).isEmpty())
            assertTrue(runner.events("unknown-task").isEmpty(), "an unknown id must not invent events")
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a failed run ends the log with a task.failed step carrying the reason")
    fun failedRunRecordsTerminalStep() = runBlocking {
        val agent = mockAgent(AgentHistory(), "run-1")
        coEvery { agent.run(any<String>()) } throws IllegalStateException("boom")
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            val status = runner.execute("do something")

            val events = runner.events(status.id)
            assertEquals(
                listOf(AgentTaskEvent.TYPE_CREATED, AgentTaskEvent.TYPE_STARTED, AgentTaskEvent.TYPE_FAILED),
                events.map { it.type },
            )
            assertTrue(events.last().text!!.contains("boom"), "the failure reason must reach the follower: ${events.last()}")
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a cancelled run ends the log with a task.cancelled step")
    fun cancelledRunRecordsTerminalStep() = runBlocking {
        val agent = mockAgent(AgentHistory(), "run-1")
        coEvery { agent.run(any<String>()) } coAnswers {
            delay(60_000)
            AgentHistory()
        }
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            val status = runner.create()
            runner.submit("long task", status)
            withTimeout(5_000) {
                while (status.startedTime == null) delay(10)
            }

            assertTrue(runner.cancel(status.id))
            // The status is marked terminal by cancel() itself; the terminal STEP
            // comes from the run's finally, so wait for the log, not the status.
            withTimeout(5_000) {
                while (runner.events(status.id).none { it.type == AgentTaskEvent.TYPE_CANCELLED }) {
                    delay(10)
                }
            }
            assertEquals(AgentTaskEvent.TYPE_CANCELLED, runner.events(status.id).last().type)
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("steering messages queue for a live task and drain exactly once")
    fun steeringQueueDrainsOnce() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()

            val firstId = assertNotNull(runner.enqueueInput(status.id, "  focus on the tests  "))
            val secondId = assertNotNull(runner.enqueueInput(status.id, "then stop"))
            assertNotEquals(firstId, secondId, "every accepted message gets its own correlation id")

            val drained = runner.drainInputs(status.id)
            assertEquals(listOf("focus on the tests", "then stop"), drained.map { it.text })
            // The ids the caller was told travel with the message, so the delivered
            // `steer` step can prove which line it is (issue #652, P1-5).
            assertEquals(listOf(firstId, secondId), drained.map { it.id })
            assertTrue(runner.drainInputs(status.id).isEmpty(), "draining is destructive")
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a follow-up queues separately from steering and drains exactly once")
    fun followUpQueueIsSeparateFromSteering() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()

            // Same endpoint, two delivery points: steering is injected at the next
            // model round, a follow-up only when the loop would stop.
            assertNotNull(
                runner.enqueueInput(status.id, "steer me", deliverAs = StatefulAgentRunner.DELIVER_STEER)
            )
            assertNotNull(
                runner.enqueueInput(status.id, "then this", deliverAs = StatefulAgentRunner.DELIVER_FOLLOW_UP)
            )
            assertEquals(listOf("steer me"), runner.drainInputs(status.id).map { it.text })
            assertEquals(listOf("then this"), runner.drainFollowUps(status.id).map { it.text })
            assertTrue(runner.drainFollowUps(status.id).isEmpty(), "draining is destructive")

            // Delivery-mode casing/labels are forgiving (HTTP clients vary).
            assertNotNull(runner.enqueueInput(status.id, "more", deliverAs = "follow_up"))
            assertEquals(listOf("more"), runner.drainFollowUps(status.id).map { it.text })
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a follow-up is rejected for a finished task, like steering")
    fun followUpIsRejectedForAFinishedTask() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            status.done()

            assertNull(runner.enqueueInput(status.id, "too late", deliverAs = StatefulAgentRunner.DELIVER_FOLLOW_UP))
            assertTrue(runner.drainFollowUps(status.id).isEmpty())
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("steering that arrives after the last model round is reported, not dropped")
    fun undeliveredSteeringIsReported() = runBlocking {
        // The mock agent never drains (a real one does on every model round), so the
        // line typed while the task runs is exactly the "typed too late" case: the CLI
        // already answered "steering queued", and dropping it silently would report a
        // success the model never saw.
        val agent = mockAgent(AgentHistory(), null)
        val gate = CompletableDeferred<Unit>()
        coEvery { agent.run(any<String>()) } coAnswers {
            gate.await()
            AgentHistory()
        }
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            val status = runner.create()
            runner.submit("do something", status)
            withTimeout(5_000) {
                while (status.startedTime == null) delay(10)
            }
            assertNotNull(runner.enqueueInput(status.id, "no, use CSV not XLSX"))

            gate.complete(Unit)
            withTimeout(5_000) {
                while (!status.isDone) delay(10)
            }
            // The terminal steps are appended right after `done()`; give them a moment
            // and then report exactly what the log holds if the warning is missing.
            delay(200)
            val events = runner.events(status.id)
            val reported = events.singleOrNull { it.type == AgentTaskEvent.TYPE_STEER_UNDELIVERED }
            assertNotNull(reported, "events=${events.map { it.type }} failure=${status.failureReason}")
            assertTrue(reported.text!!.contains("use CSV"), "the line itself must be reported: $reported")
            // The warning is a step of the task, not a replacement for its terminal step
            // (the mocked run carries no page content, so the task itself ends `failed`).
            assertTrue(
                events.last().type == AgentTaskEvent.TYPE_DONE || events.last().type == AgentTaskEvent.TYPE_FAILED,
                "events=${events.map { it.type }}",
            )
            assertEquals(AgentTaskEvent.TYPE_STEER_UNDELIVERED, events[events.size - 2].type, "events=${events.map { it.type }}")
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a backend restart keeps the session's context when the runner serves a named session")
    fun theConversationSurvivesARunnerRebuild() = runBlocking {
        val instructions = mutableListOf<String>()
        fun scriptedAgent() = mockAgent(AgentHistory(), "run-1").also { agent ->
            coEvery { agent.run(capture(instructions)) } returns AgentHistory()
        }

        val firstAgent = scriptedAgent()
        val firstSession = mockSession(firstAgent)
        every { firstSession.sessionConfig } returns VolatileConfig(true)
        val first = StatefulAgentRunner(firstSession, contextKey = "work")
        try {
            first.execute("add the CSV export")
        } finally {
            first.close()
        }

        // The backend restarts: a brand new runner (and companion agent) for the same
        // session id must hand the NEXT task what the session already did.
        val restartedAgent = scriptedAgent()
        val restartedSession = mockSession(restartedAgent)
        every { restartedSession.sessionConfig } returns VolatileConfig(true)
        val restarted = StatefulAgentRunner(restartedSession, contextKey = "work")
        try {
            restarted.execute("now add the enterprise sheet")
        } finally {
            restarted.close()
        }

        val prompt = instructions.last()
        assertTrue(prompt.startsWith("now add the enterprise sheet"), prompt)
        assertTrue(prompt.contains("## Session context"), prompt)
        assertTrue(prompt.contains("add the CSV export"), "the earlier task must be remembered: $prompt")
    }

    @Test
    @DisplayName("the next task receives the earlier conversation as facts, not as guidance")
    fun theTranscriptReachesThePromptAsFacts() = runBlocking {
        val instructions = mutableListOf<String>()
        val agent = mockAgent(AgentHistory(), "run-1").also {
            coEvery { it.run(capture(instructions)) } returns AgentHistory()
        }
        val session = mockSession(agent)
        every { session.sessionConfig } returns VolatileConfig(true)
        val runner = StatefulAgentRunner(session)
        try {
            runner.execute("extract the price of the product")
            // A real user may abandon the first job completely.
            runner.execute("now write a poem about spring")
        } finally {
            runner.close()
        }

        val pivot = instructions.last()
        assertTrue(pivot.startsWith("now write a poem about spring"), pivot)
        assertTrue(pivot.contains("## Session context"), pivot)
        assertTrue(
            pivot.contains("extract the price of the product"),
            "the earlier task must still be remembered: $pivot",
        )
        // No built-in steering about how the history is to be treated.
        assertFalse(pivot.contains("may be unrelated"), pivot)
        assertFalse(pivot.contains("reference only"), pivot)
        assertFalse(pivot.contains("it wins"), pivot)
        assertFalse(pivot.contains("Treat it as your memory"), pivot)
    }

    @Test
    @DisplayName("steering is rejected for a finished, unknown or blank message")
    fun steeringRejectsDeadTasks() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            status.done()

            assertNull(runner.enqueueInput(status.id, "too late"), "a finished task has no drainer")
            assertNull(runner.enqueueInput("unknown-task", "hello"))
            assertNull(runner.enqueueInput(status.id, "   "))
            assertTrue(runner.drainInputs(status.id).isEmpty())
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a goal change is queued for a live task and refused for a dead one")
    fun aGoalChangeIsQueuedOnlyForALiveTask() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()

            val amendmentId = assertNotNull(
                runner.amendGoal(status.id, "  only the three cheapest offers  ", "operator: /goal")
            )
            val drained = runner.drainGoalAmendments(status.id)
            assertEquals(1, drained.size)
            assertEquals("only the three cheapest offers", drained.single().text)
            assertEquals("operator: /goal", drained.single().reason)
            assertEquals(amendmentId, drained.single().id, "the id the caller was told is the one delivered")
            assertTrue(runner.drainGoalAmendments(status.id).isEmpty(), "draining is destructive")

            assertNull(runner.amendGoal("unknown-task", "x"), "an unknown id has no drainer")
            assertNull(runner.amendGoal(status.id, "   "), "a blank goal is not a goal")

            status.done()
            assertNull(runner.amendGoal(status.id, "too late"), "a finished task has no drainer")
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("the goal rides the status snapshot so a finished task still says what it was for")
    fun theGoalRidesTheStatusSnapshot() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            val view = AgentGoal.fromInstruction("extract the price of the product")
                .withPlan(listOf(GoalStep("open the page", GoalStepStatus.DONE), GoalStep("read the price")))
                .statusView(round = 3)
            status.goal = view

            assertEquals(view, status.detachedSnapshot().goal, "the snapshot is what a restart rebuilds")
            assertEquals(2, status.detachedSnapshot().goal?.steps?.size)
            assertEquals(1, status.detachedSnapshot().goal?.pending)
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("the run stats count every reported step, token usage included")
    fun runStatsCountReportedSteps() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            assertNull(runner.stats("unknown-task"), "an unknown id must not invent a report")

            // A freshly created task already has a log, so `/stats` answers right
            // after submission instead of 404-ing until the first step.
            val created = assertNotNull(runner.stats(status.id))
            assertEquals(1, created.events)
            assertEquals(0, created.rounds)
            assertFalse(created.tokensReported)

            runner.recordRunEvent(status.id, AgentRunEvent(AgentRunEvent.ROUND_START, turn = 1))
            runner.recordRunEvent(
                status.id,
                AgentRunEvent(
                    AgentRunEvent.USAGE,
                    turn = 1,
                    inputTokens = 900,
                    outputTokens = 90,
                    totalTokens = 990,
                    cachedInputTokens = 720,
                    cacheWriteInputTokens = 30,
                ),
            )
            runner.recordRunEvent(
                status.id,
                AgentRunEvent(AgentRunEvent.TOOL_CALL, tool = "coding.read", arguments = "{}", turn = 1),
            )
            runner.recordRunEvent(
                status.id,
                AgentRunEvent(
                    AgentRunEvent.TOOL_RESULT,
                    tool = "coding.read",
                    ok = false,
                    durationMs = 5,
                    text = "nope",
                    turn = 1,
                ),
            )
            runner.recordRunEvent(status.id, AgentRunEvent(AgentRunEvent.STEER, text = "focus"))

            val stats = assertNotNull(runner.stats(status.id))
            assertEquals(1, stats.rounds)
            assertEquals(1, stats.modelRequests)
            assertEquals(1, stats.toolCalls)
            assertEquals(1, stats.toolFailures)
            assertEquals(1, stats.steerMessages)
            assertEquals(900, stats.inputTokens)
            assertEquals(90, stats.outputTokens)
            assertEquals(990, stats.totalTokens)
            assertEquals(720, stats.cachedInputTokens, "the cache breakdown must survive the pass-through")
            assertEquals(30, stats.cacheWriteInputTokens)
            assertTrue(stats.cacheReported)
            assertEquals(0.8, stats.cacheHitRatio!!, 1e-9)
            assertTrue(stats.tokensReported)
            assertEquals(mapOf("coding.read" to 1L), stats.toolCounts)
            assertEquals(6, stats.events, "task.created plus the five reported steps")
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("agent-reported steps are sanitized on the way into the event log")
    fun runEventsAreSanitized() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            runner.recordRunEvent(
                status.id,
                AgentRunEvent(
                    AgentRunEvent.TOOL_CALL,
                    tool = "fill",
                    arguments = """{"selector":"input[type=password]","text":"hunter2"}""",
                    turn = 2,
                ),
            )
            runner.recordRunEvent(
                status.id,
                AgentRunEvent(
                    AgentRunEvent.TOOL_RESULT,
                    tool = "fill",
                    ok = false,
                    durationMs = 42,
                    text = "fill failed",
                    turn = 2,
                ),
            )

            val events = runner.events(status.id)
            val call = events.last { it.type == AgentRunEvent.TOOL_CALL }
            assertFalse(
                call.arguments!!.contains("hunter2"),
                "a typed credential must not reach the event log: ${call.arguments}",
            )
            assertEquals(2, call.turn)

            val result = events.last { it.type == AgentRunEvent.TOOL_RESULT }
            assertEquals(false, result.ok)
            assertEquals(42L, result.durationMs)
            assertEquals("fill failed", result.text)
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a long tool result keeps its tail so the failing line survives truncation")
    fun longToolResultsKeepTheirTail() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            // A real coding tool result: a banner, a lot of output, then the verdict.
            val output = "Session: devshell-3 " + "compile output ".repeat(60) +
                "Tests run: 12, Failures: 1, Errors: 0"
            runner.recordRunEvent(
                status.id,
                AgentRunEvent(AgentRunEvent.TOOL_RESULT, tool = "coding.mvnTest", ok = false, text = output),
            )
            // A model message keeps the head-only preview: its beginning is the point.
            runner.recordRunEvent(
                status.id,
                AgentRunEvent(AgentRunEvent.MODEL_TEXT, text = "Plan: " + "step ".repeat(200)),
            )

            val events = runner.events(status.id)
            val result = events.last { it.type == AgentRunEvent.TOOL_RESULT }
            assertTrue(
                result.text!!.endsWith("Tests run: 12, Failures: 1, Errors: 0"),
                "the verdict at the tail must survive: ${result.text}",
            )
            assertTrue(result.text!!.length <= AgentTaskEventSanitizer.MAX_PREVIEW_CHARS, "${result.text!!.length}")

            val modelText = events.last { it.type == AgentRunEvent.MODEL_TEXT }
            assertTrue(modelText.text!!.startsWith("Plan:"), modelText.text)
            assertTrue(modelText.text!!.endsWith("…"), "a model message is still head-truncated: ${modelText.text}")
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("an approval request and its decision become steps of the task's log")
    fun accessRequestsReachTheLog() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            val request = AccessRequest(
                id = "req-1",
                effect = Effect.FS_WRITE,
                target = Target.PathTarget(Path.of("/etc/hosts")),
                reason = "the run needs to edit /etc/hosts",
                ttlSeconds = null,
                requestedAt = Instant.now(),
            )

            // "waiting for an operator" is a state a supervisor has to notice: an
            // unattended run parked on an approval looks exactly like a slow tool.
            runner.recordAccessEvent(status, AccessApprovalEvent(request, AccessDecision.REQUESTED))
            runner.recordAccessEvent(
                status,
                AccessApprovalEvent(request, AccessDecision.DENIED, reason = "protected path"),
            )

            val pending = runner.events(status.id).last { it.type == AgentTaskEvent.TYPE_ACCESS_REQUESTED }
            assertEquals("req-1", pending.detail!!["requestId"])
            assertEquals("fs.write", pending.detail!!["effect"])
            assertTrue(pending.text!!.contains("waiting for approval"), pending.text)

            val resolved = runner.events(status.id).last { it.type == AgentTaskEvent.TYPE_ACCESS_RESOLVED }
            assertEquals("denied", resolved.detail!!["decision"])
            assertEquals("protected path", resolved.detail!!["reason"])
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a task's steps survive a runner restart, not only its status row")
    fun stepsSurviveARunnerRestart() {
        // The status row was always durable; the PROCESS was not — a restart restored "failed"
        // with no way to see how the run got there (issue #652 §4).
        val first = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        val taskId: String
        try {
            taskId = first.create().id
            first.recordRunEvent(
                taskId,
                AgentRunEvent(AgentRunEvent.ROUND_START, turn = 1, mutations = 2, readOnlyRounds = 0),
            )
            first.recordRunEvent(
                taskId,
                AgentRunEvent(
                    AgentRunEvent.GATE_EVALUATED,
                    detail = mapOf("passed" to false, "violations" to listOf("a file git does not show")),
                ),
            )
        } finally {
            // Closing flushes the write-behind queue: the shard is what a restart finds.
            first.close()
        }

        // A fresh runner IS the restart: nothing is in memory, only the shard on disk.
        val second = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val restored = second.events(taskId)
            assertTrue(restored.isNotEmpty(), "the restart must not lose the process")
            assertEquals(
                listOf(AgentTaskEvent.TYPE_CREATED, AgentRunEvent.ROUND_START, AgentTaskEvent.TYPE_GATE_EVALUATED),
                restored.map { it.type },
            )
            assertEquals(1L, restored.first().seq, "restored steps keep their sequence numbers")
            assertEquals(false, restored[2].detail!!["passed"], "the decision payload survives")

            // The counters are recomputed from the restored steps, so `/stats` answers too.
            val stats = assertNotNull(second.stats(taskId))
            assertEquals(1, stats.rounds)
            assertEquals(2L, stats.mutations)

            // A new step continues the persisted sequence instead of restarting it.
            second.recordRunEvent(taskId, AgentRunEvent(AgentRunEvent.MODEL_TEXT, text = "after the restart"))
            val appended = second.events(taskId).last()
            assertEquals(AgentRunEvent.MODEL_TEXT, appended.type)
            assertEquals(restored.size + 1L, appended.seq)
        } finally {
            second.close()
        }
    }

    @Test
    @DisplayName("an unknown task is not resurrected by reading its (absent) shard")
    fun readingAnUnknownTaskDoesNotCreateALog() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            assertNull(runner.eventsPage("ghost"))
            assertNull(runner.stats("ghost"))
            assertTrue(runner.events("ghost").isEmpty())
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a second session's restored snapshot keeps up with the live task's steps")
    fun aForeignSessionsSnapshotTracksTheLiveRun() {
        // Two sessions: the task is created and run by `owner`; `foreign` is another
        // session's runner that the REST probe can ask about the same task id.
        val owner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        val foreign = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val taskId = owner.create().id

            // The first poll lands while the task is still queued: the foreign runner can
            // only restore the one lifecycle step the shard holds so far. This snapshot is
            // what used to freeze the follower's live step view.
            val snapshot = assertNotNull(foreign.eventsPage(taskId))
            assertEquals(listOf(AgentTaskEvent.TYPE_CREATED), snapshot.events.map { it.type })

            // The owning session keeps running while the follower polls the foreign runner.
            owner.recordRunEvent(
                taskId,
                AgentRunEvent(AgentRunEvent.TOOL_CALL, tool = "b4.run", arguments = "{}"),
            )

            val page = assertNotNull(foreign.eventsPage(taskId, afterSeq = snapshot.nextSeq))
            assertEquals(
                listOf(AgentRunEvent.TOOL_CALL), page.events.map { it.type },
                "a restored snapshot must merge the steps the shard collected since it was built",
            )
            assertEquals("b4.run", page.events.single().tool)

            // And the owner's live page is the furthest along, so the REST probe's selection
            // (mostAdvancedEventPage) can never prefer the stale snapshot.
            val live = assertNotNull(owner.eventsPage(taskId))
            assertTrue(live.lastSeq > snapshot.lastSeq, "the live page must outrank the snapshot")
        } finally {
            foreign.close()
            owner.close()
        }
    }

    @Test
    @DisplayName("a terminal task leaves no steering queue behind")
    fun terminalTaskDoesNotLeakSteeringQueue() = runBlocking {
        val agent = mockAgent(AgentHistory(), "run-1")
        coEvery { agent.run(any<String>()) } returns AgentHistory()
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            val status = runner.execute("finish quickly")
            // The queue is dropped when the run ends, so a message typed after the
            // completion can never be drained by a later task of the same session.
            assertNull(runner.enqueueInput(status.id, "late"))
            assertTrue(runner.drainInputs(status.id).isEmpty())
        } finally {
            runner.close()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Issue #652: supervision surface (decision events, gauges, cursor honesty)
    // ─────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a decision step reaches the log with its detail, and unknown types are harmless")
    fun decisionEventsReachTheLog() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            runner.recordRunEvent(
                status.id,
                AgentRunEvent(
                    AgentRunEvent.GATE_EVALUATED,
                    detail = mapOf(
                        "passed" to false,
                        "strict" to true,
                        "violations" to listOf("filesChanged lists a file git does not show"),
                        "unlistedFiles" to listOf("ev.js"),
                    ),
                ),
            )

            val event = runner.events(status.id).last { it.type == AgentTaskEvent.TYPE_GATE_EVALUATED }
            assertEquals(false, event.detail!!["passed"])
            assertNotNull(event.schemaVersion, "new rows carry the model version")
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a round gauge updates the live status the 2-second status poll reads")
    fun roundGaugesReachTheStatus() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            runner.recordRunEvent(
                status.id,
                AgentRunEvent(AgentRunEvent.ROUND_START, turn = 3, mutations = 7, readOnlyRounds = 2),
            )

            assertEquals(7L, status.mutations, "the live status must carry the newest gauge")
            assertEquals(2, status.readOnlyRounds)

            val stats = runner.stats(status.id)!!
            assertEquals(7L, stats.mutations)
            assertEquals(2, stats.readOnlyRounds)
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a failed task's failure detail names the rule, the files and the red check")
    fun failureDetailIsAssembledFromDecisionEvents() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            runner.recordRunEvent(
                status.id,
                AgentRunEvent(
                    AgentRunEvent.VERIFY_VERDICT,
                    detail = mapOf(
                        "passed" to false,
                        "module" to "browser4-browser",
                        "checks" to listOf(mapOf("name" to "compile", "ran" to true, "ok" to false, "exitCode" to 1)),
                    ),
                ),
            )
            runner.recordRunEvent(
                status.id,
                AgentRunEvent(
                    AgentRunEvent.GATE_EVALUATED,
                    detail = mapOf(
                        "passed" to false,
                        "strict" to true,
                        "violations" to listOf("filesChanged lists 1 file(s) neither git nor this run's file trace shows: ev.js"),
                        "unlistedFiles" to listOf("ev.js"),
                    ),
                ),
            )
            status.failed(ResourceStatus.SC_EXPECTATION_FAILED)
            status.errorCode = AgentTaskStatus.ERROR_TOOL_ERROR
            status.resumable = true
            status.failureReason = "Finish report rejected: filesChanged lists 1 file(s) …"

            runner.attachFailureDetail(status)

            val detail = assertNotNull(status.failureDetail)
            assertEquals(AgentTaskStatus.ERROR_TOOL_ERROR, detail["errorCode"])
            assertEquals(true, detail["resumable"])
            @Suppress("UNCHECKED_CAST")
            val gate = detail["finishGate"] as Map<String, Any?>
            assertEquals(listOf("ev.js"), gate["unlistedFiles"])
            @Suppress("UNCHECKED_CAST")
            val verdict = detail["verdict"] as Map<String, Any?>
            assertEquals("browser4-browser", verdict["module"])
            assertNotNull(detail["reason"], "the prose reason stays available for a human")
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a successful task carries no failure detail, and the detached snapshot keeps it")
    fun failureDetailOnlyOnFailureAndSurvivesTheSnapshot() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            runner.attachFailureDetail(status)
            assertNull(status.failureDetail, "a healthy task has nothing to explain")

            status.failed(ResourceStatus.SC_EXPECTATION_FAILED)
            status.failureReason = "Task cancelled"
            status.cancelled = true
            runner.attachFailureDetail(status)
            val detail = assertNotNull(status.failureDetail)
            assertEquals(AgentTaskStatus.ERROR_CANCELLED, detail["errorCode"])

            // The persisted row is what a restart reads: `copy()` resets every
            // body-declared field, so the snapshot must carry it explicitly.
            val snapshot = status.detachedSnapshot()
            assertEquals(detail, snapshot.failureDetail)
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("the events page reports a resynced cursor instead of a silent gap")
    fun eventsPageReportsResync() {
        val runner = StatefulAgentRunner(mockSession(mockAgent(AgentHistory(), null)))
        try {
            val status = runner.create()
            assertNull(runner.eventsPage("unknown-task"), "no log is not the same as an empty page")

            val fromStart = assertNotNull(runner.eventsPage(status.id, afterSeq = 0))
            assertEquals(1L, fromStart.firstRetainedSeq)
            assertEquals(0L, fromStart.dropped)
            assertFalse(fromStart.resynced)

            val ahead = assertNotNull(runner.eventsPage(status.id, afterSeq = 99))
            assertTrue(ahead.events.isEmpty())
            assertEquals(99L, ahead.nextSeq, "an empty page must not move the cursor backwards")
            assertFalse(ahead.resynced)
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("TR-2.1/TR-2.4 a successful task triggers auto skill summary and the event replays from the store")
    fun successfulTaskTriggersAutoSkillSummaryAndReplays() {
        // Default is OFF (conservative): opt in for this test only.
        System.setProperty("browser4.agent.skill.summary.enabled", "true")
        System.setProperty("browser4.agent.skill.summary.registerMode", "draft")
        try {
            runBlocking {
                val agent = mockAgent(
                    history = AgentHistory(mutableListOf(state(1, "summarize task", "run-s"))),
                    lastRunSessionId = "run-s",
                )
                coEvery { agent.run(any<String>()) } returns AgentHistory(
                    mutableListOf(state(1, "summarize task", "run-s"), state(2, "summarize task", "run-s"))
                )
                val runner = StatefulAgentRunner(mockSession(agent))
                try {
                    val status = AgentTaskStatus()
                    runner.execute("summarize task", status)
                    assertTrue(status.isDone, "task must finish successfully to trigger the summary hook")

                    // triggerAutoSkillSummary runs on taskScope (async). Poll the replayable
                    // event store until the skill.summarize event lands (TR-2.4).
                    withTimeout(8000) {
                        while (runner.events(status.id).none { it.type == AgentTaskEvent.TYPE_SKILL_SUMMARIZE }) {
                            delay(50)
                        }
                    }
                    val replay = runner.events(status.id)
                    assertTrue(
                        replay.any { it.type == AgentTaskEvent.TYPE_SKILL_SUMMARIZE },
                        "a skill.summarize event must be present in the replayed stream (TR-2.1)",
                    )
                } finally {
                    runner.close()
                }
            }
        } finally {
            System.clearProperty("browser4.agent.skill.summary.enabled")
            System.clearProperty("browser4.agent.skill.summary.registerMode")
        }
    }

    @Test
    @DisplayName("AC-2 a failed task never triggers the auto skill summary hook")
    fun failedTaskDoesNotTriggerAutoSkillSummary() {
        System.setProperty("browser4.agent.skill.summary.enabled", "true")
        System.setProperty("browser4.agent.skill.summary.registerMode", "draft")
        try {
            runBlocking {
                val agent = mockAgent(
                    history = AgentHistory(mutableListOf(state(1, "summarize task", "run-s"))),
                    lastRunSessionId = "run-s",
                )
                coEvery { agent.run(any<String>()) } throws IllegalStateException("kaboom")
                val runner = StatefulAgentRunner(mockSession(agent))
                try {
                    val status = AgentTaskStatus()
                    runner.execute("summarize task", status)
                    assertNotEquals(ResourceStatus.SC_OK, status.statusCode, "task must fail for this test")

                    // The summary hook only fires on the success path. Give any stray async
                    // emission a window to land, then assert it never did (AC-2).
                    val landed = withTimeoutOrNull(2000) {
                        while (runner.events(status.id).none { it.type == AgentTaskEvent.TYPE_SKILL_SUMMARIZE }) {
                            delay(50)
                        }
                        true
                    }
                    assertNull(landed, "a failed task must not emit a skill.summarize event (AC-2)")
                } finally {
                    runner.close()
                }
            }
        } finally {
            System.clearProperty("browser4.agent.skill.summary.enabled")
            System.clearProperty("browser4.agent.skill.summary.registerMode")
        }
    }

    /**
     * The event-type vocabulary is declared twice: `AgentRunEvent` (what the agent emits)
     * and `AgentTaskEvent` (what the runner stores). The runner passes the string through,
     * so a rename on one side would silently produce untyped rows — this pins the copy.
     */
    @Test
    @DisplayName("every decision event type is spelled the same on both sides of the runner")
    fun decisionEventTypesAgreeAcrossLayers() {
        val pairs = mapOf(
            AgentRunEvent.VERIFY_VERDICT to AgentTaskEvent.TYPE_VERIFY_VERDICT,
            AgentRunEvent.GATE_EVALUATED to AgentTaskEvent.TYPE_GATE_EVALUATED,
            AgentRunEvent.REPAIR_ROUND to AgentTaskEvent.TYPE_REPAIR_ROUND,
            AgentRunEvent.REPAIR_EXHAUSTED to AgentTaskEvent.TYPE_REPAIR_EXHAUSTED,
            AgentRunEvent.FINISH_REPAIR to AgentTaskEvent.TYPE_FINISH_REPAIR,
            AgentRunEvent.FINISH_AMEND to AgentTaskEvent.TYPE_FINISH_AMEND,
            AgentRunEvent.NUDGE to AgentTaskEvent.TYPE_NUDGE,
            AgentRunEvent.ISOLATION_MERGE to AgentTaskEvent.TYPE_ISOLATION_MERGE,
        )

        pairs.forEach { (runEventType, taskEventType) ->
            assertEquals(taskEventType, runEventType, "the agent and the task log must agree on '$runEventType'")
        }
    }

    // -- browser channel selection ------------------------------------------
    //
    // Origin: the first `b4.run("goto …")` of a task launched a fresh headless Chrome by
    // default. The gate makes the model choose the browser channel first (b4.selectChannel);
    // the runner owns the gate's lifetime, so a companion agent shared across tasks never
    // inherits a previous task's choice.

    /** The switch is read from the session config, a relaxed mock here: say what it returns. */
    private fun channelSelectionEnabled(session: AgenticSession, enabled: Boolean) {
        every {
            session.sessionConfig.getBoolean(StatefulAgentRunner.CHANNEL_SELECTION_ENABLED_KEY, any())
        } returns enabled
    }

    /** A companion agent whose tool manager is a mock the test can verify against. */
    private fun agentWithTools(sessionId: String): Pair<RobustBrowserAgent, AgentToolManager> {
        val tools = mockk<AgentToolManager>(relaxed = true)
        val agent = mockRobustAgent(history = AgentHistory(), lastRunSessionId = sessionId)
        every { agent.agentToolManager } returns tools
        coEvery { agent.run(any<String>()) } coAnswers { AgentHistory() }
        return agent to tools
    }

    @Test
    @DisplayName("the task run token reaches agent.run so the shared gate is run-scoped")
    fun taskRunTokenReachesAgentRun() = runBlocking {
        val (agent, _) = agentWithTools("run-token")
        var observed: String? = null
        coEvery { agent.run(any<String>()) } coAnswers {
            observed = currentCoroutineContext()[ChannelRunToken]?.runId
            AgentHistory()
        }
        val runner = StatefulAgentRunner(mockSession(agent))
        try {
            runner.execute("open example.com", AgentTaskStatus(id = "run-token"))
            assertEquals("run-token", observed)
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a browsing task arms the browser channel gate before the first round and clears it when the task ends")
    fun browsingTaskArmsTheChannelGateAndClearsIt() = runBlocking {
        val (agent, tools) = agentWithTools("run-channel-gate")
        val session = mockSession(agent)
        channelSelectionEnabled(session, enabled = true)
        val runner = StatefulAgentRunner(session)
        try {
            // A named task id: the gate carries it into the structured decision record, so the
            // verification pins both the call and the id instead of any-argument.
            runner.execute("open example.com and report the title", AgentTaskStatus(id = "task-channel-gate"))

            // Armed before the model's first round (so the environment can be collected before
            // it), cleared when the task ends.
            coVerifyOrder {
                tools.armChannelSelection("task-channel-gate", any())
                agent.run(any<String>())
                tools.clearChannelSelection("task-channel-gate")
            }
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a failed task still clears the browser channel gate")
    fun failedTaskStillClearsTheChannelGate() = runBlocking {
        val (agent, tools) = agentWithTools("run-channel-failed")
        coEvery { agent.run(any<String>()) } throws IllegalStateException("model unavailable")
        val session = mockSession(agent)
        channelSelectionEnabled(session, enabled = true)
        val runner = StatefulAgentRunner(session)
        try {
            runner.execute("open example.com and report the title", AgentTaskStatus(id = "task-channel-failed"))

            verify(exactly = 1) { tools.armChannelSelection("task-channel-failed", any()) }
            verify(exactly = 1) { tools.clearChannelSelection("task-channel-failed") }
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a coding task is exempt from the browser channel gate")
    fun codingTaskDoesNotArmTheChannelGate() = runBlocking {
        val (agent, tools) = agentWithTools("run-channel-coding")
        val session = mockSession(agent)
        every { session.sessionConfig.getBoolean("browser4.agent.workspace.isolation.enabled", any()) } returns false
        channelSelectionEnabled(session, enabled = true)
        val runner = StatefulAgentRunner(session)
        try {
            runner.execute("refactor the parser", AgentTaskStatus(), coding = true)

            // Any task id: the assertion is that the gate is never armed, whatever it would carry.
            verify(exactly = 0) { tools.armChannelSelection(any(), any()) }
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("the switch off keeps a browsing task ungated")
    fun disabledSwitchKeepsABrowsingTaskUngated() = runBlocking {
        val (agent, tools) = agentWithTools("run-channel-off")
        val session = mockSession(agent)
        channelSelectionEnabled(session, enabled = false)
        val runner = StatefulAgentRunner(session)
        try {
            runner.execute("open example.com and report the title", AgentTaskStatus())

            verify(exactly = 0) { tools.armChannelSelection(any(), any()) }
        } finally {
            runner.close()
        }
    }

    @Test
    @DisplayName("a channel selection lands on the task's step log with the decision")
    fun channelSelectionIsRecordedOnTheTaskLog() = runBlocking {
        val (agent, tools) = agentWithTools("run-channel-log")
        val session = mockSession(agent)
        channelSelectionEnabled(session, enabled = true)
        val runner = StatefulAgentRunner(session)
        try {
            runner.execute("open example.com and report the title", AgentTaskStatus(id = "run-channel-log"))

            // The gate carries a sink: the executor cannot reach this runner's log, so the
            // decision is handed back instead of being written to the backend log only.
            val onRecorded = slot<(ChannelSelection) -> Unit>()
            coVerify { tools.armChannelSelection("run-channel-log", capture(onRecorded)) }

            // What the executor does once the selecting command succeeded.
            onRecorded.captured(
                ChannelSelection(command = "attach --cdp 9222", reason = "the login lives there")
            )

            val event = runner.events("run-channel-log")
                .single { it.type == AgentTaskEvent.TYPE_CHANNEL_SELECTED }
            assertEquals("attach", event.detail?.get("action"))
            assertEquals("cdp:9222", event.detail?.get("target"))
            assertEquals("attach --cdp 9222", event.detail?.get("command"))
            assertEquals("the login lives there", event.detail?.get("reason"))
            assertEquals("1.0", event.detail?.get("policyVersion"))
            // The durations are carried to the task log too (0 when not measured / `reuse`).
            assertEquals(0L, event.detail?.get("durationMs"))
            assertEquals(0L, event.detail?.get("discoverMs"))
            assertTrue(
                event.text.orEmpty().contains("browser channel: attach cdp:9222"),
                event.text.orEmpty(),
            )
        } finally {
            runner.close()
        }
    }
}
