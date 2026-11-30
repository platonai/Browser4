package ai.platon.pulsar.protocol.browser.resolver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.ServiceLoader

/** Verifies the Ego Lite resolver jar is discoverable through ServiceLoader. */
class EgoLiteServiceLoaderTest {

    @Test
    @DisplayName("ServiceLoader discovers EgoLiteBinaryResolver from this jar")
    fun serviceLoaderDiscoversEgoLiteResolver() {
        val found = ServiceLoader.load(BrowserBinaryResolver::class.java)
            .filter { it.id == "ego-lite" }.toList()

        assertEquals(1, found.size, "Expected exactly one ego-lite resolver, found: $found")
        assertEquals("ego-lite", found.first().id)
        assertEquals(setOf("ego-lite", "egolite", "ego lite", "ego"), found.first().channelAliases)
        assertFalse(found.first().stealthInjectable, "Ego Lite builds its own stealth layer")
    }

    @Test
    @DisplayName("Registry all() includes EgoLite via ServiceLoader discovery")
    fun registryAllIncludesEgoLite() {
        val ego = BrowserBinaryResolverRegistry.all().firstOrNull { it.id == "ego-lite" }
        assertNotNull(ego, "ego-lite resolver should appear in Registry.all() via ServiceLoader")
        assertTrue(ego is EgoLiteBinaryResolver, "Expected EgoLiteBinaryResolver, got ${ego!!::class.qualifiedName}")
    }
}
