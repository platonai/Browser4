package ai.platon.pulsar.protocol.browser.lightpanda

import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.ChromeDevToolsService
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.util.ChromeServiceException

/**
 * Access to the base library's CDP transport implementations.
 *
 * Both classes are `internal` in `pulsar-browser`, so a browser engine plugin cannot
 * reference them at compile time. Their bytecode is public, and the two pieces lightpanda
 * needs — a WebSocket [Transport] and a [ChromeDevToolsService] built over caller-supplied
 * transports — have no public factory. This bridge is the single place that reflects on
 * them, so a base upgrade that removes or reshapes them fails here (and in
 * [BaseChromeBridgeTest]) instead of at a random call site.
 *
 * The base-library issue asks for a public single-socket transport; once it ships, delete
 * this file and use that API.
 */
internal object BaseChromeBridge {
    private const val TRANSPORT_CLASS = "ai.platon.pulsar.chrome.protocol.transport.KtorTransport"
    private const val DEVTOOLS_CLASS = "ai.platon.pulsar.chrome.protocol.transport.ChromeDevToolsImpl"

    /** A fresh, unconnected WebSocket transport. */
    fun newTransport(): Transport = instantiate(TRANSPORT_CLASS) as Transport

    /**
     * A devtools session whose browser-level and page-level [Transports][Transport] are
     * supplied by the caller — that is what lets lightpanda serve both over one socket.
     */
    fun newChromeDevTools(
        browserTransport: Transport,
        targetTransport: Transport,
        config: DevToolsConfig,
    ): ChromeDevToolsService {
        val type = load(DEVTOOLS_CLASS)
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

    private fun instantiate(className: String): Any = try {
        load(className).getDeclaredConstructor().newInstance()
    } catch (e: Exception) {
        throw ChromeServiceException(
            "Cannot instantiate $className; the pulsar-browser bridge is incompatible: ${e.message}", e
        )
    }

    private fun load(className: String): Class<*> = try {
        Class.forName(className)
    } catch (e: ClassNotFoundException) {
        throw ChromeServiceException(
            "$className is missing from pulsar-browser; the lightpanda transport bridge cannot work", e
        )
    }
}
