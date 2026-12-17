package ai.platon.pulsar.chrome.network

import ai.platon.cdt.kt.protocol.events.network.LoadingFailed
import ai.platon.cdt.kt.protocol.events.network.LoadingFinished
import ai.platon.cdt.kt.protocol.events.network.RequestWillBeSent
import ai.platon.cdt.kt.protocol.events.network.RequestWillBeSentExtraInfo
import ai.platon.cdt.kt.protocol.events.network.ResponseReceived
import ai.platon.cdt.kt.protocol.events.network.ResponseReceivedExtraInfo
import ai.platon.cdt.kt.protocol.support.types.EventListener
import ai.platon.cdt.kt.protocol.types.network.IPAddressSpace
import ai.platon.cdt.kt.protocol.types.network.Initiator
import ai.platon.cdt.kt.protocol.types.network.InitiatorType
import ai.platon.cdt.kt.protocol.types.network.Request
import ai.platon.cdt.kt.protocol.types.network.RequestReferrerPolicy
import ai.platon.cdt.kt.protocol.types.network.ResourcePriority
import ai.platon.cdt.kt.protocol.types.network.ResourceType
import ai.platon.cdt.kt.protocol.types.network.Response
import ai.platon.cdt.kt.protocol.types.security.SecurityState
import ai.platon.pulsar.api.BrowserProtocol
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.kotlin.wheneverBlocking

@DisplayName("NetworkObserver")
class NetworkObserverTest {

    private fun newObserver(): Pair<NetworkObserver, BrowserProtocol> {
        val protocol = mock<BrowserProtocol>()
        stubListenerRegistration(protocol)
        val observer = NetworkObserver(protocol)
        return observer to protocol
    }

    /** The typed on* listener methods return an EventListener on a mock. */
    private fun stubListenerRegistration(protocol: BrowserProtocol) {
        val listener = mock<EventListener>()
        whenever(protocol.onRequestWillBeSent(any())).thenReturn(listener)
        whenever(protocol.onRequestWillBeSentExtraInfo(any())).thenReturn(listener)
        whenever(protocol.onResponseReceived(any())).thenReturn(listener)
        whenever(protocol.onResponseReceivedExtraInfo(any())).thenReturn(listener)
        whenever(protocol.onLoadingFinished(any())).thenReturn(listener)
        whenever(protocol.onLoadingFailed(any())).thenReturn(listener)
    }

    /** Stub Network.getResponseBody to return the given body. */
    private fun stubResponseBody(protocol: BrowserProtocol, body: String, base64: Boolean = false) {
        wheneverBlocking {
            protocol.executeCdpCommand(eq("Network.getResponseBody"), any())
        }.thenReturn(mapOf("body" to body, "base64Encoded" to base64))
    }

    private fun requestWillBeSent(
        requestId: String,
        url: String = "https://example.com/api/users?page=1",
        method: String = "GET",
        type: ResourceType = ResourceType.XHR,
        timestamp: Double = 10.0,
        wallTime: Double = 1_700_000_000.0,
        postData: String? = null,
        headers: Map<String, Any?> = mapOf("Accept" to "application/json"),
        frameId: String = "frame-1",
        loaderId: String = "loader-1",
    ) = RequestWillBeSent(
        requestId = requestId,
        loaderId = loaderId,
        documentURL = "https://example.com/",
        request = Request(
            url = url,
            urlFragment = null,
            method = method,
            headers = headers,
            postData = postData,
            hasPostData = if (postData != null) true else null,
            postDataEntries = null,
            mixedContentType = null,
            initialPriority = ResourcePriority.MEDIUM,
            referrerPolicy = RequestReferrerPolicy.NO_REFERRER_WHEN_DOWNGRADE,
            trustTokenParams = null,
        ),
        timestamp = timestamp,
        wallTime = wallTime,
        initiator = Initiator(InitiatorType.OTHER, null, null, null, null, null),
        redirectResponse = null,
        type = type,
        frameId = frameId,
        hasUserGesture = null,
    )

    private fun responseReceived(
        requestId: String,
        timestamp: Double = 10.2,
        status: Int = 200,
        mimeType: String = "application/json",
        type: ResourceType = ResourceType.XHR,
        frameId: String = "frame-1",
        url: String = "https://example.com/api/users?page=1",
        statusText: String = "OK",
        loaderId: String = "loader-1",
    ) = ResponseReceived(
        requestId = requestId,
        loaderId = loaderId,
        timestamp = timestamp,
        type = type,
        response = Response(
            url = url,
            status = status,
            statusText = statusText,
            headers = mapOf("Content-Type" to mimeType),
            headersText = null,
            mimeType = mimeType,
            requestHeaders = null,
            requestHeadersText = null,
            connectionReused = false,
            connectionId = 1.0,
            remoteIPAddress = "93.184.216.34",
            remotePort = 443,
            fromDiskCache = null,
            fromServiceWorker = null,
            fromPrefetchCache = null,
            encodedDataLength = 512.0,
            timing = null,
            serviceWorkerResponseSource = null,
            responseTime = null,
            cacheStorageCacheName = null,
            protocol = "http/1.1",
            securityState = SecurityState.UNKNOWN,
            securityDetails = null,
        ),
        frameId = frameId,
    )

    private fun loadingFinished(requestId: String, timestamp: Double = 10.5) =
        LoadingFinished(requestId = requestId, timestamp = timestamp, encodedDataLength = 512.0, shouldReportCorbBlocking = null)

    private fun loadingFailed(
        requestId: String,
        errorText: String = "net::ERR_NAME_NOT_RESOLVED",
        canceled: Boolean = false,
        timestamp: Double = 10.4,
    ) = LoadingFailed(
        requestId = requestId,
        timestamp = timestamp,
        type = ResourceType.DOCUMENT,
        errorText = errorText,
        canceled = canceled,
        blockedReason = null,
        corsErrorStatus = null,
    )

    @Test
    @DisplayName("ensureEnabled is idempotent and enables the Network domain once")
    fun ensureEnabledIsIdempotent() {
        val (observer, protocol) = newObserver()
        runBlocking {
            observer.ensureEnabled()
            observer.ensureEnabled()
        }
        runBlocking { verify(protocol).networkEnable() }
    }

    @Test
    @DisplayName("event listeners are registered before the Network domain is enabled")
    fun ensureEnabledRegistersListenersBeforeEnabling() {
        val protocol = mock<BrowserProtocol>()
        stubListenerRegistration(protocol)
        val observer = NetworkObserver(protocol)
        runBlocking { observer.ensureEnabled() }

        runBlocking {
            val inOrder = inOrder(protocol)
            inOrder.verify(protocol).onRequestWillBeSent(any())
            inOrder.verify(protocol).onRequestWillBeSentExtraInfo(any())
            inOrder.verify(protocol).onResponseReceived(any())
            inOrder.verify(protocol).onResponseReceivedExtraInfo(any())
            inOrder.verify(protocol).onLoadingFinished(any())
            inOrder.verify(protocol).onLoadingFailed(any())
            inOrder.verify(protocol).networkEnable()
        }
    }

    @Test
    @DisplayName("concurrent ensureEnabled calls enable the domain exactly once")
    fun concurrentEnsureEnabledEnablesOnce() {
        val (observer, protocol) = newObserver()
        runBlocking {
            val jobs = (1..8).map { launch { observer.ensureEnabled() } }
            jobs.joinAll()
            verify(protocol).networkEnable()
        }
    }

    @Test
    @DisplayName("ensureEnabled with buffers enables via Network.enable with the requested sizes")
    fun ensureEnabledAppliesRequestedBuffers() {
        val protocol = mock<BrowserProtocol>()
        stubListenerRegistration(protocol)
        val observer = NetworkObserver(protocol)
        runBlocking {
            observer.ensureEnabled(maxTotalBufferSize = 100_000_000L, maxResourceBufferSize = 10_000_000L)
        }
        runBlocking {
            verify(protocol, never()).networkEnable()
            verify(protocol).executeCdpCommand(
                eq("Network.enable"),
                eq(mapOf("maxTotalBufferSize" to 100_000_000L, "maxResourceBufferSize" to 10_000_000L)),
            )
        }
    }

    @Test
    @DisplayName("harStart re-applies large buffers when the domain was enabled without them")
    fun harStartReappliesBuffersWhenAlreadyEnabled() {
        val protocol = mock<BrowserProtocol>()
        stubListenerRegistration(protocol)
        val observer = NetworkObserver(protocol)
        runBlocking { observer.ensureEnabled() }
        runBlocking { observer.harStart(HarContentMode.TEXT) }
        runBlocking { observer.harStart(HarContentMode.TEXT) }

        runBlocking {
            verify(protocol).networkEnable()
            verify(protocol, times(1)).executeCdpCommand(
                eq("Network.enable"),
                eq(mapOf("maxTotalBufferSize" to 100_000_000L, "maxResourceBufferSize" to 10_000_000L)),
            )
        }
    }

    @Test
    @DisplayName("tracks a request through its lifecycle events")
    fun tracksRequestLifecycle() {
        val (observer, _) = newObserver()
        observer.onRequestWillBeSent(requestWillBeSent("1"))
        observer.onRequestWillBeSentExtraInfo(
            RequestWillBeSentExtraInfo(
                requestId = "1",
                associatedCookies = emptyList(),
                headers = mapOf("Accept" to "application/json", "X-Custom" to "yes"),
                clientSecurityState = null,
            )
        )
        observer.onResponseReceived(responseReceived("1"))
        observer.onResponseReceivedExtraInfo(
            ResponseReceivedExtraInfo(
                requestId = "1",
                blockedCookies = emptyList(),
                headers = mapOf("Content-Type" to "application/json", "X-Resp" to "v1"),
                resourceIPAddressSpace = IPAddressSpace.PUBLIC,
                headersText = null,
            )
        )
        runBlocking { observer.onLoadingFinished(loadingFinished("1")) }

        val requests = observer.networkRequests()
        assertEquals(1, requests.size)
        val tracked = requests.first()
        assertEquals("1", tracked.requestId)
        assertEquals("https://example.com/api/users?page=1", tracked.url)
        assertEquals("GET", tracked.method)
        assertEquals("XHR", tracked.resourceType)
        assertEquals("yes", tracked.requestHeaders["X-Custom"])
        assertEquals("v1", tracked.responseHeaders["X-Resp"])
        assertEquals(200, tracked.status)
        assertEquals("application/json", tracked.mimeType)
        assertEquals("93.184.216.34", tracked.remoteIPAddress)
        assertTrue(tracked.finished)
        assertEquals(1_700_000_000_000L, tracked.timestamp)
    }

    @Test
    @DisplayName("loadingFailed marks the request with the error text")
    fun loadingFailedMarksError() {
        val (observer, _) = newObserver()
        observer.onRequestWillBeSent(requestWillBeSent("1"))
        observer.onLoadingFailed(
            LoadingFailed(
                requestId = "1",
                timestamp = 10.3,
                type = ResourceType.XHR,
                errorText = "net::ERR_CONNECTION_RESET",
                canceled = true,
                blockedReason = null,
                corsErrorStatus = null,
            )
        )
        val tracked = observer.networkRequests().first()
        assertTrue(tracked.finished)
        assertEquals("net::ERR_CONNECTION_RESET", tracked.errorText)
        assertEquals(true, tracked.canceled)
    }

    @Test
    @DisplayName("filters by URL substring, resource type, method, and status")
    fun filtersRequests() {
        val (observer, _) = newObserver()
        observer.onRequestWillBeSent(requestWillBeSent("1", url = "https://example.com/api/users", method = "GET", type = ResourceType.XHR))
        observer.onResponseReceived(responseReceived("1", status = 200))
        observer.onRequestWillBeSent(requestWillBeSent("2", url = "https://example.com/api/login", method = "POST", type = ResourceType.FETCH))
        observer.onResponseReceived(responseReceived("2", status = 400))
        observer.onRequestWillBeSent(requestWillBeSent("3", url = "https://cdn.example.com/app.js", method = "GET", type = ResourceType.SCRIPT))
        observer.onResponseReceived(responseReceived("3", status = 404, mimeType = "application/javascript"))
        runBlocking {
            observer.onLoadingFinished(loadingFinished("1"))
            observer.onLoadingFinished(loadingFinished("2"))
            observer.onLoadingFinished(loadingFinished("3"))
        }

        assertEquals(3, observer.networkRequests().size)
        assertEquals(listOf("1", "2"), observer.networkRequests(filter = "api").map { it.requestId })
        assertEquals(listOf("1", "2"), observer.networkRequests(type = "xhr,fetch").map { it.requestId })
        assertEquals(listOf("2"), observer.networkRequests(method = "post").map { it.requestId })
        assertEquals(listOf("1"), observer.networkRequests(status = "200").map { it.requestId })
        assertEquals(listOf("2", "3"), observer.networkRequests(status = "4xx").map { it.requestId })
        assertEquals(listOf("1", "2", "3"), observer.networkRequests(status = "2xx,4xx").map { it.requestId })
        assertEquals(listOf("1", "2", "3"), observer.networkRequests(status = "200-499").map { it.requestId })
        assertEquals(listOf("3"), observer.networkRequests(type = "script", status = "4xx").map { it.requestId })
        assertEquals(emptyList<String>(), observer.networkRequests(filter = "nomatch").map { it.requestId })
    }

    @Test
    @DisplayName("clear drops all tracked requests")
    fun clearDropsRequests() {
        val (observer, _) = newObserver()
        observer.onRequestWillBeSent(requestWillBeSent("1"))
        observer.onRequestWillBeSent(requestWillBeSent("2"))
        assertEquals(2, observer.networkRequests().size)
        assertTrue(observer.networkRequests(clear = true).isEmpty())
        assertEquals(0, observer.networkRequests().size)
    }

    @Test
    @DisplayName("redirect hops are kept as separate entries; updates apply to the latest hop")
    fun redirectHopsKeptAsSeparateEntries() {
        val (observer, _) = newObserver()
        observer.onRequestWillBeSent(requestWillBeSent("1", url = "https://example.com/old"))
        observer.onRequestWillBeSent(requestWillBeSent("1", url = "https://example.com/new"))
        observer.onResponseReceived(responseReceived("1"))
        runBlocking { observer.onLoadingFinished(loadingFinished("1")) }

        val requests = observer.networkRequests()
        assertEquals(2, requests.size)
        assertEquals(
            listOf("https://example.com/old", "https://example.com/new"),
            requests.map { it.url },
        )
        // The first hop never got response metadata...
        assertNull(requests[0].status)
        assertFalse(requests[0].finished)
        // ...the latest hop carries it.
        assertEquals(200, requests[1].status)
        assertTrue(requests[1].finished)
        // Detail resolves to the latest hop (the current one).
        val detail = runBlocking { observer.networkRequestDetail("1") }
        val latest = detail["request"] as TrackedNetworkRequest
        assertEquals("https://example.com/new", latest.url)
        assertEquals(200, latest.status)
    }

    @Test
    @DisplayName("detail returns the tracked request and fetched body")
    fun detailReturnsRequestAndBody() {
        val protocol = mock<BrowserProtocol>()
        stubListenerRegistration(protocol)
        wheneverBlocking { protocol.networkEnable() }.thenReturn(Unit)
        stubResponseBody(protocol, """{"ok":true}""")
        val observer = NetworkObserver(protocol)

        observer.onRequestWillBeSent(requestWillBeSent("1"))
        observer.onResponseReceived(responseReceived("1"))
        runBlocking { observer.onLoadingFinished(loadingFinished("1")) }

        val detail = runBlocking { observer.networkRequestDetail("1") }
        assertEquals("""{"ok":true}""", detail["responseBody"])
        val request = detail["request"] as TrackedNetworkRequest
        assertEquals("1", request.requestId)
    }

    @Test
    @DisplayName("detail throws for unknown request ids")
    fun detailThrowsForUnknownRequest() {
        val (observer, _) = newObserver()
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { observer.networkRequestDetail("nope") }
        }
    }

    @Test
    @DisplayName("har start/stop records and returns a HAR document")
    fun harStartStopReturnsHar() {
        val protocol = mock<BrowserProtocol>()
        stubListenerRegistration(protocol)
        wheneverBlocking { protocol.networkEnable() }.thenReturn(Unit)
        stubResponseBody(protocol, """{"ok":true}""")
        val recording = NetworkObserver(protocol)

        recording.onRequestWillBeSent(requestWillBeSent("1"))
        recording.onResponseReceived(responseReceived("1"))
        runBlocking { recording.onLoadingFinished(loadingFinished("1")) }

        val start = runBlocking { recording.harStart(HarContentMode.TEXT) }
        assertEquals(true, start["recording"])
        assertEquals("text", start["contentMode"])
        assertTrue(recording.isHarRecording)

        // A request finishing while recording gets its body captured.
        recording.onRequestWillBeSent(requestWillBeSent("2", url = "https://example.com/api/login", method = "POST"))
        recording.onResponseReceived(responseReceived("2"))
        runBlocking { recording.onLoadingFinished(loadingFinished("2", timestamp = 11.0)) }

        val stop = runBlocking { recording.harStop() }
        assertEquals(false, stop["recording"])
        assertFalse(recording.isHarRecording)
        assertEquals(2, stop["entries"])
        val har = stop["har"] as Map<String, Any?>
        val entries = (har["log"] as Map<String, Any?>)["entries"] as List<Map<String, Any?>>
        assertEquals(2, entries.size)
        // Entry 2's body was captured (text mode, json mime).
        val body = ((entries.last()["response"] as Map<String, Any?>)["content"] as Map<String, Any?>).get("text")
        assertEquals("""{"ok":true}""", body)
        // Entry 1 finished before recording started — no body expected.
        assertNull(((entries.first()["response"] as Map<String, Any?>)["content"] as Map<String, Any?>).get("text"))
    }

    @Test
    @DisplayName("invalid status filters fail loudly")
    fun invalidStatusFilterFails() {
        val (observer, _) = newObserver()
        assertThrows(IllegalArgumentException::class.java) {
            observer.networkRequests(status = "banana")
        }
    }

    @Test
    @DisplayName("main document response tracks the final document response of a navigation")
    fun mainDocumentResponseTracksDocumentResponse() {
        val (observer, _) = newObserver()
        observer.markNavigationStart("https://example.com/doc", "frame-1")
        observer.onRequestWillBeSent(
            requestWillBeSent("doc-1", url = "https://example.com/doc", type = ResourceType.DOCUMENT, frameId = "frame-1")
        )
        observer.onResponseReceived(
            responseReceived(
                "doc-1", status = 404, mimeType = "text/html", type = ResourceType.DOCUMENT,
                frameId = "frame-1", url = "https://example.com/doc", statusText = "Not Found"
            )
        )
        runBlocking { observer.onLoadingFinished(loadingFinished("doc-1")) }

        val response = observer.mainDocumentResponse
        assertEquals(1L, response.generation)
        assertTrue(response.hasNavigation)
        assertTrue(response.hasResponse)
        assertEquals(404, response.status)
        assertEquals("Not Found", response.statusText)
        assertEquals("https://example.com/doc", response.url)
        assertEquals("doc-1", response.requestId)
        assertTrue(response.completed)
        assertFalse(response.failed)
        assertNull(response.errorText)
    }

    @Test
    @DisplayName("main document tracking ignores subframes and non-document responses")
    fun mainDocumentResponseIgnoresSubframesAndOtherResources() {
        val (observer, _) = newObserver()
        observer.markNavigationStart("https://example.com/doc", "frame-1")
        observer.onRequestWillBeSent(
            requestWillBeSent("doc-1", url = "https://example.com/doc", type = ResourceType.DOCUMENT, frameId = "frame-1")
        )
        // Subframe DOCUMENT request/response must not replace the main document.
        observer.onRequestWillBeSent(
            requestWillBeSent(
                "iframe-1", url = "https://ads.example.com/frame",
                type = ResourceType.DOCUMENT, frameId = "frame-2"
            )
        )
        observer.onResponseReceived(
            responseReceived(
                "iframe-1", status = 500, type = ResourceType.DOCUMENT,
                frameId = "frame-2", url = "https://ads.example.com/frame"
            )
        )
        // A non-document resource in the main frame must be ignored too.
        observer.onResponseReceived(responseReceived("xhr-1", status = 503, type = ResourceType.XHR, frameId = "frame-1"))
        assertTrue(observer.mainDocumentResponse.isUnknown)

        observer.onResponseReceived(
            responseReceived(
                "doc-1", status = 200, type = ResourceType.DOCUMENT,
                frameId = "frame-1", url = "https://example.com/doc"
            )
        )
        assertEquals(200, observer.mainDocumentResponse.status)
    }

    @Test
    @DisplayName("main document tracking follows a redirect chain to the final response")
    fun mainDocumentResponseFollowsRedirects() {
        val (observer, _) = newObserver()
        observer.markNavigationStart("https://example.com/old", "frame-1")
        observer.onRequestWillBeSent(
            requestWillBeSent("doc-1", url = "https://example.com/old", type = ResourceType.DOCUMENT, frameId = "frame-1")
        )
        observer.onResponseReceived(
            responseReceived(
                "doc-1", status = 301, type = ResourceType.DOCUMENT, frameId = "frame-1",
                url = "https://example.com/old", statusText = "Moved Permanently"
            )
        )
        // Redirect hop: same request id, new url.
        observer.onRequestWillBeSent(
            requestWillBeSent("doc-1", url = "https://example.com/new", type = ResourceType.DOCUMENT, frameId = "frame-1")
        )
        observer.onResponseReceived(
            responseReceived(
                "doc-1", status = 200, type = ResourceType.DOCUMENT,
                frameId = "frame-1", url = "https://example.com/new"
            )
        )
        runBlocking { observer.onLoadingFinished(loadingFinished("doc-1")) }

        val response = observer.mainDocumentResponse
        assertEquals(200, response.status)
        assertEquals("https://example.com/new", response.url)
        assertEquals("doc-1", response.requestId)
        assertTrue(response.completed)
    }

    @Test
    @DisplayName("main document tracking records a loadingFailed error")
    fun mainDocumentResponseRecordsLoadingFailed() {
        val (observer, _) = newObserver()
        observer.markNavigationStart("https://missing.invalid/", "frame-1")
        observer.onRequestWillBeSent(
            requestWillBeSent("doc-1", url = "https://missing.invalid/", type = ResourceType.DOCUMENT, frameId = "frame-1")
        )
        observer.onLoadingFailed(loadingFailed("doc-1", errorText = "net::ERR_NAME_NOT_RESOLVED"))

        val response = observer.mainDocumentResponse
        assertTrue(response.failed)
        assertFalse(response.hasResponse)
        assertEquals("net::ERR_NAME_NOT_RESOLVED", response.errorText)
        assertTrue(response.completed)
        assertFalse(response.isUnknown)
    }

    @Test
    @DisplayName("markNavigationStart resets the previous navigation's main document response")
    fun mainDocumentResponseResetsOnNewNavigation() {
        val (observer, _) = newObserver()
        observer.markNavigationStart("https://example.com/a", "frame-1")
        observer.onRequestWillBeSent(
            requestWillBeSent("a", url = "https://example.com/a", type = ResourceType.DOCUMENT, frameId = "frame-1")
        )
        observer.onResponseReceived(
            responseReceived("a", status = 404, type = ResourceType.DOCUMENT, frameId = "frame-1", url = "https://example.com/a")
        )
        runBlocking { observer.onLoadingFinished(loadingFinished("a")) }
        assertEquals(404, observer.mainDocumentResponse.status)

        observer.markNavigationStart("https://example.com/b", "frame-1")
        val reset = observer.mainDocumentResponse
        assertEquals(2L, reset.generation)
        assertEquals("https://example.com/b", reset.requestedUrl)
        assertEquals(-1, reset.status)
        assertEquals("", reset.requestId)
        assertFalse(reset.hasResponse)
        assertTrue(reset.isUnknown)
        assertFalse(reset.completed)
    }

    @Test
    @DisplayName("a new loaderId starts tracking a new main document without an explicit mark")
    fun mainDocumentResponseTracksNewLoaderId() {
        val (observer, _) = newObserver()
        observer.markNavigationStart("https://example.com/a", "frame-1")
        observer.onRequestWillBeSent(
            requestWillBeSent(
                "a", url = "https://example.com/a", type = ResourceType.DOCUMENT,
                frameId = "frame-1", loaderId = "L1"
            )
        )
        observer.onResponseReceived(
            responseReceived(
                "a", status = 200, type = ResourceType.DOCUMENT,
                frameId = "frame-1", url = "https://example.com/a", loaderId = "L1"
            )
        )
        runBlocking { observer.onLoadingFinished(loadingFinished("a")) }

        observer.onRequestWillBeSent(
            requestWillBeSent(
                "b", url = "https://example.com/b", type = ResourceType.DOCUMENT,
                frameId = "frame-1", loaderId = "L2"
            )
        )
        val pending = observer.mainDocumentResponse
        assertEquals("b", pending.requestId)
        assertEquals(-1, pending.status)
        assertFalse(pending.completed)

        observer.onResponseReceived(
            responseReceived(
                "b", status = 500, type = ResourceType.DOCUMENT,
                frameId = "frame-1", url = "https://example.com/b", loaderId = "L2"
            )
        )
        assertEquals(500, observer.mainDocumentResponse.status)
    }

    @Test
    @DisplayName("markNavigationFailed records an explicit navigation failure")
    fun markNavigationFailedRecordsError() {
        val (observer, _) = newObserver()
        assertFalse(observer.mainDocumentResponse.hasNavigation)
        observer.markNavigationFailed("ignored without a marked navigation")
        assertFalse(observer.mainDocumentResponse.hasNavigation)

        observer.markNavigationStart("https://example.com/", "frame-1")
        observer.markNavigationFailed("Page.navigate failed")
        val response = observer.mainDocumentResponse
        assertTrue(response.failed)
        assertEquals("Page.navigate failed", response.errorText)
        assertEquals("Page.navigate failed", response.lastError)
        assertTrue(response.completed)
    }

    @Test
    @DisplayName("isNetworkIdle is true before any Network event is observed")
    fun isNetworkIdleBeforeAnyEvent() {
        val (observer, _) = newObserver()
        assertTrue(observer.isNetworkIdle(0))
        assertTrue(observer.isNetworkIdle())
    }

    @Test
    @DisplayName("isNetworkIdle stays false while a request is in flight and waits for the quiet window")
    fun isNetworkIdleTracksInFlightAndQuietWindow() {
        val (observer, _) = newObserver()
        observer.onRequestWillBeSent(requestWillBeSent("r1"))
        assertFalse(observer.isNetworkIdle(0))

        observer.onResponseReceived(responseReceived("r1"))
        assertFalse(observer.isNetworkIdle(0))

        runBlocking { observer.onLoadingFinished(loadingFinished("r1")) }
        // No in-flight request: idle once the quiet window has elapsed (0 ms here)...
        assertTrue(observer.isNetworkIdle(0))
        // ...but not before a long quiet window passes since the last activity.
        assertFalse(observer.isNetworkIdle(60_000))
    }

    @Test
    @DisplayName("isNetworkIdle releases the in-flight request on loadingFailed")
    fun isNetworkIdleReleasesOnLoadingFailed() {
        val (observer, _) = newObserver()
        observer.onRequestWillBeSent(requestWillBeSent("r1"))
        assertFalse(observer.isNetworkIdle(0))

        observer.onLoadingFailed(loadingFailed("r1"))
        assertTrue(observer.isNetworkIdle(0))
    }
}
