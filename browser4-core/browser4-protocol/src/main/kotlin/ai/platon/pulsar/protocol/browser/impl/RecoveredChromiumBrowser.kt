package ai.platon.pulsar.protocol.browser.impl

import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.chrome.ChromeLauncher
import ai.platon.pulsar.protocol.browser.attach.single.JdkWebSocketTransport
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

/** How long the launcher's profile-directory kill is given to close the endpoint. */
private const val DEFAULT_REAP_WAIT_MILLIS = 1_000L

/** How long the adopted browser is given to close after it is asked over CDP. */
private const val DEFAULT_CDP_CLOSE_WAIT_MILLIS = 5_000L

/** CDP command that asks a browser to shut itself down, honoured on every platform. */
private const val BROWSER_CLOSE_COMMAND = """{"id":1,"method":"Browser.close"}"""

/**
 * A [Browser] that Browser4 adopted from a Chromium process it started but no longer owns.
 *
 * [DefaultBrowserFactory] uses this wrapper when a launch failed but the browser it spawned kept
 * running and published its DevTools endpoint (see `DefaultBrowserFactory.recoverRunningChromium`).
 * Nothing owns that process any more: the child handle the launcher held is gone, and the browser
 * built from the published port has no launcher of its own. Without the wrapper the process
 * outlives its session until the JVM exits — the same leak [NonChromiumBrowser] closes for
 * non-Chromium engines, and the reason `swarm close` used to leave `moli.exe` behind.
 *
 * Teardown rides on [launcher], i.e. the profile-directory kill the launcher itself uses, and only
 * while the adopted endpoint still answers: the kill matches every browser process holding this
 * profile, and a later session may already have launched one.
 *
 * When the launcher cannot reach the process — on Windows `ChromeDestroyer` matches neither
 * `ProcessHandle.Info.commandLine()` (empty there) nor its PowerShell listing, so the kill is a
 * silent no-op — the wrapper falls back to asking the browser to close itself over its DevTools
 * socket ([browserWebSocketUrl]), which needs no platform-specific process knowledge.
 *
 * @property delegate the browser built from the recovered endpoint; it never owns the process
 * @property launcher the launcher whose profile the adopted browser holds
 * @property browserWebSocketUrl the adopted browser's browser-level CDP socket, used for the
 *   close fallback when the launcher's kill did not stop the process
 */
class RecoveredChromiumBrowser(
    private val delegate: Browser,
    private val launcher: ChromeLauncher,
    private val browserWebSocketUrl: String? = null,
    private val reapWaitMillis: Long = DEFAULT_REAP_WAIT_MILLIS,
    private val cdpCloseWaitMillis: Long = DEFAULT_CDP_CLOSE_WAIT_MILLIS,
) : Browser by delegate {

    private val logger = LoggerFactory.getLogger(RecoveredChromiumBrowser::class.java)
    private val closed = AtomicBoolean(false)

    /**
     * Watches the delegate so a close that never reaches this wrapper still reaps the browser.
     *
     * The product closes the browser its driver holds (`PulsarWebDriver.browser`), which is the
     * delegate, not this wrapper — without the watcher only the CDP session would be dropped and
     * the adopted process would stay up.
     */
    private val delegateWatcher: Thread? = if (delegate.isActive) {
        Thread({ watchDelegate() }, "browser4-recovered-browser-watch-${delegate.port}").apply {
            isDaemon = true
            start()
        }
    } else {
        null
    }

    /** The DevTools port this browser was adopted on. */
    private val adoptedPort: Int get() = delegate.port

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        try {
            runCatching { delegate.close() }.onFailure {
                logger.warn("Closing the adopted browser on port {} failed | {}", adoptedPort, it.message)
            }
        } finally {
            reap()
        }
    }

    override fun destroyForcibly() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        try {
            reap()
        } finally {
            runCatching { delegate.destroyForcibly() }.onFailure {
                logger.warn("Closing the adopted browser on port {} failed | {}", adoptedPort, it.message)
            }
        }
    }

    override val isClosed: Boolean get() = closed.get() || delegate.isClosed

    private fun watchDelegate() {
        try {
            while (!closed.get()) {
                if (delegate.isClosed || !delegate.isActive) break
                Thread.sleep(DELEGATE_WATCH_INTERVAL_MILLIS)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return
        }
        if (!closed.compareAndSet(false, true)) {
            return
        }
        logger.info("The adopted browser on port {} was closed outside the wrapper - reaping it", adoptedPort)
        reap()
    }

    /**
     * Kill the browser, but only while the endpoint it was adopted on still answers — a dead
     * endpoint means the browser is already gone and the profile may belong to a new one.
     *
     * The graceful CDP `Browser.close` is tried first: it works on every platform and needs no
     * process lookup. When the endpoint is still listening afterwards (a browser that ignored or
     * never got the command), fall back to the launcher's profile-directory kill. A browser that
     * survives both is reported, never silently assumed dead.
     */
    private fun reap() {
        val port = adoptedPort
        if (port <= 0 || !isListening(port)) {
            logger.debug("Adopted browser on port {} is gone, nothing to reap", port)
            return
        }

        logger.info("Reaping the Chromium process still serving port {}", port)
        if (closeViaCdp() && awaitStopped(port, cdpCloseWaitMillis)) {
            return
        }

        runCatching { launcher.destroyForcibly() }
            .onFailure { logger.warn("Failed to reap the browser on port {} | {}", port, it.message) }
        if (!awaitStopped(port, reapWaitMillis)) {
            logger.warn(
                "The browser on port {} is still listening after the CDP close and launcher kill | {}",
                port, browserWebSocketUrl
            )
        }
    }

    /** Ask the adopted browser to close itself over its browser-level CDP socket. */
    private fun closeViaCdp(): Boolean {
        val endpoint = browserWebSocketUrl?.takeIf { it.isNotBlank() } ?: return false
        val uri = runCatching { URI.create(endpoint) }.getOrNull() ?: return false
        val transport = JdkWebSocketTransport(uri, cdpCloseWaitMillis, cdpCloseWaitMillis)
        return try {
            transport.connect(uri)
            runBlocking { transport.send(BROWSER_CLOSE_COMMAND) }
            logger.info("Asked the adopted browser on port {} to close over CDP", adoptedPort)
            true
        } catch (e: Exception) {
            logger.warn("Failed to ask the adopted browser on port {} to close over CDP | {}", adoptedPort, e.message)
            false
        } finally {
            runCatching { transport.close() }
        }
    }

    private fun awaitStopped(port: Int, timeoutMillis: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (!isListening(port)) return true
            try {
                Thread.sleep(100)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return !isListening(port)
            }
        }
        return !isListening(port)
    }

    private fun isListening(port: Int): Boolean = try {
        Socket().use {
            it.connect(InetSocketAddress(CHROMIUM_DEVTOOLS_HOST, port), PORT_PROBE_TIMEOUT_MILLIS)
            true
        }
    } catch (_: IOException) {
        false
    }

    private companion object {
        /** How often [watchDelegate] checks whether the delegate was closed elsewhere. */
        const val DELEGATE_WATCH_INTERVAL_MILLIS = 250L

        /** Loopback host the adopted endpoint listens on. */
        const val CHROMIUM_DEVTOOLS_HOST = "127.0.0.1"

        /** Short enough to never delay a close noticeably. */
        const val PORT_PROBE_TIMEOUT_MILLIS = 500
    }
}
