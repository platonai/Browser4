package ai.platon.pulsar.protocol.browser.lightpanda

import ai.platon.pulsar.api.model.DevToolsConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pure-message tests for the lightpanda CDP bridge: session tagging and the reflection bridge
 * that reaches the base library's `internal` transport classes.
 */
class LightpandaCdpConnectionTest {

    @Test
    @DisplayName("injectSessionId tags a command and keeps its payload intact")
    fun injectSessionIdTagsCommand() {
        val tagged = injectSessionId(
            """{"id":1000000001,"method":"Runtime.evaluate","params":{"expression":"1+1"}}""",
            "SID-1",
        )

        val node = com.fasterxml.jackson.databind.ObjectMapper().readTree(tagged)
        assertEquals("SID-1", node.get("sessionId").asText())
        assertEquals(1000000001L, node.get("id").asLong())
        assertEquals("Runtime.evaluate", node.get("method").asText())
        assertEquals("1+1", node.get("params").get("expression").asText())
    }

    @Test
    @DisplayName("injectSessionId leaves non-JSON payloads untouched")
    fun injectSessionIdLeavesNonJsonUntouched() {
        assertEquals("not-json", injectSessionId("not-json", "SID-1"))
    }

    @Test
    @DisplayName("sessionIdOf reads the session tag and ignores browser-level messages")
    fun sessionIdOfReadsSessionTag() {
        assertEquals("SID-7", sessionIdOf("""{"id":1,"sessionId":"SID-7","result":{}}"""))
        assertNull(sessionIdOf("""{"id":1,"result":{}}"""))
        assertNull(sessionIdOf("not-json"))
    }

    @Test
    @DisplayName("BaseChromeBridge can build a WebSocket transport from pulsar-browser")
    fun bridgeBuildsTransport() {
        val transport = BaseChromeBridge.newTransport()
        assertNotNull(transport)
        assertTrue(!transport.isOpen, "A fresh transport must not report itself open")
    }

    @Test
    @DisplayName("BaseChromeBridge can build a devtools session over caller-supplied transports")
    fun bridgeBuildsDevTools() {
        val browserTransport = BaseChromeBridge.newTransport()
        val pageTransport = BaseChromeBridge.newTransport()
        val devTools = BaseChromeBridge.newChromeDevTools(
            browserTransport, pageTransport, DevToolsConfig(),
        )
        assertNotNull(devTools, "The base devtools session must accept the two transports")
    }
}
