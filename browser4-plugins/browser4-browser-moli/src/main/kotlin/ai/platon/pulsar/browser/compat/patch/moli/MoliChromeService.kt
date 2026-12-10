package ai.platon.pulsar.browser.compat.patch.moli

import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.ChromeVersion
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.ChromeDevToolsService
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.chrome.util.ChromeServiceException
import org.slf4j.LoggerFactory
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * moli's [ChromeService]: standard HTTP tab discovery, CDP sessions repaired by the moli
 * compat layer.
 *
 * moli serves the DevTools HTTP endpoints, so tab discovery and activation stay with the
 * standard implementation. What it does not do is honour the CDP schema: its
 * `Network.requestWillBeSent` omits `request.initialPriority`, so the base event dispatcher
 * drops the event. Building the session over [PayloadAdaptingTransport] lets
 * [MoliCdpEventPatch] fill the gap before decoding.
 *
 * This class is the moli-specific behaviour override; per the repository compatibility
 * policy it sits under `ai.platon.pulsar.browser.compat.patch.moli` and no core code knows
 * about it.
 */
internal class MoliChromeService(
    private val delegate: ChromeService,
) : ChromeService {

    private val logger = LoggerFactory.getLogger(MoliChromeService::class.java)

    /** DevTools sessions, keyed by tab id, like the standard implementation caches them. */
    private val remoteDevTools = ConcurrentHashMap<String, ChromeDevToolsService>()

    private val closed = AtomicBoolean()

    override val isActive: Boolean get() = !closed.get() && delegate.isActive

    override val version: ChromeVersion get() = delegate.version

    override val host: String get() = delegate.host

    override val port: Int get() = delegate.port

    override fun canConnect(): Boolean = delegate.canConnect()

    override fun listTabs(): Array<BrowserTab> = delegate.listTabs()

    override fun createTab(): BrowserTab = delegate.createTab()

    override fun createTab(url: String): BrowserTab = delegate.createTab(url)

    override fun activateTab(tab: BrowserTab) = delegate.activateTab(tab)

    override fun closeTab(tab: BrowserTab) {
        remoteDevTools.remove(tab.id)?.let { runCatching { it.close() } }
        delegate.closeTab(tab)
    }

    override fun createDevTools(tab: BrowserTab, config: DevToolsConfig): ChromeDevToolsService {
        return remoteDevTools.computeIfAbsent(tab.id) { createDevTools0(tab, config) }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            remoteDevTools.values.forEach { runCatching { it.close() } }
            remoteDevTools.clear()
            runCatching { delegate.close() }
                .onFailure { logger.debug("Failed to close the moli CDP service | {}", it.message) }
        }
    }

    private fun createDevTools0(tab: BrowserTab, config: DevToolsConfig): ChromeDevToolsService {
        val browserUrl = delegate.version.webSocketDebuggerUrl
            ?: throw ChromeServiceException("moli reports no browser web socket url")
        val pageUrl = tab.webSocketDebuggerUrl
            ?: throw ChromeServiceException("moli reports no web socket url for tab '${tab.id}'")

        val browserTransport = MoliProtocolBridge.newTransport()
        browserTransport.connect(URI.create(browserUrl))
        val pageTransport = MoliProtocolBridge.newTransport()
        pageTransport.connect(URI.create(pageUrl))

        logger.info("Creating moli CDP session with event repair | tab: {} | page: {}", tab.id, pageUrl)
        return MoliProtocolBridge.newChromeDevTools(
            PayloadAdaptingTransport(browserTransport, MoliCdpEventPatch::patch),
            PayloadAdaptingTransport(pageTransport, MoliCdpEventPatch::patch),
            config,
        )
    }
}