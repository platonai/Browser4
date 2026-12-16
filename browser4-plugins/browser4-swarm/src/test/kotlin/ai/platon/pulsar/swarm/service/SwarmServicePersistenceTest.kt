package ai.platon.pulsar.swarm.service

import ai.platon.pulsar.agentic.GenericAgenticSession
import ai.platon.pulsar.agentic.tools.advanced.common.JsonlPersistence
import ai.platon.pulsar.agentic.tools.advanced.crawl.QueryRequest
import ai.platon.pulsar.agentic.tools.advanced.crawl.ScrapeResponse
import ai.platon.pulsar.agentic.tools.advanced.crawl.ScrapeRequest
import ai.platon.pulsar.agentic.tools.advanced.crawl.ScrapeStatusRequest
import ai.platon.pulsar.agentic.tools.advanced.crawl.SwarmSessionProvider
import ai.platon.pulsar.agentic.tools.advanced.crawl.common.AbstractScrapeHyperlink
import ai.platon.pulsar.common.ResourceStatus
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/**
 * Persistence tests for [SwarmService], moved from browser4-rest together
 * with the implementation. Session access is never exercised — the provider
 * throws if the code under test accidentally touches it.
 */
class SwarmServicePersistenceTest {

    private val objectMapper = pulsarObjectMapper()

    // -----------------------------------------------------------------
    // Persistence: write and restore
    // -----------------------------------------------------------------

    @Test
    fun restoreFromDiskLoadsTasksFromJsonlFile(@TempDir tempDir: Path) {
        val jsonlPath = tempDir.resolve("swarm-tasks.jsonl")
        val task1 = ScrapeResponse(id = "t1", statusCode = 201, pageStatusCode = 200)
            .apply { lastModifiedTime = null; startedTime = null; finishTime = null }
        val task2 = ScrapeResponse(id = "t2", statusCode = 200, pageStatusCode = 200)
            .apply { lastModifiedTime = null; startedTime = null; finishTime = null; isDone = true }
        Files.createDirectories(tempDir)
        Files.writeString(
            jsonlPath,
            objectMapper.writeValueAsString(task1) + "\n" +
            objectMapper.writeValueAsString(task2) + "\n"
        )

        val service = newService()
        invokeRestore(service, tempDir)

        assertEquals(2, service.responseCache.estimatedSize(), "should have 2 restored entries")
        val restored2 = service.responseCache.getIfPresent("t2")
        assertNotNull(restored2)
        assertEquals("t2", restored2!!.id)
        assertEquals(200, restored2.statusCode)
        assertTrue(restored2.isDone)
    }

    @Test
    fun `restoreFromDisk marks non-terminal tasks as failed`(@TempDir tempDir: Path) {
        val jsonlPath = tempDir.resolve("swarm-tasks.jsonl")
        val queuedTask = ScrapeResponse(id = "queued-1", statusCode = 201, pageStatusCode = 200)
            .apply { lastModifiedTime = null; startedTime = null; finishTime = null }
        Files.createDirectories(tempDir)
        Files.writeString(jsonlPath, objectMapper.writeValueAsString(queuedTask) + "\n")

        val service = newService()
        invokeRestore(service, tempDir)

        val restored = service.responseCache.getIfPresent("queued-1")
        assertNotNull(restored, "The task should be restored")
        // A queued task can never resume after a restart (its worker state is
        // gone) — it must not be revived as "queued" forever.
        assertTrue(restored!!.isDone, "Non-terminal restored tasks must become terminal")
        assertEquals(ResourceStatus.SC_GONE, restored.statusCode)
        assertNotNull(restored.message)
        assertTrue(restored.message!!.contains("restart"), "Message: ${restored.message}")
    }

    @Test
    fun restoreFromDiskHandlesMissingFileGracefully(@TempDir tempDir: Path) {
        val service = newService()
        assertDoesNotThrow { invokeRestore(service, tempDir) }
        assertEquals(0, service.responseCache.estimatedSize())
    }

    @Test
    fun restoreFromDiskSkipsCorruptLines(@TempDir tempDir: Path) {
        val jsonlPath = tempDir.resolve("swarm-tasks.jsonl")
        val task = ScrapeResponse(id = "good", statusCode = 200, pageStatusCode = 200)
            .apply { lastModifiedTime = null; startedTime = null; finishTime = null; isDone = true }
        Files.createDirectories(tempDir)
        Files.writeString(
            jsonlPath,
            "{this is not json}\n" +
            "\n" +  // blank line
            objectMapper.writeValueAsString(task) + "\n"
        )

        val service = newService()
        invokeRestore(service, tempDir)

        assertEquals(1, service.responseCache.estimatedSize())
        assertNotNull(service.responseCache.getIfPresent("good"))
    }

    @Test
    fun restoreFromDiskEmptyFileReturnsZeroTasks(@TempDir tempDir: Path) {
        val jsonlPath = tempDir.resolve("swarm-tasks.jsonl")
        Files.createDirectories(tempDir)
        Files.writeString(jsonlPath, "")

        val service = newService()
        invokeRestore(service, tempDir)

        assertEquals(0, service.responseCache.estimatedSize())
    }

    // -----------------------------------------------------------------
    // Status counts are derived from the restored cache
    // -----------------------------------------------------------------

    @Test
    fun restoreFromDiskRebuildsStatusCounts(@TempDir tempDir: Path) {
        val jsonlPath = tempDir.resolve("swarm-tasks.jsonl")
        val task1 = ScrapeResponse(id = "i1", statusCode = 201, pageStatusCode = 200)
            .apply { lastModifiedTime = null; startedTime = null; finishTime = null }
        val task2 = ScrapeResponse(id = "i2", statusCode = 200, pageStatusCode = 200)
            .apply { lastModifiedTime = null; startedTime = null; finishTime = null; isDone = true }
        val task3 = ScrapeResponse(id = "i3", statusCode = 200, pageStatusCode = 200)
            .apply { lastModifiedTime = null; startedTime = null; finishTime = null; isDone = true }
        Files.createDirectories(tempDir)
        Files.writeString(
            jsonlPath,
            objectMapper.writeValueAsString(task1) + "\n" +
            objectMapper.writeValueAsString(task2) + "\n" +
            objectMapper.writeValueAsString(task3) + "\n"
        )

        val service = newService()
        invokeRestore(service, tempDir)

        // The queued task (201) becomes failed (GONE) during restore.
        assertEquals(1, service.count(ResourceStatus.SC_GONE), "should have 1 task with status GONE")
        assertEquals(2, service.count(200), "should have 2 tasks with status 200")
    }

    // -----------------------------------------------------------------
    // Pending task abort (swarm close cleanup)
    // -----------------------------------------------------------------

    @Test
    fun `abortPendingTasks aborts only non-terminal tasks`(@TempDir tempDir: Path) {
        val service = newService()

        val queued = ScrapeResponse(id = "p1", statusCode = 201, pageStatusCode = 200)
        service.responseCache.put("p1", queued)
        val processing = ScrapeResponse(id = "p2", statusCode = 202, pageStatusCode = 200)
        service.responseCache.put("p2", processing)
        val done = ScrapeResponse(id = "p3", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true }
        service.responseCache.put("p3", done)

        val aborted = service.abortPendingTasks("Swarm session was closed; task dropped")

        assertEquals(2, aborted, "Only the two non-terminal tasks should be aborted")
        assertTrue(queued.isDone)
        assertEquals(ResourceStatus.SC_GONE, queued.statusCode)
        assertNotNull(queued.message)
        assertTrue(processing.isDone)
        assertEquals(ResourceStatus.SC_GONE, processing.statusCode)
        assertTrue(done.isDone)
        assertEquals(200, done.statusCode, "Terminal tasks must not be touched")
        // count() must reflect the transition: the removed status index was only
        // written at creation, so the abort used to leave count(GONE) at 0.
        assertEquals(2, service.count(ResourceStatus.SC_GONE))
        assertEquals(1, service.count(200))
    }

    @Test
    fun `abortPendingTasks leaves a task whose result was already delivered`(@TempDir tempDir: Path) {
        val service = newService()

        val queued = ScrapeResponse(id = "q1", statusCode = 201, pageStatusCode = 200)
        service.responseCache.put("q1", queued)
        // The X-SQL stage publishes the rows and a 200 before the terminal
        // transition lands: the user has already seen this task complete, so
        // closing the session must not rewrite it into a failure.
        val delivered = ScrapeResponse(id = "d1", statusCode = 200, pageStatusCode = 200)
        delivered.resultSet = listOf(mapOf("title" to "4K OLED TV 55", "price" to "$899.99"))
        service.responseCache.put("d1", delivered)

        val aborted = service.abortPendingTasks("Swarm session was closed; task dropped")

        assertEquals(1, aborted, "Only the task without a published result is pending")
        assertTrue(queued.isDone)
        assertEquals(ResourceStatus.SC_GONE, queued.statusCode)
        assertFalse(delivered.isDone, "A delivered task keeps its own terminal transition")
        assertEquals(200, delivered.statusCode, "The delivered status must not be overwritten")
        assertNull(delivered.message, "The abort reason must not be attached to a delivered task")
        assertEquals(1, delivered.resultSet?.size, "The delivered rows must survive the close")
    }

    @Test
    fun `abortPendingTasks aborts a refused task with an empty result set`(@TempDir tempDir: Path) {
        val service = newService()

        // `refuse()` publishes an empty result set together with 417; that is
        // not a delivered result and must not keep the task pending forever.
        val refused = ScrapeResponse(
            id = "r1",
            statusCode = ResourceStatus.SC_EXPECTATION_FAILED,
            pageStatusCode = 200,
        )
        refused.resultSet = emptyList()
        service.responseCache.put("r1", refused)

        val aborted = service.abortPendingTasks("Swarm session was closed; task dropped")

        assertEquals(1, aborted, "A refused task must be aborted")
        assertTrue(refused.isDone)
        assertEquals(ResourceStatus.SC_GONE, refused.statusCode)
        assertTrue(refused.message?.contains("closed") == true, "Message: ${refused.message}")
    }

    // -----------------------------------------------------------------
    // Session replacement aborts pending tasks (issue #577)
    // -----------------------------------------------------------------

    @Test
    fun `session replacement aborts pending tasks of the old session`(@TempDir tempDir: Path) {
        val session1 = Mockito.mock(GenericAgenticSession::class.java)
        val session2 = Mockito.mock(GenericAgenticSession::class.java)
        Mockito.`when`(session1.id).thenReturn(1L)
        Mockito.`when`(session2.id).thenReturn(2L)
        val sessions = listOf(session1, session2)
        var calls = 0
        val service = SwarmService(
            SwarmSessionProvider {
                sessions[calls++]
            }
        )
        redirectPersistenceFile(service, tempDir)

        assertSame(session1, service.session, "First access resolves the current swarm session")

        // A task submitted under session 1 ...
        val queued = ScrapeResponse(id = "r1", statusCode = 201, pageStatusCode = 200)
        service.responseCache.put("r1", queued)

        // ... is aborted when the session is replaced (closed and recreated).
        assertSame(session2, service.session, "Second access resolves the replacement session")
        assertTrue(queued.isDone, "Pending tasks of the old session must become terminal")
        assertEquals(ResourceStatus.SC_GONE, queued.statusCode)
        assertNotNull(queued.message)
    }

    // -----------------------------------------------------------------
    // Stale task transition (worker hung / never picked up)
    // -----------------------------------------------------------------

    @Test
    fun `transitionStaleTasks times out tasks with no progress`(@TempDir tempDir: Path) {
        val service = newService()
        redirectPersistenceFile(service, tempDir)
        service.staleTaskTimeoutSeconds = 120
        service.queueStallTimeoutSeconds = 600
        val now = Instant.now()

        // Never picked up by a worker (createdTime only) while a sibling task is
        // still completing — the batch is draining, so this task must survive.
        val neverPicked = ScrapeResponse(id = "s1", statusCode = 201, pageStatusCode = 200)
            .apply { createdTime = now.minusSeconds(1800); lastModifiedTime = null; startedTime = null }
        // Picked up by a worker but hung mid-fetch (startedTime set, no updates).
        val hungWorker = ScrapeResponse(id = "s2", statusCode = 201, pageStatusCode = 200)
            .apply { createdTime = now.minusSeconds(1800); lastModifiedTime = now.minusSeconds(200); startedTime = now.minusSeconds(200) }
        // Actively progressing (recent updates) — must NOT be transitioned.
        val active = ScrapeResponse(id = "s3", statusCode = 201, pageStatusCode = 200)
            .apply { createdTime = now.minusSeconds(300); lastModifiedTime = now; startedTime = now.minusSeconds(200) }
        // Terminal tasks are not touched.
        val done = ScrapeResponse(id = "s4", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true; lastModifiedTime = null; createdTime = now.minusSeconds(400) }

        service.responseCache.put("s1", neverPicked)
        service.responseCache.put("s2", hungWorker)
        service.responseCache.put("s3", active)
        service.responseCache.put("s4", done)

        invokeTransitionStaleTasks(service)

        assertTrue(hungWorker.isDone, "Hung-worker tasks must be transitioned")
        assertEquals(ResourceStatus.SC_REQUEST_TIMEOUT, hungWorker.statusCode)
        assertFalse(neverPicked.isDone, "Queued tasks must survive while siblings still progress")
        assertEquals(201, neverPicked.statusCode)
        assertFalse(active.isDone, "Progressing tasks must not be transitioned")
        assertEquals(201, active.statusCode)
        assertTrue(done.isDone)
        assertEquals(200, done.statusCode, "Terminal tasks must not be touched")
    }

    @Test
    fun `transitionStaleTasks keeps a large queued batch alive while the pool drains it`(@TempDir tempDir: Path) {
        // Regression: a one-shot 100-URL submit used to have 98 of its queued
        // tasks killed at the 120s mark while the pipeline was still fetching
        // earlier pages of the very same batch.
        val service = newService()
        redirectPersistenceFile(service, tempDir)
        service.staleTaskTimeoutSeconds = 120
        service.queueStallTimeoutSeconds = 600
        val now = Instant.now()

        val queued = (0 until 98).map { i ->
            ScrapeResponse(id = "q$i", statusCode = 201, pageStatusCode = 200)
                .apply { createdTime = now.minusSeconds(1200); lastModifiedTime = null; startedTime = null }
        }
        queued.forEach { service.responseCache.put(it.id!!, it) }
        // One task completed a moment ago: the pipeline is demonstrably alive.
        val justFinished = ScrapeResponse(id = "done1", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true; createdTime = now.minusSeconds(1200); lastModifiedTime = now }
        service.responseCache.put("done1", justFinished)

        invokeTransitionStaleTasks(service)

        assertTrue(queued.none { it.isDone }, "No queued task may be failed while the pool is progressing")
        assertTrue(queued.all { it.statusCode == 201 })
    }

    @Test
    fun `transitionStaleTasks reaps queued tasks once the whole pipeline stalls`(@TempDir tempDir: Path) {
        val service = newService()
        redirectPersistenceFile(service, tempDir)
        service.staleTaskTimeoutSeconds = 120
        service.queueStallTimeoutSeconds = 600
        val now = Instant.now()

        // Nothing has moved in this swarm for 20 minutes: the pool cannot
        // consume the queue, so the task can never run.
        val queued = ScrapeResponse(id = "stuck1", statusCode = 201, pageStatusCode = 200)
            .apply { createdTime = now.minusSeconds(1200); lastModifiedTime = null; startedTime = null }
        service.responseCache.put("stuck1", queued)

        invokeTransitionStaleTasks(service)

        assertTrue(queued.isDone, "A queued task belonging to a stalled swarm must be reaped")
        assertEquals(ResourceStatus.SC_REQUEST_TIMEOUT, queued.statusCode)
        assertTrue(
            queued.message?.contains("never picked up") == true,
            "The failure message must explain that the task was never picked up: ${queued.message}"
        )
    }

    // -----------------------------------------------------------------
    // Batch aggregate status
    // -----------------------------------------------------------------

    @Test
    fun `batchStatus aggregates tasks by batch id`(@TempDir tempDir: Path) {
        val service = newService()
        val now = Instant.now()
        val start = now.minusSeconds(120)

        val ok = ScrapeResponse(id = "b1-ok", statusCode = 200, pageStatusCode = 200)
            .apply {
                batchId = "batch-A"; isDone = true; createdTime = start
                startedTime = start; finishTime = start.plusSeconds(30)
            }
        val slow = ScrapeResponse(id = "b1-slow", statusCode = 200, pageStatusCode = 200)
            .apply {
                batchId = "batch-A"; isDone = true; createdTime = start
                startedTime = start.plusSeconds(10); finishTime = now
            }
        val failed = ScrapeResponse(id = "b1-fail", statusCode = 408, pageStatusCode = 408)
            .apply {
                batchId = "batch-A"; isDone = true; createdTime = start
                startedTime = start.plusSeconds(5); finishTime = start.plusSeconds(15)
                message = "Task timed out"
            }
        val queued = ScrapeResponse(id = "b1-queued", statusCode = 201, pageStatusCode = 200)
            .apply { batchId = "batch-A"; createdTime = now }
        // A task of another batch must never leak into this one's aggregate.
        val other = ScrapeResponse(id = "b2-ok", statusCode = 200, pageStatusCode = 200)
            .apply { batchId = "batch-B"; isDone = true }

        listOf(ok, slow, failed, queued, other).forEach { service.responseCache.put(it.id!!, it) }

        @Suppress("UNCHECKED_CAST")
        val tasks = service.batchStatus("batch-A")["tasks"] as List<Map<String, Any?>>

        val status = service.batchStatus("batch-A")
        assertEquals("batch-A", status["batchId"])
        assertEquals(4, status["total"])
        assertEquals(2, status["completed"], "only status 200 counts as completed")
        assertEquals(1, status["failed"])
        assertEquals(1, status["pending"], "a task without isDone is still pending")
        assertEquals(4, tasks.size)

        // The batch window is only final once every task settled.
        assertEquals(null, status["finishedAt"])
        assertEquals(null, status["durationMillis"])

        val okRow = tasks.first { it["id"] == "b1-ok" }
        assertEquals(30_000L, okRow["durationMillis"], "duration is started -> finished")
        val failedRow = tasks.first { it["id"] == "b1-fail" }
        assertEquals(10_000L, failedRow["durationMillis"])
        val queuedRow = tasks.first { it["id"] == "b1-queued" }
        assertEquals(null, queuedRow["durationMillis"], "a running task has no duration yet")
    }

    @Test
    fun `batchStatus reports the finished window once the batch settles`(@TempDir tempDir: Path) {
        val service = newService()
        val start = Instant.now().minusSeconds(60)

        val a = ScrapeResponse(id = "c1", statusCode = 200, pageStatusCode = 200)
            .apply {
                batchId = "batch-C"; isDone = true; createdTime = start
                startedTime = start; finishTime = start.plusSeconds(20)
            }
        val b = ScrapeResponse(id = "c2", statusCode = 200, pageStatusCode = 200)
            .apply {
                batchId = "batch-C"; isDone = true; createdTime = start.plusSeconds(40)
                startedTime = start.plusSeconds(40); finishTime = start.plusSeconds(55)
            }
        listOf(a, b).forEach { service.responseCache.put(it.id!!, it) }

        val status = service.batchStatus("batch-C")

        assertEquals(2, status["total"])
        assertEquals(0, status["pending"])
        assertNotNull(status["finishedAt"])
        // Window: earliest start (t0) -> latest finish (t0 + 55s)
        assertEquals(55_000L, status["durationMillis"])
    }

    @Test
    fun `batchStatus of an unknown batch is empty`(@TempDir tempDir: Path) {
        val service = newService()
        service.responseCache.put(
            "x1",
            ScrapeResponse(id = "x1", statusCode = 200, pageStatusCode = 200).apply { isDone = true }
        )

        val status = service.batchStatus("nope")

        assertEquals(0, status["total"])
        assertEquals(0, status["completed"])
        assertEquals(0, status["failed"])
        assertEquals(0, status["pending"])
    }

    // -----------------------------------------------------------------
    // Batch id persists with the task
    // -----------------------------------------------------------------

    @Test
    fun `batchId survives a serialization round trip`(@TempDir tempDir: Path) {
        // durationMillis is a derived property; make sure writing a response
        // through the object mapper and restoring it does not break.
        val jsonlPath = tempDir.resolve("swarm-tasks.jsonl")
        val task = ScrapeResponse(id = "r1", statusCode = 200, pageStatusCode = 200)
            .apply {
                batchId = "batch-R"
                isDone = true
                createdTime = Instant.now().minusSeconds(30)
                startedTime = Instant.now().minusSeconds(30)
                finishTime = Instant.now()
            }
        Files.createDirectories(tempDir)
        Files.writeString(jsonlPath, objectMapper.writeValueAsString(task) + "\n")

        val service = newService()
        invokeRestore(service, tempDir)

        val restored = service.responseCache.getIfPresent("r1")
        assertNotNull(restored)
        assertEquals("batch-R", restored!!.batchId)
        assertTrue(restored.durationMillis != null && restored.durationMillis!! >= 29_000)
    }

    // -----------------------------------------------------------------
    // Wire format of the task status payload
    // -----------------------------------------------------------------

    @Test
    fun `task status serializes isDone under its documented name`(@TempDir tempDir: Path) {
        // Every client (CLI, MCP tools, tests) reads `isDone`, and the docs name
        // it that way; the Java Bean convention would strip the `is` and emit
        // `done`, which silently turns the flag into a no-op for those clients.
        val response = ScrapeResponse(id = "w1", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true }

        val json = objectMapper.writeValueAsString(response)

        assertTrue(json.contains("\"isDone\""), "expected an isDone field, got: $json")
        val restored = objectMapper.readValue(json, ScrapeResponse::class.java)
        assertTrue(restored.isDone, "isDone must survive a round trip: $json")
    }

    @Test
    fun `task status emits isDone false explicitly`(@TempDir tempDir: Path) {
        val response = ScrapeResponse(id = "w2", statusCode = 201, pageStatusCode = 201)

        val json = objectMapper.writeValueAsString(response)

        assertTrue(
            json.contains("\"isDone\":false"),
            "a queued task must still carry isDone=false (JsonInclude.ALWAYS): $json"
        )
    }

    // -----------------------------------------------------------------
    // Submission failures must not leave a queued task
    // -----------------------------------------------------------------

    @Test
    fun `submit marks the task failed when the session rejects it`(@TempDir tempDir: Path) {
        // A Mockito matcher would have to pass `null` for the non-null `UrlAware` parameter,
        // which Kotlin rejects before Mockito sees the call; a default answer throws for the
        // real hyperlink instead, and keeps the session id readable.
        val session = Mockito.mock(
            GenericAgenticSession::class.java,
            Mockito.withSettings().defaultAnswer(Answer<Any?> { invocation: InvocationOnMock ->
                when (invocation.method.name) {
                    "getId", "id" -> 1L
                    "submit" -> throw IllegalStateException("session is closed")
                    else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
                }
            })
        )

        val service = SwarmService(SwarmSessionProvider { session })
        redirectPersistenceFile(service, tempDir)

        val error = assertThrows(IllegalStateException::class.java) {
            service.submit(ScrapeRequest("select 1"))
        }
        assertEquals("session is closed", error.message)

        val task = service.responseCache.asMap().values.single()
        assertTrue(task.isDone, "a task that never reached the session must not stay queued")
        assertEquals(ResourceStatus.SC_INTERNAL_SERVER_ERROR, task.statusCode)
        assertNotNull(task.finishTime)
        assertTrue(
            task.message?.contains("session is closed") == true,
            "the real cause must reach the caller: ${task.message}"
        )

        // The failure is persisted too, so a restart does not resurrect it as queued.
        val persisted = Files.readAllLines(tempDir.resolve("swarm-tasks.jsonl"))
        assertTrue(
            persisted.any { it.contains("\"id\":\"${task.id}\"") },
            "the terminal record must be on disk: $persisted"
        )
    }

    @Test
    @DisplayName("restoreFromDisk skips terminal tasks whose TTL expired")
    fun restoreFromDiskSkipsExpiredTerminalTasks(@TempDir tempDir: Path) {
        val jsonlPath = tempDir.resolve("swarm-tasks.jsonl")
        val expired = ScrapeResponse(id = "expired", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true; createdTime = Instant.now().minusSeconds(7200) }
        val fresh = ScrapeResponse(id = "fresh", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true; createdTime = Instant.now() }
        Files.createDirectories(tempDir)
        Files.writeString(
            jsonlPath,
            objectMapper.writeValueAsString(expired) + "\n" +
            objectMapper.writeValueAsString(fresh) + "\n"
        )

        val service = newService()
        service.taskTtlMinutes = 1
        invokeRestore(service, tempDir)

        assertNull(service.responseCache.getIfPresent("expired"), "an expired entry must stay evicted")
        assertNotNull(service.responseCache.getIfPresent("fresh"))
        assertEquals(1L, service.responseCache.estimatedSize())
    }

    // -----------------------------------------------------------------
    // Task store read path: getStatus / count / cacheStats
    // -----------------------------------------------------------------

    @Test
    @DisplayName("getStatus returns the cached task instead of a copy")
    fun getStatusReturnsTheCachedTask() {
        val service = newService()
        val task = ScrapeResponse(id = "g1", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true }
        service.responseCache.put("g1", task)

        val status = service.getStatus(ScrapeStatusRequest("g1"))

        assertSame(task, status, "polling must observe the worker's own state, not a snapshot")
    }

    @Test
    @DisplayName("getStatus does not cache a not-found placeholder")
    fun getStatusDoesNotCacheNotFound() {
        val service = newService()

        val status = service.getStatus(ScrapeStatusRequest("missing"))

        assertEquals(ResourceStatus.SC_NOT_FOUND, status.statusCode)
        assertEquals("missing", status.id)
        assertNull(status.createdTime, "a placeholder must not look like a freshly created task")
        assertTrue(status.message?.contains("not found") == true, "message: ${status.message}")
        assertNull(service.responseCache.getIfPresent("missing"), "unknown ids must not grow the task store")
        assertEquals(0, service.count(0))
    }

    @Test
    @DisplayName("count without a status filter returns the whole task store")
    fun countWithoutFilterReturnsTotal() {
        val service = newService()
        listOf("n1", "n2", "n3").forEach {
            service.responseCache.put(it, ScrapeResponse(id = it, statusCode = 201, pageStatusCode = 200))
        }

        assertEquals(3, service.count(0), "status 0 means 'no filter'")
        assertEquals(0, service.count(200))
    }

    @Test
    @DisplayName("cacheStats reports the lifecycle split and the cache hit statistics")
    fun cacheStatsReportsLifecycleSplit() {
        val service = newService()
        val done = ScrapeResponse(id = "s-done", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true }
        val running = ScrapeResponse(id = "s-run", statusCode = 201, pageStatusCode = 200)
        service.responseCache.put("s-done", done)
        service.responseCache.put("s-run", running)

        service.getStatus(ScrapeStatusRequest("s-done"))
        service.getStatus(ScrapeStatusRequest("s-absent"))

        val stats = service.cacheStats()

        assertEquals(2L, stats["total"])
        assertEquals(1, stats["done"])
        assertEquals(1, stats["running"])
        assertEquals(1L, stats["hitCount"])
        assertEquals(1L, stats["missCount"])
        assertTrue(stats["hitRate"] is String, "hitRate is pre-formatted for the status panel: ${stats["hitRate"]}")
        assertEquals(stats["total"], stats["estimatedSize"])
    }

    @Test
    @DisplayName("evicting a task notifies the cache removal listener")
    fun evictedTaskNotifiesTheRemovalListener() {
        val service = newService()
        // Shrink the cache instead of filling its 100k default: the next
        // maintenance must evict with a SIZE cause (cause.wasEvicted() == true),
        // which is the branch the removal listener logs from.
        service.responseCache.policy().eviction().ifPresent { it.setMaximum(1) }

        val first = ScrapeResponse(id = "v1", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true }
        val second = ScrapeResponse(id = "v2", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true }
        service.responseCache.put("v1", first)
        service.responseCache.put("v2", second)
        service.responseCache.cleanUp()

        assertEquals(1L, service.responseCache.estimatedSize(), "the cache must enforce the new maximum")
        assertTrue(
            (service.cacheStats()["evictionCount"] as Long) >= 1L,
            "a size eviction must have run: ${service.cacheStats()}"
        )
    }

    // -----------------------------------------------------------------
    // TTL compaction of the persistence file
    // -----------------------------------------------------------------

    @Test
    @DisplayName("compactPersistence drops expired terminal tasks and rewrites the file")
    fun compactPersistenceDropsExpiredTerminalTasks(@TempDir tempDir: Path) {
        val service = newService()
        redirectPersistenceFile(service, tempDir)
        service.taskTtlMinutes = 1
        val now = Instant.now()

        val expired = ScrapeResponse(id = "old", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true; createdTime = now.minusSeconds(3600) }
        val fresh = ScrapeResponse(id = "fresh", statusCode = 200, pageStatusCode = 200)
            .apply { isDone = true; createdTime = now }
        val running = ScrapeResponse(id = "running", statusCode = 201, pageStatusCode = 200)
            .apply { createdTime = now.minusSeconds(3600) }
        listOf(expired, fresh, running).forEach { service.responseCache.put(it.id!!, it) }

        invokeCompactPersistence(service)

        assertNull(service.responseCache.getIfPresent("old"))
        assertNotNull(service.responseCache.getIfPresent("fresh"), "terminal tasks inside the TTL must survive")
        assertNotNull(service.responseCache.getIfPresent("running"), "non-terminal tasks are never compacted")

        // The file is rewritten from the surviving cache, so a restart must not
        // revive the dropped task.
        val restored = newService()
        invokeRestore(restored, tempDir)
        assertNull(restored.responseCache.getIfPresent("old"))
        assertEquals(2L, restored.responseCache.estimatedSize())
        assertEquals(1, service.taskTtlMinutes)
    }

    // -----------------------------------------------------------------
    // QueryRequest submission keeps options structured
    // -----------------------------------------------------------------

    @Test
    @DisplayName("submit binds a QueryRequest url and keeps its options out of the sql")
    fun submitQueryRequestKeepsOptionsOutOfSql(@TempDir tempDir: Path) {
        val submitted = java.util.concurrent.atomic.AtomicReference<AbstractScrapeHyperlink>()
        val session = Mockito.mock(
            GenericAgenticSession::class.java,
            Mockito.withSettings().defaultAnswer(Answer<Any?> { invocation: InvocationOnMock ->
                when (invocation.method.name) {
                    "getId", "id" -> 1L
                    "submit" -> {
                        submitted.set(invocation.arguments[0] as AbstractScrapeHyperlink)
                        invocation.mock
                    }
                    else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
                }
            })
        )
        val service = SwarmService(SwarmSessionProvider { session })
        redirectPersistenceFile(service, tempDir)

        val query = QueryRequest(
            url = "https://example.com/product/42",
            args = "-cbc '#show-reviews' -requireNotBlank '#title'",
            query = "select dom_first_text(dom, 'h1') as t from load_and_select(@url, ':root')",
            batchId = "batch-q",
        )

        val id = service.submit(query)

        val link = submitted.get()
        assertNotNull(link, "the hyperlink must reach the session")
        assertEquals("batch-q", link!!.response.batchId)
        assertEquals(id, link.uuid)
        assertFalse(
            link.request.sql.contains("#show-reviews"),
            "options must not be interpolated into the sql url: ${link.request.sql}"
        )
        assertTrue(
            link.request.sql.contains("https://example.com/product/42"),
            "the url placeholder must be substituted: ${link.request.sql}"
        )
        assertEquals(query.args, link.request.args, "options must travel as structured args")
        assertSame(link.response, service.responseCache.getIfPresent(id), "the hyperlink's response is the cached task")
        assertEquals(1L, service.responseCache.estimatedSize())

        // The onLoaded callback re-indexes the task once its page has loaded.
        link.eventHandlers.crawlEventHandlers.onLoaded(link, null)
        assertSame(link.response, service.responseCache.getIfPresent(id), "a loaded page must keep the task indexed")
        assertEquals(1L, service.responseCache.estimatedSize())
    }

    // -----------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------

    /** A service whose session provider must never be called in these tests. */
    private fun newService(): SwarmService {
        return SwarmService(
            SwarmSessionProvider {
                throw UnsupportedOperationException("Session access is not expected in persistence tests")
            }
        )
    }

    /** Points the service at a temp directory then calls restoreFromDisk. */
    private fun invokeRestore(service: SwarmService, tempDir: Path) {
        redirectPersistenceFile(service, tempDir)

        // restoreFromDisk is @PostConstruct, call it via reflection
        val method = SwarmService::class.java.getDeclaredMethod("restoreFromDisk")
        method.isAccessible = true
        method.invoke(service)
    }

    /** Redirects the service's JsonlPersistence to a temp directory. */
    private fun redirectPersistenceFile(service: SwarmService, tempDir: Path) {
        // Redirect JsonlPersistence to temp dir
        val fileField = JsonlPersistence::class.java.getDeclaredField("file")
        fileField.isAccessible = true
        fileField.set(service.persistence, tempDir.resolve("swarm-tasks.jsonl"))
    }

    /** Invokes the private transitionStaleTasks via reflection. */
    private fun invokeTransitionStaleTasks(service: SwarmService) {
        val method = SwarmService::class.java.getDeclaredMethod("transitionStaleTasks")
        method.isAccessible = true
        method.invoke(service)
    }

    /** Invokes the private compactPersistence via reflection. */
    private fun invokeCompactPersistence(service: SwarmService) {
        val method = SwarmService::class.java.getDeclaredMethod("compactPersistence")
        method.isAccessible = true
        method.invoke(service)
    }
}
