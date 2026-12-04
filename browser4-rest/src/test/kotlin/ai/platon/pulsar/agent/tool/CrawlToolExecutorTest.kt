package ai.platon.pulsar.agent.tool

import ai.platon.pulsar.agentic.tools.TaskEnvelopes
import ai.platon.pulsar.agentic.tools.specs.ToolResultValidator
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import ai.platon.pulsar.rest.api.service.crawl.CrawlPageResult
import ai.platon.pulsar.rest.api.service.crawl.CrawlRequest
import ai.platon.pulsar.rest.api.service.crawl.CrawlResponse
import ai.platon.pulsar.rest.api.service.crawl.CrawlService
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor

/**
 * The crawl domain is the reference implementation of the async contract: JSON
 * status envelopes, a cancel tool, and an `outputSchema` that the produced text
 * actually satisfies.
 *
 * The REST controller and the MCP tool are two entry points into the same
 * [CrawlService]; the last three tests guard the parallel/timeout arguments so
 * that path cannot silently drop them again (the CLI used to echo the requested
 * values while the crawl ran with server defaults).
 */
@DisplayName("crawl async contract")
@Tag("Unit")
@Tag("Fast")
class CrawlToolExecutorTest {

    private lateinit var service: CrawlService
    private lateinit var executor: CrawlToolExecutor
    private val mapper = pulsarObjectMapper()

    @BeforeEach
    fun setUp() {
        service = Mockito.mock(CrawlService::class.java)
        executor = CrawlToolExecutor(service)
    }

    private fun call(method: String, args: Map<String, Any?>): String = runBlocking {
        executor.callFunctionOn("crawl", method, args, service) as String
    }

    private fun json(method: String, args: Map<String, Any?>): Map<*, *> =
        mapper.readValue(call(method, args), Map::class.java)

    @Test
    @DisplayName("status answers with the shared envelope as JSON")
    fun statusIsJsonEnvelope() {
        `when`(service.getResult("t1")).thenReturn(
            CrawlResponse(taskId = "t1", status = "RUNNING", pagesFound = 3, linksDiscovered = 7)
        )

        val envelope = json("status", mapOf("id" to "t1"))

        assertEquals("t1", envelope["taskId"])
        assertEquals("running", envelope["status"])
        assertEquals(3, envelope["processed"])
        assertEquals("crawl_status", envelope["statusTool"])
        assertEquals("crawl_cancel", envelope["cancelTool"])
        assertFalse(envelope.containsKey("pages"), "status must stay small; the payload belongs to result")
    }

    @Test
    @DisplayName("a finished crawl reports done, and result adds the pages")
    fun resultCarriesThePages() {
        `when`(service.getResult("t1")).thenReturn(
            CrawlResponse(
                taskId = "t1",
                status = "OK",
                pagesFound = 1,
                pages = listOf(CrawlPageResult(url = "https://example.com", title = "Example Domain")),
            )
        )

        val status = json("status", mapOf("id" to "t1"))
        val result = json("result", mapOf("id" to "t1"))

        assertEquals("done", status["status"])
        assertFalse(status.containsKey("pages"))
        val pages = result["pages"] as List<*>
        assertEquals(1, pages.size)
    }

    @Test
    @DisplayName("an unknown task id is reported, not thrown")
    fun unknownTaskIsReported() {
        `when`(service.getResult("nope")).thenReturn(CrawlResponse())

        val envelope = json("status", mapOf("id" to "nope"))

        assertEquals("nope", envelope["taskId"])
        assertEquals("failed", envelope["status"])
        assertTrue(envelope["error"].toString().contains("Unknown task id"))
    }

    @Test
    @DisplayName("cancel stops the task and reports the terminal status")
    fun cancelStopsTheTask() {
        `when`(service.cancel("t1")).thenReturn(true)
        `when`(service.getResult("t1")).thenReturn(CrawlResponse(taskId = "t1", status = "CANCELLED"))

        val envelope = json("cancel", mapOf("id" to "t1"))

        assertEquals(true, envelope["cancelled"])
        assertEquals("cancelled", envelope["status"])
        Mockito.verify(service).cancel("t1")
    }

    @Test
    @DisplayName("cancelling a task that is not running is reported, not treated as an error")
    fun cancelOfFinishedTaskIsReported() {
        `when`(service.cancel("t1")).thenReturn(false)
        `when`(service.getResult("t1")).thenReturn(CrawlResponse(taskId = "t1", status = "OK"))

        val envelope = json("cancel", mapOf("id" to "t1"))

        assertEquals(false, envelope["cancelled"])
        assertEquals("done", envelope["status"], "the desired end state already holds")
    }

    @Test
    @DisplayName("the declared outputSchema accepts what the tools produce")
    fun outputSchemaMatchesProduction() {
        `when`(service.getResult("t1")).thenReturn(CrawlResponse(taskId = "t1", status = "OK", pagesFound = 2))
        `when`(service.cancel("t1")).thenReturn(true)

        listOf("status" to mapOf("id" to "t1"), "result" to mapOf("id" to "t1"), "cancel" to mapOf("id" to "t1"))
            .forEach { (method, args) ->
                val spec = executor.getToolSpecs().getValue(method)
                assertNotNull(spec.outputSchema, "$method must declare an outputSchema")
                val issues = ToolResultValidator.validate(spec, ToolResultValidator.parse(call(method, args)))
                assertEquals(
                    emptyList<String>(), issues.map { "${it.path} ${it.message}" },
                    "$method produced a result that violates its own schema",
                )
            }
    }

    @Test
    @DisplayName("submit declares the full task policy, and the schema names a cancelled status")
    fun submitDeclaresTheTaskPolicy() {
        val spec = executor.getToolSpecs().getValue("submit")
        val policy = spec.task

        assertNotNull(policy)
        assertEquals("crawl_status", policy!!.statusTool)
        assertEquals("crawl_result", policy.resultTool)
        assertEquals("crawl_cancel", policy.cancelTool)
        assertTrue(
            spec.outputSchema!!.contains("\"cancelled\""),
            "the submit envelope must admit every status a task can end in",
        )
        assertTrue(TaskEnvelopes.STATUSES.all { spec.outputSchema!!.contains("\"$it\"") })
    }

    private fun executor(service: CrawlService) = CrawlToolExecutor(service)

    @Test
    @DisplayName("submit forwards parallelTabs and taskTimeoutMillis to the crawl request")
    fun submitForwardsParallelAndTimeout() = runBlocking {
        val service = Mockito.mock(CrawlService::class.java)
        Mockito.`when`(service.submit(any<CrawlRequest>())).thenReturn("task-1")

        executor(service).callFunctionOn(
            "crawl",
            "submit",
            mapOf(
                "url" to "https://example.com",
                "depth" to 0,
                "parallelTabs" to 2,
                "taskTimeoutMillis" to 120000L,
            ),
            service
        )

        val captor = argumentCaptor<CrawlRequest>()
        Mockito.verify(service).submit(captor.capture())
        val request = captor.firstValue
        assertEquals(2, request.parallelTabs)
        assertEquals(120000L, request.taskTimeoutMillis)
    }

    @Test
    @DisplayName("submit forwards fetchSession and profile to the crawl request")
    fun submitForwardsTheFetchProfile() = runBlocking {
        // Which browser profile the pages are fetched with decides what the site
        // answers (locale, currency, delivery location, login), so a dropped
        // fetchSession/profile is a silent data-quality bug, not a cosmetic one.
        val service = Mockito.mock(CrawlService::class.java)
        Mockito.`when`(service.submit(any<CrawlRequest>())).thenReturn("task-1")

        executor(service).callFunctionOn(
            "crawl",
            "submit",
            mapOf(
                "url" to "https://www.amazon.com/dp/B0TEST",
                "depth" to 0,
                "fetchSession" to "amazon-us",
                "sessionId" to "6f1b8f2e-0000-4000-8000-000000000001",
            ),
            service
        )

        val captor = argumentCaptor<CrawlRequest>()
        Mockito.verify(service).submit(captor.capture())
        val request = captor.firstValue
        assertEquals("amazon-us", request.fetchSession)
        // The calling session is carried through untouched: it is the default the
        // binder falls back to, and overwriting it would pin an unrelated crawl to
        // the caller's browser.
        assertEquals("6f1b8f2e-0000-4000-8000-000000000001", request.sessionId)
        assertNull(request.profile)
    }

    @Test
    @DisplayName("submit takes an explicit Chrome user-data directory as the profile")
    fun submitForwardsAnExplicitProfile() = runBlocking {
        val service = Mockito.mock(CrawlService::class.java)
        Mockito.`when`(service.submit(any<CrawlRequest>())).thenReturn("task-1")

        executor(service).callFunctionOn(
            "crawl",
            "submit",
            mapOf("url" to "https://example.com", "depth" to 0, "profile" to "C:/profiles/us"),
            service
        )

        val captor = argumentCaptor<CrawlRequest>()
        Mockito.verify(service).submit(captor.capture())
        assertEquals("C:/profiles/us", captor.firstValue.profile)
        assertNull(captor.firstValue.fetchSession)
    }

    @Test
    @DisplayName("fetchSession and profile together are refused before a task is created")
    fun submitRefusesBothSessionAndProfile() {
        runBlocking {
            // One Chrome user-data directory can only be used by one browser process, so
            // "borrow session X's browser AND launch on directory Y" has no meaning: it is
            // refused rather than silently resolved to one of the two.
            val service = Mockito.mock(CrawlService::class.java)

            val failure = runCatching {
                executor(service).callFunctionOn(
                    "crawl",
                    "submit",
                    mapOf(
                        "url" to "https://example.com",
                        "fetchSession" to "amazon-us",
                        "profile" to "C:/profiles/us",
                    ),
                    service
                )
            }.exceptionOrNull()

            assertNotNull(failure)
            assertTrue(
                failure!!.message!!.contains("mutually exclusive"),
                "expected a mutual-exclusion message, got: ${failure.message}"
            )
            Mockito.verify(service, Mockito.never()).submit(any<CrawlRequest>())
        }
    }

    @Test
    @DisplayName("a missing fetchSession/profile leaves the crawl on its default session")
    fun submitDefaultsToTheCallingSession() = runBlocking {
        // The default is the calling session (the MCP layer stamps it in), which is the
        // DEFAULT session for a CLI call without `-s`: a crawl must not need an extra
        // flag to read the site the user already browsed.
        val service = Mockito.mock(CrawlService::class.java)
        Mockito.`when`(service.submit(any<CrawlRequest>())).thenReturn("task-1")

        executor(service).callFunctionOn(
            "crawl",
            "submit",
            mapOf("url" to "https://example.com", "depth" to 0),
            service
        )

        val captor = argumentCaptor<CrawlRequest>()
        Mockito.verify(service).submit(captor.capture())
        assertNull(captor.firstValue.fetchSession)
        assertNull(captor.firstValue.profile)
    }

    @Test
    @DisplayName("a missing or non-positive parallel/timeout falls back to the server default (null)")
    fun submitTreatsNonPositiveAsNoPreference() = runBlocking {
        val service = Mockito.mock(CrawlService::class.java)
        Mockito.`when`(service.submit(any<CrawlRequest>())).thenReturn("task-1")

        executor(service).callFunctionOn(
            "crawl",
            "submit",
            mapOf(
                "url" to "https://example.com",
                "parallelTabs" to 0,
                "taskTimeoutMillis" to -5,
            ),
            service
        )

        val captor = argumentCaptor<CrawlRequest>()
        Mockito.verify(service).submit(captor.capture())
        val request = captor.firstValue
        assertNull(request.parallelTabs, "0 must mean 'no preference', not sequential-by-force")
        assertNull(request.taskTimeoutMillis)
    }

    @Test
    @DisplayName("the submit tool spec advertises parallelTabs and taskTimeoutMillis")
    fun toolSpecExposesParallelAndTimeout() {
        val specs = executor(Mockito.mock(CrawlService::class.java)).getToolSpecs()
        val submitArgs = specs["submit"]!!.arguments.map { it.name }
        assertTrue(submitArgs.contains("parallelTabs"), "submit should advertise parallelTabs: $submitArgs")
        assertTrue(submitArgs.contains("taskTimeoutMillis"), "submit should advertise taskTimeoutMillis: $submitArgs")
        assertNotNull(specs["status"])
        assertNotNull(specs["result"])
    }

    @Test
    @DisplayName("submit refuses a seed that is not a URL, before any task exists")
    fun submitRefusesAMalformedSeed() {
        runBlocking {
            val service = Mockito.mock(CrawlService::class.java)

            // `crawl formats` used to create a task, report 0 pages found and exit 0 (issue #616).
            val failure = assertThrows<IllegalArgumentException> {
                executor(service).callFunctionOn("crawl", "submit", mapOf("url" to "formats"), service)
            }

            assertEquals("Malformed url: <formats>", failure.message)
            Mockito.verify(service, Mockito.never()).submit(any<CrawlRequest>())
        }
    }

    @Test
    @DisplayName("submit refuses a malformed entry inside the seed list too")
    fun submitRefusesAMalformedSeedInTheList() {
        runBlocking {
            val service = Mockito.mock(CrawlService::class.java)

            val failure = assertThrows<IllegalArgumentException> {
                executor(service).callFunctionOn(
                    "crawl",
                    "submit",
                    mapOf("urls" to listOf("https://example.com/a", "not-a-url")),
                    service
                )
            }

            assertEquals("Malformed url: <not-a-url>", failure.message)
            Mockito.verify(service, Mockito.never()).submit(any<CrawlRequest>())
        }
    }

    @Test
    @DisplayName("a seed may carry trailing LoadOptions, exactly as the REST entry point allows")
    fun submitAcceptsASeedWithLoadOptions() = runBlocking {
        val service = Mockito.mock(CrawlService::class.java)
        Mockito.`when`(service.submit(any<CrawlRequest>())).thenReturn("task-1")

        val taskId = executor(service).callFunctionOn(
            "crawl",
            "submit",
            mapOf("url" to "https://example.com -expires 1d"),
            service
        )

        assertEquals("task-1", taskId)
    }
}
