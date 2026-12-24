package ai.platon.pulsar.chrome

import ai.platon.pulsar.common.ResourceLoader
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pins the post-shadowing classpath layout of the injected scripts.
 *
 * The runtime scripts (`dom_rect.js`, `node_ops.js`, `__pulsar_utils__.js`) come from the base
 * library only: `browser4-browser` no longer ships vendored copies, so there is no
 * first-hit race. The page-world stealth payload is no longer a shadow of the base
 * `js/stealth.js` either — `browser4-behavior-default` ships it as
 * `js/browser4-stealth.js` and delivers it through `BrowserStealthProvider.documentStartScripts`
 * while the base baseline is suppressed.
 */
@DisplayName("Injected script resources")
class ClasspathShadowingTest {

    private fun resourceUrls(resource: String): List<String> =
        javaClass.classLoader.getResources(resource).toList().map { it.toString() }

    @Test
    @DisplayName("runtime scripts resolve from the base library without shadowing")
    fun runtimeScriptsResolveFromBaseLibrary() {
        for (resource in listOf("js/dom_rect.js", "js/node_ops.js", "js/__pulsar_utils__.js")) {
            val urls = resourceUrls(resource)
            assertTrue(urls.isNotEmpty(), "$resource must be on the classpath")
            assertTrue(
                urls.first().contains("pulsar-browser"),
                "$resource must resolve to pulsar-browser, got $urls"
            )
        }
    }

    @Test
    @DisplayName("browser4-browser no longer shadows the base js/stealth.js")
    fun stealthResourceIsNotShadowed() {
        val urls = resourceUrls("js/stealth.js")
        assertTrue(urls.isNotEmpty(), "the base js/stealth.js must be on the classpath")
        assertTrue(
            urls.none { it.contains("browser4-browser") },
            "browser4-browser must not shadow js/stealth.js, got $urls"
        )
    }

    @Test
    @DisplayName("the default provider ships its own guarded payload resource")
    fun providerPayloadIsPresent() {
        val urls = resourceUrls("js/browser4-stealth.js")
        assertTrue(urls.isNotEmpty(), "js/browser4-stealth.js must be on the classpath")
        val payload = ResourceLoader.readAllLinesNoFilter("js/browser4-stealth.js").joinToString("\n")
        val problems = RuntimeScriptContract.validateStealth(payload)
        assertTrue(problems.isEmpty(), "js/browser4-stealth.js failed the contract: $problems")
    }
}
