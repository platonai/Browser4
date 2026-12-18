package ai.platon.pulsar.chrome

import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.WebDriver
import ai.platon.pulsar.chrome.manage.PulsarBrowserFactory
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * Real-browser tests for the Browser4-side main document response tracker.
 *
 * The base library's `mainResponseStatus` is always `-1` on Browser4 sessions
 * (NetworkObserver owns the tab's CDP Network listener slots), so
 * [Browser4WebDriver.mainDocumentResponse] is the source of truth. These tests
 * pin the tracked status/url/failure down against a real Chrome and a JDK HTTP
 * fixture server (200 / 404 / 500 / 503 / redirects / iframe / connection refused).
 *
 * Tagged [ManualOnly] (plus `RequiresBrowser` / `E2E`), so neither a plain
 * `mvn test` nor CI launches a browser for it. Run it explicitly:
 *
 * ```bash
 * mvn test -pl browser4-core/browser4-browser \
 *     -Dtest=MainDocumentResponseE2ETest -D"surefire.excludedGroups="
 * ```
 */
@Tag("E2E")
@Tag("RequiresBrowser")
@Tag("ManualOnly")
@DisplayName("Browser4 main document response tracking (real browser)")
class MainDocumentResponseE2ETest {

    private lateinit var factory: PulsarBrowserFactory
    private lateinit var browser: Browser
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private var driver: Browser4WebDriver? = null

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        route("/ok", 200, "<!DOCTYPE html><html><head><title>OK</title></head><body><p>ok</p></body></html>")
        route("/not-found", 404, "<!DOCTYPE html><html><head><title>Not Found</title></head><body><p>not found</p></body></html>")
        route("/server-error", 500, "<!DOCTYPE html><html><head><title>Error</title></head><body><p>error</p></body></html>")
        route("/unavailable", 503, "<!DOCTYPE html><html><head><title>Unavailable</title></head><body><p>unavailable</p></body></html>")
        route("/empty", 200, "")
        route("/frame-500", 500, "<!DOCTYPE html><html><body><p>frame error</p></body></html>")
        route("/iframe", 200, "<!DOCTYPE html><html><head><title>Frame host</title></head><body><iframe src=\"/frame-500\"></iframe></body></html>")
        routeRedirect("/redirect-301", 301, "/ok")
        routeRedirect("/redirect-302", 302, "/ok")
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"

        factory = PulsarBrowserFactory()
        browser = factory.launchRandomTempBrowser()
    }

    @AfterEach
    fun tearDown() {
        runCatching { driver?.close() }
        runCatching { browser.close() }
        runCatching { server.stop(0) }
    }

    @Test
    @DisplayName("200 response is tracked as success and completed")
    fun tracks200Response() = runBlocking {
        val d = openDriver()
        d.navigate("$baseUrl/ok")
        val response = awaitResponse(d) { it.completed && it.hasResponse }
        assertEquals(200, response.status)
        assertEquals("$baseUrl/ok", response.url)
        assertFalse(response.failed)
    }

    @Test
    @DisplayName("404 response is tracked with its status code")
    fun tracks404Response() = runBlocking {
        val d = openDriver()
        d.navigate("$baseUrl/not-found")
        val response = awaitResponse(d) { it.completed && it.hasResponse }
        assertEquals(404, response.status)
        assertEquals("Not Found", response.statusText)
        assertEquals("$baseUrl/not-found", response.url)
        assertFalse(response.failed)
    }

    @Test
    @DisplayName("5xx responses keep their own HTTP status")
    fun tracks5xxResponses() = runBlocking {
        val d = openDriver()
        d.navigate("$baseUrl/server-error")
        val internalError = awaitResponse(d) { it.completed && it.hasResponse }
        assertEquals(500, internalError.status)

        d.navigate("$baseUrl/unavailable")
        val unavailable = awaitResponse(d) { it.completed && it.hasResponse && it.generation > internalError.generation }
        assertEquals(503, unavailable.status)
    }

    @Test
    @DisplayName("redirects settle on the final response status and url")
    fun followsRedirects() = runBlocking {
        val d = openDriver()
        d.navigate("$baseUrl/redirect-301")
        val first = awaitResponse(d) { it.completed && it.hasResponse }
        assertEquals(200, first.status)
        assertEquals("$baseUrl/ok", first.url)

        d.navigate("$baseUrl/redirect-302")
        val second = awaitResponse(d) { it.completed && it.hasResponse && it.generation > first.generation }
        assertEquals(200, second.status)
        assertEquals("$baseUrl/ok", second.url)
    }

    @Test
    @DisplayName("an empty 200 document still tracks the 200 response")
    fun tracksEmpty200() = runBlocking {
        val d = openDriver()
        d.navigate("$baseUrl/empty")
        val response = awaitResponse(d) { it.completed && it.hasResponse }
        assertEquals(200, response.status)
        assertEquals("$baseUrl/empty", response.url)
    }

    @Test
    @DisplayName("a failing subframe does not replace the main document status")
    fun ignoresFailingSubframe() = runBlocking {
        val d = openDriver()
        d.navigate("$baseUrl/iframe")
        val response = awaitResponse(d) { it.completed && it.hasResponse }
        assertEquals(200, response.status)
        delay(500)
        assertEquals(200, d.mainDocumentResponse.status)
    }

    @Test
    @DisplayName("connection refused is tracked as a failed navigation")
    fun tracksConnectionRefused() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }
        val d = openDriver()
        d.navigate("http://127.0.0.1:$closedPort/")
        val response = awaitResponse(d) { it.failed || it.hasResponse }
        assertTrue(response.failed, "expected a loadingFailed error, got $response")
        assertFalse(response.hasResponse)
        assertFalse(response.errorText.isNullOrBlank())
    }

    @Test
    @DisplayName("reload starts a new navigation generation")
    fun reloadStartsNewGeneration() = runBlocking {
        val d = openDriver()
        d.navigate("$baseUrl/not-found")
        val first = awaitResponse(d) { it.completed && it.hasResponse }
        assertEquals(404, first.status)

        d.reload()
        val reloaded = awaitResponse(d) {
            it.generation > first.generation && it.completed && it.hasResponse
        }
        assertEquals(404, reloaded.status)
        assertEquals("$baseUrl/not-found", reloaded.url)
    }

    private suspend fun openDriver(): Browser4WebDriver {
        val raw = browser.newDriver()
        val b4 = Browser4WebDriver.from(raw as PulsarWebDriver)
        driver = b4
        return b4
    }

    private suspend fun awaitResponse(
        driver: Browser4WebDriver,
        timeoutMillis: Long = 10_000,
        predicate: (ai.platon.pulsar.chrome.network.MainDocumentResponse) -> Boolean,
    ): ai.platon.pulsar.chrome.network.MainDocumentResponse {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            val snapshot = driver.mainDocumentResponse
            if (predicate(snapshot)) return snapshot
            delay(50)
        }
        val last = driver.mainDocumentResponse
        assertTrue(predicate(last), "Timed out waiting for main document response | $last")
        return last
    }

    private fun route(path: String, status: Int, html: String) {
        server.createContext(path) { exchange ->
            respond(exchange, status, html)
        }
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
