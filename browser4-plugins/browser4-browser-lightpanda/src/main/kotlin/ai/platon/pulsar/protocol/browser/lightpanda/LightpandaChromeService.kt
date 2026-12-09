package ai.platon.pulsar.protocol.browser.lightpanda

import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.ChromeVersion
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.ChromeDevToolsService
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.chrome.util.ChromeServiceException
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [ChromeService] for lightpanda, whose CDP server speaks **one** WebSocket (the root path)
 * and keeps every target inside the connection that created it.
 *
 * Two base behaviours do not fit lightpanda:
 *
 * - `ChromeImpl` uses Chrome's HTTP discovery (`GET /json/list`, `PUT /json/new`), which
 *   lightpanda answers with 404;
 * - the WebSocket transport gives every tab its own page socket at
 *   `ws://host:port/devtools/page/<id>`, which lightpanda also answers with 404, and it
 *   creates targets on one connection while attaching from another — lightpanda replies
 *   `-31998 BrowserContextNotLoaded` because targets and contexts are connection-scoped.
 *
 * So this service owns one root socket per tab: [createTab] creates the target on a fresh
 * socket and remembers it, [createDevTools] attaches on that same socket, and the devtools
 * session is built over it by [LightpandaCdpConnection]. A separate control socket serves
 * version discovery and liveness checks.
 */
class LightpandaChromeService(
    private val cdpHost: String,
    private val cdpPort: Int,
    private val browserWebSocketUrl: String,
) : ChromeService {
    private companion object {
        const val ABOUT_BLANK = "about:blank"
        const val PAGE_TARGET_TYPE = "page"
        val json: ObjectMapper = ObjectMapper()
    }

    private val logger = LoggerFactory.getLogger(LightpandaChromeService::class.java)

    /** Liveness and `Browser.getVersion` only; never owns a target. */
    private val control = LightpandaCdpConnection(browserWebSocketUrl)

    /** Target id -> the socket that created it (and therefore the only socket that can attach). */
    private val tabConnections = ConcurrentHashMap<String, LightpandaCdpConnection>()
    private val tabUrls = ConcurrentHashMap<String, String>()

    private val closed = AtomicBoolean()
    private val versionInfo: ChromeVersion by lazy { loadVersion() }

    override val isActive: Boolean get() = !closed.get()

    /**
     * Lightpanda reports `Browser.getVersion` in CDP shape (`product`, `protocolVersion`, …),
     * while [ChromeVersion] is a `/json/version` bean (`Browser`, `Protocol-Version`, …).
     */
    override val version: ChromeVersion get() = versionInfo

    override val host: String get() = cdpHost

    override val port: Int get() = cdpPort

    override fun canConnect(): Boolean =
        isActive && runCatching { control.connect(); control.isOpen() }.getOrDefault(false)

    /**
     * Tabs created by this service. Lightpanda does not expose other clients' targets: each
     * CDP connection has its own context, so there is no server-wide target list to return.
     */
    override fun listTabs(): Array<BrowserTab> = tabConnections.keys.map { targetId ->
        BrowserTab().apply {
            id = targetId
            url = tabUrls[targetId] ?: ""
            type = PAGE_TARGET_TYPE
        }
    }.toTypedArray()

    override fun createTab(): BrowserTab = createTab(ABOUT_BLANK)

    /**
     * Create the target on a **dedicated** socket.
     *
     * The socket cannot be shared: `Target.attachToTarget` only resolves targets created on
     * the same connection (`-31998 BrowserContextNotLoaded` otherwise).
     */
    override fun createTab(url: String): BrowserTab {
        val connection = LightpandaCdpConnection(browserWebSocketUrl)
        try {
            connection.connect()
            val result = connection.command("Target.createTarget", mapOf("url" to url))
            val targetId = result.get("targetId")?.takeIf { it.isTextual }?.asText()
                ?: throw ChromeServiceException("Target.createTarget returned no targetId: $result")

            tabConnections[targetId] = connection
            tabUrls[targetId] = url
            return BrowserTab().apply {
                id = targetId
                this.url = url
                type = PAGE_TARGET_TYPE
            }
        } catch (e: Exception) {
            runCatching { connection.close() }
            throw ChromeServiceException("Failed to create a lightpanda target for '$url': ${e.message}", e)
        }
    }

    override fun activateTab(tab: BrowserTab) {
        // Activation only raises a window; a headless engine may not implement it, and that
        // must not fail the navigation that follows.
        val targetId = tab.id
        if (targetId.isBlank()) return
        tabConnections[targetId]?.let { connection ->
            runCatching { connection.command("Target.activateTarget", mapOf("targetId" to targetId)) }
                .onFailure { logger.debug("lightpanda does not support Target.activateTarget: {}", it.message) }
        }
    }

    override fun closeTab(tab: BrowserTab) {
        val targetId = tab.id
        if (targetId.isBlank()) return
        tabUrls.remove(targetId)
        val connection = tabConnections.remove(targetId) ?: return
        runCatching { connection.command("Target.closeTarget", mapOf("targetId" to targetId)) }
            .onFailure { logger.debug("Failed to close lightpanda target {}: {}", targetId, it.message) }
        runCatching { connection.close() }
    }

    /**
     * Attach on the socket that created [tab] and wrap the two transports the base devtools
     * session expects (browser-level and session-scoped) over it.
     *
     * One socket per target also keeps CDP session ids and request ids unambiguous: sessions
     * are connection-scoped, so two tabs sharing a socket would interleave their `sessionId`
     * routing and their client-library id spaces.
     */
    override fun createDevTools(tab: BrowserTab, config: DevToolsConfig): ChromeDevToolsService {
        val targetId = tab.id.takeIf { it.isNotBlank() }
            ?: throw ChromeServiceException("lightpanda target has no id: ${tab.urlOrEmpty}")
        val connection = tabConnections[targetId]
            ?: throw ChromeServiceException(
                "lightpanda target '$targetId' was not created by this service; " +
                    "lightpanda scopes targets to the CDP connection that created them"
            )
        val timeoutMillis = config.readTimeout.toMillis().coerceAtLeast(1_000)

        return try {
            val sessionId = connection.attach(targetId, timeoutMillis)
            BaseChromeBridge.newChromeDevTools(
                connection.browserTransport(),
                connection.sessionTransport(sessionId),
                config,
            )
        } catch (e: Exception) {
            throw ChromeServiceException(
                "Failed to open a CDP session for lightpanda target '$targetId': ${e.message}", e
            )
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        tabConnections.values.forEach { runCatching { it.close() } }
        tabConnections.clear()
        tabUrls.clear()
        runCatching { control.close() }
    }

    private fun loadVersion(): ChromeVersion {
        return runCatching {
            val result = control.command("Browser.getVersion")
            // Mirror the /json/version bean's property names so the same Jackson reader applies.
            val payload = json.createObjectNode().apply {
                put("Browser", result.path("product").asText("lightpanda"))
                put("Protocol-Version", result.path("protocolVersion").asText(""))
                put("User-Agent", result.path("userAgent").asText(""))
                put("V8-Version", result.path("jsVersion").asText(""))
                put("webSocketDebuggerUrl", browserWebSocketUrl)
            }
            json.readerFor(ChromeVersion::class.java)
                .readValue<ChromeVersion>(json.writeValueAsBytes(payload))
        }.getOrElse {
            logger.warn("Failed to read lightpanda's version over CDP: {}", it.message)
            ChromeVersion()
        }
    }

    override fun toString(): String = "LightpandaChromeService($cdpHost:$cdpPort, $browserWebSocketUrl)"
}
