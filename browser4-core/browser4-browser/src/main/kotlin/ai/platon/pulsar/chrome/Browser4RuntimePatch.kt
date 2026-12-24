package ai.platon.pulsar.chrome

import ai.platon.pulsar.common.ResourceLoader

/**
 * Browser4-side patch for the isolated-world text-node visual-information (`tvN`)
 * calculation.
 *
 * The base library pinned by Browser4 predates the text-node box fix: its
 * `feature_calculator.js` drops every `tvN` and has no Range measurement. Until a
 * base release carrying the fix is available, Browser4 appends
 * [TEXT_NODE_FEATURE_RESOURCE] inside the injected isolated-world runtime IIFE
 * (before `return __browser4_runtime__;`) so the patch shares the base runtime's
 * lexical scope and can patch `__pulsar_NodeFeatureCalculator` in place.
 *
 * When the injected runtime already contains the native fix (the base's
 * `storeTextNodeRect` implementation), the patch is not applied, so upgrading the
 * base library needs no Browser4 change.
 */
internal object Browser4RuntimePatch {

    /** The Browser4-owned patch script, distinct from every base JS resource. */
    internal const val TEXT_NODE_FEATURE_RESOURCE = "js/browser4-text-node-feature.js"

    /** The closing statement of the base `IsolatedWorldManager.injectRuntime` wrapper. */
    internal const val RUNTIME_END_MARKER = "return __browser4_runtime__;"

    /** Present only in a base runtime that already implements the text-node fix. */
    internal const val NATIVE_FEATURE_MARKER = "storeTextNodeRect"

    private val defaultScript: String by lazy {
        ResourceLoader.readAllLinesNoFilter(TEXT_NODE_FEATURE_RESOURCE).joinToString("\n")
    }

    /** The packaged patch script, or an empty string when the resource is missing. */
    internal fun script(): String = defaultScript

    /**
     * Insert [patchScript] into the isolated-world runtime injection [expression]
     * when the base runtime predates the text-node fix.
     *
     * Expressions that are not the runtime injection (no [RUNTIME_END_MARKER]) and
     * runtimes that already carry the native fix ([NATIVE_FEATURE_MARKER]) are
     * returned unchanged.
     */
    internal fun apply(expression: String, patchScript: String = defaultScript): String {
        if (!expression.contains(RUNTIME_END_MARKER)) {
            return expression
        }
        if (expression.contains(NATIVE_FEATURE_MARKER)) {
            return expression
        }
        if (patchScript.isBlank()) {
            throw IllegalStateException(
                "The text-node feature patch resource $TEXT_NODE_FEATURE_RESOURCE is missing or empty"
            )
        }
        val index = expression.lastIndexOf(RUNTIME_END_MARKER)
        if (index < 0) {
            return expression
        }
        return buildString(expression.length + patchScript.length + 2) {
            append(expression, 0, index)
            append('\n')
            append(patchScript)
            append('\n')
            append(expression, index, expression.length)
        }
    }
}
