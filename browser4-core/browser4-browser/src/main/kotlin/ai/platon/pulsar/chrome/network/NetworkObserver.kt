package ai.platon.pulsar.chrome.network

import ai.platon.cdt.kt.protocol.events.network.LoadingFailed
import ai.platon.cdt.kt.protocol.events.network.LoadingFinished
import ai.platon.cdt.kt.protocol.events.network.RequestWillBeSent
import ai.platon.cdt.kt.protocol.events.network.RequestWillBeSentExtraInfo
import ai.platon.cdt.kt.protocol.events.network.ResponseReceived
import ai.platon.cdt.kt.protocol.events.network.ResponseReceivedExtraInfo
import ai.platon.cdt.kt.protocol.support.types.EventListener
import ai.platon.cdt.kt.protocol.types.network.ResourceType
import ai.platon.pulsar.api.BrowserProtocol
import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import java.lang.ref.WeakReference
import java.util.Base64
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred

/**
 * Immutable snapshot of the main document HTTP response tracked for the current
 * navigation of a tab.
 *
 * The base library's `NavigateEntry.mainResponseStatus` is always `-1` on Browser4
 * sessions because [NetworkObserver] owns the tab's CDP `Network.*` listener slots
 * before the base `NetworkManager` can register them. This snapshot is the
 * Browser4-side replacement, built from the same events.
 *
 * @property generation monotonically increasing navigation id, bumped by
 *   [NetworkObserver.markNavigationStart]; `0` means no navigation was marked yet.
 * @property requestedUrl the url requested by the navigation command.
 * @property requestId the CDP request id of the main document request, empty when unknown.
 * @property url the url of the latest observed main document request/response (redirect-aware).
 * @property status the HTTP status of the latest main document response, `-1` when unknown.
 * @property errorText the network error text when the main document request failed.
 * @property completed whether the main document request finished (successfully or not).
 * @property lastError tracker-internal failure (event handling error), null when healthy.
 */
data class MainDocumentResponse(
    val generation: Long = 0L,
    val requestedUrl: String = "",
    val requestId: String = "",
    val url: String = "",
    val loaderId: String = "",
    val frameId: String = "",
    val status: Int = -1,
    val statusText: String = "",
    val headers: Map<String, Any?> = emptyMap(),
    val mimeType: String = "",
    val fromDiskCache: Boolean = false,
    val protocol: String = "",
    val errorText: String? = null,
    val canceled: Boolean = false,
    val completed: Boolean = false,
    val lastError: String? = null,
) {
    /** Whether [NetworkObserver.markNavigationStart] was called for a navigation. */
    val hasNavigation: Boolean get() = generation > 0L

    /** Whether an HTTP response for the main document was observed. */
    val hasResponse: Boolean get() = status > 0

    /** Whether the main document request failed at the network layer. */
    val failed: Boolean get() = errorText != null || canceled

    /** Whether a navigation was started but neither a response nor a failure was observed yet. */
    val isUnknown: Boolean get() = hasNavigation && !hasResponse && !failed
}

/**
 * Observes the CDP `Network` domain of one tab: tracks every request/response
 * in a bounded in-memory store and optionally records a HAR session with
 * response bodies.
 *
 * ## Wiring
 *
 * The observer attaches to the tab's [BrowserProtocol] once (lazily, on first
 * use) by enabling the `Network` domain and subscribing through the typed
 * `on*` listener methods — the same consumption path the base library's own
 * `NetworkManager` uses:
 *
 * - `Network.requestWillBeSent` / `Network.requestWillBeSentExtraInfo` — create
 *   and complete the request side of a tracked entry.
 * - `Network.responseReceived` / `Network.responseReceivedExtraInfo` — fill in
 *   the response side.
 * - `Network.loadingFinished` / `Network.loadingFailed` — mark the entry
 *   finished; while a HAR recording is active, response bodies are fetched via
 *   `Network.getResponseBody` before Chrome evicts them (e.g. on navigation).
 *
 * ## Threading
 *
 * CDP events arrive on the transport's event dispatcher coroutine; tool calls
 * arrive on arbitrary request threads. All store mutations are guarded by a
 * single lock, and event handlers never throw (a failing handler must not
 * break the transport's event dispatch loop).
 *
 * @param browserProtocol The tab's protocol facade, used for the Network domain
 * and body retrieval.
 */
class NetworkObserver(
    browserProtocol: BrowserProtocol,
) {
    /**
     * Weak reference to the tab protocol. The per-protocol registry below
     * holds this observer strongly, so a strong protocol reference here would
     * pin the protocol (and its entry) forever. The protocol is kept alive by
     * its driver anyway while the tab lives.
     */
    private val browserProtocolRef = WeakReference(browserProtocol)
    private val browserProtocol: BrowserProtocol
        get() = browserProtocolRef.get() ?: error("NetworkObserver: tab protocol has been disposed")

    companion object {
        private val logger = getLogger(NetworkObserver::class)

        /** Upper bound on tracked requests; oldest entries are evicted first. */
        const val MAX_TRACKED_REQUESTS = 5_000

        /** Bodies larger than this are never captured for request detail. */
        const val MAX_DETAIL_BODY_BYTES = 1 * 1024 * 1024

        /** Default quiet window for [isNetworkIdle]. */
        const val DEFAULT_IDLE_TIMEOUT_MILLIS = 1_000L

        /**
         * One observer per tab protocol, shared by every driver wrapping that
         * tab. The base library's event dispatcher keeps only ONE listener per
         * event key (`ConcurrentSkipListSet` keyed by `Network.requestWillBeSent`
         * etc.), so a second observer for the same protocol would silently
         * never receive events — and the base `NetworkManager` grabs the slot
         * on first navigation. Sharing per protocol keeps a single registration
         * and a single tracked store per tab.
         *
         * Weak keys: when the tab (and its protocol) is garbage collected the
         * entry disappears — no explicit cleanup needed. The observer holds the
         * protocol weakly, so it never pins the map entry.
         */
        private val observersByProtocol =
            java.util.Collections.synchronizedMap(WeakHashMap<BrowserProtocol, NetworkObserver>())

        /** The observer for [browserProtocol], creating one on first use. */
        fun forProtocol(browserProtocol: BrowserProtocol): NetworkObserver {
            return observersByProtocol.computeIfAbsent(browserProtocol) { NetworkObserver(it) }
        }
    }

    private val lock = Any()
    private val requests = mutableListOf<TrackedNetworkRequest>()
    private val listeners = CopyOnWriteArrayList<EventListener>()

    /** In-flight request ids, used by [isNetworkIdle]. Guarded by [lock]. */
    private val activeRequestIds = mutableSetOf<String>()

    /** Wall-clock millis of the last observed Network event; 0 when none. Guarded by [lock]. */
    private var lastNetworkActivityMillis = 0L

    /**
     * Main document response snapshot for the current navigation. Written under
     * [lock] as a whole immutable value, read lock-free through the volatile field.
     */
    @Volatile
    private var mainDocumentState = MainDocumentResponse()

    @Volatile
    private var enabled = false

    /** Whether the buffered `Network.enable` (large buffers) has been applied. */
    @Volatile
    private var bufferedEnableApplied = false

    /** Whether the CDP event listeners are registered (exactly once). */
    @Volatile
    private var listenerRegistered = false

    /** Completed when the current [ensureEnabled] run finishes; null when idle. */
    private var enablingDeferred: CompletableDeferred<Unit>? = null

    @Volatile
    private var harRecording = false
    private var harContentMode = HarContentMode.NONE
    private var harEmbeddedBodyBytes = 0L

    /** Whether a HAR recording is currently active. */
    val isHarRecording: Boolean get() = harRecording

    /**
     * Snapshot of the main document HTTP response for the most recent navigation
     * marked on this tab. Safe to read from any thread; never throws.
     */
    val mainDocumentResponse: MainDocumentResponse
        get() = mainDocumentState

    /**
     * Whether the tab's network has been idle for at least [idleTimeoutMillis]:
     * no in-flight request and no Network event within the timeout. Returns true
     * when no Network event has ever been observed on this observer.
     *
     * This is the Browser4-side replacement for the base `NetworkManager.isIdle`,
     * which never sees events on Browser4 sessions (the base `NetworkManager` loses
     * the CDP listener slots to this observer) and therefore reports idle immediately.
     */
    fun isNetworkIdle(idleTimeoutMillis: Long = DEFAULT_IDLE_TIMEOUT_MILLIS): Boolean {
        synchronized(lock) {
            if (activeRequestIds.isNotEmpty()) return false
            if (lastNetworkActivityMillis <= 0L) return true
            return System.currentTimeMillis() - lastNetworkActivityMillis >= idleTimeoutMillis
        }
    }

    /**
     * Start tracking the main document response for a new navigation on this tab.
     *
     * Resets the previous navigation's snapshot (a new [MainDocumentResponse.generation]
     * is assigned) and returns the generation id. The tracker then records the
     * main frame's `DOCUMENT` request/response, follows redirect hops, and records
     * `loadingFailed` errors — all from the CDP listeners this observer already owns.
     *
     * @param requestedUrl the url the navigation command requested (for diagnostics).
     * @param mainFrameId the top-level frame id when known; null falls back to the
     *   first `DOCUMENT` request of the navigation.
     * @return the new navigation generation.
     */
    fun markNavigationStart(requestedUrl: String, mainFrameId: String? = null): Long {
        synchronized(lock) {
            val next = mainDocumentState.generation + 1
            mainDocumentState = MainDocumentResponse(
                generation = next,
                requestedUrl = requestedUrl,
                frameId = mainFrameId ?: "",
            )
            return next
        }
    }

    /**
     * Record that the current navigation failed before a network failure event
     * could be observed (for example the navigation command itself threw).
     *
     * A no-op when no navigation was marked on this tab.
     */
    fun markNavigationFailed(errorText: String) {
        synchronized(lock) {
            val state = mainDocumentState
            if (!state.hasNavigation) return
            mainDocumentState = state.copy(
                errorText = errorText,
                completed = true,
                lastError = errorText,
            )
        }
    }

    /**
     * Register the CDP event listeners WITHOUT enabling the Network domain.
     *
     * The base library registers its own `Network.*` listeners lazily on the
     * first navigation — and its event dispatcher keeps only ONE listener per
     * event key, so a listener registered afterwards would silently never be
     * invoked. Registering at driver creation (before any navigation) claims
     * the slot first; [ensureEnabled] later only flips the domain on.
     *
     * Idempotent; safe to call from every driver wrapping the same tab.
     */
    fun preRegister() {
        registerListeners()
    }

    /**
     * Enable the Network domain and attach event listeners. Idempotent and
     * safe under concurrent first calls: the first caller enables (listeners
     * are registered *before* the domain so no event can slip through the
     * gap), every concurrent caller waits for that run to finish instead of
     * proceeding on a half-enabled observer.
     *
     * @param maxTotalBufferSize / [maxResourceBufferSize] optional `Network.enable`
     * buffer sizes; used by HAR recording so response bodies survive until
     * [harStop] drains them. When given, enabling happens in a single
     * `Network.enable` call so a concurrent plain enable can never override
     * the larger buffers. When the domain is already enabled *without* the
     * requested buffers (e.g. `network requests` ran first), the domain is
     * re-enabled with the buffers — matching agent-browser, whose
     * `har start` always re-applies its buffer sizes.
     */
    suspend fun ensureEnabled(
        maxTotalBufferSize: Long? = null,
        maxResourceBufferSize: Long? = null,
    ) {
        val buffersRequested = maxTotalBufferSize != null
        while (true) {
            if (enabled && (!buffersRequested || bufferedEnableApplied)) return
            val (isCreator, deferred) = synchronized(lock) {
                if (enabled && (!buffersRequested || bufferedEnableApplied)) return
                val existing = enablingDeferred
                if (existing != null) {
                    false to existing
                } else {
                    true to CompletableDeferred<Unit>().also { enablingDeferred = it }
                }
            }
            if (!isCreator) {
                // Wait for the in-flight enabling run, then re-evaluate: that
                // run may not have applied the configuration we need.
                deferred.await()
                continue
            }
            try {
                // Register listeners first: events can only arrive once the
                // domain is enabled, so nothing is lost between the two calls.
                registerListeners()
                if (buffersRequested) {
                    browserProtocol.executeCdpCommand(
                        "Network.enable",
                        mapOf(
                            "maxTotalBufferSize" to maxTotalBufferSize,
                            "maxResourceBufferSize" to (maxResourceBufferSize ?: 0L),
                        ),
                    )
                    bufferedEnableApplied = true
                } else {
                    browserProtocol.networkEnable()
                }
                enabled = true
                logger.info("Network observer enabled for tab")
                return
            } finally {
                synchronized(lock) {
                    enablingDeferred = null
                    deferred.complete(Unit)
                }
            }
        }
    }

    /**
     * List tracked requests, optionally filtered.
     *
     * Redirect hops are kept as separate entries (one per
     * `requestWillBeSent`, matching agent-browser), so a redirected request
     * may appear multiple times with the same requestId and different URLs.
     *
     * @param filter Only requests whose URL contains this text (case-insensitive).
     * @param type Only requests whose CDP resource type is in this comma-separated list.
     * @param method Only requests with this HTTP method (case-insensitive).
     * @param status Status filter: exact code (`200`), wildcard (`2xx`), or range (`400-499`).
     * @param clear When true, drop all tracked requests first.
     */
    fun networkRequests(
        filter: String? = null,
        type: String? = null,
        method: String? = null,
        status: String? = null,
        clear: Boolean = false,
    ): List<TrackedNetworkRequest> {
        if (clear) {
            synchronized(lock) { requests.clear() }
        }
        val types = type?.split(',')?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }.orEmpty()
        val filterLower = filter?.lowercase()?.takeIf { it.isNotBlank() }
        val methodUpper = method?.uppercase()?.takeIf { it.isNotBlank() }
        val statusMatcher = StatusFilter.parse(status)

        val result = synchronized(lock) {
            requests.filter { request ->
                (filterLower == null || request.url.lowercase().contains(filterLower)) &&
                    (types.isEmpty() || request.resourceType.lowercase() in types) &&
                    (methodUpper == null || request.method.uppercase() == methodUpper) &&
                    statusMatcher.matches(request.status)
            }
        }
        return result
    }

    /**
     * Full detail of one tracked request (the most recent entry for the id,
     * i.e. the current hop of a redirect chain), including the response body
     * when it can be retrieved (fetched once on demand, capped at
     * [MAX_DETAIL_BODY_BYTES]).
     *
     * @throws IllegalArgumentException when the request id is unknown.
     */
    suspend fun networkRequestDetail(requestId: String): Map<String, Any?> {
        ensureEnabled()
        val request = synchronized(lock) { lastById(requestId) }
            ?: throw IllegalArgumentException("Unknown network request id: $requestId")
        // Fetch the body on demand for finished, non-failed requests that have
        // not been captured yet. responseBodyBytes != null means the body was
        // already attempted (and skipped for size) — do not refetch it.
        if (request.finished && request.errorText == null &&
            request.responseBody == null && request.responseBodyBytes == null
        ) {
            fetchResponseBody(requestId)
        }
        val updated = synchronized(lock) { lastById(requestId) ?: request }
        return mapOf(
            "request" to updated,
            "responseBody" to (updated.responseBodyText() ?: ""),
        )
    }

    /**
     * Start a HAR recording session. Requests that finish afterwards get their
     * response bodies captured (subject to the content mode and size budgets).
     *
     * The Network domain is enabled with larger buffers (like agent-browser)
     * so Chrome keeps response bodies alive until [harStop] drains them.
     *
     * @param contentMode Which bodies to embed: `none`, `text`, or `all`.
     */
    suspend fun harStart(contentMode: HarContentMode): Map<String, Any?> {
        // Enabling with the larger buffers happens in the single
        // Network.enable call inside ensureEnabled, so a concurrent plain
        // enable can never reset them afterwards.
        ensureEnabled(
            maxTotalBufferSize = 100_000_000,
            maxResourceBufferSize = 10_000_000,
        )
        synchronized(lock) {
            harRecording = true
            harContentMode = contentMode
            harEmbeddedBodyBytes = 0L
        }
        logger.info("HAR recording started (content={})", contentMode.apiName)
        return mapOf(
            "recording" to true,
            "contentMode" to contentMode.apiName,
        )
    }

    /**
     * Stop the active HAR recording and build the HAR document from every
     * request observed since the observer was created.
     *
     * @return The HAR document plus recording metadata.
     */
    suspend fun harStop(): Map<String, Any?> {
        ensureEnabled()
        val (mode, snapshot) = synchronized(lock) {
            val mode = harContentMode
            harRecording = false
            mode to requests.toList()
        }
        logger.info("HAR recording stopped (content={}, entries={})", mode.apiName, snapshot.size)
        val har = HarBuilder.build(snapshot, mode, browser = browserMetadata())
        return mapOf(
            "recording" to false,
            "contentMode" to mode.apiName,
            "entries" to snapshot.size,
            "har" to har,
        )
    }

    /**
     * Best-effort browser metadata for the HAR `log.browser` object
     * (`Browser.getVersion`). Returns null when unavailable.
     */
    private suspend fun browserMetadata(): Map<String, Any?>? {
        return try {
            when (val result = browserProtocol.executeCdpCommand("Browser.getVersion", null)) {
                is Map<*, *> -> {
                    val product = result["product"]?.toString() ?: return null
                    val slash = product.indexOf('/')
                    val name = if (slash > 0) product.substring(0, slash) else product
                    val version = if (slash > 0) product.substring(slash + 1) else ""
                    mapOf(
                        "name" to name,
                        "version" to version,
                        "userAgent" to (result["userAgent"]?.toString() ?: ""),
                    )
                }
                else -> null
            }
        } catch (e: Exception) {
            logger.debug("Failed to query browser version for HAR: {}", e.message)
            null
        }
    }

    // ------------------------------------------------------------------
    // Event handlers — called from the transport's event dispatcher
    // ------------------------------------------------------------------

    internal fun onRequestWillBeSent(event: RequestWillBeSent) {
        trackMainDocument { updateMainDocumentOnRequest(event) }
        try {
            val request = event.request
            val timestampMillis = if (event.wallTime > 0) (event.wallTime * 1000.0).toLong()
            else System.currentTimeMillis()
            val tracked = TrackedNetworkRequest(
                requestId = event.requestId,
                url = request.url,
                method = request.method,
                resourceType = event.type?.name ?: "Other",
                timestamp = timestampMillis,
                timestampMonotonic = event.timestamp,
                frameId = event.frameId,
                loaderId = event.loaderId,
                requestHeaders = request.headers ?: emptyMap(),
                postData = request.postData,
            )
            synchronized(lock) {
                activeRequestIds.add(event.requestId)
                lastNetworkActivityMillis = System.currentTimeMillis()
                // Keep every hop of a redirect chain as its own entry, like
                // agent-browser's tracked_requests list.
                requests.add(tracked)
                evictIfNeeded()
            }
        } catch (e: Exception) {
            logger.warn("Failed to handle Network.requestWillBeSent: {}", e.message)
        }
    }

    internal fun onRequestWillBeSentExtraInfo(event: RequestWillBeSentExtraInfo) {
        try {
            val headers = event.headers ?: return
            synchronized(lock) {
                val index = lastIndexById(event.requestId) ?: return
                requests[index] = requests[index].copy(requestHeaders = headers)
            }
        } catch (e: Exception) {
            logger.warn("Failed to handle Network.requestWillBeSentExtraInfo: {}", e.message)
        }
    }

    internal fun onResponseReceived(event: ResponseReceived) {
        trackMainDocument { updateMainDocumentOnResponse(event) }
        try {
            val response = event.response
            synchronized(lock) {
                lastNetworkActivityMillis = System.currentTimeMillis()
                val index = lastIndexById(event.requestId) ?: return
                val current = requests[index]
                requests[index] = current.copy(
                    status = response.status,
                    statusText = response.statusText,
                    responseHeaders = response.headers ?: current.responseHeaders,
                    mimeType = response.mimeType,
                    remoteIPAddress = response.remoteIPAddress,
                    remotePort = response.remotePort,
                    fromDiskCache = response.fromDiskCache,
                    protocol = response.protocol,
                    encodedDataLength = response.encodedDataLength.takeIf { it > 0.0 },
                    timing = response.timing,
                )
            }
        } catch (e: Exception) {
            logger.warn("Failed to handle Network.responseReceived: {}", e.message)
        }
    }

    internal fun onResponseReceivedExtraInfo(event: ResponseReceivedExtraInfo) {
        try {
            val headers = event.headers ?: return
            synchronized(lock) {
                val index = lastIndexById(event.requestId) ?: return
                requests[index] = requests[index].copy(responseHeaders = headers)
            }
        } catch (e: Exception) {
            logger.warn("Failed to handle Network.responseReceivedExtraInfo: {}", e.message)
        }
    }

    internal suspend fun onLoadingFinished(event: LoadingFinished) {
        trackMainDocument { updateMainDocumentOnFinished(event) }
        try {
            synchronized(lock) {
                activeRequestIds.remove(event.requestId)
                lastNetworkActivityMillis = System.currentTimeMillis()
                val index = lastIndexById(event.requestId) ?: return
                val current = requests[index]
                requests[index] = current.copy(
                    finished = true,
                    finishedTimestampMonotonic = event.timestamp,
                    encodedDataLength = current.encodedDataLength ?: event.encodedDataLength.takeIf { it > 0.0 },
                )
            }
            if (shouldCaptureBodies()) {
                fetchResponseBody(event.requestId)
            }
        } catch (e: Exception) {
            logger.warn("Failed to handle Network.loadingFinished: {}", e.message)
        }
    }

    internal fun onLoadingFailed(event: LoadingFailed) {
        trackMainDocument { updateMainDocumentOnFailed(event) }
        try {
            synchronized(lock) {
                activeRequestIds.remove(event.requestId)
                lastNetworkActivityMillis = System.currentTimeMillis()
                val index = lastIndexById(event.requestId) ?: return
                val current = requests[index]
                requests[index] = current.copy(
                    finished = true,
                    finishedTimestampMonotonic = event.timestamp,
                    errorText = event.errorText,
                    canceled = event.canceled,
                )
            }
        } catch (e: Exception) {
            logger.warn("Failed to handle Network.loadingFailed: {}", e.message)
        }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /**
     * Run a main-document tracker update without letting an exception escape into
     * the transport's event dispatch loop. A failure is recorded in the snapshot's
     * `lastError` so readers see a broken tracker instead of a silently stale `-1`.
     */
    private inline fun trackMainDocument(action: () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            logger.warn("Failed to track main document response: {}", e.message)
            synchronized(lock) {
                val state = mainDocumentState
                if (state.hasNavigation) {
                    mainDocumentState = state.copy(lastError = e.message ?: e.javaClass.simpleName)
                }
            }
        }
    }

    /**
     * Track the main document request of the current navigation.
     *
     * A redirect hop keeps the same `requestId` and only updates the url; a new
     * document navigation (new `loaderId`, e.g. a link click that bypassed
     * [markNavigationStart]) resets the response fields. Subframe `DOCUMENT`
     * requests are filtered out once the main frame id is known.
     */
    private fun updateMainDocumentOnRequest(event: RequestWillBeSent) {
        if (event.type != ResourceType.DOCUMENT) return
        synchronized(lock) {
            val state = mainDocumentState
            if (!state.hasNavigation) return
            val eventFrameId = event.frameId
            if (state.frameId.isNotEmpty() && eventFrameId != null && eventFrameId != state.frameId) {
                return
            }
            val isRedirectHop = state.requestId.isNotEmpty() && state.requestId == event.requestId
            val isNewDocument = state.requestId.isEmpty() ||
                (event.loaderId != null && state.loaderId.isNotEmpty() && event.loaderId != state.loaderId)
            if (!isRedirectHop && !isNewDocument) return

            val reset = isNewDocument && !isRedirectHop
            mainDocumentState = state.copy(
                requestId = event.requestId,
                url = event.request.url,
                loaderId = event.loaderId ?: state.loaderId,
                frameId = event.frameId ?: state.frameId,
                status = if (reset) -1 else state.status,
                statusText = if (reset) "" else state.statusText,
                headers = if (reset) emptyMap() else state.headers,
                mimeType = if (reset) "" else state.mimeType,
                fromDiskCache = if (reset) false else state.fromDiskCache,
                protocol = if (reset) "" else state.protocol,
                errorText = if (reset) null else state.errorText,
                canceled = if (reset) false else state.canceled,
                completed = if (reset) false else state.completed,
                lastError = if (reset) null else state.lastError,
            )
        }
    }

    /**
     * Track the main document response. The latest hop overwrites earlier ones, so
     * a redirect chain naturally settles on the final response status.
     */
    private fun updateMainDocumentOnResponse(event: ResponseReceived) {
        if (event.type != ResourceType.DOCUMENT) return
        synchronized(lock) {
            val state = mainDocumentState
            if (!state.hasNavigation || state.requestId.isEmpty() || state.requestId != event.requestId) return
            if (state.frameId.isNotEmpty() && event.frameId != state.frameId) return
            val response = event.response
            val headers = mutableMapOf<String, Any?>()
            response.headers.forEach { (key, value) -> headers[key] = value }
            mainDocumentState = state.copy(
                url = response.url.ifEmpty { state.url },
                status = response.status,
                statusText = response.statusText,
                headers = headers,
                mimeType = response.mimeType,
                fromDiskCache = response.fromDiskCache == true,
                protocol = response.protocol ?: "",
            )
        }
    }

    private fun updateMainDocumentOnFinished(event: LoadingFinished) {
        synchronized(lock) {
            val state = mainDocumentState
            if (!state.hasNavigation || state.requestId.isEmpty() || state.requestId != event.requestId) return
            mainDocumentState = state.copy(completed = true)
        }
    }

    private fun updateMainDocumentOnFailed(event: LoadingFailed) {
        synchronized(lock) {
            val state = mainDocumentState
            if (!state.hasNavigation || state.requestId.isEmpty() || state.requestId != event.requestId) return
            mainDocumentState = state.copy(
                errorText = event.errorText,
                canceled = event.canceled == true,
                completed = true,
                lastError = event.errorText,
            )
        }
    }

    private fun registerListeners() {
        // Called only from the single-flight creator of ensureEnabled, so a
        // plain flag guard suffices — no concurrent registration is possible.
        if (listenerRegistered) return
        listeners += browserProtocol.onRequestWillBeSent { event -> onRequestWillBeSent(event) }
        listeners += browserProtocol.onRequestWillBeSentExtraInfo { event -> onRequestWillBeSentExtraInfo(event) }
        listeners += browserProtocol.onResponseReceived { event -> onResponseReceived(event) }
        listeners += browserProtocol.onResponseReceivedExtraInfo { event -> onResponseReceivedExtraInfo(event) }
        listeners += browserProtocol.onLoadingFinished { event -> onLoadingFinished(event) }
        listeners += browserProtocol.onLoadingFailed { event -> onLoadingFailed(event) }
        listenerRegistered = true
    }

    private fun shouldCaptureBodies(): Boolean = synchronized(lock) {
        harRecording && harContentMode != HarContentMode.NONE
    }

    /**
     * Fetch and store the response body of a finished request, honoring the
     * per-body and total size budgets. Failures (body evicted, non-finished,
     * protocol errors) are silent: metadata stays intact.
     */
    private suspend fun fetchResponseBody(requestId: String) {
        try {
            val result = browserProtocol.executeCdpCommand(
                "Network.getResponseBody",
                mapOf("requestId" to requestId),
            )
            val (bodyText, base64) = parseResponseBodyResult(result) ?: return
            val byteLength = if (base64) {
                runCatching { Base64.getDecoder().decode(bodyText).size }.getOrDefault(0)
            } else {
                bodyText.toByteArray(Charsets.UTF_8).size
            }
            synchronized(lock) {
                val index = lastIndexById(requestId) ?: return
                val current = requests[index]
                val recording = harRecording
                // Always remember the body size so HAR metadata stays accurate,
                // even when the body itself cannot be embedded.
                if (!recording && byteLength > MAX_DETAIL_BODY_BYTES) {
                    requests[index] = current.copy(responseBodyBytes = byteLength.toLong())
                    return
                }
                val budgetOk = !recording || harEmbeddedBodyBytes + byteLength <= HarBuilder.MAX_TOTAL_BODY_BYTES
                val perBodyOk = byteLength <= HarBuilder.MAX_BODY_BYTES
                if (recording && !(budgetOk && perBodyOk)) {
                    requests[index] = current.copy(responseBodyBytes = byteLength.toLong())
                    return
                }
                if (recording) {
                    harEmbeddedBodyBytes += byteLength
                }
                requests[index] = current.copy(
                    responseBody = bodyText,
                    responseBodyBase64 = base64,
                    responseBodyBytes = byteLength.toLong(),
                )
            }
        } catch (e: Exception) {
            // Response bodies are best-effort: Chrome evicts them on navigation,
            // and requests may be filtered by the browser's own interception.
            logger.debug("Failed to fetch response body for {}: {}", requestId, e.message)
        }
    }

    /**
     * Extract `(body, base64Encoded)` from a `Network.getResponseBody` result,
     * tolerating both a raw map and a JSON string (depending on how the RPC
     * layer surfaced the result). Returns null when the body is unavailable.
     */
    private fun parseResponseBodyResult(result: Any?): Pair<String, Boolean>? {
        return when (result) {
            is Map<*, *> -> {
                val body = result["body"]?.toString() ?: return null
                val base64 = result["base64Encoded"]?.toString()?.toBooleanStrictOrNull() ?: false
                body to base64
            }
            is String -> {
                val node = runCatching { pulsarObjectMapper().readTree(result) }.getOrNull() ?: return null
                val body = node.get("body")?.asText() ?: return null
                body to (node.get("base64Encoded")?.asBoolean() ?: false)
            }
            else -> null
        }
    }

    private fun evictIfNeeded() {
        while (requests.size > MAX_TRACKED_REQUESTS) {
            requests.removeAt(0)
        }
    }

    /** Index of the most recent entry with the given request id, or null. */
    private fun lastIndexById(requestId: String): Int? {
        for (i in requests.indices.reversed()) {
            if (requests[i].requestId == requestId) return i
        }
        return null
    }

    /** Most recent entry with the given request id, or null. */
    private fun lastById(requestId: String): TrackedNetworkRequest? {
        val index = lastIndexById(requestId) ?: return null
        return requests[index]
    }

    /** Status filter: exact code, wildcard class, or inclusive range (comma-separated specs OR-ed). */
    private class StatusFilter(private val predicate: (Int?) -> Boolean) {
        fun matches(status: Int?): Boolean = predicate(status)

        companion object {
            fun parse(spec: String?): StatusFilter {
                if (spec.isNullOrBlank()) return StatusFilter { true }
                val parts = spec.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.isEmpty()) return StatusFilter { true }
                val matchers = parts.map { parseSingle(it) }
                return StatusFilter { status -> matchers.any { it.matches(status) } }
            }

            private fun parseSingle(trimmed: String): StatusFilter {
                trimmed.toIntOrNull()?.let { code ->
                    return StatusFilter { status -> status == code }
                }
                val range = Regex("""^(\d{3})\s*-\s*(\d{3})$""").matchEntire(trimmed)
                if (range != null) {
                    val from = range.groupValues[1].toInt()
                    val to = range.groupValues[2].toInt()
                    return StatusFilter { status -> status != null && status in from..to }
                }
                val wildcard = Regex("""^([1-5])xx$""", RegexOption.IGNORE_CASE).matchEntire(trimmed)
                if (wildcard != null) {
                    val hundred = wildcard.groupValues[1].toInt() * 100
                    return StatusFilter { status -> status != null && status in hundred..(hundred + 99) }
                }
                throw IllegalArgumentException(
                    "Invalid status filter '$trimmed'. Expected e.g. '200', '2xx', or '400-499'"
                )
            }
        }
    }
}
