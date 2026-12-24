package ai.platon.pulsar.chrome

import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.common.ResourceLoader
import ai.platon.pulsar.common.getLogger

/**
 * Guards the three injected scripts that jointly define the `vi` coordinate model.
 *
 * `vi` (and therefore every `interactiveElements[].box`, the X-SQL `box=` output
 * and the inspect layout buckets) is only document-absolute when all three
 * scripts come from the same base-library generation:
 *
 * - `js/dom_rect.js` provides `getDocumentRect` and no longer subtracts a cached
 *   `bodyRect` (`browser4-browser` vendors this file, so it can silently come
 *   from a different generation than the next two);
 * - `js/node_ops.js` calls `getDocumentRect` for `NodeOps.getRect`;
 * - `js/__pulsar_utils__.js` computes the data with the memory `_computeDone`
 *   flag (no `body[data-error]` guard, no forced scroll-to-top).
 *
 * A half-wired bundle does not fail on its own: the old pair simply reports
 * viewport coordinates (or body-relative ones) that look perfectly valid, and
 * every downstream consumer silently misplaces the pointer by `scrollY`. This
 * check turns that state into an explicit, actionable failure at driver
 * creation, before any coordinate is produced.
 *
 * Consistent **old** scripts are rejected too: a runtime whose scripts predate
 * the document model means a stale bundle is being used from a source tree that
 * expects the new contract, which is exactly the "rebuilt the source but ran an
 * old bundle" trap (see `docs-dev/copilot/20261109-mouse-pointer-issues-and-pitfalls.md` §12.5–§12.7).
 */
object RuntimeScriptContract {

    private val logger = getLogger(this)

    internal const val DOM_RECT_RESOURCE = "js/dom_rect.js"
    internal const val NODE_OPS_RESOURCE = "js/node_ops.js"
    internal const val UTILS_RESOURCE = "js/__pulsar_utils__.js"

    /**
     * Guarded page-world stealth payload shipped by `browser4-behavior-default`.
     * Optional on the classpath: a custom edition that replaces the default
     * provider may not include that module, in which case the provider owns its
     * own payload and this resource is absent.
     */
    internal const val STEALTH_RESOURCE = "js/browser4-stealth.js"

    /** Present only in the guarded page-world stealth payload. */
    internal const val STEALTH_GUARD = "if (navigator.webdriver === true) {"

    /** Present only in the document-coordinate generation. */
    internal const val DOCUMENT_MARKER = "getDocumentRect"

    /** Present only in the legacy, body-relative `dom_rect.js`. */
    internal const val LEGACY_DOM_RECT_MARKER = "bodyRect"

    /** The legacy `node_ops.js` measured with the viewport-only helper. */
    internal const val LEGACY_NODE_OPS_MARKER = "getClientRect"

    /** Present only in the generation that recomputes stale `vi` data. */
    internal const val LAYOUT_FRESHNESS_MARKER = "_computeDone"

    @Volatile
    private var verified = false

    /**
     * Verify the effective classpath resources once per JVM.
     *
     * When [settings] is provided, the effective isolated-world script
     * (`DualWorldScriptLoader.getIsolatedWorldJs`, after classpath resolution,
     * line filtering and external preload merging) is validated too, so the
     * contract covers what the base driver injects rather than only the raw
     * resource bodies. The effective page-world script is not checked here:
     * default editions suppress the base page-world baseline, and the guarded
     * payload is validated by [validateProviderStealthPayload].
     *
     * @throws IllegalStateException when the three scripts disagree or predate the
     *   document-coordinate model, or when the stealth payload/effective scripts
     *   fail their contract — the message names the mismatched file and the fix.
     */
    @JvmOverloads
    fun verify(settings: BrowserSettings? = null) {
        if (verified) {
            return
        }
        synchronized(this) {
            if (verified) {
                return
            }
            logResolvedSources()
            val problems = mutableListOf<String>()
            problems += validate(
                read(DOM_RECT_RESOURCE),
                read(NODE_OPS_RESOURCE),
                read(UTILS_RESOURCE)
            )
            problems += validateProviderStealthPayload()
            problems += validateTextNodeFeaturePatch()
            if (settings != null) {
                problems += validateEffectiveScripts(settings)
            }
            if (problems.isNotEmpty()) {
                throw IllegalStateException(
                    "The injected runtime scripts disagree on the `vi` coordinate model:\n" +
                        problems.joinToString("\n") { "  - $it" } + "\n" +
                        "Fix: align the runtime with the source tree — rebuild the bundle " +
                        "(`browser4-cli doctor --rebuild` or a CLI run with `--force-rebuild-bundle`) " +
                        "and make sure `browser4-base.version` provides the document-coordinate `js/dom_rect.js`."
                )
            }
            verified = true
            logger.info("Runtime scripts agree on the document coordinate model")
        }
    }

    /**
     * Log the source URL of every injected script once per JVM, so the
     * effective classpath winner (override JAR vs. `lib/` JAR) is visible in
     * the backend log instead of being inferred from JAR ordering.
     */
    private fun logResolvedSources() {
        listOf(DOM_RECT_RESOURCE, NODE_OPS_RESOURCE, UTILS_RESOURCE).forEach { resource ->
            val url = runCatching { ResourceLoader.getURLOrNull(resource) }.getOrNull()
            if (url == null) {
                logger.warn("Injected script {} is not on the runtime classpath", resource)
            } else {
                logger.info("Injected script {} <- {}", resource, url)
            }
        }
        val stealthUrl = runCatching { ResourceLoader.getURLOrNull(STEALTH_RESOURCE) }.getOrNull()
        if (stealthUrl != null) {
            logger.info("Injected script {} <- {}", STEALTH_RESOURCE, stealthUrl)
        }
        val patchUrl = runCatching {
            ResourceLoader.getURLOrNull(Browser4RuntimePatch.TEXT_NODE_FEATURE_RESOURCE)
        }.getOrNull()
        if (patchUrl != null) {
            logger.info("Injected script {} <- {}", Browser4RuntimePatch.TEXT_NODE_FEATURE_RESOURCE, patchUrl)
        }
    }

    /**
     * Validate Browser4's text-node feature patch shipped until the base library
     * carries the `tvN` fix. The patch is inserted into the isolated-world runtime
     * by [Browser4RuntimePatch], so a missing or truncated resource would leave the
     * pinned base runtime silently dropping every text-node box.
     */
    private fun validateTextNodeFeaturePatch(): List<String> {
        val patch = runCatching {
            ResourceLoader.readAllLinesNoFilter(Browser4RuntimePatch.TEXT_NODE_FEATURE_RESOURCE)
                .joinToString("\n")
        }.getOrNull().orEmpty()
        return validateTextNodeFeaturePatchContent(patch)
    }

    internal fun validateTextNodeFeaturePatchContent(patch: String): List<String> {
        if (patch.isBlank()) {
            return listOf(
                "${Browser4RuntimePatch.TEXT_NODE_FEATURE_RESOURCE} is missing from the runtime classpath"
            )
        }
        val problems = mutableListOf<String>()
        if (!patch.contains("grantTextNodeRect") || !patch.contains("storeTextNodeRect")) {
            problems += "${Browser4RuntimePatch.TEXT_NODE_FEATURE_RESOURCE} is missing the tvN " +
                "calculator patch (`grantTextNodeRect`/`storeTextNodeRect`)"
        }
        if (!patch.contains("getTextNodeDocumentRect")) {
            problems += "${Browser4RuntimePatch.TEXT_NODE_FEATURE_RESOURCE} is missing the Range " +
                "measurement helper (`getTextNodeDocumentRect`)"
        }
        if (!patch.contains("TEXT_NODE_RECT_MAX_PER_ELEMENT")) {
            problems += "${Browser4RuntimePatch.TEXT_NODE_FEATURE_RESOURCE} is missing the tvN " +
                "budget configuration defaults"
        }
        if (!patch.contains("sanitizeTextNodeRect") || !patch.contains("Number.isFinite")) {
            problems += "${Browser4RuntimePatch.TEXT_NODE_FEATURE_RESOURCE} is missing the tvN " +
                "outlier filtering (non-finite / non-positive / out-of-document boxes)"
        }
        return problems
    }

    /**
     * Validate the guarded stealth payload when the default behavior module is
     * present. A custom edition may ship its own provider/payload instead, in
     * which case the resource is absent and this check is skipped.
     */
    private fun validateProviderStealthPayload(): List<String> {
        val url = runCatching { ResourceLoader.getURLOrNull(STEALTH_RESOURCE) }.getOrNull()
        if (url == null) {
            return emptyList()
        }
        // The resource exists, so a blank body is a contract failure: the provider would
        // register an empty document-start script and page-level stealth would silently vanish.
        val payload = runCatching {
            ResourceLoader.readAllLinesNoFilter(STEALTH_RESOURCE).joinToString("\n")
        }.getOrNull().orEmpty()
        return validateStealth(payload)
    }

    /**
     * Validate the page-world stealth payload: it must be the guarded,
     * vendored bundle (not the unguarded base copy and not an empty file).
     */
    internal fun validateStealth(stealth: String): List<String> {
        if (stealth.isBlank()) {
            return listOf("$STEALTH_RESOURCE is missing from the runtime classpath")
        }
        val problems = mutableListOf<String>()
        if (!stealth.contains(STEALTH_GUARD)) {
            problems += "$STEALTH_RESOURCE is missing its webdriver guard " +
                "(`$STEALTH_GUARD`) — the unguarded base copy may be shadowing the vendored payload"
        }
        if (!stealth.contains("_utilsFns")) {
            problems += "$STEALTH_RESOURCE does not contain the vendored stealth bundle " +
                "(`_utilsFns` marker missing)"
        }
        return problems
    }

    /**
     * Validate the effective isolated-world script produced by the dual-world loader.
     *
     * Catches two failures the raw-resource checks cannot see: the loader's
     * `DEFAULT_LINE_FILTER` dropping required lines, and external preload
     * scripts (`browser/js/preload/...`) changing the injected output.
     */
    internal fun validateEffectiveScripts(settings: BrowserSettings): List<String> {
        val problems = mutableListOf<String>()

        val isolated = runCatching { settings.dualWorldScriptLoader.getIsolatedWorldJs(false) }
            .onFailure {
                problems += "Could not load the effective isolated-world script: ${it.message}"
            }
            .getOrNull()
        if (isolated != null) {
            if (isolated.isBlank()) {
                problems += "The effective isolated-world script is empty"
            } else {
                if (!isolated.contains(DOCUMENT_MARKER)) {
                    problems += "The effective isolated-world script is missing $DOCUMENT_MARKER " +
                        "(stale or filtered runtime scripts)"
                }
                if (!isolated.contains(LAYOUT_FRESHNESS_MARKER)) {
                    problems += "The effective isolated-world script is missing $LAYOUT_FRESHNESS_MARKER " +
                        "(stale or filtered runtime scripts)"
                }
            }
        }

        return problems
    }

    /**
     * The mismatches in one set of script bodies, each a message naming the
     * offending resource; empty when they agree.
     *
     * Pure and side-effect free so the failure modes can be tested without a
     * mixed classpath.
     */
    internal fun validate(domRect: String, nodeOps: String, utils: String): List<String> {
        val problems = mutableListOf<String>()

        if (domRect.isBlank()) {
            problems += "$DOM_RECT_RESOURCE is missing from the runtime classpath"
        }
        if (nodeOps.isBlank()) {
            problems += "$NODE_OPS_RESOURCE is missing from the runtime classpath"
        }
        if (utils.isBlank()) {
            problems += "$UTILS_RESOURCE is missing from the runtime classpath"
        }
        if (problems.isNotEmpty()) {
            return problems
        }

        val domRectDocumentSpace = domRect.contains(DOCUMENT_MARKER)
        if (!domRectDocumentSpace && !domRect.contains(LEGACY_DOM_RECT_MARKER)) {
            return listOf(
                "$DOM_RECT_RESOURCE declares neither $DOCUMENT_MARKER nor $LEGACY_DOM_RECT_MARKER — " +
                    "it is not a dom_rect.js this runtime understands"
            )
        }

        val nodeOpsDocumentSpace = nodeOps.contains(DOCUMENT_MARKER)
        val nodeOpsLegacy = nodeOps.contains(LEGACY_NODE_OPS_MARKER)
        if (nodeOpsDocumentSpace == nodeOpsLegacy) {
            problems += "$NODE_OPS_RESOURCE is neither the document-space nor the legacy " +
                "(${LEGACY_NODE_OPS_MARKER}) generation"
        } else if (domRectDocumentSpace != nodeOpsDocumentSpace) {
            problems += if (domRectDocumentSpace) {
                "$DOM_RECT_RESOURCE is the document-space generation but $NODE_OPS_RESOURCE still " +
                    "calls ${LEGACY_NODE_OPS_MARKER}: `vi` would silently be viewport coordinates"
            } else {
                "$NODE_OPS_RESOURCE expects $DOCUMENT_MARKER but $DOM_RECT_RESOURCE is the legacy " +
                    "(body-relative) generation: every `vi` would throw or fall back"
            }
        }

        val layoutFresh = utils.contains(LAYOUT_FRESHNESS_MARKER)
        if (domRectDocumentSpace != layoutFresh) {
            problems += if (domRectDocumentSpace) {
                "$DOM_RECT_RESOURCE is the document-space generation but $UTILS_RESOURCE still " +
                    "computes `vi` once per document (no $LAYOUT_FRESHNESS_MARKER and a forced " +
                    "scroll-to-top): a stale bundle is being used from a new source tree"
            } else {
                "$UTILS_RESOURCE already tracks layout freshness but $DOM_RECT_RESOURCE is the " +
                    "legacy (body-relative) generation"
            }
        }

        if (!domRectDocumentSpace && !layoutFresh) {
            problems += "the runtime bundle predates the document-coordinate model (legacy " +
                "dom_rect/node_ops/__pulsar_utils__); rebuild it instead of running mixed or stale scripts"
        }

        return problems
    }

    private fun read(resource: String): String = runCatching {
        ResourceLoader.readAllLinesNoFilter(resource).joinToString("\n")
    }.onFailure {
        logger.warn("Failed to read the runtime script {} | {}", resource, it.message)
    }.getOrDefault("")
}
