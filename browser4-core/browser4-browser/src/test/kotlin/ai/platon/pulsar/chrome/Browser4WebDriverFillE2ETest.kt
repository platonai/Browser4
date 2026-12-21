package ai.platon.pulsar.chrome

import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.WebDriver
import ai.platon.pulsar.chrome.manage.PulsarBrowserFactory
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress

/**
 * `fill` against a real Chrome, on the failure modes that made the 2026-12-03
 * run take 38 minutes to publish two posts.
 *
 * The unit tests pin the generated JS; this test pins the **observable page
 * behaviour**, which is what the run actually needed:
 *
 * - a framework-controlled input (React installs its value tracker exactly like
 *   the fixture does) must receive the text in its OWN state, not only in the
 *   DOM. A plain `el.value = text` leaves the framework state empty and its send
 *   button disabled — the run then hand-wrote the prototype-setter trick in page
 *   JS to post at all;
 * - a rich-text contenteditable must be replaced in one editor transaction,
 *   not appended to and not through `textContent`;
 * - a write the page drops, or an editor that rewrites the text, must fail
 *   loudly (`--verify`) instead of printing "✓ Filled".
 *
 * Tagged [ManualOnly] (+ `RequiresBrowser` / `E2E`), so neither a plain
 * `mvn test` nor CI launches a browser for it. Run it explicitly:
 *
 * ```bash
 * mvn test -pl browser4-core/browser4-browser \
 *     -Dtest=Browser4WebDriverFillE2ETest -D"surefire.excludedGroups="
 * ```
 */
@Tag("E2E")
@Tag("RequiresBrowser")
@Tag("ManualOnly")
@DisplayName("Browser4WebDriver fill (real browser)")
class Browser4WebDriverFillE2ETest {

    private lateinit var factory: PulsarBrowserFactory
    private lateinit var browser: Browser
    private lateinit var server: HttpServer
    private lateinit var fixtureUrl: String
    private var driver: WebDriver? = null

    @BeforeEach
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(FIXTURE_PATH) { exchange ->
            val body = FIXTURE_HTML.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        fixtureUrl = "http://127.0.0.1:${server.address.port}$FIXTURE_PATH"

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
    @DisplayName("fill updates a React-style controlled input's framework state")
    fun fillUpdatesFrameworkState() = runBlocking {
        val b4Driver = openFixture()

        b4Driver.fillSafe("#controlled-input", "framework write")

        // The DOM always had the text (even the old implementation did); the
        // framework's tracker — and thus the app state that enables the send
        // button — is what used to stay empty.
        assertEquals(
            "framework write",
            b4Driver.evaluateValue("window.__fixture.controlledInputValue"),
            "the controlled input's onChange never fired: fill assigned `el.value` instead of using the native setter",
        )
        assertTrue(
            b4Driver.evaluateValue("window.__fixture.controlledInputHasValue") as? Boolean ?: false,
            "the framework state must see a non-empty value",
        )
    }

    @Test
    @DisplayName("fill replaces contenteditable content in one editor transaction")
    fun fillReplacesContenteditableContent() = runBlocking {
        val b4Driver = openFixture()

        b4Driver.fillSafe("#contenteditable-target", "new post body")

        assertEquals(
            "new post body",
            (b4Driver.evaluateValue("window.__fixture.contenteditableText") as? String)?.trim(),
            "contenteditable was appended to instead of replaced, or the editor never saw the edit",
        )
        assertTrue(
            (b4Driver.evaluateValue("window.__fixture.contenteditableInputCount") as? Int ?: 0) > 0,
            "the editor must receive an `input` event for the replacement",
        )
    }

    @Test
    @DisplayName("fill fails loudly when the page drops the write")
    fun fillFailsWhenThePageDropsTheWrite() = runBlocking {
        val b4Driver = openFixture()
        val previous = b4Driver.evaluateValue("window.__fixture.droppedInputCount") as? Int ?: 0

        var error: IllegalStateException? = null
        try {
            b4Driver.fillSafe("#drop-target", "hello")
        } catch (e: IllegalStateException) {
            error = e
        }

        assertNotNull(error, "a write the page dropped must not be reported as success")
        assertTrue(
            error!!.message!!.contains("still empty after writing 5 character(s)"),
            "the error must name the dropped write: ${error.message}",
        )
        assertEquals(
            previous + 1,
            b4Driver.evaluateValue("window.__fixture.droppedInputCount") as? Int ?: -1,
            "the page did see the input event (the write reached the element)",
        )
    }

    @Test
    @DisplayName("fill --verify fails when the editor rewrites the text")
    fun fillVerifyFailsWhenTheEditorRewritesTheText() = runBlocking {
        val b4Driver = openFixture()

        var error: IllegalStateException? = null
        try {
            b4Driver.fillSafe("#rewriting", "hello", verify = true)
        } catch (e: IllegalStateException) {
            error = e
        }

        assertNotNull(error, "an editor that rewrote the text must fail --verify")
        assertTrue(
            error!!.message!!.contains("verification failed"),
            "the error must name the mismatch: ${error.message}",
        )
        // Without --verify the same rewritten write is accepted (the field is
        // not empty); the strict comparison is what the option buys.
        b4Driver.fillSafe("#rewriting", "hello")
    }

    /** Open the fixture and wrap the driver the way every session does. */
    private suspend fun openFixture(): Browser4WebDriver {
        val pulsarDriver = browser.newDriver().also { driver = it }
        pulsarDriver.navigate(fixtureUrl)
        pulsarDriver.waitForSelector("#controlled-input")
        return Browser4WebDriver.from(pulsarDriver as PulsarWebDriver)
    }

    companion object {
        private const val FIXTURE_PATH = "/fill-fixture.html"

        private val FIXTURE_HTML = """
            <!DOCTYPE html>
            <html lang="en">
            <head><meta charset="UTF-8"><title>fill fixture</title></head>
            <body>
              <input id="controlled-input" type="text" />
              <textarea id="controlled-textarea"></textarea>
              <div id="contenteditable-target" contenteditable="true">editable</div>
              <input id="rewriting" type="text" />
              <input id="drop-target" type="text" />
              <pre id="state"></pre>
              <script>
                window.__fixture = {
                  controlledInputValue: '',
                  controlledInputHasValue: false,
                  contenteditableText: '',
                  contenteditableInputCount: 0,
                  droppedInputCount: 0
                };
                var F = window.__fixture;

                // ── React-style value tracker ──────────────────────────────
                // ReactDOM redefines `value` on the element instance and treats a
                // write that only updates the tracker as "nothing changed", so
                // onChange never fires.  `fill` must call the PROTOTYPE setter.
                function attachValueTracker(el) {
                  var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                  var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                  var tracker = '' + desc.get.call(el);
                  Object.defineProperty(el, 'value', {
                    configurable: true,
                    get: function () { return desc.get.call(this); },
                    set: function (v) { tracker = '' + v; desc.set.call(this, v); }
                  });
                  return {
                    read: function () { return tracker; },
                    write: function (v) { tracker = '' + v; }
                  };
                }

                function bindControlled(el, stateKey, hasValueKey) {
                  var tracker = attachValueTracker(el);
                  function onChange() {
                    if (String(el.value) !== tracker.read()) {
                      tracker.write(el.value);
                      F[stateKey] = String(el.value);
                      F[hasValueKey] = String(el.value).length > 0;
                    }
                    document.getElementById('state').textContent = JSON.stringify(F);
                  }
                  el.addEventListener('input', onChange);
                  el.addEventListener('change', onChange);
                }

                bindControlled(document.getElementById('controlled-input'), 'controlledInputValue', 'controlledInputHasValue');
                bindControlled(document.getElementById('controlled-textarea'), 'controlledTextareaValue', 'controlledTextareaHasValue');

                // ── Rich-text composer ────────────────────────────────────
                document.getElementById('contenteditable-target').addEventListener('input', function () {
                  F.contenteditableText = this.innerText;
                  F.contenteditableInputCount += 1;
                  document.getElementById('state').textContent = JSON.stringify(F);
                });

                // ── An editor that rewrites what it is given ──────────────
                document.getElementById('rewriting').addEventListener('input', function () {
                  this.value = this.value.toUpperCase();
                });

                // ── An editor that drops the write ────────────────────────
                document.getElementById('drop-target').addEventListener('input', function () {
                  F.droppedInputCount += 1;
                  this.value = '';
                  document.getElementById('state').textContent = JSON.stringify(F);
                });
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
