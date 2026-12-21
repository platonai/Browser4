package ai.platon.pulsar.protocol.browser

import ai.platon.browser4.common.B4Constants.BROWSER_CHANNEL
import ai.platon.browser4.common.B4Constants.BROWSER_CONTEXT_DIR
import ai.platon.browser4.common.B4Constants.BROWSER_LAUNCH_POLICY
import ai.platon.browser4.common.B4Constants.BROWSER_LAUNCH_POLICY_ATTACHED
import ai.platon.browser4.common.B4Constants.BROWSER_PROFILE_PATH
import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.BrowserManager
import ai.platon.pulsar.browser.privacy.PrivacyManager
import ai.platon.pulsar.common.PropertyNameStyle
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
    internal val channelFetchers = ConcurrentHashMap<String, PrivacyManagedBrowserFetcher>()

    /**
     * The browser shape the shared component set is built from, snapshotted before any pool
     * can mutate the JVM-wide system properties (`BrowserProfileGeneratorFactory` writes
     * `browser.profile.mode` to `System`). Comparing against a later `conf.get` would read
     * that polluted value instead of the server configuration this fetcher was created for.
     */
    private val sharedPoolShape: Map<String, String?> = normalizedPoolShape { key -> resolvedValue(conf, key) }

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
        val scope = poolScopeFor(page)
        if (scope == null) {
            return super.fetchContentDeferred(page)
        }
        check(!closed) { "ChannelAwareBrowserFetcher is closed; refusing to fetch ${page.url}" }
        val channel = channelOverrideFor(page) ?: ownChannel()
        // Contain the engine to the concurrency it declares. The session clamp only reaches the
        // session's own bookkeeping, not the shared task loop that actually runs the fetches, so
        // a batch could still land two pages on a single-tab engine — one of them then reads a
        // blank document and the task ends as "page never fetched". The gate is per channel and
        // applies to every fetch through this fetcher, batch or not. An engine that declares a
        // per-process ceiling (historically moli 1.1.28, #664) is sized per context, not 1.
        val gate = gateFor(channel, page)
        val started = System.currentTimeMillis()
        val waitedMillis = acquireSlot(gate, page)
        try {
            val response = scopedFetcher(scope, channel, page).fetchContentDeferred(page)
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
     * queued behind an engine page ceiling (e.g. a single-page-per-process engine) would look
     * hung to the swarm stale-task reaper and be failed with a timeout.  The producer registers a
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
     * an engine declaring one page per process with 4 contexts admits 4 pages, not 1 — the same
     * shape Chrome would run. (moli declared that in 1.1.28; 1.1.32 serves the requested tabs per
     * context again, so it declares no ceiling today — see the plan doc §16.)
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
        (resolvedValue(page.conf, BROWSER_CONTEXT_NUMBER)
            ?: resolvedValue(page.conf, PRIVACY_CONTEXT_NUMBER))
            ?.toIntOrNull()?.takeIf { it > 0 } ?: 1

    /**
     * The engine's declared **whole-engine** page-concurrency ceiling, or [UNLIMITED] when the
     * engine declares none — a resolver without evidence must not be throttled. No first-party
     * engine declares one today; an engine that limits each process declares
     * [BrowserBinaryResolver.maxConcurrentPagesPerContext] instead and is sized by [pageLoadLimit].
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
    internal fun channelOverrideFor(page: WebPage): String? = requestedChannel(page.conf)

    private fun requestedChannel(conf: ImmutableConfig): String? {
        val requested = resolvedValue(conf, BROWSER_CHANNEL)
            ?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val own = ownChannel()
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
     * The component set serving [page], or `null` when the shared one can serve it.
     *
     * A page needs its own component set when it names another engine (the historical channel
     * override) **or** when its session asks for a different browser shape than the shared pool
     * was built with. The shared pool is created from the server configuration and ignores the
     * session: a swarm session asking for `4 contexts x 8 tabs` on the default Chrome channel
     * used to be served by the shared permanent context (1 process x 8 tabs), so the requested
     * shape never existed at runtime even though `swarm create` reported it.
     */
    internal fun poolScopeFor(page: WebPage): String? = scopeKeyFor(page.conf)

    /**
     * The channel-scoped pool key for [conf] — a task config with its session fallback, or a
     * session config directly — or `null` when the shared pool serves it.
     *
     * Session close uses this to find the pool a closing session created; it uses the same
     * resolution [poolScopeFor] uses for pages, so the key matches the one the pool was keyed by.
     */
    fun scopeKeyFor(conf: ImmutableConfig): String? {
        val requested = requestedChannel(conf)
        val channel = requested ?: ownChannel()
        val shape = normalizedPoolShape { key -> resolvedValue(conf, key) }
        if (requested == null) {
            // An attached session drives the browser it was bound to (the WebDriver bean lives
            // in the session config); it never launches from this fetcher, so its shape must not
            // build an extra component set.
            val launchPolicy = resolvedValue(conf, BROWSER_LAUNCH_POLICY)?.trim()
            if (launchPolicy == BROWSER_LAUNCH_POLICY_ATTACHED) {
                return null
            }
            if (shape == sharedPoolShape) {
                return null
            }
        }
        return buildScopeKey(channel, shape)
    }

    /**
     * Every live, healthy browser this fetcher owns, paired with the channel it was built for.
     *
     * An engine that allows one process per profile (moli) cannot start a second browser on a
     * profile another Browser4-managed browser already holds, so a caller that needs a browser
     * on an engine + permanent profile has to *share* the running one instead of launching a
     * duplicate. The channel comes from the scope key for channel-scoped sets and from this
     * fetcher's own engine for the shared set.
     */
    fun liveChannelBrowsers(): List<Pair<String, Browser>> {
        val found = mutableListOf<Pair<String, Browser>>()
        this.browserManager.browsers.values.forEach { found += ownChannel() to it }
        channelFetchers.forEach { (scope, fetcher) ->
            val channel = scope.substringAfter("channel=", "").substringBefore('|').trim()
            if (channel.isEmpty()) return@forEach
            fetcher.browserManager.browsers.values.forEach { found += channel to it }
        }
        return found.filter { (_, browser) ->
            runCatching { browser.healthy().isOK }.getOrDefault(false)
        }
    }

    /**
     * Health of the channel-scoped browser pool this session uses, or `null` when it rides the
     * shared pool or no scoped pool has been created yet (a fresh/lazy session).
     *
     * A scoped pool with no browsers yet is healthy (they launch lazily); otherwise every
     * browser in the pool must pass [ai.platon.pulsar.api.Browser.healthy]. Swarm sessions run
     * their tasks in the privacy-context pool and have no `boundBrowser` on the agentic
     * session, so `swarm create` uses this to detect a pool whose browsers were killed
     * externally instead of silently reusing dead browsers.
     */
    fun isSessionPoolHealthy(sessionConf: ImmutableConfig): Boolean? {
        val scope = scopeKeyFor(sessionConf)
        val fetcher = if (scope == null) this else channelFetchers[scope] ?: return null
        val browsers = fetcher.browserManager.browsers.values
        if (browsers.isEmpty()) {
            return true
        }
        return browsers.all { runCatching { it.healthy().isOK }.getOrDefault(false) }
    }

    /**
     * Closes and forgets the channel-scoped component set for [scope], if one exists.
     *
     * Called when the last session using a session-specific pool closes: the fetcher's own
     * [close] only runs with the application context, so a closed swarm/agent session used to
     * leave its whole browser tree (Chrome contexts or moli processes) resident for the process
     * lifetime. Returns true when a component set was found and handed to close.
     */
    fun closeScope(scope: String): Boolean {
        val fetcher = channelFetchers.remove(scope) ?: return false
        logger.info("Closing channel-scoped browser components | scope={}", scope)
        return runCatching { fetcher.close() }
            .onFailure { logger.warn("Failed to close channel-scoped browser components | scope={} | {}", scope, it.message) }
            .isSuccess
    }

    /**
     * The pool shape the session behind [page] asks for, with task and session layer overrides
     * resolved before any JVM-wide system property can shadow them.
     */
    internal fun sessionPoolShape(page: WebPage): Map<String, String?> {
        return normalizedPoolShape { key -> resolvedValue(page.conf, key) }
    }

    private fun sessionConfOf(page: WebPage): ImmutableConfig? =
        (page.conf as? VolatileConfig)?.fallbackConfig

    /**
     * The value of [key] with the layering the task config actually expresses, **without**
     * letting a JVM-wide system property shadow the session layer: task's own volatile layer,
     * then the session's own volatile layer, then the regular fallback chain.
     */
    private fun resolvedValue(pageConf: ImmutableConfig, key: String): String? {
        ownLayerValue(pageConf, key)?.let { return it }
        val sessionConf = (pageConf as? VolatileConfig)?.fallbackConfig
        ownLayerValue(sessionConf, key)?.let { return it }
        return sessionConf?.get(key) ?: pageConf.get(key)
    }

    private fun ownLayerValue(conf: ImmutableConfig?, key: String): String? {
        if (conf == null) return null
        val props = conf.unbox()
        val name = key.trim()
        val variants = linkedSetOf(
            name,
            PropertyNameStyle.toDotSeparatedKebabCase(name),
            PropertyNameStyle.toUpperUnderscoreCase(name),
            PropertyNameStyle.kebabToCamelCase(name),
        )
        return variants.firstNotNullOfOrNull { props.getVolatile(it) }
    }

    private fun ownChannel(): String =
        conf.get(BROWSER_CHANNEL)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CHANNEL

    internal fun buildScopeKey(channel: String, shape: Map<String, String?>): String =
        (listOf("channel=$channel") + SESSION_POOL_KEYS.map { key -> "$key=${shape[key] ?: ""}" })
            .joinToString("|")

    /**
     * The fetcher owning [channel]'s browser components, created on first use.
     *
     * Its config is the **caller's session config** with only the channel overridden, not a copy
     * of the server config: the session's clamped concurrency (`browser.max.open.tabs`,
     * `browser.context.number`) and profile mode have to reach the channel pool, otherwise the
     * pool is built with the server defaults (one permanent context, eight tabs) and a
     * multi-context session runs in a single browser process — for an engine that only sustains
     * one page per process that means blank pages (moli 1.1.28, issue #664; moli 1.1.32 serves
     * the requested tabs per context again, see the plan doc §16).
     */
    internal fun channelFetcher(channel: String, page: WebPage): PrivacyManagedBrowserFetcher {
        return scopedFetcher(buildScopeKey(channel, sessionPoolShape(page)), channel, page)
    }

    private fun scopedFetcher(
        scope: String,
        channel: String,
        page: WebPage,
    ): PrivacyManagedBrowserFetcher {
        check(!closed) { "ChannelAwareBrowserFetcher is closed; refusing to create components for channel '$channel'" }
        return channelFetchers.computeIfAbsent(scope) {
            logger.info("Creating channel-scoped browser components | channel={} | scope={}", channel, scope)
            DefaultPrivacyManagedBrowserFetcher(channelConfFor(channel, page.conf))
        }
    }

    /**
     * The conf a channel-scoped component set is built from: the session config with only the
     * channel overridden.
     *
     * `pageConf.toMutableConfig()` / `MutableConfig(sessionConf)` alone is **not** enough: the
     * copy constructor delegates to `MultiSourceProperties(props)`, which only keeps the
     * `loadDefaults` flag — every in-memory value and the whole fallback chain (task -> session
     * -> server config -> system properties) are dropped. The pool then read the server
     * defaults (`browser.profile.mode` unset -> one permanent context, `browser.max.open.tabs`
     * -> 8), so a four-context swarm ran every page of four contexts in **one** browser process;
     * for moli that is exactly the multi-tab single-process shape that answers empty pages
     * (#664), and the contexts never became processes. Server-side engine keys such as
     * `moli.block-private-networks` were lost the same way, so a server property never reached
     * `MoliBinaryResolver.buildCdpStartCommand`.
     *
     * The channel conf is therefore a volatile layer **over the session config chain**: every
     * key resolves exactly as it did on the task (session overrides and server config included),
     * while the channel and the pool keys are pinned in the top layer. Pool keys follow the task
     * config's real layering (task own layer → session own layer → fallback chain), so a per-load
     * override wins over the session and a JVM-wide system property cannot shadow an explicit
     * session value.
     */
    internal fun channelConfFor(channel: String, pageConf: ImmutableConfig): MutableConfig {
        // A task conf is a volatile layer; the session config sits behind it as `fallbackConfig`.
        val sessionConf = (pageConf as? VolatileConfig)?.fallbackConfig
        val channelConf = VolatileConfig(sessionConf ?: pageConf)
        channelConf.environment = pageConf.environment
        channelConf.set(BROWSER_CHANNEL, channel)
        SESSION_POOL_KEYS.forEach { key ->
            resolvedValue(pageConf, key)?.let { channelConf.set(key, it) }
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
            BROWSER_CONTEXT_DIR,
            BROWSER_CONTEXT_NUMBER,
            PRIVACY_CONTEXT_NUMBER,
            BROWSER_MAX_OPEN_TABS,
            BROWSER_DISPLAY_MODE,
            BROWSER_LAUNCH_POLICY,
        )

        fun normalizedPoolShape(read: (String) -> String?): Map<String, String?> =
            SESSION_POOL_KEYS.associateWith { key ->
                val value = read(key)?.trim()?.takeIf { it.isNotEmpty() }
                if (key == BROWSER_PROFILE_MODE) value?.uppercase() ?: "DEFAULT" else value
            }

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
