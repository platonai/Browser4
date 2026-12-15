package ai.platon.pulsar.agent.tool

import ai.platon.pulsar.agentic.tools.advanced.agent.AgentTaskEvent
import ai.platon.pulsar.agentic.tools.advanced.agent.AgentTaskEventPage
import ai.platon.pulsar.agentic.tools.advanced.agent.AgentTaskRunStats
import ai.platon.pulsar.agentic.tools.specs.ToolResultValidator
import ai.platon.pulsar.coding.AccessPreset
import ai.platon.pulsar.common.ResourceStatus
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import ai.platon.pulsar.rest.api.entities.CommandAgentHistory
import ai.platon.pulsar.rest.api.entities.CommandAgentState
import ai.platon.pulsar.rest.api.entities.CommandStatus
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import java.nio.file.Files
import java.time.Instant

/**
 * The command domain must speak the same async contract as crawl: the shared
 * status envelope, the same vocabulary, and a cancel tool that reports rather
 * than pretends.
 */
@DisplayName("command async contract")
class CommandToolExecutorTest {

    private lateinit var runner: UserCommandExecutor
    private lateinit var executor: CommandToolExecutor
    private val mapper = pulsarObjectMapper()

    @BeforeEach
    fun setUp() {
        runner = Mockito.mock(UserCommandExecutor::class.java)
        executor = CommandToolExecutor(runner)
    }

    private fun call(method: String, args: Map<String, Any?>): String = runBlocking {
        executor.callFunctionOn("command", method, args, runner) as String
    }

    private fun json(method: String, args: Map<String, Any?>): Map<*, *> =
        mapper.readValue(call(method, args), Map::class.java)

    private fun status(
        id: String = "t1",
        statusCode: Int = ResourceStatus.SC_OK,
        processState: String = "done",
        message: String? = null,
        cancelled: Boolean = false,
    ) = CommandStatus(id = id, statusCode = statusCode, processState = processState, message = message, cancelled = cancelled)

    @Test
    @DisplayName("a finished command reports done, with no invented progress")
    fun doneCommandReportsDone() {
        `when`(runner.getStatus("s1", "t1")).thenReturn(status())

        val envelope = json("status", mapOf("id" to "t1", "sessionId" to "s1"))

        assertEquals("t1", envelope["taskId"])
        assertEquals("done", envelope["status"])
        assertEquals("command_status", envelope["statusTool"])
        assertEquals("command_cancel", envelope["cancelTool"])
        assertFalse(envelope.containsKey("processed"), "no steps recorded means no progress claim")
    }

    @Test
    @DisplayName("a running agent task reports elapsed time and its step count")
    fun runningAgentTaskReportsElapsedAndSteps() {
        val started = Instant.now().minusSeconds(90)
        val running = status(
            statusCode = ResourceStatus.SC_PROCESSING,
            processState = "in_progress",
            message = "Agent is working"
        ).apply {
            startedTime = started
            agentHistory = CommandAgentHistory(
                mutableListOf(CommandAgentState(step = 12), CommandAgentState(step = 13))
            )
        }
        `when`(runner.getStatus("s1", "t1")).thenReturn(running)

        val envelope = json("status", mapOf("id" to "t1", "sessionId" to "s1"))

        assertEquals("running", envelope["status"])
        assertEquals(2, envelope["processed"], "the agent's step count is the progress signal")
        val elapsedMs = (envelope["elapsedMs"] as Number).toLong()
        assertTrue(elapsedMs >= 90_000, "elapsedMs must reflect startedTime, got $elapsedMs")
    }

    @Test
    @DisplayName("the live tool-call counter is reported as progress while a CLI run is in flight")
    fun liveToolExecutionsAreReportedAsProgress() {
        // A CLI tool-loop run writes its step history only when it completes, so
        // the tool counter is the only progress signal available mid-run.
        val running = status(
            statusCode = ResourceStatus.SC_PROCESSING,
            processState = "in_progress",
            message = "Agent is working"
        ).apply { toolExecutions = 37 }
        `when`(runner.getStatus("s1", "t1")).thenReturn(running)

        val envelope = json("status", mapOf("id" to "t1", "sessionId" to "s1"))

        assertEquals("running", envelope["status"])
        assertEquals(37, envelope["processed"], "the tool counter is the only live progress signal")
    }

    @Test
    @DisplayName("the process state maps onto queued / running / failed")
    fun processStatesMapOntoTheVocabulary() {
        `when`(runner.getStatus("s1", "queued")).thenReturn(status(id = "queued", statusCode = ResourceStatus.SC_CREATED, processState = "created"))
        `when`(runner.getStatus("s1", "running")).thenReturn(status(id = "running", statusCode = ResourceStatus.SC_CREATED, processState = "in_progress"))
        `when`(runner.getStatus("s1", "failed")).thenReturn(
            status(id = "failed", statusCode = ResourceStatus.SC_INTERNAL_SERVER_ERROR, processState = "done", message = "boom")
        )

        assertEquals("queued", json("status", mapOf("id" to "queued", "sessionId" to "s1"))["status"])
        assertEquals("running", json("status", mapOf("id" to "running", "sessionId" to "s1"))["status"])
        val failed = json("status", mapOf("id" to "failed", "sessionId" to "s1"))
        assertEquals("failed", failed["status"])
        assertEquals("boom", failed["error"], "the message explains the failure instead of being dropped")
    }

    @Test
    @DisplayName("an unknown command id reports failed, so a client stops polling")
    fun unknownCommandIsTerminal() {
        `when`(runner.getStatus("s1", "nope")).thenReturn(null)

        val envelope = json("status", mapOf("id" to "nope", "sessionId" to "s1"))

        assertEquals("nope", envelope["taskId"])
        assertEquals("failed", envelope["status"])
    }

    @Test
    @DisplayName("cancel stops the runner and reports the outcome")
    fun cancelReportsTheOutcome() {
        `when`(runner.cancelAgentTask("t1")).thenReturn(true)
        `when`(runner.getStatus("s1", "t1")).thenReturn(status(processState = "in_progress", statusCode = ResourceStatus.SC_CREATED))

        val cancelled = json("cancel", mapOf("id" to "t1", "sessionId" to "s1"))
        assertEquals(true, cancelled["cancelled"])
        assertEquals("cancelled", cancelled["status"])

        Mockito.reset(runner)
        `when`(runner.cancelAgentTask("t2")).thenReturn(false)
        `when`(runner.getStatus("s1", "t2")).thenReturn(status(id = "t2"))

        val tooLate = json("cancel", mapOf("id" to "t2", "sessionId" to "s1"))
        assertEquals(false, tooLate["cancelled"], "a task that already finished is reported, not pretended")
        assertEquals("done", tooLate["status"])
        assertEquals("task already finished", tooLate["reason"], "and the answer says which case it was")
    }

    @Test
    @DisplayName("a live page visit says it cannot be cancelled, not that it is unknown")
    fun livePageVisitExplainsWhyItCannotBeCancelled() {
        `when`(runner.cancelAgentTask("p1")).thenReturn(false)
        `when`(runner.isPageVisitTask("p1")).thenReturn(true)
        `when`(runner.getStatus("s1", "p1")).thenReturn(
            status(id = "p1", statusCode = ResourceStatus.SC_CREATED, processState = "in_progress")
        )

        val cancelled = json("cancel", mapOf("id" to "p1", "sessionId" to "s1"))

        assertEquals(false, cancelled["cancelled"])
        assertEquals("running", cancelled["status"], "the task is still running — it is not unknown")
        assertEquals(
            "page visit tasks run to completion and cannot be cancelled",
            cancelled["reason"],
        )
    }

    @Test
    @DisplayName("a running synchronous task explains why nothing was cancelled")
    fun runningSynchronousTaskExplainsWhyNothingWasCancelled() {
        `when`(runner.cancelAgentTask("y1")).thenReturn(false)
        `when`(runner.getStatus("s1", "y1")).thenReturn(
            status(id = "y1", statusCode = ResourceStatus.SC_CREATED, processState = "in_progress")
        )

        val cancelled = json("cancel", mapOf("id" to "y1", "sessionId" to "s1"))

        assertEquals(false, cancelled["cancelled"])
        assertEquals("running", cancelled["status"])
        val reason = cancelled["reason"].toString()
        assertTrue(
            reason.contains("synchronous") && reason.contains("no cancellable job"),
            "the reason must explain the synchronous-run case instead of staying blank: $reason",
        )
    }

    @Test
    @DisplayName("the declared outputSchema accepts what the tools produce")
    fun outputSchemaMatchesProduction() {
        `when`(runner.getStatus("s1", "t1")).thenReturn(status())
        `when`(runner.getResult("s1", "t1")).thenReturn(null)
        `when`(runner.cancelAgentTask("t1")).thenReturn(true)

        listOf("status", "result", "cancel").forEach { method ->
            val spec = executor.getToolSpecs().getValue(method)
            assertNotNull(spec.outputSchema, "$method must declare an outputSchema")
            val issues = ToolResultValidator.validate(
                spec,
                ToolResultValidator.parse(call(method, mapOf("id" to "t1", "sessionId" to "s1"))),
            )
            assertEquals(
                emptyList<String>(), issues.map { "${it.path} ${it.message}" },
                "$method produced a result that violates its own schema",
            )
        }
    }

    @Test
    @DisplayName("a cancelled task reports the cancelled word on later polls, not failed")
    fun cancelledTaskReportsTheCancelledWord() {
        `when`(runner.getStatus("s1", "t1")).thenReturn(
            status(id = "t1", statusCode = ResourceStatus.SC_EXPECTATION_FAILED, message = "Task cancelled", cancelled = true)
        )

        val envelope = json("status", mapOf("id" to "t1", "sessionId" to "s1"))

        assertEquals("cancelled", envelope["status"], "a user-requested cancel must not look like a task failure")
        assertEquals(ResourceStatus.SC_EXPECTATION_FAILED, envelope["statusCode"])
        assertEquals("Task cancelled", envelope["message"])
        assertFalse(envelope.containsKey("error"), "cancelled is not an error")
    }

    @Test
    @DisplayName("run declares the full task policy")
    fun runDeclaresTheTaskPolicy() {
        val policy = executor.getToolSpecs().getValue("run").task

        assertNotNull(policy)
        assertEquals("command_status", policy!!.statusTool)
        assertEquals("command_result", policy.resultTool)
        assertEquals("command_cancel", policy.cancelTool)
    }

    @Test
    @DisplayName("run passes an explicit coding flag to the executor")
    fun runForwardsExplicitCodingFlag() {
        runBlocking {
            `when`(runner.submitPlainCommand("s1", "fix pom.xml", null, true, null, null)).thenReturn("t-coding")

            val taskId = call("run", mapOf("command" to "fix pom.xml", "sessionId" to "s1", "coding" to true))

            assertEquals("t-coding", taskId)
            Mockito.verify(runner).submitPlainCommand("s1", "fix pom.xml", null, true, null, null)
        }
    }

    @Test
    @DisplayName("run without the coding flag submits a browser task (the default, never guessed)")
    fun runWithoutCodingFlagIsABrowserTask() {
        runBlocking {
            `when`(runner.executePlainCommand("s1", "open the page", null, null, null)).thenReturn(status())

            json("run", mapOf("command" to "open the page", "sessionId" to "s1", "async" to false))

            Mockito.verify(runner).executePlainCommand("s1", "open the page", null, null, null)
        }
    }

    @Test
    @DisplayName("run forwards the per-task auto skill switch")
    fun runForwardsAutoSkillSwitch() {
        runBlocking {
            `when`(runner.submitPlainCommand("s1", "task", autoSkill = true)).thenReturn("t-skill")

            val taskId = call(
                "run",
                mapOf("command" to "task", "sessionId" to "s1", "autoSkill" to true),
            )

            assertEquals("t-skill", taskId)
            Mockito.verify(runner).submitPlainCommand("s1", "task", autoSkill = true)
        }
    }

    @Test
    @DisplayName("run without an auto skill switch leaves the backend default authoritative")
    fun runWithoutAutoSkillSwitchSendsNothing() {
        runBlocking {
            `when`(runner.submitPlainCommand("s1", "task")).thenReturn("t-default")

            val taskId = call("run", mapOf("command" to "task", "sessionId" to "s1"))

            assertEquals("t-default", taskId)
            Mockito.verify(runner).submitPlainCommand("s1", "task", autoSkill = null)
        }
    }

    @Test
    @DisplayName("run forwards the task-level login requirement")
    fun runForwardsTaskLevelLoginRequirement() {
        runBlocking {
            `when`(
                runner.submitPlainCommand(
                    "s1", "task",
                    requireLogin = "https://x.com/home",
                    strictLogin = true,
                ),
            ).thenReturn("t-login")

            val taskId = call(
                "run",
                mapOf(
                    "command" to "task",
                    "sessionId" to "s1",
                    "requireLogin" to "https://x.com/home",
                    "strictLogin" to true,
                ),
            )

            assertEquals("t-login", taskId)
            Mockito.verify(runner).submitPlainCommand(
                "s1", "task",
                requireLogin = "https://x.com/home",
                strictLogin = true,
            )
        }
    }

    @Test
    @DisplayName("strictLogin is rejected without a requireLogin URL")
    fun strictLoginWithoutRequirementIsRejected() {
        assertThrows<IllegalArgumentException> {
            call("run", mapOf("command" to "task", "sessionId" to "s1", "strictLogin" to true))
        }
    }

    @Test
    @DisplayName("requireLogin rejects a URL that is not absolute http(s)")
    fun requireLoginRejectsANonHttpUrl() {
        assertThrows<IllegalArgumentException> {
            call("run", mapOf("command" to "task", "sessionId" to "s1", "requireLogin" to "x.com/home"))
        }
    }

    @Test
    @DisplayName("run declares the coding argument so clients can discover it")
    fun runDeclaresTheCodingArgument() {
        val coding = executor.getToolSpecs().getValue("run").arguments.first { it.name == "coding" }
        val description = coding.description ?: ""

        assertTrue(description.contains("explicit", ignoreCase = true))
        assertTrue(description.contains("browser", ignoreCase = true))
    }

    @Test
    @DisplayName("run rejects a non-boolean coding flag")
    fun runRejectsNonBooleanCoding() {
        val ex = assertThrows<IllegalArgumentException> {
            call("run", mapOf("command" to "task", "sessionId" to "s1", "coding" to "yes"))
        }

        assertTrue(ex.message!!.contains("coding"), ex.message)
    }

    @Test
    @DisplayName("run accepts the only remaining engine id and forwards nothing")
    fun runAcceptsTheRemainingEngineId() {
        runBlocking {
            `when`(runner.submitPlainCommand("s1", "task", null, null, null, null, null)).thenReturn("t-cli")

            val taskId = call("run", mapOf("command" to "task", "sessionId" to "s1", "engine" to "cli"))

            assertEquals("t-cli", taskId)
            Mockito.verify(runner).submitPlainCommand("s1", "task", null, null, null, null, null)
        }
    }

    @Test
    @DisplayName("run rejects the removed observe-act engine instead of silently running another one")
    fun runRejectsRemovedEngine() {
        val ex = assertThrows<IllegalArgumentException> {
            call("run", mapOf("command" to "task", "sessionId" to "s1", "engine" to "observe-act"))
        }

        assertTrue(ex.message!!.contains("removed"), ex.message)
        assertTrue(ex.message!!.contains("observe-act"), ex.message)
        Mockito.verifyNoInteractions(runner)
    }

    @Test
    @DisplayName("run rejects an unknown engine id loudly")
    fun runRejectsUnknownEngine() {
        val ex = assertThrows<IllegalArgumentException> {
            call("run", mapOf("command" to "task", "sessionId" to "s1", "engine" to "clli"))
        }

        assertTrue(ex.message!!.contains("Unknown engine"), ex.message)
        Mockito.verifyNoInteractions(runner)
    }

    @Test
    @DisplayName("run forwards the access preset so a task can be narrowed to read-build")
    fun runForwardsAccessPreset() {
        runBlocking {
            `when`(
                runner.submitPlainCommand("s1", "report the module", null, null, null, null, AccessPreset.READ_BUILD)
            ).thenReturn("t-access")

            val taskId = call(
                "run",
                mapOf("command" to "report the module", "sessionId" to "s1", "access" to "read-build")
            )

            assertEquals("t-access", taskId)
            Mockito.verify(runner)
                .submitPlainCommand("s1", "report the module", null, null, null, null, AccessPreset.READ_BUILD)
        }
    }

    @Test
    @DisplayName("run forwards --unrestricted so the task runs with the OS user's own permissions")
    fun runForwardsUnrestricted() {
        runBlocking {
            `when`(
                runner.submitPlainCommand(
                    "s1", "upgrade the plugins", null, null, null, null, null, true, null, null,
                    addDirs = emptyList(), unrestricted = true,
                )
            ).thenReturn("t-unrestricted")

            val taskId = call(
                "run",
                mapOf("command" to "upgrade the plugins", "sessionId" to "s1", "unrestricted" to true)
            )

            assertEquals("t-unrestricted", taskId)
            Mockito.verify(runner).submitPlainCommand(
                "s1", "upgrade the plugins", null, null, null, null, null, true, null, null,
                addDirs = emptyList(), unrestricted = true,
            )
        }
    }

    @Test
    @DisplayName("run rejects an unknown access preset instead of silently granting full")
    fun runRejectsUnknownAccessPreset() {
        val ex = assertThrows<IllegalArgumentException> {
            call("run", mapOf("command" to "task", "sessionId" to "s1", "access" to "readonly"))
        }

        assertTrue(ex.message!!.contains("Unknown access"), ex.message)
        Mockito.verifyNoInteractions(runner)
    }

    @Test
    @DisplayName("run forwards unattended=false for a watched (TTY) task")
    fun runForwardsWatchedTask() {
        runBlocking {
            `when`(
                runner.submitPlainCommand(
                    "s1", "report the module", null, null, null, null,
                    AccessPreset.READ, false, null, null
                )
            ).thenReturn("t-watched")

            val taskId = call(
                "run",
                mapOf(
                    "command" to "report the module",
                    "sessionId" to "s1",
                    "access" to "read",
                    "unattended" to false,
                )
            )

            assertEquals("t-watched", taskId)
            Mockito.verify(runner).submitPlainCommand(
                "s1", "report the module", null, null, null, null,
                AccessPreset.READ, false, null, null
            )
        }
    }

    @Test
    @DisplayName("run treats an omitted unattended flag as an unattended job")
    fun runDefaultsToUnattended() {
        runBlocking {
            `when`(
                runner.submitPlainCommand("s1", "task", null, null, null, null, null, true, null, null)
            ).thenReturn("t-unattended")

            val taskId = call("run", mapOf("command" to "task", "sessionId" to "s1"))

            assertEquals("t-unattended", taskId)
            Mockito.verify(runner).submitPlainCommand(
                "s1", "task", null, null, null, null, null, true, null, null
            )
        }
    }

    @Test
    @DisplayName("run forwards goal=true as the explicit goal-mode opt-in")
    fun runForwardsGoalOptIn() {
        runBlocking {
            `when`(runner.submitPlainCommand("s1", "task", goal = true)).thenReturn("t-goal")

            val taskId = call(
                "run",
                mapOf("command" to "task", "sessionId" to "s1", "goal" to true),
            )

            assertEquals("t-goal", taskId)
            Mockito.verify(runner).submitPlainCommand("s1", "task", goal = true)
        }
    }

    @Test
    @DisplayName("run leaves goal mode to the unattended default when the flag is omitted")
    fun runLeavesGoalModeToTheUnattendedDefault() {
        runBlocking {
            `when`(runner.submitPlainCommand("s1", "task", goal = null)).thenReturn("t-default-goal")

            val taskId = call("run", mapOf("command" to "task", "sessionId" to "s1"))

            assertEquals("t-default-goal", taskId)
            Mockito.verify(runner).submitPlainCommand("s1", "task", goal = null)
        }
    }

    @Test
    @DisplayName("run forwards --add-dir folders so the task can reach them")
    fun runForwardsAddedDirs() {
        val dir = Files.createTempDirectory("b4-add-dir-")
        try {
            val resolved = dir.toAbsolutePath().normalize()
            runBlocking {
                `when`(
                    runner.submitPlainCommand(
                        "s1", "port the helper", null, true, null, null, null, true, null, null, listOf(resolved)
                    )
                ).thenReturn("t-add-dirs")

                val taskId = call(
                    "run",
                    mapOf(
                        "command" to "port the helper",
                        "sessionId" to "s1",
                        "coding" to true,
                        "addDirs" to listOf(dir.toString()),
                    )
                )

                assertEquals("t-add-dirs", taskId)
                Mockito.verify(runner).submitPlainCommand(
                    "s1", "port the helper", null, true, null, null, null, true, null, null, listOf(resolved)
                )
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    @DisplayName("run rejects an --add-dir folder that does not exist instead of starting a doomed task")
    fun runRejectsMissingAddedDir() {
        val missing = Files.createTempDirectory("b4-add-dir-").resolve("does-not-exist")
        try {
            val ex = assertThrows<IllegalArgumentException> {
                call(
                    "run",
                    mapOf("command" to "task", "sessionId" to "s1", "addDirs" to listOf(missing.toString()))
                )
            }

            assertTrue(ex.message!!.contains("not an existing directory"), ex.message)
            Mockito.verifyNoInteractions(runner)
        } finally {
            missing.parent.toFile().deleteRecursively()
        }
    }

    @Test
    @DisplayName("run rejects a relative --add-dir path: only the CLI can resolve one")
    fun runRejectsRelativeAddedDir() {
        val ex = assertThrows<IllegalArgumentException> {
            call("run", mapOf("command" to "task", "sessionId" to "s1", "addDirs" to listOf("relative/folder")))
        }

        assertTrue(ex.message!!.contains("absolute path"), ex.message)
        Mockito.verifyNoInteractions(runner)
    }

    @Test
    @DisplayName("run forwards --workspace so the task runs in place in the directory the caller named")
    fun runForwardsExplicitWorkspace() {
        val dir = Files.createTempDirectory("b4-workspace-")
        try {
            val resolved = dir.toAbsolutePath().normalize()
            runBlocking {
                `when`(
                    runner.submitPlainCommand(
                        "s1", "summarize the corpus", null, null, null, null, null, true, null, null,
                        emptyList(), null, null, resolved,
                    )
                ).thenReturn("t-workspace")

                val taskId = call(
                    "run",
                    mapOf(
                        "command" to "summarize the corpus",
                        "sessionId" to "s1",
                        "workspace" to dir.toString(),
                    )
                )

                assertEquals("t-workspace", taskId)
                Mockito.verify(runner).submitPlainCommand(
                    "s1", "summarize the corpus", null, null, null, null, null, true, null, null,
                    emptyList(), null, null, resolved,
                )
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    @DisplayName("run rejects --workspace combined with --resume instead of ignoring one of them")
    fun runRejectsWorkspaceWithResume() {
        val dir = Files.createTempDirectory("b4-workspace-")
        try {
            val ex = assertThrows<IllegalArgumentException> {
                call(
                    "run",
                    mapOf(
                        "command" to "",
                        "sessionId" to "s1",
                        "workspace" to dir.toString(),
                        "resumeTaskId" to "t-previous",
                    )
                )
            }

            assertTrue(ex.message!!.contains("--workspace cannot be combined with --resume"), ex.message)
            Mockito.verifyNoInteractions(runner)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    @DisplayName("run rejects a --workspace folder that does not exist instead of creating it")
    fun runRejectsMissingWorkspace() {
        val missing = Files.createTempDirectory("b4-workspace-").resolve("does-not-exist")
        try {
            val ex = assertThrows<IllegalArgumentException> {
                call("run", mapOf("command" to "task", "sessionId" to "s1", "workspace" to missing.toString()))
            }

            assertTrue(ex.message!!.contains("not an existing directory"), ex.message)
            Mockito.verifyNoInteractions(runner)
        } finally {
            missing.parent.toFile().deleteRecursively()
        }
    }

    @Test
    @DisplayName("every advertised command tool has documentation and a result contract")
    fun specsAreComplete() {
        val specs = executor.getToolSpecs()

        assertTrue(specs.keys.containsAll(listOf("run", "status", "result", "cancel", "events", "stats", "input")))
        specs.values.forEach { spec ->
            assertFalse(spec.description.isNullOrBlank(), "${spec.expression} has no description")
            assertFalse(spec.help.isNullOrBlank(), "${spec.expression} has no help")
        }
    }

    // ---- supervision surface (issue #652, P0-3/P0-E) -------------------------

    @Test
    @DisplayName("the submit envelope names the supervision tools, not only status/result/cancel")
    fun submitEnvelopeNamesTheSupervisionTools() {
        val policy = executor.getToolSpecs()["run"]!!.task!!

        // An MCP-only client learns what it can call from the answer it gets; without
        // these two names it cannot even discover that the step log exists.
        assertEquals("command_events", policy.eventsTool)
        assertEquals("command_stats", policy.statsTool)
        val envelope = ToolResultValidator.taskEnvelope("t-9", policy)
        assertTrue(envelope.toString().contains("\"eventsTool\":\"command_events\""), envelope.toString())
        assertTrue(envelope.toString().contains("\"statsTool\":\"command_stats\""), envelope.toString())
    }

    @Test
    @DisplayName("every command status envelope points at the supervision tools and the live gauges")
    fun statusEnvelopePointsAtTheSupervisionTools() {
        `when`(runner.getStatus("s1", "t1")).thenReturn(
            status(statusCode = ResourceStatus.SC_PROCESSING, processState = "in_progress").apply {
                toolExecutions = 175
                mutations = 0
                readOnlyRounds = 6
            }
        )

        val envelope = json("status", mapOf("id" to "t1", "sessionId" to "s1"))

        assertEquals("command_events", envelope["eventsTool"])
        assertEquals("command_stats", envelope["statsTool"])
        assertEquals(0, envelope["mutations"], "0 files changed next to 175 tool calls is the signal")
        assertEquals(6, envelope["readOnlyRounds"])
    }

    @Test
    @DisplayName("command.events pages the step log with its cursor-honesty fields")
    fun eventsPagesTheStepLog() {
        `when`(runner.getStatus("s1", "t1")).thenReturn(
            status(statusCode = ResourceStatus.SC_PROCESSING, processState = "in_progress")
        )
        `when`(runner.eventsPage("t1", 4L, 200)).thenReturn(
            AgentTaskEventPage(
                events = listOf(
                    AgentTaskEvent(seq = 5, type = AgentTaskEvent.TYPE_GATE_EVALUATED, detail = mapOf("passed" to false)),
                ),
                nextSeq = 5,
                firstRetainedSeq = 5,
                lastSeq = 9,
                dropped = 4,
                resynced = true,
            )
        )

        val envelope = json("events", mapOf("id" to "t1", "after" to 4, "sessionId" to "s1"))

        assertEquals("t1", envelope["taskId"])
        assertEquals("running", envelope["status"])
        assertEquals(false, envelope["done"])
        assertEquals(5, envelope["nextSeq"])
        assertEquals(5, envelope["firstRetainedSeq"])
        assertEquals(4, envelope["dropped"])
        assertEquals(true, envelope["resynced"], "a follower must be told it lost steps")
        assertEquals("command_events", envelope["eventsTool"])
        @Suppress("UNCHECKED_CAST")
        val events = envelope["events"] as List<Map<String, Any?>>
        assertEquals(AgentTaskEvent.TYPE_GATE_EVALUATED, events.single()["type"])
    }

    @Test
    @DisplayName("command.events rejects a negative cursor and a nonsense limit")
    fun eventsValidatesItsCursor() {
        assertThrows<IllegalArgumentException> { call("events", mapOf("id" to "t1", "after" to -1, "sessionId" to "s1")) }
        assertThrows<IllegalArgumentException> { call("events", mapOf("id" to "t1", "limit" to "abc", "sessionId" to "s1")) }
        Mockito.verifyNoInteractions(runner)
    }

    @Test
    @DisplayName("command.events answers an unknown id with a not-found envelope, never an empty healthy task")
    fun eventsReportsAnUnknownId() {
        `when`(runner.getStatus("s1", "ghost")).thenReturn(null)
        `when`(runner.eventsPage("ghost", 0L, 200)).thenReturn(null)

        val envelope = json("events", mapOf("id" to "ghost", "sessionId" to "s1"))

        assertEquals("failed", envelope["status"])
        assertEquals(ResourceStatus.SC_NOT_FOUND, envelope["statusCode"])
        assertEquals(true, envelope["done"])
        // The payload is serialized with the shared mapper, which omits empty
        // collections: an absent `events` is the same answer as an empty one.
        val events = envelope["events"] as List<*>?
        assertTrue(events == null || events.isEmpty(), "an unknown id has no steps: $events")
    }

    @Test
    @DisplayName("command.stats answers the counters, including the progress gauges")
    fun statsAnswersTheCounters() {
        `when`(runner.getStatus("s1", "t1")).thenReturn(
            status(statusCode = ResourceStatus.SC_PROCESSING, processState = "in_progress")
        )
        `when`(runner.stats("t1")).thenReturn(
            AgentTaskRunStats(rounds = 9, toolCalls = 175, events = 400, mutations = 0, readOnlyRounds = 6)
        )

        val envelope = json("stats", mapOf("id" to "t1", "sessionId" to "s1"))

        assertEquals(false, envelope["isDone"])
        assertEquals("in_progress", envelope["processState"])
        @Suppress("UNCHECKED_CAST")
        val stats = envelope["stats"] as Map<String, Any?>
        assertEquals(175, stats["toolCalls"])
        assertEquals(0, stats["mutations"])
        assertEquals(6, stats["readOnlyRounds"])
        assertEquals("command_stats", envelope["statsTool"])
        assertEquals("command_events", envelope["eventsTool"])
    }

    @Test
    @DisplayName("command.stats says an expired log is unknown instead of reporting zeros")
    fun statsReportsAMissingLog() {
        `when`(runner.getStatus("s1", "t1")).thenReturn(null)
        `when`(runner.stats("t1")).thenReturn(null)

        val envelope = json("stats", mapOf("id" to "t1", "sessionId" to "s1"))

        assertEquals("failed", envelope["status"])
        assertFalse(envelope.containsKey("stats"), "no counters must not look like 0 of everything")
        assertTrue(envelope["message"].toString().contains("no run counters"), envelope["message"].toString())
    }

    @Test
    @DisplayName("command.input steers a live task, returns its correlation id, and reports a finished one inline")
    fun inputSteersALiveTask() {
        `when`(runner.sendInput("t1", "focus on the failing test", "steer")).thenReturn("input-7")
        `when`(runner.sendInput("t2", "too late", "steer")).thenReturn(null)
        `when`(runner.getStatus("s1", "t1")).thenReturn(
            status(statusCode = ResourceStatus.SC_PROCESSING, processState = "in_progress")
        )
        `when`(runner.sendInput("t3", "then summarize", "followUp")).thenReturn("input-8")
        `when`(runner.getStatus("s1", "t3")).thenReturn(
            status(statusCode = ResourceStatus.SC_PROCESSING, processState = "in_progress")
        )

        val accepted = json("input", mapOf("id" to "t1", "text" to "focus on the failing test", "sessionId" to "s1"))
        assertEquals(true, accepted["accepted"])
        assertTrue(accepted["message"].toString().contains("next model round"), accepted["message"].toString())
        // "queued" is verifiable: the delivered step repeats this id (#652, P1-5).
        assertEquals("input-7", accepted["inputId"])

        // "The agent finished while you typed" is a normal race, reported in the payload.
        val rejected = json("input", mapOf("id" to "t2", "text" to "too late", "sessionId" to "s1"))
        assertEquals(false, rejected["accepted"])
        assertFalse(rejected.containsKey("inputId"), "nothing queued, nothing to correlate")
        assertTrue(rejected["message"].toString().contains("not running"), rejected["message"].toString())

        // deliverAs is normalized, so the CLI's `follow-up` spelling reaches the queue.
        runBlocking {
            executor.callFunctionOn(
                "command", "input",
                mapOf("id" to "t3", "text" to "then summarize", "deliverAs" to "follow-up", "sessionId" to "s1"),
                runner,
            )
        }
        Mockito.verify(runner).sendInput("t3", "then summarize", "followUp")
    }

    @Test
    @DisplayName("command.input rejects a blank message and an unknown delivery mode")
    fun inputValidatesItsArguments() {
        assertThrows<IllegalArgumentException> {
            call("input", mapOf("id" to "t1", "text" to "   ", "sessionId" to "s1"))
        }
        val ex = assertThrows<IllegalArgumentException> {
            call("input", mapOf("id" to "t1", "text" to "hi", "deliverAs" to "interrupt", "sessionId" to "s1"))
        }
        assertTrue(ex.message!!.contains("deliverAs"), ex.message)
        Mockito.verifyNoInteractions(runner)
    }
}
