package ai.platon.pulsar.browser.compat.patch.blood

import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.ChromeVersion
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.ChromeDevToolsService
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.util.ChromeServiceException
import org.slf4j.LoggerFactory
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Blood's [ChromeService]: wraps the standard [ChromeService] delegate and builds every
 * DevTools session over [BloodCdpTransport].
 *
 * Managed launch and WebSocket attach both wrap the standard browser-level WebSocket
 * service (`PulsarBrowser(browserWebSocketUrl)`), whose tab discovery and management use
 * `Target.getTargets`/`Target.createTarget` on the browser socket; an HTTP-backed delegate
 * keeps its `/json/list` and `/json/new` behavior. The only Blood-specific behavior here is answering
 * `Security.enable` locally in [BloodCdpTransport] while every other command and error
 * still reaches Blood unchanged. No core or base-library code knows about Blood.
 */
internal class BloodChromeService(
    private val delegate: ChromeService,
) : ChromeService {

    private val logger = LoggerFactory.getLogger(BloodChromeService::class.java)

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
                .onFailure { logger.debug("Failed to close the blood CDP service | {}", it.message) }
        }
    }

    private fun createDevTools0(tab: BrowserTab, config: DevToolsConfig): ChromeDevToolsService {
        val browserUrl = delegate.version.webSocketDebuggerUrl?.takeIf { it.isNotBlank() }
            ?: throw ChromeServiceException("Blood reports no browser web socket url")
        val pageUrl = tab.webSocketDebuggerUrl?.takeIf { it.isNotBlank() }
            ?: throw ChromeServiceException("Blood reports no web socket url for tab '${tab.id}'")

        val browserTransport = connectTransport(browserUrl, "browser")
        val pageTransport = try {
            connectTransport(pageUrl, "page")
        } catch (e: Exception) {
            runCatching { browserTransport.close() }
            throw e
        }

        logger.debug("Creating Blood CDP session with Security.enable compat | tab: {} | page: {}", tab.id, pageUrl)
        return try {
            BloodProtocolBridge.newChromeDevTools(
                BloodCdpTransport(browserTransport),
                BloodCdpTransport(pageTransport),
                config,
            )
        } catch (e: Exception) {
            runCatching { browserTransport.close() }
            runCatching { pageTransport.close() }
            throw e
        }
    }

    private fun connectTransport(url: String, kind: String): Transport {
        val transport = BloodProtocolBridge.newTransport()
        return try {
            transport.connect(URI.create(url))
            transport
        } catch (e: Exception) {
            runCatching { transport.close() }
            throw ChromeServiceException("Failed to connect Blood $kind CDP transport | $url", e)
        }
    }
}
