package ai.platon.pulsar.protocol.browser.attach.single

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.chrome.PulsarBrowser
import ai.platon.pulsar.protocol.browser.attach.CdpBrowserConnector
import org.slf4j.LoggerFactory
import java.net.URI

/**
 * Attaches a **Chromium-based provider endpoint that publishes only a browser-level WebSocket**
 * by driving page commands over that same socket.
 *
 * The reported endpoint shape (issue #662): one provider-issued socket under a provider-specific
 * route, e.g. `wss://provider/browser-run?token=…`, with no DevTools HTTP endpoints and no
 * `/devtools/page/<targetId>` routes. `attach --cdp-format browser` reaches this connector; it
 * returns a [PulsarBrowser] whose [SingleSocketChromeService] keeps discovery, attach and page
 * commands on the issued socket through `Target.attachToTarget(flatten = true)` sessions.
 *
 * Claim rules:
 * - [supports] only takes `ws(s)` endpoints whose path is neither the root socket (lightpanda's
 *   shape, claimed by its own connector) nor one of Chrome's canonical routes
 *   (`/devtools/browser…`, `/devtools/page…`), so Chrome's standard attach path is untouched;
 * - [verify] probes the socket with `Browser.getVersion` and only claims a Chromium product —
 *   a non-Chromium engine that happens to sit on an opaque route is never taken over by mistake.
 *
 * @param probe endpoint identity probe; injectable so the classification is unit-testable
 */
class SingleSocketCdpConnector(
    private val probe: (String) -> Boolean = ::claimsChromiumBrowserSocket,
) : CdpBrowserConnector {

    private companion object {
        val logger = LoggerFactory.getLogger(SingleSocketCdpConnector::class.java)

        /** Positive verdict lifetime; long enough to cover one attach, short enough to re-probe. */
        const val VERDICT_TTL_MS = 30_000L
    }

    private val verifiedUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    override val id: String = "single-socket"

    override fun supports(browserWebSocketUrl: String): Boolean {
        val uri = runCatching { URI(browserWebSocketUrl.trim()) }.getOrNull() ?: return false
        if (uri.scheme != "ws" && uri.scheme != "wss") return false
        if (uri.host.isNullOrBlank()) return false
        return isProviderRoute(uri.path.orEmpty())
    }

    override fun verify(browserWebSocketUrl: String): Boolean {
        val key = browserWebSocketUrl.trim()
        val now = System.currentTimeMillis()
        verifiedUntil.entries.removeIf { it.value < now }
        if ((verifiedUntil[key] ?: 0L) > now) {
            return true
        }
        val verified = probe(key)
        if (verified) {
            // The registry may ask twice for the same endpoint in one attach (auto-format
            // classification then the attach itself). A short-lived positive verdict avoids a
            // second socket probe — and, for a single-use provider ticket, a second connection.
            verifiedUntil[key] = now + VERDICT_TTL_MS
        }
        return verified
    }

    override fun connect(
        browserWebSocketUrl: String,
        browserId: BrowserId?,
        settings: BrowserSettings,
    ): PulsarBrowser {
        val uri = URI(browserWebSocketUrl.trim())
        val host = uri.host
        val port = when {
            uri.port > 0 -> uri.port
            uri.scheme == "wss" -> 443
            else -> 80
        }
        val service = SingleSocketChromeService(host, port, browserWebSocketUrl.trim())
        logger.info(
            "Attaching {} over its browser-level CDP WebSocket (single socket, flattened sessions)",
            browserWebSocketUrl.trim()
        )
        return PulsarBrowser(
            id = browserId ?: BrowserId.external("single-socket-attach"),
            chrome = service,
            settings = settings,
            launcher = null,
        )
    }

    /**
     * A provider route is any non-root path that is not one of Chrome's canonical DevTools
     * routes. Those two keep their existing transports: per-page sockets for
     * `/devtools/browser/<uuid>` and HTTP discovery for `/devtools/page/<id>`. The match is on
     * the full canonical route, so a provider route that merely starts with the same words
     * (`/devtools/browser-run`) is still claimable.
     */
    private fun isProviderRoute(path: String): Boolean {
        if (path.isEmpty() || path == "/") return false
        return !isChromeCanonicalRoute(path)
    }

    private fun isChromeCanonicalRoute(path: String): Boolean =
        path == "/devtools/browser" || path.startsWith("/devtools/browser/") ||
            path == "/devtools/page" || path.startsWith("/devtools/page/")
}

/**
 * Probe whether [socketUrl] drives a Chromium browser, over the socket itself.
 *
 * A hosted provider's browser-level socket answers `Browser.getVersion`; a non-Chromium engine
 * on an opaque route either fails the probe or reports a different product, so it is not
 * claimed. Any failure returns `false` — the registry then falls back to the standard path and
 * its existing error, rather than binding a session that cannot be driven.
 */
internal fun claimsChromiumBrowserSocket(socketUrl: String, timeoutMillis: Long = 3_000): Boolean {
    val uri = runCatching { URI(socketUrl.trim()) }.getOrNull() ?: return false
    if (uri.scheme != "ws" && uri.scheme != "wss") return false
    if (uri.host.isNullOrBlank()) return false

    val transport = JdkWebSocketTransportFactory.create(uri)
    val mux = SingleSocketCdpMux(transport, ownsTransport = true, name = "probe")
    var rpc: SingleSocketCdpChannelRpc? = null
    return try {
        transport.connect(uri)
        rpc = SingleSocketCdpChannelRpc(mux.browserChannel(control = true), socketUrl, timeoutMillis)
        val product = rpc.command("Browser.getVersion", timeoutMillis = timeoutMillis)
            .path("product").asText("")
        isChromiumProduct(product)
    } catch (e: Exception) {
        loggerForProbe.debug("CDP endpoint {} did not answer as a Chromium browser: {}", socketUrl, e.message)
        false
    } finally {
        rpc?.runCatching { close() }
        runCatching { mux.close() }
    }
}

/**
 * Whether a CDP `Browser.getVersion` product names a Chromium browser.
 *
 * Deliberately broad: a hosted provider may report `Chrome/…`, `HeadlessChrome/…`,
 * `Chromium/…` or `Edg/…`, and a provider-side wrapper prefix must not make a drinkable socket
 * fall back to the page-socket transport the provider does not serve.
 */
internal fun isChromiumProduct(product: String): Boolean {
    val normalized = product.lowercase()
    return normalized.contains("chrome") || normalized.contains("chromium") ||
        normalized.startsWith("edg/")
}

private val loggerForProbe = LoggerFactory.getLogger("ai.platon.pulsar.protocol.browser.attach.single.SingleSocketCdpConnector")