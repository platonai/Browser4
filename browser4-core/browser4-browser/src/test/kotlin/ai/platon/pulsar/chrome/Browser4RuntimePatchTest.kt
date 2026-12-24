package ai.platon.pulsar.chrome

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("Browser4RuntimePatch")
class Browser4RuntimePatchTest {

    private val oldRuntime = """
        // Browser4 Runtime v1.0.0
        (function() {
            'use strict';
            let __pulsar_NodeFeatureCalculator = function() {};
            return __browser4_runtime__;
        })();
    """.trimIndent()

    @Test
    @DisplayName("inserts the patch inside the runtime IIFE before its return")
    fun insertsPatchBeforeReturn() {
        val patched = Browser4RuntimePatch.apply(oldRuntime, "/* PATCH */")

        assertTrue(patched.contains("/* PATCH */"))
        assertTrue(patched.indexOf("/* PATCH */") < patched.indexOf(Browser4RuntimePatch.RUNTIME_END_MARKER))
        assertTrue(patched.contains("(function() {"))
    }

    @Test
    @DisplayName("leaves a runtime that already has the native tvN fix unchanged")
    fun skipsModernRuntime() {
        val modernRuntime = oldRuntime.replace(
            "let __pulsar_NodeFeatureCalculator = function() {};",
            "let __pulsar_NodeFeatureCalculator = function() {}; " +
                "__pulsar_NodeFeatureCalculator.prototype.storeTextNodeRect = function() {};"
        )

        assertSame(modernRuntime, Browser4RuntimePatch.apply(modernRuntime, "/* PATCH */"))
    }

    @Test
    @DisplayName("leaves non-runtime expressions unchanged")
    fun skipsNonRuntimeExpression() {
        val expression = "document.title"

        assertSame(expression, Browser4RuntimePatch.apply(expression, "/* PATCH */"))
    }

    @Test
    @DisplayName("rejects an empty patch when the runtime needs it")
    fun rejectsEmptyPatch() {
        val error = runCatching { Browser4RuntimePatch.apply(oldRuntime, "") }.exceptionOrNull()

        assertTrue(error is IllegalStateException, "expected IllegalStateException, got $error")
    }

    @Test
    @DisplayName("ships the packaged patch with the tvN contract markers")
    fun packagedPatchHasContractMarkers() {
        val patch = Browser4RuntimePatch.script()

        assertFalse(patch.isBlank())
        assertTrue(patch.contains("grantTextNodeRect"))
        assertTrue(patch.contains("storeTextNodeRect"))
        assertTrue(patch.contains("getTextNodeDocumentRect"))
        assertTrue(patch.contains("TEXT_NODE_RECT_MAX_PER_ELEMENT"))
        assertTrue(patch.contains("sanitizeTextNodeRect"))
        assertTrue(patch.contains("Number.isFinite"))
        assertEquals(emptyList<String>(), RuntimeScriptContract.validateTextNodeFeaturePatchContent(patch))
    }
}
