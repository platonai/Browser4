package ai.platon.pulsar.browser.compat.patch.blood

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.chrome.PulsarBrowser
import ai.platon.pulsar.protocol.browser.attach.CdpBrowserConnector
import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Claims Blood's browser-level CDP WebSocket for `attach --cdp ws://…` and wraps the
 * resulting [PulsarBrowser] in [BloodChromeService].
 *
 * Blood advertises `ws://host:port/devtools/browser/<uuid>` and serves per-page WebSockets,
 * so the standard browser-level WebSocket transport works once its DevTools sessions are
 * wrapped to answer `Security.enable` locally. Only unauthenticated `ws://` browser-level
 * routes are claimed; `wss://`, URLs with credentials, URLs with a `token` query parameter,
 * root sockets, page sockets and HTTP endpoints are rejected.
 *
 * Claiming requires both:
 * 1. [supports] shape check: a `ws://` browser-level `/devtools/browser/...` route;
 * 2. [verify] identity check: the endpoint's `/json/version` reports `blood-browser` and a
 *    supported browser WebSocket.
 *
 * Identity is read over HTTP because Blood's `/json/version` masquerades `Browser` as
 * Chrome/151 and only its `User-Agent` carries the `blood-browser/<version>` marker. Chrome
 * and other Chromium endpoints therefore never match and keep the default transport.
 */
class BloodCdpConnector(
    /** Endpoint identity probe; injectable so classification is testable without Blood. */
    private val probe: (String) -> Boolean = ::claimsBloodEndpoint,
) : CdpBrowserConnector {
    override val id: String = "blood"

    override fun supports(browserWebSocketUrl: String): Boolean = isSupportedBloodSocket(browserWebSocketUrl)

    override fun verify(browserWebSocketUrl: String): Boolean = probe(browserWebSocketUrl)

    override fun connect(
        browserWebSocketUrl: String,
        browserId: BrowserId?,
        settings: BrowserSettings,
    ): PulsarBrowser {
        val discovery = PulsarBrowser(browserWebSocketUrl = browserWebSocketUrl.trim(), settings = settings)
        return try {
            val chrome = BloodChromeService(discovery.chrome)
            PulsarBrowser(
                id = browserId ?: BrowserId.external("blood-attach"),
                chrome = chrome,
                settings = settings,
                launcher = null,
            )
        } catch (e: Exception) {
            runCatching { discovery.close() }
            throw e
        }
    }
}

/** Only an unauthenticated `ws://` browser-level `/devtools/browser/...` route is supported. */
internal fun isSupportedBloodSocket(url: String): Boolean {
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
    if (!uri.scheme.equals("ws", ignoreCase = true)) return false
    if (uri.rawUserInfo != null) return false
    if (hasTokenQuery(uri)) return false
    if (uri.host.isNullOrBlank()) return false
    val path = uri.path ?: return false
    return path == "/devtools/browser" || path.startsWith("/devtools/browser/")
}

private fun hasTokenQuery(uri: URI): Boolean =
    (uri.rawQuery ?: return false).split('&').any { part ->
        part.substringBefore('=').lowercase().contains("token")
    }

/** Blood `/json/version` response fields needed by the plugin. */
internal data class BloodVersion(val webSocketDebuggerUrl: String?)

private val JSON = ObjectMapper()

/**
 * Read `/json/version` from [host]:[port] and require the `blood-browser` User-Agent marker.
 * Returns null for any HTTP/network/parse failure or a non-Blood endpoint.
 */
internal fun probeBloodVersion(host: String, port: Int, timeoutMillis: Long = 2_000): BloodVersion? {
    val authorityHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
    val timeout = Duration.ofMillis(timeoutMillis)
    return try {
        val request = HttpRequest.newBuilder(URI("http://$authorityHost:$port/json/version"))
            .timeout(timeout)
            .GET()
            .build()
        val response = HttpClient.newBuilder()
            .connectTimeout(timeout)
            .build()
            .send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) return null
        val body = response.body()
        if (!body.contains("blood-browser", ignoreCase = true)) return null
        val node = JSON.readTree(body)
        BloodVersion(node.get("webSocketDebuggerUrl")?.takeIf { it.isTextual }?.asText())
    } catch (_: Exception) {
        null
    }
}

/**
 * Resolve the browser-level WebSocket URL advertised by a Blood server at [host]:[port].
 * Returns null unless the endpoint reports Blood and advertises a supported `ws://` URL.
 */
internal fun resolveBloodBrowserWebSocketUrl(
    host: String,
    port: Int,
    timeoutMillis: Long = 2_000,
): String? {
    val version = probeBloodVersion(host, port, timeoutMillis) ?: return null
    val url = version.webSocketDebuggerUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return url.takeIf { isSupportedBloodSocket(it) }
}

/**
 * Whether [socketUrl]'s same-origin `/json/version` reports Blood. Reads the HTTP endpoint
 * only; the WebSocket `Browser.getVersion` product string is a Chrome disguise.
 */
internal fun claimsBloodEndpoint(socketUrl: String, timeoutMillis: Long = 2_000): Boolean {
    if (!isSupportedBloodSocket(socketUrl)) return false
    val uri = runCatching { URI(socketUrl.trim()) }.getOrNull() ?: return false
    val host = uri.host?.takeIf { it.isNotBlank() } ?: return false
    val port = if (uri.port > 0) uri.port else 80
    return resolveBloodBrowserWebSocketUrl(host, port, timeoutMillis) != null
}
