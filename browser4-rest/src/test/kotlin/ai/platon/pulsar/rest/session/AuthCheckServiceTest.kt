package ai.platon.pulsar.rest.session

import ai.platon.pulsar.agentic.AgenticSession
import ai.platon.pulsar.chrome.LoginCheckRequest
import ai.platon.pulsar.chrome.LoginVerdict
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.Mockito

@DisplayName("auth check service")
class AuthCheckServiceTest {

    private fun sessionWithoutBoundDriver(): Pair<ManagedSession, AgenticSession> {
        val agentic = Mockito.mock(AgenticSession::class.java)
        val session = Mockito.mock(ManagedSession::class.java)
        Mockito.`when`(session.agenticSession).thenReturn(agentic)
        Mockito.`when`(agentic.boundDriver).thenReturn(null)
        return session to agentic
    }

    @Test
    @DisplayName("a session without a bound browser answers unknown without launching one")
    fun noBoundDriverAnswersUnknownWithoutLaunching() {
        val (session, agentic) = sessionWithoutBoundDriver()
        val service = AuthCheckService({ session })

        val result = runBlocking {
            service.check("s-1", LoginCheckRequest("https://x.com/home"))
        }

        assertEquals(LoginVerdict.UNKNOWN, result.verdict)
        assertNull(result.level)
        assertTrue(result.levelsRun.isEmpty())
        assertTrue(result.notes.orEmpty().contains("no-browser-bound"))
        // The whole point of this path: do NOT call the lazy-launch accessor.
        Mockito.verify(agentic, Mockito.never()).getOrCreateBoundDriver()
    }

    @Test
    @DisplayName("an unknown session is an error, not a fabricated verdict")
    fun missingSessionIsAnError() {
        val service = AuthCheckService({ null })

        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                service.check("missing", LoginCheckRequest("https://x.com/home"))
            }
        }
        assertTrue(error.message.orEmpty().contains("Session not found"))
    }

    @Test
    @DisplayName("the cache identity separates two pages on the same host")
    fun cacheIdentityIncludesTheTargetUrl() {
        val home = LoginCheckRequest("https://x.com/home")
        val login = LoginCheckRequest("https://x.com/login")

        assertNotEquals(
            AuthCheckService.cacheKey("s-1", "driver-1", home),
            AuthCheckService.cacheKey("s-1", "driver-1", login),
        )
        assertEquals(
            AuthCheckService.cacheKey("s-1", "driver-1", home),
            AuthCheckService.cacheKey("s-1", "driver-1", LoginCheckRequest("https://x.com/home")),
        )
    }

    @Test
    @DisplayName("an invalid URL is rejected before any browser access")
    fun invalidUrlIsRejected() {
        val (session, _) = sessionWithoutBoundDriver()
        val service = AuthCheckService({ session })

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                service.check("s-1", LoginCheckRequest("x.com/home"))
            }
        }
    }
}
