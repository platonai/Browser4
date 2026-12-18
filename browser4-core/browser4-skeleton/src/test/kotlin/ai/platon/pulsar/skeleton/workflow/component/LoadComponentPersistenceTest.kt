package ai.platon.pulsar.skeleton.workflow.component

import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.config.VolatileConfig
import ai.platon.pulsar.core.api.WebPage
import ai.platon.pulsar.persist.ParseStatus
import ai.platon.pulsar.persist.ProtocolStatus
import ai.platon.pulsar.persist.RetryScope
import ai.platon.pulsar.persist.WebDb
import ai.platon.pulsar.persist.metadata.ProtocolStatusCodes
import ai.platon.pulsar.persist.model.GoraWebPage
import ai.platon.pulsar.skeleton.common.options.LoadOptions
import ai.platon.pulsar.skeleton.common.urls.NormURL
import ai.platon.pulsar.skeleton.workflow.common.CaffeineExpiringCache
import ai.platon.pulsar.skeleton.workflow.common.GlobalCache
import ai.platon.pulsar.skeleton.workflow.common.GlobalCacheFactory
import ai.platon.pulsar.skeleton.workflow.parse.ParseResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * Regression tests for issue #678: the page is the only durable record of a load attempt
 * (protocol status, retry budget), so a failing fetch, parser or event handler must still
 * persist it. Previously `persist()` was the last statement of `onLoaded`, so any exception
 * skipped it and the next attempt was rebuilt from a stale page with `fetchRetries == 0`.
 */
@DisplayName("a load attempt persists the page on its abnormal paths")
class LoadComponentPersistenceTest {

    private val url = "https://example.com/persistence"
    private val conf = VolatileConfig.UNSAFE

    private lateinit var webDb: WebDb
    private lateinit var globalCacheFactory: GlobalCacheFactory
    private lateinit var fetchComponent: BatchFetchComponent
    private lateinit var parseComponent: ParseComponent
    private lateinit var updateComponent: UpdateComponent
    private lateinit var loadComponent: LoadComponent
    private lateinit var globalCache: GlobalCache

    /** The page the store returns for [url], null unless a test seeds one. */
    private var storedPage: WebPage? = null

    @BeforeEach
    fun setUp() {
        webDb = mockk(relaxed = true)
        fetchComponent = mockk(relaxed = true)
        parseComponent = mockk(relaxed = true)
        updateComponent = mockk(relaxed = true)
        storedPage = null

        every { webDb.getOrNull(any<String>()) } answers { storedPage }

        // A real (empty) page cache keeps the load on a cache miss path
        globalCache = object : GlobalCache(ImmutableConfig()) {
            override val pageCache = CaffeineExpiringCache<String, WebPage>()
        }
        globalCacheFactory = GlobalCacheFactory(ImmutableConfig())
        GlobalCacheFactory.setGlobalCache(globalCache)

        loadComponent = LoadComponent(
            webDb, globalCacheFactory, fetchComponent, parseComponent, updateComponent, ImmutableConfig()
        )
    }

    private fun options(configure: LoadOptions.() -> Unit = {}): LoadOptions =
        LoadOptions.create(conf).apply {
            parse = true
            configure()
        }

    private fun load(options: LoadOptions = options()): WebPage =
        runBlocking { loadComponent.load(NormURL(url, options)) }

    private fun stubSuccessfulFetch() {
        coEvery { fetchComponent.fetchContentDeferred(any()) } answers {
            firstArg<WebPage>().apply {
                isFetched = true
                protocolStatus = ProtocolStatus.STATUS_SUCCESS
            }
        }
    }

    @Test
    @DisplayName("the page is persisted when the fetch throws")
    fun persistsWhenTheFetchThrows() {
        coEvery { fetchComponent.fetchContentDeferred(any()) } throws IllegalStateException("driver crashed")

        val e = assertThrows(IllegalStateException::class.java) { load() }
        assertEquals("driver crashed", e.message, "the fetch failure must reach the caller unchanged")

        verify(exactly = 1) { webDb.put(any()) }
    }

    @Test
    @DisplayName("the page is persisted when the parser throws")
    fun persistsWhenTheParserThrows() {
        coEvery { fetchComponent.fetchContentDeferred(any()) } answers {
            firstArg<WebPage>().apply {
                isFetched = true
                protocolStatus = ProtocolStatus.STATUS_SUCCESS
            }
        }
        every { parseComponent.parse(any()) } throws IllegalStateException("parser crashed")

        load()

        verify(exactly = 1) { webDb.put(any()) }
    }

    @Test
    @DisplayName("a failed parse of a fetched retry attempt keeps the retry budget")
    fun keepsTheRetryBudgetOnParseFailure() {
        val stored = GoraWebPage.newWebPage(url, conf).apply {
            protocolStatus = ProtocolStatus.retry(RetryScope.CRAWL, "parse failed")
            fetchRetries = 2
            maxRetries = 3
        }
        storedPage = stored
        coEvery { fetchComponent.fetchContentDeferred(any()) } answers {
            firstArg<WebPage>().apply {
                isFetched = true
                protocolStatus = ProtocolStatus.STATUS_SUCCESS
            }
        }
        // AbstractFetchSchedule.setFetchSchedule resets fetchRetries once the fetch succeeds
        every { updateComponent.updateFetchSchedule(any()) } answers {
            firstArg<WebPage>().fetchRetries = 0
        }
        every { parseComponent.parse(any()) } answers {
            firstArg<WebPage>().parseStatus = ParseResult.failed(ParseStatus.FAILED_EXCEPTION, "boom")
            ParseResult.failed(ParseStatus.FAILED_EXCEPTION, "boom")
        }

        val page = load()

        assertEquals(2, page.fetchRetries, "the failed attempt must still consume the retry budget it started with")
        verify(exactly = 1) { webDb.put(any()) }
        assertTrue(page.protocolStatus.isFailed, "an empty capture cannot be retried into a parse success")
    }

    @Test
    @DisplayName("a cached retry page is not served from the cache")
    fun cachedRetryPageIsNotServedFromCache() {
        globalCache.pageCache.putDatum(url, GoraWebPage.newWebPage(url, conf).apply {
            protocolStatus = ProtocolStatus.retry(RetryScope.CRAWL, "parse failed")
            prevFetchTime = Instant.now()
            fetchRetries = 1
        })
        stubSuccessfulFetch()

        load()

        coVerify(exactly = 1) { fetchComponent.fetchContentDeferred(any()) }
    }

    @Test
    @DisplayName("a cached canceled page is not served from the cache")
    fun cachedCanceledPageIsNotServedFromCache() {
        globalCache.pageCache.putDatum(url, GoraWebPage.newWebPage(url, conf).apply {
            protocolStatus = ProtocolStatus.STATUS_SUCCESS
            isCanceled = true
            prevFetchTime = Instant.now()
        })
        stubSuccessfulFetch()

        load()

        coVerify(exactly = 1) { fetchComponent.fetchContentDeferred(any()) }
    }

    @Test
    @DisplayName("a stored failed page is not fetched without -refresh or -ignoreFailure")
    fun storedFailedPageIsNotFetchedByDefault() {
        storedPage = GoraWebPage.newWebPage(url, conf).apply {
            protocolStatus = ProtocolStatus.failed(ProtocolStatusCodes.SC_NOT_FOUND)
            prevFetchTime = Instant.now()
        }

        val page = load()

        coVerify(exactly = 0) { fetchComponent.fetchContentDeferred(any()) }
        assertTrue(page.protocolStatus.isFailed)
    }

    @Test
    @DisplayName("-ignoreFailure fetches a stored failed page without -refresh")
    fun ignoreFailureFetchesStoredFailedPage() {
        storedPage = GoraWebPage.newWebPage(url, conf).apply {
            protocolStatus = ProtocolStatus.failed(ProtocolStatusCodes.SC_NOT_FOUND)
            prevFetchTime = Instant.now()
            fetchRetries = 1
            maxRetries = 3
        }
        stubSuccessfulFetch()

        val page = load(options { ignoreFailure = true })

        coVerify(exactly = 1) { fetchComponent.fetchContentDeferred(any()) }
        assertTrue(page.protocolStatus.isSuccess)
    }

    @Test
    @DisplayName("a fetch-layer retry survives a parse failure on an empty page")
    fun fetchRetrySurvivesParseFailure() {
        storedPage = GoraWebPage.newWebPage(url, conf).apply {
            protocolStatus = ProtocolStatus.retry(RetryScope.PRIVACY, "No driver available")
            prevFetchTime = Instant.now()
            fetchRetries = 1
            maxRetries = 3
        }
        coEvery { fetchComponent.fetchContentDeferred(any()) } answers {
            firstArg<WebPage>().apply {
                isFetched = true
                protocolStatus = ProtocolStatus.retry(RetryScope.PRIVACY, "No driver available")
            }
        }
        every { parseComponent.parse(any()) } answers {
            firstArg<WebPage>().parseStatus = ParseResult.failed(ParseStatus.FAILED_EXCEPTION, "no content")
            ParseResult.failed(ParseStatus.FAILED_EXCEPTION, "no content")
        }

        val page = load()

        assertTrue(page.protocolStatus.isRetry, "the fetch layer's retry must not be turned into a terminal failure")
        assertEquals("No driver available", page.protocolStatus.reason?.toString())
        assertEquals(1, page.fetchRetries)
    }

    @Test
    @DisplayName("a temporarily moved page is fetched again")
    fun tempMovedPageIsFetchedAgain() {
        storedPage = GoraWebPage.newWebPage(url, conf).apply {
            // major 1 (success) + minor 302 (temporary redirect)
            protocolStatus = ProtocolStatus(1.toShort(), 302)
            prevFetchTime = Instant.now()
        }
        stubSuccessfulFetch()

        load()

        coVerify(exactly = 1) { fetchComponent.fetchContentDeferred(any()) }
    }
}
