package ai.platon.pulsar.rest.config

import ai.platon.pulsar.rest.mcp.controller.MCPToolController
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationContext
import org.springframework.context.event.ContextRefreshedEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pre-warms critical beans in a background thread after the server is
 * accepting connections.
 *
 * Without this, [spring.main.lazy-initialization=true] defers ALL bean
 * creation to first request — making the first CLI command (~2s after
 * startup) pay the full creation cost.  By eagerly touching the MCP
 * dispatch chain in the background, the first real request usually
 * finds the beans already warmed.
 *
 * Warm-up runs on a daemon thread so it never blocks shutdown; failures
 * are logged but do not affect the application — the beans will just be
 * created lazily on first use instead.
 *
 * The warm-up is kicked off at [ContextRefreshedEvent], not at
 * `ApplicationReadyEvent`: the controller chain costs ~1 s, and starting it at
 * ready meant it ran exactly when the CLI's readiness probe arrived, so the
 * probe blocked on it.  Starting at refresh-complete overlaps it with plugin
 * wiring and the remaining `ApplicationRunner`s, so more of that second is
 * hidden behind work the server has to do anyway.
 */
@Component
class StartupWarmer(
    private val applicationContext: ApplicationContext,
) {
    private val logger = LoggerFactory.getLogger(StartupWarmer::class.java)

    /** `ContextRefreshedEvent` can fire more than once; warm up once per process. */
    private val started = AtomicBoolean(false)

    /**
     * The bean chain from HTTP request → MCP dispatch → session → browser,
     * in dependency order so Spring resolves each chain before the next.
     *
     * The controller is resolved **by type** on purpose: its bean name keeps
     * the acronym (`MCPToolController`), so the historical `"mcpToolController"`
     * lookup never matched and the warm-up silently did nothing on every boot
     * (cold start paid the full lazy-initialization cost).  The other two beans
     * are declared by name in [CommandServiceConfig] / the SDK context
     * auto-configuration, where a name lookup is the stable handle.
     *
     * The fetch/protocol layer is intentionally NOT warmed: the
     * "Protocol not found (1600)" race it used to guard against is fixed
     * inside [ai.platon.pulsar.skeleton.workflow.protocol.ProtocolFactory]
     * via idempotent, thread-safe lazy registration, so those beans can
     * stay lazy.
     *
     * Crawl ([crawlService]) and swarm ([swarmService]) infrastructure are
     * also NOT warmed: they are non-primary scenarios with heavy
     * initialization (browser pools, worker pools), and their first request
     * can tolerate the lazy-creation cost.  They fall back to plain lazy
     * initialization on first use.
     */
    private val warmupTargets: List<Pair<String, () -> Any>> = listOf(
        // REST layer
        "MCPToolController" to { applicationContext.getBean(MCPToolController::class.java) },
        // Session infrastructure
        "sessionManager" to { applicationContext.getBean("sessionManager") },
        // Agentic context (H2 DB init, etc.)
        "agenticContext" to { applicationContext.getBean("agenticContext") },
    )

    /**
     * Logs the context-refresh-to-ready window once, which is what the CLI's
     * readiness probe waits for.  Paired with the `Started ... in Ns` line and
     * the `PluginManager` runner timing, it splits the probe wait into
     * "Spring refresh", "runner" and "ready listeners".
     */
    @EventListener(ApplicationReadyEvent::class)
    fun logReadyWindow() {
        val startupDate = applicationContext.startupDate
        if (startupDate > 0) {
            logger.info("Application ready {} ms after context startup began", System.currentTimeMillis() - startupDate)
        }
    }

    @EventListener(ContextRefreshedEvent::class)
    fun warmUpInBackground() {
        if (!started.compareAndSet(false, true)) {
            return
        }
        CompletableFuture.runAsync {
            logger.info("Background warm-up started ({} beans)", warmupTargets.size)
            val start = System.currentTimeMillis()
            var warmed = 0
            val timings = mutableListOf<String>()
            for ((name, warm) in warmupTargets) {
                val beanStart = System.currentTimeMillis()
                try {
                    // Touching the bean forces creation of the lazy proxy
                    warm()
                    warmed++
                } catch (e: Exception) {
                    logger.warn(
                        "Warm-up: failed to initialize '{}' — {} (will be created lazily on first use)",
                        name, e.message
                    )
                }
                timings += "$name ${System.currentTimeMillis() - beanStart}ms"
            }
            val elapsed = System.currentTimeMillis() - start
            val summary = "Background warm-up complete: $warmed / ${warmupTargets.size} beans " +
                "in ${elapsed}ms (${timings.joinToString(", ")})"
            if (warmed < warmupTargets.size) {
                // Without this branch a failed warm-up is invisible: every bean
                // still resolves lazily on first use, nothing errors, and only
                // the cold-start latency silently comes back.
                logger.warn(summary)
            } else {
                logger.info(summary)
            }
        }.exceptionally { ex ->
            logger.error("Background warm-up failed: {}", ex.message, ex)
            null
        }
    }
}
