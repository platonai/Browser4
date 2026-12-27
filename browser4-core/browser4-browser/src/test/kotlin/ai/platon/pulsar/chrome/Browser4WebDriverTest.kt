package ai.platon.pulsar.chrome

import ai.platon.browser4.behavior.humanization.MoveWaypoint
import ai.platon.browser4.behavior.humanization.PointerMovePlan
import ai.platon.pulsar.api.BrowserProtocol
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.WebDriverException
import ai.platon.pulsar.chrome.protocol.DialogEvent
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.kotlin.wheneverBlocking
import java.util.Queue

/**
 * Unit tests for the pure helpers in [Browser4WebDriver.Companion].
 *
 * These cover the trickiest parts of the browser4-specific driver without
 * needing a live CDP connection: JavaScript string escaping (for embedding
 * user text and selectors into generated JS), Unicode surrogate-pair-safe
 * code-point splitting, and the constraint-aware fill JS body.
 */
@DisplayName("Browser4WebDriver helpers")
class Browser4WebDriverTest {

    // -------------------------------------------------------------------------
    // escapeJsString
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("escapeJsString leaves plain text unchanged")
    fun escapeJsStringLeavesPlainTextUnchanged() {
        assertEquals("hello world", Browser4WebDriver.escapeJsString("hello world"))
    }

    @Test
    @DisplayName("escapeJsString escapes backslash and single quote")
    fun escapeJsStringEscapesBackslashAndQuote() {
        assertEquals("a\\\\b\\'c", Browser4WebDriver.escapeJsString("a\\b'c"))
    }

    @Test
    @DisplayName("escapeJsString escapes newline and carriage return")
    fun escapeJsStringEscapesNewlineAndCarriageReturn() {
        assertEquals("a\\nb\\rc", Browser4WebDriver.escapeJsString("a\nb\rc"))
    }

    @Test
    @DisplayName("escapeJsString preserves multi-byte characters")
    fun escapeJsStringPreservesMultiByteCharacters() {
        assertEquals("你好👋", Browser4WebDriver.escapeJsString("你好👋"))
    }

    @Test
    @DisplayName("escapeJsString returns empty string for empty input")
    fun escapeJsStringEmpty() {
        assertEquals("", Browser4WebDriver.escapeJsString(""))
    }

    // -------------------------------------------------------------------------
    // escapeJsSelector
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("escapeJsSelector leaves plain selectors unchanged")
    fun escapeJsSelectorLeavesPlainSelectorUnchanged() {
        assertEquals("#input", Browser4WebDriver.escapeJsSelector("#input"))
    }

    @Test
    @DisplayName("escapeJsSelector escapes backslash and single quote")
    fun escapeJsSelectorEscapesBackslashAndQuote() {
        assertEquals("a\\\\b\\'c", Browser4WebDriver.escapeJsSelector("a\\b'c"))
    }

    // -------------------------------------------------------------------------
    // codePoints
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("codePoints splits ASCII into single characters")
    fun codePointsSplitsAscii() {
        assertEquals(listOf("a", "b", "c"), Browser4WebDriver.codePoints("abc"))
    }

    @Test
    @DisplayName("codePoints keeps a surrogate pair as one element")
    fun codePointsKeepsSurrogatePairIntact() {
        val result = Browser4WebDriver.codePoints("👋")
        assertEquals(listOf("👋"), result)
        // The single element is the full surrogate pair (length 2 in UTF-16).
        assertEquals(2, result.single().length)
    }

    @Test
    @DisplayName("codePoints mixes BMP and supplementary characters")
    fun codePointsMixesBmpAndSupplementary() {
        // U+20000 (CJK supplementary) is a surrogate pair; 'a' and '中' are BMP.
        assertEquals(
            listOf("a", "👋", "中", "\uD840\uDC00"),
            Browser4WebDriver.codePoints("a👋中\uD840\uDC00")
        )
    }

    @Test
    @DisplayName("codePoints returns empty list for empty input")
    fun codePointsEmpty() {
        assertTrue(Browser4WebDriver.codePoints("").isEmpty())
    }

    // -------------------------------------------------------------------------
    // fillValueJs
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("fillValueJs binds the element via this")
    fun fillValueJsBindsElementViaThis() {
        val js = Browser4WebDriver.fillValueJs("hello")
        assertTrue(js.contains("var el = this;"), "expected `this`-bound element: $js")
        assertFalse(js.contains("document.querySelector"), "must not use document.querySelector")
    }

    @Test
    @DisplayName("fillValueJs embeds the escaped value")
    fun fillValueJsEmbedsEscapedValue() {
        val js = Browser4WebDriver.fillValueJs("it's a\\test")
        assertTrue(js.contains("var val = 'it\\'s a\\\\test';"), "expected escaped value: $js")
    }

    @Test
    @DisplayName("fillValueJs guards readonly/disabled/maxlength")
    fun fillValueJsGuardsConstraints() {
        val js = Browser4WebDriver.fillValueJs("x")
        assertTrue(js.contains("el.disabled || el.readOnly"), "expected readonly/disabled guard")
        assertTrue(js.contains("el.maxLength"), "expected maxlength guard")
    }

    @Test
    @DisplayName("fillValueJs dispatches input and change events")
    fun fillValueJsDispatchesEvents() {
        val js = Browser4WebDriver.fillValueJs("x")
        assertTrue(js.contains("new Event('input'"), "expected input event")
        assertTrue(js.contains("new Event('change'"), "expected change event")
    }

    @Test
    @DisplayName("fillValueJs writes through the prototype value setter (framework value trackers)")
    fun fillValueJsBypassesFrameworkValueTrackers() {
        // React (and copies of its inputValueTracking) redefine `value` on the
        // ELEMENT so a programmatic assignment updates the tracker; the following
        // input event then looks like "nothing changed" and the framework state —
        // e.g. the send button bound to a composer — never updates.  Measured on
        // the 2026-12-03 run, where the agent had to hand-write this in page JS.
        val js = Browser4WebDriver.fillValueJs("hello")
        assertTrue(
            js.contains("Object.getOwnPropertyDescriptor(proto, 'value')"),
            "expected a native value-setter lookup: $js",
        )
        assertTrue(js.contains("desc.set.call(el, val)"), "expected the prototype setter call: $js")
        assertTrue(
            js.contains("window.HTMLTextAreaElement.prototype"),
            "expected the textarea prototype: $js",
        )
        assertTrue(
            js.contains("window.HTMLInputElement.prototype"),
            "expected the input prototype: $js",
        )
    }

    @Test
    @DisplayName("fillValueJs replaces contenteditable content in one editor transaction")
    fun fillValueJsReplacesContenteditableInOneTransaction() {
        // textContent replacement destroys a rich editor's internal model
        // (Draft.js/ProseMirror/Lexical) and produces no edit the framework sees.
        val js = Browser4WebDriver.fillValueJs("hello")
        assertTrue(js.contains("document.execCommand('insertText', false, val)"), "expected execCommand: $js")
        assertTrue(js.contains("range.selectNodeContents(el)"), "expected the content selection: $js")
        // textContent remains only as the fallback when the editor refuses the command.
        assertTrue(js.contains("if (!inserted) { el.textContent = val; }"), "expected a fallback: $js")
    }

    @Test
    @DisplayName("fillValueJs returns the content read back from the page")
    fun fillValueJsReturnsReadBack() {
        val js = Browser4WebDriver.fillValueJs("hello")
        assertTrue(js.contains("return { ok: true"), "expected an ok result: $js")
        assertTrue(js.contains("text: actual"), "expected the read-back in the result: $js")
        assertTrue(js.contains("maxLength: maxLen > 0 ? maxLen : -1"), "expected maxlength in the result: $js")
    }

    // -------------------------------------------------------------------------
    // fill read-back verification
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("fillVerificationError accepts a matching write")
    fun fillVerificationErrorAcceptsAMatchingWrite() {
        assertNull(Browser4WebDriver.fillVerificationError("#e", "hello", "hello", true))
    }

    @Test
    @DisplayName("fillVerificationError ignores the editor's trailing newline")
    fun fillVerificationErrorIgnoresTrailingWhitespace() {
        // Rich editors append a newline/zero-width space; that is not a mismatch.
        assertNull(Browser4WebDriver.fillVerificationError("#e", "hello", "hello\n", true))
        assertNull(Browser4WebDriver.fillVerificationError("#e", "a\r\nb", "a\nb\n", true))
    }

    @Test
    @DisplayName("fillVerificationError reports a write the page dropped, even without verify")
    fun fillVerificationErrorReportsADroppedWrite() {
        val error = Browser4WebDriver.fillVerificationError("#composer", "hello", "", false)

        assertNotNull(error)
        assertTrue(error!!.startsWith("fill: [#composer] is still empty after writing 5 character(s)"), error)
        assertTrue(error.contains("snapshot"), "the remedy must point at re-reading the page: $error")
    }

    @Test
    @DisplayName("fillVerificationError only compares the whole content when verify is set")
    fun fillVerificationErrorComparesOnlyWhenVerifyIsSet() {
        assertNull(Browser4WebDriver.fillVerificationError("#e", "hello", "hell", false))

        val error = Browser4WebDriver.fillVerificationError("#e", "hello", "hell", true)
        assertNotNull(error)
        assertTrue(error!!.startsWith("fill: verification failed"), error)
        assertTrue(error.contains("expected (suffix): ...hello"), error)
        assertTrue(error.contains("actual   (suffix): ...hell"), error)
    }

    // -------------------------------------------------------------------------
    // selectOption target probe
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("selectOptionTargetError accepts an existing target")
    fun selectOptionTargetErrorAcceptsExistingTarget() {
        assertNull(Browser4WebDriver.selectOptionTargetError("#size", true))
    }

    @Test
    @DisplayName("selectOptionTargetError reports an unresolved locator for null")
    fun selectOptionTargetErrorReportsUnresolvedLocator() {
        val error = Browser4WebDriver.selectOptionTargetError("#missing", null)
        assertNotNull(error)
        assertTrue(error!!.contains("no element matches selector [#missing]"), error)
        assertTrue(error.contains("iframe"), "CSS miss must mention frame scope: $error")
        assertTrue(error.contains("shadow root"), "CSS miss must mention shadow-root scope: $error")
    }

    @Test
    @DisplayName("selectOptionTargetError reports a missing target for false")
    fun selectOptionTargetErrorReportsMissingTarget() {
        assertEquals(
            "Option target not found: #missing",
            Browser4WebDriver.selectOptionTargetError("#missing", false)
        )
    }

    // -------------------------------------------------------------------------
    // input target probe (fill / type)
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("inputTargetError accepts a resolvable, enabled target")
    fun inputTargetErrorAcceptsAResolvableTarget() {
        val probe = mapOf("found" to true, "kind" to "input", "disabled" to false, "readOnly" to false, "text" to "")

        assertNull(Browser4WebDriver.inputTargetError("fill", "#q", probe))
    }

    @Test
    @DisplayName("inputTargetError reports a null probe as an unmatched selector")
    fun inputTargetErrorReportsANullProbe() {
        val error = Browser4WebDriver.inputTargetError("fill", "#definitely-not-here-xyz", null)

        assertNotNull(error)
        assertTrue(error!!.startsWith("fill: no element matches selector [#definitely-not-here-xyz]"), error)
        assertTrue(error.contains("wait <selector>"), "the message must mention async rendering: $error")
    }

    @Test
    @DisplayName("inputTargetError reports a probe without found=true as unmatched")
    fun inputTargetErrorReportsAnUnfoundProbe() {
        val error = Browser4WebDriver.inputTargetError("type", "#missing", mapOf("found" to false))

        assertNotNull(error)
        assertTrue(error!!.startsWith("type: no element matches selector [#missing]"), error)
    }

    @Test
    @DisplayName("inputTargetError reports a detached node as a stale ref")
    fun inputTargetErrorReportsDetachedRef() {
        val probe = mapOf("found" to true, "kind" to "input", "connected" to false)
        val error = Browser4WebDriver.inputTargetError("fill", "e17", probe)

        assertNotNull(error)
        assertTrue(error!!.contains("detached"), error)
        assertTrue(error.contains("re-run `snapshot`"), error)
    }

    @Test
    @DisplayName("ref not-found messages differ from CSS not-found messages")
    fun selectorNotFoundMessageDistinguishesRefsFromCss() {
        val ref = Browser4WebDriver.selectorNotFoundMessage("click", "e17")
        val css = Browser4WebDriver.selectorNotFoundMessage("click", "#missing")
        assertTrue(ref.contains("ref [e17]") && ref.contains("snapshot"), ref)
        assertTrue(css.contains("no element matches selector [#missing]"), css)
        assertFalse(css.contains("re-run `snapshot` to get fresh refs"), "CSS miss must not blame stale refs: $css")
    }

    @Test
    @DisplayName("pointerTargetError handles ok, detached and missing probes")
    fun pointerTargetErrorHandlesProbeStates() {
        assertNull(Browser4WebDriver.pointerTargetError("click", "#go", "ok"))
        assertNull(Browser4WebDriver.pointerTargetError("click", "#go", true))
        assertTrue(Browser4WebDriver.pointerTargetError("click", "e9", "detached")!!.contains("detached"))
        assertTrue(Browser4WebDriver.pointerTargetError("click", "#missing", false)!!.contains("no element matches"))
    }

    @Test
    @DisplayName("isPlainCssSelector excludes refs, XPath and typed locators")
    fun isPlainCssSelectorClassification() {
        assertTrue(Browser4WebDriver.isPlainCssSelector("li:nth-child(2)"))
        assertTrue(Browser4WebDriver.isPlainCssSelector(".x\\:y"))
        assertTrue(Browser4WebDriver.isPlainCssSelector("[id=\"a:b[1]/c 2\"]"))
        assertFalse(Browser4WebDriver.isPlainCssSelector("e123"))
        assertFalse(Browser4WebDriver.isPlainCssSelector("backend:15"))
        assertFalse(Browser4WebDriver.isPlainCssSelector("//div[@id='x']"))
        assertFalse(Browser4WebDriver.isPlainCssSelector("xpath://div"))
    }

    @Test
    @DisplayName("inputTargetError refuses a disabled target")
    fun inputTargetErrorRefusesADisabledTarget() {
        val probe = mapOf("found" to true, "kind" to "input", "disabled" to true, "readOnly" to false)

        val error = Browser4WebDriver.inputTargetError("fill", "#q", probe)

        assertEquals("fill: target [#q] is disabled — user input is blocked.", error)
    }

    @Test
    @DisplayName("inputTargetError refuses a read-only target")
    fun inputTargetErrorRefusesAReadOnlyTarget() {
        val probe = mapOf("found" to true, "kind" to "input", "disabled" to false, "readOnly" to true)

        val error = Browser4WebDriver.inputTargetError("fill", "#q", probe)

        assertEquals("fill: target [#q] is read-only — user input is blocked.", error)
    }

    @Test
    @DisplayName("the shared input target probe binds the element and reports its state")
    fun inputTargetProbeJsReportsTheElementState() {
        val js = Browser4WebDriver.inputTargetProbeJs()

        assertTrue(js.contains("var el = this;"), "expected `this`-bound element: $js")
        assertFalse(js.contains("document.querySelector"), "must not use document.querySelector")
        assertTrue(js.contains("found: false"), "expected an unresolved-locator marker: $js")
        assertTrue(js.contains("disabled"), "expected the disabled flag: $js")
        assertTrue(js.contains("readOnly"), "expected the readOnly flag: $js")
    }

    // -------------------------------------------------------------------------
    // submitFormFallbackJs
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("submitFormFallbackJs embeds the escaped selector and submits the nearest form")
    fun submitFormFallbackJsSubmitsNearestForm() {
        val js = Browser4WebDriver.submitFormFallbackJs("input#q")
        assertTrue(js.contains("document.querySelector('input#q')"), "expected selector: $js")
        assertTrue(js.contains("'keydown'"), "expected keydown dispatch: $js")
        assertTrue(js.contains("'keypress'"), "expected keypress dispatch: $js")
        assertTrue(js.contains("'keyup'"), "expected keyup dispatch: $js")
        assertTrue(js.contains("form.requestSubmit()"), "expected requestSubmit: $js")
        assertTrue(js.contains("form.submit()"), "expected submit fallback: $js")
    }

    @Test
    @DisplayName("submitFormFallbackJs escapes quotes in the selector")
    fun submitFormFallbackJsEscapesSelector() {
        val js = Browser4WebDriver.submitFormFallbackJs("input[name='q']")
        assertTrue(js.contains("document.querySelector('input[name=\\'q\\']')"), "expected escaped selector: $js")
    }

    // -------------------------------------------------------------------------
    // wheelFallbackJs — the mouseWheel fallback that fires a synthetic `wheel`
    // event before scrolling (the Input.dispatchMouseEvent wheel race,
    // crbug.com/444929150)
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("wheelFallbackJs targets the selector and scrolls only when the event is not canceled")
    fun wheelFallbackJsTargetsSelectorAndHonorsCancelation() {
        val js = Browser4WebDriver.wheelFallbackJs("#pane", 0.0, 0.0, 0.0, 240.0)
        assertTrue(js.contains("document.querySelector('#pane')"), "expected selector: $js")
        assertTrue(js.contains("new WheelEvent('wheel'"), "expected a wheel event: $js")
        assertTrue(js.contains("cancelable: true"), "a {passive: false} listener must be able to cancel: $js")
        assertTrue(
            js.contains("if (el.dispatchEvent(evt)) { el.scrollBy(0.0, 240.0); }"),
            "the scroll is the default action of an uncanceled event: $js"
        )
    }

    @Test
    @DisplayName("wheelFallbackJs escapes quotes in the selector")
    fun wheelFallbackJsEscapesSelector() {
        val js = Browser4WebDriver.wheelFallbackJs("div[name='pane']", 0.0, 0.0, 5.0, 10.0)
        assertTrue(js.contains("document.querySelector('div[name=\\'pane\\']')"), "expected escaped selector: $js")
    }

    @Test
    @DisplayName("wheelFallbackJs without a selector targets the element under the point and scrolls the window")
    fun wheelFallbackJsWithoutSelectorTargetsPoint() {
        val js = Browser4WebDriver.wheelFallbackJs(null, 12.0, 34.0, 0.0, 160.0)
        assertTrue(js.contains("document.elementFromPoint(12.0, 34.0)"), "expected point targeting: $js")
        assertTrue(js.contains("clientX: 12.0, clientY: 34.0"), "the event must carry the pointer position: $js")
        assertTrue(
            js.contains("if (target.dispatchEvent(evt)) { window.scrollBy(0.0, 160.0); }"),
            "the window scroll is the default action of an uncanceled event: $js"
        )
    }

    // -------------------------------------------------------------------------
    // The page-side console builders — FALLBACK ONLY.
    // The console path is the CDP capture (Browser4WebDriverConsoleCaptureTest and the
    // test_e2e_console_capture_* scenarios); these builders are evaluated only when the transport
    // cannot enable the Console domain, or when browser.console.capture=false.
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("the page-side fallback embeds the level filter and its own buffer")
    fun consoleMessagesJsEmbedsLevelAndBuffer() {
        val js = Browser4WebDriver.consoleMessagesJs("error")
        assertTrue(js.contains("minPriority['error']"), "expected level embedding: $js")
        assertTrue(js.contains("window.__b4_console"), "expected buffer: $js")
    }

    @Test
    @DisplayName("the page-side fallback clears its own buffer")
    fun consoleClearJsClearsBuffer() {
        assertTrue(Browser4WebDriver.consoleClearJs().contains("window.__b4_console = []"))
    }

    // -------------------------------------------------------------------------
    // Storage state helpers (loadStorageState override)
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("normalizeStorageStateCookie keeps name and value and maps optional fields")
    fun normalizeStorageStateCookieKeepsFields() {
        val cookie = mapOf(
            "name" to "session_id",
            "value" to "abc123",
            "url" to "http://127.0.0.1:47815/interactive",
            "path" to "/",
            "httpOnly" to true,
            "secure" to false,
        )
        val normalized = Browser4WebDriver.normalizeStorageStateCookie(cookie)
        assertEquals("session_id", normalized["name"])
        assertEquals("abc123", normalized["value"])
        assertEquals("http://127.0.0.1:47815/interactive", normalized["url"])
        assertEquals("/", normalized["path"])
        assertEquals(true, normalized["httpOnly"])
        assertEquals(false, normalized["secure"])
        assertFalse(normalized.containsKey("expires"), "absent expires must be dropped")
    }

    @Test
    @DisplayName("normalizeStorageStateCookie trims and coerces values")
    fun normalizeStorageStateCookieTrimsAndCoerces() {
        val normalized = Browser4WebDriver.normalizeStorageStateCookie(
            mapOf(
                "name" to "  restoredCookie ",
                "value" to 42,
                "domain" to " 127.0.0.1 ",
                "expires" to "0",
                "sameSite" to " Lax ",
            )
        )
        assertEquals("restoredCookie", normalized["name"])
        assertEquals("42", normalized["value"])
        assertEquals("127.0.0.1", normalized["domain"])
        assertEquals("Lax", normalized["sameSite"])
        assertFalse(normalized.containsKey("expires"), "expires <= 0 must be dropped")
    }

    @Test
    @DisplayName("normalizeStorageStateCookie requires a url or domain")
    fun normalizeStorageStateCookieRequiresUrlOrDomain() {
        val error = runCatching {
            Browser4WebDriver.normalizeStorageStateCookie(mapOf("name" to "x", "value" to "y"))
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException, "expected an IllegalArgumentException, got $error")
        assertTrue(
            error?.message?.contains("url or domain") == true,
            "expected missing url/domain message, got ${error?.message}"
        )
    }

    @Test
    @DisplayName("normalizeStorageStateCookie rejects blank names")
    fun normalizeStorageStateCookieRejectsBlankName() {
        val error = runCatching {
            Browser4WebDriver.normalizeStorageStateCookie(
                mapOf("name" to "  ", "value" to "y", "url" to "http://example.com")
            )
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException, "expected an IllegalArgumentException, got $error")
    }

    @Test
    @DisplayName("normalizeStorageStateCookie keeps explicit non-root paths (domain- and url-scoped)")
    fun normalizeStorageStateCookieKeepsNonRootPaths() {
        val domainScoped = Browser4WebDriver.normalizeStorageStateCookie(
            mapOf("name" to "session_id", "value" to "abc123", "domain" to "localhost", "path" to "/app")
        )
        assertEquals("/app", domainScoped["path"], "domain-scoped cookie must keep its explicit path")
        assertEquals("localhost", domainScoped["domain"])

        val urlScoped = Browser4WebDriver.normalizeStorageStateCookie(
            mapOf("name" to "session_id", "value" to "abc123", "url" to "http://localhost:18080/x", "path" to "/app")
        )
        assertEquals("/app", urlScoped["path"], "url-scoped cookie must keep its explicit path")
        assertEquals("http://localhost:18080/x", urlScoped["url"])
    }

    @Test
    @DisplayName("normalizeStorageStateCookie rejects paths that do not start with /")
    fun normalizeStorageStateCookieRejectsRelativePath() {
        val error = runCatching {
            Browser4WebDriver.normalizeStorageStateCookie(
                mapOf("name" to "bad_path", "value" to "v", "domain" to "localhost", "path" to "app")
            )
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException, "expected an IllegalArgumentException, got $error")
        assertTrue(
            error?.message?.contains("bad_path") == true,
            "expected the error to name the cookie, got ${error?.message}"
        )
        assertTrue(
            error?.message?.contains("start with '/'") == true,
            "expected the path rule in the message, got ${error?.message}"
        )
    }

    @Test
    @DisplayName("normalizeStorageStateCookie rejects cookie names the browser will not store")
    fun normalizeStorageStateCookieRejectsUnstorableNames() {
        for (badName in listOf("a b", "a;b", "a=b", "a\tb")) {
            val error = runCatching {
                Browser4WebDriver.normalizeStorageStateCookie(
                    mapOf("name" to badName, "value" to "v", "url" to "http://example.com")
                )
            }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException, "expected rejection for name '$badName', got $error")
            assertTrue(
                error?.message?.contains(badName) == true,
                "expected the error to name the cookie, got ${error?.message}"
            )
        }
    }

    @Test
    @DisplayName("normalizeStorageStateCookie accepts names Chrome accepts (unicode, punctuation)")
    fun normalizeStorageStateCookieAcceptsBrowserNames() {
        // Chrome's CDP layer accepts these; the in-repo pre-validation must not
        // over-reject names a round-tripped state can legitimately contain.
        for (goodName in listOf("utf_\u540d", "quote\"name", "brace{name}", "dollar\$name", "dot.name", "a-b_c")) {
            val normalized = Browser4WebDriver.normalizeStorageStateCookie(
                mapOf("name" to goodName, "value" to "v", "domain" to "localhost")
            )
            assertEquals(goodName, normalized["name"], "name '$goodName' must be preserved")
        }
    }

    @Test
    @DisplayName("restoreLocalStorageScript clears and rewrites the entries array")
    fun restoreLocalStorageScriptClearsAndRewrites() {
        val script = Browser4WebDriver.restoreLocalStorageScript(
            """[{"name":"k","value":"v"}]"""
        )
        assertTrue(script.contains("window.localStorage.clear()"), "expected clear call: $script")
        assertTrue(script.contains("window.localStorage.setItem(entry.name, entry.value ?? \"\")"), "expected setItem: $script")
        assertTrue(script.contains("return entries.length"), "expected entry count return: $script")
    }

    @Test
    @DisplayName("isDocumentOriginReady accepts only an exact committed origin")
    fun isDocumentOriginReadyAcceptsOnlyExactOrigin() {
        assertTrue(Browser4WebDriver.isDocumentOriginReady("http://127.0.0.1:47815", "http://127.0.0.1:47815"))
        assertFalse(Browser4WebDriver.isDocumentOriginReady(null, "http://127.0.0.1:47815"))
        assertFalse(Browser4WebDriver.isDocumentOriginReady("", "http://127.0.0.1:47815"))
        // Opaque-origin provisional documents report "null" — not ready.
        assertFalse(Browser4WebDriver.isDocumentOriginReady("null", "http://127.0.0.1:47815"))
        // A redirect to another origin is not ready for the requested origin.
        assertFalse(
            Browser4WebDriver.isDocumentOriginReady("https://www.example.com", "http://127.0.0.1:47815")
        )
    }

    // -------------------------------------------------------------------------
    // Cookie reads over the extension relay (raw CDP result parsing)
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("extractCookiesFromCdpResult reads the CDP getAllCookies envelope")
    fun extractCookiesFromCdpResultReadsEnvelope() {
        val raw = mapOf(
            "cookies" to listOf(
                mapOf("name" to "UserToken", "value" to "abc", "domain" to ".csdn.net", "path" to "/"),
                mapOf("name" to "SESSION", "value" to "xyz", "domain" to "msg.csdn.net", "path" to "/"),
            )
        )

        val cookies = Browser4WebDriver.extractCookiesFromCdpResult(raw)

        assertEquals(2, cookies.size)
        assertEquals("UserToken", cookies[0]["name"])
        assertEquals(".csdn.net", cookies[0]["domain"])
    }

    @Test
    @DisplayName("extractCookiesFromCdpResult accepts a bare array and JSON nodes")
    fun extractCookiesFromCdpResultAcceptsBareArrayAndNodes() {
        val bare = listOf(mapOf("name" to "a", "value" to "1", "domain" to "example.com"))
        assertEquals(1, Browser4WebDriver.extractCookiesFromCdpResult(bare).size)

        // The relay may answer with Jackson nodes instead of plain maps.
        val node = ai.platon.pulsar.common.serialize.json.pulsarObjectMapper()
            .readTree("""{"cookies":[{"name":"a","value":"1","domain":"example.com"}]}""")
        assertEquals(1, Browser4WebDriver.extractCookiesFromCdpResult(node).size)
    }

    @Test
    @DisplayName("extractCookiesFromCdpResult returns empty for absent cookie payloads")
    fun extractCookiesFromCdpResultReturnsEmptyForAbsentPayloads() {
        assertTrue(Browser4WebDriver.extractCookiesFromCdpResult(null).isEmpty())
        assertTrue(Browser4WebDriver.extractCookiesFromCdpResult("not a cookie payload").isEmpty())
        assertTrue(Browser4WebDriver.extractCookiesFromCdpResult(mapOf("other" to 1)).isEmpty())
        assertTrue(Browser4WebDriver.extractCookiesFromCdpResult(mapOf("cookies" to "oops")).isEmpty())
    }

    @Test
    @DisplayName("raw CDP cookies normalize into the storage-state round-trip shape")
    fun rawCdpCookiesNormalizeIntoStorageStateShape() {
        // A single entry as returned by the live extension relay: extra CDP
        // fields (priority, size, sourcePort, session) must not leak into the
        // state payload, and a session cookie (-1 expiry) must drop `expires`.
        val raw = mapOf(
            "cookies" to listOf(
                mapOf(
                    "name" to "UserToken", "value" to "abc", "domain" to ".csdn.net", "path" to "/",
                    "expires" to -1.0, "httpOnly" to true, "secure" to false, "sameSite" to "Lax",
                    "priority" to "Medium", "size" to 36, "sourcePort" to 443, "session" to true,
                )
            )
        )

        val normalized = Browser4WebDriver.extractCookiesFromCdpResult(raw)
            .map { Browser4WebDriver.normalizeStorageStateCookie(it) }

        assertEquals(1, normalized.size)
        assertEquals(
            linkedMapOf(
                "name" to "UserToken",
                "value" to "abc",
                "domain" to ".csdn.net",
                "path" to "/",
                "httpOnly" to true,
                "secure" to false,
                "sameSite" to "Lax",
            ),
            normalized[0]
        )
        assertFalse(normalized[0].containsKey("expires"), "session cookies must not carry an expiry")
        assertFalse(normalized[0].containsKey("priority"), "CDP-only fields must not leak into the state")
    }

    @Test
    @DisplayName("captureLocalStorageScript serializes localStorage as a JSON object")
    fun captureLocalStorageScriptSerializesLocalStorage() {
        val script = Browser4WebDriver.captureLocalStorageScript()
        assertTrue(script.contains("JSON.stringify"), "expected a JSON result: $script")
        assertTrue(script.contains("window.localStorage"), "expected localStorage read: $script")
    }

    @Test
    @DisplayName("parseDragCenter reads resolved coordinates, css path and frame flag")
    fun parseDragCenterReadsCoordinates() {
        assertEquals(
            Browser4WebDriver.DragCenter(12.5, 48.0, "div#board > span.item", false, 1280, 900),
            Browser4WebDriver.parseDragCenter(
                """{"x":12.5,"y":48,"cssPath":"div#board > span.item","inFrame":false,"vw":1280,"vh":900}"""
            )
        )
    }

    @Test
    @DisplayName("parseDragCenter flags frame-resident elements")
    fun parseDragCenterFlagsFrameResidents() {
        val center = Browser4WebDriver.parseDragCenter(
            """{"x":1,"y":2,"cssPath":"iframe#f > div","inFrame":true}"""
        )
        assertTrue(center?.inFrame == true, "expected inFrame=true, got $center")
        // Absent inFrame defaults to false; absent viewport size defaults to 0.
        val center2 = Browser4WebDriver.parseDragCenter("""{"x":1,"y":2,"cssPath":"div"}""")
        assertTrue(center2?.inFrame == false, "expected inFrame=false, got $center2")
        assertTrue(center2?.viewportWidth == 0 && center2?.viewportHeight == 0, "expected zero viewport, got $center2")
    }

    @Test
    @DisplayName("parseDragCenter rejects malformed or incomplete results")
    fun parseDragCenterRejectsMalformedResults() {
        assertNull(Browser4WebDriver.parseDragCenter("not-json"))
        assertNull(Browser4WebDriver.parseDragCenter("""{"x":12.5}"""))
        assertNull(Browser4WebDriver.parseDragCenter("""{"x":12.5,"y":48,"cssPath":""}"""))
        assertNull(Browser4WebDriver.parseDragCenter(null))
    }

    @Test
    @DisplayName("parseDragCenter reads the element box and defaults it to zero")
    fun parseDragCenterReadsElementBox() {
        val boxed = Browser4WebDriver.parseDragCenter(
            """{"x":10,"y":20,"cssPath":"button#go","inFrame":false,"vw":1280,"vh":900,"w":96.5,"h":32}"""
        )
        assertEquals(96.5, boxed?.width)
        assertEquals(32.0, boxed?.height)

        val unboxed = Browser4WebDriver.parseDragCenter("""{"x":10,"y":20,"cssPath":"button#go"}""")
        assertEquals(0.0, unboxed?.width)
        assertEquals(0.0, unboxed?.height)
    }

    @Test
    @DisplayName("dragCenterJs reports the element box for jitter clamping")
    fun dragCenterJsReportsElementBox() {
        val js = Browser4WebDriver.dragCenterJs()
        assertTrue(js.contains("w: r.width"), "expected the element width: $js")
        assertTrue(js.contains("h: r.height"), "expected the element height: $js")
    }

    // -------------------------------------------------------------------------
    // pointerMoveSteps — the step count shared by mouseMove and the
    // wheel-over-element glide
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("pointerMoveSteps scales with the distance at about one step per 20 px")
    fun pointerMoveStepsScalesWithDistance() {
        assertEquals(7, Browser4WebDriver.pointerMoveSteps(140.0))
        assertEquals(20, Browser4WebDriver.pointerMoveSteps(400.0))
    }

    @Test
    @DisplayName("pointerMoveSteps clamps short hops to 3 and long moves to 30")
    fun pointerMoveStepsClampsTheRange() {
        assertEquals(3, Browser4WebDriver.pointerMoveSteps(0.0))
        assertEquals(3, Browser4WebDriver.pointerMoveSteps(39.0))
        assertEquals(30, Browser4WebDriver.pointerMoveSteps(600.0))
        assertEquals(30, Browser4WebDriver.pointerMoveSteps(100_000.0))
    }

    // -------------------------------------------------------------------------
    // offViewportPointerPlan — the page may only receive in-viewport coordinates
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("an in-viewport move is a plain trail and touches nothing else")
    fun offViewportPointerPlanKeepsAnInsideMoveUnchanged() {
        val plan = Browser4WebDriver.offViewportPointerPlan(200.0, 200.0, 0.0, 0.0, 1280.0, 900.0)

        assertEquals(200.0, plan.trailX)
        assertEquals(200.0, plan.trailY)
        assertNull(plan.exitX)
        assertNull(plan.exitY)
        assertFalse(plan.leavesViewport)
        assertFalse(plan.reenter)
    }

    @Test
    @DisplayName("a move below the viewport trails to the last pixel and exits as one dispatch")
    fun offViewportPointerPlanSplitsAnOffViewportMove() {
        // The coordinate-space scenario: `mousemove 640 1200` on a 1280x900 viewport
        // must make the page see the pointer leave, never `clientY = 1200`.
        val plan = Browser4WebDriver.offViewportPointerPlan(640.0, 1200.0, 0.0, 0.0, 1280.0, 900.0)

        assertEquals(640.0, plan.trailX)
        assertEquals(899.0, plan.trailY)
        assertNull(plan.exitX)
        assertEquals(1200.0, plan.exitY)
        assertTrue(plan.leavesViewport)
    }

    @Test
    @DisplayName("a negative coordinate is snapped clear of the edge's rounding band")
    fun offViewportPointerPlanSnapsNegativeCoordinates() {
        // `-0.6` rounds to `-1`, which Chrome delivers as an in-page coordinate; the
        // exit dispatch must stay unambiguous.
        val plan = Browser4WebDriver.offViewportPointerPlan(-0.6, -20.0, 473.0, 898.0, 1280.0, 900.0)

        assertEquals(0.0, plan.trailX)
        assertEquals(0.0, plan.trailY)
        assertEquals(-Browser4WebDriver.OFF_VIEWPORT_MARGIN_PX, plan.exitX)
        assertEquals(-20.0, plan.exitY)
        assertTrue(plan.leavesViewport)
    }

    @Test
    @DisplayName("a move past the last pixel exits above the viewport instead of landing on it")
    fun offViewportPointerPlanHandlesTheUpperEdge() {
        val plan = Browser4WebDriver.offViewportPointerPlan(1279.6, 899.6, 10.0, 10.0, 1280.0, 900.0)

        assertEquals(1279.0, plan.trailX)
        assertEquals(899.0, plan.trailY)
        assertEquals(1281.0, plan.exitX)
        assertEquals(901.0, plan.exitY)
    }

    @Test
    @DisplayName("exactly half a pixel past the edge already rounds back out of the page")
    fun offViewportPointerPlanSplitsAtTheHalfPixel() {
        // `1279.4` rounds to the last pixel and stays in-page; `1279.5` rounds to
        // `1280` (`w`) — an off-viewport coordinate delivered as an in-page one, the
        // same failure the negative side had.
        val inside = Browser4WebDriver.offViewportPointerPlan(1279.4, 400.0, 10.0, 10.0, 1280.0, 900.0)
        assertEquals(1279.4, inside.trailX)
        assertNull(inside.exitX)
        assertFalse(inside.leavesViewport)

        val outside = Browser4WebDriver.offViewportPointerPlan(1279.5, 400.0, 10.0, 10.0, 1280.0, 900.0)
        assertEquals(1279.0, outside.trailX)
        assertEquals(1281.0, outside.exitX)
        // The other axis is inside, so it is dispatched as the caller asked.
        assertEquals(400.0, outside.trailY)
        assertNull(outside.exitY)

        // A pointer resting exactly on the boundary is outside as well, so the trail
        // back onto the page must be the single re-entry step.
        assertTrue(
            Browser4WebDriver.offViewportPointerPlan(200.0, 200.0, 1279.5, 400.0, 1280.0, 900.0).reenter
        )
    }

    @Test
    @DisplayName("an unknown viewport still keeps the trail out of the negative quadrant")
    fun offViewportPointerPlanWorksWithoutTheViewportSize() {
        val plan = Browser4WebDriver.offViewportPointerPlan(-20.0, 5000.0, 0.0, 0.0, null, null)

        assertEquals(0.0, plan.trailX)
        // Without a viewport height the upper bound is unknown, so a large positive
        // coordinate is not treated as off-viewport.
        assertEquals(5000.0, plan.trailY)
        assertEquals(-20.0, plan.exitX)
        assertNull(plan.exitY)
    }

    @Test
    @DisplayName("a pointer resting off-viewport re-enters in one step")
    fun offViewportPointerPlanReentersFromOutside() {
        // A multi-step trail from (-20, -20) crosses the same rounding band, so the
        // move back onto the page must be a single dispatch.
        val plan = Browser4WebDriver.offViewportPointerPlan(200.0, 200.0, -20.0, -20.0, 1280.0, 900.0)

        assertEquals(200.0, plan.trailX)
        assertEquals(200.0, plan.trailY)
        assertTrue(plan.reenter)
        assertFalse(plan.leavesViewport)

        val afterExit = Browser4WebDriver.offViewportPointerPlan(200.0, 200.0, 640.0, 1200.0, 1280.0, 900.0)
        assertTrue(afterExit.reenter, "the exit dispatch leaves the pointer below the viewport")
    }

    // -------------------------------------------------------------------------
    // mouseMoveAt space conversion — mirrors the base library
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("viewport spaces pass through and document spaces subtract the scroll offset")
    fun viewportPointForSpaceMirrorsTheBaseConversion() {
        for (space in listOf("viewport", "VIEWPORT", " viewport ", "", "client")) {
            assertEquals(120.0 to 240.0, Browser4WebDriver.viewportPointForSpace(120.0, 240.0, space, 30.0, 50.0), space)
            assertFalse(Browser4WebDriver.spaceNeedsScrollOffset(space), space)
        }
        for (space in listOf("document", "Page", " absolute ")) {
            assertEquals(
                -30.0 to 190.0,
                Browser4WebDriver.viewportPointForSpace(0.0, 240.0, space, 30.0, 50.0),
                space
            )
            assertTrue(Browser4WebDriver.spaceNeedsScrollOffset(space), space)
        }
        // An unknown space is the base's to report, so the driver resolves nothing and
        // does not invent a second error message.
        assertNull(Browser4WebDriver.viewportPointForSpace(10.0, 10.0, "device", 0.0, 0.0))
        assertFalse(Browser4WebDriver.spaceNeedsScrollOffset("device"))
    }

    @Test
    @DisplayName("dragCenterJs resolves center, css path, frame residency and viewport")
    fun dragCenterJsContainsResolutionLogic() {
        val js = Browser4WebDriver.dragCenterJs()
        assertTrue(js.contains("getBoundingClientRect"), "expected rect resolution: $js")
        assertTrue(js.contains("CSS.escape"), "expected id escaping: $js")
        assertTrue(js.contains("nth-of-type"), "expected sibling disambiguation: $js")
        assertTrue(
            js.contains("inFrame: inFrame") && js.contains("frameElement"),
            "expected frame detection (including nested frame execution context): $js"
        )
        assertTrue(js.contains("inShadow:") && js.contains("ShadowRoot"), "expected shadow detection: $js")
        assertTrue(js.contains("connected: this.isConnected"), "expected connectivity flag: $js")
        assertTrue(js.contains("cssPath: path.join(' > ')"), "expected css path output: $js")
        assertTrue(js.contains("vw: window.innerWidth"), "expected viewport width output: $js")
        assertTrue(js.contains("vh: window.innerHeight"), "expected viewport height output: $js")
        assertTrue(js.contains("document.elementFromPoint"), "expected the hit test: $js")
    }

    @Test
    @DisplayName("hitTestJs repeats the hit test at the pressed point")
    fun hitTestJsRepeatsTheHitTestAtThePressedPoint() {
        val js = Browser4WebDriver.hitTestJs(center(270.0, 321.0))
        assertTrue(js.contains("querySelector('button#go')"), "expected the element lookup: $js")
        assertTrue(js.contains("document.elementFromPoint(270.0, 321.0)"), "expected the pressed point: $js")
        assertTrue(js.contains("el.contains(at)"), "expected the containment fallback: $js")

        val quoted = Browser4WebDriver.hitTestJs(
            Browser4WebDriver.DragCenter(1.0, 2.0, "div[data-x='a']", false, 0, 0)
        )
        assertTrue(
            quoted.contains("""querySelector('div[data-x=\'a\']')"""),
            "expected the CSS path to be escaped for the JS literal: $quoted"
        )
    }

    // -------------------------------------------------------------------------
    // Trusted clicks (CDP input instead of synthetic DOM events)
    // -------------------------------------------------------------------------

    private fun center(x: Double, y: Double, inFrame: Boolean = false, hit: Boolean = true) =
        Browser4WebDriver.DragCenter(x, y, "button#go", inFrame, 1280, 900, hit = hit)

    @Test
    @DisplayName("canClickWithTrustedInput accepts an unobstructed main-frame element")
    fun canClickWithTrustedInputAcceptsUnobstructedElement() {
        assertTrue(Browser4WebDriver.canClickWithTrustedInput(center(10.0, 20.0)))
    }

    @Test
    @DisplayName("canClickWithTrustedInput rejects unresolvable, frame-resident and occluded targets")
    fun canClickWithTrustedInputRejectsUnusableTargets() {
        assertFalse(Browser4WebDriver.canClickWithTrustedInput(null), "an unresolved element cannot be clicked")
        assertFalse(
            Browser4WebDriver.canClickWithTrustedInput(center(10.0, 20.0, inFrame = true)),
            "frame coordinates are not main-frame viewport coordinates",
        )
        assertFalse(
            Browser4WebDriver.canClickWithTrustedInput(center(10.0, 20.0, hit = false)),
            "a trusted click on an occluded point would hit whatever is on top",
        )
    }

    @Test
    @DisplayName("parseDragCenter reports whether the element is hit at its center")
    fun parseDragCenterReadsHitTest() {
        val hit = Browser4WebDriver.parseDragCenter("""{"x":1,"y":2,"cssPath":"button#go","hit":true}""")
        assertTrue(hit?.hit == true, "expected hit=true, got $hit")

        val missed = Browser4WebDriver.parseDragCenter("""{"x":1,"y":2,"cssPath":"button#go","hit":false}""")
        assertTrue(missed?.hit == false, "expected hit=false, got $missed")

        val unreported = Browser4WebDriver.parseDragCenter("""{"x":1,"y":2,"cssPath":"button#go"}""")
        assertTrue(unreported?.hit == false, "an old payload without a hit test must not be clickable: $unreported")
    }

    @Test
    @DisplayName("the trusted-click probe is installed hidden and removed again")
    fun trustedClickProbeIsHiddenAndRemoved() {
        val install = Browser4WebDriver.trustedClickProbeInstallJs()
        assertTrue(install.contains("Object.defineProperty"), "expected defineProperty: $install")
        assertTrue(install.contains("enumerable: false"), "the probe must be hidden from window enumeration: $install")
        assertTrue(install.contains("addEventListener"), "expected capture-phase listeners: $install")
        assertTrue(install.contains("event.isTrusted"), "expected the trust flag: $install")

        val read = Browser4WebDriver.trustedClickProbeReadJs()
        assertTrue(read.contains("removeEventListener"), "the probe must remove its listeners: $read")
        assertTrue(read.contains("'trusted'"), "expected the trusted outcome: $read")
        assertTrue(read.contains("'none'"), "expected the not-delivered outcome: $read")
        assertTrue(read.contains("'missing'"), "expected the tampered outcome: $read")
    }

    @Test
    @DisplayName("buildDragSequenceScript is a CDP-compatible function declaration")
    fun buildDragSequenceScriptIsFunctionDeclaration() {
        val script = Browser4WebDriver.buildDragSequenceScript(
            targetCssPath = "div#target",
            sourceX = 1.0,
            sourceY = 1.0,
            targetX = 1.0,
            targetY = 1.0,
            delays = listOf(1L, 1L, 1L, 1L),
        )
        // Runtime.callFunctionOn rejects expressions (IIFEs) with
        // "Given expression does not evaluate to a function".
        assertTrue(script.trimStart().startsWith("async function() {"), "expected function declaration: $script")
        assertFalse(script.contains("(async () =>"), "must not use an IIFE: $script")
    }

    @Test
    @DisplayName("buildDragSequenceScript fires the full lifecycle in order")
    fun buildDragSequenceScriptFiresFullLifecycleInOrder() {
        val script = Browser4WebDriver.buildDragSequenceScript(
            targetCssPath = "div#target",
            sourceX = 10.0,
            sourceY = 20.0,
            targetX = 30.0,
            targetY = 40.0,
            delays = listOf(150L, 200L, 250L, 180L),
        )
        val dragstart = script.indexOf("'dragstart'")
        val dragenter = script.indexOf("'dragenter'")
        val dragover = script.indexOf("'dragover'")
        val drop = script.indexOf("'drop'")
        val dragend = script.indexOf("'dragend'")
        assertTrue(dragstart in 0 until dragenter, "dragstart must precede dragenter")
        assertTrue(dragenter in 0 until dragover, "dragenter must precede dragover")
        assertTrue(dragover in 0 until drop, "dragover must precede drop")
        assertTrue(drop in 0 until dragend, "drop must precede dragend")
    }

    @Test
    @DisplayName("buildDragSequenceScript embeds randomized delays and the resolved target point")
    fun buildDragSequenceScriptEmbedsRandomizedDelays() {
        val delays = listOf(111L, 222L, 333L, 444L)
        val script = Browser4WebDriver.buildDragSequenceScript(
            targetCssPath = "div#target",
            sourceX = 10.5,
            sourceY = 20.25,
            targetX = 30.75,
            targetY = 40.0,
            delays = delays,
        )
        delays.forEach { delay ->
            assertTrue(script.contains("sleep($delay)"), "expected embedded delay $delay: $script")
        }
        // The resolved (jittered) target point is the default drop point for
        // the center mode and feeds the elementFromPoint occlusion pre-check.
        assertTrue(script.contains("var dropX = 30.75"), "expected embedded target x: $script")
        assertTrue(script.contains("var dropY = 40.0"), "expected embedded target y: $script")
        assertTrue(script.contains("elementFromPoint(dropX, dropY)"), "expected pre-check on the drop point: $script")
        // Center drops carry the rect branch too, but its guard is statically
        // false, so the drop point is never re-derived from the rect.
        assertTrue(
            script.contains("if (\"center\" === 'top' || \"center\" === 'bottom')"),
            "center drops must not re-derive the point from the rect: $script"
        )
    }

    @Test
    @DisplayName("buildDragSequenceScript pins top/bottom drops to the live rect edge region")
    fun buildDragSequenceScriptPinsEdgeDrops() {
        val base = listOf("top", "bottom")
        base.forEach { position ->
            val script = Browser4WebDriver.buildDragSequenceScript(
                targetCssPath = "div#target",
                sourceX = 1.0,
                sourceY = 1.0,
                targetX = 30.0,
                targetY = 40.0,
                delays = List(6) { it.toLong() + 1 },
                dropPosition = position,
            )
            assertTrue(
                script.contains("if (\"$position\" === 'top' || \"$position\" === 'bottom')"),
                "expected the edge-region branch to be selected for '$position': $script"
            )
            assertTrue(
                script.contains("dropY = \"$position\" === 'bottom' ? targetRect.bottom - 2 : targetRect.top + 2"),
                "expected an edge-region drop point for '$position': $script"
            )
            assertTrue(script.contains("if (targetRect.height > 4)"), "expected a degenerate-size guard: $script")
        }
    }

    @Test
    @DisplayName("buildDragSequenceScript sweeps dragover events only for positioned drops")
    fun buildDragSequenceScriptSweepsOnlyWhenPositioned() {
        val center = Browser4WebDriver.buildDragSequenceScript(
            targetCssPath = "div#target",
            sourceX = 1.0,
            sourceY = 1.0,
            targetX = 1.0,
            targetY = 1.0,
            delays = listOf(1L, 2L, 3L, 4L),
            dropPosition = "center",
        )
        val bottom = Browser4WebDriver.buildDragSequenceScript(
            targetCssPath = "div#target",
            sourceX = 1.0,
            sourceY = 1.0,
            targetX = 1.0,
            targetY = 1.0,
            delays = listOf(1L, 2L, 3L, 4L, 5L, 6L),
            dropPosition = "bottom",
        )
        fun dragoverCount(script: String): Int =
            Regex("'dragover'").findAll(script).count()
        assertEquals(1, dragoverCount(center), "center drops keep the legacy single dragover: $center")
        // The sweep step table is emitted once and loops at runtime, so the
        // positioned script textually carries 2 dragover dispatches which run
        // as 2 sweep events + the final dragover = 3 runtime events.
        assertEquals(2, dragoverCount(bottom), "positioned drops sweep two dragover events before the final one: $bottom")
        assertTrue(bottom.contains("sweep"), "expected the sweep step table: $bottom")
        assertTrue(bottom.contains("delay: 3") && bottom.contains("delay: 4"), "expected per-sweep-step delays: $bottom")
        assertTrue(bottom.contains("sleep(5)") && bottom.contains("sleep(6)"), "expected final dragover/drop delays: $bottom")
    }

    @Test
    @DisplayName("buildDragSequenceScript requires 6 delays for positioned drops")
    fun buildDragSequenceScriptRequiresSixDelaysWhenPositioned() {
        assertThrows(IllegalArgumentException::class.java) {
            Browser4WebDriver.buildDragSequenceScript(
                targetCssPath = "div#target",
                sourceX = 1.0,
                sourceY = 1.0,
                targetX = 1.0,
                targetY = 1.0,
                delays = listOf(1L, 2L, 3L, 4L),
                dropPosition = "top",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            Browser4WebDriver.buildDragSequenceScript(
                targetCssPath = "div#target",
                sourceX = 1.0,
                sourceY = 1.0,
                targetX = 1.0,
                targetY = 1.0,
                delays = List(6) { 1L },
                dropPosition = "center",
            )
        }
    }

    @Test
    @DisplayName("parseDragPositionReport renders the resulting DOM placement")
    fun parseDragPositionReportRendersPlacement() {
        assertEquals(
            "Dropped li#priorityHigh as child 4 of 4 in ul#priorityList",
            Browser4WebDriver.parseDragPositionReport(
                """{"ok":true,"tag":"li","id":"priorityHigh","parentTag":"ul","parentId":"priorityList","index":3,"total":4}"""
            )
        )
        assertEquals(
            "Dropped li as child 1 of 2 in ul",
            Browser4WebDriver.parseDragPositionReport(
                """{"ok":true,"tag":"li","id":"","parentTag":"ul","parentId":"","index":0,"total":2}"""
            )
        )
        assertNull(Browser4WebDriver.parseDragPositionReport("""{"ok":false}"""))
        assertNull(Browser4WebDriver.parseDragPositionReport("""{"ok":true,"tag":"li","id":"","parentTag":"ul","parentId":"","index":4,"total":4}"""))
        assertNull(Browser4WebDriver.parseDragPositionReport(null))
        assertNull(Browser4WebDriver.parseDragPositionReport("not-json"))
    }

    @Test
    @DisplayName("dragPositionReportJs resolves tag, id and sibling placement")
    fun dragPositionReportJsContainsPlacementLogic() {
        val js = Browser4WebDriver.dragPositionReportJs()
        assertTrue(js.contains("this.tagName.toLowerCase()"), "expected tag resolution: $js")
        assertTrue(js.contains("kids.indexOf(this)"), "expected child index resolution: $js")
    }

    @Test
    @DisplayName("DragDropPosition.from normalizes case and rejects unknown values")
    fun dragPositionFromValidatesValues() {
        assertEquals("center", Browser4WebDriver.DragDropPosition.from("center").key)
        assertEquals("top", Browser4WebDriver.DragDropPosition.from("TOP").key)
        assertEquals("bottom", Browser4WebDriver.DragDropPosition.from(" bottom ").key)
        val thrown = assertThrows(IllegalArgumentException::class.java) {
            Browser4WebDriver.DragDropPosition.from("middle")
        }
        assertTrue(thrown.message.orEmpty().contains("middle"), "expected the offending value in the message")
    }

    @Test
    @DisplayName("buildDragSequenceScript guards against occluded or moved targets")
    fun buildDragSequenceScriptGuardsOcclusion() {
        val script = Browser4WebDriver.buildDragSequenceScript(
            targetCssPath = "div#target",
            sourceX = 1.0,
            sourceY = 1.0,
            targetX = 1.0,
            targetY = 1.0,
            delays = listOf(1L, 1L, 1L, 1L),
        )
        assertTrue(script.contains("b.contains(a)"), "expected containment check: $script")
        assertFalse(script.contains("a.contains(b)"), "ancestor hits must not count as related: $script")
        assertTrue(script.contains("occluded or moved"), "expected occlusion error message: $script")
        assertTrue(
            script.contains("no longer connected to the document at drag time"),
            "expected not-found-at-drag-time guard: $script"
        )
        assertTrue(
            script.contains("no longer resolves to the same node"),
            "expected CSS-path drift guard: $script"
        )
        val marked = Browser4WebDriver.buildDragSequenceScript(
            targetCssPath = "#drag-list > li:nth-of-type(2)",
            sourceX = 10.0, sourceY = 10.0, targetX = 20.0, targetY = 20.0,
            delays = listOf(120L, 140L, 160L, 180L),
            targetToken = "b4d-test-token"
        )
        assertTrue(marked.contains("\"b4d-test-token\""), "expected marker token embedded: $marked")
        assertTrue(marked.contains("__b4DragTargetToken"), "expected marker guard: $marked")
    }

    @Test
    @DisplayName("buildDragSequenceScript JSON-escapes the target css path")
    fun buildDragSequenceScriptJsonEscapesCssPath() {
        val script = Browser4WebDriver.buildDragSequenceScript(
            targetCssPath = "div#it's",
            sourceX = 1.0,
            sourceY = 1.0,
            targetX = 1.0,
            targetY = 1.0,
            delays = listOf(1L, 1L, 1L, 1L),
        )
        // The css path must be embedded as a JSON string literal so quotes are safe.
        assertTrue(script.contains("""document.querySelector("div#it's")"""), "expected JSON-quoted path: $script")
    }

    @Test
    @DisplayName("dragScriptErrorMessage reports success, script and page failures")
    fun dragScriptErrorMessageReportsFailures() {
        assertNull(Browser4WebDriver.dragScriptErrorMessage("""{"ok":true}"""))
        assertEquals(
            "Target element is occluded or moved",
            Browser4WebDriver.dragScriptErrorMessage("""{"ok":false,"error":"Target element is occluded or moved"}""")
        )
        assertEquals("Unknown drag failure", Browser4WebDriver.dragScriptErrorMessage("""{"ok":false}"""))
        assertEquals("Failed to execute drag script", Browser4WebDriver.dragScriptErrorMessage(42))
        assertEquals("Failed to execute drag script", Browser4WebDriver.dragScriptErrorMessage(null))
    }

    @Test
    @DisplayName("dialog acknowledgement preserves later queued dialogs")
    fun dialogAcknowledgementPreservesLaterDialogs() = runBlocking {
        val driver = dialogDriver()
        val first = DialogEvent("first", "alert", "about:blank", "", false)
        val second = DialogEvent("second", "alert", "about:blank", "", false)
        pendingDialogs(driver).addAll(listOf(first, second))

        driver.dialogDismiss()

        assertSame(second, driver.dialogHandler.peekPendingDialog())
    }

    @Test
    @DisplayName("failed CDP dialog action keeps the pending dialog")
    fun failedDialogActionKeepsPendingDialog() = runBlocking {
        val protocol = mock<BrowserProtocol>()
        val driver = dialogDriver(protocol)
        val pending = DialogEvent("pending", "alert", "about:blank", "", false)
        pendingDialogs(driver).add(pending)
        val failure = IllegalStateException("CDP failed")
        wheneverBlocking { protocol.handleJavaScriptDialog(true, null) }.thenThrow(failure)

        val thrown = runCatching { driver.dialogAccept(null) }.exceptionOrNull()

        assertSame(failure, thrown)
        assertSame(pending, driver.dialogHandler.peekPendingDialog())
    }

    @Test
    @DisplayName("networkRoute rejects routes with no action (neither abort nor body)")
    fun networkRouteRequiresAnAction() = runBlocking {
        val driver = dialogDriver()
        val thrown = runCatching { driver.networkRoute("**/api/*") }.exceptionOrNull()
        assertTrue(
            thrown is IllegalArgumentException && thrown.message.orEmpty().contains("abort or --body"),
            "expected an action requirement error, got: $thrown"
        )
    }

    @Test
    @DisplayName("networkRoute rejects blank URL patterns")
    fun networkRouteRejectsBlankPattern() = runBlocking {
        val driver = dialogDriver()
        val thrown = runCatching { driver.networkRoute("   ", abort = true) }.exceptionOrNull()
        assertTrue(
            thrown is IllegalArgumentException && thrown.message.orEmpty().contains("non-blank"),
            "expected a blank-pattern error, got: $thrown"
        )
    }

    // -------------------------------------------------------------------------
    // Capture annotations (vi and the normalizedURI link)
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("viDataStatusJs short-circuits a document that already has vi data")
    fun viDataStatusJsShortCircuitsOnComputedData() {
        val js = Browser4WebDriver.viDataStatusJs()

        val computeIndex = js.indexOf("u.compute()")
        val staleIndex = js.indexOf("u.isLayoutStale")
        assertTrue(
            staleIndex >= 0 && computeIndex > staleIndex,
            "the staleness check must run before the document is computed: $js"
        )
        val shortCircuitIndex = js.indexOf("u._viDataComputed !== true")
        assertTrue(
            shortCircuitIndex in 0 until computeIndex,
            "a runtime without isLayoutStale() must skip an already annotated document: $js"
        )
        assertTrue(
            js.contains("status = '${Browser4WebDriver.VI_DATA_COMPUTED}'"),
            "the short circuit must report the computed status: $js"
        )
    }

    @Test
    @DisplayName("viDataStatusJs reports a tab without the Browser4 runtime")
    fun viDataStatusJsReportsMissingRuntime() {
        val js = Browser4WebDriver.viDataStatusJs()

        assertTrue(
            js.contains("window.__pulsar_utils__"),
            "the runtime must be read defensively so a missing one does not throw: $js"
        )
        assertTrue(
            js.contains("typeof u.getAnnotatedHTML !== 'function'"),
            "a runtime without the annotated serializer must not be computed for: $js"
        )
        assertTrue(
            js.contains("'${Browser4WebDriver.VI_DATA_UNAVAILABLE}'"),
            "the missing runtime must report the unavailable status: $js"
        )
    }

    @Test
    @DisplayName("viDataStatusJs leaves a document without a body alone")
    fun viDataStatusJsSkipsDocumentsWithoutBody() {
        val js = Browser4WebDriver.viDataStatusJs()

        assertTrue(
            js.contains("!document.body || !document.body.firstChild"),
            "compute() no-ops without a body, so it must not be called: $js"
        )
        assertTrue(
            js.contains("'${Browser4WebDriver.VI_DATA_NOT_READY}'"),
            "a bodyless document must report the not-ready status: $js"
        )
    }

    @Test
    @DisplayName("viDataStatusJs reports a runtime that produced no vi data")
    fun viDataStatusJsReportsFailure() {
        val js = Browser4WebDriver.viDataStatusJs()

        assertTrue(
            js.contains("try { u.compute(); } catch (e)"),
            "a compute failure must not escape into the serialization path: $js"
        )
        assertTrue(
            js.contains(
                "u._viDataComputed === true ? '${Browser4WebDriver.VI_DATA_COMPUTED}' " +
                    ": '${Browser4WebDriver.VI_DATA_FAILED}'"
            ),
            "the flag must be verified after computing, not assumed: $js"
        )
    }

    @Test
    @DisplayName("viDataStatusJs reports the stored page URL and the live document URL")
    fun viDataStatusJsReportsLinkAndDocumentUrl() {
        val js = Browser4WebDriver.viDataStatusJs()

        assertTrue(js.contains("u._captureMetaLinks"), "the stored capture links must be read: $js")
        assertTrue(
            js.contains("'${Browser4WebDriver.CAPTURE_META_LINK_REL}'"),
            "the normalizedURI link must be the one reported: $js"
        )
        assertTrue(js.contains("document.URL"), "the live document URL must be reported: $js")
        // The three fields travel inside one JS string joined by the separator,
        // spelled as an escape so the generated source stays plain ASCII.
        val separatorEscape = Browser4WebDriver.fieldSeparatorJsEscape
        assertTrue(
            js.contains("'$separatorEscape'"),
            "the fields must be joined by the '$separatorEscape' escape: $js"
        )
        assertTrue(
            !js.contains(Browser4WebDriver.VI_DATA_FIELD_SEPARATOR),
            "the raw control character must not be emitted into the JS source: $js"
        )
    }

    @Test
    @DisplayName("the field separator escape matches the parsed separator")
    fun fieldSeparatorEscapeMatchesParsedSeparator() {
        assertEquals("\u0001", Browser4WebDriver.VI_DATA_FIELD_SEPARATOR)
        assertEquals("\\u0001", Browser4WebDriver.fieldSeparatorJsEscape)
    }

    @Test
    @DisplayName("parseViDataProbe splits the status, the stored link and the document URL")
    fun parseViDataProbeSplitsFields() {
        val probe = Browser4WebDriver.parseViDataProbe(
            "computed\u0001https://example.com/\u0001https://example.com/?th=1"
        )

        assertEquals("computed", probe?.status)
        assertEquals("https://example.com/", probe?.storedUri)
        assertEquals("https://example.com/?th=1", probe?.documentUrl)
    }

    @Test
    @DisplayName("parseViDataProbe keeps a blank link for an unannotated document")
    fun parseViDataProbeKeepsBlankLink() {
        val probe = Browser4WebDriver.parseViDataProbe("unavailable\u0001\u0001about:blank")

        assertEquals("unavailable", probe?.status)
        assertEquals("", probe?.storedUri)
        assertEquals("about:blank", probe?.documentUrl)
    }

    @Test
    @DisplayName("parseViDataProbe rejects unexpected evaluation results")
    fun parseViDataProbeRejectsUnexpectedResults() {
        assertNull(Browser4WebDriver.parseViDataProbe(null), "null is not a probe")
        assertNull(Browser4WebDriver.parseViDataProbe(42), "a number is not a probe")
        assertNull(Browser4WebDriver.parseViDataProbe("computed"), "a missing separator is not a probe")
        assertNull(
            Browser4WebDriver.parseViDataProbe("computed\u0001a\u0001b\u0001c"),
            "extra fields mean the result was not produced by the probe"
        )
    }

    @Test
    @DisplayName("storeCaptureMetaLinkJs writes the normalized URI without dropping other links")
    fun storeCaptureMetaLinkJsMergesTheLink() {
        val js = Browser4WebDriver.storeCaptureMetaLinkJs("https://example.com/a'b")

        assertTrue(
            js.contains("u._captureMetaLinks = u._captureMetaLinks || {}"),
            "existing capture links must be preserved: $js"
        )
        assertTrue(
            js.contains("""u._captureMetaLinks['normalizedURI'] = 'https://example.com/a\'b'"""),
            "the URL must be stored escaped under the normalizedURI rel: $js"
        )
    }

    @Test
    @DisplayName("a vi failure is reported once per document URL")
    fun viFailureIsReportedOncePerDocument() {
        assertTrue(
            Browser4WebDriver.shouldReportViFailure(null, "https://example.com/"),
            "the first failure on a document must be reported"
        )
        assertFalse(
            Browser4WebDriver.shouldReportViFailure("https://example.com/", "https://example.com/"),
            "a repeated read of the same failing document must stay quiet"
        )
        assertTrue(
            Browser4WebDriver.shouldReportViFailure("https://example.com/", "https://example.com/other"),
            "a failure on another document must be reported"
        )
    }

    @Test
    @DisplayName("vi statuses are distinct non-blank tokens")
    fun viStatusesAreDistinct() {
        val statuses = setOf(
            Browser4WebDriver.VI_DATA_COMPUTED,
            Browser4WebDriver.VI_DATA_NOT_READY,
            Browser4WebDriver.VI_DATA_UNAVAILABLE,
            Browser4WebDriver.VI_DATA_FAILED,
        )

        assertEquals(4, statuses.size, "the statuses must be distinguishable")
        assertTrue(statuses.none { it.isBlank() }, "statuses must not be blank: $statuses")
    }

    @Test
    @DisplayName("pointerDispatchFor interpolates when the plan has no waypoints")
    fun pointerDispatchForInterpolatesWithoutWaypoints() {
        val dispatch = pointerDispatchFor(120.0, 80.0, PointerMovePlan(steps = 7, delayMillis = 9))
        assertEquals(PointerDispatch.Interpolate(120.0, 80.0, 7, 9), dispatch)
    }

    @Test
    @DisplayName("pointerDispatchFor walks the waypoints verbatim")
    fun pointerDispatchForWalksWaypointsVerbatim() {
        val waypoints = listOf(
            MoveWaypoint(10.0, 20.0, 3),
            MoveWaypoint(40.0, 60.0, 5),
            MoveWaypoint(90.0, 100.0, 0),
        )
        // `steps`/`delayMillis` are ignored once waypoints exist: the planned trajectory, with
        // its overshoot and variable pacing, has to reach the page unchanged and in order.
        val dispatch = pointerDispatchFor(
            90.0,
            100.0,
            PointerMovePlan(steps = 2, delayMillis = 50, waypoints = waypoints),
        )
        assertEquals(PointerDispatch.Waypoints(waypoints), dispatch)
    }

    private fun dialogDriver(protocol: BrowserProtocol = mock()): Browser4WebDriver {
        val browser = mock<PulsarBrowser>()
        whenever(browser.settings).thenReturn(BrowserSettings())
        return Browser4WebDriver("test", BrowserTab(), protocol, browser)
    }
    @Suppress("UNCHECKED_CAST")
    private fun pendingDialogs(driver: Browser4WebDriver): Queue<DialogEvent> {
        val field = driver.dialogHandler.javaClass.getDeclaredField("pendingDialogs")
        field.isAccessible = true
        return field.get(driver.dialogHandler) as Queue<DialogEvent>
    }

    // -------------------------------------------------------------------------
    // resolveSettleBudget — the DOM-quiet budget that replaced the fixed 1 s sleep
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("settle budget defaults to 1 s when nothing is configured")
    fun settleBudgetDefaultsToOneSecond() {
        assertEquals(1_000L, Browser4WebDriver.resolveSettleBudget(null, null))
        assertEquals(1_000L, Browser4WebDriver.resolveSettleBudget("", ""))
        assertEquals(1_000L, Browser4WebDriver.resolveSettleBudget("not-a-number", null))
    }

    @Test
    @DisplayName("settle budget comes from the system property first, then the environment")
    fun settleBudgetPrefersPropertyOverEnvironment() {
        assertEquals(300L, Browser4WebDriver.resolveSettleBudget("300", "900"))
        assertEquals(250L, Browser4WebDriver.resolveSettleBudget(null, "250"))
        // A malformed property falls back to the environment, not to the default.
        assertEquals(250L, Browser4WebDriver.resolveSettleBudget("oops", "250"))
    }

    @Test
    @DisplayName("settle budget accepts 0 (wait disabled) and rejects negatives")
    fun settleBudgetAcceptsZeroAndRejectsNegatives() {
        assertEquals(0L, Browser4WebDriver.resolveSettleBudget("0", null))
        assertEquals(1_000L, Browser4WebDriver.resolveSettleBudget("-5", null))
    }

    // -------------------------------------------------------------------------
    // Selector accuracy — locator generation, hit-test classification, ref state
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("generateLocatorJs prefers stable anchors, filters dynamic classes and validates uniqueness")
    fun generateLocatorJsContainsStableAnchorPolicy() {
        val js = Browser4WebDriver.generateLocatorJs()
        assertTrue(js.contains("CSS.escape"), "generated ids/classes must be CSS-escaped")
        assertTrue(js.contains("data-testid"), "data-testid must be an anchor")
        assertTrue(js.contains("aria-label"), "aria-label must be an anchor")
        assertTrue(js.contains("getAttribute('name')"), "name must be an anchor")
        assertTrue(js.contains("querySelectorAll(candidate).length"), "result must be validated as unique")
        assertTrue(js.contains("isDynamicId"), "dynamic ids must be filtered")
        assertTrue(js.contains("isStableClass"), "dynamic/utility classes must be filtered")
        assertTrue(js.contains("(css|sc|jsx|emotion|styled|svelte)-"), "CSS-in-JS prefixes must be filtered")
        assertTrue(js.contains(":nth-of-type('"), "positional fallback must still know nth-of-type")
        assertTrue(js.contains("shadow root"), "shadow-root elements must be rejected with a hint")
        assertTrue(js.contains("inside an iframe"), "iframe elements must be rejected with a hint")
        assertTrue(js.contains("unique"), "non-unique results must fail")
    }

    @Test
    @DisplayName("generatedLocatorOrThrow returns the locator or surfaces the page-side reason")
    fun generatedLocatorParsing() {
        assertEquals(
            "#cards > div.card:nth-of-type(2) > button.buy",
            Browser4WebDriver.generatedLocatorOrThrow(
                """{"ok":true,"locator":"#cards > div.card:nth-of-type(2) > button.buy"}"""
            )
        )
        val shadow = assertThrows(WebDriverException::class.java) {
            Browser4WebDriver.generatedLocatorOrThrow(
                """{"ok":false,"code":"shadow-dom","message":"Element is inside a shadow root."}"""
            )
        }
        assertTrue(shadow.message.orEmpty().contains("shadow root"), shadow.message)
        val missing = assertThrows(WebDriverException::class.java) {
            Browser4WebDriver.generatedLocatorOrThrow(null)
        }
        assertTrue(missing.message.orEmpty().contains("could not be resolved"), missing.message)
    }

    @Test
    @DisplayName("parseHitTestOutcome distinguishes hit, miss, missing and invalid selector")
    fun hitTestOutcomeClassification() {
        assertEquals(Browser4WebDriverParsers.HitTestOutcome.HIT, Browser4WebDriverParsers.parseHitTestOutcome("hit"))
        assertEquals(Browser4WebDriverParsers.HitTestOutcome.MISS, Browser4WebDriverParsers.parseHitTestOutcome("miss"))
        assertEquals(
            Browser4WebDriverParsers.HitTestOutcome.NO_ELEMENT,
            Browser4WebDriverParsers.parseHitTestOutcome("no-element")
        )
        assertEquals(
            Browser4WebDriverParsers.HitTestOutcome.INVALID_SELECTOR,
            Browser4WebDriverParsers.parseHitTestOutcome("invalid-selector: SyntaxError")
        )
        assertEquals(Browser4WebDriverParsers.HitTestOutcome.MISS, Browser4WebDriverParsers.parseHitTestOutcome(null))
    }

    @Test
    @DisplayName("parseDragCenter reads connectivity and shadow flags")
    fun parseDragCenterReadsConnectivityAndShadow() {
        val disconnected = Browser4WebDriver.parseDragCenter(
            """{"x":1,"y":2,"cssPath":"button#go","connected":false}"""
        )
        assertEquals(false, disconnected?.connected)
        val shadow = Browser4WebDriver.parseDragCenter(
            """{"x":1,"y":2,"cssPath":"button#go","inShadow":true,"connected":true}"""
        )
        assertEquals(true, shadow?.inShadow)
        val defaults = Browser4WebDriver.parseDragCenter("""{"x":1,"y":2,"cssPath":"button#go"}""")
        assertEquals(true, defaults?.connected)
        assertEquals(false, defaults?.inShadow)
    }
}
