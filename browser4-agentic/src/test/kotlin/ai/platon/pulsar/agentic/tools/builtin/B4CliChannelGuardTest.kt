package ai.platon.pulsar.agentic.tools.builtin

import ai.platon.pulsar.coding.CodingAgentShell
import ai.platon.pulsar.coding.PermissionAudit
import ai.platon.pulsar.agentic.cli.CliProcessManager
import ai.platon.pulsar.agentic.cli.CliResult
import ai.platon.pulsar.agentic.cli.CliRunRequest
import ai.platon.pulsar.agentic.context.ChannelRunToken
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.nio.file.Paths
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A browsing task chooses the browser channel it drives (`b4.selectChannel`) before `b4.run`
 * may drive one.
 *
 * Origin: the first `b4.run("goto …")` of a task launched a fresh headless Chrome on the
 * unnamed session slot, and whether to attach first — which session already held the login —
 * was left to the model remembering to discover the environment.
 */
@DisplayName("b4 browser channel-selection gate")
class B4CliChannelGuardTest {

    private val shell = CodingAgentShell(Paths.get("."))

    private val selected = ChannelSelection(command = "reuse", reason = "the task's session is enough")

    private fun refusal(args: String, selection: ChannelSelection? = null): String? =
        b4CliChannelRefusal(args, selection)

    /** An executor whose gate reads [state], backed by a manager that records every request. */
    private class Harness(
        state: ChannelSelectionState?,
        result: () -> CliResult,
        private val resultFor: ((CliRunRequest) -> CliResult)? = null,
        stateForRun: ((String?) -> ChannelSelectionState?)? = null,
    ) {
        val requests = mutableListOf<CliRunRequest>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        val executor: B4CliToolExecutor

        init {
            coEvery { manager.run(any(), any(), any()) } coAnswers {
                val request = firstArg<CliRunRequest>()
                requests += request
                resultFor?.invoke(request) ?: result()
            }
            executor = B4CliToolExecutor(
                cliProcessManager = manager,
                channelState = { state },
                channelStateForRun = stateForRun,
            )
        }

        fun close() = executor.closeJobs()
    }

    private fun harness(
        state: ChannelSelectionState? = ChannelSelectionState(),
        result: () -> CliResult = { CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1) },
    ) = Harness(state, result)

    private suspend fun run(h: Harness, args: String, stdin: String? = null): String {
        val arguments = mutableMapOf<String, Any?>("args" to args)
        stdin?.let { arguments["stdin"] = it }
        return h.executor.callFunctionOn("b4", "run", arguments, shell) as String
    }

    private suspend fun select(h: Harness, command: String, reason: String = "why this channel"): String =
        h.executor.callFunctionOn("b4", "selectChannel", mapOf("command" to command, "reason" to reason), shell) as String

    // -- the pure gate -------------------------------------------------------

    @Test
    @DisplayName("nothing but the probes runs before a channel is selected")
    fun unselectedTaskIsDeniedByDefault() {
        listOf(
            "goto https://example.com",
            "-s work goto https://example.com",
            "snapshot -v 0",
            "click e12",
            "eval --stdin --json",
            "batch --json",
            "auth whoami",
            "swarm submit --task x",
        ).forEach { args ->
            val r = refusal(args)
            assertNotNull(r, "$args must be refused before a channel is selected")
            assertTrue(r.startsWith(PermissionAudit.DENIED), r)
            assertTrue(r.contains(PermissionAudit.CODE_CHANNEL_NOT_SELECTED), r)
            assertTrue(r.contains("b4.selectChannel"), "the hint must name the way out: $r")
        }
    }

    @Test
    @DisplayName("read-only probes and close stay available before a channel is selected")
    fun probesStayAvailableBeforeSelection() {
        listOf(
            "discover",
            "attach --list",
            "attach --list --cdp",
            "auth check --url https://example.com",
            "auth-check --url https://example.com",
            "list",
            "status",
            "version",
            "help",
            "help goto",
            "goto --help",
            "snapshot -h",
            // The quotes are PowerShell's: the CLI still receives a bare `--help` token.
            "goto \"--help\"",
            "close",
            "-s work close",
        ).forEach { assertNull(refusal(it), "$it is read-only and must stay available") }
    }

    @Test
    @DisplayName("after a selection the browsing commands run, but attach and open never do")
    fun bindingCommandsStayRefusedAfterSelection() {
        assertNull(refusal("goto https://example.com", selected))
        assertNull(refusal("-s work snapshot -v 0", selected))
        assertNull(refusal("batch --json", selected))
        assertNull(refusal("attach --list", selected), "attach --list remains a probe")
        assertNull(refusal("close", selected))

        listOf(
            "open --headless https://example.com",
            "-s work open --headed https://example.com",
            "attach --cdp 9222",
            "attach --extension",
            "ATTACH --CDP 9222",
        ).forEach { args ->
            val r = refusal(args, selected)
            assertNotNull(r, "$args must be refused even after a selection: a switch needs a reason")
            assertTrue(r.contains(PermissionAudit.CODE_COMMAND_NOT_ALLOWED), r)
            assertFalse(r.contains(PermissionAudit.CODE_CHANNEL_NOT_SELECTED), r)
            assertTrue(r.contains("b4.selectChannel"), "the refusal must point at b4.selectChannel: $r")
        }
    }

    @Test
    @DisplayName("attach and open are refused before a selection as binding commands, with the same way out")
    fun bindingCommandsAreRefusedBeforeSelectionToo() {
        listOf("open --headless https://example.com", "attach --cdp 9222").forEach { args ->
            val r = refusal(args)
            assertNotNull(r, "$args must be refused")
            assertTrue(r.contains(PermissionAudit.CODE_COMMAND_NOT_ALLOWED), r)
            assertTrue(r.contains("b4.selectChannel"), r)
        }
    }

    @Test
    @DisplayName("asking what a command does stays read-only")
    fun helpStaysReadOnly() {
        assertNull(refusal("open --help"))
        assertNull(refusal("attach -h"))
        assertNull(refusal("open --help", selected))
    }

    @Test
    @DisplayName("selectChannel accepts only a channel selection with a reason")
    fun selectChannelValidatesCommandAndReason() {
        assertNull(channelSelectionCommandRefusal("reuse", "the task needs no login"))
        assertNull(channelSelectionCommandRefusal("attach --cdp 9222", "a logged-in Chrome listens on 9222"))
        assertNull(channelSelectionCommandRefusal("-s work open --headless https://example.com", "fresh profile"))

        listOf(
            "goto https://example.com" to "why",
            "attach --list" to "why",
            "open --help" to "why",
            "reuse --fresh" to "why",
            "batch --json" to "why",
            "  " to "why",
        ).forEach { (command, reason) ->
            val r = channelSelectionCommandRefusal(command, reason)
            assertNotNull(r, "'$command' is not a channel selection: $r")
            assertTrue(r.contains(PermissionAudit.CODE_COMMAND_NOT_ALLOWED), r)
        }

        listOf("", "   ").forEach { reason ->
            val r = channelSelectionCommandRefusal("reuse", reason)
            assertNotNull(r, "a blank reason must be refused")
            assertTrue(r.contains("reason is empty"), r)
        }
    }

    // -- the gate inside b4.run ----------------------------------------------

    @Test
    @DisplayName("b4.run is refused before a selection and no process is started")
    fun runIsRefusedBeforeSelection() = runBlocking {
        val h = harness()
        try {
            listOf("goto https://example.com", "-s work goto https://example.com").forEach { args ->
                val r = run(h, args)
                assertTrue(r.contains(PermissionAudit.CODE_CHANNEL_NOT_SELECTED), r)
                assertTrue(r.contains("b4.selectChannel"), r)
            }
            coVerify(exactly = 0) { h.manager.run(any(), any(), any()) }
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("read-only probes and close pass the gate before a selection")
    fun probesPassTheGateBeforeSelection() = runBlocking {
        val h = harness()
        try {
            listOf("discover", "attach --list", "close").forEach { args ->
                assertEquals("ok", run(h, args), args)
            }
            assertEquals(listOf("discover", "attach --list", "close"), h.requests.map { it.args })
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("after a selection b4.run still refuses open and attach, pointing at selectChannel")
    fun runRefusesBindingCommandsAfterSelection() = runBlocking {
        val state = ChannelSelectionState().apply { selection = selected }
        val h = harness(state)
        try {
            assertEquals("ok", run(h, "goto https://example.com"))
            val r = run(h, "open --headless https://example.com")
            assertTrue(r.contains(PermissionAudit.CODE_COMMAND_NOT_ALLOWED), r)
            assertTrue(r.contains("b4.selectChannel"), r)
            assertEquals(listOf("goto https://example.com"), h.requests.map { it.args })
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("a stdin batch is refused before a selection, naming the step")
    fun stdinBatchIsRefusedBeforeSelection() = runBlocking {
        val h = harness()
        try {
            val r = run(
                h,
                "batch --json",
                stdin = """["goto https://example.com","snapshot -v 0"]""",
            )
            // Before a selection the whole `batch` command is refused by the command gate, so
            // the step list is never parsed; the refusal names the command that must wait.
            assertTrue(r.contains("'batch' cannot run yet"), r)
            assertTrue(r.contains(PermissionAudit.CODE_CHANNEL_NOT_SELECTED), r)
            coVerify(exactly = 0) { h.manager.run(any(), any(), any()) }
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("a stdin batch step that binds a browser is refused after a selection too")
    fun stdinBatchStepBindingIsRefusedAfterSelection() = runBlocking {
        val state = ChannelSelectionState().apply { selection = selected }
        val h = harness(state)
        try {
            val r = run(
                h,
                "batch --json",
                stdin = """["goto https://example.com","open --headless https://example.com"]""",
            )
            assertTrue(r.contains("command 2 (open --headless https://example.com)"), r)
            assertTrue(r.contains(PermissionAudit.CODE_COMMAND_NOT_ALLOWED), r)
            coVerify(exactly = 0) { h.manager.run(any(), any(), any()) }
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("a batch carried on stdin passes the same gate per step")
    fun stdinBatchPassesTheSameGate() = runBlocking {
        val state = ChannelSelectionState().apply { selection = selected }
        val h = harness(state)
        try {
            val r = run(h, "batch --json", stdin = """["attach --cdp 9222"]""")
            assertTrue(r.contains("command 1 (attach --cdp 9222)"), r)
            assertTrue(r.contains("b4.selectChannel"), r)
            coVerify(exactly = 0) { h.manager.run(any(), any(), any()) }
        } finally {
            h.close()
        }
    }

    private fun authJson(verdict: String, confidence: String, level: String? = "L1"): String {
        val levelJson = if (level == null) "null" else "\"$level\""
        return """{"url":"https://x.com/home","host":"x.com","verdict":"$verdict","confidence":"$confidence","level":$levelJson,"levels_run":["L0","L1"]}"""
    }

    @Test
    @DisplayName("requireLogin appends AUTH_UNVERIFIED for an unknown login, without re-locking")
    fun requireLoginUnknownAppendsAuthUnverified() = runBlocking {
        val state = ChannelSelectionState()
        val h = Harness(
            state,
            result = { CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1) },
            resultFor = { request ->
                if (request.args.contains("auth check")) {
                    CliResult(exitCode = 0, stdout = authJson("unknown", "medium"), stderr = "", durationMs = 1)
                } else {
                    CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1)
                }
            },
        )
        try {
            val r = h.executor.callFunctionOn(
                "b4",
                "selectChannel",
                mapOf(
                    "command" to "attach --cdp 9222",
                    "reason" to "the login lives there",
                    "requireLogin" to "https://x.com/home",
                ),
                shell,
            ) as String

            assertTrue(r.contains(PermissionAudit.CODE_AUTH_UNVERIFIED), r)
            assertTrue(r.contains("host=x.com"), r)
            assertEquals("unknown", state.selection!!.login!!.verdict)
            assertEquals("medium", state.selection!!.login!!.confidence)
            assertEquals(2, h.requests.size)
            assertTrue(h.requests[1].args.contains("auth check --url"), h.requests[1].args)
            // The gate still opened: AUTH_UNVERIFIED is a warning, not a refusal.
            assertNotNull(state.selection)
            val record = channelSelectionRecord("task-1", state.selection!!)
            val selection = record["selection"] as Map<*, *>
            assertTrue(selection.containsKey("login"), record.toString())
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("requireLogin appends AUTH_INSUFFICIENT only for confirmed absent/high")
    fun requireLoginAbsentHighIsAuthInsufficient() = runBlocking {
        val state = ChannelSelectionState()
        val h = Harness(
            state,
            result = { CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1) },
            resultFor = { request ->
                val stdout = if (request.args.contains("auth check")) {
                    authJson("absent", "high")
                } else {
                    "ok"
                }
                CliResult(exitCode = 0, stdout = stdout, stderr = "", durationMs = 1)
            },
        )
        try {
            val r = h.executor.callFunctionOn(
                "b4",
                "selectChannel",
                mapOf(
                    "command" to "attach --cdp 9222",
                    "reason" to "the login lives there",
                    "requireLogin" to "https://x.com/home",
                ),
                shell,
            ) as String

            assertTrue(r.contains(PermissionAudit.CODE_AUTH_INSUFFICIENT), r)
            assertFalse(r.contains(PermissionAudit.CODE_AUTH_UNVERIFIED), r)
            assertEquals("absent", state.selection!!.login!!.verdict)
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("a verified requireLogin result adds no warning")
    fun requireLoginVerifiedAddsNoWarning() = runBlocking {
        val state = ChannelSelectionState()
        val h = Harness(
            state,
            result = { CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1) },
            resultFor = { request ->
                val stdout = if (request.args.contains("auth check")) {
                    authJson("verified", "high", "L2")
                } else {
                    "ok"
                }
                CliResult(exitCode = 0, stdout = stdout, stderr = "", durationMs = 1)
            },
        )
        try {
            val r = h.executor.callFunctionOn(
                "b4",
                "selectChannel",
                mapOf(
                    "command" to "attach --cdp 9222",
                    "reason" to "the login lives there",
                    "requireLogin" to "https://x.com/home",
                ),
                shell,
            ) as String

            assertFalse(r.contains("AUTH_"), r)
            assertEquals("verified", state.selection!!.login!!.verdict)
            assertEquals("L2", state.selection!!.login!!.level)
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("requireLogin rejects a URL that is not absolute http(s)")
    fun requireLoginRejectsANonHttpUrl() = runBlocking {
        val h = harness()
        try {
            assertFails {
                runBlocking {
                    h.executor.callFunctionOn(
                        "b4",
                        "selectChannel",
                        mapOf(
                            "command" to "attach --cdp 9222",
                            "reason" to "the login lives there",
                            "requireLogin" to "x.com/home",
                        ),
                        shell,
                    )
                }
            }
        } finally {
            h.close()
        }
        Unit
    }

    @Test
    @DisplayName("a run token selects only that run's gate")
    fun runTokenSelectsOnlyItsGate() = runBlocking {
        val state = ChannelSelectionState()
        val h = Harness(
            state,
            result = { CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1) },
            stateForRun = { token -> if (token == "run-7") state else null },
        )
        try {
            val otherRun = withContext(ChannelRunToken("other-run")) {
                run(h, "goto https://example.com")
            }
            assertFalse(otherRun.startsWith(PermissionAudit.DENIED), otherRun)

            val thisRun = withContext(ChannelRunToken("run-7")) {
                run(h, "goto https://example.com")
            }
            assertTrue(thisRun.contains(PermissionAudit.CODE_CHANNEL_NOT_SELECTED), thisRun)
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("a task-level requireLogin is applied when the tool call omits it")
    fun taskLevelRequireLoginIsApplied() = runBlocking {
        val state = ChannelSelectionState(
            requiredLoginUrl = "https://x.com/home",
            strictLogin = false,
        )
        val h = Harness(
            state,
            result = { CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1) },
            resultFor = { request ->
                val stdout = if (request.args.contains("auth check")) {
                    authJson("unknown", "medium")
                } else {
                    "ok"
                }
                CliResult(exitCode = 0, stdout = stdout, stderr = "", durationMs = 1)
            },
        )
        try {
            val r = h.executor.callFunctionOn(
                "b4",
                "selectChannel",
                mapOf(
                    "command" to "attach --cdp 9222",
                    "reason" to "the task declared a login",
                ),
                shell,
            ) as String

            assertTrue(r.contains(PermissionAudit.CODE_AUTH_UNVERIFIED), r)
            assertEquals("https://x.com/home", state.requiredLoginUrl)
            assertEquals("unknown", state.selection!!.login!!.verdict)
            assertEquals(2, h.requests.size)
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("strict login refuses to unlock on unknown and keeps the gate closed")
    fun strictLoginKeepsTheGateClosedOnUnknown() = runBlocking {
        val state = ChannelSelectionState(
            requiredLoginUrl = "https://x.com/home",
            strictLogin = true,
        )
        val h = Harness(
            state,
            result = { CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1) },
            resultFor = { request ->
                val stdout = if (request.args.contains("auth check")) {
                    authJson("unknown", "medium")
                } else {
                    "ok"
                }
                CliResult(exitCode = 0, stdout = stdout, stderr = "", durationMs = 1)
            },
        )
        try {
            val r = h.executor.callFunctionOn(
                "b4",
                "selectChannel",
                mapOf(
                    "command" to "attach --cdp 9222",
                    "reason" to "the task requires a login",
                ),
                shell,
            ) as String

            assertTrue(r.startsWith(PermissionAudit.DENIED), r)
            assertTrue(r.contains(PermissionAudit.CODE_AUTH_UNVERIFIED), r)
            assertNull(state.selection)
            // The gate is still closed: the next browsing command is refused.
            val run = h.executor.callFunctionOn(
                "b4",
                "run",
                mapOf("args" to "goto https://x.com/home"),
                shell,
            ) as String
            assertTrue(run.contains(PermissionAudit.CODE_CHANNEL_NOT_SELECTED), run)
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("strict login accepts a verified state")
    fun strictLoginAcceptsVerified() = runBlocking {
        val state = ChannelSelectionState(
            requiredLoginUrl = "https://x.com/home",
            strictLogin = true,
        )
        val h = Harness(
            state,
            result = { CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1) },
            resultFor = { request ->
                val stdout = if (request.args.contains("auth check")) {
                    authJson("verified", "high", "L2")
                } else {
                    "ok"
                }
                CliResult(exitCode = 0, stdout = stdout, stderr = "", durationMs = 1)
            },
        )
        try {
            val r = h.executor.callFunctionOn(
                "b4",
                "selectChannel",
                mapOf(
                    "command" to "attach --cdp 9222",
                    "reason" to "the task requires a login",
                ),
                shell,
            ) as String

            assertFalse(r.startsWith(PermissionAudit.DENIED), r)
            assertEquals("verified", state.selection!!.login!!.verdict)
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("without an armed gate nothing is refused")
    fun noGateNoRefusal() = runBlocking {        val h = harness(state = null)
        try {
            assertEquals("ok", run(h, "goto https://example.com"))
            assertEquals("ok", run(h, "open --headless https://example.com"))
        } finally {
            h.close()
        }
    }

    // -- b4.selectChannel ----------------------------------------------------

    @Test
    @DisplayName("a successful selection unlocks the gate and is recorded with its reason")
    fun successfulSelectionUnlocksTheGate() = runBlocking {
        val state = ChannelSelectionState()
        val h = harness(state)
        try {
            assertTrue(run(h, "goto https://example.com").contains(PermissionAudit.CODE_CHANNEL_NOT_SELECTED))

            val r = select(h, "attach --cdp 9222", "a logged-in Chrome listens on 9222")
            assertEquals("ok", r)
            assertEquals("attach --cdp 9222", state.selection?.command)
            assertEquals("a logged-in Chrome listens on 9222", state.selection?.reason)

            // The selecting command ran through the same launch path, in the task workspace.
            val request = h.requests.single()
            assertEquals("attach --cdp 9222", request.args)
            assertEquals(shell.workspaceRoot, request.workingDir)

            assertEquals("ok", run(h, "goto https://example.com"))
            assertEquals(listOf("attach --cdp 9222", "goto https://example.com"), h.requests.map { it.args })
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("a failed selection keeps the gate closed and returns the CLI's error as is")
    fun failedSelectionKeepsTheGate() = runBlocking {
        val state = ChannelSelectionState()
        val h = harness(state) { CliResult(exitCode = 1, stdout = "", stderr = "Error: session slot is taken", durationMs = 5) }
        try {
            val r = select(h, "open --headless https://example.com")
            assertTrue(r.startsWith("b4.selectChannel [fail]"), r)
            assertTrue(r.contains("session slot is taken"), "the CLI's own error must stay: $r")
            assertNull(state.selection, "a failed command must not select anything")

            val still = run(h, "goto https://example.com")
            assertTrue(still.contains(PermissionAudit.CODE_CHANNEL_NOT_SELECTED), still)
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("reuse probes the binding with a read-only session-info call")
    fun reuseSelectsWithoutStartingAProcess() = runBlocking {
        val state = ChannelSelectionState()
        val h = harness(state)
        try {
            val r = select(h, "reuse", "the task needs no login")
            assertTrue(r.contains("reuse"), r)
            assertEquals("reuse", state.selection?.command)
            // The probe is a CLI call, but a read-only one; the old behavior started a browser
            // only on the first goto, which is what this mode must prevent.
            coVerify(exactly = 1) { h.manager.run(any(), any(), any()) }
            assertEquals("ok", run(h, "goto https://example.com"))
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("reuse of a session with no browser refuses browser commands before launch")
    fun reuseWithoutBrowserRefusesBrowserCommands() = runBlocking {
        val state = ChannelSelectionState()
        val h = Harness(
            state,
            result = { CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1) },
            resultFor = { request ->
                val stdout = if (request.args.contains("session info")) {
                    """{"sessionId":"s","hasBoundDriver":false}"""
                } else {
                    "ok"
                }
                CliResult(exitCode = 0, stdout = stdout, stderr = "", durationMs = 1)
            },
        )
        try {
            val selected = select(h, "reuse", "the task needs no browser of its own")
            assertTrue(selected.contains("[no-browser reuse]"), selected)
            assertTrue(state.reuseWithoutBrowser, "reuse must record the no-browser state")

            val blocked = run(h, "goto https://example.com")
            assertTrue(blocked.contains(PermissionAudit.CODE_NO_BROWSER_REUSE), blocked)
            assertEquals(1, h.requests.size, "the goto must never reach a CLI process")
            assertTrue(h.requests.single().args.contains("session info"), h.requests.toString())
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("reuse of a session that already has a browser keeps browser commands working")
    fun reuseWithBoundBrowserKeepsBrowserCommands() = runBlocking {
        val state = ChannelSelectionState()
        val h = Harness(
            state,
            result = { CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1) },
            resultFor = { request ->
                val stdout = if (request.args.contains("session info")) {
                    """{"sessionId":"s","hasBoundDriver":true}"""
                } else {
                    "ok"
                }
                CliResult(exitCode = 0, stdout = stdout, stderr = "", durationMs = 1)
            },
        )
        try {
            val selected = select(h, "reuse", "the task's session is already bound")
            assertFalse(selected.contains("[no-browser reuse]"), selected)
            assertFalse(state.reuseWithoutBrowser)
            assertEquals("ok", run(h, "goto https://example.com"))
            assertEquals(2, h.requests.size)
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("an invalid selection is refused before any process starts")
    fun invalidSelectionIsRefused() = runBlocking {
        val state = ChannelSelectionState()
        val h = harness(state)
        try {
            val r = select(h, "goto https://example.com")
            assertTrue(r.contains("does not select a browser channel"), r)
            assertNull(state.selection)
            coVerify(exactly = 0) { h.manager.run(any(), any(), any()) }
        } finally {
            h.close()
        }
    }

    // -- the environment text ------------------------------------------------

    @Test
    @DisplayName("a failed or timed-out discover keeps the gate informed, not broken")
    fun environmentTextSurvivesFailures() {
        assertEquals(
            "environment unavailable: Backend unreachable",
            channelEnvironmentText(CliResult(null, "", "", infraFailure = "Backend unreachable", durationMs = 0)),
        )
        assertEquals(
            "environment unavailable: discover did not finish in time",
            channelEnvironmentText(null),
        )

        val partial = channelEnvironmentText(
            CliResult(null, "CDP browsers:\n  9222 chrome\n", "", timedOut = true, durationMs = 30_000),
        )
        assertTrue(partial.contains("9222 chrome"), partial)
        assertTrue(partial.contains("may be partial"), partial)

        val huge = "x".repeat(CHANNEL_ENVIRONMENT_MAX_CHARS + 500)
        val truncated = channelEnvironmentText(CliResult(0, huge, "", durationMs = 1))
        assertEquals(CHANNEL_ENVIRONMENT_MAX_CHARS, truncated.lineSequence().first().length)
        assertTrue(truncated.contains("[truncated]"), truncated)
    }

    @Test
    @DisplayName("a discover that failed with output is named a failure, not passed off as a listing")
    fun failedDiscoverWithOutputIsNotAListing() {
        val panicked = channelEnvironmentText(
            CliResult(101, "", "thread 'main' panicked at daemon.rs:1", durationMs = 5),
        )
        assertTrue(panicked.startsWith("environment unavailable: "), panicked)
        assertTrue(panicked.contains("panicked"), "what it printed stays for diagnosis: $panicked")

        // A panic can print far more than a listing: the system prompt gets the same cut.
        val flooded = channelEnvironmentText(
            CliResult(101, "", "panicked: " + "x".repeat(CHANNEL_ENVIRONMENT_MAX_CHARS * 2), durationMs = 5),
        )
        assertTrue(flooded.length < CHANNEL_ENVIRONMENT_MAX_CHARS + 300, "not cut: ${flooded.length} chars")
        assertTrue(flooded.contains("[truncated]"), flooded)
    }

    // -- command chains -----------------------------------------------------

    @Test
    @DisplayName("a command chain is refused before a selection: its later commands cannot hide behind a probe")
    fun chainsCannotHideACommandBeforeSelection() {
        // The first command is a probe, the rest is not: a guard reading only the first
        // command would let the others through to the shell.
        listOf(
            "discover ; browser4-cli goto https://example.com",
            "status && browser4-cli eval document.title",
            "attach --list | browser4-cli click e12",
            "list & browser4-cli snapshot -v 0",
        ).forEach { args ->
            val r = refusal(args)
            assertNotNull(r, "$args must be refused before a selection")
            assertTrue(r.contains(PermissionAudit.CODE_CHANNEL_NOT_SELECTED), r)
        }
        listOf(
            "discover && browser4-cli attach --cdp 9222",
            "discover # nothing to see\nbrowser4-cli open --headless https://example.com",
        ).forEach { args ->
            val r = refusal(args)
            assertNotNull(r, "$args must be refused before a selection")
            // The binding command is what gets named, wherever it stands on the line.
            assertTrue(r.contains(PermissionAudit.CODE_COMMAND_NOT_ALLOWED), r)
            assertTrue(r.contains("b4.selectChannel"), r)
        }
    }

    @Test
    @DisplayName("after a selection a chain runs as usual, unless one of its commands binds a browser")
    fun chainsAreJudgedCommandByCommandAfterSelection() {
        assertNull(refusal("goto https://example.com ; snapshot -v 0", selected))
        assertNull(refusal("goto https://example.com && browser4-cli eval document.title", selected))
        // Unquoted `&`/`#` inside a URL make the line a chain; nothing in it binds a browser.
        assertNull(refusal("goto https://example.com/?a=1&b=2#top", selected))

        listOf(
            "goto https://example.com ; open --headless https://example.org",
            "goto https://example.com && browser4-cli attach --cdp 9222",
        ).forEach { args ->
            val r = refusal(args, selected)
            assertNotNull(r, "$args hides a binding command: it must be refused")
            assertTrue(r.contains("b4.selectChannel"), r)
        }
    }

    @Test
    @DisplayName("a separator inside quotes is data, not a chain")
    fun quotedSeparatorsStayData() {
        assertEquals(listOf("""eval "a || b ; c""""), shellSegments("""eval "a || b ; c""""))
        assertEquals(listOf("goto x", "eval 'p;q'"), shellSegments("goto x ; eval 'p;q'"))
        assertEquals(listOf("goto https://example.com/#top"), shellSegments("goto https://example.com/#top"))
        // A `#` that starts a token comments out the rest of its line.
        assertEquals(listOf("discover"), shellSegments("discover # a comment"))
        assertEquals(listOf("discover", "status"), shellSegments("discover # a comment\nstatus"))
        // So `eval "a || b ; c"` is one command: judged as eval, not as a chain.
        assertNull(refusal("""eval "a || b ; c"""", selected))
    }

    @Test
    @DisplayName("a backtick is literal and a parenthesis starts a command, as the shell reads them")
    fun backtickIsLiteralAndParenthesesStartACommand() {
        // The process manager neutralises backticks before the shell sees the line, so the
        // quote after this one really closes the string and the `;` really separates.
        val backtick = "eval \"x`\" ; browser4-cli open --headless https://example.com"
        assertEquals(
            listOf("eval \"x`\"", "browser4-cli open --headless https://example.com"),
            shellSegments(backtick),
        )
        assertTrue(refusal(backtick, selected)?.contains(PermissionAudit.CODE_COMMAND_NOT_ALLOWED) == true, backtick)

        // pwsh runs a parenthesised line as a command and passes on what it prints.
        val parenthesised = "eval (browser4-cli open --headless https://example.com)"
        assertEquals(listOf("eval", "browser4-cli open --headless https://example.com"), shellSegments(parenthesised))
        val r = refusal(parenthesised, selected)
        assertNotNull(r, "$parenthesised hides a binding command: it must be refused")
        assertTrue(r.contains(PermissionAudit.CODE_COMMAND_NOT_ALLOWED), r)
    }

    @Test
    @DisplayName("--help anywhere on a single command line makes it read-only")
    fun helpAnywhereIsReadOnly() {
        listOf("--help", "-h", "-s work --help", "--server http://127.0.0.1:8282 --help").forEach { args ->
            assertNull(refusal(args), "$args must stay available")
        }
    }

    @Test
    @DisplayName("--help inside a quoted payload is text, not a request for help")
    fun quotedHelpIsText() {
        listOf("""eval --js "1 // --help""""", """type e5 "see --help"""").forEach { args ->
            val before = refusal(args)
            assertNotNull(before, "$args drives the browser and must wait for a selection: $before")
            assertTrue(before.contains(PermissionAudit.CODE_CHANNEL_NOT_SELECTED), before)
            assertNull(refusal(args, selected), "$args runs as usual once a channel is selected")
        }
        // The same for a `--list` inside an argument: the attach still binds.
        listOf("""attach --cdp "9222 --list"""").forEach { args ->
            val r = refusal(args)
            assertNotNull(r, "$args must be refused: $r")
            assertTrue(r.contains(PermissionAudit.CODE_COMMAND_NOT_ALLOWED), r)
        }
    }

    @Test
    @DisplayName("a global flag's value is not mistaken for the command")
    fun globalFlagValueIsNotTheCommand() {
        listOf(
            "--proxy http://127.0.0.1:8080 discover",
            "--proxy http://127.0.0.1:8080 attach --list",
            "-s \"my session\" status",
        ).forEach { args ->
            assertNull(refusal(args), "$args is a probe and must stay available")
        }
        listOf("--proxy http://127.0.0.1:8080 open --headless https://example.com").forEach { args ->
            val r = refusal(args, selected)
            assertNotNull(r, "$args must be refused: $r")
            assertTrue(r.contains(PermissionAudit.CODE_COMMAND_NOT_ALLOWED), r)
        }
        // The lifecycle guard reads the same subcommand, so the flag no longer hides `stop`.
        assertNotNull(b4CliLifecycleRefusal("--proxy http://127.0.0.1:8080 stop"))
    }

    @Test
    @DisplayName("the short name b4 is the program too, wherever it starts a command")
    fun shortNameIsTheProgram() {
        listOf(
            "discover ; b4 open --headless https://example.com",
            "status && b4.cmd attach --cdp 9222",
            """pwsh -NoProfile -Command "b4 open --headless https://example.com"""",
        ).forEach { args ->
            val r = refusal(args, selected)
            assertNotNull(r, "$args hides a binding command: it must be refused")
            assertTrue(r.contains(PermissionAudit.CODE_COMMAND_NOT_ALLOWED), r)
            assertTrue(r.contains("b4.selectChannel"), r)
        }
        // A program name handed to the shell is not the command: what follows it is.
        assertNull(refusal("b4 discover"))
        assertNull(refusal("browser4-cli discover"))
        // A program name right after a global flag is the flag's value: a session named `b4`.
        assertNull(refusal("-s b4 discover"))
        assertNull(refusal("--session b4 attach --list"))
    }

    @Test
    @DisplayName("b4.help accepts a bare command path only: a metacharacter turns it into another command")
    fun helpTakesABareCommandPath() = runBlocking {
        val h = harness(state = null)
        try {
            // `attach --cdp 9222 #` would comment the appended `--help` out and attach.
            for (command in listOf("attach --cdp 9222 #", "attach --cdp 9222 ; echo", "open --x |")) {
                val error = assertFails { h.executor.callFunctionOn("b4", "help", mapOf("command" to command), shell) }
                val message = error.message ?: error.cause?.message
                assertTrue(message?.contains("bare command name") == true, error.toString())
            }
            coVerify(exactly = 0) { h.manager.run(any(), any(), any()) }

            assertEquals("ok", h.executor.callFunctionOn("b4", "help", mapOf("command" to "htmlsnapshot get"), shell))
            assertEquals("ok", h.executor.callFunctionOn("b4", "help", mapOf("command" to ""), shell))
            assertEquals(listOf("htmlsnapshot get --help", "--help"), h.requests.map { it.args })
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("selectChannel takes one command: a chain is refused before any process starts")
    fun selectChannelRefusesAChain() = runBlocking {
        val state = ChannelSelectionState()
        val h = harness(state)
        try {
            for (command in listOf("attach --cdp 9222 ; browser4-cli stop", "open --headless https://example.com && discover")) {
                val r = select(h, command)
                assertTrue(r.contains("does not select a browser channel"), r)
            }
            assertNull(state.selection)
            coVerify(exactly = 0) { h.manager.run(any(), any(), any()) }
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("a URL with an unquoted & is a chain; the refusal says to quote it")
    fun selectChannelRefusesAnUnquotedAmpersand() {
        val r = channelSelectionCommandRefusal("open https://example.com/?a=1&b=2", "why")
        assertNotNull(r)
        assertTrue(r.contains("quotes"), "the way out must be in the refusal: $r")
        assertNull(channelSelectionCommandRefusal("""open "https://example.com/?a=1&b=2"""", "why"))
    }

    // -- the structured decision record ---------------------------------------

    @Test
    @DisplayName("the recorded decision names the action and what it bound, parsed from the command")
    fun selectionRecordDescribesWhatActuallyRan() {
        assertEquals("attach", channelSelectionAction("attach --cdp 9222"))
        assertEquals("cdp:9222", channelSelectionTarget("attach --cdp 9222"))
        // A global flag before the subcommand does not change what was bound.
        assertEquals("extension:msedge", channelSelectionTarget("-s work attach --extension msedge"))
        // `--extension` without a channel attaches to the default browser of the family.
        assertEquals("extension:default", channelSelectionTarget("attach --extension"))
        assertEquals("endpoint:http://127.0.0.1:9222", channelSelectionTarget("attach --endpoint http://127.0.0.1:9222"))
        assertEquals("managed:chrome", channelSelectionTarget("open --headless https://example.com"))
        assertEquals("managed:brave", channelSelectionTarget("open --channel brave https://example.com"))
        // `reuse` binds nothing new: it is not reported as a target.
        assertEquals("reuse", channelSelectionAction("reuse"))
        assertNull(channelSelectionTarget("reuse"))

        val record = channelSelectionRecord(
            "task-7",
            ChannelSelection(command = "attach --cdp 9222", reason = "login lives there"),
        )
        assertEquals(CHANNEL_POLICY_VERSION, record["policyVersion"])
        assertEquals("task-7", record["taskId"])
        assertEquals("attach --cdp 9222", (record["selection"] as Map<*, *>)["command"])
        assertEquals("cdp:9222", (record["selection"] as Map<*, *>)["target"])
        assertEquals("login lives there", record["reason"])
        // Measured facts, so the preflight and the selection can be followed over time.
        assertEquals(0L, (record["selection"] as Map<*, *>)["durationMs"])
        assertEquals(0L, record["discoverMs"])

        val timed = channelSelectionRecord(
            "task-8",
            ChannelSelection(
                command = "attach --cdp 9222",
                reason = "login lives there",
                durationMs = 420,
                discoverMs = 1_700,
            ),
        )
        assertEquals(420L, (timed["selection"] as Map<*, *>)["durationMs"])
        assertEquals(1_700L, timed["discoverMs"])
    }

    @Test
    @DisplayName("a failed selection is typed, so a technical retry cannot become a silent browser swap")
    fun failedSelectionCarriesATypedCause() {
        fun code(text: String) =
            channelSelectionFailureAnnotation(text).substringAfter("code=").substringBefore("]")

        assertEquals("CDP_CONNECTION_FAILED", code("Error: connect ECONNREFUSED 127.0.0.1:9222"))
        assertEquals("CDP_CONNECTION_FAILED", code("attach timed out after 60s"))
        assertEquals("RESOURCE_BUSY", code("Error: an unnamed session already exists"))
        assertEquals("CHANNEL_NOT_FOUND", code("error: unsupported channel 'foo'"))
        assertEquals("AUTH_INSUFFICIENT", code("Error: Browser4 Extension not detected in msedge"))
        assertEquals("CHANNEL_SELECTION_FAILED", code("something nobody predicted"))

        // The line tells the model what the code permits: retry the same channel, not another one.
        val annotation = channelSelectionFailureAnnotation("Error: connect ECONNREFUSED 127.0.0.1:9222")
        assertTrue(annotation.contains("never substitute another browser"), annotation)
        assertTrue(annotation.contains("gate stays closed"), annotation)
    }

    @Test
    @DisplayName("a failed selection keeps the gate closed and names the cause in the returned result")
    fun failedSelectionResultIsAnnotated() = runBlocking {
        val state = ChannelSelectionState()
        val h = harness(state) {
            CliResult(exitCode = 1, stdout = "", stderr = "Error: connect ECONNREFUSED 127.0.0.1:9222", durationMs = 5)
        }
        try {
            val r = select(h, "attach --cdp 9222")
            assertTrue(r.contains("ECONNREFUSED"), "the CLI's own error must stay: $r")
            assertTrue(r.contains("[channel-failure code=CDP_CONNECTION_FAILED]"), r)
            assertNull(state.selection)
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("a channel command whose caller is cancelled is killed, not left attaching")
    fun cancelledSelectionKillsTheCommand() = runBlocking {
        val state = ChannelSelectionState()
        val started = CompletableDeferred<Job>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } coAnswers {
            val token: Job? = thirdArg()
            token?.let { started.complete(it) }
            // Like the real manager: a cancelled token ends the run.
            token?.join()
            CliResult(exitCode = null, stdout = "", stderr = "", durationMs = 1)
        }
        val executor = B4CliToolExecutor(cliProcessManager = manager, channelState = { state })
        try {
            val caller = launch {
                executor.callFunctionOn(
                    "b4", "selectChannel",
                    mapOf("command" to "attach --cdp 9222", "reason" to "why this channel"),
                    shell,
                )
            }
            val token = withTimeout(5_000) { started.await() }
            caller.cancelAndJoin()

            assertTrue(token.isCancelled, "the cancelled call must kill the command it started")
            assertNull(state.selection, "a cancelled command selects nothing")
        } finally {
            executor.closeJobs()
        }
    }

    // -- the task-scoped sink -------------------------------------------------

    @Test
    @DisplayName("a selection is handed to the task's sink, with the reason redacted")
    fun selectionIsHandedToTheTaskSinkRedacted() = runBlocking {
        val recorded = mutableListOf<ChannelSelection>()
        val state = ChannelSelectionState(taskId = "task-9", onRecorded = { recorded += it })
        val h = harness(state)
        try {
            select(h, "attach --cdp 9222", "the login lives there and password: hunter2")

            val selection = recorded.single()
            assertEquals("attach", selection.action)
            assertEquals("cdp:9222", selection.target)
            assertEquals("attach --cdp 9222", selection.command)
            // The reason is model prose quoting the user: a credential in it must not reach
            // the task log (or the prompt, which shows the same recorded reason).
            assertFalse(selection.reason.contains("hunter2"), selection.reason)
            assertTrue(selection.reason.contains("***"), selection.reason)
            assertEquals(selection.reason, state.selection?.reason, "prompt and audit record must agree")
        } finally {
            h.close()
        }
    }

    @Test
    @DisplayName("a selection with no gate armed is log-only, not a crash")
    fun selectionWithoutAGateIsLogOnly() = runBlocking {
        val h = harness(state = null)
        try {
            val r = select(h, "reuse", "the task needs no browser of its own")

            // `reuse` binds nothing, and with no gate armed there is nothing to record: the
            // call must neither start a process nor throw on the absent state.
            assertTrue(r.contains("no browser is attached or opened"), r)
            coVerify(exactly = 0) { h.manager.run(any(), any(), any()) }
        } finally {
            h.close()
        }
    }
}
