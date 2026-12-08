package ai.platon.pulsar.protocol.browser

import ai.platon.browser4.common.B4Constants.BROWSER_CHANNEL
import ai.platon.pulsar.api.BrowserManager
import ai.platon.pulsar.browser.privacy.PrivacyManager
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.persist.WebPage
import ai.platon.pulsar.protocol.browser.emulator.impl.PrivacyManagedBrowserFetcher
import ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolverRegistry
import ai.platon.pulsar.skeleton.workflow.protocol.Response
import ai.platon.pulsar.skeleton.workflow.protocol.browser.BrowserEmulator
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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

    /** Per-channel page gates, sized by the engine's declared [concurrencyLimit]. */
    private val channelGates = ConcurrentHashMap<String, Semaphore>()

    override suspend fun fetchContentDeferred(page: WebPage): Response {
        val channel = channelOverrideFor(page)
        if (channel == null) {
            return super.fetchContentDeferred(page)
        }
        // Contain the engine to the concurrency it declares. The session clamp only reaches the
        // session's own bookkeeping, not the shared task loop that actually runs the fetches, so
        // a batch could still land two pages on a single-tab engine (moli: 1) — one of them then
        // reads a blank document and the task ends as "page never fetched". The gate is per
        // channel and applies to every fetch through this fetcher, batch or not.
        val gate = channelGates.computeIfAbsent(channel) { Semaphore(concurrencyLimit(channel)) }
        val started = System.currentTimeMillis()
        val response = gate.withPermit {
            channelFetcher(channel, page).fetchContentDeferred(page)
        }
        logger.debug(
            "Channel fetch finished | channel={} | elapsed={}ms | {}",
            channel, System.currentTimeMillis() - started, page.url
        )
        return response
    }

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
        return channelFetchers.computeIfAbsent(channel) { requested ->
            val channelConf = page.conf.toMutableConfig().apply { set(BROWSER_CHANNEL, requested) }
            logger.info("Creating channel-scoped browser components | channel={}", requested)
            DefaultPrivacyManagedBrowserFetcher(channelConf)
        }
    }

    override fun close() {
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

        /** No declared ceiling: the gate never blocks. */
        const val UNLIMITED = Int.MAX_VALUE
    }
}
