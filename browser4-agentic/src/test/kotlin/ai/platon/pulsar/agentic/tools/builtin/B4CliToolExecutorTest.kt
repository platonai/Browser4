package ai.platon.pulsar.agentic.tools.builtin

import ai.platon.pulsar.coding.CodingAgentShell
import ai.platon.pulsar.agentic.cli.CliProcessManager
import ai.platon.pulsar.agentic.cli.CliResult
import ai.platon.pulsar.agentic.cli.CliRunRequest
import ai.platon.pulsar.agentic.model.ToolCall
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Paths

class B4CliToolExecutorTest {

    private val executor = B4CliToolExecutor()
    private val shell = CodingAgentShell(Paths.get("."))

    @Test
    @DisplayName("b4.run description stays inside the fixed-overhead budget")
    fun runDescriptionStaysWithinTheBudget() {
        // The description is part of the fixed per-request overhead
        // (`bin/measure-prompt-tokens.ps1`). The bulk-collection / publishing / multi-step
        // recipes live in the browsing role and the resident quickstart, so the
        // description points at them instead of restating them: 3,919 chars before the
        // 2026-12-15 dedup (3,255 after), and every request paid for the duplicate.
        val description = executor.getToolSpecs()["run"]?.description ?: error("b4.run must be registered")

        assertTrue(
            description.length < 3_300,
            "b4.run description budget is 3,300 chars, got ${description.length}",
        )
        assertTrue(description.contains("stdin"), "the stdin payload contract must stay: $description")
        assertTrue(description.contains("system.skillDoc"), "the recipe pointer must stay: $description")
    }

    @Test
    fun `rejects agent run subcommand`() = runBlocking {
        val ex = assertThrows<IllegalArgumentException> {
            executor.callFunctionOn(
                domain = "b4", functionName = "run",
                args = mapOf("args" to "agent run 'do something'"),
                receiver = shell,
            )
        }
        assertTrue(ex.message!!.contains("Nested agent spawning"))
    }

    @Test
    fun `rejects agent-run subcommand`() = runBlocking {
        val ex = assertThrows<IllegalArgumentException> {
            executor.callFunctionOn(
                domain = "b4", functionName = "run",
                args = mapOf("args" to "agent-run 'do something'"),
                receiver = shell,
            )
        }
        assertTrue(ex.message!!.contains("Nested agent spawning"))
    }

    @Test
    fun `rejects act subcommand`() = runBlocking {
        val ex = assertThrows<IllegalArgumentException> {
            executor.callFunctionOn(
                domain = "b4", functionName = "run",
                args = mapOf("args" to "act 'do something'"),
                receiver = shell,
            )
        }
        assertTrue(ex.message!!.contains("Nested agent spawning"))
    }

    @Test
    fun `rejects leading whitespace agent run`() = runBlocking {
        val ex = assertThrows<IllegalArgumentException> {
            executor.callFunctionOn(
                domain = "b4", functionName = "run",
                args = mapOf("args" to "   agent run 'do something'"),
                receiver = shell,
            )
        }
        assertTrue(ex.message!!.contains("Nested agent spawning"))
    }

    // -- result classification (P0-2) -------------------------------------

    @Test
    fun `a json status error is a failure with its message preserved`() {
        // `browser4-cli --json` answers a failed command with an exit code of 0 for
        // some commands and a `status:error` envelope; b4.run used to report `[ok]`
        // and the model re-ran the same broken command four times.
        val result = CliResult(
            exitCode = 0,
            stdout = """{"status":"error","command":"eval","error":{"message":"Eval file '.b4scratch/missing.js' not found","code":"COMMAND_FAILED"}}""",
            stderr = "",
            durationMs = 12,
        )

        val text = classifyCliResult(result, "run", Paths.get("D:/ws/workspace.t1"))

        assertTrue(text.startsWith("b4.run [fail] "), text)
        assertTrue(text.contains("Eval file '.b4scratch/missing.js' not found"), text)
        assertNotNull(b4FailureReason(text))
    }

    @Test
    fun `a non-zero exit code is a failure`() {
        val result = CliResult(exitCode = 1, stdout = "", stderr = "Error: boom", durationMs = 20)

        val text = classifyCliResult(result, "run")

        assertTrue(text.startsWith("b4.run [fail] CLI exited with code 1"), text)
        assertTrue(text.contains("boom"), text)
    }

    @Test
    fun `a timeout names the timeout knob and splitting the work`() {
        val result = CliResult(exitCode = null, stdout = "", stderr = "", timedOut = true, durationMs = 30_000)

        val text = classifyCliResult(result, "run")

        assertTrue(text.contains("[fail] timed out"), text)
        assertTrue(text.contains("timeoutSeconds"), "the hint must name the knob: $text")
        // `batch` is deprecated, so the hint must not send the model back to it: the way to make
        // a timing-out command finish is to split it (a script can do that and more).
        assertTrue(text.contains("split"), "the hint must suggest splitting: $text")
        assertFalse(text.contains("batch"), "the hint must not advertise the deprecated command: $text")
    }

    @Test
    fun `a missing relative path failure names the working directory`() {
        val result = CliResult(
            exitCode = 1,
            stdout = "",
            stderr = "Error: Eval file '.b4scratch/x.js' not found",
            durationMs = 8,
        )

        val text = classifyCliResult(result, "run", Paths.get("D:/ws/workspace.abc"))

        assertTrue(text.contains("working directory"), text)
        assertTrue(text.contains("workspace.abc"), text)
    }

    @Test
    fun `the evaluate deadline hints at server-side waits, not a bigger timeout`() {
        // 2026-10-29 Gate: a 35s page-side sleep inside `eval --await` failed with
        // `[INTERNAL] browser_evaluate failed: No response | Runtime.evaluate | #14, (PT30S)`,
        // and no timeout knob could widen the driver's 30s deadline.
        val result = CliResult(
            exitCode = 1,
            stdout = "",
            stderr = "Error: [INTERNAL] browser_evaluate failed: No response | Runtime.evaluate | #14, (PT30S)",
            durationMs = 31_000,
        )

        val text = classifyCliResult(result, "run")

        assertTrue(text.contains("[hint]"), text)
        assertTrue(text.contains("30s driver deadline"), "the hint must name the deadline: $text")
        assertTrue(text.contains("wait --selector"), "the hint must point at wait: $text")
        assertTrue(text.contains("wait --fn"), text)
        assertTrue(text.contains("cannot widen"), "the hint must say a timeout will not help: $text")
    }

    @Test
    fun `per-item status errors do not fail a successful command`() {
        // A crawl reports a failed page as `"status":"error"` inside its item list;
        // only a TOP-LEVEL status is the command's own verdict.
        val result = CliResult(
            exitCode = 0,
            stdout = """{"pageUrl":"https://example.com","items":[{"url":"a","status":"error","error":"boom"}]}""",
            stderr = "",
            durationMs = 30,
        )

        assertNull(cliFailureReason(result))
        assertEquals(result.toModelText(), classifyCliResult(result, "run"))
    }

    @Test
    fun `a failed or cancelled job is a failure but a completed one is not`() {
        val completed = jobStateFailure("wait", "j1", "COMPLETED", "Job j1 state=COMPLETED\n42")
        assertEquals("Job j1 state=COMPLETED\n42", completed)

        val running = jobStateFailure("status", "j1", "RUNNING", "Job j1 state=RUNNING")
        assertEquals("Job j1 state=RUNNING", running)

        val failed = jobStateFailure("wait", "j1", "FAILED", "Job j1 state=FAILED\nfragment")
        assertTrue(failed.startsWith("b4.wait [fail] job j1 ended FAILED"), failed)

        val cancelled = jobStateFailure("status", "j1", "CANCELLED", "Job j1 state=CANCELLED")
        assertTrue(cancelled.startsWith("b4.status [fail] job j1 ended CANCELLED"), cancelled)
    }

    @Test
    fun `an infrastructure failure is a failure`() {
        val result = CliResult(
            exitCode = null, stdout = "", stderr = "",
            infraFailure = "Backend unreachable at http://localhost:18182", durationMs = 0,
        )

        val text = classifyCliResult(result, "run")

        assertTrue(text.startsWith("b4.run [fail] infrastructure failure"), text)
    }

    // -- cwd follows the live workspace (P0-3) ----------------------------

    @Test
    fun `the command runs in the current coding workspace, before and after a rebind`(@TempDir tmp: java.nio.file.Path) = runBlocking {
        // A stale executor (captured defaultWorkingDir) made a relative
        // `eval --file .b4scratch/x.js` resolve into the PREVIOUS task's workspace while
        // coding.* wrote into the new one (2026-10-28: "not found" four times).
        val requests = mutableListOf<CliRunRequest>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } coAnswers {
            requests += firstArg<CliRunRequest>()
            CliResult(exitCode = 0, stdout = "version 1.0.0", stderr = "", durationMs = 1)
        }
        val executor = B4CliToolExecutor(cliProcessManager = manager)
        try {
            val first = java.nio.file.Files.createDirectories(tmp.resolve("workspace.task-a"))
            executor.callFunctionOn(
                ToolCall(domain = "b4", method = "run", arguments = mutableMapOf("args" to "version")),
                CodingAgentShell(first),
            )

            val second = java.nio.file.Files.createDirectories(tmp.resolve("workspace.task-b"))
            executor.callFunctionOn(
                ToolCall(domain = "b4", method = "run", arguments = mutableMapOf("args" to "version")),
                CodingAgentShell(second),
            )

            assertEquals(
                listOf(first.toAbsolutePath().normalize(), second.toAbsolutePath().normalize()),
                requests.map { it.workingDir?.toAbsolutePath()?.normalize() },
                "each call must run in the workspace of the shell it is dispatched with",
            )
        } finally {
            executor.closeJobs()
        }
    }

    // -- browser channel selection: the environment --------------------------

    @Test
    @DisplayName("the browser environment is collected once per task, in the given directory")
    fun channelEnvironmentIsCollectedOncePerTask(@TempDir tmp: java.nio.file.Path) = runBlocking {
        // The `discover` listing is placed in the system prompt before the first model round;
        // the retries inside one run reuse it instead of scanning the machine again.
        val state = ChannelSelectionState()
        val requests = mutableListOf<CliRunRequest>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } coAnswers {
            requests += firstArg<CliRunRequest>()
            CliResult(exitCode = 0, stdout = "CDP browsers:\n  9222 chrome", stderr = "", durationMs = 2)
        }
        val executor = B4CliToolExecutor(cliProcessManager = manager, channelState = { state })
        try {
            val first = executor.channelEnvironment(tmp)
            val second = executor.channelEnvironment(tmp)

            assertEquals("CDP browsers:\n  9222 chrome", first)
            assertEquals(first, second)
            assertEquals(
                listOf("discover --no-recommend"), requests.map { it.args },
                "one discover per task execution; the static recommendation block is not requested"
            )
            assertEquals(CHANNEL_ENVIRONMENT_TIMEOUT_SECONDS, requests.single().timeoutSeconds)
            assertEquals(tmp, requests.single().workingDir)
            assertNotNull(state.environmentDurationMs, "the task records what the preflight cost")
            assertEquals(first, state.environment)
        } finally {
            executor.closeJobs()
        }
    }

    @Test
    @DisplayName("the listing is reused by the next task within its TTL, and reported as free")
    fun channelEnvironmentIsReusedAcrossTasks(@TempDir tmp: java.nio.file.Path) = runBlocking {
        // Consecutive browsing tasks on one session used to pay a fresh `discover` (~1.7 s) each.
        val requests = mutableListOf<CliRunRequest>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } coAnswers {
            requests += firstArg<CliRunRequest>()
            CliResult(exitCode = 0, stdout = "CDP browsers:\n  9222 chrome", stderr = "", durationMs = 2)
        }
        var state = ChannelSelectionState()
        val executor = B4CliToolExecutor(
            cliProcessManager = manager,
            channelState = { state },
            channelEnvironmentTtlMs = 30_000L,
        )
        try {
            val first = executor.channelEnvironment(tmp)
            assertNotNull(state.environmentDurationMs, "the first task reports what it paid")

            // The next task starts with a fresh per-task state and its OWN workspace (each task
            // gets one), so the cache must not be keyed by the working directory.
            state = ChannelSelectionState()
            val nextWorkspace = java.nio.file.Files.createDirectories(tmp.resolve("next-task"))
            val second = executor.channelEnvironment(nextWorkspace)

            assertEquals(first, second)
            assertEquals(1, requests.size, "the second task must reuse the cached listing")
            assertEquals(0L, state.environmentDurationMs, "a cache hit costs nothing")
        } finally {
            executor.closeJobs()
        }
    }

    @Test
    @DisplayName("a zero TTL disables listing reuse")
    fun channelEnvironmentCacheCanBeDisabled(@TempDir tmp: java.nio.file.Path) = runBlocking {
        val requests = mutableListOf<CliRunRequest>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } coAnswers {
            requests += firstArg<CliRunRequest>()
            CliResult(exitCode = 0, stdout = "listing", stderr = "", durationMs = 2)
        }
        var state = ChannelSelectionState()
        val executor = B4CliToolExecutor(
            cliProcessManager = manager,
            channelState = { state },
            channelEnvironmentTtlMs = 0L,
        )
        try {
            executor.channelEnvironment(tmp)
            state = ChannelSelectionState()
            executor.channelEnvironment(tmp)

            assertEquals(2, requests.size, "a zero TTL must collect again")
        } finally {
            executor.closeJobs()
        }
    }

    @Test
    @DisplayName("binding a browser invalidates the cached listing; reuse keeps it")
    fun bindingInvalidatesTheCachedListing(@TempDir tmp: java.nio.file.Path) = runBlocking {
        val requests = mutableListOf<CliRunRequest>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } coAnswers {
            requests += firstArg<CliRunRequest>()
            CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 2)
        }
        var state = ChannelSelectionState()
        val executor = B4CliToolExecutor(
            cliProcessManager = manager,
            channelState = { state },
            channelEnvironmentTtlMs = 30_000L,
        )
        try {
            executor.channelEnvironment(tmp)

            // `reuse` binds nothing, so the listing still describes this session.
            executor.callFunctionOn(
                "b4", "selectChannel",
                mapOf("command" to "reuse", "reason" to "the task's session is enough"),
                shell,
            )
            state = ChannelSelectionState()
            executor.channelEnvironment(tmp)
            assertEquals(
                1, requests.count { it.args.startsWith("discover") },
                "reuse must keep the cached listing"
            )

            // `attach` binds a browser, so a later task's listing would be wrong.
            executor.callFunctionOn(
                "b4", "selectChannel",
                mapOf("command" to "attach --cdp 9222", "reason" to "the login lives there"),
                shell,
            )
            state = ChannelSelectionState()
            executor.channelEnvironment(tmp)
            assertEquals(
                2, requests.count { it.args.startsWith("discover") },
                "binding a browser must drop the cached listing"
            )
        } finally {
            executor.closeJobs()
        }
    }

    @Test
    @DisplayName("closing a session invalidates the cached listing")
    fun closeInvalidatesTheCachedListing(@TempDir tmp: java.nio.file.Path) = runBlocking {
        val requests = mutableListOf<CliRunRequest>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } coAnswers {
            requests += firstArg<CliRunRequest>()
            CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 2)
        }
        var state = ChannelSelectionState()
        val executor = B4CliToolExecutor(
            cliProcessManager = manager,
            channelState = { state },
            channelEnvironmentTtlMs = 30_000L,
        )
        try {
            executor.channelEnvironment(tmp)
            executor.callFunctionOn("b4", "run", mapOf("args" to "close"), shell)

            state = ChannelSelectionState()
            executor.channelEnvironment(tmp)

            assertEquals(
                2, requests.count { it.args.startsWith("discover") },
                "a released session must not be served from the cached listing"
            )
        } finally {
            executor.closeJobs()
        }
    }

    @Test
    @DisplayName("the selection record carries the command and preflight durations")
    fun selectionRecordCarriesDurations(@TempDir tmp: java.nio.file.Path) = runBlocking {
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } returns
            CliResult(exitCode = 0, stdout = "listing", stderr = "", durationMs = 2)
        val state = ChannelSelectionState(taskId = "task-duration")
        val executor = B4CliToolExecutor(cliProcessManager = manager, channelState = { state })
        try {
            executor.channelEnvironment(tmp)
            executor.callFunctionOn(
                "b4", "selectChannel",
                mapOf("command" to "attach --cdp 9222", "reason" to "the login lives there"),
                shell,
            )

            val selection = assertNotNull(state.selection)
            assertTrue(selection.durationMs >= 0, "the command duration is measured, not declared")
            assertEquals(state.environmentDurationMs, selection.discoverMs)

            val record = channelSelectionRecord("task-duration", selection)
            assertEquals(
                selection.durationMs, (record["selection"] as Map<*, *>)["durationMs"],
                "the JSON line carries the same duration as the decision"
            )
            assertEquals(selection.discoverMs ?: 0L, record["discoverMs"])
        } finally {
            executor.closeJobs()
        }
    }

    @Test
    @DisplayName("without an armed gate no environment is collected")
    fun channelEnvironmentNeedsAnArmedGate() = runBlocking {
        val manager = mockk<CliProcessManager>(relaxed = true)
        val executor = B4CliToolExecutor(cliProcessManager = manager)
        try {
            assertNull(executor.channelEnvironment(null))
            coVerify(exactly = 0) { manager.run(any(), any(), any()) }
        } finally {
            executor.closeJobs()
        }
    }
}
