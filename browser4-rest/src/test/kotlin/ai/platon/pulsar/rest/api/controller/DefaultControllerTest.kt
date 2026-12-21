package ai.platon.pulsar.rest.api.controller

import ai.platon.pulsar.skeleton.session.PulsarSession
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.http.HttpStatus

class DefaultControllerTest {

    private fun mockRequest(queryString: String? = null): HttpServletRequest {
        return Mockito.mock(HttpServletRequest::class.java).apply {
            Mockito.`when`(this.queryString).thenReturn(queryString)
        }
    }

    @Test
    @DisplayName("root returns a real HTTP 302 redirect to the agent.html page")
    fun rootRedirectsToAgentHtmlPage() {
        val session = Mockito.mock(PulsarSession::class.java)
        val controller = DefaultController(session)

        val response = controller.root(mockRequest())

        assertEquals(HttpStatus.FOUND, response.statusCode)
        assertEquals("/agent.html", response.headers.location?.path)
        assertNull(response.headers.location?.query)
        assertNull(response.body)
    }

    @Test
    @DisplayName("root forwards query string to the agent.html redirect target")
    fun rootPreservesQueryString() {
        val session = Mockito.mock(PulsarSession::class.java)
        val controller = DefaultController(session)

        val response = controller.root(mockRequest("session=abc&task=xyz"))

        assertEquals(HttpStatus.FOUND, response.statusCode)
        assertEquals("/agent.html", response.headers.location?.path)
        assertEquals("session=abc&task=xyz", response.headers.location?.query)
    }

    @Test
    @DisplayName("statusPanel returns a real HTTP 302 redirect to the status.html page")
    fun statusPanelRedirectsToStatusHtmlPage() {
        val session = Mockito.mock(PulsarSession::class.java)
        val controller = DefaultController(session)

        val response = controller.statusPanel()

        assertEquals(HttpStatus.FOUND, response.statusCode)
        assertEquals("/status.html", response.headers.location?.path)
        // The legacy broken behavior returned the literal body "redirect:/status.html";
        // a redirect must have no body.
        assertNull(response.body)
    }

    @Test
    @DisplayName("agentConsole returns a real HTTP 302 redirect to the agent.html page")
    fun agentConsoleRedirectsToAgentHtmlPage() {
        val session = Mockito.mock(PulsarSession::class.java)
        val controller = DefaultController(session)

        val response = controller.agentConsole(mockRequest())

        assertEquals(HttpStatus.FOUND, response.statusCode)
        assertEquals("/agent.html", response.headers.location?.path)
        assertNull(response.body)
    }

    @Test
    @DisplayName("agentConsole forwards query string to the agent.html redirect target")
    fun agentConsolePreservesQueryString() {
        val session = Mockito.mock(PulsarSession::class.java)
        val controller = DefaultController(session)

        val response = controller.agentConsole(mockRequest("session=abc"))

        assertEquals(HttpStatus.FOUND, response.statusCode)
        assertEquals("/agent.html", response.headers.location?.path)
        assertEquals("session=abc", response.headers.location?.query)
    }

    @Test
    @DisplayName("showcasePage returns a real HTTP 302 redirect to the showcase.html page")
    fun showcasePageRedirectsToShowcaseHtmlPage() {
        val session = Mockito.mock(PulsarSession::class.java)
        val controller = DefaultController(session)

        val response = controller.showcasePage(mockRequest())

        assertEquals(HttpStatus.FOUND, response.statusCode)
        assertEquals("/showcase.html", response.headers.location?.path)
        assertNull(response.body)
    }

    @Test
    @DisplayName("showcasePage forwards query string to the showcase.html redirect target")
    fun showcasePagePreservesQueryString() {
        val session = Mockito.mock(PulsarSession::class.java)
        val controller = DefaultController(session)

        val response = controller.showcasePage(mockRequest("cat=web"))

        assertEquals(HttpStatus.FOUND, response.statusCode)
        assertEquals("/showcase.html", response.headers.location?.path)
        assertEquals("cat=web", response.headers.location?.query)
    }
}
