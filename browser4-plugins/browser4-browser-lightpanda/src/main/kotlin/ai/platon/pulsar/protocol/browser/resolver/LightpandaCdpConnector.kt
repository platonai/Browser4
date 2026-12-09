package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.chrome.PulsarBrowser
import ai.platon.pulsar.protocol.browser.attach.CdpBrowserConnector
import ai.platon.pulsar.protocol.browser.lightpanda.LightpandaChromeService
import java.net.URI

/**
 * 认领 lightpanda 的根路径 CDP WebSocket（`ws://host:port/`），用于 `attach --cdp`。
 *
 * lightpanda 只在该路径上提供 CDP：`/json/new`、`/devtools/page/...`、
 * `/devtools/browser/...` 全部 404，页面命令必须走 `Target.attachToTarget(flatten)`
 * 的 sessionId。基库的 `PulsarBrowser(browserWebSocketUrl=…)` 会为每个标签页开一条
 * page socket，因此 attach 必须由 [LightpandaChromeService] 接管。
 *
 * 只认领**裸根** socket：带 `/devtools/...` 路径的端点保持默认链路（那些是 Chromium
 * 的 browser/page socket，基库已有支持）。
 */
class LightpandaCdpConnector : CdpBrowserConnector {
    override val id: String = "lightpanda"

    override fun supports(browserWebSocketUrl: String): Boolean {
        val uri = runCatching { URI(browserWebSocketUrl.trim()) }.getOrNull() ?: return false
        if (uri.scheme != "ws" && uri.scheme != "wss") return false
        if (uri.host.isNullOrBlank()) return false
        val path = uri.path ?: return true
        return path.isEmpty() || path == "/"
    }

    override fun connect(
        browserWebSocketUrl: String,
        browserId: BrowserId?,
        settings: BrowserSettings,
    ): PulsarBrowser {
        val uri = URI(browserWebSocketUrl.trim())
        val port = when {
            uri.port > 0 -> uri.port
            uri.scheme == "wss" -> 443
            else -> 80
        }
        val chrome = LightpandaChromeService(uri.host, port, browserWebSocketUrl.trim())
        return PulsarBrowser(
            id = browserId ?: BrowserId.external("lightpanda-attach"),
            chrome = chrome,
            settings = settings,
            launcher = null,
        )
    }
}
