package ai.platon.pulsar.swarm.config

import ai.platon.pulsar.agentic.tools.advanced.crawl.SwarmFacade
import ai.platon.pulsar.agentic.tools.advanced.crawl.SwarmSessionProvider
import ai.platon.pulsar.agentic.tools.builtin.ToolExecutor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.NoSuchBeanDefinitionException
import org.springframework.context.ApplicationContext
import org.springframework.mock.env.MockEnvironment

/**
 * Wiring tests for the swarm plugin's auto-configuration.
 *
 * These cover the layer that decides whether the plugin is usable at all: the
 * two documented timeout knobs, and the two mount points (`ToolMount` and
 * `SwarmFacadeMount`). Both mounts swallow a bean-creation failure by design, so
 * without these tests a broken plugin would only surface as a misleading
 * "Swarm not installed" at request time.
 */
@Tag("Unit")
@Tag("Fast")
class SwarmAutoConfigurationTest {

    /** The configuration tests never touch the session; the provider fails loudly if they do. */
    private fun provider() = SwarmSessionProvider {
        throw UnsupportedOperationException("The configuration tests never touch the session")
    }

    private fun configuration(context: ApplicationContext) = SwarmAutoConfiguration(context)

    @Test
    @DisplayName("swarmService binds the documented timeout overrides")
    fun swarmServiceBindsTimeoutOverrides() {
        val environment = MockEnvironment()
            .withProperty("swarm.task-stale-timeout-seconds", "45")
            .withProperty("swarm.queue-stall-timeout-seconds", "900")
        val service = configuration(Mockito.mock(ApplicationContext::class.java))
            .swarmService(provider(), environment)

        try {
            assertEquals(45L, service.staleTaskTimeoutSeconds)
            assertEquals(900L, service.queueStallTimeoutSeconds)
        } finally {
            service.shutdown()
        }
    }

    @Test
    @DisplayName("swarmService keeps the defaults when nothing is configured")
    fun swarmServiceKeepsDefaultTimeouts() {
        val service = configuration(Mockito.mock(ApplicationContext::class.java))
            .swarmService(provider(), MockEnvironment())

        try {
            assertEquals(120L, service.staleTaskTimeoutSeconds)
            assertEquals(600L, service.queueStallTimeoutSeconds)
            assertEquals(43200, service.taskTtlMinutes)
        } finally {
            service.shutdown()
        }
    }

    @Test
    @DisplayName("swarmToolExecutor creates the MCP tool executor for the service")
    fun swarmToolExecutorCreatesTheExecutor() {
        val context = Mockito.mock(ApplicationContext::class.java)
        val service = configuration(context).swarmService(provider(), MockEnvironment())

        try {
            val executor = configuration(context).swarmToolExecutor(service)
            assertEquals("swarm", executor.domain)
        } finally {
            service.shutdown()
        }
    }

    @Test
    @DisplayName("getToolExecutors returns the mounted executor")
    fun getToolExecutorsReturnsTheMountedExecutor() {
        val context = Mockito.mock(ApplicationContext::class.java)
        val executor = Mockito.mock(ToolExecutor::class.java)
        Mockito.`when`(context.getBean("swarmToolExecutor")).thenReturn(executor)

        assertEquals(listOf(executor), configuration(context).getToolExecutors())
    }

    @Test
    @DisplayName("getToolExecutors degrades to an empty list when the bean is missing")
    fun getToolExecutorsDegradesWhenTheBeanIsMissing() {
        val context = Mockito.mock(ApplicationContext::class.java)
        Mockito.`when`(context.getBean("swarmToolExecutor"))
            .thenThrow(NoSuchBeanDefinitionException("swarmToolExecutor"))

        assertTrue(
            configuration(context).getToolExecutors().isEmpty(),
            "a bean-creation failure must not throw out of the mount point"
        )
    }

    @Test
    @DisplayName("getSwarmFacade returns the mounted facade")
    fun getSwarmFacadeReturnsTheMountedFacade() {
        val context = Mockito.mock(ApplicationContext::class.java)
        val facade = Mockito.mock(SwarmFacade::class.java)
        Mockito.`when`(context.getBean("swarmService")).thenReturn(facade)

        assertSame(facade, configuration(context).getSwarmFacade())
    }

    @Test
    @DisplayName("getSwarmFacade reports null when the bean is missing")
    fun getSwarmFacadeReportsNullWhenTheBeanIsMissing() {
        val context = Mockito.mock(ApplicationContext::class.java)
        Mockito.`when`(context.getBean("swarmService"))
            .thenThrow(NoSuchBeanDefinitionException("swarmService"))

        assertNull(
            configuration(context).getSwarmFacade(),
            "a missing bean must degrade to null so the controller reports 503"
        )
    }
}