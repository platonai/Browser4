package ai.platon.pulsar.chrome

import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.WebDriver
import ai.platon.pulsar.chrome.manage.PulsarBrowserFactory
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
import java.net.InetSocketAddress

/**
 * `auth check` against a real Chrome on a local fixture.
 *
 * The unit tests pin the classifiers; this test pins the parts only a browser can prove:
 * the page-side L0 scan, `Runtime.evaluate(awaitPromise=true)` for the L2 `fetch`, cookie
 * propagation to a same-origin probe, and the 302/manual-redirect path.
 *
 * Tagged [ManualOnly] (+ `RequiresBrowser` / `E2E`), so neither a plain `mvn test` nor CI
 * launches a browser for it. Run it explicitly:
 *
 * ```bash
 * mvn test -pl browser4-core/browser4-browser \
 *     -Dtest=LoginStateVerifierE2ETest -D"surefire.excludedGroups="
 * ```
 */
@Tag("E2E")
@Tag("RequiresBrowser")
@Tag("ManualOnly")
@DisplayName("login state verifier (real browser)")
class LoginStateVerifierE2ETest {

    private lateinit var factory: PulsarBrowserFactory
    private lateinit var browser: Browser
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private var driver: WebDriver? = null

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> handle(exchange) }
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
    @DisplayName("a visible logout affordance verifies at L0")
    fun logoutAffordanceVerifiesAtL0() = runBlocking {
        val b4Driver = open("/in")

        val result = check(b4Driver, "/in")

        assertEquals(LoginVerdict.VERIFIED, result.verdict)
        assertEquals(LoginConfidence.MEDIUM, result.confidence)
        assertEquals(LoginLevel.L0, result.level)
        assertTrue(result.evidence.any { it.fields["signal"] == "logout-link" }, result.toMap().toString())
    }

    @Test
    @DisplayName("a visible password form is absent at L0")
    fun passwordFormIsAbsentAtL0() = runBlocking {
        val b4Driver = open("/out")

        val result = check(b4Driver, "/out")

        assertEquals(LoginVerdict.ABSENT, result.verdict)
        assertEquals(LoginLevel.L0, result.level)
    }

    @Test
    @DisplayName("a blank page with no cookies is absent at L1")
    fun noCookiesIsAbsentAtL1() = runBlocking {
        val b4Driver = open("/blank")

        val result = check(b4Driver, "/blank")

        assertEquals(LoginVerdict.ABSENT, result.verdict)
        assertEquals(LoginLevel.L1, result.level)
    }

    @Test
    @DisplayName("an authenticated same-origin 2xx probe is verified at high confidence")
    fun authenticatedProbeIsVerifiedHigh() = runBlocking {
        // /login sets sid=valid and redirects to /blank; the probe then sees the cookie.
        val b4Driver = open("/login")

        val result = check(b4Driver, "/blank", probePath = "/api/me", full = true)

        assertEquals(LoginVerdict.VERIFIED, result.verdict)
        assertEquals(LoginConfidence.HIGH, result.confidence)
        assertEquals(LoginLevel.L2, result.level)
        assertTrue(result.evidence.any { it.kind == "fetch" && it.fields["status"] == 200 }, result.toMap().toString())
    }

    @Test
    @DisplayName("a 401 probe is absent at high confidence")
    fun rejectedProbeIsAbsentHigh() = runBlocking {
        // An unrelated cookie keeps L1 at unknown so the active probe decides.
        val b4Driver = open("/login?noise=1")

        val result = check(b4Driver, "/blank", probePath = "/api/me", full = true)

        assertEquals(LoginVerdict.ABSENT, result.verdict)
        assertEquals(LoginConfidence.HIGH, result.confidence)
        assertEquals(LoginLevel.L2, result.level)
    }

    @Test
    @DisplayName("a manual redirect probe is absent at medium confidence")
    fun redirectProbeIsAbsentMedium() = runBlocking {
        val b4Driver = open("/login?noise=1")

        val result = check(b4Driver, "/blank", probePath = "/api/redirect", full = true)

        assertEquals(LoginVerdict.ABSENT, result.verdict)
        assertEquals(LoginConfidence.MEDIUM, result.confidence)
        assertEquals(LoginLevel.L2, result.level)
    }

    private suspend fun open(path: String): Browser4WebDriver {
        val pulsarDriver = browser.newDriver().also { driver = it }
        pulsarDriver.navigate("$baseUrl$path")
        pulsarDriver.waitForSelector("body")
        return Browser4WebDriver.from(pulsarDriver as PulsarWebDriver)
    }

    private suspend fun check(
        driver: Browser4WebDriver,
        path: String,
        probePath: String? = null,
        full: Boolean = false,
    ): LoginCheckResult = LoginStateVerifier(Browser4LoginProbe(driver)).check(
        LoginCheckRequest("$baseUrl$path", probeUrl = probePath, full = full),
    )

    private fun handle(exchange: HttpExchange) {
        try {
            when (exchange.requestURI.path) {
                "/in" -> respondHtml(exchange, LOGGED_IN_HTML)
                "/out" -> respondHtml(exchange, LOGGED_OUT_HTML)
                "/blank" -> respondHtml(exchange, BLANK_HTML)
                "/login" -> {
                    val query = exchange.requestURI.query.orEmpty()
                    val cookie = if (query.contains("noise=1")) "noise=1; Path=/" else "sid=valid; Path=/"
                    exchange.responseHeaders.add("Set-Cookie", cookie)
                    exchange.responseHeaders.add("Location", "/blank")
                    exchange.sendResponseHeaders(302, -1)
                }
                "/api/me" -> {
                    val cookies = exchange.requestHeaders.getFirst("Cookie").orEmpty()
                    val authenticated = cookies.split(';').any { it.trim() == "sid=valid" }
                    val body = if (authenticated) {
                        """{"authenticated":true}"""
                    } else {
                        """{"authenticated":false}"""
                    }.toByteArray(Charsets.UTF_8)
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(if (authenticated) 200 else 401, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
                "/api/redirect" -> {
                    exchange.responseHeaders.add("Location", "/login")
                    exchange.sendResponseHeaders(302, -1)
                }
                else -> {
                    exchange.sendResponseHeaders(404, -1)
                }
            }
        } finally {
            exchange.close()
        }
    }

    private fun respondHtml(exchange: HttpExchange, html: String) {
        val body = html.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }

    companion object {
        private val LOGGED_IN_HTML = """
            <!DOCTYPE html><html><body>
              <h1>Account</h1>
              <a href="/account">My account</a>
              <button id="logout">Log out</button>
            </body></html>
        """.trimIndent()

        private val LOGGED_OUT_HTML = """
            <!DOCTYPE html><html><body>
              <h1>Sign in</h1>
              <form action="/session" method="post">
                <input id="email" type="text" />
                <input id="password" type="password" />
                <button type="submit">Sign in</button>
              </form>
            </body></html>
        """.trimIndent()

        private val BLANK_HTML = """
            <!DOCTYPE html><html><body><h1>Blank</h1></body></html>
        """.trimIndent()
    }
}
