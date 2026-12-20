package ai.platon.pulsar.rest.mcp.controller

import ai.platon.browser4.common.B4Constants.SWARM_SESSION_ID
import ai.platon.pulsar.agentic.AgenticSession
import ai.platon.pulsar.rest.session.PulsarSessionManager
import ai.platon.pulsar.rest.session.ManagedSession
import ai.platon.pulsar.rest.session.SessionKind
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import jakarta.servlet.http.HttpServletResponse
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.http.HttpStatus

class MCPToolControllerOpenSessionTest {

    private val agenticSession: AgenticSession = Mockito.mock(AgenticSession::class.java)

    @Test
    fun openSessionForwardsSequentialProfileModeCapabilities() {
        runBlocking {
            val sessionManager = Mockito.mock(PulsarSessionManager::class.java)
            val response = Mockito.mock(HttpServletResponse::class.java)
            val managedSession = Mockito.mock(ManagedSession::class.java)
            val controller = MCPToolController(sessionManager)
            val request = MCPToolCallRequest(
                tool = "open_session",
                arguments = mapOf(
                    "capabilities" to mapOf(
                        "profileMode" to "SEQUENTIAL",
                    )
                )
            )

            Mockito.`when`(managedSession.sessionId).thenReturn("sequential-session-id")
            Mockito.`when`(sessionManager.getOrCreateSession(mapOf("profileMode" to "SEQUENTIAL")))
                .thenReturn(managedSession)

            val result = controller.callTool(request, response)

            assertEquals(HttpStatus.OK, result.statusCode)
            Mockito.verify(sessionManager).getOrCreateSession(mapOf("profileMode" to "SEQUENTIAL"))

            val payload = pulsarObjectMapper().readTree(result.body!!.content.single().text)
            assertTrue(
                payload.path("concurrency").isMissingNode,
                "an ordinary session must not report swarm limits: $payload"
            )
        }
    }

    @Test
    fun openSessionReportsTheSwarmSessionsEffectiveConcurrency() {
        runBlocking {
            val sessionManager = Mockito.mock(PulsarSessionManager::class.java)
            val response = Mockito.mock(HttpServletResponse::class.java)
            val managedSession = Mockito.mock(ManagedSession::class.java)
            val controller = MCPToolController(sessionManager)
            val request = MCPToolCallRequest(
                tool = "open_session",
                arguments = mapOf(
                    "capabilities" to mapOf(
                        "sessionId" to "SWARM",
                        "channel" to "moli",
                        "maxOpenTabs" to "6",
                        "maxBrowserContexts" to "2",
                    )
                )
            )

            Mockito.`when`(managedSession.sessionId).thenReturn("swarm-id")
            Mockito.`when`(managedSession.kind).thenReturn(SessionKind.SWARM)
            // The response must report what the manager actually recorded, not what the caller
            // asked for, so the two maps are deliberately different (6x2 requested, 4x1 recorded).
            // A recorded shape differing from the request is what a clamp looks like; it is not a
            // claim that moli still clamps — moli 1.1.32 declares no page ceiling and passes the
            // requested shape through (plan doc §16/§17). The manager is mocked here, so no
            // resolver is consulted and the channel string carries no behaviour.
            Mockito.`when`(managedSession.capabilities).thenReturn(
                mapOf("channel" to "moli", "maxOpenTabs" to "4", "maxBrowserContexts" to "1")
            )
            Mockito.`when`(sessionManager.getOrCreateSession(Mockito.anyMap()))
                .thenReturn(managedSession)

            val result = controller.callTool(request, response)

            assertEquals(HttpStatus.OK, result.statusCode)
            val payload = pulsarObjectMapper().readTree(result.body!!.content.single().text)
            assertEquals("swarm-id", payload.path("sessionId").asText())
            val concurrency = payload.path("concurrency")
            assertEquals("moli", concurrency.path("channel").asText())
            assertEquals("4", concurrency.path("maxOpenTabs").asText())
            assertEquals("1", concurrency.path("maxBrowserContexts").asText())
            assertFalse(
                payload.path("reused").asBoolean(true),
                "a freshly created session must not be reported as reused: $payload"
            )
        }
    }

    @Test
    fun openSessionReportsAReusedSwarmSession() {
        runBlocking {
            val sessionManager = Mockito.mock(PulsarSessionManager::class.java)
            val response = Mockito.mock(HttpServletResponse::class.java)
            val managedSession = Mockito.mock(ManagedSession::class.java)
            val controller = MCPToolController(sessionManager)
            val request = MCPToolCallRequest(
                tool = "open_session",
                arguments = mapOf(
                    "capabilities" to mapOf(
                        "sessionId" to "SWARM",
                        "channel" to "chrome",
                        "maxOpenTabs" to "8",
                        "maxBrowserContexts" to "4",
                    )
                )
            )

            Mockito.`when`(managedSession.sessionId).thenReturn("swarm-id")
            Mockito.`when`(managedSession.kind).thenReturn(SessionKind.SWARM)
            Mockito.`when`(managedSession.agenticSession).thenReturn(agenticSession)
            Mockito.`when`(managedSession.capabilities).thenReturn(
                mapOf("channel" to "chrome", "maxOpenTabs" to "8", "maxBrowserContexts" to "4")
            )
            // The live session instance survives the call — that is what "reused" means, and
            // it is the cause the CLI must name when the shape differs (issue #678).
            Mockito.`when`(sessionManager.getSession(SWARM_SESSION_ID)).thenReturn(managedSession)
            Mockito.`when`(sessionManager.getOrCreateSession(Mockito.anyMap()))
                .thenReturn(managedSession)

            val result = controller.callTool(request, response)

            assertEquals(HttpStatus.OK, result.statusCode)
            val payload = pulsarObjectMapper().readTree(result.body!!.content.single().text)
            assertTrue(payload.path("reused").asBoolean(false), "expected reused=true: $payload")
            // The cap is reported only when the engine declares one; the CLI reads a missing
            // field as "no declared cap" and must not invent one (issue #678).
            val cap = payload.path("engineMaxConcurrentPages")
            assertTrue(
                cap.isMissingNode || cap.isNull || cap.isIntegralNumber,
                "engineMaxConcurrentPages must be a number or absent: $payload"
            )
        }
    }
}

