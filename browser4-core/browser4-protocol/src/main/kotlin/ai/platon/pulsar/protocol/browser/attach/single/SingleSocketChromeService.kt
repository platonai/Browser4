package ai.platon.pulsar.protocol.browser.attach.single

import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.ChromeVersion
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.ChromeDevToolsService
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.chrome.util.ChromeIOException
import ai.platon.pulsar.chrome.util.ChromeServiceException
import ai.platon.pulsar.protocol.browser.CdpLivenessProbe
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock

/**
 * A [ChromeService] that drives a **browser-level CDP WebSocket** end to end over one socket.
 *
 * The base library's `WebSocketChromeImpl` also attaches over the browser socket, but every tab
 * is then driven through a second `ws://host:port/devtools/page/<targetId>` socket. A hosted
 * provider that publishes only the browser socket (the reported case: `wss://provider/<route>`
 * with no DevTools HTTP endpoints and no page routes) passes attach verification and then times
 * out on the first page command.
 *
 * This service keeps everything on the issued socket:
 * - discovery (`Target.getTargets`), tab management and version come over the control channel;
 * - each tab is attached with `Target.attachToTarget(flatten = true)` and driven through a
 *   session channel that carries the returned `sessionId` ([SingleSocketCdpMux]);
 * - the devtools session is the base implementation over those two channels
 *   ([SingleSocketDevToolsBridge]).
 *
 * [BrowserTab.webSocketDebuggerUrl] is intentionally left empty: there is no per-page socket to
 * point at, and a synthesized one would send callers back to the broken route.
 *
 * @param host endpoint host, used for browser identity bookkeeping
 * @param port endpoint port (a `wss://` URL without a port uses 443)
 * @param browserWebSocketUrl the provider-issued browser-level socket, driven verbatim
 * @param transportFactory opens the socket; tests inject an in-memory transport
 */
internal class SingleSocketChromeService(
    override val host: String,
    override val port: Int,
    val browserWebSocketUrl: String,
    private val transportFactory: SingleSocketTransportFactory = JdkWebSocketTransportFactory,
) : ChromeService, CdpLivenessProbe {

    private companion object {
        const val ABOUT_BLANK = "about:blank"
        const val CONNECT_ATTEMPTS = 3
        const val CONNECT_BACKOFF_MILLIS = 250L
        val json: ObjectMapper = ObjectMapper()
    }

    private val logger = LoggerFactory.getLogger(SingleSocketChromeService::class.java)
    private val closed = AtomicBoolean()
    private val remoteDevTools = ConcurrentHashMap<String, ChromeDevToolsService>()
    private val sessionIdsByTab = ConcurrentHashMap<String, String>()
    private val versionInfo: ChromeVersion by lazy { loadVersion() }

    /**
     * Guards the devtools maps and service lifetime: tab operations share the read side so one
     * tab's slow attach/detach RPC (10 s timeout) never blocks another tab; [close] takes the
     * write side and waits for in-flight operations before tearing the maps down.
     */
    private val stateLock = ReentrantReadWriteLock()

    /** Serializes operations on the same target without serializing different tabs. */
    private val tabLocks = HashMap<String, TabLockEntry>()

    private class TabLockEntry {
        val lock = ReentrantLock()
        var users = 0
    }

    /** Runs [block] under the target's lock and drops the entry once no thread references it. */
    private fun <T> withTabLock(tabId: String, block: () -> T): T {
        val entry = synchronized(tabLocks) {
            tabLocks.getOrPut(tabId) { TabLockEntry() }.also { it.users++ }
        }
        try {
            return entry.lock.withLock(block)
        } finally {
            synchronized(tabLocks) {
                if (--entry.users == 0) {
                    tabLocks.remove(tabId, entry)
                }
            }
        }
    }

    /** One lock for [mux] and [control]: they must always describe the same socket. */
    private val connectionLock = Any()

    @Volatile
    private var mux: SingleSocketCdpMux? = null

    @Volatile
    private var control: SingleSocketCdpChannelRpc? = null

    override val isActive: Boolean get() = !closed.get()

    override val version: ChromeVersion get() = versionInfo

    override fun canConnect(): Boolean {
        if (closed.get()) {
            return false
        }
        return runCatching {
            browserCommand("Browser.getVersion", timeoutMillis = 2_000)
            true
        }.getOrDefault(false)
    }

    /**
     * Bounded, tri-state liveness of the shared socket.
     *
     * The socket state is known here, so a slow engine is not reported as a dead one: a command
     * that times out while the socket is still open is [CdpLivenessProbe.Result.UNRESPONSIVE],
     * and only a socket that is actually gone is [CdpLivenessProbe.Result.CLOSED]. A lost
     * connection is never rebuilt (see [mux]), so the state read after the failure is final.
     */
    override fun probe(timeoutMillis: Long): CdpLivenessProbe.Result {
        if (closed.get()) {
            return CdpLivenessProbe.Result.CLOSED
        }
        val socket = synchronized(connectionLock) { mux }
        if (socket != null && !socket.isOpen) {
            return CdpLivenessProbe.Result.CLOSED
        }
        return runCatching { browserCommand("Browser.getVersion", timeoutMillis = timeoutMillis) }
            .fold(
                onSuccess = { CdpLivenessProbe.Result.ALIVE },
                onFailure = {
                    val current = synchronized(connectionLock) { mux }
                    if (current != null && current.isOpen) {
                        CdpLivenessProbe.Result.UNRESPONSIVE
                    } else {
                        CdpLivenessProbe.Result.CLOSED
                    }
                },
            )
    }

    /**
     * Page targets reported by `Target.getTargets`.
     *
     * Only `page` targets are returned — the same filter the DevTools HTTP API applies. No
     * `webSocketDebuggerUrl` is synthesized: page commands stay on the shared browser socket.
     */
    override fun listTabs(): Array<BrowserTab> {
        return try {
            val result = browserCommand("Target.getTargets")
            result.get("targetInfos")?.mapNotNull { browserTabOf(it) }?.toTypedArray() ?: emptyArray()
        } catch (e: ChromeIOException) {
            if (isActive) throw e else emptyArray()
        }
    }

    override fun createTab(): BrowserTab = createTab(ABOUT_BLANK)

    override fun createTab(url: String): BrowserTab {
        val result = browserCommand("Target.createTarget", mapOf("url" to url))
        val targetId = result.get("targetId")?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }
            ?: throw ChromeIOException("Target.createTarget returned no targetId | $url")

        // The new target may not be listed yet; fall back to a tab built from the request so
        // callers always get a usable handle.
        return listTabs().firstOrNull { it.id == targetId } ?: BrowserTab().apply {
            id = targetId
            type = BrowserTab.PAGE_TYPE
            this.url = url
        }
    }

    override fun activateTab(tab: BrowserTab) {
        browserCommand("Target.activateTarget", mapOf("targetId" to tab.id))
    }

    override fun closeTab(tab: BrowserTab) {
        if (!isActive) {
            return
        }
        // Detach the flattened session first: it lives on the shared socket and would otherwise
        // leak until the target disappears. Closing the client also drops its channels.
        stateLock.readLock().withLock {
            if (closed.get()) {
                return
            }
            withTabLock(tab.id) {
                val sessionId = sessionIdsByTab.remove(tab.id)
                if (sessionId != null) {
                    runCatching { browserCommand("Target.detachFromTarget", mapOf("sessionId" to sessionId)) }
                        .onFailure {
                            logger.debug("Failed to detach the flattened session | {} | {}", sessionId, it.message)
                        }
                }
                remoteDevTools.remove(tab.id)?.let { client -> runCatching { client.close() } }
            }
        }
        runCatching { browserCommand("Target.closeTarget", mapOf("targetId" to tab.id)) }
            .onFailure { logger.debug("Failed to close tab over the browser web socket | {} | {}", tab.id, it.message) }
    }

    override fun createDevTools(tab: BrowserTab, config: DevToolsConfig): ChromeDevToolsService {
        stateLock.readLock().withLock {
            if (closed.get()) {
                throw ChromeIOException("Chrome service is closed | $browserWebSocketUrl")
            }
            return withTabLock(tab.id) {
                val existing = remoteDevTools[tab.id]
                if (existing != null) {
                    if (existing.isOpen) {
                        return@withTabLock existing
                    }
                    // A closed client leaves its flattened session attached on the browser side.
                    remoteDevTools.remove(tab.id, existing)
                    sessionIdsByTab.remove(tab.id)?.let { sessionId ->
                        runCatching { browserCommand("Target.detachFromTarget", mapOf("sessionId" to sessionId)) }
                    }
                    runCatching { existing.close() }
                }

                val created = createDevTools0(tab, config)
                remoteDevTools[tab.id] = created
                created
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        // The write side waits for in-flight createDevTools/closeTab (read side) before the
        // maps are torn down, so a client created concurrently is either in the map (and closed
        // here) or observes closed=true and fails before attaching.
        stateLock.writeLock().withLock {
            remoteDevTools.values.forEach { runCatching { it.close() } }
            remoteDevTools.clear()
            sessionIdsByTab.clear()
            tabLocks.clear()
        }
        synchronized(connectionLock) {
            control?.runCatching { close() }
            control = null
            mux?.runCatching { close() }
            mux = null
        }
    }

    override fun toString(): String = "SingleSocketChromeService($browserWebSocketUrl)"

    /**
     * Flattened single-socket session: attach to the target over the shared browser socket and
     * build the devtools client over a session channel carrying the returned `sessionId`.
     */
    private fun createDevTools0(tab: BrowserTab, config: DevToolsConfig): ChromeDevToolsService {
        val result = browserCommand(
            "Target.attachToTarget",
            mapOf("targetId" to tab.id, "flatten" to true),
        )
        val sessionId = result.get("sessionId")?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }
            ?: throw ChromeIOException("Target.attachToTarget returned no sessionId | ${tab.id}")

        val current = mux()
        val browserChannel = current.browserChannel()
        val sessionChannel = current.sessionChannel(sessionId)
        sessionIdsByTab[tab.id] = sessionId
        logger.debug("Attached to target {} on the single CDP socket | session {}", tab.id, sessionId)
        return SingleSocketDevToolsBridge.newChromeDevTools(browserChannel, sessionChannel, config)
    }

    private fun browserCommand(
        method: String,
        params: Map<String, Any?> = emptyMap(),
        timeoutMillis: Long = 10_000,
    ): JsonNode {
        if (closed.get()) {
            throw ChromeIOException("Chrome service is closed | $browserWebSocketUrl")
        }
        return controlRpc().command(method, params, timeoutMillis)
    }

    /**
     * The shared single connection.
     *
     * A lost connection is never silently replaced: a new socket would not carry the flattened
     * sessions of the old one, so rebuilding here would leave every cached driver on a dead
     * channel while a health check happily reports the service as reachable. Fail loudly and let
     * the attach liveness gate re-attach instead.
     */
    private fun mux(): SingleSocketCdpMux = synchronized(connectionLock) {
        val current = mux
        when {
            current == null -> createMux()
            current.isOpen -> current
            else -> throw ChromeIOException(
                "The CDP connection to $browserWebSocketUrl was lost; re-run attach to bind a new one",
                null,
                false,
            )
        }
    }

    private fun createMux(): SingleSocketCdpMux {
        // Only reached while no mux is bound; close a stale control RPC if one survived.
        control?.runCatching { close() }
        control = null

        val uri = URI.create(browserWebSocketUrl)
        var lastFailure: Exception? = null
        for (attempt in 1..CONNECT_ATTEMPTS) {
            val transport = transportFactory.create(uri)
            try {
                transport.connect(uri)
                return SingleSocketCdpMux(transport, ownsTransport = true, name = "single-ws").also {
                    mux = it
                }
            } catch (e: Exception) {
                // The transport may already own an HttpClient/selector thread; do not leak it.
                runCatching { transport.close() }
                lastFailure = e
                if (attempt < CONNECT_ATTEMPTS) {
                    logger.warn(
                        "CDP single-socket connect attempt {}/{} failed, retrying | {} | {}",
                        attempt, CONNECT_ATTEMPTS, browserWebSocketUrl, e.message ?: e.javaClass.simpleName
                    )
                    try {
                        Thread.sleep(CONNECT_BACKOFF_MILLIS * attempt)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        lastFailure = e
                        break
                    }
                }
            }
        }
        val failure = lastFailure
            ?: IllegalStateException("No connect attempt was made for $browserWebSocketUrl")
        throw ChromeServiceException(
            "CDP endpoint $browserWebSocketUrl could not be attached over its browser-level WebSocket: " +
                "${failure.message ?: failure.javaClass.simpleName}",
            failure
        )
    }

    private fun controlRpc(): SingleSocketCdpChannelRpc = synchronized(connectionLock) {
        val existing = control
        if (existing != null && existing.isOpen) {
            existing
        } else {
            // A control view must not become the primary browser channel: it drops events
            // without an `id`, which would hide every browser-level event from the drivers.
            SingleSocketCdpChannelRpc(mux().browserChannel(control = true), browserWebSocketUrl)
                .also { control = it }
        }
    }

    /**
     * `Browser.getVersion` reshaped into the `/json/version` payload, so [ChromeVersion] keeps
     * carrying the browser socket in [ChromeVersion.webSocketDebuggerUrl].
     */
    private fun loadVersion(): ChromeVersion {
        return runCatching {
            val result = browserCommand("Browser.getVersion")
            val payload = json.createObjectNode().apply {
                put("Browser", result.path("product").asText(""))
                put("Protocol-Version", result.path("protocolVersion").asText(""))
                put("User-Agent", result.path("userAgent").asText(""))
                put("V8-Version", result.path("jsVersion").asText(""))
                put("webSocketDebuggerUrl", browserWebSocketUrl)
            }
            json.readerFor(ChromeVersion::class.java).readValue<ChromeVersion>(json.writeValueAsBytes(payload))
        }.getOrElse {
            logger.warn("Failed to read the browser version over CDP | {} | {}", browserWebSocketUrl, it.message)
            ChromeVersion()
        }
    }

    /** Map one `Target.getTargets` entry to a [BrowserTab]; non-page targets return null. */
    private fun browserTabOf(node: JsonNode): BrowserTab? {
        val type = node.get("type")?.takeIf { it.isTextual }?.asText() ?: return null
        if (type != BrowserTab.PAGE_TYPE) {
            return null
        }
        val targetId = node.get("targetId")?.takeIf { it.isTextual }?.asText() ?: return null
        return BrowserTab().apply {
            id = targetId
            this.type = type
            title = node.get("title")?.takeIf { it.isTextual }?.asText()
            url = node.get("url")?.takeIf { it.isTextual }?.asText()
        }
    }
}

/**
 * Open a [ChromeService] that drives a browser-level CDP WebSocket end to end over one socket,
 * with flattened `Target.attachToTarget` sessions for the tabs.
 *
 * Engine compat layers use this generic seam to supply a transport wrapper (for example a CDP
 * payload patch) while keeping the single-socket multi-tab behavior. When [transportFactory] is
 * omitted the JDK WebSocket transport is used.
 */
fun openSingleSocketChromeService(
    host: String,
    port: Int,
    browserWebSocketUrl: String,
    transportFactory: SingleSocketTransportFactory? = null,
): ChromeService =
    if (transportFactory == null) {
        SingleSocketChromeService(host, port, browserWebSocketUrl)
    } else {
        SingleSocketChromeService(host, port, browserWebSocketUrl, transportFactory)
    }