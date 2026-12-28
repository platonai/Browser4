package ai.platon.pulsar.rest.api.controller

import ai.platon.pulsar.rest.mcp.controller.dto.MCPToolCallResponse
import ai.platon.pulsar.test.TestUrls
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.*
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.client.expectBody
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Real-browser verification of the post-navigation readiness contract: a navigation must
 * return once the document is *parsed*, not once every sub-resource has finished.
 *
 * Regression context: `waitForNavigationSettled` / `onDidNavigate` polled
 * `document.readyState` for `"complete"` only.  A pending sub-resource — an `<img>` whose
 * host is slow or unreachable — keeps readyState at `"loading"` for as long as the browser
 * lets it, so a single image added ~30 s (the poll timeout) to every navigation of the
 * fixture product pages, which fell back to a remote image service.
 * See `docs-dev/copilot/nonchromium-next-round-test-plan-2026-12-25.md` §7.4.
 *
 * The fixture ([TestUrls.MOCK_PENDING_SUBRESOURCE_URL]) is an ordinary page whose only
 * sub-resource is held open by the mock server for 30 s, so `document.readyState` can
 * never become `"complete"` while this test runs.
 */
@Tag("E2ETest")
class NavigationReadinessE2ETest : RestAPITestBase() {

    companion object {
        const val PROFILE_MODE = "SEQUENTIAL"

        /** The old readiness check burned the full 30 s poll; a parsed document needs seconds. */
        const val NAVIGATION_BUDGET_MS = 10_000L
    }

    private val objectMapper = ObjectMapper()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, false)

    private val createdSessions = mutableListOf<String>()

    @AfterEach
    fun cleanUp() {
        try {
            createdSessions.forEach { sessionId ->
                try { callTool("close_session", mapOf("sessionId" to sessionId)) } catch (_: Exception) { }
            }
        } catch (_: Exception) {
            // best-effort cleanup
        }
        createdSessions.clear()
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun callTool(tool: String, arguments: Map<String, Any?> = emptyMap()): MCPToolCallResponse {
        val request = mapOf("tool" to tool, "arguments" to arguments)
        val body = client.post().uri("/mcp/call-tool")
            .contentType(MediaType.APPLICATION_JSON)
            .body(request)
            .exchange()
            .expectStatus().is2xxSuccessful
            .expectBody<String>()
            .returnResult()
            .responseBody!!

        val tree = objectMapper.readTree(body)
        if (tree is ObjectNode && (tree.get("isError") == null || tree.get("isError").isNull)) {
            tree.put("isError", false)
        }
        return objectMapper.treeToValue(tree, MCPToolCallResponse::class.java)
    }

    private fun textContent(response: MCPToolCallResponse): String =
        response.content.firstOrNull()?.text.orEmpty()

    private fun assertNotError(response: MCPToolCallResponse) {
        assertFalse(
            response.isError,
            "Expected successful MCP response but got: ${textContent(response)}"
        )
    }

    private fun openSession(): String {
        val response = callTool(
            "open_session",
            mapOf(
                "capabilities" to mapOf(
                    "sessionId" to "navigation-readiness-test",
                    "profileMode" to PROFILE_MODE,
                    "interactLevel" to "FASTEST"
                )
            )
        )
        assertNotError(response)
        val sessionId = objectMapper.readTree(textContent(response)).path("sessionId").asText()
        assertTrue(sessionId.isNotBlank(), "open_session must return a non-blank sessionId")
        createdSessions.add(sessionId)
        return sessionId
    }

    private fun evaluate(sessionId: String, expression: String): String {
        val result = callTool(
            "browser_evaluate",
            mapOf("sessionId" to sessionId, "expression" to expression)
        )
        assertNotError(result)
        return textContent(result).trim()
    }

    // =========================================================================
    // Readiness
    // =========================================================================

    @Test
    @DisplayName("navigate returns on a parsed document while a sub-resource is still pending")
    fun navigateDoesNotWaitForPendingSubresource() {
        val sessionId = openSession()

        // Warm the browser up with an ordinary fixture page first: the session launches the
        // browser lazily on its first navigation, and that launch (~4-6 s measured) must not
        // be counted against the readiness budget below.
        val warmUp = callTool(
            "browser_navigate",
            mapOf("sessionId" to sessionId, "url" to TestUrls.MOCK_NEWS_URL)
        )
        assertNotError(warmUp)

        val startedAt = System.currentTimeMillis()
        val response = callTool(
            "browser_navigate",
            mapOf("sessionId" to sessionId, "url" to TestUrls.MOCK_PENDING_SUBRESOURCE_URL)
        )
        val elapsed = System.currentTimeMillis() - startedAt
        assertNotError(response)

        assertTrue(
            elapsed < NAVIGATION_BUDGET_MS,
            "navigate must return once the document is parsed, not once sub-resources finish; " +
                "took $elapsed ms (budget $NAVIGATION_BUDGET_MS ms)"
        )

        // The DOM is usable even though the document is still loading its image.
        assertTrue(
            evaluate(sessionId, "document.title").contains("Navigation Readiness Fixture"),
            "The parsed document must be readable right after navigate returns"
        )
        assertTrue(
            evaluate(sessionId, "document.getElementById('fixture-marker') ? 'yes' : 'no'") == "yes",
            "The body of the parsed document must be reachable"
        )

        // Proves the fixture really holds the page open: without the fix this navigation
        // would have waited for "complete" and burned the whole poll timeout.
        val readyState = evaluate(sessionId, "document.readyState")
        assertTrue(
            readyState != "complete",
            "The fixture must keep a sub-resource pending for the whole test; " +
                "readyState was already 'complete', so nothing was exercised"
        )

        val imageComplete = evaluate(
            sessionId,
            "document.getElementById('pending-image').complete ? 'complete' : 'pending'"
        )
        assertTrue(
            imageComplete == "pending",
            "The pending image must not be loaded yet, otherwise the readiness check was not exercised"
        )
    }
}
