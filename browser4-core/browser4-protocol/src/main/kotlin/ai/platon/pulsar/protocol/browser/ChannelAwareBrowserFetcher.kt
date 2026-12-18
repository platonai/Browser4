package ai.platon.pulsar.protocol.browser

import ai.platon.browser4.common.B4Constants.BROWSER_CHANNEL
import ai.platon.browser4.common.B4Constants.BROWSER_LAUNCH_POLICY
import ai.platon.browser4.common.B4Constants.BROWSER_PROFILE_PATH
import ai.platon.pulsar.api.BrowserManager
import ai.platon.pulsar.browser.privacy.PrivacyManager
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_CONTEXT_NUMBER
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_DISPLAY_MODE
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_MAX_OPEN_TABS
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_PROFILE_MODE
import ai.platon.pulsar.common.config.CapabilityTypes.PRIVACY_CONTEXT_NUMBER
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.common.config.VolatileConfig
import ai.platon.pulsar.persist.WebPage
import ai.platon.pulsar.protocol.browser.emulator.impl.PrivacyManagedBrowserFetcher
import ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolverRegistry
import ai.platon.pulsar.skeleton.workflow.common.FetchWaitListener
import ai.platon.pulsar.skeleton.workflow.protocol.Response
import ai.platon.pulsar.skeleton.workflow.protocol.browser.BrowserEmulator
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * A [PrivacyManagedBrowserFetcher] that honours the session's browser channel.
 *
 * The product registers **one** fetcher (a single `browserEmulatorProtocol` bean) built from the
 * server configuration, so a session-level `browser.channel` used to be unreachable: a swarm
 * session that asked for `moli` was driven by Chrome without a word (issue #664 / I1).
 *
 * `page.conf` inherits the session config — `AbstractPulsarSession` copies its `sessionConfig`
 * into every task's options — so the channel the caller asked for is readable right here.
 * Pages naming a different engine are dispatched to a channel-scoped
 * [DefaultPrivacyManagedBrowserFetcher] whose components were built from a channel-overridden
 * config; the shared path (and the server's own engine) stays exactly as before.
 *
 * The channel-scoped fetchers live on a daemon-free map and are closed with this fetcher; each
 * of them owns its browser manager, privacy contexts and pool, so an engine is created only for
 * a channel that is actually used.
 */
class ChannelAwareBrowserFetcher(
    browserManager: BrowserManager,
    privacyManager: PrivacyManager,
    browserEmulator: BrowserEmulator,
    conf: ImmutableConfig,
    closeCascaded: Boolean = false,
) : PrivacyManagedBrowserFetcher(browserManager, privacyManager, browserEmulator, conf, closeCascaded) {

    private val logger = LoggerFactory.getLogger(ChannelAwareBrowserFetcher::class.java)

    /** Channel-scoped component sets, created on first use and closed with this fetcher. */
    private val channelFetchers = ConcurrentHashMap<String, PrivacyManagedBrowserFetcher>()

    /**
     * Set as soon as [close] starts. A fetch that was already in flight when the
     * fetcher was closed must fail loudly instead of creating a new channel-scoped
     * component set: that set would never be closed (the close loop already ran),
     * leaking a whole browser manager and its tab pool for the process lifetime.
     */
    @Volatile
    private var closed = false

    /** Per-channel page gates, sized by the engine's declared [concurrencyLimit]. */
    private val channelGates = ConcurrentHashMap<String, ChannelGate>()

    /** A page gate together with the number of permits it was sized with. */
    private class ChannelGate(val permits: Int, val semaphore: Semaphore)

    override suspend fun fetchContentDeferred(page: WebPage): Response {
        val channel = channelOverrideFor(page)
        if (channel == null) {
            return super.fetchContentDeferred(page)
        }
        check(!closed) { "ChannelAwareBrowserFetcher is closed; refusing to fetch ${page.url}" }
        // Contain the engine to the concurrency it declares. The session clamp only reaches the
        // session's own bookkeeping, not the shared task loop that actually runs the fetches, so
        // a batch could still land two pages on a single-tab engine — one of them then reads a
        // blank document and the task ends as "page never fetched". The gate is per channel and
        // applies to every fetch through this fetcher, batch or not. A per-process engine
        // (moli) admits one page per browser context, so its gate is sized per context, not 1.
        val gate = gateFor(channel, page)
        val started = System.currentTimeMillis()
        val waitedMillis = acquireSlot(gate, page)
        try {
            val response = channelFetcher(channel, page).fetchContentDeferred(page)
            logger.debug(
                "Channel fetch finished | channel={} | waited={}ms | elapsed={}ms | {}",
                channel, waitedMillis, System.currentTimeMillis() - started, page.url
            )
            return response
        } finally {
            gate.release()
        }
    }

    /**
     * Acquires an engine slot, reporting progress while the page waits.
     *
     * The wait happens after the load pipeline has marked the task as started, so a page
     * queued behind a single-page engine (moli, 35s per page) would look hung to the swarm
     * stale-task reaper and be failed with a timeout.  The producer registers a
     * [FetchWaitListener] on the page before the fetch; this loop keeps refreshing the
     * task's activity timestamp while the page is queued, and never blocks a thread.
     *
     * @return how long the page waited for a slot, 0 when one was free
     */
    internal suspend fun acquireSlot(gate: Semaphore, page: WebPage): Long {
        if (gate.tryAcquire()) {
            return 0L
        }
        val listener = page.getBeanOrNull(FetchWaitListener::class.java) as? FetchWaitListener
        // Report the contention immediately: the very first heartbeat keeps a page that
        // already waited `task-stale-timeout-seconds` in a queue from being reaped before
        // the first periodic beat. (A queued task survives on pipeline progress, but a
        // task the pipeline has already started does not.)
        listener?.onWaiting(0L)
        val waitingSince = System.currentTimeMillis()
        var lastHeartbeat = 0L
        while (!gate.tryAcquire()) {
            val waited = System.currentTimeMillis() - waitingSince
            if (waited - lastHeartbeat >= WAIT_HEARTBEAT_INTERVAL_MILLIS) {
                lastHeartbeat = waited
                listener?.onWaiting(waited)
            }
            delay(WAIT_POLL_INTERVAL_MILLIS)
        }
        return System.currentTimeMillis() - waitingSince
    }

    /**
     * The gate admitting [page] to its engine channel.
     *
     * Sized from [pageLoadLimit]. A later session that needs more slots raises the size by
     * replacing the semaphore: sessions come and go, and a gate frozen at the first session's
     * shape would silently serialize a larger one. The abandoned semaphore only matters for the
     * fetches already holding it, which finish normally.
     */
    internal fun gateFor(channel: String, page: WebPage): Semaphore {
        val needed = pageLoadLimit(channel, page)
        val gate = channelGates.compute(channel) { _, existing ->
            if (existing == null || needed > existing.permits) ChannelGate(needed, Semaphore(needed)) else existing
        }
        return checkNotNull(gate) { "No page gate for channel '$channel'" }.semaphore
    }

    /**
     * How many pages the engine channel may have in flight for the session [page] belongs to.
     *
     * An engine-wide ceiling ([BrowserBinaryResolver.maxConcurrentPages]) is used as is. A
     * per-process ceiling ([BrowserBinaryResolver.maxConcurrentPagesPerContext]) is multiplied by
     * the session's browser-context count, because every context is a separate browser process:
     * moli's one page per process with 4 contexts admits 4 pages, not 1 — the same shape Chrome
     * would run.
     */
    internal fun pageLoadLimit(channel: String, page: WebPage): Int {
        val resolver = runCatching { BrowserBinaryResolverRegistry.select(channel) }.getOrNull()
            ?: return UNLIMITED
        return pageLoadLimit(
            resolver.maxConcurrentPages,
            resolver.maxConcurrentPagesPerContext,
            sessionBrowserContexts(page),
        )
    }

    /**
     * Pure arithmetic of [pageLoadLimit]: a declared per-process ceiling wins (engine-wide caps
     * are for single-process engines), and a non-positive or absent value means no limit.
     */
    internal fun pageLoadLimit(engineCap: Int?, perContextCap: Int?, contexts: Int): Int {
        perContextCap?.takeIf { it > 0 }?.let { return it * maxOf(1, contexts) }
        return engineCap?.takeIf { it > 0 } ?: UNLIMITED
    }

    private fun sessionBrowserContexts(page: WebPage): Int =
        page.conf.getWithFallback(BROWSER_CONTEXT_NUMBER, PRIVACY_CONTEXT_NUMBER)
            ?.toIntOrNull()?.takeIf { it > 0 } ?: 1

    /**
     * The engine's declared page-concurrency ceiling (`moli`: 1), or [UNLIMITED] when the engine
     * declares none — a resolver without evidence must not be throttled.
     */
    internal fun concurrencyLimit(channel: String): Int =
        runCatching { BrowserBinaryResolverRegistry.select(channel).maxConcurrentPages }
            .getOrNull() ?: UNLIMITED

    /**
     * The channel this page needs on top of the server config, or `null` when the shared path can
     * serve it (no channel requested, or the requested name resolves to the same engine).
     *
     * Pure: callers can pin the decision without building browser components.
     */
    internal fun channelOverrideFor(page: WebPage): String? {
        val requested = page.conf.get(BROWSER_CHANNEL)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val own = conf.get(BROWSER_CHANNEL)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CHANNEL
        if (requested.equals(own, ignoreCase = true)) {
            return null
        }
        // Aliases of the same engine (moli / moli-engine, chrome / google-chrome) must not
        // create a second component set.
        val sameEngine = runCatching {
            BrowserBinaryResolverRegistry.select(requested).id == BrowserBinaryResolverRegistry.select(own).id
        }.getOrDefault(false)
        return if (sameEngine) null else requested
    }

    /**
     * The fetcher owning [channel]'s browser components, created on first use.
     *
     * Its config is the **caller's session config** with only the channel overridden, not a copy
     * of the server config: the session's clamped concurrency (`browser.max.open.tabs`,
     * `browser.context.number`) and profile mode have to reach the channel pool, otherwise the
     * pool allows more tabs in flight than the engine sustains and the second task lands on a
     * blank page (moli: one page at a time, issue #664).
     */
    internal fun channelFetcher(channel: String, page: WebPage): PrivacyManagedBrowserFetcher {
        check(!closed) { "ChannelAwareBrowserFetcher is closed; refusing to create components for channel '$channel'" }
        return channelFetchers.computeIfAbsent(channel) { requested ->
            logger.info("Creating channel-scoped browser components | channel={}", requested)
            DefaultPrivacyManagedBrowserFetcher(channelConfFor(requested, page.conf))
        }
    }

    /**
     * The conf a channel-scoped component set is built from: the session config with only the
     * channel overridden.
     *
     * `pageConf.toMutableConfig()` alone is **not** enough. A task's conf is a volatile layer
     * whose `fallbackConfig` points at the session config, and the copy constructor only carries
     * that layer's own entries — the session values are dropped. The pool then read the server
     * defaults (`browser.profile.mode` unset -> one permanent context, `browser.max.open.tabs`
     * -> 8), so a four-context swarm ran every page of four contexts in **one** browser process;
     * for moli that is exactly the multi-tab single-process shape that answers empty pages
     * (#664), and the contexts never became processes. The session's pool keys are therefore
     * materialized explicitly.
     */
    internal fun channelConfFor(channel: String, pageConf: ImmutableConfig): MutableConfig {
        // A task conf is a volatile layer; the session config sits behind it as `fallbackConfig`.
        val sessionConf = (pageConf as? VolatileConfig)?.fallbackConfig
        val channelConf = if (sessionConf != null) MutableConfig(sessionConf) else pageConf.toMutableConfig()
        channelConf.set(BROWSER_CHANNEL, channel)
        SESSION_POOL_KEYS.forEach { key ->
            pageConf.get(key)?.let { value -> channelConf.set(key, value) }
        }
        return channelConf
    }

    override fun close() {
        closed = true
        channelFetchers.values.forEach { fetcher ->
            runCatching { fetcher.close() }
                .onFailure { logger.warn("Failed to close a channel-scoped browser fetcher | {}", it.message) }
        }
        channelFetchers.clear()
        super.close()
    }

    private companion object {
        /** The engine a browser without an explicit channel must use. */
        const val DEFAULT_CHANNEL = "chrome"

        /**
         * Session keys the browser pool and launcher read, materialized into a channel-scoped
         * conf. Everything that decides *how many* browser processes exist, how many tabs each
         * one opens, which profile each uses, and how it is displayed.
         */
        val SESSION_POOL_KEYS = listOf(
            BROWSER_PROFILE_MODE,
            BROWSER_PROFILE_PATH,
            BROWSER_CONTEXT_NUMBER,
            PRIVACY_CONTEXT_NUMBER,
            BROWSER_MAX_OPEN_TABS,
            BROWSER_DISPLAY_MODE,
            BROWSER_LAUNCH_POLICY,
        )

        /** No declared ceiling: the gate never blocks. */
        const val UNLIMITED = Int.MAX_VALUE

        /** How often a waiting page checks the gate (kept small for prompt pickup). */
        const val WAIT_POLL_INTERVAL_MILLIS = 1_000L

        /**
         * How often a waiting page reports progress.  Must stay well below the
         * swarm stale-task timeout (120s by default); 30s leaves several
         * heartbeats inside one window.
         */
        const val WAIT_HEARTBEAT_INTERVAL_MILLIS = 30_000L
    }
}
