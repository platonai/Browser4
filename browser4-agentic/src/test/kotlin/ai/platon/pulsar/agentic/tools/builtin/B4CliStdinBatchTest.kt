package ai.platon.pulsar.agentic.tools.builtin

import ai.platon.pulsar.agentic.cli.CliProcessManager
import ai.platon.pulsar.agentic.cli.CliResult
import ai.platon.pulsar.agentic.cli.CliRunRequest
import ai.platon.pulsar.agentic.cli.CliTiming
import ai.platon.pulsar.coding.CodingAgentShell
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Paths

/**
 * The `b4.run` stdin payload path and the `batch --json` step guard (evaluation E-1/E-2).
 *
 * `b4.batch` is gone (#661): it duplicated `b4.run(args="batch --json", stdin=…)` and
 * cost ~1,699 characters of tool description on every request. The CLI's own `batch`
 * subcommand is deprecated (not advertised by `--help`/tips/skill docs/`b4.run`) but still
 * runs, so the payload path and the per-step guard below stay pinned until it is removed:
 * the command line is always the constant `batch --json`, which makes this the only place
 * the steps can be checked. The tests also pin that the removed tool cannot creep back.
 */
@DisplayName("b4.run stdin batch guard and payloads")
class B4CliStdinBatchTest {

    private val shell = CodingAgentShell(Paths.get("."))

    // -- the removed tool stays removed (#661) -----------------------------

    @Test
    @DisplayName("the b4 domain no longer registers a batch method")
    fun batchMethodIsNotRegistered() {
        val executor = B4CliToolExecutor()
        try {
            // #661 removed the tool because `b4.run(args="batch --json", stdin=…)` already
            // reaches the same CLI path, so a second description bought nothing but tokens.
            assertEquals(
                setOf("run", "status", "wait", "kill", "version", "help", "selectChannel"),
                executor.getToolSpecs().keys,
                "b4.batch must not come back as a disclosed tool",
            )
            val ex = assertThrows<IllegalArgumentException> {
                runBlocking {
                    executor.callFunctionOn(
                        domain = "b4", functionName = "batch",
                        args = mapOf("commands" to "snapshot -v 0"),
                        receiver = shell,
                    )
                }
            }
            assertTrue(ex.message!!.contains("Unsupported b4 method"), ex.message!!)
        } finally {
            executor.closeJobs()
        }
    }

    // -- the payload travels beside the command line (E-1) -----------------

    @Test
    @DisplayName("the stdin payload parser accepts both documented entry shapes")
    fun payloadAcceptsBothEntryShapes() {
        assertEquals(
            listOf("goto https://example.com", "click e12"),
            batchPayloadCommands("""["goto https://example.com", ["click", "e12"]]"""),
        )
        assertNull(batchPayloadCommands("""{"commands":["goto x"]}"""), "an object is not a command list")
        assertNull(batchPayloadCommands("[]"), "an empty list is not a command list")
        assertNull(batchPayloadCommands("not json"))
    }

    @Test
    @DisplayName("b4.run forwards a batch payload to one `batch --json` process")
    fun runForwardsBatchPayload(@TempDir tmp: java.nio.file.Path) = runBlocking {
        val requests = mutableListOf<CliRunRequest>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } coAnswers {
            requests += firstArg<CliRunRequest>()
            CliResult(exitCode = 0, stdout = "page title\n", stderr = "", durationMs = 5)
        }
        val executor = B4CliToolExecutor(cliProcessManager = manager)
        try {
            val payload = """["goto https://example.com","snapshot -v 0","click e12"]"""
            val text = executor.callFunctionOn(
                domain = "b4", functionName = "run",
                args = mapOf("args" to "batch --json", "stdin" to payload),
                receiver = CodingAgentShell(tmp),
            ) as String

            assertEquals("page title\n", text)
            val request = requests.single()
            assertEquals("batch --json", request.args, "the command line stays constant")
            assertEquals(
                listOf("goto https://example.com", "snapshot -v 0", "click e12"),
                batchPayloadCommands(request.stdin ?: error("no payload")),
                "the command list travels on stdin, so no step needs quoting",
            )
            assertEquals(tmp.toAbsolutePath().normalize(), request.workingDir?.toAbsolutePath()?.normalize())
        } finally {
            executor.closeJobs()
        }
    }

    @Test
    @DisplayName("b4.run carries stdin to the child instead of inlining it")
    fun runCarriesStdinPayload() = runBlocking {
        val requests = mutableListOf<CliRunRequest>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } coAnswers {
            requests += firstArg<CliRunRequest>()
            CliResult(exitCode = 0, stdout = "Example Domain", stderr = "", durationMs = 3)
        }
        val executor = B4CliToolExecutor(cliProcessManager = manager)
        try {
            val text = executor.callFunctionOn(
                domain = "b4", functionName = "run",
                args = mapOf("args" to "eval --stdin --json", "stdin" to "document.title"),
                receiver = shell,
            )

            assertEquals("Example Domain", text)
            val request = requests.single()
            // The command line has no quoting and no payload, so it stays in the
            // shell-free subset (evaluation §12.7) — that is the whole point.
            assertEquals("eval --stdin --json", request.args)
            assertEquals("document.title", request.stdin)
        } finally {
            executor.closeJobs()
        }
    }

    @Test
    @DisplayName("without a payload the request still means 'stdin is EOF'")
    fun absentPayloadStaysNull() = runBlocking {
        val requests = mutableListOf<CliRunRequest>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } coAnswers {
            requests += firstArg<CliRunRequest>()
            CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1)
        }
        val executor = B4CliToolExecutor(cliProcessManager = manager)
        try {
            executor.callFunctionOn(
                domain = "b4", functionName = "run",
                args = mapOf("args" to "snapshot -v 0"),
                receiver = shell,
            )
            assertNull(requests.single().stdin)
        } finally {
            executor.closeJobs()
        }
    }

    // -- the guards survive the payload (E-1) ------------------------------

    @Test
    @DisplayName("the same command list on b4.run's stdin is refused the same way")
    fun runWithBatchPayloadIsGuarded() = runBlocking {
        val manager = mockk<CliProcessManager>(relaxed = true)
        val executor = B4CliToolExecutor(cliProcessManager = manager)
        try {
            val text = executor.callFunctionOn(
                domain = "b4", functionName = "run",
                args = mapOf(
                    "args" to "batch --json",
                    "stdin" to """["goto https://example.com","stop"]""",
                ),
                receiver = shell,
            ) as String

            // The command line is always `batch --json`, so nothing else can see `stop`:
            // moving a command list onto stdin must not hide it from the lifecycle guard.
            assertTrue(text.startsWith("PERMISSION_DENIED | code="), "a refusal must render as [fail]: $text")
            assertTrue(text.contains("tool=b4.run"), "the refusal names the surviving tool: $text")
            assertTrue(text.contains("command 2 (stop) was refused"), text)
            assertTrue(text.contains("nothing ran"), "the model must know no step executed: $text")
            // "Nothing ran" is a promise about the process, not just about the text.
            coVerify(exactly = 0) { manager.run(any(), any(), any()) }
        } finally {
            executor.closeJobs()
        }
    }

    @Test
    @DisplayName("a batch that fails one step is a failure of the whole b4.run")
    fun partialBatchFailureIsReported() = runBlocking {
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } returns CliResult(
            exitCode = 5,
            stdout = "Example Domain",
            stderr = "Batch command 3 failed (click e99): not found",
            durationMs = 40,
        )
        val executor = B4CliToolExecutor(cliProcessManager = manager)
        try {
            val text = executor.callFunctionOn(
                domain = "b4", functionName = "run",
                args = mapOf(
                    "args" to "batch --json",
                    "stdin" to """["goto https://example.com","snapshot -v 0","click e99"]""",
                ),
                receiver = shell,
            ) as String

            // Exit code 5 means "a step failed": the steps that did run keep their output,
            // and the call must not read as a success (the model re-runs what looks [ok]).
            assertTrue(text.startsWith("b4.run [fail] "), text)
            assertTrue(text.contains("code 5"), text)
            assertTrue(text.contains("Batch command 3 failed (click e99)"), text)
            assertTrue(text.contains("Example Domain"), "the successful steps' output is kept: $text")
        } finally {
            executor.closeJobs()
        }
    }

    @Test
    @DisplayName("a non-batch stdin payload is not parsed as commands")
    fun nonBatchPayloadIsNotParsedAsCommands() = runBlocking {
        val requests = mutableListOf<CliRunRequest>()
        val manager = mockk<CliProcessManager>(relaxed = true)
        coEvery { manager.run(any(), any(), any()) } coAnswers {
            requests += firstArg<CliRunRequest>()
            CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1)
        }
        val executor = B4CliToolExecutor(cliProcessManager = manager)
        try {
            // JavaScript that merely *mentions* `stop` is not a CLI invocation: the
            // guard reads a batch's command list, it does not grep the payload. A
            // text-based guard would refuse perfectly ordinary scripts.
            executor.callFunctionOn(
                domain = "b4", functionName = "run",
                args = mapOf("args" to "eval --stdin", "stdin" to "document.title; // stop --help"),
                receiver = shell,
            )
            assertEquals("document.title; // stop --help", requests.single().stdin)
        } finally {
            executor.closeJobs()
        }
    }

    // -- timing is opt-in (E-4) --------------------------------------------

    @Test
    @DisplayName("the timing line appears only when the property asks for it")
    fun timingLineIsOptIn() {
        val result = CliResult(
            exitCode = 0,
            stdout = "42",
            stderr = "",
            durationMs = 2600,
            timing = CliTiming(startupMs = 282, httpMs = 2310, serverMs = 2240, netMs = 70, calls = 2, totalMs = 2600),
        )

        val quiet = classifyCliResult(result, "run")
        assertFalse(quiet.contains("[timing]"), "off by default: $quiet")

        val verbose = classifyCliResult(result, "run", timingVisible = true)
        assertTrue(verbose.contains("[timing] startup=282ms http=2310ms server=2240ms"), verbose)
        // The segments are additive: startup + http is the invocation, and the page
        // is `server` inside `http`.
        assertTrue(verbose.contains("net=70ms calls=2"), verbose)
    }
}
