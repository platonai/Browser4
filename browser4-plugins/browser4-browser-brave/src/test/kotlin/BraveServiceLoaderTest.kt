package ai.platon.pulsar.protocol.browser.resolver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.ServiceLoader

/**
 * Verifies that the Brave resolver jar is discoverable through ServiceLoader — this is
 * the one mechanism that keeps the "每个浏览器一个 jar" architecture honest.
 *
 * The core Registry test in browser4-protocol already exercises the full merge
 * (config > ServiceLoader > built-in); this one focuses just on whether this jar's
 * META-INF/services entry is wired up correctly.
 */
class BraveServiceLoaderTest {

    @Test
    @DisplayName("ServiceLoader discovers BraveBinaryResolver from this jar")
    fun serviceLoaderDiscoversBraveResolver() {
        val found = ServiceLoader.load(BrowserBinaryResolver::class.java)
            .filter { it.id == "brave" }
            .toList()

        assertEquals(1, found.size, "Expected exactly one Brave resolver on the classpath, found: $found")
        assertEquals("brave", found.first().id)
        assertEquals(setOf("brave", "brave-browser", "brave browser"), found.first().channelAliases)
        assertTrue(found.first().stealthInjectable)
    }

    @Test
    @DisplayName("Registry all() includes Brave via ServiceLoader discovery")
    fun registryAllIncludesBrave() {
        // Brave was removed from builtInResolvers so ServiceLoader is the only source.
        val all = BrowserBinaryResolverRegistry.all()
        val brave = all.firstOrNull { it.id == "brave" }

        assertNotNull(brave, "Brave resolver should appear in Registry.all() via ServiceLoader")
        assertEquals("brave", brave!!.id)
        assertTrue(brave is BraveBinaryResolver, "Expected BraveBinaryResolver instance, got ${brave::class.qualifiedName}")
    }
}
