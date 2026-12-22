package ai.platon.pulsar.browser.compat.patch.moli

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pure-message tests for the moli runtime routing: only a runtime-dependent `Runtime.evaluate`
 * without a `contextId` may be routed into the isolated world, and the document/injection
 * notifications must be recognized exactly.
 */
class MoliRuntimeInjectionPatchTest {

    private val mapper = ObjectMapper()

    @Test
    @DisplayName("a contextId-less evaluate that dereferences the runtime is routed")
    fun routesRuntimeDependentEvaluateWithoutContext() {
        val command = """{"id":7,"method":"Runtime.evaluate","params":{"expression":""" +
            """"__pulsar_utils__.waitForReady(5)","returnByValue":true}}"""

        assertTrue(MoliRuntimeInjectionPatch.needsWorldRouting(command))
    }

    @Test
    @DisplayName("an evaluate that already carries a contextId is left alone")
    fun keepsEvaluateWithContext() {
        val command = """{"id":7,"method":"Runtime.evaluate","params":{"expression":""" +
            """"typeof(__pulsar_utils__)","contextId":2,"returnByValue":true}}"""

        assertFalse(MoliRuntimeInjectionPatch.needsWorldRouting(command))
    }

    @Test
    @DisplayName("an evaluate without any runtime symbol is left alone")
    fun keepsUnrelatedEvaluate() {
        val command = """{"id":7,"method":"Runtime.evaluate","params":{"expression":"1+1"}}"""

        assertFalse(MoliRuntimeInjectionPatch.needsWorldRouting(command))
    }

    @Test
    @DisplayName("routing adds the contextId and preserves the rest of the frame")
    fun addsContextId() {
        val command = """{"id":7,"method":"Runtime.evaluate","params":{"expression":""" +
            """"__pulsar_utils__.waitForReady(5)","returnByValue":true}}"""

        val routed = mapper.readTree(MoliRuntimeInjectionPatch.withContextId(command, 4))

        assertEquals(7, routed.path("id").asInt())
        assertEquals("Runtime.evaluate", routed.path("method").asText())
        assertEquals(4, routed.path("params").path("contextId").asInt())
        assertEquals(
            "__pulsar_utils__.waitForReady(5)",
            routed.path("params").path("expression").asText()
        )
        assertTrue(routed.path("params").path("returnByValue").asBoolean())
    }

    @Test
    @DisplayName("the injection is recognized from its isolated-world evaluate")
    fun recognizesRuntimeInjection() {
        val command = """{"id":9,"method":"Runtime.evaluate","params":{"expression":""" +
            """"(function(){ window.__browser4_runtime__ = {}; __pulsar_utils__ = {}; })()",""" +
            """"contextId":2}}"""

        assertEquals(
            "(function(){ window.__browser4_runtime__ = {}; __pulsar_utils__ = {}; })()",
            MoliRuntimeInjectionPatch.runtimeScriptOf(command)
        )
    }

    @Test
    @DisplayName("a main-world evaluate is not mistaken for an injection script")
    fun ignoresMainWorldEvaluate() {
        val command = """{"id":9,"method":"Runtime.evaluate","params":{"expression":""" +
            """"typeof(__pulsar_utils__)"}}"""

        assertNull(MoliRuntimeInjectionPatch.runtimeScriptOf(command))
    }

    @Test
    @DisplayName("only a main-frame navigation starts a new document")
    fun detectsMainFrameNavigation() {
        val mainFrame = """{"method":"Page.frameNavigated","params":{"frame":""" +
            """{"id":"A","url":"http://localhost/ec/dp/B0A000001"}}}"""
        val subFrame = """{"method":"Page.frameNavigated","params":{"frame":""" +
            """{"id":"B","parentId":"A","url":"http://localhost/frame"}}}"""

        assertTrue(MoliRuntimeInjectionPatch.startsNewDocument(mainFrame))
        assertFalse(MoliRuntimeInjectionPatch.startsNewDocument(subFrame))
    }

    @Test
    @DisplayName("the isolated world id is read from the runtime replies")
    fun readsRuntimeReplies() {
        val frameTree = """{"id":1,"result":{"frameTree":{"frame":{"id":"A","url":"about:blank"}}}}"""
        val created = """{"id":2,"result":{"executionContextId":6}}"""
        val rejected = """{"id":2,"error":{"code":-32000,"message":"frame not found"}}"""
        val ready = """{"id":3,"result":{"result":{"type":"string","value":"function"}}}"""
        val missing = """{"id":3,"result":{"result":{"type":"string","value":"undefined"}}}"""
        val thrown = """{"id":3,"result":{"result":{"type":"object"},""" +
            """"exceptionDetails":{"text":"ReferenceError"}}}"""

        assertEquals("A", MoliRuntimeInjectionPatch.mainFrameIdOfFrameTree(frameTree))
        assertEquals(6, MoliRuntimeInjectionPatch.contextIdOfCreateWorldReply(created))
        assertNull(MoliRuntimeInjectionPatch.contextIdOfCreateWorldReply(rejected))
        assertEquals("function", MoliRuntimeInjectionPatch.valueOfEvaluateReply(ready))
        assertEquals("undefined", MoliRuntimeInjectionPatch.valueOfEvaluateReply(missing))
        assertNull(MoliRuntimeInjectionPatch.valueOfEvaluateReply(thrown))
    }
}
