package ai.platon.pulsar.protocol.browser.attach.single

import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.ChromeDevToolsService
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.util.ChromeServiceException

/**
 * Access to the base library's devtools implementation for the single-socket transport.
 *
 * `ChromeDevToolsImpl` is `internal` in `pulsar-browser`, and there is no public factory that
 * accepts caller-supplied transports. Its bytecode stays public, so this bridge reflects on the
 * one constructor the single-socket transport needs — the same approach the lightpanda plugin
 * uses. A base upgrade that renames or reshapes it fails here (and in
 * `SingleSocketDevToolsBridgeTest`) instead of at a random call site.
 *
 * The base library's own single-socket transport (`CdpTransportMode.BROWSER_WS_FLATTEN`)
 * removes the need for this bridge once it is available in a released `pulsar-browser`; this is
 * the interim path for the pinned base version.
 */
internal object SingleSocketDevToolsBridge {
    private const val DEVTOOLS_CLASS = "ai.platon.pulsar.chrome.protocol.transport.ChromeDevToolsImpl"

    /**
     * Build a devtools session whose browser-level and target-level [Transports][Transport] are
     * supplied by the caller — that is what lets both roles share one socket.
     */
    fun newChromeDevTools(
        browserTransport: Transport,
        targetTransport: Transport,
        config: DevToolsConfig,
    ): ChromeDevToolsService {
        val type = try {
            Class.forName(DEVTOOLS_CLASS)
        } catch (e: ClassNotFoundException) {
            throw ChromeServiceException(
                "$DEVTOOLS_CLASS is missing from pulsar-browser; the single-socket CDP transport cannot work", e
            )
        }
        return try {
            type.getConstructor(Transport::class.java, Transport::class.java, DevToolsConfig::class.java)
                .newInstance(browserTransport, targetTransport, config) as ChromeDevToolsService
        } catch (e: Exception) {
            throw ChromeServiceException(
                "Cannot create a CDP devtools session ($DEVTOOLS_CLASS) over caller-supplied transports; " +
                    "the pulsar-browser bridge is incompatible: ${e.message}", e
            )
        }
    }
}