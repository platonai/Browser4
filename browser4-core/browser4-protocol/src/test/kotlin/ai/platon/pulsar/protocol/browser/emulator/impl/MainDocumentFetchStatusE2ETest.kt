package ai.platon.pulsar.protocol.browser.emulator.impl

import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.WebDriver
import ai.platon.pulsar.chrome.Browser4WebDriver
import ai.platon.pulsar.chrome.manage.PulsarBrowserFactory
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.persist.RetryScope
import ai.platon.pulsar.protocol.browser.DefaultBrowserEmulator
import ai.platon.pulsar.protocol.browser.driver.WebDriverPoolManager
import ai.platon.pulsar.skeleton.workflow.common.FetchEntry
import ai.platon.pulsar.skeleton.workflow.fetch.FetchTask
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * End-to-end fetch-workflow tests for the main document status decision.
 *
 * Runs the real [DefaultBrowserEmulator] fetch pipeline (`browseAndCreateResponse`) against a
 * real Chrome and a JDK HTTP fixture server, asserting the final `Response.protocolStatus`:
 * 200 / empty 200 -> success; 404 -> failed 404; 500/503 -> failed with their own code;
 * 301/302 -> final 200; connection refused -> privacy retry.
 *
 * Tagged [ManualOnly] (plus `RequiresBrowser` / `E2E`) so it does not launch a browser in the
 * default test run:
 *
 * ```bash
 * mvn test -pl browser4-core/browser4-protocol \
 *     -Dtest=MainDocumentFetchStatusE2ETest -D"surefire.excludedGroups="
 * ```
 */
@Tag("E2E")
@Tag("RequiresBrowser")
@Tag("ManualOnly")
@DisplayName("Browser4 fetch workflow protocol status (real browser)")
class MainDocumentFetchStatusE2ETest {

    private lateinit var browser: Browser
    private lateinit var driver: Browser4WebDriver
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private lateinit var emulator: DefaultBrowserEmulator
    private val conf = ImmutableConfig()

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        route("/ok", 200, "<!DOCTYPE html><html><head><title>OK</title></head><body><h1>ok</h1><p>hello world</p></body></html>")
        route("/empty", 200, "")
        route("/not-found", 404, "<!DOCTYPE html><html><head><title>Not Found</title></head><body><p>not found</p></body></html>")
        route("/server-error", 500, "<!DOCTYPE html><html><head><title>Error</title></head><body><p>error</p></body></html>")
        route("/unavailable", 503, "<!DOCTYPE html><html><head><title>Unavailable</title></head><body><p>unavailable</p></body></html>")
        routeRedirect("/redirect-301", 301, "/ok")
        routeRedirect("/redirect-302", 302, "/ok")
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"

        val factory = PulsarBrowserFactory()
        browser = factory.launchRandomTempBrowser()
        val raw = browser.newDriver() as ai.platon.pulsar.chrome.PulsarWebDriver
        driver = Browser4WebDriver.from(raw)
        emulator = DefaultBrowserEmulator(mock<WebDriverPoolManager>(), conf)
    }

    @AfterEach
    fun tearDown() {
        runCatching { driver.close() }
        runCatching { emulator.close() }
        runCatching { browser.close() }
        runCatching { server.stop(0) }
    }

    @Test
    @DisplayName("200 page resolves to success")
    fun success200() = runBlocking {
        val result = fetch("$baseUrl/ok")
        assertTrue(result.status.isSuccess, "expected success, got ${result.status}")
        assertEquals(200, result.response.protocolStatus.minorCode)
        assertTrue(result.response.pageDatum.contentLength > 0)
    }

    @Test
    @DisplayName("empty 200 page resolves to success")
    fun empty200() = runBlocking {
        val result = fetch("$baseUrl/empty")
        assertTrue(result.status.isSuccess, "expected success, got ${result.status}")
        assertEquals(200, result.response.protocolStatus.minorCode)
    }

    @Test
    @DisplayName("404 page resolves to failed 404")
    fun notFound404() = runBlocking {
        val result = fetch("$baseUrl/not-found")
        assertTrue(result.status.isFailed, "expected failed, got ${result.status}")
        assertEquals(404, result.response.protocolStatus.minorCode)
    }

    @Test
    @DisplayName("5xx pages resolve to failed with their own HTTP code and reason")
    fun serverErrors5xx() = runBlocking {
        val internal = fetch("$baseUrl/server-error")
        assertTrue(internal.status.isFailed, "expected failed, got ${internal.status}")
        assertEquals(500, internal.response.protocolStatus.minorCode)
        assertEquals("HTTP 500 Internal Server Error", internal.status.reason)

        val unavailable = fetch("$baseUrl/unavailable")
        assertTrue(unavailable.status.isFailed, "expected failed, got ${unavailable.status}")
        assertEquals(503, unavailable.response.protocolStatus.minorCode)
        assertEquals("HTTP 503 Service Unavailable", unavailable.status.reason)
    }

    @Test
    @DisplayName("301 redirect resolves to the final 200 status")
    fun redirect301ResolvesToFinal200() = runBlocking {
        val result = fetch("$baseUrl/redirect-301")
        assertTrue(result.status.isSuccess, "expected success, got ${result.status}")
        assertEquals(200, result.response.protocolStatus.minorCode)
    }

    @Test
    @DisplayName("302 redirect resolves to the final 200 status")
    fun redirect302ResolvesToFinal200() = runBlocking {
        val result = fetch("$baseUrl/redirect-302")
        assertTrue(result.status.isSuccess, "expected success, got ${result.status}")
        assertEquals(200, result.response.protocolStatus.minorCode)
    }

    @Test
    @DisplayName("real L1/L2 sites (books.toscrape.com, scrapeme.live) resolve to success")
    fun realL1L2SitesResolveToSuccess() = runBlocking {
        listOf("https://books.toscrape.com/", "https://scrapeme.live/shop/").forEach { url ->
            val result = fetch(url)
            assertTrue(result.status.isSuccess, "expected success for $url, got ${result.status}")
            assertEquals(200, result.response.protocolStatus.minorCode)
            assertTrue(result.response.pageDatum.contentLength > 0, "expected non-empty content for $url")
        }
    }

    @Test
    @DisplayName("a real 200 site (example.com) resolves to success")
    fun realSiteResolvesToSuccess() = runBlocking {
        val result = fetch("https://example.com/")
        assertTrue(result.status.isSuccess, "expected success, got ${result.status}")
        assertEquals(200, result.response.protocolStatus.minorCode)
        assertTrue(result.response.pageDatum.contentLength > 0)
    }

    @Test
    @DisplayName("reusing one driver across redirects resolves each fetch to success")
    fun reusedDriverAcrossRedirects() = runBlocking {
        val first = fetch("$baseUrl/redirect-301")
        assertTrue(first.status.isSuccess, "expected success for the first redirect, got ${first.status}")
        assertEquals(200, first.response.protocolStatus.minorCode)

        val second = fetch("$baseUrl/redirect-302")
        assertTrue(second.status.isSuccess, "expected success for the reused driver, got ${second.status}")
        assertEquals(200, second.response.protocolStatus.minorCode)
    }

    @Test
    @DisplayName("connection refused resolves to a privacy retry")
    fun connectionRefusedRetries() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }
        val result = fetch("http://127.0.0.1:$closedPort/")
        assertTrue(result.status.isRetry(RetryScope.PRIVACY), "expected privacy retry, got ${result.status}")
    }

    private suspend fun fetch(url: String) = run {
        val page = FetchEntry.createPageShell(url, conf.toVolatileConfig())
        val task = FetchTask.create(page)
        emulator.visit(task, driver as WebDriver)
    }

    private fun route(path: String, status: Int, html: String) {
        server.createContext(path) { exchange -> respond(exchange, status, html) }
    }

    private fun routeRedirect(path: String, status: Int, location: String) {
        server.createContext(path) { exchange ->
            exchange.responseHeaders.add("Location", location)
            respond(exchange, status, "")
        }
    }

    private fun respond(exchange: HttpExchange, status: Int, html: String) {
        val body = html.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
        exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
        exchange.responseBody.use { if (body.isNotEmpty()) it.write(body) }
    }
}
