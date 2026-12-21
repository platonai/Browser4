package ai.platon.pulsar.agentic.context

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Identifies the agent run a tool call belongs to.
 *
 * The channel-selection gate used to be a single field on the shared
 * [ai.platon.pulsar.agentic.tools.AgentToolManager]. A task runner and any other
 * tool-loop user (a future chat-with-tools driver, an external dispatcher) sharing the
 * same companion agent could then see each other's gate. The token travels with the
 * run's coroutine context into [ai.platon.pulsar.agentic.inference.chat.AgentToolCallLoop]
 * and from there into `AgentToolManager.execute`, which resolves the state by token.
 *
 * It is deliberately not serialized and never reaches the model.
 */
class ChannelRunToken(val runId: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ChannelRunToken>
}
