package ai.platon.pulsar.rest.config

import ai.platon.pulsar.rest.mcp.controller.MCPToolController
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.timeout
import org.mockito.kotlin.argumentCaptor
import org.springframework.context.ApplicationContext

/**
 * Verifies [StartupWarmer] touches every bean on the critical path
 * from HTTP request → MCP dispatch → session → browser.
 *
 * These tests pin the exact warm-up targets so that CI catches a regression
 * when a bean is removed from the warmer (or added to the chain without
 * updating the warmer), which would reintroduce cold-start latency with
 * [spring.main.lazy-initialization=true].
 *
 * The controller is asserted as a **type** lookup: its bean name keeps the
 * acronym (`MCPToolController`), and the old `"mcpToolController"` name never
 * resolved — the warm-up silently warmed 2/3 beans on every boot while this
 * test stayed green (see issue #666).
 *
 * `protocolFactory` / `fetchComponent` are intentionally absent — the
 * "Protocol not found (1600)" race they were warming against is fixed inside
 * [ai.platon.pulsar.skeleton.workflow.protocol.ProtocolFactory] itself.
 *
 * Crawl ([crawlService]) and swarm ([swarmService]) are intentionally
 * absent too: they are non-primary scenarios with heavy initialization and
 * fall back to lazy creation on first use (see StartupWarmer KDoc).
 */
class StartupWarmerTest {

    /**
     * The name-based targets, in order.  Mirrors
     * [StartupWarmer.warmupTargets] minus the type-resolved controller.
     *
     * The list is duplicated here (rather than reading the private field)
     * so that the test fails when the field changes — the test is the
     * contract, and any change to the warm-up list must be deliberate.
     */
    private val expectedNamedWarmupBeans = listOf(
        "sessionManager",
        "agenticContext",
    )

    private fun mockContext(): ApplicationContext {
        val context = Mockito.mock(ApplicationContext::class.java)
        Mockito.`when`(context.getBean(MCPToolController::class.java))
            .thenReturn(Mockito.mock(MCPToolController::class.java))
        return context
    }

    @Test
    fun `warmUpInBackground warms every critical bean`() {
        val context = mockContext()
        val warmer = StartupWarmer(context)
        warmer.warmUpInBackground()

        // onReady() fires CompletableFuture.runAsync — use timeout() to
        // poll the mock's invocation log until the async warmup completes.
        Mockito.verify(context, timeout(3000).atLeastOnce())
            .getBean(MCPToolController::class.java)
        for (name in expectedNamedWarmupBeans) {
            Mockito.verify(context, timeout(3000).atLeastOnce()).getBean(name)
        }
    }

    @Test
    fun `warmUpInBackground warms the controller by type and the rest by name in order`() {
        val context = mockContext()
        val warmer = StartupWarmer(context)
        warmer.warmUpInBackground()

        Mockito.verify(context, timeout(3000).times(1))
            .getBean(MCPToolController::class.java)

        val captor = argumentCaptor<String>()
        Mockito.verify(context, timeout(3000).times(expectedNamedWarmupBeans.size))
            .getBean(captor.capture())

        assertEquals(expectedNamedWarmupBeans, captor.allValues,
            "Warm-up bean list or order changed — update the test AND the " +
            "StartupWarmer.warmupTargets list together, or cold-start " +
            "latency will return.")
    }

    @Test
    fun `warmUpInBackground warms only once per process`() {
        val context = mockContext()
        val warmer = StartupWarmer(context)

        // ContextRefreshedEvent can fire for more than one context; a second
        // warm-up would re-resolve and log a second summary per boot.
        warmer.warmUpInBackground()
        warmer.warmUpInBackground()

        Mockito.verify(context, timeout(3000).times(1))
            .getBean(MCPToolController::class.java)
    }

    @Test
    fun `warmUpInBackground continues warming after a bean fails`() {
        val context = mockContext()
        Mockito.`when`(context.getBean("agenticContext"))
            .thenThrow(RuntimeException("simulated lazy-init failure"))

        val warmer = StartupWarmer(context)
        warmer.warmUpInBackground() // must not throw synchronously

        // All targets must still be attempted — the warm-up must not
        // short-circuit on the first failure.
        Mockito.verify(context, timeout(3000).atLeastOnce())
            .getBean(MCPToolController::class.java)
        val captor = argumentCaptor<String>()
        Mockito.verify(context, timeout(3000).times(expectedNamedWarmupBeans.size))
            .getBean(captor.capture())

        // Verify every named bean was attempted (same set, order preserved).
        assertEquals(expectedNamedWarmupBeans, captor.allValues,
            "All beans must be attempted even when one fails; " +
            "missing attempts mean the warm-up loop short-circuited.")
    }
}
