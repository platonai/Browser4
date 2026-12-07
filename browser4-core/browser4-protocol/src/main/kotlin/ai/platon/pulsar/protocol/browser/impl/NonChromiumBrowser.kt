package ai.platon.pulsar.protocol.browser.impl

import ai.platon.pulsar.api.Browser
import org.slf4j.LoggerFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A [Browser] whose OS process is owned by Browser4.
 *
 * [DefaultBrowserFactory] starts a non-Chromium engine (`moli`, `lightpanda`, `obscura`, …)
 * itself through a [ProcessBuilder] and then only connects to its CDP port — unlike the
 * Chromium path, where `ChromeLauncher` owns the child and `PulsarBrowser.close()` reaches it.
 * The process handle therefore has to live on the returned [Browser]: without this wrapper the
 * only holder was a JVM shutdown hook, so every closed session leaked one engine process until
 * the whole JVM exited (observed as orphaned `moli.exe` processes after `swarm close`).
 *
 * Closing the wrapper is idempotent and never blocks on an unresponsive engine: the child is
 * reaped first (graceful [Process.destroy], then [Process.destroyForcibly]), and only then is
 * the CDP session closed — a dead console cannot answer a CDP `Browser.close`, so the reverse
 * order can hang teardown for engines that stop responding (see the swarm issue).
 *
 * @property delegate the CDP-connected browser the factory obtained from the launcher
 * @property process the engine child process this browser started
 * @property engineId resolver id, used in logs and teardown diagnostics (`moli`, `lightpanda`, …)
 * @property shutdownHook the JVM shutdown hook registered as a backstop, removed on close
 */
class NonChromiumBrowser(
    private val delegate: Browser,
    private val process: Process,
    val engineId: String,
    private val shutdownHook: Thread? = null,
) : Browser by delegate {

    private val logger = LoggerFactory.getLogger(NonChromiumBrowser::class.java)
    private val closed = AtomicBoolean(false)

    /** OS process id of the engine binary, or `-1` when the process handle is gone. */
    val pid: Long get() = runCatching { process.pid() }.getOrDefault(-1L)

    /**
     * True while the engine process is still running.
     *
     * Exposed so a caller (and the smoke test) can verify the teardown claim instead of
     * trusting "Browser terminated" in a log line.
     */
    fun isBrowserProcessAlive(): Boolean = runCatching { process.isAlive }.getOrDefault(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        try {
            terminateProcess(force = false)
        } finally {
            try {
                runCatching { delegate.close() }
                    .onFailure { logger.warn("Closing the '{}' CDP session failed | {}", engineId, it.message) }
            } finally {
                removeShutdownHook()
            }
        }
    }

    override fun destroyForcibly() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        try {
            terminateProcess(force = true)
        } finally {
            try {
                runCatching { delegate.destroyForcibly() }
                    .onFailure { logger.warn("Closing the '{}' CDP session failed | {}", engineId, it.message) }
            } finally {
                removeShutdownHook()
            }
        }
    }

    override val isClosed: Boolean get() = closed.get() || delegate.isClosed

    // ---- process teardown ---------------------------------------------------------------

    /**
     * Reap the engine process: descendants first, then the engine itself; graceful, then forced.
     * Never throws — a teardown failure is logged and reported through [isBrowserProcessAlive].
     */
    private fun terminateProcess(force: Boolean) {
        if (!isBrowserProcessAlive()) {
            logger.debug("'{}' pid={} already exited", engineId, pid)
            return
        }

        // An engine may fork helpers (renderers, network processes); they must not outlive it.
        runCatching {
            process.toHandle().descendants().forEach { child ->
                logger.debug("Terminating '{}' descendant pid={}", engineId, child.pid())
                child.destroy()
            }
        }.onFailure { logger.debug("Could not enumerate '{}' descendants | {}", engineId, it.message) }

        if (force) {
            process.destroyForcibly()
        } else {
            process.destroy()
        }

        val exited = runCatching {
            process.waitFor(GRACEFUL_TERMINATION_MILLIS, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)

        if (exited) {
            logger.info("Terminated '{}' pid={}", engineId, pid)
            return
        }

        logger.warn("'{}' pid={} ignored destroy, terminating forcibly", engineId, pid)
        process.destroyForcibly()
        val forced = runCatching {
            process.waitFor(FORCED_TERMINATION_MILLIS, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)

        if (forced) {
            logger.info("Terminated '{}' pid={} forcibly", engineId, pid)
        } else {
            logger.error(
                "'{}' pid={} is still alive {}ms after destroyForcibly — an orphan engine process may remain",
                engineId, pid, FORCED_TERMINATION_MILLIS
            )
        }
    }

    private fun removeShutdownHook() {
        val hook = shutdownHook ?: return
        // Throws IllegalStateException while the JVM is already shutting down — expected there,
        // because in that case the hook is running (or has run) instead.
        runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
    }

    private companion object {
        /** Grace period for a graceful [Process.destroy] before escalating. */
        const val GRACEFUL_TERMINATION_MILLIS = 3_000L

        /** Grace period after [Process.destroyForcibly] before reporting an orphan. */
        const val FORCED_TERMINATION_MILLIS = 2_000L
    }
}
