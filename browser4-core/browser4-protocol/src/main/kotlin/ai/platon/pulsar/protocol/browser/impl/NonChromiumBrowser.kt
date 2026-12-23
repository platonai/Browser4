package ai.platon.pulsar.protocol.browser.impl

import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.chrome.PulsarBrowser
import ai.platon.pulsar.protocol.browser.CdpLivenessProbe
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
 * @property livenessProbe the delegate transport's tri-state CDP probe when it has one (see
 *   [cdpLivenessProbeOf]); without one the watcher falls back to `isConnected`
 */
class NonChromiumBrowser(
    private val delegate: Browser,
    private val process: Process,
    val engineId: String,
    private val shutdownHook: Thread? = null,
    private val livenessProbe: CdpLivenessProbe? = cdpLivenessProbeOf(delegate),
) : Browser by delegate {

    private val logger = LoggerFactory.getLogger(NonChromiumBrowser::class.java)
    private val closed = AtomicBoolean(false)

    /**
     * Watches the delegate so a close that never reaches this wrapper still reaps the engine.
     *
     * In the product the session does not close the object the factory returned: it closes the
     * browser its driver holds (`PulsarWebDriver.browser`), which is the delegate — the base
     * browser created by the launcher. Without this watcher a `close` reaped only the CDP
     * session and left the engine process running (observed as a surviving `moli.exe` after
     * `browser4-cli close`).
     */
    private val delegateWatcher: Thread? = if (process.isAlive) {
        Thread({ watchDelegate() }, "browser4-engine-watch-$engineId-${runCatching { process.pid() }.getOrDefault(-1L)}")
            .apply {
                isDaemon = true
                start()
            }
    } else {
        null
    }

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

    /**
     * Reap the engine when the delegate browser closes on its own — session close, driver close
     * or a pool recycle — since none of those call back into this wrapper.
     *
     * Runs on a daemon thread and exits as soon as either side is gone, so a long-lived backend
     * keeps at most one short-lived watcher per running engine.
     */
    private fun watchDelegate() {
        var nextProbeAt = System.currentTimeMillis() + DELEGATE_CONNECT_PROBE_INTERVAL_MILLIS
        var failedProbes = 0
        try {
            while (!closed.get()) {
                if (!process.isAlive) return
                if (isDelegateClosed()) break
                // 会话丢了 CDP 连接就等价于不可用，即使引擎进程还活着、还把自己报成
                // `Active,Disconnected`（moli 就是如此）。不回收它，引擎就会一直占着它独占的
                // profile 锁，替换会话的那次启动永远起不来。
                //
                // 判定必须区分"忙"和"死"：`isConnected` 是一次真实的 CDP 往返（`Browser.getVersion`，
                // 2s 超时），超时和断线都返回 false。能用三元探测（[CdpLivenessProbe]）时只有
                // CLOSED 才计入失败；UNRESPONSIVE 是慢，不是死，绝不为它回收引擎。
                // 探测不到三元结果时退回原布尔判定：每 2s 探一次、连续两次失败才回收。
                val now = System.currentTimeMillis()
                if (now >= nextProbeAt) {
                    nextProbeAt = now + DELEGATE_CONNECT_PROBE_INTERVAL_MILLIS
                    val lost = if (livenessProbe != null) {
                        probeLostSession()
                    } else {
                        !isDelegateConnected()
                    }
                    if (!lost) {
                        failedProbes = 0
                    } else if (++failedProbes >= DELEGATE_DISCONNECTED_PROBES) {
                        logger.info(
                            "'{}' lost its CDP session ({} consecutive probes) while pid={} kept running - reaping the engine",
                            engineId, failedProbes, pid
                        )
                        break
                    }
                }
                Thread.sleep(DELEGATE_WATCH_INTERVAL_MILLIS)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return
        }
        if (closed.get() || !process.isAlive) return
        logger.info("'{}' CDP session closed outside the wrapper - reaping pid={}", engineId, pid)
        close()
    }

    /** Both halves of `Active,Connected`: the delegate is alive and its CDP session is up. */
    private fun isDelegateConnected(): Boolean = runCatching {
        delegate.isActive && delegate.isConnected
    }.getOrDefault(false)

    /**
     * Whether a tri-state probe says the CDP session is gone.
     *
     * Only [CdpLivenessProbe.Result.CLOSED] counts. [CdpLivenessProbe.Result.UNRESPONSIVE] is a
     * busy engine that missed the deadline — reaping it would lose every in-flight page — and a
     * probe that cannot answer falls back to the boolean check rather than guessing.
     */
    private fun probeLostSession(): Boolean {
        val probe = livenessProbe ?: return !isDelegateConnected()
        return when (runCatching { probe.probe(CDP_PROBE_TIMEOUT_MILLIS) }.getOrNull()) {
            CdpLivenessProbe.Result.ALIVE -> false
            CdpLivenessProbe.Result.UNRESPONSIVE -> {
                logger.debug(
                    "'{}' did not answer a {}ms CDP probe, keeping pid={} - a slow engine is not a dead one",
                    engineId, CDP_PROBE_TIMEOUT_MILLIS, pid
                )
                false
            }
            CdpLivenessProbe.Result.CLOSED -> true
            null -> !isDelegateConnected()
        }
    }

    /**
     * Whether the delegate is gone.
     *
     * `isClosed` alone is not enough: after a session close the base browser reports
     * `Inactive,Disconnected` while `isClosed` still reads false (observed with moli: the
     * process survived a `close` that only disconnected the CDP session). A live browser of any
     * engine is active, so `!isActive` is the signal that can be trusted for teardown.
     */
    private fun isDelegateClosed(): Boolean = runCatching {
        delegate.isClosed || !delegate.isActive
    }.getOrDefault(false)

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

        /**
         * How often [watchDelegate] checks whether the delegate browser was closed elsewhere.
         * Short enough that a `close` command reports a dead engine, long enough to be free.
         */
        const val DELEGATE_WATCH_INTERVAL_MILLIS = 250L

        /**
         * 连续多少次"进程活着但 CDP 会话不在"的探测才回收引擎。
         *
         * 探活本身是一次 CDP 往返，误杀一个正常引擎的代价比多等一次探测大得多。
         */
        const val DELEGATE_DISCONNECTED_PROBES = 2

        /**
         * 会话可用性探测的间隔：`isConnected` 是真实的 `Browser.getVersion`（2 s 超时），
         * 每 2 s 一次既够发现死会话，也不会给引擎加负载。
         */
        const val DELEGATE_CONNECT_PROBE_INTERVAL_MILLIS = 2_000L

        /** 三元探活（[CdpLivenessProbe]）单次等待应答的上限。 */
        const val CDP_PROBE_TIMEOUT_MILLIS = 2_000L
    }
}

/**
 * The tri-state CDP probe the delegate's transport can answer, when there is one.
 *
 * `Browser.isConnected` is a 2 s CDP round trip that reports a timeout exactly like a lost socket
 * (Browser4base #29), so reaping on it kills an engine that was merely busy. A transport this
 * repository owns (the single-socket service) can answer [CdpLivenessProbe] instead and keep the
 * two apart; anything else returns `null` and keeps the boolean behaviour, so a standard Chromium
 * engine is unaffected.
 */
internal fun cdpLivenessProbeOf(browser: Browser): CdpLivenessProbe? =
    (browser as? PulsarBrowser)?.chrome as? CdpLivenessProbe
