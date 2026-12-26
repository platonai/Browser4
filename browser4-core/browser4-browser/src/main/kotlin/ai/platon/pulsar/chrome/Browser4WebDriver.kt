package ai.platon.pulsar.chrome

import ai.platon.browser4.behavior.BrowserBehavior
import ai.platon.browser4.behavior.humanization.ClickPointRequest
import ai.platon.browser4.behavior.humanization.DelaySource
import ai.platon.browser4.behavior.humanization.DragRequest
import ai.platon.browser4.behavior.humanization.IdleMoveRequest
import ai.platon.browser4.behavior.humanization.InteractionHumanizer
import ai.platon.browser4.behavior.humanization.PointerMovePlan
import ai.platon.browser4.behavior.humanization.PointerMoveRequest
import ai.platon.browser4.behavior.stealth.BrowserStealthProvider
import ai.platon.browser4.behavior.stealth.StealthSessionContext
import ai.platon.browser4.common.B4Constants
import ai.platon.cdt.kt.protocol.events.log.EntryAdded
import ai.platon.cdt.kt.protocol.support.types.EventListener
import ai.platon.cdt.kt.protocol.types.console.ConsoleMessageSource
import ai.platon.cdt.kt.protocol.types.log.LogEntry
import ai.platon.cdt.kt.protocol.types.log.LogEntryLevel
import ai.platon.cdt.kt.protocol.types.log.LogEntrySource
import ai.platon.cdt.kt.protocol.types.page.CaptureScreenshotFormat
import ai.platon.pulsar.api.BrowserProtocol
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.BrowserUseState
import ai.platon.pulsar.api.model.IllegalWebDriverStateException
import ai.platon.pulsar.api.model.JsEvaluation
import ai.platon.pulsar.api.model.NavigateEntry
import ai.platon.pulsar.api.model.PageTarget
import ai.platon.pulsar.api.model.SnapshotOptions
import ai.platon.pulsar.api.model.WebDriverException
import ai.platon.pulsar.chrome.network.HarContentMode
import ai.platon.pulsar.chrome.network.MainDocumentResponse
import ai.platon.pulsar.chrome.network.NetworkObserver
import ai.platon.pulsar.chrome.network.RobustRPC
import ai.platon.pulsar.chrome.network.RouteManager
import ai.platon.pulsar.chrome.network.TrackedNetworkRequest
import ai.platon.pulsar.chrome.protocol.Keyboard
import ai.platon.pulsar.chrome.protocol.Mouse
import ai.platon.pulsar.chrome.protocol.util.withNodeObjectId
import ai.platon.pulsar.chrome.util.ChromeDriverException
import ai.platon.pulsar.chrome.util.ChromeIOException
import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.common.math.geometric.RectD
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import ai.platon.pulsar.common.urls.URLUtils
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.random.Random
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Browser4-specific extension of [PulsarWebDriver].
 *
 * This class is the extension point for all browser4-specific features, bug fixes,
 * and new requirements that go beyond the core functionality provided by
 * [ai.platon.pulsar.chrome.PulsarWebDriver] from the `pulsar-browser` library.
 *
 * ## Relationship to pulsar-browser
 *
 * `pulsar-browser:4.11.2` was extracted from `browser4-browser` as a standalone
 * library to simplify this repository and reduce build time.  All types previously
 * in `ai.platon.browser4.*` now live in `ai.platon.pulsar.*` within that library.
 *
 * This class extends [PulsarWebDriver] directly. Everything else in the
 * `browser4-browser` module is either provided by the `pulsar-browser`
 * dependency or lives in a small collaborator type in this package:
 *
 * - [Browser4WebDriverScripts] — the JavaScript snippets the driver evaluates;
 * - [Browser4WebDriverParsers] — the conversions applied to values coming back
 *   from CDP, and the user-facing error messages built from them;
 * - [Browser4WebDriverStorage] — the data carriers for storage snapshots.
 * - [ConsoleMessageBuffer] / [NetworkObserver] — the stateful log and network
 *   observers the driver installs on the tab.
 *
 * The static helpers formerly declared on this class are kept as thin
 * delegations in the companion object below, so existing call sites documented
 * as `Browser4WebDriver.xxx(...)` continue to work unchanged.
 *
 * ## Extension guide
 *
 * All further extensions should use [executeCdpCommand] to implement new
 * functionality.  This method provides low-level access to the Chrome DevTools
 * Protocol without coupling extension code to internal implementation details:
 *
 * ```kotlin
 * // Example: custom CDP command
 * val result = executeCdpCommand(
 *     "Page.captureScreenshot",
 *     mapOf("format" to "png", "fromSurface" to true)
 * )
 * ```
 *
 * [executeCdpCommand] delegates to [BrowserProtocol.executeCdpCommand] through
 * the robust RPC layer, giving callers the same retry / error-handling
 * guarantees as every other driver operation.
 *
 * @see PulsarWebDriver
 * @see executeCdpCommand
 */
/**
 * [BrowserProtocol] decorator that suppresses the page-world stealth payload
 * when Browser4's stealth layer does not apply to the session.
 *
 * The decision is made by the active stealth provider
 * ([BrowserStealthProvider.baselinePageWorldScriptsEnabled]): the default edition turns the
 * layer off when [B4Constants.STEALTH_ENABLED] is off **or** the session runs on a
 * fingerprint-browser channel ([B4Constants.BROWSER_CHANNEL_EGO_LITE] or
 * [B4Constants.BROWSER_CHANNEL_CLOAK_BROWSER]) — those browsers own their fingerprint and
 * their own anti-detection behaviour, so Browser4 must not stack its patches on top.
 *
 * The only production call site of
 * [BrowserProtocol.addScriptToEvaluateOnNewDocument] in the base library is the
 * registration of the page-world stealth bundle
 * (`PulsarWebDriver.registerPageWorldScript`). When the provider suppresses it, that
 * call is turned into a no-op returning a synthetic identifier — the base
 * stores it in `pageWorldScriptId` but never removes it, so any non-null
 * string is valid. Every other method (the isolated-world runtime injection
 * goes through `Page.createIsolatedWorld` + `Runtime.evaluate`, not here) is
 * delegated unchanged, so human-like input and the Browser4 runtime keep
 * working.
 */
internal class StealthAwareBrowserProtocol(
    private val delegate: BrowserProtocol,
    private val baselinePageWorldScriptsEnabled: Boolean,
) : BrowserProtocol by delegate {
    override suspend fun addScriptToEvaluateOnNewDocument(script: String): String {
        if (!baselinePageWorldScriptsEnabled) {
            return STEALTH_DISABLED_SCRIPT_ID
        }
        return delegate.addScriptToEvaluateOnNewDocument(script)
    }

    private companion object {
        private const val STEALTH_DISABLED_SCRIPT_ID = "browser4-stealth-disabled"
    }
}

open class Browser4WebDriver(
    uniqueID: String,
    chromeTab: BrowserTab,
    browserProtocol: BrowserProtocol,
    browser: PulsarBrowser
) : PulsarWebDriver(
    uniqueID,
    chromeTab,
    StealthAwareBrowserProtocol(
        browserProtocol,
        // The active stealth provider owns the baseline-payload decision (the default edition
        // implements `browser.stealth.enabled` and the fingerprint-browser channel rule); this
        // class only turns the answer into a protocol wrapper. Resolved here because the base
        // driver registers the payload during construction.
        BrowserBehavior.stealth(browser.settings.config)
            .baselinePageWorldScriptsEnabled(StealthSessionContext(browser.settings))
    ),
    browser
) {

    /**
     * The tab's raw CDP protocol (the constructor argument, not the per-driver
     * [StealthAwareBrowserProtocol] wrapper): the key under which the shared
     * [NetworkObserver] is registered.
     */
    private val tabProtocol: BrowserProtocol = browserProtocol

    init {
        // The injected `vi` scripts (vendored dom_rect.js + the base library's
        // node_ops.js/__pulsar_utils__.js) must come from one generation. A
        // half-wired or stale bundle otherwise reports perfectly valid-looking
        // coordinates in the wrong space, which is the silent failure this
        // project has already paid for; fail at driver creation instead.
        RuntimeScriptContract.verify()

        // Claim the CDP event-listener slots before the base library's
        // NetworkManager registers them on first navigation: its event
        // dispatcher keeps only one listener per event key, so a listener
        // registered later would silently never fire. Per-protocol sharing
        // (see NetworkObserver.forProtocol) makes this a single registration
        // per tab no matter how many drivers wrap it.
        //
        // Use the tab's protocol (the constructor parameter), not the inherited
        // wrapped one: NetworkObserver/RouteManager in this class are keyed by
        // the tab protocol, and the stealth wrapper is a per-driver instance, so
        // keying by the wrapper would give every driver its own observer while
        // only one of them can own the shared CDP listener slots.
        NetworkObserver.forProtocol(browserProtocol).preRegister()
        RouteManager.forProtocol(browserProtocol).preRegister()
    }

    /**
     * Start the console capture when this driver is attached to its tab, so the logs of the page
     * load that follows (and of anything the page did before the first `console` read) are captured;
     * see [startConsoleCaptureOnAttach]. The hook is a no-op when the transport has no console
     * capture, and it never blocks the caller: the attachment happens inside driver construction.
     */
    override fun onDriverCreated() {
        super.onDriverCreated()
        startConsoleCaptureOnAttach()
    }

    /**
     * Snapshot of the main document HTTP response tracked by the tab's [NetworkObserver]
     * for the most recent navigation started on this tab.
     *
     * The base library's `mainResponseStatus` is always `-1` on Browser4 sessions because
     * [NetworkObserver] owns the tab's CDP `Network.*` listener slots before the base
     * `NetworkManager` registers them; this property is the Browser4-side source of truth.
     */
    val mainDocumentResponse: MainDocumentResponse
        get() = NetworkObserver.forProtocol(tabProtocol).mainDocumentResponse

    /**
     * Whether the tab's network has been idle for at least [idleTimeoutMillis], according
     * to the Browser4 [NetworkObserver]. The base `NetworkManager` never receives Network
     * events on Browser4 sessions, so the inherited `isNetworkIdle` always reports true.
     */
    fun isNetworkActivityIdle(
        idleTimeoutMillis: Long = NetworkObserver.DEFAULT_IDLE_TIMEOUT_MILLIS,
    ): Boolean = NetworkObserver.forProtocol(tabProtocol).isNetworkIdle(idleTimeoutMillis)

    /**
     * Start main-document response tracking for a new navigation on this tab.
     *
     * The main frame id is read up front (best effort; a failure degrades to "the first
     * `DOCUMENT` request is the main document") so subframe responses can be filtered out.
     *
     * @param requestedUrl the url the navigation command requested, for diagnostics.
     * @return the new navigation generation.
     */
    suspend fun markMainDocumentNavigationStart(requestedUrl: String): Long {
        val mainFrameId = try {
            tabProtocol.getFrameTree().frame.id
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        return NetworkObserver.forProtocol(tabProtocol).markNavigationStart(requestedUrl, mainFrameId)
    }

    /** Record that a navigation command threw before/without a network failure event. */
    private fun recordMainDocumentNavigationFailure(e: Exception) {
        runCatching {
            NetworkObserver.forProtocol(tabProtocol)
                .markNavigationFailed(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Viewport center of a drag element, plus the stable CSS path used to
     * re-locate it inside the drag script (where CDP node object ids are
     * not available for the target), a frame-residency flag, the viewport
     * size at resolution time (used to confirm the target is actually
     * visible after an asynchronous scroll commit), the element's box size
     * (used to clamp pointer jitter so a jittered point stays inside the
     * element), and whether the element itself is hit at that point (used to
     * decide whether a trusted click can be dispatched there without clicking
     * an overlay).
     */
    internal data class DragCenter(
        val x: Double,
        val y: Double,
        val cssPath: String,
        val inFrame: Boolean,
        val viewportWidth: Int = 0,
        val viewportHeight: Int = 0,
        val width: Double = 0.0,
        val height: Double = 0.0,
        val hit: Boolean = false,
        val inShadow: Boolean = false,
        val connected: Boolean = true,
    )

    companion object {
        private const val IDLE_WANDER_POLL_MILLIS = 500L

        private val logger = getLogger(Browser4WebDriver::class)

        /** DOM-ready budget for the post-navigation body wait (see [waitForNavigationSettled]). */
        private const val NAVIGATION_DOM_READY_TIMEOUT_MS = 10_000L

        /** Poll interval of the post-navigation DOM-quiet wait (see [waitForDomQuiet]). */
        private const val DOM_QUIET_POLL_MS = 120L

        /**
         * Budget for the post-navigation DOM-quiet wait (see [waitForDomQuiet]).
         *
         * This used to be a blind `delay(1_000)` after every navigation — the
         * single largest fixed cost of a `goto`.  The wait now returns as soon as
         * two consecutive samples of the page signature match, and this budget
         * only caps pages that keep mutating (async rendering, polling
         * dashboards).
         *
         * Override with `-Dbrowser.navigation.settle.ms` or
         * `BROWSER4_NAVIGATION_SETTLE_MS` (`0` disables the wait).
         */
        private val NAVIGATION_DOM_SETTLE_CAP_MS: Long by lazy {
            resolveSettleBudget(
                System.getProperty("browser.navigation.settle.ms"),
                System.getenv("BROWSER4_NAVIGATION_SETTLE_MS"),
            )
        }

        /** Parsed [NAVIGATION_DOM_SETTLE_CAP_MS]; property wins over the environment. */
        internal fun resolveSettleBudget(property: String?, env: String?): Long {
            val configured = property?.trim()?.toLongOrNull() ?: env?.trim()?.toLongOrNull()
            return configured?.takeIf { it >= 0 } ?: 1_000L
        }

        /** Supported [typeAuto] insertion methods. */
        internal val TYPE_METHODS = setOf("auto", "chars", "exec")

        /**
         * Text length above which [typeAuto]'s `auto` method prefers one bulk
         * `execCommand('insertText')` over per-code-point typing (~150 chars ≈
         * 13-36 s at the 90-240 ms/char type cadence).
         */
        internal const val TYPE_EXEC_LONG_THRESHOLD = 150

        /** The dual-world runtime global probed by [ensurePulsarUtilsInjected]. */
        internal const val PULSAR_UTILS_FUNCTION = "__pulsar_utils__"

        /** Confirmation text of [consoleClear]; unchanged from the page-side implementation. */
        internal const val CONSOLE_CLEARED_MESSAGE = "Console cleared"

        /**
         * The levels [consoleMessages] accepts as its `min-level` filter, matching the level
         * vocabulary of [ConsoleMessageBuffer] (`error=0, warn=1, info=2, log=2, debug=3`).
         *
         * The filter used to be unvalidated: `console warning` and `console bogus` were silently
         * treated as `info` and answered with a superset of what was asked for.
         */
        internal val CONSOLE_LEVELS = setOf("error", "warn", "info", "log", "debug")

        /**
         * Buffered entry that tells the user the first `console` read started the capture, so logs
         * the page emitted before it are gone (CDP does not replay events). Reported instead of a
         * bare `[]`, which reads as "the page logged nothing".
         */
        internal const val CONSOLE_CAPTURE_NOTICE =
            "Console capture started with this call — messages the page logged before it were not " +
                "recorded (Chrome does not replay console events)."

        /** The CDP command behind [ensureFocusEmulation]. */
        internal const val FOCUS_EMULATION_CDP = "Emulation.setFocusEmulationEnabled"

        private val storageStateMapper: ObjectMapper = jacksonObjectMapper()
            .setDefaultPropertyInclusion(JsonInclude.Include.NON_NULL)

        /**
         * Create a [Browser4WebDriver] from an existing [PulsarWebDriver],
         * reusing its underlying CDP connection, tab, and browser.
         *
         * Both drivers share the same [BrowserProtocol], [BrowserTab], and
         * [PulsarBrowser], so no CDP connections are torn down or duplicated.
         * Callers should unbind the original driver and bind the returned
         * instance.
         *
         * This is the attachment path of every Browser4 session, and it is where
         * the console capture is started (see [startConsoleCaptureOnAttach]):
         * the driver must be listening before the session's first page load,
         * otherwise the logs of that load are unrecoverable — Chrome does not
         * replay console events.
         */
        fun from(driver: PulsarWebDriver): Browser4WebDriver =
            Browser4WebDriver(
                uniqueID = driver.guid,
                chromeTab = driver.chromeTab,
                browserProtocol = driver.browserProtocol,
                browser = driver.browser,
            ).also { it.startConsoleCaptureOnAttach() }


    // ------------------------------------------------------------------
    // Static helper facade. The implementations live in [Browser4WebDriverScripts]
    // and [Browser4WebDriverParsers]; these delegations keep every historical
    // `Browser4WebDriver.xxx(...)` call site working unchanged.
    // ------------------------------------------------------------------
    fun escapeJsString(text: String): String = Browser4WebDriverScripts.escapeJsString(text)

    fun escapeJsSelector(selector: String): String = Browser4WebDriverScripts.escapeJsSelector(selector)

    fun codePoints(text: String): List<String> = Browser4WebDriverScripts.codePoints(text)

    fun fillValueJs(text: String): String = Browser4WebDriverScripts.fillValueJs(text)

    internal fun selectOptionTargetError(
        selector: String,
        exists: Any?,
    ): String? = Browser4WebDriverParsers.selectOptionTargetError(selector, exists)

    fun inputTargetProbeJs(): String = Browser4WebDriverScripts.inputTargetProbeJs()

    fun inputTargetError(
        action: String,
        selector: String,
        probe: Any?,
    ): String? = Browser4WebDriverParsers.inputTargetError(action, selector, probe)

    /**
     * Interpret a completed fill's read-back; `null` when the write landed.
     * See [Browser4WebDriverParsers.fillVerificationError].
     *
     * Public because the tool layer's non-Browser4 driver fallback performs the
     * same read-back check (browser4-agentic is a different module, so
     * `internal` would not be visible there).
     */
    fun fillVerificationError(
        selector: String,
        expected: String,
        actual: String,
        verify: Boolean,
    ): String? = Browser4WebDriverParsers.fillVerificationError(selector, expected, actual, verify)

    internal fun pointerTargetError(
        action: String,
        selector: String,
        exists: Any?,
    ): String? = Browser4WebDriverParsers.pointerTargetError(action, selector, exists)

    internal fun selectorNotFoundMessage(action: String, selector: String): String =
        Browser4WebDriverParsers.selectorNotFoundMessage(action, selector)

    internal fun isPlainCssSelector(selector: String): Boolean =
        Browser4WebDriverParsers.isPlainCssSelector(selector)

    internal fun generateLocatorJs(): String = Browser4WebDriverScripts.generateLocatorJs()

    internal fun generatedLocatorOrThrow(value: Any?): String =
        Browser4WebDriverParsers.generatedLocatorOrThrow(value)

    fun typeExecJs(text: String): String = Browser4WebDriverScripts.typeExecJs(text)

    fun typeReadBackJs(): String = Browser4WebDriverScripts.typeReadBackJs()

    fun normalizeEditorText(text: String): String = Browser4WebDriverScripts.normalizeEditorText(text)

    fun submitFormFallbackJs(selector: String): String = Browser4WebDriverScripts.submitFormFallbackJs(selector)

    fun consoleMessagesJs(level: String): String = Browser4WebDriverScripts.consoleMessagesJs(level)

    fun consoleClearJs(): String = Browser4WebDriverScripts.consoleClearJs()

    fun normalizeStorageStateCookie(
        cookie: Map<String, Any?>,
    ): Map<String, Any?> = Browser4WebDriverParsers.normalizeStorageStateCookie(cookie)

    fun restoreLocalStorageScript(
        entriesJson: String,
    ): String = Browser4WebDriverScripts.restoreLocalStorageScript(entriesJson)

    fun captureLocalStorageScript(): String = Browser4WebDriverScripts.captureLocalStorageScript()

    fun extractCookiesFromCdpResult(
        result: Any?,
    ): List<Map<String, Any?>> = Browser4WebDriverParsers.extractCookiesFromCdpResult(result)

    fun isDocumentOriginReady(
        evaluatedOrigin: String?,
        targetOrigin: String,
    ): Boolean = Browser4WebDriverParsers.isDocumentOriginReady(evaluatedOrigin, targetOrigin)

    internal fun parseDragCenter(value: Any?): DragCenter? = Browser4WebDriverParsers.parseDragCenter(value)

    internal fun canClickWithTrustedInput(
        point: DragCenter?,
    ): Boolean = Browser4WebDriverParsers.canClickWithTrustedInput(point)

    internal fun trustedClickProbeInstallJs(): String = Browser4WebDriverScripts.trustedClickProbeInstallJs()

    internal fun trustedClickProbeReadJs(): String = Browser4WebDriverScripts.trustedClickProbeReadJs()

    internal fun wheelFallbackJs(
        selector: String?,
        x: Double,
        y: Double,
        deltaX: Double,
        deltaY: Double,
    ): String = Browser4WebDriverScripts.wheelFallbackJs(selector, x, y, deltaX, deltaY)

    internal fun dragCenterJs(): String = Browser4WebDriverScripts.dragCenterJs()

    internal fun hitTestJs(point: DragCenter): String = Browser4WebDriverScripts.hitTestJs(point)

    internal fun buildDragSequenceScript(
        targetCssPath: String,
        sourceX: Double,
        sourceY: Double,
        targetX: Double,
        targetY: Double,
        delays: List<Long>,
        dropPosition: String = "center",
        targetToken: String = "",
    ): String = Browser4WebDriverScripts.buildDragSequenceScript(
        targetCssPath, sourceX, sourceY, targetX, targetY, delays, dropPosition, targetToken
    )

    internal fun dragScriptErrorMessage(
        result: Any?,
    ): String? = Browser4WebDriverParsers.dragScriptErrorMessage(result)

    internal fun dragPositionFingerprintJs(): String = Browser4WebDriverScripts.dragPositionFingerprintJs()

    internal fun dragPositionReportJs(): String = Browser4WebDriverScripts.dragPositionReportJs()

    internal fun parseDragPositionReport(
        value: Any?,
    ): String? = Browser4WebDriverParsers.parseDragPositionReport(value)

    internal fun viDataStatusJs(): String = Browser4WebDriverScripts.viDataStatusJs()

    internal fun storeCaptureMetaLinkJs(
        normalizedUri: String,
    ): String = Browser4WebDriverScripts.storeCaptureMetaLinkJs(normalizedUri)

    internal fun parseViDataProbe(value: Any?): ViDataProbe? = Browser4WebDriverParsers.parseViDataProbe(value)

    internal fun shouldReportViFailure(
        lastReportedUrl: String?,
        documentUrl: String,
    ): Boolean = Browser4WebDriverParsers.shouldReportViFailure(lastReportedUrl, documentUrl)

    internal fun harTimingsAreInflated(
        totalMillis: Long,
        knownMillis: Long,
    ): Boolean = Browser4WebDriverParsers.harTimingsAreInflated(totalMillis, knownMillis)

    internal fun routeSummary(
        urlPattern: String,
        abort: Boolean,
        contentType: String?,
        resourceTypes: List<String>,
        routes: Int?,
    ): Map<String, Any?> = Browser4WebDriverParsers.routeSummary(urlPattern, abort, contentType, resourceTypes, routes)


        /**
         * Step count for a pointer glide over [distance] pixels: roughly one step per
         * 20 px, clamped to 3..30 so even a short hop is visibly multi-step and a
         * viewport-crossing move stays within ~500 ms at the 8-16 ms per step the
         * callers use.
         */
        internal fun pointerMoveSteps(distance: Double): Int = (distance / 20.0).roundToInt().coerceIn(3, 30)

        /**
         * How far outside the viewport an off-viewport pointer dispatch is pushed.
         *
         * Chrome rounds the dispatched CSS coordinate to an integer pixel, and a
         * coordinate in the band just outside an edge (`-0.6` → `-1`) is delivered
         * to the page as an in-page coordinate, while an unambiguous off-viewport
         * point only reports the pointer leaving. `2.0` clears that band on both
         * the integer and the fractional side.
         */
        internal const val OFF_VIEWPORT_MARGIN_PX = 2.0

        /**
         * One pointer move split into the dispatches an off-viewport request needs
         * (see [Browser4WebDriver.glidePointerTo]).
         *
         * @property trailX in-viewport X the human-like multi-step trail may end at
         * @property trailY in-viewport Y the human-like multi-step trail may end at
         * @property exitX the requested X when it lies outside the viewport, snapped
         *   clear of the edge; `null` when the request is inside on that axis
         * @property exitY the requested Y when it lies outside the viewport, snapped
         *   clear of the edge; `null` when the request is inside on that axis
         * @property reenter `true` when the pointer currently rests off-viewport, so
         *   the trail must be replaced by one single step back onto the page
         */
        internal data class OffViewportPointerPlan(
            val trailX: Double,
            val trailY: Double,
            val exitX: Double?,
            val exitY: Double?,
            val reenter: Boolean,
        ) {
            /** True when the requested point is not an in-page point at all. */
            val leavesViewport: Boolean get() = exitX != null || exitY != null
        }

        /**
         * Split a requested pointer move into the trail endpoint and the optional
         * off-viewport exit dispatch.
         *
         * Kept pure so the geometry is testable without a browser. The dispatch
         * policy is: the trail endpoint and the optional exit dispatch are each either
         * clearly inside the viewport or clearly outside it — never in the fractional
         * band where Chrome's rounding turns "outside" into a negative in-page
         * coordinate (see [OFF_VIEWPORT_MARGIN_PX]). A humanizer's intermediate
         * waypoints are dispatched verbatim and can still graze an edge, as
         * [Browser4WebDriver.glidePointerTo] documents.
         *
         * @param requestedX the X the caller asked for, in viewport CSS pixels
         * @param requestedY the Y the caller asked for, in viewport CSS pixels
         * @param currentX where the pointer rests now (may already be off-viewport)
         * @param currentY where the pointer rests now (may already be off-viewport)
         * @param viewportWidth viewport width in CSS pixels, or `null` when it
         *   could not be read — only the lower bound is then enforced
         * @param viewportHeight viewport height in CSS pixels, or `null` as above
         */
        internal fun offViewportPointerPlan(
            requestedX: Double,
            requestedY: Double,
            currentX: Double,
            currentY: Double,
            viewportWidth: Double?,
            viewportHeight: Double?,
        ): OffViewportPointerPlan {
            // A point exactly on the last pixel is still in-page; `w - 1` keeps the
            // rounded event coordinate at `w - 1` instead of `w`.
            val maxX = viewportWidth?.let { (it - 1.0).coerceAtLeast(0.0) } ?: Double.MAX_VALUE
            val maxY = viewportHeight?.let { (it - 1.0).coerceAtLeast(0.0) } ?: Double.MAX_VALUE
            // A coordinate up to half a pixel past the last pixel still rounds into
            // the viewport (`1279.4` → `1279`), so it is an in-page point as well. The
            // bound is exclusive on purpose: `1279.5` rounds to `1280` — back out of
            // the page — so exactly half a pixel past the edge is already outside.
            val insideMaxX = maxX + 0.5
            val insideMaxY = maxY + 0.5
            val insideX = requestedX >= 0.0 && requestedX < insideMaxX
            val insideY = requestedY >= 0.0 && requestedY < insideMaxY
            val reenter = currentX < 0.0 || currentY < 0.0 ||
                currentX >= insideMaxX || currentY >= insideMaxY
            return OffViewportPointerPlan(
                trailX = if (insideX) requestedX else requestedX.coerceIn(0.0, maxX),
                trailY = if (insideY) requestedY else requestedY.coerceIn(0.0, maxY),
                exitX = if (insideX) null else snapOffViewportCoordinate(requestedX, maxX),
                exitY = if (insideY) null else snapOffViewportCoordinate(requestedY, maxY),
                reenter = reenter,
            )
        }

        /**
         * Push an off-viewport coordinate clear of the edge's rounding band: `-0.6`
         * becomes `-2`; `1279.6` becomes `1281` for a `1279` (last-pixel) bound.
         */
        internal fun snapOffViewportCoordinate(value: Double, upperBound: Double): Double = when {
            value < 0.0 -> minOf(value, -OFF_VIEWPORT_MARGIN_PX)
            value > upperBound -> maxOf(value, upperBound + OFF_VIEWPORT_MARGIN_PX)
            else -> value
        }

        /**
         * The page's scroll offsets as `"scrollX,scrollY"`, the input `mouseMoveAt`'s
         * `document` space needs.
         *
         * The base library keeps the same expression `private`, and this driver's
         * override must read the offsets the base reads — two formulas would park the
         * pointer at two different points depending on which branch ran.
         */
        internal const val SCROLL_POSITION_JS =
            """(()=>{const s=document.scrollingElement||document.documentElement;const x=window.scrollX||(s&&s.scrollLeft)||0;const y=window.scrollY||(s&&s.scrollTop)||0;return x+','+y;})()"""

        /** Spaces [mouseMoveAt] converts from page coordinates instead of using as-is. */
        internal fun spaceNeedsScrollOffset(space: String): Boolean =
            space.trim().lowercase() in setOf("document", "page", "absolute")

        /**
         * The viewport point [mouseMoveAt] dispatches for ([x], [y]) in [space], or
         * `null` for a space this driver does not resolve — the base reports it with
         * its own message, so an unknown name keeps exactly one wording.
         *
         * `viewport` (also `""` and `client`) is CDP's native space and passes through
         * unchanged; `document` (also `page` and `absolute`) is the space of snapshot
         * boxes and subtracts the scroll offsets.
         */
        internal fun viewportPointForSpace(
            x: Double,
            y: Double,
            space: String,
            scrollX: Double,
            scrollY: Double,
        ): Pair<Double, Double>? = when (space.trim().lowercase()) {
            "", "viewport", "client" -> x to y
            "document", "page", "absolute" -> (x - scrollX) to (y - scrollY)
            else -> null
        }

        /**
         * The page global installed for the duration of one trusted click, see
         * [trustedClickProbeInstallJs].
         */
        internal const val TRUSTED_CLICK_PROBE = "__b4_trusted_click_probe__"

        /** [viDataStatusJs] status: the document already has vi data, or has it now. */
        internal const val VI_DATA_COMPUTED = "computed"

        /** [viDataStatusJs] status: the document cannot be annotated yet (no body, or not parsed). */
        internal const val VI_DATA_NOT_READY = "not-ready"

        /** [viDataStatusJs] status: the Browser4 runtime (and its serializer) is not on this tab. */
        internal const val VI_DATA_UNAVAILABLE = "unavailable"

        /** [viDataStatusJs] status: the runtime is present but produced no vi data. */
        internal const val VI_DATA_FAILED = "failed"

        /**
         * The `rel` of the capture meta link that records the page URL, matching
         * `AppConstants.PULSAR_DOCUMENT_NORMALIZED_URI`.  The serializer writes it
         * into the serialized `<head>` so an offline copy of the page stays
         * self-describing.
         */
        internal const val CAPTURE_META_LINK_REL = "normalizedURI"

        /**
         * Field separator of the [viDataStatusJs] result.  A control character
         * cannot occur in a status, a URL or an attribute value, so the single
         * evaluation result splits without a JSON round trip.
         *
         * The generated JS spells it out as the `\u0001` escape sequence (see
         * [fieldSeparatorJsEscape]) so the evaluated source stays plain ASCII.
         */
        internal const val VI_DATA_FIELD_SEPARATOR = "\u0001"

        /**
         * [VI_DATA_FIELD_SEPARATOR] as it appears inside the generated JS source,
         * i.e. the escape sequence the JavaScript engine turns back into the
         * control character at evaluation time.
         */
        internal val fieldSeparatorJsEscape: String =
            "\\u" + VI_DATA_FIELD_SEPARATOR.first().code.toString(16).padStart(4, '0')

    }

/**
 * Where on the target element a drag should drop.  `top`/`bottom` pin the
 * drop point to the target's live top/bottom edge region, making
 * insert-before/insert-after deterministic on child-index-based reorder
 * lists (the legacy `center` point sits exactly on the insert boundary, so
 * ±2px jitter decides the outcome).
 */
internal enum class DragDropPosition(val key: String) {
    CENTER("center"),
    TOP("top"),
    BOTTOM("bottom");

    companion object {
        /** Resolve [key] (case-insensitive) to a [DragDropPosition]. */
        fun from(key: String): DragDropPosition =
            entries.firstOrNull { it.key == key.trim().lowercase() }
                ?: throw IllegalArgumentException(
                    "Unknown drag position '$key' (expected one of: ${entries.joinToString { it.key }})"
                )
    }
}

    // ---------------------------------------------------------------------------
    // Extension surface
    //
    // Override or add methods here for browser4-specific behaviour.
    //
    // Use executeCdpCommand(method, params) inherited from PulsarWebDriver
    // (which delegates to BrowserProtocol via RobustRPC) for any low-level
    // CDP integration.
    // ---------------------------------------------------------------------------

    /**
     * A [RobustRPC] instance for this driver.
     *
     * The upstream [PulsarWebDriver.rpc] is `private`, so overrides cannot reuse
     * it.  This instance wraps the browser4-specific operations below so that
     * they keep the same retry / health-check / CDT-agent-recovery guarantees
     * as the rest of the driver (see [RobustRPC]).  Failure accounting is
     * per-instance, so it is tracked independently from the parent's counters.
     */
    private val rpc = RobustRPC(this)

    /**
     * Network observer for this tab, shared by every driver wrapping the same
     * tab protocol (see [NetworkObserver.forProtocol]).
     *
     * Network tracking and HAR recording are opt-in: the CDP `Network` domain
     * is enabled on the first `network*`/`har*` call, so tabs that never use
     * the feature pay no overhead. The event listeners themselves are
     * registered eagerly at construction so they claim the dispatcher slot
     * before the base library's `NetworkManager` does on first navigation.
     */
    private val networkObserver: NetworkObserver by lazy {
        NetworkObserver.forProtocol(browserProtocol)
    }

    /**
     * Request router for this tab (CDP `Fetch` interception), shared per tab
     * protocol like the network observer; the `Fetch.requestPaused` listener
     * is registered eagerly at construction for the same reason.
     */
    private val routeManager: RouteManager by lazy {
        RouteManager.forProtocol(browserProtocol)
    }

    /**
     * List network requests tracked for this tab, optionally filtered.
     *
     * The CDP `Network` domain is enabled on first use; requests observed
     * afterwards are retained in a bounded in-memory store (oldest evicted).
     *
     * @param filter Only requests whose URL contains this text (case-insensitive).
     * @param type Only requests whose CDP resource type is in this comma-separated list (e.g. `xhr,fetch`).
     * @param method Only requests with this HTTP method (case-insensitive).
     * @param status Status filter: exact code (`200`), wildcard (`2xx`), or range (`400-499`).
     * @param clear When true, drop all tracked requests first.
     * @return The matching requests in observation order.
     */
    suspend fun networkRequests(
        filter: String? = null,
        type: String? = null,
        method: String? = null,
        status: String? = null,
        clear: Boolean = false,
    ): List<TrackedNetworkRequest> {
        networkObserver.ensureEnabled()
        // Strip captured bodies: list results carry metadata only; bodies are
        // retrieved through networkRequestDetail.
        return networkObserver.networkRequests(filter, type, method, status, clear).map { it.withoutBody() }
    }

    /**
     * Full detail of one tracked network request, including headers, timing,
     * and the response body (fetched on demand when available).
     *
     * @param requestId The CDP network request id, as shown by [networkRequests].
     * @throws IllegalArgumentException when the request id is unknown.
     */
    suspend fun networkRequestDetail(requestId: String): Map<String, Any?> {
        networkObserver.ensureEnabled()
        return networkObserver.networkRequestDetail(requestId)
    }

    /**
     * Start a HAR recording session on this tab.
     *
     * @param contentMode Which response bodies to embed in the HAR: `none`,
     * `text` (text-like MIME types only), or `all` (binary base64-encoded).
     * @return Recording metadata.
     */
    suspend fun harStart(contentMode: String = "none"): Map<String, Any?> {
        val mode = HarContentMode.parse(contentMode)
        return networkObserver.harStart(mode)
    }

    /**
     * Stop the active HAR recording and build the HAR 1.2 document from all
     * requests observed so far.
     *
     * Stopping without an active recording is an error: the observer would
     * happily build a document from the tracked buffer, so `network har stop`
     * used to print (and write) an entry-less HAR that is indistinguishable
     * from a recording that legitimately captured nothing. [harRecording]
     * answers "am I recording?" without stopping anything.
     *
     * The returned `timings` are in milliseconds as HAR 1.2 requires; see
     * [normalizeHarTimings] for why the driver has to enforce that.
     *
     * @return `{ recording, contentMode, entries, har }` where `har` is the
     * HAR document (serialize to JSON to get a `.har` file).
     * @throws WebDriverException when no recording is active.
     */
    @Throws(WebDriverException::class)
    suspend fun harStop(): Map<String, Any?> {
        if (!networkObserver.isHarRecording) {
            throw WebDriverException(
                "network har stop: no HAR recording is active — start one with 'network har start' first.",
                driver = this@Browser4WebDriver,
            )
        }
        return normalizeHarTimings(networkObserver.harStop())
    }

    /**
     * Whether a HAR recording is currently active on this tab.
     *
     * Answers "am I recording?" without stopping the recording (the state
     * [harStop] needs and the CLI cannot otherwise query).
     */
    suspend fun harRecording(): Boolean {
        networkObserver.ensureEnabled()
        return networkObserver.isHarRecording
    }

    /**
     * Rewrite the `timings` of [payload]'s HAR document in milliseconds.
     *
     * `HarBuilder.deltaMillis` scales the CDP `ResourceTiming` offsets of
     * `Network.responseReceived` by 1000, but this Chrome reports those offsets
     * in milliseconds already, so every `timings` part comes out ~1000x too
     * large: a localhost request that took 11 ms shows `wait: 9173`, and
     * `receive` (the clamped remainder of the correct total) collapses to 0.
     * HAR 1.2 requires milliseconds.
     *
     * The correction is driven by the entry's own `time` — computed from the
     * monotonic clock, so it is correct — through [harTimingsAreInflated], and
     * is a no-op for an entry whose parts already decompose its total, so it
     * stops doing anything as soon as the builder emits milliseconds itself.
     * Only the positive parts are scaled: `-1` means "not available" in HAR and
     * is preserved, and `receive` is recomputed from the corrected total.
     *
     * @return [payload] itself when nothing needed correcting (the unchanged
     * document, so callers that never record a HAR see no behaviour change)
     */
    private fun normalizeHarTimings(payload: Map<String, Any?>): Map<String, Any?> {
        val log = (payload["har"] as? Map<*, *>)?.get("log") as? Map<*, *> ?: return payload
        val entries = log["entries"] as? List<*> ?: return payload

        var corrected = 0
        val rewritten = entries.map { entry ->
            val harEntry = entry as? Map<*, *> ?: return@map entry
            val timings = harEntry["timings"] as? Map<*, *> ?: return@map entry
            val totalMillis = (harEntry["time"] as? Number)?.toLong() ?: -1L
            val knownMillis = timings.values.filterIsInstance<Number>().sumOf { maxOf(0L, it.toLong()) }
            if (!harTimingsAreInflated(totalMillis, knownMillis)) {
                return@map entry
            }

            val scaled = timings.entries.associate { (name, value) ->
                val millis = (value as? Number)?.toLong() ?: -1L
                name.toString() to if (millis < 0) -1L else maxOf(1L, (millis / 1000.0).roundToLong())
            }.toMutableMap()
            scaled["receive"] = maxOf(0L, totalMillis - scaled.values.filter { it >= 0 }.sum())
            corrected++
            harEntry.toMutableMap().apply { put("timings", scaled) }
        }

        if (corrected == 0) {
            return payload
        }
        logger.warn(
            "HAR timings of {} entries were ~1000x the entry time (HarBuilder scales the CDP " +
                "ResourceTiming offsets by 1000); scaled them back to the milliseconds HAR 1.2 requires",
            corrected
        )
        return payload.toMutableMap().apply {
            put("har", mapOf("log" to log.toMutableMap().apply { put("entries", rewritten) }))
        }
    }

    /**
     * Route matching requests to a mock response or abort them, via the CDP
     * `Fetch` domain (agent-browser compatible).
     *
     * @param urlPattern URL pattern: `*` matches all; plain text matches URLs
     * containing it; `*` globs are supported (e.g. `**` + `/api/users`).
     * @param abort When true, matching requests fail instead of being sent.
     * @param body Mock response body (plain text; JSON strings work as-is).
     * @param contentType Content-Type for the mock response (e.g. `application/json`).
     * @param resourceType Only intercept requests of these CDP resource types
     * (comma-separated, e.g. `xhr,fetch`); empty matches all.
     * @return `{ "routed": urlPattern, "action": "abort"|"body", … }` — the
     * `routed` key matches agent-browser, the added fields state what was
     * actually installed (a mock and an abort were otherwise indistinguishable
     * in the output) plus the resulting route count.
     */
    @Throws(WebDriverException::class)
    suspend fun networkRoute(
        urlPattern: String,
        abort: Boolean = false,
        body: String? = null,
        contentType: String? = null,
        resourceType: String? = null,
    ): Map<String, Any?> {
        require(urlPattern.isNotBlank()) { "networkRoute requires a non-blank urlPattern" }
        require(abort || body != null) {
            "networkRoute requires at least one action: --abort or --body"
        }
        val response = if (body != null) {
            RouteManager.RouteResponse(body = body, contentType = contentType)
        } else {
            null
        }
        val types = resourceType?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        return routeManager.route(urlPattern, response, abort, types) + routeSummary(
            urlPattern = urlPattern,
            abort = abort,
            contentType = contentType,
            resourceTypes = types,
            routes = routeManager.routeList().size,
        )
    }

    /**
     * Remove routes. Without [urlPattern] every route is removed and Fetch
     * interception is disabled.
     *
     * Removing a pattern that was never registered is an error: the previous
     * behaviour echoed the pattern unconditionally, so a typo (or a route that
     * was already removed) was indistinguishable from a real removal.
     *
     * @return `{ "unrouted": urlPattern | "all", "removed": n, "routes": n }` —
     * the `unrouted` key matches agent-browser, `removed`/`routes` report what
     * actually changed.
     * @throws WebDriverException when [urlPattern] matches no registered route.
     */
    @Throws(WebDriverException::class)
    suspend fun networkUnroute(urlPattern: String? = null): Map<String, Any?> {
        val registered = routeManager.routeList()
        if (urlPattern != null && registered.none { it.urlPattern == urlPattern }) {
            throw WebDriverException(
                "network unroute: no route is registered for pattern [$urlPattern] — " +
                    "list the active routes with `network routes` before removing one.",
                driver = this@Browser4WebDriver,
            )
        }

        val result = routeManager.unroute(urlPattern)
        val remaining = routeManager.routeList().size
        return result + mapOf(
            "removed" to (registered.size - remaining),
            "routes" to remaining,
        )
    }

    /**
     * List the routes currently registered on this tab, in registration order
     * (the read-only counterpart of [networkRoute] / [networkUnroute]).
     *
     * Each entry has the same shape [networkRoute] reports: `pattern`,
     * `action` (`abort` or `body`), `contentType` (for a mock) and
     * `resourceTypes` (empty = every type).
     */
    suspend fun networkRoutes(): List<Map<String, Any?>> {
        return routeManager.routeList().map { route ->
            routeSummary(
                urlPattern = route.urlPattern,
                abort = route.abort,
                contentType = route.response?.contentType,
                resourceTypes = route.resourceTypes,
                routes = null,
            )
        }
    }

    /**
     * Capture the browser/page state, degrading gracefully when the page is unusable.
     *
     * The upstream [PulsarWebDriver.browserUseState] can throw a `NullPointerException`
     * when it is invoked on a driver whose browser/page has been torn down.  Agent
     * sessions reuse the same bound driver across tasks, so a task that closed the
     * browser leaves the next task's driver pointing at a dead page — and the NPE
     * would otherwise crash the whole agent run.  Return the dummy state instead so
     * the agent can still proceed (and typically recover by navigating).
     *
     * @param pageTarget Optional page target (defaults to the active page).
     * @param snapshotOptions Options controlling the depth/verbosity of the snapshot.
     */
    @Throws(WebDriverException::class)
    override suspend fun browserUseState(
        pageTarget: PageTarget,
        snapshotOptions: SnapshotOptions
    ): BrowserUseState {
        return try {
            super.browserUseState(pageTarget, snapshotOptions)
        } catch (e: Exception) {
            logger.warn("browserUseState degraded ({}); returning dummy state", e.message)
            BrowserUseState.DUMMY
        }
    }

    /**
     * Click on an element identified by [selector] with optional [button] and [count].
     *
     * Extends [PulsarWebDriver.click] with a [button] parameter for right-click,
     * middle-click, and other mouse buttons.  When [button] is `null` or `"left"`,
     * this delegates to [click] for standard left-click behaviour (best-effort
     * focus → parent click, which scrolls into view and dispatches the click).
     *
     * For non-left buttons the pointer is moved onto the (jittered) element point
     * and the click is dispatched as trusted CDP input — the only path where Chrome
     * fires the full real sequence (`mousedown` → `contextmenu` → `mouseup` for the
     * right button, `auxclick` for the middle one).  Targets the trusted path cannot
     * judge (frame-resident, occluded) fall back to the upstream synthetic DOM
     * dispatch (see [clickNonLeftOnDomPath]).
     *
     * @param selector A CSS selector, XPath, or "backend:nodeId" locator for the target element.
     * @param count Number of consecutive clicks (1 = single, 2 = double, etc.).
     * @param button Mouse button name: `"left"`, `"right"`, `"middle"`, `"back"`, or `"forward"`.
     *        Defaults to `"left"` when `null`.
     * @throws WebDriverException if the element cannot be found or interacted with.
     */
    @Throws(WebDriverException::class)
    suspend fun click(selector: String, count: Int = 1, button: String? = null) {
        lastClickFallbackWarning = null
        if (button == null || button == "left") {
            // Route through the two-argument override (see `click(selector, count)` below) rather
            // than straight to `super`: that override is where a left click is dispatched as
            // trusted CDP input, falling back to the parent's synthetic DOM click.  Calling
            // `super.click` here would bypass the trusted path for every `--count`/`--button left`
            // request, so those clicks would be detectable even though a plain click is not.
            focusElementBeforeClick(selector)
            click(selector, count)
            return
        }

        // Match the parent click's dialog handling: drain any stale dialog before
        // the operation (a leftover dialog blocks CDP health checks), and auto-accept
        // any dialog the click opens (when autoDismissDialogs is enabled).
        dialogHandler.dismissAllPending()
        try {
            // Move the pointer onto the jittered target first (same as the left-click
            // path), then dispatch trusted CDP input: only trusted input makes Chrome
            // fire the full real right-click sequence — `mousedown` → `contextmenu` →
            // `mouseup` — while the upstream synthetic `mouseDown`/`mouseUp` emit
            // `isTrusted: false` events and no `contextmenu` at all.
            val hovered = movePointerToClickTarget(selector)
            if (!clickTrusted(selector, count, trustedClickPoint(hovered), button)) {
                if (hovered == null) {
                    failIfPointerTargetMissing("click", selector)
                }
                clickNonLeftOnDomPath(selector, count, button)
            }
        } finally {
            dialogHandler.drainAutoDismiss()
        }
    }

    /**
     * The non-left click fallback: the upstream synthetic DOM dispatch.
     *
     * Reached only when the trusted CDP path cannot be used for [selector] (the
     * capability was refuted for this session, the element is frame-resident, or it
     * is not hit at the hover point).  The synthetic `mousedown`/`mouseup` carry
     * `isTrusted: false` and Chrome derives no `contextmenu` from them — still the
     * lesser evil for elements the trusted path cannot judge, because pressing at
     * unverified coordinates could land on an unrelated overlay.
     */
    private suspend fun clickNonLeftOnDomPath(selector: String, count: Int, button: String) {
        lastClickFallbackWarning =
            "Warning: $button-click on [$selector] used the synthetic DOM fallback instead of trusted mouse input."
        logger.warn(lastClickFallbackWarning)
        rpc.invokeOnElement(selector, "click", scrollIntoView = true) {
            // Right-click and other non-left buttons do not require the element to be
            // focusable (e.g. <div> elements without tabindex), so focus is best-effort.
            try {
                page.focusOnSelector(selector)
            } catch (e: Exception) {
                // Element is not focusable — that's fine for non-left clicks.
            }

            // Resolve the element's clickable point after scroll.
            val point = clickablePoint(selector)
                ?: throw WebDriverException("Element not found or not clickable: $selector")

            // Move to the element, then dispatch `count` press+release pairs with
            // the requested button.  Each pair carries an incrementing detail
            // (1..count) so a count of 2 produces a proper double-click sequence,
            // and each press is held like a real one (see clickTrusted).
            mouseMove(point.x, point.y)
            repeat(count) { i ->
                mouseDown(button, i + 1)
                delay(humanizer.pressHoldMillis(delaySource))
                mouseUp(button, i + 1)
                if (i + 1 < count) {
                    delay(humanizer.multiClickGapMillis(delaySource))
                }
            }
        }
    }

    // ---------------------------------------------------------------------------
    // Mouse wheel fixes — the upstream fallback for a failed CDP wheel dispatch
    // (the `Input.dispatchMouseEvent` wheel race, crbug.com/444929150) scrolls
    // silently with `scrollBy()`: the page observes no `wheel` event while the
    // content still scrolls, a combination no real user produces.  These
    // overrides dispatch a cancelable synthetic `WheelEvent` first and scroll
    // only when no `{passive: false}` listener canceled it — the browser's own
    // event-then-default-action order.
    // ---------------------------------------------------------------------------

    /**
     * Scroll the mouse wheel by ([deltaX], [deltaY]) at the current pointer
     * position; see the section comment above for why the fallback fires a
     * synthetic `wheel` event instead of scrolling silently.
     */
    @Throws(WebDriverException::class)
    override suspend fun mouseWheel(deltaX: Double, deltaY: Double) {
        noteInteraction()
        val m = page.mouse.takeIf { isActive }
            ?: throw IllegalWebDriverStateException("Mouse not available", driver = this)
        rpc.invokeOnPage("mouseWheel") {
            try {
                withTimeout(wheelTimeoutMillis(deltaX, deltaY)) {
                    m.wheel(deltaX, deltaY)
                }
            } catch (e: TimeoutCancellationException) {
                evaluate(wheelFallbackJs(null, m.currentX, m.currentY, deltaX, deltaY))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                evaluate(wheelFallbackJs(null, m.currentX, m.currentY, deltaX, deltaY))
            }
        }
    }

    /**
     * Scroll the mouse wheel over the element [selector]; same fallback contract
     * as [mouseWheel], with the synthetic event targeted at the element.
     *
     * The pointer glides to the element first (see [glidePointerTo]) instead of
     * teleporting its centre: a single jump right before the wheel burst is the
     * same bot-shaped trail this class removes from clicks.
     */
    @Throws(WebDriverException::class)
    override suspend fun mouseWheel(selector: String, deltaX: Double, deltaY: Double) {
        noteInteraction()
        // Read outside `invokeOnElement` for the same reason as in [mouseMove].
        val viewport = pointerViewport()
        try {
            rpc.invokeOnElement(selector, "mouseWheel", scrollIntoView = true) {
                gap("mouseWheel")
                val m = page.mouse.takeIf { isActive }
                    ?: throw IllegalWebDriverStateException("Mouse not available", driver = this)
                val point = clickablePoint(selector)
                    ?: throw WebDriverException("Element not found or not clickable: $selector")
                try {
                    withTimeout(wheelTimeoutMillis(deltaX, deltaY)) {
                        glidePointerTo(m, viewport, point.x, point.y)
                        m.wheel(deltaX, deltaY)
                    }
                } catch (e: TimeoutCancellationException) {
                    evaluate(wheelFallbackJs(selector, point.x, point.y, deltaX, deltaY))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    evaluate(wheelFallbackJs(selector, point.x, point.y, deltaX, deltaY))
                }
            }
        } catch (e: ChromeDriverException) {
            rpc.interceptChromeException(e, "mouseWheel")
        } catch (e: ChromeIOException) {
            // The upstream policy: a closed tab is a normal operational state,
            // an open one makes the IO error real (see PulsarWebDriver.mouseWheel).
            if (e.isOpen && browserProtocol.isOpen) throw e
        }
    }

    /**
     * Compute a timeout for mouse-wheel operations proportional to the scroll
     * distance — a local copy of the upstream `PulsarWebDriver.wheelTimeout`,
     * which is `private`: the base 5 s covers the CDP round-trip; each
     * additional 1 000 px of combined delta adds 1 s, capped at 30 s.
     */
    private fun wheelTimeoutMillis(deltaX: Double, deltaY: Double): Long {
        val distance = max(abs(deltaX), abs(deltaY))
        val extra = (distance / 1000.0).roundToLong() * 1000L
        return maxOf(5_000L, minOf(30_000L, 5_000L + extra))
    }

    /**
     * Move the pointer to ([x], [y]) through intermediate points instead of
     * teleporting.
     *
     * The upstream move dispatches a single `mouseMoved` from wherever the
     * pointer rests to the target (`steps = 1`), so a click lands after exactly
     * one jump of possibly hundreds of pixels — a trail no human produces and
     * a signal mouse-tracking bot detectors score directly. The trajectory is
     * decided by the selected [InteractionHumanizer] (the default edition scales
     * the step count with the distance at a randomized 8-16 ms per step, so the
     * pointer crosses the viewport in a human-like 100-500 ms and the page
     * observes a realistic `mousemove` trail).
     *
     * Unlike the upstream — which skips the move silently when the driver is
     * inactive, leaving the CLI to report a success that never happened — an
     * inactive driver (closed session, detached page) fails loudly: a silent
     * no-op is indistinguishable from a successful move, and callers cannot
     * retry what they think already succeeded.
     *
     * @throws IllegalWebDriverStateException when the driver is not active
     */
    @Throws(WebDriverException::class)
    override suspend fun mouseMove(x: Double, y: Double) {
        if (page.mouse.takeIf { isActive } == null) {
            throw IllegalWebDriverStateException(
                "Mouse not available: the driver is not active (session closed or page detached)",
                driver = this
            )
        }
        movePointerTo(x, y)
    }

    /**
     * Move the pointer to ([x], [y]) as a user-driven interaction: this resets the idle clock
     * the wanderer watches.
     *
     * @param targetWidth the element width when the move is aimed at an element, so a humanizer
     *   can widen the Fitts-law pacing for a small target; `0` for an explicit coordinate.
     */
    private suspend fun movePointerTo(x: Double, y: Double, targetWidth: Double = 0.0) {
        noteInteraction()
        dispatchPointerMove(x, y, targetWidth)
    }

    /**
     * Dispatch a pointer move without resetting the idle clock.
     *
     * Split out of [movePointerTo] so the idle wander can reuse the exact same trajectory and
     * dispatch path: a wander that reset the clock would keep its own threshold from ever
     * firing, and it is not user-driven activity.
     */
    private suspend fun dispatchPointerMove(x: Double, y: Double, targetWidth: Double = 0.0) {
        // Read outside `invokeOnPage`: the plan needs the viewport before the
        // (retryable) dispatch block, and a read there would nest two retries.
        val viewport = pointerViewport()
        rpc.invokeOnPage("mouseMove") {
            val m = page.mouse.takeIf { isActive } ?: return@invokeOnPage
            glidePointerTo(m, viewport, x, y, targetWidth)
        }
    }

    /**
     * [mouseMove] in an explicit coordinate space and with an explicit pace: the base
     * contract plus the off-viewport plan.
     *
     * The base implementation dispatches its `steps`/`durationMillis` branch itself
     * (`Mouse.moveTo` with exactly that pace), so `mousemove --steps` / `--duration`
     * used to bypass [glidePointerTo] — and the plan with it: a `--steps 4` move to
     * `-0.6` still delivered `clientX = -1`. This override resolves the viewport point
     * with the same conversion the base uses and hands an off-viewport (or
     * re-entering) request to the shared glide, which applies the requested pace to
     * the trail. Everything else — no explicit pace, an in-page point, an unknown
     * space, an unreadable scroll offset — is delegated to the base, so the pacing
     * defaults and the error wording stay in one place.
     *
     * @param space `viewport` (also `""` and `client`) or `document` (also `page` and
     *   `absolute`, the space of snapshot boxes)
     * @param steps explicit step count; `0` derives one from the distance
     * @param durationMillis total movement duration; `0` uses the base's 50 ms per step
     */
    @Throws(WebDriverException::class)
    override suspend fun mouseMoveAt(
        x: Double,
        y: Double,
        space: String,
        steps: Int,
        durationMillis: Long,
    ) {
        // Without an explicit pace the base forwards this to [mouseMove], which already
        // runs the plan — there is nothing to intercept.
        if (steps <= 0 && durationMillis <= 0) {
            super.mouseMoveAt(x, y, space, steps, durationMillis)
            return
        }
        val point = resolveViewportPoint(x, y, space)
        val m = page.mouse.takeIf { isActive }
        if (point == null || m == null) {
            // Unknown space, unreadable scroll offset, inactive driver: let the base
            // report it (or move) with its own wording instead of a second copy here.
            super.mouseMoveAt(x, y, space, steps, durationMillis)
            return
        }
        // Read outside `invokeOnPage` for the same reason as in [mouseMove].
        val viewport = pointerViewport()
        val plan = offViewportPointerPlan(
            point.first, point.second, m.currentX, m.currentY, viewport?.first, viewport?.second
        )
        if (!plan.leavesViewport && !plan.reenter) {
            // Pointer and target both on the page: the base's own dispatch already has
            // the right geometry, so it keeps both the pacing and the step defaults.
            super.mouseMoveAt(x, y, space, steps, durationMillis)
            return
        }
        rpc.invokeOnPage("mouseMoveAt") {
            glidePointerTo(
                m, viewport, point.first, point.second,
                steps = steps, durationMillis = durationMillis,
            )
        }
    }

    /**
     * Resolve the viewport point [mouseMoveAt] should dispatch, or `null` when the
     * space is unknown or the scroll offset it needs cannot be read (the caller then
     * lets the base report it).
     *
     * Mirrors the base library's conversion exactly — `document`/`page`/`absolute`
     * subtract the offsets the engine reads immediately before the move — because two
     * readings of the same space would park the pointer at two different points
     * depending on which branch ran.
     */
    private suspend fun resolveViewportPoint(x: Double, y: Double, space: String): Pair<Double, Double>? {
        if (!spaceNeedsScrollOffset(space)) return viewportPointForSpace(x, y, space, 0.0, 0.0)
        val raw = try {
            evaluateValue(SCROLL_POSITION_JS)?.toString()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("mouseMoveAt scroll offset unavailable: {}", e.message)
            null
        }
        val parts = raw?.split(',')
        val scrollX = parts?.getOrNull(0)?.trim()?.toDoubleOrNull()
        val scrollY = parts?.getOrNull(1)?.trim()?.toDoubleOrNull()
        if (scrollX == null || scrollY == null) return null
        return viewportPointForSpace(x, y, space, scrollX, scrollY)
    }

    /**
     * The page's viewport in CSS pixels, or `null` when it cannot be read
     * (detached page, mid-navigation). The pointer plan then enforces only the
     * lower bound, which needs no viewport knowledge.
     */
    private suspend fun pointerViewport(): Pair<Double, Double>? = try {
        val raw = evaluateValue("window.innerWidth + 'x' + window.innerHeight")?.toString().orEmpty()
        val parts = raw.split('x')
        val width = parts.getOrNull(0)?.toDoubleOrNull()
        val height = parts.getOrNull(1)?.toDoubleOrNull()
        if (width != null && height != null && width > 0 && height > 0) width to height else null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A detached page or a mid-navigation context: the plan falls back to the
        // lower bound only, which is all the geometry needs to stay honest.
        logger.debug("pointer viewport unavailable: {}", e.message)
        null
    }

    /**
     * Glide [m] to ([x], [y]) in short steps rather than teleporting, the single
     * pointer-movement policy shared by [mouseMove], the wheel-over-element path and the idle
     * wander.
     *
     * The selected [InteractionHumanizer] decides the trajectory. Two shapes are supported:
     *
     * - an explicit [PointerMovePlan.waypoints] list (the `ghostcursor` provider plans a bent
     *   Bézier with overshoot and variable speed): each point is dispatched as a single-step
     *   move after its own wait, so the page sees exactly that path;
     * - an empty list (the community default): the step count and the per-step wait are handed
     *   to `Mouse.moveTo`, whose base library bends the path itself from 4.11.30 on.
     *
     * The trail may only end at a point inside the viewport, and a requested point outside the
     * viewport is delivered as one extra, snapped dispatch (see [offViewportPointerPlan]).
     * Without that split a human-like glide to `(-20, -20)` passed through a fractional point
     * just outside the left edge, which Chrome rounds and delivers — the page recorded
     * `clientX = -1` while the requested point itself was never delivered (2026-11-20 nightly,
     * reproduced 7/20 on headless Chrome; a single unambiguous off-viewport dispatch only
     * reports the leave).
     *
     * Two cases bypass the humanizer, because it owns its own pacing and would override the
     * caller: a step back onto the page from an off-viewport rest point (it must be a single
     * dispatch, or the multi-step trail crosses the rounding band as well), and the explicit
     * [steps] / [durationMillis] pace `mouseMoveAt` promises. Every other move keeps the
     * human-like pace this class uses everywhere else, so all entry points share one dispatch
     * policy.
     *
     * @param targetWidth the element width when the move is aimed at an element, so a
     *   humanizer can widen the Fitts-law pacing for a small target; `0` when the move has no
     *   element target.
     * @param steps explicit step count; `0` derives one from the distance
     * @param durationMillis total movement duration; `0` uses the humanizer's per-step wait
     */
    private suspend fun glidePointerTo(
        m: Mouse,
        viewport: Pair<Double, Double>?,
        x: Double,
        y: Double,
        targetWidth: Double = 0.0,
        steps: Int = 0,
        durationMillis: Long = 0,
    ) {
        val plan = offViewportPointerPlan(x, y, m.currentX, m.currentY, viewport?.first, viewport?.second)
        val explicitPace = steps > 0 || durationMillis > 0
        if (plan.reenter || explicitPace) {
            val trailDistance = hypot(plan.trailX - m.currentX, plan.trailY - m.currentY)
            val trailSteps = when {
                // A step back onto the page is one dispatch no matter the requested pace:
                // a multi-step trail from an off-viewport point crosses the band as well.
                plan.reenter -> 1
                steps > 0 -> steps
                // A duration-only request derives its step count from the distance — the
                // base's formula, so `--duration` keeps the cadence it always had.
                else -> max(1, min(30, (trailDistance / 20.0).toInt()))
            }
            val trailDelay = when {
                durationMillis > 0 -> (durationMillis / trailSteps).coerceAtLeast(1)
                explicitPace -> 50L
                else -> Random.nextLong(8, 17)
            }
            m.moveTo(plan.trailX, plan.trailY, steps = trailSteps, delayMillis = trailDelay)
        } else {
            val humanized = humanizer.pointerMove(
                PointerMoveRequest(
                    fromX = m.currentX,
                    fromY = m.currentY,
                    toX = plan.trailX,
                    toY = plan.trailY,
                    targetWidth = targetWidth,
                ),
                delaySource,
            )
            when (val dispatch = pointerDispatchFor(plan.trailX, plan.trailY, humanized)) {
                is PointerDispatch.Interpolate ->
                    m.moveTo(dispatch.x, dispatch.y, steps = dispatch.steps, delayMillis = dispatch.delayMillis)

                is PointerDispatch.Waypoints -> dispatch.points.forEach { waypoint ->
                    if (waypoint.delayBeforeMillis > 0) {
                        delay(waypoint.delayBeforeMillis)
                    }
                    m.moveTo(waypoint.x, waypoint.y, steps = 1, delayMillis = 0)
                }
            }
        }
        if (plan.leavesViewport) {
            m.moveTo(
                plan.exitX ?: plan.trailX,
                plan.exitY ?: plan.trailY,
                steps = 1,
                delayMillis = Random.nextLong(8, 17),
            )
        }
    }

    /**
     * Best-effort focus of [selector] before a left-click.  The parent Windows
     * click implementation dispatches a synthetic DOM click, which — unlike a
     * real mouse click — never transfers focus.  Non-focusable targets
     * (e.g. a `<div>` without `tabindex`) are unaffected.
     */
    private suspend fun focusElementBeforeClick(selector: String) {
        try {
            page.focusOnSelector(selector)
        } catch (e: Exception) {
            // Element is not focusable — that's fine for the click itself.
        }
    }

    // ---------------------------------------------------------------------------
    // Click & double-click fixes — upstream pulsar-browser:4.11.x dispatches
    // Windows clicks through pure DOM JS (dispatchDomClick), which never moves
    // the mouse.  Two consequences: CSS :hover stays stuck on whatever element
    // a previous operation hovered (not the element being clicked), and a
    // click whose handler opens a native JS dialog (alert/confirm/prompt)
    // blocks the CDP evaluate until the dialog is handled — the caller hangs
    // for its full HTTP timeout with no explanation.  These overrides move the
    // pointer to the click target first (so hover state reflects the element
    // under the pointer when the click lands) and watch the driver's
    // [dialogHandler] while the click is in flight, responding immediately
    // when the page opens a dialog instead of hanging.
    // ---------------------------------------------------------------------------

    /**
     * Driver-scoped scope for parked click dispatches.  A click that opened a
     * native dialog is *parked* here — still awaiting the CDP response that
     * arrives once the dialog is handled — while the click method returns an
     * early, actionable error.  The scope intentionally outlives any single
     * request: the parked click finishes when the user later runs
     * dialog-accept / dialog-dismiss, so the page state the click was meant to
     * trigger still lands.
     */
    private val clickWatchScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    /**
     * Move the pointer onto the click target before dispatching the
     * click, so the pointer physically rests on the element when its click
     * events fire.  The upstream Windows click path never moves the mouse
     * (pure DOM JS), so without this step CSS `:hover` keeps reflecting the
     * previous operation's element — stale highlights and hover tooltips
     * persist across clicks and snapshots taken right after a click miss the
     * tooltip that a real user would see.
     *
     * The point is jittered inside the element (see [InteractionHumanizer.clickPoint]) rather
     * than always being the exact center, which would repeat the same pixel on every request.
     *
     * Uses the drag-style instant scroll + visibility poll, so the resolved
     * center is stable before the pointer moves.  The pointer move itself stays
     * best-effort: when the element cannot be resolved, lives in a frame, never
     * becomes visible, or the jittered point is covered by an overlay, the
     * pointer is left alone and the upstream DOM click is the correct fallback.
     *
     * A null return therefore means "the trusted pointer path is unusable for
     * this target", *not* "the call may report success": the click family
     * probes the selector before it falls back (see
     * [failIfPointerTargetMissing]), so a target that does not resolve at all
     * fails loudly instead of printing a success tick.
     *
     * @return the point the pointer was actually moved to, which is also the point a trusted click
     *   must press at (see [trustedClickPoint]), or null when the pointer was left alone
     */
    private suspend fun movePointerToClickTarget(selector: String): DragCenter? {
        runCatching {
            evaluateValue(
                selector,
                "function(){ this.scrollIntoView({ block: 'center', behavior: 'instant' }); return true; }",
            )
        }
        // Poll until the resolved center lands inside the viewport (the scroll
        // commits asynchronously on the renderer).  Never re-scrolls inside
        // the poll — that would restart any in-flight scroll animation.
        var center: DragCenter? = null
        for (attempt in 0 until 15) {
            center = resolveDragCenter(selector)
            if (center == null) {
                return null
            }
            val c = center ?: return null
            val visible = c.viewportWidth <= 0 || (
                c.x >= 0 && c.y >= 0 && c.x <= c.viewportWidth && c.y <= c.viewportHeight
                )
            if (visible) {
                break
            }
            delay(150)
        }
        val point = center ?: return null
        val visible = point.viewportWidth <= 0 || (
            point.x >= 0 && point.y >= 0 && point.x <= point.viewportWidth && point.y <= point.viewportHeight
            )
        if (!visible) {
            return null
        }

        // Nudge the pointer inside the element instead of always hitting its exact center: identical
        // coordinates on every request for the same element are a fingerprint. The offset and its
        // clamp to the element box (so `:hover` still applies) belong to the selected
        // [InteractionHumanizer]; the default edition keeps the historical ±2 px / 1 px inset.
        val pointer = humanizer.clickPoint(
            ClickPointRequest(point.x, point.y, point.width, point.height)
        )
        // The element width is handed to the humanizer so a Fitts-law trajectory can spend more
        // events on a small target than on a large one.
        movePointerTo(pointer.x, pointer.y, point.width)

        // `hit` describes the element's centre, which is not the point just hovered any more: the
        // caller re-tests the hit where the pointer actually is before pressing (see
        // [trustedClickPoint]).
        return point.copy(x = pointer.x, y = pointer.y, hit = false)
    }

    /**
     * Fail loudly when [selector] does not resolve to an element, so the
     * click family cannot report success for a typo or a stale ref.
     *
     * The probe is the locator path the read commands use
     * (`evaluateValue(selector, "function(){ return this != null; }")`), so it
     * resolves exactly the locators `get`/`fill` resolve, and the message is
     * the same one the input family throws (see [pointerTargetError]).
     *
     * A probe that *failed* (transport, session or execution-context error)
     * must never break a working click: this is the last step before the
     * upstream DOM path, which is the correct fallback for every element the
     * probe cannot judge, so a failure is only logged and the caller proceeds.
     * Only a probe that ran and did not report the element throws.
     *
     * @param action the user-facing command name used as the message prefix
     * @param selector the selector as the caller typed it
     * @throws WebDriverException when the selector demonstrably resolved to nothing
     */
    @Throws(WebDriverException::class)
    private suspend fun failIfPointerTargetMissing(action: String, selector: String) {
        val probe = runCatching {
            evaluateValue(selector, "function(){ return this == null ? null : (this.isConnected === false ? 'detached' : 'ok'); }")
        }
        if (probe.isFailure) {
            val error = probe.exceptionOrNull()
            invalidSelectorMessage(error)?.let {
                throw WebDriverException(it, error, this@Browser4WebDriver)
            }
            logger.debug(
                "Cannot probe [{}] for {} ({}); using the upstream DOM path",
                selector, action, error?.message
            )
            return
        }

        val message = pointerTargetError(action, selector, probe.getOrNull()) ?: return
        throw WebDriverException(message, driver = this@Browser4WebDriver)
    }

    /**
     * Return the "Invalid CSS selector" message when [error] (or any cause)
     * carries one.  The base DOM handler throws this for selectors Chromium
     * rejects; it must be surfaced as a syntax error instead of being
     * swallowed into a "no element found" fallback.
     */
    private fun invalidSelectorMessage(error: Throwable?): String? {
        var current = error
        while (current != null) {
            val message = current.message.orEmpty()
            if (message.contains("Invalid CSS selector", ignoreCase = true)) {
                return message
            }
            current = current.cause
        }
        return null
    }

    /**
     * Reject a CSS selector that matches more than one element before an
     * interaction dispatches on the first match silently.  Refs (`eN`) and
     * XPath are left to the base resolver; plain CSS is counted through the
     * same CDP DOM path the interaction uses (so frame scope is respected).
     */
    @Throws(WebDriverException::class)
    private suspend fun requireUnambiguousSelector(action: String, selector: String) {
        if (!Browser4WebDriverParsers.isPlainCssSelector(selector)) {
            return
        }
        val nodes = try {
            rpc.invokeOnPage(action) { page.dom.queryLocatorAll(selector) }
        } catch (e: WebDriverException) {
            throw e
        }
        val count = nodes?.size ?: 0
        if (count > 1) {
            throw WebDriverException(
                "$action: selector [$selector] is ambiguous — it matches $count elements. " +
                    "Use a more specific selector (stable id, data-testid, or a scoped CSS path) " +
                    "or pass a snapshot ref; the $action was NOT dispatched to avoid acting on the wrong element.",
                driver = this@Browser4WebDriver
            )
        }
    }

    /**
     * Refuse the synthetic DOM fallback when the resolved element is not
     * hittable at the pointer position (occluded by an overlay or
     * `pointer-events: none`): dispatching the DOM fallback there would report
     * success while a real user click would land on the overlay.  Frame and
     * shadow-root elements are exempt because trusted hit-testing cannot see
     * into them and the DOM fallback addresses the node directly.
     */
    @Throws(WebDriverException::class)
    private suspend fun failIfPointerBlocked(action: String, selector: String, hovered: DragCenter) {
        if (hovered.inFrame || hovered.inShadow) {
            return
        }
        val hit = runCatching { evaluate(hitTestJs(hovered))?.toString() }.getOrNull()
        when (Browser4WebDriverParsers.parseHitTestOutcome(hit)) {
            Browser4WebDriverParsers.HitTestOutcome.HIT -> return
            Browser4WebDriverParsers.HitTestOutcome.INVALID_SELECTOR -> throw WebDriverException(
                "$action: the resolved element path could not be re-tested for [$selector]: $hit",
                driver = this@Browser4WebDriver
            )
            Browser4WebDriverParsers.HitTestOutcome.NO_ELEMENT -> throw WebDriverException(
                "$action: element [$selector] moved or was removed before the click could be dispatched. " +
                    "Re-run the command or refresh the snapshot.",
                driver = this@Browser4WebDriver
            )
            else -> throw WebDriverException(
                "$action: element [$selector] is not clickable at (${hovered.x}, ${hovered.y}): the point is " +
                    "covered by another element or the target has pointer-events: none. The click was NOT " +
                    "dispatched to avoid clicking the wrong element; dismiss the overlay or use a different locator.",
                driver = this@Browser4WebDriver
            )
        }
    }

    /**
     * Run a click-family [block] in the background while watching the driver's
     * [dialogHandler] for a native dialog opened by the click.
     *
     * A dialog-opening click blocks the renderer's main thread at the
     * `alert()`/`confirm()`/`prompt()` call, so the CDP evaluation never
     * returns until the dialog is handled — without this watch the caller
     * hangs for its full HTTP timeout.  Here the click is parked in
     * [clickWatchScope] and the watch responds as soon as the dialog event
     * arrives:
     *
     *  - auto-dismiss mode ([DialogHandler.isAutoDismissEnabled]): the dialog
     *    is accepted immediately, so the parked click completes and the
     *    overall click succeeds (this makes `--auto-dismiss-dialogs` actually
     *    work for dialog-triggering clicks, which the upstream drain — only
     *    run after a completed click — cannot unblock).
     *  - otherwise a [WebDriverException] with an actionable message is
     *    thrown *without* cancelling the parked click.  The CDP evaluation is
     *    blocked on the dialog and stays in flight; a later
     *    dialog-accept/dialog-dismiss unblocks it, the click completes, and
     *    the page state updates as if the click had never been interrupted.
     *
     * Stale dialogs are drained first so the watch can only ever report a
     * dialog opened by *this* click (the upstream implementation repeats the
     * drain at the start of every click).
     */
    private suspend fun <T> withDialogWatch(action: String, block: suspend () -> T): T {
        dialogHandler.dismissAllPending()
        val outcome = CompletableDeferred<Result<T>>()
        clickWatchScope.launch {
            outcome.complete(runCatching { block() })
        }
        while (true) {
            val dialog = dialogHandler.peekPendingDialog()
            if (dialog != null) {
                if (dialogHandler.isAutoDismissEnabled) {
                    // Auto-dismiss mode: accept the dialog so the parked click
                    // can resume; keep watching in case the handler opens more.
                    dialogHandler.acceptDialog()
                    delay(150)
                    continue
                }
                // The page opened a dialog and the click is paused on it.
                // Report promptly (the caller would otherwise hang for its
                // full HTTP timeout) but leave the click parked — see the
                // KDoc above.
                val type = dialog.type
                val dialogMessage = dialog.message.takeIf { it.isNotBlank() }
                val detail = if (dialogMessage != null) {
                    val clipped = if (dialogMessage.length > 100) dialogMessage.take(100) + "..." else dialogMessage
                    ": \"$clipped\""
                } else {
                    ""
                }
                throw WebDriverException(
                    "The $action opened a native $type dialog$detail and is paused until the dialog is handled. " +
                        "Run 'dialog-accept' (or 'dialog-dismiss') to let the click finish; do not re-run the click.",
                    driver = this@Browser4WebDriver,
                )
            }
            if (outcome.isCompleted) {
                break
            }
            delay(150)
        }
        return outcome.await().getOrThrow()
    }

    /**
     * Left-click [count] times on [selector], with the pointer moved onto the
     * element first and native dialogs reported as they open (see
     * [movePointerToClickTarget] and [withDialogWatch]).
     *
     * The click itself is dispatched as trusted CDP input when the element can be clicked at its
     * own coordinates, and falls back to the upstream DOM path otherwise (see [clickTrusted]).
     * That fallback is only taken for a target that resolved: when the pointer could not be placed
     * on the element *and* the trusted dispatch was not possible, the selector is probed and an
     * unresolvable target is reported instead of silently no-oping (see
     * [failIfPointerTargetMissing]).
     */
    @Volatile
    private var lastClickFallbackWarning: String? = null

    /**
     * Consume the warning left by the most recent click when it had to use the synthetic
     * DOM fallback instead of trusted mouse input.  Tool wrappers surface this text to the
     * caller so a degraded dispatch is never silent (checklist D4).
     */
    fun consumeClickFallbackWarning(): String? {
        val warning = lastClickFallbackWarning
        lastClickFallbackWarning = null
        return warning
    }

    @Throws(WebDriverException::class)
    override suspend fun click(selector: String, count: Int) {
        lastClickFallbackWarning = null
        requireUnambiguousSelector("click", selector)
        val hovered = movePointerToClickTarget(selector)
        withDialogWatch("click") {
            if (!clickTrusted(selector, count, trustedClickPoint(hovered))) {
                if (hovered == null) {
                    failIfPointerTargetMissing("click", selector)
                } else {
                    failIfPointerBlocked("click", selector, hovered)
                }
                recordClickFallbackWarning(selector, hovered)
                super.click(selector, count)
            }
        }
    }

    private fun recordClickFallbackWarning(selector: String, hovered: DragCenter?) {
        val reason = when {
            hovered == null -> "the target could not be sampled for trusted hit-testing"
            hovered.inFrame -> "element is inside an iframe (trusted hit-test cannot cross the frame boundary)"
            hovered.inShadow -> "element is inside a shadow root (trusted hit-test cannot cross the shadow boundary)"
            trustedClickSupported == false -> "this browser session did not honor trusted CDP mouse input"
            else -> "trusted hit-test could not confirm the element at the pointer position"
        }
        lastClickFallbackWarning =
            "Warning: click on [$selector] used the synthetic DOM fallback instead of trusted mouse input ($reason)."
        logger.warn(lastClickFallbackWarning)
    }

    /**
     * Left-click [count] times on [selector] with a modifier key held.
     *
     * Modifier clicks stay on the upstream path: the CDP modifier bitmask has no DOM equivalent, so
     * upstream already dispatches those through CDP for every platform.
     */
    @Throws(WebDriverException::class)
    override suspend fun click(selector: String, modifier: String) {
        lastClickFallbackWarning = null
        requireUnambiguousSelector("click", selector)
        val hovered = movePointerToClickTarget(selector)
        if (hovered == null) {
            failIfPointerTargetMissing("click", selector)
        } else {
            failIfPointerBlocked("click", selector, hovered)
        }
        withDialogWatch("click") { super.click(selector, modifier) }
    }

    /** The cached trusted-click capability of this driver; null until an attempt was verified. */
    @Volatile
    private var trustedClickSupported: Boolean? = null

    /**
     * The point a trusted click must press at — the point the pointer was moved to — or null when
     * the trusted path must not be used for it (capability already refuted, no hover point, a
     * frame-resident element, or the element is not hit at that point: see
     * [canClickWithTrustedInput]).
     *
     * Pressing at the hover point instead of the element's centre is what keeps the jitter in the
     * event trail: Chrome moves the pointer to the pressed coordinates before `mousedown`, so a
     * press at the centre emits a second `mousemove` back to the exact centre and repeats the same
     * pixel on every click.
     *
     * The jittered point is no longer the centre the element was resolved at, so the hit test is
     * repeated there ([hitAt]) and a miss — an overlay covering the element's edge,
     * `pointer-events: none`, an async layout shift — falls back to the DOM path instead of
     * clicking whatever is on top.
     */
    private suspend fun trustedClickPoint(hovered: DragCenter?): DragCenter? {
        if (trustedClickSupported == false || hovered == null) {
            return null
        }

        return hovered.copy(hit = hitAt(hovered)).takeIf { canClickWithTrustedInput(it) }
    }

    /**
     * Whether the element [point] was resolved from is still the topmost element at [point]'s
     * coordinates. A probe that cannot run or cannot resolve the element is reported as a miss,
     * which falls back to the DOM path (the click then lands on the element itself).
     */
    private suspend fun hitAt(point: DragCenter): Boolean {
        val raw = runCatching { evaluate(hitTestJs(point))?.toString() }.getOrNull()
        val outcome = Browser4WebDriverParsers.parseHitTestOutcome(raw)
        if (outcome == Browser4WebDriverParsers.HitTestOutcome.INVALID_SELECTOR) {
            logger.warn("hit-test could not parse the generated CSS path '{}': {}", point.cssPath, raw)
        }
        return outcome == Browser4WebDriverParsers.HitTestOutcome.HIT
    }

    /**
     * Dispatch [count] clicks (a double-click for `count == 2`) on [selector] as trusted CDP input
     * and report whether the page received them.
     *
     * ## Why
     *
     * Upstream clicks through synthetic DOM events on Windows
     * (`emulator.click(..., dispatchCdpMouseEvents = false)` + `dispatchDomClick`) because CDP
     * press/release were believed not to trigger DOM clicks in headless Chrome there. Measured on
     * Chrome 153 / Windows headless, `Input.dispatchMouseEvent` `mousePressed` + `mouseReleased`
     * produces `mousedown`, `mouseup` **and** `click` with `isTrusted: true`, so the workaround is
     * obsolete: a page that records `event.isTrusted` (a honeypot button, a bot-detection beacon)
     * sees synthetic events immediately. The same applies to `dblclick`.
     *
     * ## Verification and fallback
     *
     * `Input.dispatchMouseEvent` says nothing about delivery, so the first dispatch on a driver is
     * verified with a one-shot page probe ([trustedClickProbeInstallJs]): when no trusted mouse
     * event reached the page, the capability is cached as unsupported and the caller falls back to
     * the DOM path — a click that never happened cannot double-fire. A dispatch that cannot be
     * verified at all (a page that removed the probe) is reported as delivered and re-probed next
     * time, because dispatching a second click is the worse failure mode.
     *
     * @param button the mouse button to press (`"left"`, `"right"`, or `"middle"`); Chrome derives
     *   `contextmenu` from a trusted right-button press and `auxclick` from a middle-button one.
     * @return true when the click was dispatched and received (or sent but not verifiable)
     */
    private suspend fun clickTrusted(selector: String, count: Int, point: DragCenter?, button: String = "left"): Boolean {
        if (trustedClickSupported == false || point == null) {
            return false
        }

        val verify = trustedClickSupported == null
        if (verify && runCatching { evaluate(trustedClickProbeInstallJs()) }.isFailure) {
            logger.debug("Cannot install the trusted-click probe on [{}], using the DOM click path", selector)
            return false
        }

        // The `buttons` bitfield while the button is held: 1 = left, 2 = right, 4 = middle.
        val pressedButtons = when (button) {
            "right" -> 2
            "middle" -> 4
            else -> 1
        }
        var sent = 0
        try {
            repeat(count) { index ->
                val clickCount = index + 1
                browserProtocol.executeCdpCommand(
                    "Input.dispatchMouseEvent", mouseEvent("mousePressed", point, clickCount, pressedButtons, button)
                )
                sent += 1
                // Hold the button before releasing: a press released within the same
                // millisecond is a bot fingerprint — the default humanizer uses the "click"
                // delay bucket (90-180 ms by default).
                delay(humanizer.pressHoldMillis(delaySource))
                browserProtocol.executeCdpCommand(
                    "Input.dispatchMouseEvent", mouseEvent("mouseReleased", point, clickCount, buttons = 0, button)
                )
                sent += 1
                if (index + 1 < count) {
                    // Pace multi-click rounds: a real double click has a human gap
                    // between rounds, not a 0 ms burst.
                    delay(humanizer.multiClickGapMillis(delaySource))
                }
            }
        } catch (e: Exception) {
            if (sent == 0) {
                logger.warn(
                    "Trusted click on [{}] could not be dispatched ({}), using the DOM click path",
                    selector, e.message
                )
                return false
            }

            throw WebDriverException(
                "Trusted click on [$selector] failed after $sent input event(s): the page may be in a " +
                    "partially pressed state. Original error: ${e.message}",
                e, driver = this,
            )
        }

        if (!verify) {
            return true
        }

        return when (runCatching { evaluate(trustedClickProbeReadJs())?.toString() }.getOrNull()) {
            "trusted" -> {
                trustedClickSupported = true
                true
            }

            "none" -> {
                trustedClickSupported = false
                logger.info(
                    "Trusted CDP clicks are not delivered to this page's browser; [{}] uses the DOM " +
                        "click path for the rest of the session", selector
                )
                false
            }

            else -> {
                logger.warn(
                    "Trusted click on [{}] could not be verified (the page removed the probe); assuming " +
                        "it was delivered to avoid a second click", selector
                )
                true
            }
        }
    }

    /** One `Input.dispatchMouseEvent` parameter map for a [button] event at [point]. */
    private fun mouseEvent(
        type: String,
        point: DragCenter,
        clickCount: Int,
        buttons: Int,
        button: String = "left",
    ): Map<String, Any?> =
        mapOf(
            "type" to type,
            "x" to point.x,
            "y" to point.y,
            "button" to button,
            "buttons" to buttons,
            "clickCount" to clickCount,
        )

    /**
     * Double-click [selector] (with an optional [modifier]); see [click] for the pointer-move and
     * dialog-watch behaviour.
     *
     * The double-click is dispatched as trusted CDP input when the element can be clicked at its
     * own coordinates (see [clickTrusted]); a modifier click keeps the upstream path, which already
     * uses CDP on every platform because the modifier bitmask has no DOM equivalent.
     *
     * Like [click], the upstream fallback is only taken for a target that resolved: a selector
     * that does not resolve at all is reported instead of printing a success tick (see
     * [failIfPointerTargetMissing]).
     */
    @Throws(WebDriverException::class)
    override suspend fun dblclick(selector: String, modifier: String) {
        requireUnambiguousSelector("dblclick", selector)
        val hovered = movePointerToClickTarget(selector)
        withDialogWatch("dblclick") {
            if (!(modifier.isBlank() && clickTrusted(selector, 2, trustedClickPoint(hovered)))) {
                if (hovered == null) {
                    failIfPointerTargetMissing("dblclick", selector)
                } else {
                    failIfPointerBlocked("dblclick", selector, hovered)
                }
                super.dblclick(selector, modifier)
            }
        }
    }

    /**
     * Hover the pointer over the element identified by [selector].
     *
     * The upstream implementation moves the emulated pointer onto the resolved
     * element, so — unlike a click — it has no synthetic DOM fallback: a
     * selector that matches nothing simply does nothing while the command
     * reports success.  [selector] is therefore probed first with the same
     * locator path the read commands use, and an unresolvable target fails
     * loudly (see [failIfPointerTargetMissing]) instead of printing
     * "✓ Hovered ...".  Resolvable targets are handed to the upstream
     * implementation unchanged.
     */
    @Throws(WebDriverException::class)
    override suspend fun hover(selector: String) {
        requireUnambiguousSelector("hover", selector)
        failIfPointerTargetMissing("hover", selector)
        super.hover(selector)
    }

    /**
     * Tick the checkbox/radio matched by [selector].
     *
     * `setChecked` resolves the element through the same tolerant locator path as
     * the upstream click, so a selector that matches nothing returns without an
     * error and the command printed "✓ Checked ..." and exited 0.  The target is
     * probed first (see [failIfPointerTargetMissing]); a resolvable target is
     * handed to the upstream implementation unchanged.
     */
    @Throws(WebDriverException::class)
    override suspend fun check(selector: String) {
        requireUnambiguousSelector("check", selector)
        failIfPointerTargetMissing("check", selector)
        super.check(selector)
    }

    /** Clear the checkbox matched by [selector]; see [check] for the fail-loud contract. */
    @Throws(WebDriverException::class)
    override suspend fun uncheck(selector: String) {
        requireUnambiguousSelector("uncheck", selector)
        failIfPointerTargetMissing("uncheck", selector)
        super.uncheck(selector)
    }

    /**
     * Move focus to the element matched by [selector].
     *
     * The upstream implementation is explicitly silent (`invokeDeferredSilently`),
     * so an unresolvable selector was indistinguishable from a focused element —
     * the command printed a success tick for a target that does not exist.  The
     * probe makes the miss loud (see [failIfPointerTargetMissing]) while a
     * resolvable, non-focusable element keeps behaving exactly as before.
     */
    @Throws(WebDriverException::class)
    override suspend fun focus(selector: String) {
        requireUnambiguousSelector("focus", selector)
        failIfPointerTargetMissing("focus", selector)
        super.focus(selector)
    }

    // ---------------------------------------------------------------------------
    // Keyboard fixes — the upstream pulsar-browser:4.11.2 Keyboard / PulsarWebDriver
    // lack the fixes from c9e32e070 (PR #564).  These overrides bridge the gap
    // until a new pulsar-browser release incorporates them upstream.
    // ---------------------------------------------------------------------------

    /**
     * Shared [Keyboard] instance for this driver.
     *
     * The upstream [PulsarWebDriver.keyDown] / [keyUp] dispatch stateless JS
     * [KeyboardEvent]s, and the upstream [PulsarWebDriver.press] reads the
     * modifier state from a *private* Keyboard instance that keyDown never
     * touches.  Keeping one [Keyboard] for keyDown/keyUp/press here makes
     * `Keyboard.pressedModifiers` track held modifiers so that sequences like
     * `keyDown("Control")` → `press("a")` produce DOM events with
     * `ctrlKey: true`.
     */
    private val keyboard: Keyboard by lazy { Keyboard(browserProtocol) }

    /**
     * Dispatch a keyDown for [key] through the stateful [Keyboard.down]
     * path so held modifiers (Control, Alt, Meta, Shift) are tracked and
     * applied to subsequent [press] calls.
     */
    override suspend fun keyDown(key: String) {
        rpc.invokeOnPage("keyDown") { keyboard.down(key) }
    }

    /**
     * Dispatch a keyUp for [key] through the stateful [Keyboard.up] path,
     * matching [keyDown] so released modifiers are cleared again.
     */
    override suspend fun keyUp(key: String) {
        rpc.invokeOnPage("keyUp") { keyboard.up(key) }
    }

    /**
     * Press [key], optionally on the element identified by [selector], using
     * the shared [keyboard] so that modifiers held via [keyDown] are applied.
     *
     * When [selector] is provided the element is focused first, and the
     * cursor is moved to the end ONLY for single printable characters —
     * navigation keys (Home, End, ArrowLeft, Delete, …) preserve the current
     * cursor position so chains like Home→Delete work as expected.
     *
     * Mirrors the parent's Enter-key safety net: a CDP-dispatched `Enter` does
     * not reliably trigger the browser's implicit form submission (HTML
     * §4.10.2.2), so [trySubmitFormOnEnter] explicitly submits the nearest form.
     */
    @Throws(WebDriverException::class)
    override suspend fun press(key: String, selector: String?) {
        if (selector.isNullOrBlank()) {
            rpc.invokeOnPage("press") {
                keyboard.press(key, humanizer.keyPressDelayMillis(delaySource))
                if (key == "Enter") trySubmitFormOnEnter()
                gap("press")
            }
            return
        }

        rpc.invokeOnElement(selector, "press", focus = true) {
            if (key.length == 1 && !Character.isISOControl(key[0])) {
                try {
                    evaluate(
                        """
                        (function(){
                            var el = document.querySelector('${escapeJsSelector(selector)}');
                            if (!el) return;
                            if (typeof el.setSelectionRange === 'function') {
                                el.setSelectionRange(99999, 99999);
                            }
                        })()
                        """.trimIndent()
                    )
                } catch (_: Exception) {
                    // Non-text elements (buttons, divs) don't support setSelectionRange.
                    // Silently ignore — the press will still work for non-text targets.
                }
            }

            keyboard.press(key, humanizer.keyPressDelayMillis(delaySource))
            if (key == "Enter") trySubmitFormOnEnter()
            gap("press")
        }
    }

    /**
     * Type text into the element identified by [selector] with correct Unicode
     * surrogate-pair handling.
     *
     * The upstream [PulsarWebDriver.type] delegates to `Keyboard.type()` which
     * walks the string with `charAt()`, splitting surrogate pairs (emoji, CJK
     * supplementary ideographs) into invalid halves that cause CDP
     * `Input.insertText` to fail.  This method walks by code point via
     * [String.codePointAt] and inserts each complete code point in a single
     * CDP call.
     *
     * For ASCII-only text this is functionally identical to the parent
     * implementation; callers that know their text is BMP-safe may prefer
     * to delegate directly.
     */
    @Throws(WebDriverException::class)
    suspend fun typeSafe(text: String, selector: String) {
        noteInteraction()
        // Focus the element without repositioning the cursor.
        // The parent type(text, selector) always clicks the right edge +
        // setSelectionRange(99999,99999), which breaks chained operations
        // like ArrowLeft→type that rely on preserving cursor position.
        // insertText() respects the existing cursor position, so text
        // appends when cursor is at end and inserts when cursor was moved.
        rpc.invokeOnElement(selector, "type", focus = true) {
            // Type code point by code point — avoids the charAt() surrogate-splitting
            // bug in the upstream Keyboard.type().
            for (charString in codePoints(text)) {
                if (Character.isISOControl(charString.codePointAt(0))) {
                    press(charString)
                } else {
                    browserProtocol.insertText(charString)
                }

                // The humanizer decides the inter-character pace: the default edition uses the
                // "type" delay bucket and doubles it for a supplementary character, which gives
                // the renderer time for the second UTF-16 unit. A 0 ms delay drops `input`
                // events on some pages, so even a non-humanizing provider must return a usable
                // value (see InteractionHumanizer.typeCharDelayMillis).
                delay(humanizer.typeCharDelayMillis(charString, delaySource))
            }
        }
    }

    /**
     * Type [text] into the element identified by [selector] with a pluggable
     * insertion strategy and optional read-back verification.
     *
     * ## Methods
     * - `chars` — per-code-point `Input.insertText` with randomized 90-240ms
     *   delays (the classic [typeSafe] path; keeps the cursor semantics for
     *   chained operations like `ArrowLeft` → type).
     * - `exec` — one `document.execCommand('insertText')` call for the WHOLE
     *   text after focusing and collapsing the cursor to the end.  Fast and
     *   reliable on contenteditable editors that accept `beforeinput`
     *   `insertText` transactions (X.com composer and many DraftJS/ProseMirror
     *   based editors), but produces NO keyboard event chain — sites that
     *   require key events (shortcuts, autocomplete) may not react to it.
     * - `auto` (default) — `exec` when the text is long (>150 chars) or
     *   multi-line AND the target can hold the text (textarea/contenteditable,
     *   or input without newlines — `<input>` drops newlines); otherwise
     *   `chars`.
     *
     * ## Verification
     * When [verify] is true the driver reads the element text back after the
     * insert (normalized: NBSP→space, CRLF→LF, trailing whitespace trimmed)
     * and compares it against `old + text`.  Any mismatch throws
     * [IllegalStateException] — typing never fails silently.  Verification is
     * off by default so existing callers keep their current behavior; the
     * `exec` path still throws immediately when the editor rejects the insert
     * (returned false / not editable) regardless of [verify].
     *
     * @throws IllegalArgumentException for an unknown method, an unresolvable
     *   target, a non-editable/disabled/read-only target, or an exec insert
     *   the editor rejected.
     * @throws IllegalStateException when [verify] is true and the read-back
     *   does not match.
     */
    @Throws(WebDriverException::class)
    suspend fun typeAuto(selector: String, text: String, method: String = "auto", verify: Boolean = false) {
        require(selector.isNotBlank()) { "typeAuto requires a selector (verification needs a read-back target)" }
        require(text.isNotEmpty()) { "typeAuto requires non-empty text" }
        val mode = method.lowercase()
        require(mode in TYPE_METHODS) { "type method must be one of ${TYPE_METHODS.joinToString("|")} (got '$method')" }
        requireUnambiguousSelector("type", selector)

        // Probe the target once: kind / disabled / readOnly / current text.
        val probeResult = evaluateValue(selector, inputTargetProbeJs())
        inputTargetError("type", selector, probeResult)?.let { throw IllegalArgumentException(it) }
        val probe = probeResult as Map<*, *>
        val kind = (probe["kind"] as? String) ?: "other"
        val oldText = (probe["text"] as? String) ?: ""

        val hasNewline = text.contains('\n') || text.contains('\r')
        val isLong = text.length > TYPE_EXEC_LONG_THRESHOLD
        // exec cannot deliver newlines into <input> (they are dropped silently).
        val execCapable = kind == "contenteditable" || kind == "textarea" || (kind == "input" && !hasNewline)
        val useExec = when {
            kind == "other" -> false
            mode == "exec" -> true
            mode == "auto" -> execCapable && (isLong || hasNewline)
            else -> false
        }

        if (useExec) {
            val execResult = evaluateValue(selector, typeExecJs(text))
            val exec = execResult as? Map<*, *>
            if (exec?.get("ok") != true) {
                val reason = (exec?.get("reason") as? String) ?: "editor rejected the bulk insert"
                throw IllegalArgumentException(
                    "type (method=$mode): bulk insert into [$selector] failed: $reason. " +
                        "The page may need per-character input — use method=chars (browser4-cli type --method chars) " +
                        "or paste the content manually."
                )
            }
        } else {
            // Per-code-point typing (also the fallback for non-editable-looking
            // targets like plain divs, preserving legacy behavior).
            typeSafe(text, selector)
        }

        if (verify) {
            verifyTypedText(selector, oldText, text)
        }
    }

    /**
     * Read back the element text after a type operation and compare it with
     * `old + text` (both normalized); throw on mismatch so typing never fails
     * silently.  See [typeAuto] for the normalization rules.
     */
    private suspend fun verifyTypedText(selector: String, oldText: String, typedText: String) {
        val newValue = evaluateValue(selector, typeReadBackJs())
        val newText = newValue as? String ?: ""
        val expected = (normalizeEditorText(oldText) + normalizeEditorText(typedText)).trimEnd()
        val actual = normalizeEditorText(newText).trimEnd()
        if (actual != expected) {
            throw IllegalStateException(
                "type: verification failed — the editor content does not match the typed text.\n" +
                    "  expected (suffix): ...${expected.takeLast(120)}\n" +
                    "  actual   (suffix): ...${actual.takeLast(120)}\n" +
                    "The page may have rewritten, truncated, or dropped characters. " +
                    "If the editor is a rich-text composer, retry with method=exec " +
                    "(browser4-cli type --method exec) or check the element constraints."
            )
        }
    }

    /**
     * Press a [key] on the element identified by [selector] — an alias of
     * [press] kept for backward compatibility with the original
     * Browser4WebDriver extension surface.
     */
    @Throws(WebDriverException::class)
    suspend fun pressSafe(key: String, selector: String) {
        requireUnambiguousSelector("press", selector)
        press(key, selector)
    }

    /**
     * Fill the element identified by [selector] with [text], respecting the
     * element's user-input constraints:
     *
     * - `readonly` and `disabled` elements keep their current value (user
     *   input is blocked, and a programmatic assignment would silently
     *   bypass that constraint).
     * - `maxlength` is honored so a long string cannot silently overflow
     *   (browsers enforce it for user input but not for programmatic
     *   `value` assignment).
     * - number / range inputs use `valueAsNumber` to avoid string-coercion
     *   edge cases that can leave the value empty.
     * - contenteditable elements get their text content replaced.
     *
     * The element is resolved via [PulsarWebDriver.evaluateValue], which
     * supports CSS selectors, XPath, and `backend:nodeId` / `e123` locators
     * (unlike a raw `document.querySelector`), and evaluates with `this`
     * bound to the target element.
     *
     * The target is probed **before** the write, so a selector that matches
     * nothing (a typo, or a stale snapshot ref) or an element that refuses
     * input fails loudly instead of reporting success for a no-op — the fill
     * JS cannot tell the difference from inside the page, and the CLI prints
     * "✓ Filled ..." for any successful call.
     *
     * The write is then **read back** from the page.  An element that is still
     * empty after a non-empty write always fails (the page dropped it), and
     * [verify] additionally fails when the content does not match — a framework
     * editor can truncate or rewrite what it was given, and "the JS ran" is not
     * evidence that the site received the text.  See
     * [Browser4WebDriverParsers.fillVerificationError] for the rules.
     *
     * @param verify fail when the read-back differs from the written text, not
     *   only when the write vanished entirely
     * @throws IllegalArgumentException when the locator resolves to nothing, or
     *   to an element whose user input is blocked (disabled / read-only), or the
     *   page rejects the write
     * @throws IllegalStateException when the write did not land (see above)
     */
    @Throws(WebDriverException::class)
    suspend fun fillSafe(selector: String, text: String, verify: Boolean = false) {
        requireUnambiguousSelector("fill", selector)
        inputTargetError("fill", selector, evaluateValue(selector, inputTargetProbeJs()))
            ?.let { throw IllegalArgumentException(it) }
        val result = evaluateValue(selector, fillValueJs(text)) as? Map<*, *>
            ?: throw IllegalStateException(
                "fill: the page returned no result for [$selector] — the write cannot be confirmed. " +
                    "Re-run `snapshot -v 0` to refresh the ref."
            )
        if (result["ok"] != true) {
            val reason = result["reason"] as? String ?: "the page rejected the write"
            throw IllegalArgumentException("fill: cannot write into [$selector]: $reason")
        }
        val maxLength = (result["maxLength"] as? Number)?.toInt() ?: -1
        val expected = if (maxLength > 0) text.take(maxLength) else text
        val actual = result["text"] as? String ?: ""
        fillVerificationError(selector, expected, actual, verify)?.let { throw IllegalStateException(it) }
    }

    // ---------------------------------------------------------------------------
    // Navigation settle — after a navigation-triggering action, detect whether
    // the page started navigating and wait for the DOM to settle.  Moved from
    // BrowserTabToolExecutor.waitForPotentialNavigation so every driver caller
    // (not just the tool layer) gets the same post-navigation wait.
    // ---------------------------------------------------------------------------

    /**
     * After a navigation-triggering action, detect whether the page started
     * navigating and wait for the DOM to settle before returning.
     *
     * Algorithm:
     * 1. Check if the URL already changed — if so the navigation is complete,
     *    wait for `body` + a short settle delay.
     * 2. If the URL is unchanged, eval `document.readyState`. While the document
     *    is not `complete`, the navigation may be in flight — poll readyState
     *    until the document is at least parsed (`interactive`) or fully loaded
     *    (`complete`), bounded by [pollTimeoutMillis].
     * 3. Otherwise no navigation occurred — return immediately (no unnecessary
     *    delay).
     *
     * `interactive` counts as ready on purpose: the document is parsed and the
     * DOM is usable, while `complete` additionally waits for every sub-resource.
     * One image whose host is slow or unreachable keeps readyState at `loading`
     * for as long as the browser lets it, which used to cost ~30 s
     * ([pollTimeoutMillis]) on every navigation of such a page. The URL-changed
     * branch above already stops at the body, and [waitForDomQuiet] still covers
     * sub-resources that do arrive.
     *
     * Do NOT use [waitForNavigation] here: the no-arg overload's predicate is
     * `"" != currentUrl()`, true as soon as the page has any URL, so it returns
     * immediately without waiting; and the oldUrl overload can never complete
     * for a same-URL navigation (reload, same-URL goto, fragment/SPA
     * navigation that keeps the URL). Polling `document.readyState` covers both
     * URL-changing and same-URL navigations.
     *
     * @param urlBefore The URL observed before the action, used to detect a
     *   completed URL-changing navigation.
     * @param pollTimeoutMillis Upper bound for the readyState poll when the URL
     *   is unchanged and the document is still loading.
     */
    @Throws(WebDriverException::class)
    suspend fun waitForNavigationSettled(urlBefore: String, pollTimeoutMillis: Long = 30_000L) {
        // Wait for a while for the action effects
        delay(200)

        try {
            val urlAfter = currentUrl()
            if (urlAfter != urlBefore) {
                // URL already changed — navigation completed, wait for DOM to be ready.
                // Use a shorter timeout here since the navigation itself has already
                // finished; we only need the new page's body element to appear.
                waitForSelector("body", NAVIGATION_DOM_READY_TIMEOUT_MS)
                waitForDomQuiet()
                return
            }

            // URL unchanged — a same-URL navigation (reload, same-URL goto,
            // fragment/SPA navigation that keeps the URL) may be in flight, and
            // the document may still be fetching sub-resources.
            val readyState = evaluateValue("document.readyState") as? String
            if (readyState == "loading" || readyState == "interactive") {
                // Navigation may be in flight. Do NOT use waitForNavigation(urlBefore, ...)
                // here: its predicate is `currentUrl() != urlBefore`, which can
                // never become true for a same-URL navigation (reload, same-URL
                // goto, fragment/SPA navigation that keeps the URL) — the wait
                // would burn the whole timeout silently. Poll document.readyState
                // instead, which covers both same-URL and URL-changing navigations.
                //
                // Stop at "interactive": the document is parsed and its DOM is
                // usable, while "complete" waits for every sub-resource — one image
                // on an unreachable host keeps the document "loading" for tens of
                // seconds (see the KDoc above).
                var settledState: String? = null
                val deadline = System.currentTimeMillis() + pollTimeoutMillis
                while (System.currentTimeMillis() < deadline) {
                    val state = evaluateValue("document.readyState") as? String
                    if (state == "complete" || state == "interactive") {
                        settledState = state
                        break
                    }
                    delay(200)
                }

                // A URL change is expected only for link/form navigations; a
                // same-URL navigation (e.g. refresh) legitimately keeps the URL.
                if (settledState != null) {
                    if (settledState == "interactive") {
                        // Parsed but still loading sub-resources — usable, so proceed.
                        // debug, not warn: a stuck image is common on the real web and
                        // this is no longer a failure of the navigation.
                        logger.debug(
                            "waitForNavigationSettled: document parsed while sub-resources are still " +
                                "loading (url='{}'), proceeding",
                            urlAfter
                        )
                    }
                    // The body exists once the document is parsed; a short DOM-ready
                    // budget is enough. Do NOT use the full pollTimeoutMillis here: the
                    // poll already consumed that budget, and stacking another wait
                    // doubles the dead time when the body never appears.
                    waitForSelector("body", NAVIGATION_DOM_READY_TIMEOUT_MS)
                    waitForDomQuiet()
                } else {
                    // The document never became ready — the navigation appears
                    // to have failed (e.g. the page context is wedged and evals
                    // return null). Do NOT pile waitForSelector("body", 30s) on
                    // top of the exhausted poll: the page is stuck, another
                    // full-timeout wait would double the dead time for every
                    // navigation-triggering action. Surface the warning and let
                    // the caller recover (reload, reopen the tab).
                    val finalUrl = currentUrl()
                    logger.warn(
                        "waitForNavigationSettled: document never became ready after the action " +
                            "(url='{}'). Navigation may have failed silently.",
                        finalUrl
                    )
                }
            } else {
                // No navigation detected. The action may have been a no-op (e.g. retry
                // computed a wrong targetIndex). Log at debug for diagnostics.
                logger.debug(
                    "waitForNavigationSettled: no navigation detected. " +
                        "urlBefore='{}', urlAfter='{}', readyState='{}'",
                    urlBefore,
                    urlAfter,
                    readyState
                )
            }
        } catch (e: Exception) {
            // Best-effort: navigation detection failures should not break the command
            logger.debug("waitForNavigationSettled: exception while checking navigation: {}", e.message)
        }
    }

    /**
     * Wait until the document stops changing, capped by [NAVIGATION_DOM_SETTLE_CAP_MS].
     *
     * Replaces the fixed one-second sleep that followed every navigation.  The
     * signature combines `readyState`, the element count and the resource count,
     * so it covers the two cases the fixed sleep was covering: (a) the immediate
     * post-load DOM mutations of a static page, (b) a page that is still fetching
     * sub-resources and will render more when they arrive.  Two identical
     * consecutive samples mean "quiet enough"; a page that keeps mutating
     * (dashboards, animations) is bounded by the budget.
     *
     * An evaluation failure ends the wait instead of throwing: the caller has
     * already verified the body exists, and the old behaviour was a silent sleep.
     */
    private suspend fun waitForDomQuiet() {
        val deadline = System.currentTimeMillis() + NAVIGATION_DOM_SETTLE_CAP_MS
        var previous: String? = null
        while (System.currentTimeMillis() < deadline) {
            val signature = try {
                evaluateValue(
                    "document.readyState + '|' + document.querySelectorAll('*').length + '|' + " +
                        "performance.getEntriesByType('resource').length"
                ) as? String
            } catch (e: Exception) {
                return
            } ?: return
            if (signature == previous) {
                return
            }
            previous = signature
            delay(DOM_QUIET_POLL_MS)
        }
    }

    // ---------------------------------------------------------------------------
    // Enter-submit fallback — a CDP-dispatched Enter does not reliably trigger
    // the browser's implicit form submission (HTML §4.10.2.2), and JS-heavy
    // SPAs may intercept both.  submitFormFallback is the last-resort path used
    // by the tool layer after `press("Enter")` did not navigate.
    // ---------------------------------------------------------------------------

    /**
     * Submit the nearest form of the element matched by [selector] by dispatching
     * DOM keyboard events (keydown/keypress/keyup) and calling
     * `form.requestSubmit()` (with `form.submit()` fallback).  Used when a
     * CDP-dispatched Enter did not cause navigation — JS-heavy SPAs may intercept
     * both the trusted key event and the implicit form submission.
     *
     * @param selector A CSS selector for the filled element whose form is submitted.
     * @return false when the element is not found, true otherwise (form may or may
     *   not exist — the dispatch still runs).
     */
    @Throws(WebDriverException::class)
    suspend fun submitFormFallback(selector: String): Boolean {
        val result = evaluate(submitFormFallbackJs(selector))
        return result == true
    }

    // ---------------------------------------------------------------------------
    // Console message buffer — captured over CDP, the page is left untouched.
    // ---------------------------------------------------------------------------

    /** Buffered console messages, fed by the `Console.messageAdded` listener below. */
    private val consoleBuffer = ConsoleMessageBuffer()

    /** The `Console.messageAdded` listener, registered at most once per driver. */
    @Volatile
    private var consoleListener: EventListener? = null

    /**
     * The `Log.entryAdded` listener (uncaught page errors), registered at most once per driver and
     * only when the transport exposes its raw event dispatcher; see [subscribePageErrors].
     */
    @Volatile
    private var consoleErrorListener: EventListener? = null

    /**
     * Driver-scoped scope for the console capture started at attach; the attachment runs inside
     * driver construction, which cannot suspend (see [startConsoleCaptureOnAttach]).
     */
    private val consoleCaptureScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    /** Guards the one-time capture setup; see [ensureConsoleCapture]. */
    private val consoleCaptureStarted = AtomicBoolean(false)

    /** Set when the transport cannot enable the Console domain, so the fallback is not retried. */
    @Volatile
    private var consoleCaptureUnavailable = false

    /** Set once the first `Console.messageAdded` arrives, so a live capture shows up in the log. */
    @Volatile
    private var consoleCaptureConfirmed = false

    /**
     * Whether the CDP capture is enabled by configuration; see [B4Constants.CONSOLE_CAPTURE_CDP].
     *
     * Read per call: the settings of a browser are immutable, and a `false` value must not enable
     * anything at all — no domain, no listener, no latch.
     */
    private val consoleCaptureOverCdp: Boolean
        get() = settings.config.getBoolean(B4Constants.CONSOLE_CAPTURE_CDP, B4Constants.CONSOLE_CAPTURE_CDP_DEFAULT)

    // ---------------------------------------------------------------------------
    // Focus emulation — a tab created over CDP is never made the selected tab of
    // its window, so every page driven by this driver reports itself unfocused,
    // and one that is not the selected tab reports itself hidden as well, unless
    // the tab is told otherwise.  A bot detector reads that as a headless
    // browser, and it is not what a plainly launched Chrome reports on the same
    // host.  See [ensureFocusEmulation] for the measurement.
    // ---------------------------------------------------------------------------

    /** Guards the one-time focus emulation setup; see [ensureFocusEmulation]. */
    private val focusEmulationStarted = AtomicBoolean(false)

    /** Set once the emulation is in effect, so the hot path is a field read. */
    @Volatile
    private var focusEmulationEnabled = false

    /** Set when the transport cannot enable the emulation, so it is not retried. */
    @Volatile
    private var focusEmulationUnavailable = false

    /**
     * Whether the CDP focus emulation is enabled by configuration; see [B4Constants.FOCUS_EMULATION].
     *
     * Read per call: the settings of a browser are immutable, and a `false` value must not send
     * anything at all — no command, no latch.
     */
    private val focusEmulationOverCdp: Boolean
        get() = settings.config.getBoolean(B4Constants.FOCUS_EMULATION, B4Constants.FOCUS_EMULATION_DEFAULT)

    /**
     * Read the buffered browser console messages filtered to [level] and above
     * (error=0, warn=1, info=2, log=2, debug=3).
     *
     * Messages are collected from CDP `Console.messageAdded` events — page `console.*` calls plus
     * the uncaught exceptions Chrome reports on the same domain with source `javascript`, and, when
     * the transport exposes its event dispatcher, the page errors of `Log.entryAdded` (see
     * [ensureConsoleCapture]) — so reading the console never modifies the page (see
     * [ConsoleMessageBuffer] for why that matters). Falls back to [consoleMessagesJs] when the
     * transport cannot enable the CDP domains; `browser.console.capture=false` skips CDP entirely,
     * see [B4Constants.CONSOLE_CAPTURE_CDP].
     *
     * The capture starts when the driver is attached to its tab (see
     * [startConsoleCaptureOnAttach]) or, at the latest, on the first navigation/evaluation of that
     * tab, so the logs of the page load itself are captured. If this call is the one that had to
     * start it — a driver bound to a page that was already loaded — the buffer is seeded with
     * [CONSOLE_CAPTURE_NOTICE] rather than returning a bare `[]` that implies the page logged
     * nothing.
     *
     * @param level One of [CONSOLE_LEVELS]; anything else is rejected instead of silently
     *   defaulting to `info`.
     * @throws WebDriverException when [level] is not a known level.
     */
    @Throws(WebDriverException::class)
    suspend fun consoleMessages(level: String = "info"): JsEvaluation? {
        val minimum = requireConsoleLevel(level)
        val wasLive = consoleListener != null
        if (!consoleCaptureOverCdp || !ensureConsoleCapture()) {
            return evaluateValueDetail(consoleMessagesJs(minimum))
        }

        if (!wasLive && consoleBuffer.size() == 0) {
            // This read is the one that started the capture (the page was already loaded when the
            // driver was attached, or the transport only became usable here): report the gap instead
            // of returning [] , which reads as "the page logged nothing".
            consoleBuffer.add("info", CONSOLE_CAPTURE_NOTICE)
        }

        return JsEvaluation(value = consoleBuffer.toJson(minimum), cdpType = "string")
    }

    /**
     * Clear the buffered browser console messages (page `console.*` calls and captured page errors
     * alike).
     *
     * @see consoleMessages
     */
    @Throws(WebDriverException::class)
    suspend fun consoleClear(): JsEvaluation? {
        if (!consoleCaptureOverCdp || !ensureConsoleCapture()) {
            return evaluateValueDetail(consoleClearJs())
        }

        consoleBuffer.clear()
        return JsEvaluation(value = CONSOLE_CLEARED_MESSAGE, cdpType = "string")
    }

    /**
     * Validate the user-supplied `min-level` [level] of [consoleMessages] and normalize it.
     *
     * The lenient [ConsoleMessageBuffer.normalizeLevel] stays for levels that come *from the page*;
     * a level typed by the user is a filter, and an unknown one silently widening the result (the
     * old behaviour mapped everything to `info`) is exactly the failure this rejects.
     *
     * @return the normalized (lower-case) level, safe to pass to the buffer
     * @throws WebDriverException when [level] is not one of [CONSOLE_LEVELS]
     */
    @Throws(WebDriverException::class)
    private fun requireConsoleLevel(level: String): String {
        val normalized = level.trim().lowercase()
        if (normalized !in CONSOLE_LEVELS) {
            throw WebDriverException(
                "console: unknown level [$level]. Valid levels: ${CONSOLE_LEVELS.joinToString(", ")}.",
                driver = this@Browser4WebDriver,
            )
        }
        return normalized
    }

    /**
     * Start capturing console messages for this driver, once.
     *
     * `Console.messageAdded` is the only console event the protocol layer exposes
     * ([BrowserProtocol.onConsoleMessageAdded]); it is deprecated in the CDP definition in favour of
     * `Runtime.consoleAPICalled`, which would need both an upstream addition to the protocol layer
     * and `browser.launch.runtime.enable=true` — the domain the base library now keeps off by default
     * because of the console-argument serialization it carries. Measured on Chrome 153,
     * `Console.messageAdded` still delivers every page `console.*` call, so the deprecated event is
     * the cheaper of the two, and the driver favours it over patching the page.
     *
     * ## Uncaught page errors
     *
     * Uncaught exceptions never arrive with source `console-api`, which is all the original filter
     * accepted, so `errors` could report a `console.error()` while the `Error` thrown right next to
     * it stayed invisible. Two more channels are therefore subscribed:
     *
     *  - `Console.messageAdded` entries with source `javascript` — Chrome reports uncaught
     *    exceptions there, with level `error`, on the domain already enabled;
     *  - `Log.entryAdded` with source `javascript` (after `Log.enable`), on the transport's raw
     *    event dispatcher. The `Log` domain is not page-observable, unlike `Runtime.enable`, which
     *    the base library keeps off as a bot-detection signal, so this is the one exception channel
     *    that is added without weakening the anti-fingerprinting posture.
     *
     * Network/security/deprecation entries stay excluded: they are noise, not page errors.
     *
     * @return false when the Console domain could not be enabled, i.e. the caller must fall back to
     * the page-side buffer (an extension/relay transport that does not implement the command)
     *
     * The decision is taken once per driver — i.e. per tab, since a driver is bound to one tab — and
     * a transport that rejects the command is remembered, so the page-side fallback is neither
     * retried on every read nor warned about twice. A tab switch resolves the driver of the tab that
     * is switched to, and that driver starts its own capture at attach, so a switch neither reuses
     * nor invalidates the capture of another tab. Note the converse case, which no code can detect: a
     * transport that accepts `Console.enable` but never delivers `Console.messageAdded` leaves the
     * console legitimately empty — indistinguishable from a page that logs nothing, hence the
     * one-shot debug line on the first captured message.
     *
     * Enabling the domain was measured against the signal that made the base library default
     * `Runtime.enable` to off: on Chrome 153.0.8010.52 the getter, inherited-getter and
     * prototype-Proxy probes of `console-probe-fixture.html` report false with the capture off and
     * on (`test_e2e_console_serialization_probe`), so this domain does not reproduce that signal.
     */
    private suspend fun ensureConsoleCapture(): Boolean {
        if (consoleListener != null) {
            return true
        }
        if (consoleCaptureUnavailable) {
            return false
        }

        if (!consoleCaptureStarted.compareAndSet(false, true)) {
            // Another call is enabling the capture; give it a moment instead of enabling twice.
            repeat(50) {
                if (consoleListener != null) {
                    return true
                }
                delay(10)
            }
            return consoleListener != null
        }

        val enabled = runCatching { browserProtocol.executeCdpCommand("Console.enable") }
        if (enabled.isFailure) {
            consoleCaptureUnavailable = true
            logger.warn(
                "Console.enable is not available on this transport ({}); console messages keep using " +
                    "the page-side buffer (which patches console.* and is visible to the page)",
                enabled.exceptionOrNull()?.message
            )
            return false
        }

        consoleListener = browserProtocol.onConsoleMessageAdded { event ->
            val message = event.message
            when (message.source) {
                // Page `console.*` calls, matching the buffer this replaces.
                ConsoleMessageSource.CONSOLE_API ->
                    bufferConsoleMessage(message.level.name, message.text)

                // Uncaught page exceptions, which Chrome reports on the same domain with source
                // `javascript` (the original source filter dropped exactly these).
                ConsoleMessageSource.JAVASCRIPT ->
                    bufferConsoleMessage(
                        message.level.name,
                        withSourceLocation(message.text, message.url, message.line)
                    )

                // Network/security/deprecation entries are noise, not console messages.
                else -> Unit
            }
        }

        subscribePageErrors()

        return true
    }

    /**
     * Subscribe to the uncaught page errors of `Log.entryAdded`, when the transport exposes its raw
     * event dispatcher (see [ensureConsoleCapture] for why this channel is needed).
     *
     * Best-effort by design: an older or relay transport without `Log.enable` must not break the
     * console read — the `Console.messageAdded` channel above still carries the exceptions.
     */
    private suspend fun subscribePageErrors() {
        val devTools = browserProtocol.remoteDevToolsOrNull ?: return
        runCatching {
            browserProtocol.executeCdpCommand("Log.enable")
            consoleErrorListener = devTools.addEventListener(
                "Log",
                "entryAdded",
                { event -> if (event is EntryAdded) onLogEntryAdded(event.entry) },
                EntryAdded::class.java,
            )
        }.onFailure {
            logger.debug("Log.entryAdded is not available on this transport ({}); page exceptions " +
                "keep being captured through Console.messageAdded", it.message)
        }
    }

    /**
     * Buffer one CDP `Log.entryAdded` entry when it describes a page error, with its source
     * location appended so `errors` reports where the exception was thrown.
     *
     * Only the `javascript` source is accepted: it carries uncaught exceptions and unhandled
     * rejections, while `network`/`security`/`deprecation` entries are exactly the noise the
     * original source filter existed to suppress.
     */
    private fun onLogEntryAdded(entry: LogEntry) {
        if (entry.source != LogEntrySource.JAVASCRIPT) {
            return
        }
        val level = when (entry.level) {
            LogEntryLevel.ERROR -> "error"
            LogEntryLevel.WARNING -> "warn"
            LogEntryLevel.INFO -> "info"
            LogEntryLevel.VERBOSE -> "debug"
        }
        bufferConsoleMessage(level, withSourceLocation(entry.text, entry.url, entry.lineNumber))
    }

    /**
     * Append the source location of a console/log [text] — `Uncaught Error: Fancy error!
     * (http://host/myscript.js:3)` — so a captured page error names its origin. Text without a
     * usable location (inline scripts, entries Chrome did not attribute) is returned unchanged.
     */
    private fun withSourceLocation(text: String, url: String?, line: Int?): String {
        if (url.isNullOrBlank() || (line ?: 0) <= 0) {
            return text
        }
        return "$text ($url:$line)"
    }

    /**
     * Buffer one console entry and confirm the capture on the first one, so a live capture shows up
     * in the log (a relay can accept `Console.enable` and never deliver events; this line is the
     * only evidence that the capture works on this transport).
     */
    private fun bufferConsoleMessage(level: String, text: String) {
        if (consoleBuffer.add(level, text) && !consoleCaptureConfirmed) {
            consoleCaptureConfirmed = true
            logger.debug("Console message capture is live on this driver")
        }
    }

    /**
     * Start the CDP console capture for this tab as soon as the driver is attached, without blocking
     * the caller (the attachment happens inside driver/session construction).
     *
     * Capture used to start at the first `console` read, and since Chrome does not replay console
     * events, every log the page produced before that read — including the whole first page load —
     * was lost, so the first read answered `[]` on a page that plainly logs. Starting at attach
     * covers the page-load window; the read-time start below remains as the fallback and reports
     * itself (see [consoleMessages]).
     *
     * Respects `browser.console.capture=false` by not touching the transport at all.
     */
    private fun startConsoleCaptureOnAttach() {
        if (!consoleCaptureOverCdp) {
            return
        }
        consoleCaptureScope.launch {
            runCatching { ensureConsoleCapture() }.onFailure {
                logger.debug("Could not start the console capture at attach: {}", it.message)
            }
        }
    }

    /**
     * Await the console capture start on a command path (navigation), where the page load must not
     * begin before the listener is live; see [startConsoleCaptureOnAttach].
     */
    private suspend fun startConsoleCaptureIfEnabled() {
        if (!consoleCaptureOverCdp) {
            return
        }
        runCatching { ensureConsoleCapture() }.onFailure {
            logger.debug("Could not start the console capture before navigating: {}", it.message)
        }
    }

    // ---------------------------------------------------------------------------
    // Replaceable browser behavior — browser stealth and interaction humanization are
    // provided by the browser4-behavior-api SPI. The default (community) implementation
    // lives in browser4-behavior-default and is discovered with ServiceLoader, so this
    // module never references it: a professional or custom edition replaces it on the
    // classpath, or outranks it by provider priority / by pinning its id in
    // `browser.behavior.stealth.provider` and `browser.behavior.humanization.provider`.
    //
    // The seam keeps the mechanisms in this class on purpose: trusted CDP input, dialog
    // handling, frame resolution and the DOM fallbacks are correctness, not pacing, so a
    // humanizer only decides *when* and *where* an interaction happens. The baseline
    // page-world gate is applied in the constructor (see StealthAwareBrowserProtocol).
    // ---------------------------------------------------------------------------

    /** The stealth provider selected for this browser's configuration. */
    private val stealthProvider: BrowserStealthProvider by lazy {
        BrowserBehavior.stealth(settings.config)
    }

    /** The interaction humanizer selected for this browser's configuration. */
    private val humanizer: InteractionHumanizer by lazy {
        BrowserBehavior.humanizer(settings.config)
    }

    /**
     * The delay source handed to the humanizer: the base library's configured delay policy
     * (bucket → `IntRange`, chosen by the operator's `delay.preset`), so an edition module can
     * keep the deployment's pacing as its baseline instead of hard-coding milliseconds.
     */
    private val delaySource: DelaySource by lazy {
        DelaySource { bucket -> randomDelayMillis(bucket) }
    }

    // ---------------------------------------------------------------------------
    // Idle pointer wander (`browser.behavior.humanization.idle.enabled`, off by default).
    //
    // A session parked on a page presents a cursor frozen at one coordinate for minutes,
    // which is itself a behavioural signal. When the operator enables it and the active
    // humanizer plans idles (`InteractionHumanizer.idleMove`; the `ghostcursor` provider does,
    // the community default returns null), a driver-scoped coroutine moves the pointer to a
    // point of the page every so often. It reuses the normal trajectory, never runs while a
    // real interaction is in flight (the idle clock is reset by every input entry point) and
    // never touches the page once the driver is no longer active.
    // ---------------------------------------------------------------------------

    /** Wall-clock time of the last user-driven interaction, in milliseconds. */
    private val lastInteractionAt = AtomicLong(System.currentTimeMillis())

    /** Guards the one-time start of [idleWanderLoop]. */
    private val idleWanderStarted = AtomicBoolean(false)

    /** Driver-scoped scope for the idle wander; it exits on its own when the driver stops. */
    private val idleWanderScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    /** Reset the idle clock; every input entry point calls this. */
    private fun noteInteraction() {
        lastInteractionAt.set(System.currentTimeMillis())
        ensureIdleWanderer()
    }

    private val idleWanderEnabled: Boolean
        get() = settings.config.getBoolean(
            B4Constants.BEHAVIOR_HUMANIZATION_IDLE_ENABLED,
            B4Constants.BEHAVIOR_HUMANIZATION_IDLE_ENABLED_DEFAULT,
        )

    private val idleThresholdMillis: Int
        get() = settings.config.getInt(
            B4Constants.BEHAVIOR_HUMANIZATION_IDLE_THRESHOLD_MS,
            B4Constants.BEHAVIOR_HUMANIZATION_IDLE_THRESHOLD_MS_DEFAULT,
        )

    /** Start the wander loop once, when enabled. */
    private fun ensureIdleWanderer() {
        if (!idleWanderEnabled) {
            return
        }
        if (!idleWanderStarted.compareAndSet(false, true)) {
            return
        }
        idleWanderScope.launch { idleWanderLoop() }
    }

    /** Poll the idle clock and wander while the session stays idle. */
    private suspend fun idleWanderLoop() {
        while (currentCoroutineContext().isActive) {
            try {
                if (!this@Browser4WebDriver.isActive) {
                    return
                }
                delay(IDLE_WANDER_POLL_MILLIS)
                val idleFor = System.currentTimeMillis() - lastInteractionAt.get()
                if (idleFor < idleThresholdMillis) {
                    continue
                }
                if (!wanderOnce()) {
                    // The active humanizer has no idle behaviour: stop polling entirely rather
                    // than wake up every poll just to be told the same thing.
                    return
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A wander is cosmetic: a closed page or a failed RPC ends the loop quietly and
                // must never surface as an interaction error.
                logger.debug("Idle pointer wander stopped: {}", e.message)
                return
            }
        }
    }

    /**
     * Ask the humanizer where to wander and move there.
     *
     * @return `false` when the humanizer plans no idle movement, so the caller can stop.
     */
    private suspend fun wanderOnce(): Boolean {
        val width = evaluateValue("window.innerWidth")?.toString()?.toDoubleOrNull() ?: 0.0
        val height = evaluateValue("window.innerHeight")?.toString()?.toDoubleOrNull() ?: 0.0
        val mouse = page.mouse
        val plan = humanizer.idleMove(
            IdleMoveRequest(
                viewportWidth = width,
                viewportHeight = height,
                fromX = mouse.currentX,
                fromY = mouse.currentY,
            )
        ) ?: return false
        dispatchPointerMove(plan.x, plan.y)
        if (plan.restMillis > 0) {
            delay(plan.restMillis)
        }
        return true
    }

    /** Guards the one-time stealth setup below; see [ensureStealthApplied]. */
    private val stealthApplied = AtomicBoolean(false)

    /**
     * Apply the selected [BrowserStealthProvider]'s driver-level layer, once per driver.
     *
     * The document-start scripts are registered through `Page.addScriptToEvaluateOnNewDocument`
     * so they reach every document of this target before any page script, and
     * [BrowserStealthProvider.onDriverReady] runs with the tab already attached — the two hooks
     * that make a pro edition's CDP emulation (locale, timezone, UA metadata, device metrics)
     * effective before the first page load. The baseline `js/stealth.js` payload is gated
     * separately, in the constructor; this method only adds the provider's own layer.
     *
     * Called from the same two entry points as [ensureFocusEmulation] ([navigate] and
     * [evaluate]), because every driver binding path — a new driver, a pooled tab, an attached
     * session — arrives through one of them. A provider failure is logged and never fails the
     * navigation: a browser without its extra stealth layer still works, a browser that refuses
     * to navigate does not.
     */
    private suspend fun ensureStealthApplied() {
        if (stealthApplied.get()) {
            return
        }
        // Claim the slot before calling the provider: a hook that evaluates JS on this driver
        // must not re-enter this method (see the `evaluate` override below).
        if (!stealthApplied.compareAndSet(false, true)) {
            return
        }

        val provider = stealthProvider
        val context = StealthSessionContext(settings)

        val scripts = runCatching { provider.documentStartScripts(context) }
            .onFailure {
                logger.warn(
                    "Stealth provider [{}] could not compute its document-start scripts: {}",
                    provider.id, it.message
                )
            }
            .getOrDefault(emptyList())
        for (script in scripts) {
            runCatching { addInitScript(script.content) }
                .onFailure {
                    logger.warn(
                        "Stealth script [{}] of provider [{}] could not be registered: {}",
                        script.name, provider.id, it.message
                    )
                }
        }

        runCatching { provider.onDriverReady(this) }
            .onFailure {
                logger.warn("Stealth provider [{}] failed its driver-ready hook: {}", provider.id, it.message)
            }
    }

    // ---------------------------------------------------------------------------
    // Focus emulation — see the field group above for why the driver needs it.
    // ---------------------------------------------------------------------------

    /**
     * Tell this tab it is focused and active, once per driver, so the page does not
     * advertise itself as a background tab of a headless browser.
     *
     * A tab created over CDP (`Target.createTarget`) is not made the selected tab of its window, so it
     * reports `document.hasFocus() == false`, and when it is not the window's selected tab it also
     * reports `document.visibilityState == "hidden"` and `document.hidden == true`. A bot detector
     * reads those as an automation verdict — ipfighter's `windowFocus` rule is exactly
     * `document.hasFocus()`, and its description says "Headless browsers often don't have focus" —
     * and they are not what a plainly launched Chrome reports on the same host: measured on Chrome
     * 153.0.8010.53 against the very same profile, plain Chrome reports `visible / false / true`,
     * while a Browser4-driven tab reports `visible / false / false` when it is the window's selected
     * tab and `hidden / true / false` when it is not (measured with two driven tabs in one browser).
     * The reverse flip was verified in isolation on the same Chrome: a background tab reports
     * `hidden / true / false` and turns `visible / false / true` on a single
     * `Emulation.setFocusEmulationEnabled {enabled: true}`.
     *
     * The emulation is per target, so it is issued once per driver — the command belongs to the
     * CDP session and survives navigations, hence the second call and every later navigation only
     * read a field. It deliberately does **not** activate the tab: `Target.activateTarget` and
     * `Page.bringToFront` would, which in a pooled browser running concurrent sessions means one
     * session's navigation silently sends every other session's tab back to `hidden`, and it would
     * also steal the real window focus in `--headed` mode. It is enabled in every display mode for
     * the same reason it is needed at all: the cause is "the tab was never activated", which is
     * equally true of a headed window, not something specific to `--headless`.
     *
     * @return false when the transport rejects the command (an extension relay that does not
     * implement `Emulation`), in which case the page keeps the tab's real focus and visibility state
     *
     * The decision is taken once per driver: a transport that rejects the command is remembered, so
     * the emulation is neither retried on every navigation nor warned about twice. The command is
     * sent straight through [browserProtocol] rather than through [evaluate], which would recurse
     * into this driver's own `evaluate` override.
     */
    private suspend fun ensureFocusEmulation(): Boolean {
        if (focusEmulationEnabled) {
            return true
        }
        if (focusEmulationUnavailable || !focusEmulationOverCdp) {
            return false
        }

        if (!focusEmulationStarted.compareAndSet(false, true)) {
            // Another call is enabling the emulation; give it a moment instead of enabling twice.
            repeat(50) {
                if (focusEmulationEnabled) {
                    return true
                }
                delay(10)
            }
            return focusEmulationEnabled
        }

        val enabled = runCatching {
            browserProtocol.executeCdpCommand(FOCUS_EMULATION_CDP, mapOf("enabled" to true))
        }
        if (enabled.isFailure) {
            focusEmulationUnavailable = true
            logger.warn(
                "{} is not available on this transport ({}); pages keep the tab's real focus and " +
                    "visibility state and report themselves unfocused (and hidden, when the tab is " +
                    "not the window's selected tab)",
                FOCUS_EMULATION_CDP,
                enabled.exceptionOrNull()?.message
            )
            return false
        }

        focusEmulationEnabled = true
        return true
    }

    /**
     * Navigate this tab, telling it it is focused first (see [ensureFocusEmulation]).
     *
     * The hook is here because every driver binding path arrives through a navigation or an
     * evaluation: a new driver navigates, a pooled tab is re-used by navigating, and a driver
     * bound to a tab that already has a document evaluates. The call is idempotent and, once the
     * emulation is in effect, costs a single field read.
     *
     * A frame scope selected with `frame`/`frameSwitch` is cleared first: a navigation replaces the
     * whole frame tree, so the recorded frame id no longer resolves and every frame-scoped element
     * operation afterwards fails with "The selected frame ... is not reachable" — including the
     * post-navigation steps of the navigation command itself, which made `goto` report failure for
     * a navigation that had succeeded. See [clearFrameScopeBeforeNavigation].
     *
     * The console capture is (re)started on the same hook, before the load begins, so the page's
     * own logs are captured from the first byte rather than from the first `console` read (see
     * [startConsoleCaptureOnAttach]).
     */
    @Throws(WebDriverException::class)
    override suspend fun navigate(entry: NavigateEntry) {
        ensureStealthApplied()
        ensureFocusEmulation()
        clearFrameScopeBeforeNavigation("navigation")
        startConsoleCaptureIfEnabled()
        markMainDocumentNavigationStart(entry.userTypedUrl)
        try {
            super.navigate(entry)
        } catch (e: Exception) {
            recordMainDocumentNavigationFailure(e)
            throw e
        }
    }

    /**
     * Reload this tab, clearing a selected frame scope first — a reload replaces the frame tree just
     * like any other navigation (see [clearFrameScopeBeforeNavigation]).
     */
    @Throws(WebDriverException::class)
    override suspend fun reload() {
        clearFrameScopeBeforeNavigation("reload")
        markMainDocumentNavigationStart(navigateEntry.userTypedUrl)
        try {
            super.reload()
        } catch (e: Exception) {
            recordMainDocumentNavigationFailure(e)
            throw e
        }
    }

    /**
     * Go back in the history, clearing a selected frame scope first — a history navigation replaces
     * the frame tree just like any other navigation (see [clearFrameScopeBeforeNavigation]).
     */
    @Throws(WebDriverException::class)
    override suspend fun goBack() {
        clearFrameScopeBeforeNavigation("goBack")
        markMainDocumentNavigationStart(navigateEntry.userTypedUrl)
        try {
            super.goBack()
        } catch (e: Exception) {
            recordMainDocumentNavigationFailure(e)
            throw e
        }
    }

    /**
     * Go forward in the history, clearing a selected frame scope first — a history navigation
     * replaces the frame tree just like any other navigation (see
     * [clearFrameScopeBeforeNavigation]).
     */
    @Throws(WebDriverException::class)
    override suspend fun goForward() {
        clearFrameScopeBeforeNavigation("goForward")
        markMainDocumentNavigationStart(navigateEntry.userTypedUrl)
        try {
            super.goForward()
        } catch (e: Exception) {
            recordMainDocumentNavigationFailure(e)
            throw e
        }
    }

    /**
     * Clear the frame scope selected with `frame`/`frameSwitch` before the navigation [action]
     * replaces the whole frame tree.
     *
     * The driver's frame scope is kept across navigation by the library and only reconciled when
     * the frame tree is re-listed (`frames`, `frame main`) or when the *asynchronous*
     * `Page.frameNavigated` handler of the main frame runs — too late for the navigation command
     * itself and, for `reload`, never for the following element commands. Clearing it up front with
     * the library's own public reset ([frameMain]) makes the documented contract ("navigation
     * resets the scope") hold for the navigation that is being issued, and leaves element
     * resolution on the main document until the user selects a frame again.
     *
     * [frameMain] is a local state reset (it issues no CDP command) and is a no-op when no frame is
     * selected, so this costs a field read on the common path. It is deliberately not wrapped in a
     * catch: a reset that cannot run must not be silently skipped, and its failure mode is the same
     * health state that fails the navigation itself.
     */
    private suspend fun clearFrameScopeBeforeNavigation(action: String) {
        logger.debug("Clearing the frame scope before {}", action)
        frameMain()
    }

    /**
     * Evaluate JavaScript on this tab, telling it it is focused first (see [ensureFocusEmulation]).
     *
     * A driver bound to an already-loaded tab — a tab opened by `tab-new` and then switched to, or
     * any driver swap, both of which construct a fresh driver through [from] with an empty latch —
     * reaches the page through this method without navigating, so the emulation is issued here as
     * well. It is not issued for [evaluateDetail] and the `evaluateValue*` family, which reach the
     * protocol directly; those callers run after one of the two hooks above has already fired.
     */
    @Throws(WebDriverException::class)
    override suspend fun evaluate(expression: String): Any? {
        ensureStealthApplied()
        ensureFocusEmulation()
        return super.evaluate(expression)
    }

    /**
     * Evaluate [expression] and wait for its promise, returning the by-value result.
     *
     * Used by the read-only login probe (L2) so a page-side `fetch` can finish without
     * navigating. A page-side throw becomes a [WebDriverException]; the verifier maps it to
     * `unknown` instead of treating it as "logged out".
     */
    suspend fun evaluateAwaitingPromise(expression: String): Any? {
        val raw = executeCdpCommand(
            "Runtime.evaluate",
            mapOf(
                "expression" to expression,
                "awaitPromise" to true,
                "returnByValue" to true,
                "userGesture" to false,
            ),
        ) as? Map<*, *> ?: return null
        if (raw["exceptionDetails"] != null) {
            throw WebDriverException(
                "Page evaluation failed: ${raw["exceptionDetails"]}",
                driver = this@Browser4WebDriver,
            )
        }
        val result = raw["result"] as? Map<*, *>
        return result?.get("value") ?: raw["value"]
    }

    // ---------------------------------------------------------------------------
    // Dual-world runtime recovery — PulsarWebDriver registers the Browser4
    // runtime (__pulsar_utils__) into a tab's isolated world when it navigates
    // or when the tab's main frame navigates (onFrameNavigated0).  A driver
    // bound to a tab *after* its document committed — a tab opened by tab-new
    // and then switched to, or any driver swap — has neither hook fired, so
    // its isolated-world context cache is empty (or points at a world that no
    // longer exists) and evaluations fall back to the main world, where
    // __pulsar_utils__ never exists.  Every helper that dereferences it
    // (capture meta links, document features, original-content-length, ...)
    // then throws a ReferenceError that breaks capture until the session is
    // closed.  This method (re-)establishes the runtime on demand.
    // ---------------------------------------------------------------------------

    /**
     * Ensure the Browser4 dual-world runtime (__pulsar_utils__) is available
     * to evaluations on this tab, re-registering it when the tab never
     * received it.
     *
     * The recovery mirrors [PulsarWebDriver.onFrameNavigated0]: stale cached
     * execution contexts are dropped, then the isolated world of the current
     * main frame is located or created.  `Page.createIsolatedWorld` is
     * idempotent per frame + world name — when the world already exists (a
     * previous driver instance registered it for this document), its context
     * id is returned and reused, and the runtime is injected only when the
     * world is fresh and empty, so an already-initialized world is never
     * re-run.
     *
     * @return true when `__pulsar_utils__` is available afterwards.
     */
    suspend fun ensurePulsarUtilsInjected(): Boolean {
        // typeof() does not dereference the variable, so a missing runtime
        // reports "undefined" instead of throwing a ReferenceError.  When the
        // cached isolated-world context is valid this probe resolves through
        // the isolated world; a driver with no cached context (e.g. freshly
        // bound to an already-loaded tab) falls back to the main world and
        // reports missing — the recovery below then locates or creates the
        // real isolated world and caches its context id.
        if (runCatching { evaluate("typeof($PULSAR_UTILS_FUNCTION)") }.getOrDefault(null) == "function") {
            return true
        }

        return runCatching {
            val runtimeJs = settings.dualWorldScriptLoader.getIsolatedWorldJs(false)
            if (runtimeJs.isBlank()) {
                return false
            }
            check(browserProtocol.isOpen) { "Underlying browser (BrowserProtocol) is closed" }

            val worldManager = page.isolatedWorldManager
            val mainFrameId = browserProtocol.getFrameTree().frame.id
            val contextId = worldManager.createIsolatedWorld(mainFrameId)
            val hasRuntime = browserProtocol.evaluate(
                "typeof($PULSAR_UTILS_FUNCTION)",
                contextId = contextId,
            )?.result?.value == "function"
            if (!hasRuntime) {
                worldManager.injectRuntime(runtimeJs, contextId)
            }

            val verified = browserProtocol.evaluate(
                "typeof($PULSAR_UTILS_FUNCTION)",
                contextId = contextId,
            )?.result?.value == "function"
            if (!verified) {
                logger.warn(
                    "Failed to inject the Browser4 runtime into the isolated world of tab {}",
                    guid
                )
            }
            verified
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------------------
    // Capture annotations — the annotated serializer behind [pageSource] /
    // [outerHTML] emits `vi` bounding boxes and the `normalizedURI` link only
    // once the runtime holds them, and silently degrades to plain `outerHTML`
    // otherwise.  Layout-dependent consumers (html snapshot bounding boxes,
    // X-SQL visual features) and offline consumers of a captured page (the page
    // URL of the artifact) therefore cannot rely on the serializer alone.  The
    // fetch/capture pipeline annotates the pages it captures itself;
    // [ensureViDataComputed] gives every other WebDriver-layer HTML read the same
    // guarantee on demand.
    // ---------------------------------------------------------------------------

    /**
     * Normalizes the URL of the live document for the `normalizedURI` capture
     * link, returning null when the URL has no normal form.
     *
     * Normalization is a session-scoped policy (`PulsarSession.normalize`), so
     * the session that binds this driver installs it here; a driver without one
     * cannot annotate captured HTML with a page URL and leaves the link alone.
     */
    @Volatile
    var pageUrlNormalizer: ((url: String) -> String?)? = null

    /**
     * The document URL of the last reported vi failure, so a page that cannot be
     * annotated does not log one warning per serialization.
     */
    @Volatile
    private var viFailureReportedForUrl: String? = null

    /**
     * Ensure the live document of this tab is annotated for serialization: its
     * visual-information (`vi`) data is computed when the document has none yet,
     * and the page URL used by offline consumers (`link[rel=normalizedURI]`) is
     * stored so both annotations reach the HTML together.
     *
     * `__pulsar_utils__.getAnnotatedHTML()` — the serializer behind [pageSource]
     * and [outerHTML] — returns plain `documentElement.outerHTML` while
     * `_viDataComputed` is false, and the boxes cannot be recovered afterwards:
     * the runtime keeps them in a WeakMap that only `compute()` fills.  The link
     * has the same shape: it is injected into the serialized `<head>` from
     * `_captureMetaLinks`, which only the fetch/capture pipeline used to store.
     * Without this call the HTML of a session that merely navigated (goto, tab
     * switch, form submission) carries no annotation at all, while the same page
     * fetched by the crawl pipeline carries both.
     *
     * Idempotent and cheap on an annotated document (one CDP evaluation): the
     * link is stored only when it is missing or describes another URL — a page
     * the fetch/capture pipeline already annotated keeps its value, and a
     * document whose URL changed since (a same-document navigation) is corrected
     * instead of shipped with a stale link.  On a tab without the runtime, or on
     * a document that cannot be annotated yet, it reports false instead of
     * failing the caller.
     *
     * Note that computing the features does not touch the live DOM: the runtime keeps
     * `vi`, `lz`/`tp`, `data-error`, `#PulsarMetaInformation` and `#PulsarScriptSection`
     * in memory and emits them only through the serializer, so the page stays
     * indistinguishable from its own markup while the captured HTML still carries every
     * annotation its consumers expect.  The runtime also no longer calls `window.stop()`.
     *
     * @param normalizedUri The page URL to record, already normalized by the
     * session; when null the driver resolves it from the live document URL
     * through [pageUrlNormalizer].
     * @return true when `vi` data is available for the current document.
     */
    @Throws(WebDriverException::class)
    suspend fun ensureViDataComputed(normalizedUri: String? = null): Boolean {
        var probe = probeViData()
        if (probe?.status == VI_DATA_UNAVAILABLE) {
            // The runtime is registered into the tab's isolated world when the
            // tab navigates.  A driver bound to an already-loaded tab (tab-new
            // then select, or a driver swap) has no cached context for it, so
            // neither the runtime nor its serializer exists until the world is
            // re-registered.
            ensurePulsarUtilsInjected()
            probe = probeViData()
        }

        if (probe == null) {
            logger.debug("The Browser4 runtime is unavailable on tab {}; its HTML carries no annotation", guid)
            return false
        }

        storeCaptureMetaLink(probe, normalizedUri)

        return when (probe.status) {
            VI_DATA_COMPUTED -> true

            VI_DATA_NOT_READY -> {
                logger.debug("Tab {} has no document body yet; its HTML carries no vi data", guid)
                false
            }

            VI_DATA_UNAVAILABLE -> {
                logger.debug("The Browser4 runtime is unavailable on tab {}; its HTML carries no vi data", guid)
                false
            }

            else -> {
                // A document that cannot be annotated fails on every read; warn
                // once per document so an unusable page does not turn every
                // serialization into a warning.
                if (shouldReportViFailure(viFailureReportedForUrl, probe.documentUrl)) {
                    viFailureReportedForUrl = probe.documentUrl
                    logger.warn(
                        "The Browser4 runtime did not produce visual information (vi) on tab {} for '{}'; " +
                            "the serialized HTML carries no bounding boxes",
                        guid, probe.documentUrl
                    )
                }
                false
            }
        }
    }

    /** Evaluate [viDataStatusJs]; an unreachable page reports no probe at all. */
    private suspend fun probeViData(): ViDataProbe? =
        runCatching { parseViDataProbe(evaluate(viDataStatusJs())) }.getOrNull()

    /**
     * Store the `normalizedURI` capture link for the document described by
     * [probe], so the serializer writes `<link rel="normalizedURI">` into the
     * serialized `<head>` next to the `vi` attributes.
     *
     * The caller's [explicitUri] wins; otherwise the live document URL is
     * normalized through [pageUrlNormalizer].  The link is stored only when it is
     * missing or describes a different URL, so the value the fetch/capture
     * pipeline already stored for this document is never rewritten with an
     * equivalent one — and a document whose URL changed since (a same-document
     * navigation) is corrected instead of shipped with a stale link.
     */
    private suspend fun storeCaptureMetaLink(probe: ViDataProbe, explicitUri: String?) {
        val uri = explicitUri?.takeIf { it.isNotBlank() }
            ?: run {
                val normalizer = pageUrlNormalizer ?: return
                runCatching { normalizer(probe.documentUrl) }
                    .onFailure { logger.debug("Failed to normalize '{}' on tab {}: {}", probe.documentUrl, guid, it.message) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: return
            }

        if (uri == probe.storedUri) {
            return
        }

        runCatching { evaluate(storeCaptureMetaLinkJs(uri)) }
            .onFailure { logger.debug("Failed to store the normalized URI on tab {}: {}", guid, it.message) }
    }

    /**
     * Serialize the live document, ensuring its capture annotations (`vi`
     * bounding boxes and the `normalizedURI` link) are available first.
     *
     * The upstream serializer emits them only after `__pulsar_utils__.compute()`
     * has run and the capture meta links are stored, and falls back to plain
     * `outerHTML` otherwise — so the documented guarantee of the WebDriver layer
     * is enforced here instead of at every call site.  The guarantee is best
     * effort: a document without the runtime, or without a body, still
     * serializes — just without annotations.
     */
    @Throws(WebDriverException::class)
    override suspend fun pageSource(): String? {
        ensureViDataComputedQuietly()
        return super.pageSource()
    }

    /**
     * Serialize a subtree of the live document, ensuring its capture annotations
     * are available first — the same guarantee as [pageSource].
     */
    @Throws(WebDriverException::class)
    override suspend fun outerHTML(selector: String): String? {
        ensureViDataComputedQuietly()
        return super.outerHTML(selector)
    }

    /**
     * Best-effort [ensureViDataComputed] for the serialization paths: a page
     * that cannot carry `vi` data must still serialize.
     */
    private suspend fun ensureViDataComputedQuietly() {
        runCatching { ensureViDataComputed() }.onFailure {
            logger.debug("vi data unavailable before serializing HTML on tab {}: {}", guid, it.message)
        }
    }

    // ---------------------------------------------------------------------------
    // Viewport screenshot — capture a screenshot of the [n]-th viewport, scrolling
    // first so lazy-loaded content renders before capture.  Moved from
    // BrowserTabToolExecutor.screenshot(viewport=...) so the geometry logic is
    // driver-owned and reusable outside the tool layer.
    // ---------------------------------------------------------------------------

    /**
     * Capture a screenshot of the [viewportIndex]-th viewport (0-based, negative
     * scrolls up from the current position).  Scrolls to the target viewport so
     * lazy-loaded content renders before capture, then captures the viewport-sized
     * rect at the actual post-scroll position.
     *
     * @return The screenshot data (format matches the driver's screenshot()).
     */
    @Throws(WebDriverException::class)
    suspend fun screenshotViewport(viewportIndex: Double): String? {
        val w = evaluateValue("window.innerWidth")?.toString()?.toDoubleOrNull() ?: 1920.0
        val h = evaluateValue("window.innerHeight")?.toString()?.toDoubleOrNull() ?: 1080.0
        // Scroll to the target viewport (scroll-relative) so lazy-loaded content
        // renders before capture. Use the returned scrollY so the screenshot
        // rect matches the actual post-scroll position.
        val actualScrollY = scrollToViewport(viewportIndex)
        val rect = RectD(0.0, actualScrollY, w, h)
        return screenshot(rect)
    }

    // ---------------------------------------------------------------------------
    // Full-page screenshot — the base handler forces JPEG, so a caller that asked
    // for `out.png` got JPEG bytes under a PNG name, and the fine text these
    // captures are read for was recompressed on the way out.  The format is
    // caller-selectable here and defaults to PNG, matching the plain viewport
    // capture.
    // ---------------------------------------------------------------------------

    /**
     * Capture the whole scrollable page.
     *
     * Overrides the base implementation (`PulsarWebDriver.screenshot(true)` →
     * `ScreenshotHandler`), which hard-codes `CaptureScreenshotFormat.JPEG` for the
     * full-page branch.  The CLI names the output file from the user's request, so a
     * JPEG-only full-page path silently produced `*.png` files holding JFIF data, and
     * every consumer that trusts the extension failed to decode them.
     *
     * The capture follows the base algorithm — temporarily resizing the device metrics
     * to the full content size, capturing beyond the viewport, then restoring the
     * original metrics so later snapshots and interactions still see the intended
     * viewport — but the restore now runs in a `finally` block, so a failed capture
     * cannot leave the page resized.
     *
     * @param format `"png"` (the default) or `"jpeg"` / `"jpg"`; any other value is
     *   rejected so a typo cannot silently pick a format
     * @return the base64-encoded image, or `null` when the capture failed (the same
     *   contract as the method this overrides)
     */
    @Throws(WebDriverException::class)
    suspend fun screenshotFullPage(format: String? = null): String? {
        val cdpFormat = when (format?.trim()?.lowercase()) {
            null, "", "png" -> CaptureScreenshotFormat.PNG
            "jpeg", "jpg" -> CaptureScreenshotFormat.JPEG
            else -> throw IllegalArgumentException(
                "Unsupported screenshot format '$format' — expected 'png' (default) or 'jpeg'."
            )
        }

        val protocol = browserProtocol
        val metrics = protocol.getLayoutMetrics()
        val contentSize = metrics.contentSize
        val width = contentSize.width.toInt()
        val height = contentSize.height.toInt()
        val originalViewport = metrics.cssVisualViewport

        return try {
            protocol.setDeviceMetricsOverride(
                mobile = false,
                width = width,
                height = height,
                deviceScaleFactor = 1.0,
                screenWidth = width,
                screenHeight = height,
            )
            protocol.captureScreenshot(
                format = cdpFormat,
                // Quality applies to the lossy formats only; sending it for PNG is
                // meaningless at best and rejected by some Chrome builds at worst.
                quality = if (cdpFormat == CaptureScreenshotFormat.JPEG) {
                    BrowserSettings.SCREENSHOT_QUALITY
                } else {
                    null
                },
                captureBeyondViewport = true,
            )
        } catch (e: ChromeDriverException) {
            logger.warn("Failed to take a full-page screenshot (format={}) | {}", cdpFormat, e.message)
            null
        } finally {
            runCatching {
                protocol.setDeviceMetricsOverride(
                    mobile = false,
                    width = originalViewport.clientWidth.toInt(),
                    height = originalViewport.clientHeight.toInt(),
                    deviceScaleFactor = originalViewport.scale,
                    screenWidth = originalViewport.clientWidth.toInt(),
                    screenHeight = originalViewport.clientHeight.toInt(),
                )
            }.onFailure {
                logger.warn(
                    "Failed to restore the viewport after a full-page screenshot on tab {}: {}",
                    guid, it.message
                )
            }
        }
    }

    // ---------------------------------------------------------------------------
    // Storage state — the upstream pulsar-browser implementation races the
    // per-origin navigation and can evaluate `window.localStorage` against an
    // opaque-origin provisional document (`SecurityError: Access is denied for
    // this document`).  `open()` delegates to `waitForNavigation()` with the
    // default `oldUrl=""`, which short-circuits as soon as the tab has *any*
    // URL, so the restore runs before the target document commits.  This
    // override navigates to each origin and waits until the document has
    // actually committed to that origin before restoring its localStorage.
    // ---------------------------------------------------------------------------

    /**
     * Loads a previously saved browser storage state JSON, restoring cookies
     * and localStorage.
     *
     * Overrides the upstream pulsar-browser implementation to wait for each
     * origin's document to commit before touching `window.localStorage`, which
     * is only accessible on a document with a standard (non-opaque) origin.
     *
     * @param state A JSON string produced by [saveStorageState].
     * @return A JSON summary of the restored cookies, origins, and localStorage entries.
     */
    @Throws(WebDriverException::class)
    override suspend fun loadStorageState(state: String): String {
        val payload = storageStateMapper.readValue<StorageStatePayload>(state)
        val cookies = payload.cookies.map(::normalizeStorageStateCookie)
        if (cookies.isNotEmpty()) {
            browserProtocol.setCookies(cookies)
        }

        val originalUrl = currentUrl()
        var restoredOrigins = 0
        var restoredLocalStorageEntries = 0

        payload.origins.forEach { originState ->
            val origin = originState.origin.trim()
            require(origin.isNotEmpty()) { "Storage state origin must not be blank" }
            require(URLUtils.isStandard(origin)) { "Storage state origin must be a standard URL: $origin" }

            navigate(origin)
            restoreLocalStorageForOrigin(origin, originState.localStorage)
            restoredOrigins += 1
            restoredLocalStorageEntries += originState.localStorage.size
        }

        if (payload.origins.isNotEmpty() && originalUrl.isNotBlank() && currentUrl() != originalUrl) {
            open(originalUrl)
        }

        return storageStateMapper.writeValueAsString(
            StorageStateLoadSummary(
                cookies = cookies.size,
                origins = restoredOrigins,
                localStorageEntries = restoredLocalStorageEntries,
            )
        )
    }

    /**
     * Saves the browser's cookies plus the active origin's localStorage as the
     * storage-state JSON consumed by [loadStorageState].
     *
     * Overrides the upstream pulsar-browser implementation, which reads cookies
     * through the typed CDP layer: it casts every element of the
     * `Network.getAllCookies` result to
     * `ai.platon.cdt.kt.protocol.types.network.Cookie`.  Over the extension
     * relay that response arrives as generic JSON maps, so the cast throws
     * `ClassCastException: LinkedHashMap cannot be cast to Cookie` and every
     * cookie-reading tool (`state-save`, `cookie-list`, `cookie-get`) fails on
     * `attach --extension` sessions — the documented "reuse your logged-in
     * browser" path.  Reading the raw result and normalizing the fields here
     * works over both transports.
     *
     * @return A JSON storage-state payload:
     *   `{"cookies": [...], "origins": [{"origin": "...", "localStorage": [...]}]}`.
     */
    @Throws(WebDriverException::class)
    override suspend fun saveStorageState(): String {
        val payload = linkedMapOf<String, Any?>(
            "cookies" to readAllCookiesViaCdp(),
            "origins" to captureCurrentOriginLocalStorage(),
        )
        return storageStateMapper.writeValueAsString(payload)
    }

    /**
     * Every cookie in the browser cookie jar, as `name -> value` maps.
     *
     * Uses the same raw-CDP read as [saveStorageState] — see there for why the
     * typed upstream implementation cannot be used on extension-attached
     * sessions.
     */
    @Throws(WebDriverException::class)
    override suspend fun getCookies(): List<Map<String, String>> =
        readAllCookiesViaCdp().map { cookie ->
            cookie.entries.associate { (key, value) -> key to (value?.toString() ?: "") }
        }

    /**
     * Cookie metadata for the login-state verifier, deliberately without cookie values.
     *
     * Uses the same raw-CDP read as [getCookies] (so extension-attached sessions work), but
     * drops `value` while projecting: the verifier never needs it, and keeping it out of the
     * type makes an accidental log/JSON leak impossible by construction.
     */
    suspend fun cookieFacts(): List<LoginCookieFact> = readAllCookiesViaCdp().mapNotNull { cookie ->
        val name = cookie["name"]?.toString()?.trim().orEmpty()
        val domain = cookie["domain"]?.toString()?.trim().orEmpty()
        if (name.isEmpty() || domain.isEmpty()) {
            null
        } else {
            LoginCookieFact(
                name = name,
                domain = domain,
                expiresAtEpochSeconds = (cookie["expires"] as? Number)?.toLong()?.takeIf { it > 0 },
                httpOnly = cookie["httpOnly"] as? Boolean ?: false,
                secure = cookie["secure"] as? Boolean ?: false,
                sameSite = cookie["sameSite"]?.toString(),
            )
        }
    }

    /**
     * Read the whole cookie jar through `Network.getAllCookies` and normalize
     * every entry into the canonical storage-state field set
     * ([normalizeStorageStateCookie]).
     */
    private suspend fun readAllCookiesViaCdp(): List<Map<String, Any?>> {
        val raw = executeCdpCommand("Network.getAllCookies", emptyMap())
        return extractCookiesFromCdpResult(raw).map(::normalizeStorageStateCookie)
    }

    /**
     * Capture the active origin and its localStorage entries as the `origins`
     * section of the storage-state payload.
     *
     * Only the origin of the document that is currently open is captured:
     * localStorage is origin-scoped and the browser exposes no API to enumerate
     * every origin's store.  Returns an empty list when the active document has
     * no standard origin (e.g. `about:blank`).
     */
    private suspend fun captureCurrentOriginLocalStorage(): List<Map<String, Any?>> {
        val origin = runCatching { evaluateValue("location.origin")?.toString()?.trim() }.getOrNull()
        if (origin.isNullOrEmpty() || !URLUtils.isStandard(origin)) {
            return emptyList()
        }

        val json = runCatching { evaluateValue(captureLocalStorageScript())?.toString() }.getOrNull()
        if (json.isNullOrBlank()) {
            return emptyList()
        }

        val entries: Map<String, String> = storageStateMapper.readValue(json)
        val localStorage = entries.map { (name, value) -> mapOf("name" to name, "value" to value) }
        return listOf(mapOf("origin" to origin, "localStorage" to localStorage))
    }

    /**
     * Navigate to [origin] and restore its localStorage entries once the main
     * document has actually committed to that origin.  Retries transient
     * evaluation failures (execution contexts are destroyed/recreated while a
     * navigation commits) and fails loudly if the document never settles.
     */
    private suspend fun restoreLocalStorageForOrigin(
        origin: String,
        entries: List<StorageStateEntryPayload>,
    ) {
        val normalizedEntries = entries.map { entry ->
            val name = entry.name.trim()
            require(name.isNotEmpty()) { "localStorage entry name must not be blank" }
            mapOf(
                "name" to name,
                "value" to entry.value,
            )
        }
        val entriesJson = storageStateMapper.writeValueAsString(normalizedEntries)
        val script = restoreLocalStorageScript(entriesJson)
        val waitTimeout = timeout("waitForNavigation")
        val deadline = System.nanoTime() + waitTimeout.toMillis() * 1_000_000L

        while (System.nanoTime() < deadline) {
            val currentOrigin = runCatching { evaluateValue("location.origin")?.toString()?.trim() }
                .getOrNull()
            if (isDocumentOriginReady(currentOrigin, origin)) {
                // The document is committed; restore now.  A thrown
                // evaluation error here means the context was destroyed
                // between the probe and the write — keep polling.
                val restoredCount = runCatching { evaluateValue(script) }.getOrNull()
                if (restoredCount != null) {
                    val count = (restoredCount as? Number)?.toInt()
                    require(count == normalizedEntries.size) {
                        "Expected to restore ${normalizedEntries.size} localStorage entries but restored ${count ?: "none"}"
                    }
                    return
                }
            }
            delay(200)
        }

        logger.warn(
            "Timed out restoring localStorage for origin {} after {}",
            origin,
            waitTimeout
        )
        throw WebDriverException(
            "Timed out restoring localStorage for origin $origin after $waitTimeout"
        )
    }

    /**
     * Re-implementation of the parent's private `trySubmitFormOnEnter()`.
     *
     * CDP `Input.dispatchKeyEvent` sends trusted keydown/keypress events, but
     * Chromium does not reliably fire the implicit form submission default
     * action (HTML spec §4.10.2.2) for synthesized input.  This method is a
     * safety net: after a CDP `Enter` lands, it explicitly submits the nearest
     * eligible form via `requestSubmit()` (with `submit()` fallback).
     *
     * Elements excluded (Enter does *not* implicitly submit for these):
     * - `<textarea>` — Enter inserts a newline
     * - `<input type="radio|checkbox|file|button|reset|submit|image|hidden">`
     * - Any element not inside a `<form>`
     */
    private suspend fun trySubmitFormOnEnter() {
        runCatching {
            browserProtocol.evaluate(
                expression = PulsarWebDriver.TRY_SUBMIT_FORM_ON_ENTER_JS,
                returnByValue = true,
            )
        }.onFailure {
            // Best-effort safety net — a failure here must not fail the press itself.
        }
    }

    // ---------------------------------------------------------------------------
    // Drag & drop fix — the upstream pulsar-browser:4.11.x drag() dispatches
    // synthetic (untrusted) DragEvents from JS, which never reach listeners
    // registered by the page's own scripts (isolated-world dispatch does not
    // cross into the main world for drag events).  This override runs the same
    // event sequence through callFunctionOn in the main world (no isolated-world
    // context id), so page-registered listeners receive the full drag lifecycle
    // (dragstart → dragenter → dragover → drop → dragend).
    //
    // Hardening over the initial fix:
    // - The source element is bound as `this` (a real CDP node reference), so
    //   the dragstart/dragend always fire on the intended node.
    // - The target is re-located by a stable CSS path and must still be hit by
    //   its resolved viewport point (elementFromPoint).  Occluded targets,
    //   pointer-events:none targets, and targets moved by an async layout shift
    //   fail loudly instead of silently dispatching on an unrelated element.
    // - Elements inside frames are rejected explicitly: their coordinates are
    //   frame-relative and elementFromPoint runs in the top document, so a
    //   frame drag would silently target the wrong element.
    // - Press/release points are jittered and inter-event delays randomized,
    //   so the synthetic sequence does not fingerprint as a constant-pattern
    //   automation (see dragAndDrop for the same anti-detection intent).
    // - All failure paths return before any event is dispatched, keeping the
    //   outer RPC retry idempotent.
    //
    // Known limitation (unchanged): the events remain synthetic
    // (isTrusted=false); libraries that gate on isTrusted (SortableJS,
    // react-dnd) still won't respond — a browser-level limitation.
    // ---------------------------------------------------------------------------

    /**
     * Drag the element identified by [sourceSelector] onto the element identified
     * by [targetSelector].
     *
     * Upstream drag() dispatches synthetic DragEvents through `JsHandler`,
     * which evaluates in an **isolated world** — the events never reach
     * main-world page listeners, so the drag silently does nothing.
     *
     * This override runs the same event sequence through
     * [BrowserProtocol.callFunctionOn] with the source bound as the call
     * receiver (main world, no isolated-world context id), so page-registered
     * listeners receive the full drag lifecycle
     * (dragstart → dragenter → dragover → drop → dragend), verified against a
     * live listener probe.
     *
     * Notes on what was tried and ruled out:
     * - CDP `Input.dispatchDragEvent` + manual DragData: accepted by Chrome,
     *   but libraries require `dragstart`, which CDP never emits.
     * - Trusted CDP mouse sequences (press → move → release): headless Chrome
     *   never starts the native drag state machine, so no dragstart fires.
     * - Synthetic events are `isTrusted=false`; libraries that gate on
     *   isTrusted (SortableJS, react-dnd) will not respond.  That is a
     *   browser-level limitation, not fixable from the driver.
     *
     * @param sourceSelector A CSS selector, XPath, or "backend:nodeId" locator for the drag source.
     * @param targetSelector A CSS selector, XPath, or "backend:nodeId" locator for the drop target.
     * @throws WebDriverException if either element cannot be located, lives in a
     *   frame, is occluded/moved at drag time, or the script fails.
     */
    @Throws(WebDriverException::class)
    override suspend fun drag(sourceSelector: String, targetSelector: String): Unit {
        dragAt(sourceSelector, targetSelector, DragDropPosition.CENTER.key)
    }

    /**
     * Drag and drop [sourceSelector] onto [targetSelector] with an explicit
     * drop [position] on the target, returning a short summary of where the
     * source element ended up (used by the CLI `drag --at` flow).
     *
     * The interface-level [drag] (two-argument) stays a `Unit` override for
     * upstream callers; tool callers that want the placement summary (and
     * deterministic positioning) use this overload.
     *
     * @param position One of `"center"` (legacy: resolved center point with
     *        ±2px jitter), `"top"` (drop at the target's top edge region —
     *        insert *before* the target on child-index-based reorder lists),
     *        or `"bottom"` (drop at the target's bottom edge region — insert
     *        *after* the target).  Top/bottom points are read from the live
     *        rect inside the page at dispatch time, so they cannot drift
     *        outside the target and carry no jitter.
     * @return A human-readable summary of the source's resulting DOM position,
     *         e.g. `Dropped li#priorityHigh as child 4 of 4 in ul#priorityList`.
     * @throws IllegalArgumentException if [position] is not a known value.
     * @throws WebDriverException if the source or target cannot be located or the drag fails.
     */
    @Throws(WebDriverException::class)
    suspend fun drag(sourceSelector: String, targetSelector: String, position: String): String {
        val normalized = DragDropPosition.from(position).key
        return dragAt(sourceSelector, targetSelector, normalized)
    }

    private suspend fun dragAt(
        sourceSelector: String,
        targetSelector: String,
        position: String,
    ): String {
        noteInteraction()
        requireUnambiguousSelector("drag", sourceSelector)
        requireUnambiguousSelector("drag", targetSelector)
        // Phase 1 — resolve (retryable pieces are covered by their own RPC
        // layers; deterministic failures like a missing element must surface
        // directly instead of being wrapped by the outer retry machinery).
        // Only the target is scrolled into view: the source is bound as a real
        // CDP node, so it needs no viewport presence.  PageHandler's
        // scrollIntoViewIfNeeded prefers a *smooth* JS scroll (animated), whose
        // geometry stays in transit for hundreds of ms — unusable for
        // point-based validation — so use an instant scroll here instead.
        runCatching {
            evaluateValue(
                targetSelector,
                "function(){ this.scrollIntoView({ block: 'center', behavior: 'instant' }); return true; }",
            )
        }

        val source = resolveDragCenter(sourceSelector)
            ?: throw WebDriverException("Source element was not found: $sourceSelector", driver = this@Browser4WebDriver)
        // The target must be *visible*: even an instant scroll commits
        // asynchronously on the renderer, so poll until the resolved center
        // lands inside the viewport (or give up and let the script report the
        // real failure).  Re-scrolling inside the poll would restart any
        // in-flight scroll animation, so the poll only waits and re-reads.
        val target = resolveDragTargetInViewport(targetSelector)
            ?: throw WebDriverException("Target element was not found: $targetSelector", driver = this@Browser4WebDriver)

        if (source.inFrame || target.inFrame) {
            throw WebDriverException(
                "Drag into/from elements inside frames is not supported: '$sourceSelector' -> '$targetSelector'. Run `frame <label>` first.",
                driver = this@Browser4WebDriver
            )
        }
        if (source.inShadow || target.inShadow) {
            throw WebDriverException(
                "Drag into/from elements inside shadow roots is not supported: '$sourceSelector' -> '$targetSelector'. Use snapshot refs inside the shadow scope instead.",
                driver = this@Browser4WebDriver
            )
        }

        // Stamp the sampled target with a per-drag marker. At dispatch time the
        // script re-resolves the sampled CSS path and requires the marker to be
        // present: if a sibling was inserted or the list re-rendered mid-drag,
        // the path now points at a different node and the drag fails loudly
        // instead of dropping on the wrong element. This runs BEFORE the CDP
        // node id is resolved below, because an intervening evaluation can
        // refresh the document and invalidate previously returned node ids.
        val targetToken = "b4d-${System.nanoTime()}-${Random.nextInt(1_000_000)}"
        val targetMarked = evaluateValue(
            targetSelector,
            "function(){ this.__b4DragTargetToken = '$targetToken'; return true; }"
        )
        if (targetMarked != true) {
            throw WebDriverException("Target element was not found: $targetSelector", driver = this@Browser4WebDriver)
        }
        val sourceNode = rpc.invokeOnPage("drag") { page.dom.queryLocator(sourceSelector) }
            ?: throw WebDriverException("Source element was not found: $sourceSelector", driver = this@Browser4WebDriver)

        // Humanize the sequence through the selected [InteractionHumanizer]: it jitters the
        // press/release points (±2px in the default edition) and randomizes the inter-event
        // delays (120-300ms), because constant centers and fixed delays are a fingerprint for
        // synthetic drags. Positioned drops (top/bottom) pin their own point from the live rect
        // inside the page script — ±2px around a center line is exactly what makes
        // insert-before/insert-after a coin flip on child-index-based reorder lists — so the
        // humanizer is told the drop is positioned and must not jitter the target.
        val positioned = position == DragDropPosition.TOP.key || position == DragDropPosition.BOTTOM.key
        val dragPlan = humanizer.dragPlan(
            DragRequest(
                sourceX = source.x,
                sourceY = source.y,
                targetX = target.x,
                targetY = target.y,
                positioned = positioned,
            ),
            delaySource,
        )

        val script = buildDragSequenceScript(
            targetCssPath = target.cssPath,
            sourceX = dragPlan.sourceX,
            sourceY = dragPlan.sourceY,
            targetX = dragPlan.targetX,
            targetY = dragPlan.targetY,
            delays = dragPlan.delays,
            dropPosition = position,
            targetToken = targetToken,
        )

        // Phase 2 — execute the sequence.  The source element is bound as
        // `this` (a real CDP node reference) and userGesture=true keeps
        // user-activation-gated APIs available to page dragstart listeners.
        // Page-side failures (occlusion, missing target) are deterministic:
        // they must propagate immediately with their real message.  Only
        // transient CDP failures are retried, manually, inside this block.
        try {
        withNodeObjectId(browserProtocol, sourceNode) { sourceObjectId ->
            var lastCdpFailure: ChromeDriverException? = null
            // DOM-position fingerprint of the source before any dispatch.
            // An earlier attempt can dispatch the full lifecycle and then die
            // with a *transient* CDP error; the retry's script pre-check then
            // reports the target as occluded/moved only because the page
            // already reordered.  When that happens, verify by measuring:
            // if the source demonstrably moved, the drag took effect and the
            // failure is a false negative — report success instead of throwing.
            val positionBefore = sourcePositionFingerprint(sourceObjectId)
            var dragSucceeded = false
            // A plain `for` + `break`: `repeat` has no break, and a `return@repeat` on success is a
            // `continue`, which dispatched the whole dragstart → drop → dragend lifecycle three
            // times per command (pages with non-idempotent drop handlers ran their side effect
            // three times). Attempts 2 and 3 therefore only run after a transient CDP failure.
            for (attempt in 0 until 3) {
                try {
                    val result = browserProtocol.callFunctionOn(
                        script,
                        objectId = sourceObjectId,
                        returnByValue = true,
                        userGesture = true,
                        awaitPromise = true,
                    )
                    val scriptError = dragScriptErrorMessage(result?.result?.value)
                    if (scriptError == null) {
                        dragSucceeded = true
                        break
                    }
                    if (attempt > 0 && positionBefore != null) {
                        val positionAfter = sourcePositionFingerprint(sourceObjectId)
                        if (positionAfter != null && positionAfter != positionBefore) {
                            logger.warn(
                                "Drag of '$sourceSelector' to '$targetSelector' failed its retry pre-check " +
                                    "($scriptError) but the source element already moved in the DOM — an earlier " +
                                    "attempt dispatched the drag lifecycle. Treating the drag as completed."
                            )
                            dragSucceeded = true
                            break
                        }
                    }
                    throw WebDriverException(
                        "Failed to drag '$sourceSelector' to '$targetSelector': $scriptError",
                        driver = this@Browser4WebDriver
                    )
                } catch (e: WebDriverException) {
                    throw e
                } catch (e: ChromeDriverException) {
                    lastCdpFailure = e
                    if (attempt < 2) {
                        logger.warn(
                            "Drag of '$sourceSelector' to '$targetSelector' hit a transient CDP failure " +
                                "({}); retrying (attempt {} of 3)",
                            e.message, attempt + 2
                        )
                        delay(200)
                    }
                }
            }
            if (!dragSucceeded) {
                lastCdpFailure?.let { throw it }
            }
        }
        } finally {
            runCatching {
                evaluateValue(targetSelector, "function(){ delete this.__b4DragTargetToken; return true; }")
            }
        }

        // Report where the source ended up so callers can verify the placement
        // (deterministic intent) instead of trusting the drop silently.
        val summary = elementPositionReport(sourceSelector)
        gap("drag")
        return summary
    }

    /**
     * Read the current DOM position of the drag source (by CDP object id) as a
     * comparable fingerprint string: `{ok, parentKey, index, total}`.  Returns
     * null when the read fails (transient CDP error) — callers treat null as
     * "cannot verify" and keep the original error instead of guessing.
     */
    private suspend fun sourcePositionFingerprint(sourceObjectId: String): String? =
        try {
            val result = browserProtocol.callFunctionOn(
                dragPositionFingerprintJs(),
                objectId = sourceObjectId,
                returnByValue = true,
            )
            result?.result?.value as? String
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("Failed to read the drag source position fingerprint: ${e.message}")
            null
        }

    /**
     * Describe where the element matched by [selector] currently sits in the
     * DOM (parent element and child index).  Used after a drag to report the
     * resulting placement to the caller.  Falls back to a notice when the
     * element can no longer be located (a drop target may have consumed it).
     */
    internal suspend fun elementPositionReport(selector: String): String {
        val value = evaluateValue(selector, dragPositionReportJs())
        return parseDragPositionReport(value)
            ?: "The source element is no longer in the document after the drag; the drop target may have consumed it."
    }

    /**
     * Resolve the viewport center, stable CSS path, and frame residency of
     * [selector] via the driver's locator path.  Supports CSS selectors, XPath,
     * `backend:nodeId` and `eN` snapshot refs (the upstream evaluateValue
     * locator resolution), so drag works with every locator format the rest of
     * the CLI accepts. Returns null when the element does not exist or cannot
     * be re-located by CSS path.
     */
    private suspend fun resolveDragCenter(selector: String): DragCenter? {
        val value = evaluateValue(selector, dragCenterJs())
        val center = parseDragCenter(value) ?: return null
        if (!center.connected) {
            throw WebDriverException(
                "Element [$selector] is no longer connected to the document (removed or stale ref). " +
                    "Re-run `snapshot` to refresh refs.",
                driver = this@Browser4WebDriver
            )
        }
        return center
    }

    /**
     * Resolve [selector] like [resolveDragCenter], but keep polling until the
     * element's center is inside the viewport (scroll commits and smooth-scroll
     * animations are asynchronous, so a single read can observe stale
     * geometry).  Never re-scrolls inside the poll — that would restart any
     * in-flight scroll animation.  Returns the last resolution when the
     * element never becomes visible; the drag script then reports the real
     * failure (e.g. occluded) instead of this helper guessing.
     */
    private suspend fun resolveDragTargetInViewport(selector: String): DragCenter? {
        var last: DragCenter? = null
        repeat(15) {
            last = resolveDragCenter(selector) ?: return null
            val visible = last.viewportWidth <= 0 || (
                last.x >= 0 &&
                    last.y >= 0 &&
                    last.x <= last.viewportWidth &&
                    last.y <= last.viewportHeight
                )
            if (visible) {
                return last
            }
            delay(150)
        }
        return last
    }

    /**
     * Generate a unique, stable CSS selector for the element matched by
     * [selector].  Overrides the base implementation with an anchor-first
     * algorithm (stable id / data-testid / aria-label / name / semantic class
     * / short path / `:nth-of-type`) that drops dynamic ids and utility/state
     * classes and validates `querySelectorAll(locator).length === 1` before
     * returning.  Elements in a shadow root or iframe are rejected with a
     * scope hint because a main-document CSS selector cannot reach them.
     */
    @Throws(WebDriverException::class)
    override suspend fun generateLocator(selector: String): String? {
        val raw = evaluateValue(selector, Browser4WebDriverScripts.generateLocatorJs())
            ?: throw WebDriverException(
                Browser4WebDriverParsers.selectorNotFoundMessage("generate-locator", selector),
                driver = this@Browser4WebDriver
            )
        return Browser4WebDriverParsers.generatedLocatorOrThrow(raw)
    }

    // ---------------------------------------------------------------------------
    // upload fix — the upstream pulsar-browser upload
    // (1) silently reports success when the selector matches no element
    //     (RobustRPC.invokeOnElement skips the block for a null node),
    // (2) fails with an opaque CDP -32000 error when the target is not a
    //     file input or a path is not readable by the browser process, and
    // (3) sets files through the session-scoped `nodeId`, which is unstable
    //     across CDP sessions.
    //
    // This override keeps the whole chain — element resolution, DOM.describeNode
    // and DOM.setFileInputFiles — inside ONE RobustRPC call (same CDP session),
    // switches to the stable backendNodeId (agent-browser style), validates the
    // target is really an `<input type="file">`, and turns every silent or
    // opaque failure into an explicit, actionable error.
    // ---------------------------------------------------------------------------

    /**
     * Upload [paths] to the file input identified by [selector], failing loudly
     * (never silently) on every error path:
     *
     * - no element matches [selector] → `IllegalArgumentException` with a
     *   stale-ref hint;
     * - the target is not an `<input type="file">` → `IllegalArgumentException`;
     * - `DOM.setFileInputFiles` is rejected by Chromium (unreadable/relative
     *   path, wrong host topology) → `WebDriverException` wrapping the original
     *   CDP error with deployment guidance.
     *
     * The file paths are read by the **browser process** — in local mode that is
     * this machine (the CLI canonicalizes paths before dispatch); with a remote
     * backend the paths must exist on the backend/browser host.
     *
     * @param selector A CSS selector, XPath, or "backend:nodeId" locator for the file input.
     * @param paths Absolute paths of the files to upload (one or more).
     * @throws IllegalArgumentException on empty paths, a missing target, or a non-file-input target.
     * @throws WebDriverException when the CDP upload fails.
     */
    @Throws(WebDriverException::class)
    override suspend fun upload(selector: String, paths: List<String>) {
        if (paths.isEmpty() || paths.any { it.isBlank() }) {
            throw IllegalArgumentException(
                "upload requires at least one non-empty file path (got ${paths.size} path(s))"
            )
        }

        // All CDP steps run inside one RobustRPC attempt so the resolved DOM
        // node ids stay valid for the whole chain.
        val uploaded = rpc.invokeOnElement(selector, "upload", focus = true) { nodeRef ->
            if (!nodeRef.mayExist()) {
                // WebDriverException (not IllegalStateException): exceptions
                // thrown inside the RobustRPC block must be of a type RobustRPC
                // rethrows verbatim (ChromeDriverException/WebDriverException),
                // otherwise they are wrapped into a generic "Unexpected error in
                // [upload]" that hides the real cause from the user.
                throw WebDriverException(
                    "upload: could not resolve element for selector [$selector]",
                    driver = this
                )
            }

            val node = browserProtocol.describeNode(
                nodeId = nodeRef.nodeId.takeIf { it > 0 },
                backendNodeId = nodeRef.backendNodeId.takeIf { it > 0 },
                objectId = nodeRef.objectId,
            )

            // nodeName is uppercase for HTML elements ("INPUT"); missing
            // attributes means an <input> without an explicit type — which is
            // type=text, i.e. NOT a file input.
            val nodeName = node.nodeName?.uppercase()
            if (nodeName != "INPUT") {
                throw WebDriverException(
                    "upload: the target [$selector] is a <${nodeName ?: "unknown"}>, not a file input. " +
                        "Upload targets must be <input type=\"file\"> elements.",
                    driver = this
                )
            }
            val attributes = node.attributes.orEmpty()
            val isFileType = attributes
                .chunked(2)
                .any { (name, value) ->
                    name.equals("type", ignoreCase = true) && value.equals("file", ignoreCase = true)
                }
            if (!isFileType) {
                throw WebDriverException(
                    "upload: the target [$selector] is an <input> without type=\"file\" — " +
                        "only file inputs accept uploads.",
                    driver = this
                )
            }
            val backendNodeId = node.backendNodeId
            if (backendNodeId == null || backendNodeId <= 0) {
                throw WebDriverException(
                    "upload: DOM.describeNode returned no backendNodeId for selector [$selector]",
                    driver = this
                )
            }

            // The typed BrowserProtocol.setFileInputFiles only accepts the
            // session-scoped nodeId; the generic CDP channel accepts the
            // stable backendNodeId (browser_protocol.json:8358-8363) and works
            // over both the direct and the extension-relay transports.
            try {
                browserProtocol.executeCdpCommand(
                    "DOM.setFileInputFiles",
                    mapOf("files" to paths, "backendNodeId" to backendNodeId)
                )
            } catch (e: Exception) {
                throw WebDriverException(
                    "upload to [$selector] failed. DOM.setFileInputFiles requires absolute paths " +
                        "that are readable by the browser process (the machine hosting the backend). " +
                        "Original error: ${e.message}",
                    e,
                    driver = this
                )
            }
            true
        }

        if (uploaded != true) {
            throw IllegalArgumentException(
                "upload: no element found for selector [$selector]. " +
                    "The selector may be stale — re-run `snapshot` to refresh refs."
            )
        }
    }

    // ---------------------------------------------------------------------------
    // selectOption fix — the upstream pulsar-browser selectOption reports
    // success even when no element matches, which silently swallows typos and
    // stale refs.  This override probes the target first (via the driver's own
    // locator path, so CSS/XPath/backend:nodeId/eN all work) and fails loudly
    // before delegating.  Only the missing-target case is treated as "not
    // found" — driver, session and transport failures keep propagating (they
    // throw inside evaluateValue rather than returning null).
    // ---------------------------------------------------------------------------

    /**
     * Select [values] in the option element identified by [selector], failing
     * loudly when the target does not exist (the upstream implementation
     * reports success even for a missing element, silently swallowing typos
     * and stale refs).
     *
     * @param selector A CSS selector, XPath, or "backend:nodeId" locator for the select element.
     * @param values The option values to select.
     * @return The selected option values.
     * @throws WebDriverException if the element cannot be located or the selection fails.
     */
    @Throws(WebDriverException::class)
    override suspend fun selectOption(selector: String, values: List<String>): List<String> {
        requireUnambiguousSelector("select-option", selector)
        val exists = evaluateValue(selector, "function(){ return this == null ? null : (this.isConnected === false ? 'detached' : true); }")
        selectOptionTargetError(selector, exists)?.let { throw IllegalArgumentException(it) }
        return super.selectOption(selector, values)
    }

    // ---------------------------------------------------------------------------
    // Dialog state fix — upstream dialogAccept/dialogDismiss call CDP
    // Page.handleJavaScriptDialog directly but never drain DialogHandler's
    // pending queue, and DialogHandler.onDialogClosed only logs.  The
    // tool-layer "blocked by a native dialog" guard checks that queue, so a
    // handled dialog keeps failing screenshots/health-checks until the session
    // is closed. These overrides acknowledge the queue head after CDP succeeds.
    // ---------------------------------------------------------------------------

    /**
     * Fail loudly when a native JavaScript dialog (alert/confirm/prompt) is
     * blocking the page.  Read-state operations that require JS execution via
     * CDP (ariaSnapshot, evaluate, select*, …) queue behind an open dialog and
     * never complete; this guard surfaces a clear error so the caller knows to
     * accept or dismiss the dialog first.
     *
     * @throws IllegalStateException when a dialog is pending.
     */
    fun requireNoPendingDialog() {
        val dialog = dialogHandler.peekPendingDialog() ?: return
        val type = dialog.type
        val message = if (dialog.message.length > 80) dialog.message.take(80) + "..." else dialog.message
        throw IllegalStateException(
            "Page is blocked by a native $type dialog${if (message.isNotEmpty()) ": \"$message\"" else ""}. " +
                "Use dialog-accept or dialog-dismiss to handle the dialog before reading page state."
        )
    }

    /**
     * Accept the current JavaScript dialog, then acknowledge exactly the dialog
     * CDP handled (queue head) so later pending entries stay intact.
     */
    @Throws(WebDriverException::class)
    override suspend fun dialogAccept(promptText: String?): Unit {
        super.dialogAccept(promptText)
        acknowledgeHandledDialog()
    }

    /**
     * Dismiss (Cancel) the current JavaScript dialog, then acknowledge exactly
     * the dialog CDP handled (see [dialogAccept]).
     */
    @Throws(WebDriverException::class)
    override suspend fun dialogDismiss(): Unit {
        super.dialogDismiss()
        acknowledgeHandledDialog()
    }

    /**
     * Remove only the head of [DialogHandler]'s pending queue — the dialog CDP
     * just handled.  Unlike draining the whole queue, later entries (dialogs
     * queued after this one) are preserved.  The queue is only appended by
     * `Page.javascriptDialogOpening` and never emptied by the upstream dialog
     * path, so it must be acknowledged explicitly after a CDP
     * `Page.handleJavaScriptDialog` call.
     */
    private fun acknowledgeHandledDialog() {
        val acknowledged = dialogHandler.getPendingDialog()
        if (acknowledged != null) {
            logger.debug(
                "Acknowledged dialog handled by CDP: type={} message={}",
                acknowledged.type,
                acknowledged.message,
            )
        } else {
            // The opening event may still be in flight over the WebSocket, or
            // the dialog was opened before DialogHandler subscribed.  Nothing
            // to remove — the stale-entry risk this fix guards against does
            // not apply to a queue that is already empty.
            logger.debug("No pending dialog event to acknowledge after CDP dialog handling")
        }
    }
}
