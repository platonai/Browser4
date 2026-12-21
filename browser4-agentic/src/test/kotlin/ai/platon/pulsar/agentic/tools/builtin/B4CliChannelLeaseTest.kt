package ai.platon.pulsar.agentic.tools.builtin

import ai.platon.pulsar.agentic.cli.CliProcessManager
import ai.platon.pulsar.agentic.cli.CliResult
import ai.platon.pulsar.agentic.cli.CliRunRequest
import ai.platon.pulsar.agentic.context.ChannelRunToken
import ai.platon.pulsar.coding.CodingAgentShell
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.nio.file.Paths
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Two agent runs in one backend must not bind the same browser resource.
 *
 * The channel gate is per run, but the session slot and CDP endpoint it selects are process-wide.
 * Without a lease both runs `selectChannel("-s work attach --cdp …")` successfully and then drive
 * the same tab. These tests exercise the executor path (not just the registry) because the lease
 * is acquired and released around the selecting command.
 */
@DisplayName("b4 selectChannel leases the browser resource per run")
class B4CliChannelLeaseTest {

    private val shell = CodingAgentShell(Paths.get("."))

    private class Harness(
        private val states: Map<String, ChannelSelectionState>,
        val requests: MutableList<CliRunRequest> = mutableListOf(),
    ) {
        val executor: B4CliToolExecutor

        init {
            val manager = mockk<CliProcessManager>(relaxed = true)
            coEvery { manager.run(any(), any(), any()) } coAnswers {
                requests += firstArg<CliRunRequest>()
                CliResult(exitCode = 0, stdout = "ok", stderr = "", durationMs = 1)
            }
            executor = B4CliToolExecutor(
                cliProcessManager = manager,
                channelState = { states.values.firstOrNull() },
                channelStateForRun = { runId -> states[runId] },
            )
        }

        fun close() = executor.closeJobs()
    }

    @BeforeEach
    fun setUp() {
        BrowserResourceLeases.resetForTests()
    }

    @AfterEach
    fun tearDown() {
        BrowserResourceLeases.resetForTests()
    }

    private suspend fun select(
        harness: Harness,
        runId: String,
        command: String,
    ): String = withContext(ChannelRunToken(runId)) {
        harness.executor.callFunctionOn(
            "b4",
            "selectChannel",
            mapOf("command" to command, "reason" to "the task needs this browser"),
            shell,
        ) as String
    }

    private suspend fun run(harness: Harness, runId: String, args: String): String =
        withContext(ChannelRunToken(runId)) {
            harness.executor.callFunctionOn(
                "b4",
                "run",
                mutableMapOf<String, Any?>("args" to args),
                shell,
            ) as String
        }

    @Test
    @DisplayName("a second run cannot select a session slot the first run is driving")
    fun secondRunIsRefusedOnTheSameSlot() = runBlocking {
        val stateA = ChannelSelectionState(taskId = "run-a")
        val stateB = ChannelSelectionState(taskId = "run-b")
        val harness = Harness(mapOf("run-a" to stateA, "run-b" to stateB))
        try {
            val first = select(harness, "run-a", "-s work attach --cdp http://127.0.0.1:9222")
            assertFalse(first.contains("RESOURCE_BUSY"), first)
            assertNotNull(stateA.selection, "run-a selected its channel")

            val second = select(harness, "run-b", "-s work attach --cdp http://127.0.0.1:9222")
            assertTrue(second.contains("RESOURCE_BUSY"), second)
            assertTrue(second.contains("run-a"), "the refusal must name the owner: $second")
            assertTrue(second.contains("slot:work"), second)
            assertNull(
                stateB.selection,
                "a refused selection must not unlock run-b's gate"
            )
            assertEquals(1, harness.requests.size, "run-b's command must not have run at all")
        } finally {
            harness.close()
        }
    }

    @Test
    @DisplayName("a run may re-select the session it already holds")
    fun theSameRunMayReselectItsSlot() = runBlocking {
        val state = ChannelSelectionState(taskId = "run-a")
        val harness = Harness(mapOf("run-a" to state))
        try {
            assertFalse(select(harness, "run-a", "-s work attach --cdp 9222").contains("RESOURCE_BUSY"))
            assertFalse(
                select(harness, "run-a", "-s work attach --cdp 9222").contains("RESOURCE_BUSY"),
                "re-selection by the owning run must be idempotent"
            )
        } finally {
            harness.close()
        }
    }

    @Test
    @DisplayName("close releases the resource so another run can take the slot")
    fun closeReleasesTheLease() {
        runBlocking {
            val stateA = ChannelSelectionState(taskId = "run-a")
            val stateB = ChannelSelectionState(taskId = "run-b")
            val harness = Harness(mapOf("run-a" to stateA, "run-b" to stateB))
            try {
                select(harness, "run-a", "-s work attach --cdp 9222")
                assertTrue(
                    select(harness, "run-b", "-s work attach --cdp 9222").contains("RESOURCE_BUSY"),
                    "run-b must be refused while run-a holds the slot"
                )

                // `close` is implemented by the CLI; the mocked manager reports success, which is
                // exactly the success path the release hangs on.
                run(harness, "run-a", "-s work close")

                val afterClose = select(harness, "run-b", "-s work attach --cdp 9222")
                assertFalse(
                    afterClose.contains("RESOURCE_BUSY"),
                    "a released slot must be selectable by another run:\n$afterClose"
                )
                assertNotNull(stateB.selection)
            } finally {
                harness.close()
            }
        }
    }

}
