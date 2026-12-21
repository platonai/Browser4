package ai.platon.pulsar.agentic.agents

import dev.langchain4j.agent.tool.ToolExecutionRequest
import dev.langchain4j.data.message.AiMessage
import dev.langchain4j.data.message.SystemMessage
import dev.langchain4j.data.message.ToolExecutionResultMessage
import dev.langchain4j.data.message.UserMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Tests for [carryRoundConversation], the outer loop's hand-back of one round's
 * conversation. The arithmetic must survive a rewriting (compacting) inner loop,
 * which is what used to silently drop the round's own tool results and throw the
 * checkpoint away.
 */
@DisplayName("carryRoundConversation")
class CarryRoundConversationTest {

    private val system = SystemMessage.from("system")
    private val user = UserMessage.from("do it")
    private val goal = UserMessage.from("goal: finish")

    private fun toolCall(id: String) = AiMessage.from(
        "calling",
        listOf(
            ToolExecutionRequest.builder().id(id).name("coding.read").arguments("{}").build()
        )
    )

    @Test
    @DisplayName("an append-only round grows the durable list by exactly what the loop produced")
    fun appendOnlyRoundAppendsTheProducedTail() {
        val request = listOf(system, user, goal)
        val ai = toolCall("c1")
        val result = ToolExecutionResultMessage.from("c1", "coding.read", "ok")

        val carried = carryRoundConversation(
            durable = listOf(system, user),
            requestMessages = request,
            produced = request + ai + result,
            volatileMessages = listOf(goal),
            rewritten = false,
        )

        assertEquals(4, carried.size, carried.joinToString { it.javaClass.simpleName })
        assertTrue(carried[0] === system && carried[1] === user, "the durable prefix must be kept")
        assertTrue(carried[2] === ai && carried[3] === result, "exactly the produced tail must be appended")
    }

    @Test
    @DisplayName("a rewritten round is adopted wholesale so the checkpoint and the round's results survive")
    fun rewrittenRoundIsAdoptedWholesale() {
        val checkpoint = UserMessage.from("<compacted-summary>folded earlier rounds</compacted-summary>")
        val oldAi = toolCall("c0")
        val oldResult = ToolExecutionResultMessage.from("c0", "coding.read", "old")
        val ai = toolCall("c1")
        val result = ToolExecutionResultMessage.from("c1", "coding.read", "fresh result")
        // The compacted list is SHORTER than the request list it was given: the old
        // append-by-size arithmetic addressed it with a stale offset and kept neither
        // the checkpoint nor the round's own result.
        val produced = listOf(system, user, checkpoint, ai, result)
        val request = listOf(system, user, goal) + oldAi + oldResult + ai + result

        val carried = carryRoundConversation(
            durable = listOf(system, user) + oldAi + oldResult,
            requestMessages = request,
            produced = produced,
            volatileMessages = listOf(goal),
            rewritten = true,
        )

        assertEquals(5, carried.size, carried.joinToString { it.javaClass.simpleName })
        assertTrue(carried.any { it === checkpoint }, "the checkpoint must be kept")
        assertTrue(
            carried.any { it === ai } && carried.any { it === result },
            "this round's own tool call and result must be kept",
        )
        assertFalse(carried.any { it === goal }, "the request-only decoration must be dropped")
    }

    @Test
    @DisplayName("request-only decorations are removed by identity, not by text")
    fun volatileMessagesAreRemovedByIdentity() {
        // A durable message whose text equals the decoration's must survive: only the
        // decoration instance is dropped.
        val sameText = UserMessage.from("goal: finish")
        val volatileGoal = UserMessage.from("goal: finish")
        val produced = listOf(system, sameText, volatileGoal)

        val carried = carryRoundConversation(
            durable = listOf(system, sameText),
            requestMessages = listOf(system, sameText, volatileGoal),
            produced = produced,
            volatileMessages = listOf(volatileGoal),
            rewritten = true,
        )

        assertTrue(carried.any { it === sameText }, "an equal-text durable message must not be removed")
        assertFalse(carried.any { it === volatileGoal }, "the request-only decoration must be removed")
    }
}
