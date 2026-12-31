package ai.platon.pulsar.boot.plugin

import ai.platon.pulsar.agentic.tools.CustomToolRegistry
import ai.platon.pulsar.agentic.tools.ToolMount
import ai.platon.pulsar.agentic.tools.advanced.crawl.SwarmFacadeMount
import ai.platon.pulsar.agentic.tools.advanced.crawl.SwarmFacadeRegistry
import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.protocol.browser.emulator.BrowserResponseHandler
import ai.platon.pulsar.protocol.browser.emulator.util.PageSnifferMount
import ai.platon.pulsar.skeleton.event.PulsarEventBus
import ai.platon.pulsar.skeleton.plugin.BrowseEventMount
import ai.platon.pulsar.skeleton.plugin.Browser4Plugin
import ai.platon.pulsar.skeleton.plugin.CrawlEventMount
import ai.platon.pulsar.skeleton.plugin.LoadEventMount
import ai.platon.pulsar.skeleton.plugin.PageFormatContributorMount
import ai.platon.pulsar.skeleton.plugin.PageSummaryAlgorithmMount
import ai.platon.pulsar.skeleton.plugin.PluginManifest
import ai.platon.pulsar.skeleton.plugin.PluginMount
import ai.platon.pulsar.skeleton.workflow.format.PageFormatContributorRegistry
import ai.platon.pulsar.skeleton.workflow.parse.html.PageSummaryAlgorithmRegistry
import jakarta.annotation.PreDestroy
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.context.ApplicationContext
import org.springframework.core.annotation.AnnotationAwareOrderComparator
import java.nio.file.Path
import java.util.jar.JarFile

/**
 * Discovers and activates all plugins after the Spring context is fully initialized.
 *
 * Runs as an [ApplicationRunner] after the application context is refreshed.
 * It scans for beans that implement [PluginMount] sub-interfaces and wires them
 * into the appropriate integration points.
 *
 * ## Mount point wiring (28 event hooks across 3 phases)
 *
 * - [LoadEventMount] → `PulsarEventBus.pageEventHandlers.loadEventHandlers` (9 hooks)
 * - [BrowseEventMount] → `PulsarEventBus.pageEventHandlers.browseEventHandlers` (16 hooks)
 * - [CrawlEventMount] → `PulsarEventBus.pageEventHandlers.crawlEventHandlers` (2 hooks)
 * - [ToolMount] → [CustomToolRegistry]
 * - [SwarmFacadeMount] → [SwarmFacadeRegistry]
 * - [PageSnifferMount] → `BrowserResponseHandler.pageCategorySniffer`
 * - [PageSummaryAlgorithmMount] → [PageSummaryAlgorithmRegistry]
 * - [PageFormatContributorMount] → [PageFormatContributorRegistry]
 */
class PluginManager(
    private val applicationContext: ApplicationContext,
) : ApplicationRunner {

    private val logger = getLogger(PluginManager::class)
    private val plugins = mutableListOf<Browser4Plugin>()
    private val loadPolicy = PluginLoadPolicy.fromEnvironment(applicationContext.environment)

    /**
     * Manifest per code-source location, resolved once per boot.
     *
     * Every mount from the same plugin JAR asks for the same manifest, and each
     * lookup opened (and parsed) the JAR again — 14 mounts over 2 JARs used to
     * mean 14 `JarFile` opens on the startup path.  Keyed by the location's
     * string form: `URL.equals` may resolve hosts, while the location here is
     * always a local `file:` code source.
     */
    private val manifestCache = mutableMapOf<String, PluginManifest?>()

    override fun run(args: ApplicationArguments) {
        logger.info("--- PluginManager: scanning for plugins ---")
        val startedAt = System.nanoTime()

        // Discover all PluginMount beans (includes all sub-interfaces).
        // Stable sort by @Order: a mount that gates readiness (the REST session
        // domain behind `GET /mcp/ready`) can then be wired before the mounts
        // whose `getToolExecutors()` creates expensive lazy beans (`AgentMemory`,
        // image proxy detection).  Mounts without @Order keep bean-map order.
        val mountBeans = applicationContext.getBeansOfType(PluginMount::class.java)
        val orderedMounts = mountBeans.entries.sortedWith(
            compareBy(AnnotationAwareOrderComparator.INSTANCE) { it.value }
        )
        logger.info("Found {} PluginMount bean(s)", orderedMounts.size)

        if (orderedMounts.isNotEmpty()) {
            orderedMounts.forEach { (name, mount) ->
                logger.info("  - {} : {}", name, mount.javaClass.simpleName)
            }
            wireAllMounts(orderedMounts.map { it.value })
        }

        // Apply the configured default summary algorithm AFTER all mounts are
        // wired, so plugin-contributed ids are already registered.
        applyConfiguredDefaultSummaryAlgorithm()

        // Scan + wiring; the plugin `onStartup` loop below is the remainder.
        val wiringMs = (System.nanoTime() - startedAt) / 1_000_000

        // Discover and initialize Browser4Plugin beans
        val pluginBeans = applicationContext.getBeansOfType(Browser4Plugin::class.java)
        logger.info("Found {} Browser4Plugin bean(s)", pluginBeans.size)

        pluginBeans.values.forEach { plugin ->
            if (!loadPolicy.isEnabled(plugin.manifest)) {
                logger.info(
                    "  - Skipping disabled plugin '{}': {}",
                    plugin.manifest.name, loadPolicy.disabledReason(plugin.manifest)
                )
                return@forEach
            }

            // Defense in depth for plugins on the main classpath (bundled
            // plugins bypass PluginClasspathEnhancer): refuse beans whose
            // declared SDK is newer than the host.
            when (val verdict = PluginCompatibility.check(plugin.manifest)) {
                is PluginCompatibility.Blocked -> {
                    logger.error(
                        "  - Skipping incompatible plugin '{}': {}",
                        plugin.manifest.name, verdict.reason
                    )
                    return@forEach
                }
                is PluginCompatibility.Warn -> logger.warn(
                    "  - Plugin '{}' compatibility warning: {}",
                    plugin.manifest.name, verdict.reason
                )
                is PluginCompatibility.Compatible -> Unit
            }

            plugins.add(plugin)
            logger.info("  - {} v{} (sdk {})", plugin.manifest.name, plugin.manifest.version, plugin.manifest.sdkVersion)
            plugin.onStartup()
        }

        if (mountBeans.isEmpty() && pluginBeans.isEmpty()) {
            logger.info("No plugins detected.")
        }

        val totalMs = (System.nanoTime() - startedAt) / 1_000_000
        logger.info(
            "--- PluginManager: scan complete in {} ms ({} mounts, {} plugins) ---",
            totalMs, orderedMounts.size, plugins.size
        )
        // The runner is the last thing before `ApplicationReady`, so this is the
        // window the CLI's readiness probe still waits on: split scan from wiring
        // and plugin start-up so a regression in either is visible per boot.
        logger.info(
            "--- PluginManager: wiring {} ms, plugin startup {} ms, runner {} ms ---",
            wiringMs, totalMs - wiringMs, totalMs
        )
    }

    @PreDestroy
    fun shutdown() {
        plugins.forEach { plugin ->
            try {
                plugin.onShutdown()
            } catch (e: Exception) {
                logger.warn("Error during plugin shutdown: {}", plugin.manifest.name, e)
            }
        }
    }

    // ---- Wiring ----

    private fun wireAllMounts(mounts: List<PluginMount>) {
        // Ensure the global bus exists BEFORE wiring: it is lazily created with
        // default (empty) chains, so the default handlers stay behavior-neutral
        // while plugin mounts added below actually fire at the emulator's hook
        // points. Without this, every event-phase mount was silently skipped.
        val pageHandlers = PulsarEventBus.ensurePageEventHandlers()

        for (mount in mounts) {
            val manifest = pluginManifestOf(mount)
            if (manifest != null && !loadPolicy.isEnabled(manifest)) {
                logger.info(
                    "  - Skipping mounts from disabled plugin '{}': {}",
                    manifest.name, loadPolicy.disabledReason(manifest)
                )
                continue
            }

            // Same defense in depth as the Browser4Plugin bean loop below:
            // bundled plugins bypass PluginClasspathEnhancer, so refuse mounts
            // whose declared SDK is newer than the host.
            if (manifest != null) {
                when (val verdict = PluginCompatibility.check(manifest)) {
                    is PluginCompatibility.Blocked -> {
                        logger.error(
                            "  - Skipping mounts from incompatible plugin '{}': {}",
                            manifest.name, verdict.reason
                        )
                        continue
                    }
                    is PluginCompatibility.Warn -> logger.warn(
                        "  - Mounts from plugin '{}' with compatibility warning: {}",
                        manifest.name, verdict.reason
                    )
                    is PluginCompatibility.Compatible -> Unit
                }
            }

            // Use independent `if` checks rather than a `when` expression so that
            // beans implementing multiple mount interfaces (e.g. BrowseEventMount
            // AND ToolMount) are wired into every matching integration point.
            // A `when { }` block short-circuits on the first match, which silently
            // skips downstream mounts like ToolMount for beans that also implement
            // BrowseEventMount (e.g. ImageAutoConfiguration, CaptchaAutoConfiguration).

            // --- Event-phase mounts ---
            if (mount is LoadEventMount) {
                try {
                    mount.configureLoadHandlers(pageHandlers.loadEventHandlers)
                    logger.info("  + Configured load event handlers")
                } catch (e: Exception) {
                    logger.warn("  ! Failed to configure load event handlers: {}", e.message)
                }
            }

            if (mount is BrowseEventMount) {
                try {
                    mount.configureBrowseHandlers(pageHandlers.browseEventHandlers)
                    logger.info("  + Configured browse event handlers")
                } catch (e: Exception) {
                    logger.warn("  ! Failed to configure browse event handlers: {}", e.message)
                }
            }

            if (mount is CrawlEventMount) {
                try {
                    mount.configureCrawlHandlers(pageHandlers.crawlEventHandlers)
                    logger.info("  + Configured crawl event handlers")
                } catch (e: Exception) {
                    logger.warn("  ! Failed to configure crawl event handlers: {}", e.message)
                }
            }

            // --- Tool mount ---
            if (mount is ToolMount) {
                wireToolMount(mount)
            }

            // --- Swarm facade mount ---
            if (mount is SwarmFacadeMount) {
                val facade = mount.getSwarmFacade()
                if (facade != null) {
                    SwarmFacadeRegistry.instance.register(facade)
                    logger.info("  + Registered swarm facade: {}", facade.javaClass.simpleName)
                }
            }

            // --- Page sniffer mount ---
            if (mount is PageSnifferMount) {
                wirePageSnifferMount(mount)
            }

            // --- Page summary algorithm mount ---
            if (mount is PageSummaryAlgorithmMount) {
                wirePageSummaryAlgorithmMount(mount)
            }

            // --- Page format contributor mount ---
            if (mount is PageFormatContributorMount) {
                wirePageFormatContributorMount(mount)
            }
        }
    }

    private fun wireToolMount(mount: ToolMount) {
        mount.getToolExecutors().forEach { executor ->
            try {
                if (CustomToolRegistry.instance.contains(executor.domain)) {
                    // The registry is process-wide, but a JVM can host more than one
                    // application context over its lifetime (Spring's test context cache, a
                    // second Boot application started inside a test).  Keeping the first
                    // executor means every later context keeps calling the services of a
                    // context that has already been closed: the 2026-12-29..31 nightlies had
                    // the htmlsnapshot executor built on the first test context answering
                    // every X-SQL read with "GenericWebApplicationContext@... has been closed
                    // already", while driver-only calls through the same executor still
                    // worked.  The newest context owns the domain.
                    CustomToolRegistry.instance.unregister(executor.domain)
                    logger.info(
                        "  ~ Replacing tool executor for domain '{}' (registered by an earlier context)",
                        executor.domain
                    )
                }
                CustomToolRegistry.instance.register(executor)
                logger.info("  + Registered tool executor for domain '{}'", executor.domain)
            } catch (e: Exception) {
                logger.warn("  ! Failed to register tool executor for domain '{}': {}",
                    executor.domain, e.message)
            }
        }
    }

    private fun wirePageSnifferMount(mount: PageSnifferMount) {
        try {
            val responseHandler = applicationContext.getBean(BrowserResponseHandler::class.java)
            mount.getPageSniffers().forEach { sniffer ->
                responseHandler.pageCategorySniffer.addLast(sniffer)
                logger.info("  + Registered page category sniffer: {}", sniffer.javaClass.simpleName)
            }
        } catch (e: Exception) {
            logger.warn("  ! Failed to register page sniffers: {}", e.message)
        }
    }

    private fun wirePageSummaryAlgorithmMount(mount: PageSummaryAlgorithmMount) {
        mount.getPageSummaryAlgorithms().forEach { algorithm ->
            try {
                val registered = PageSummaryAlgorithmRegistry.instance.register(algorithm)
                if (registered) {
                    logger.info("  + Registered page summary algorithm: '{}'", algorithm.id)
                }
            } catch (e: Exception) {
                logger.warn(
                    "  ! Failed to register page summary algorithm '{}': {}",
                    runCatching { algorithm.id }.getOrDefault("<invalid>"), e.message
                )
            }
        }
    }

    /**
     * Registers the page-output formats a plugin contributes.
     *
     * One bad contributor must not abort startup, and it must not take the
     * plugin's other formats down with it, so each registration is guarded
     * separately — [PageFormatContributorRegistry.register] rejects an invalid
     * or reserved id by throwing. A duplicate id is not an error: the registry
     * keeps the first registration and logs the skip.
     */
    private fun wirePageFormatContributorMount(mount: PageFormatContributorMount) {
        mount.getPageFormatContributors().forEach { contributor ->
            try {
                val registered = PageFormatContributorRegistry.instance.register(contributor)
                if (registered) {
                    logger.info("  + Registered page format contributor: '{}'", contributor.id)
                }
            } catch (e: Exception) {
                logger.warn(
                    "  ! Failed to register page format contributor '{}': {}",
                    runCatching { contributor.id }.getOrDefault("<invalid>"), e.message
                )
            }
        }
    }

    /**
     * Applies the configured default summary algorithm
     * (`browser4.htmlsnapshot.summary.algorithm`) to the registry. Called after
     * all plugin mounts are wired so plugin-contributed ids can be selected.
     * An unregistered configured id is kept: summary calls without an explicit
     * `algorithm` then fail fast with the list of available ids.
     */
    private fun applyConfiguredDefaultSummaryAlgorithm() {
        val configured = applicationContext.environment
            .getProperty(PageSummaryAlgorithmRegistry.CONFIG_KEY_DEFAULT_ALGORITHM)
            ?.trim()?.takeIf { it.isNotEmpty() } ?: return
        try {
            PageSummaryAlgorithmRegistry.instance.setDefaultId(configured)
        } catch (e: IllegalArgumentException) {
            logger.warn(
                "  ! Invalid value '{}' for {}: {}",
                configured, PageSummaryAlgorithmRegistry.CONFIG_KEY_DEFAULT_ALGORITHM, e.message
            )
        }
    }

    /**
     * Resolves the plugin manifest that declared the given bean, or null when
     * the bean comes from core (no plugin JAR code source). Works for both
     * classpath modes: `plugins/` jars loaded via [PluginClasspathEnhancer]
     * (URLClassLoader) and jars on the JVM classpath (bundle wildcard).
     */
    private fun pluginManifestOf(bean: Any): PluginManifest? {
        var clazz = bean.javaClass
        // Unwrap Spring CGLIB proxies (e.g. SwarmAutoConfiguration$$SpringCGLIB$$0)
        while (clazz.name.contains("\$\$SpringCGLIB\$\$") || clazz.name.contains("\$\$EnhancerBySpringCGLIB\$\$")) {
            clazz = clazz.superclass ?: return null
        }
        val location = clazz.protectionDomain?.codeSource?.location ?: return null
        val key = location.toString()
        if (manifestCache.containsKey(key)) {
            return manifestCache[key]
        }
        return manifestOfLocation(location).also { manifestCache[key] = it }
    }
}

/**
 * Resolves a [PluginManifest] from a class code-source [location], or null
 * when the location does not point at a readable plugin JAR.
 *
 * Code sources are not always JARs: in tests they are `target/classes`
 * directories, inside a Spring Boot fat jar they are nested-jar entries
 * (BOOT-INF/...), and some class loaders expose root/empty locations. Any
 * of those must yield null (the bean is core, not a plugin) instead of
 * crashing startup — `Path.getFileName()` is null for root/empty paths.
 */
internal fun manifestOfLocation(location: java.net.URL): PluginManifest? {
    val jarPath = runCatching { Path.of(location.toURI()) }.getOrNull() ?: return null
    val fileName = jarPath.fileName?.toString() ?: return null
    if (!fileName.endsWith(".jar")) {
        return null
    }
    return runCatching {
        JarFile(jarPath.toFile()).use { PluginManifest.fromJar(it) }
    }.getOrNull()
}
