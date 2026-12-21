package ai.platon.pulsar.rest.config

import ai.platon.pulsar.agentic.tools.ToolMount
import ai.platon.pulsar.agentic.tools.builtin.ToolExecutor
import ai.platon.pulsar.rest.mcp.controller.SessionToolExecutor
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order

/**
 * Registers [SessionToolExecutor] (`open_session`, `close_session`,
 * `attach_browser`, …) through [ToolMount], so both MCP channels advertise and
 * can execute the session lifecycle tools.
 *
 * They used to be inline branches of the private dispatcher, which made them
 * invisible to the standard MCP server — it only knows executors. Mounting them
 * puts their specs in the shared tool catalog; the executor itself delegates to
 * the dispatcher's handlers, so the two channels answer a lifecycle call with the
 * same verified payload.
 *
 * Wired first (`@Order`) because `GET /mcp/ready` — the CLI's cold-start gate —
 * reports ready only once this domain is registered.  The mounts that would
 * otherwise come first create expensive lazy beans (`AgentMemory`, image proxy
 * detection) in their `getToolExecutors()`, so leaving them ahead of this one
 * put that work between Spring being up and the CLI being allowed to talk.
 * The mount declares no event handlers, so moving it does not reorder any
 * handler chain.
 */
@Configuration
@Order(Ordered.HIGHEST_PRECEDENCE)
class SessionToolMountConfiguration : ToolMount {

    @Bean
    fun sessionToolExecutor(): SessionToolExecutor = SessionToolExecutor()

    override fun getToolExecutors(): List<ToolExecutor> = listOf(sessionToolExecutor())
}
