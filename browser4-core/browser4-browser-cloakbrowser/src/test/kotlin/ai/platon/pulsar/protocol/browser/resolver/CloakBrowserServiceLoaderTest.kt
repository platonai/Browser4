package ai.platon.pulsar.protocol.browser.resolver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.ServiceLoader

/** Verifies the CloakBrowser resolver jar is discoverable through ServiceLoader. */
class CloakBrowserServiceLoaderTest {

    @Test
    @DisplayName("ServiceLoader discovers CloakBrowserBinaryResolver from this jar")
    fun serviceLoaderDiscoversCloakBrowserResolver() {
        val found = ServiceLoader.load(BrowserBinaryResolver::class.java)
            .filter { it.id == "cloakbrowser" }.toList()

        assertEquals(1, found.size, "Expected exactly one cloakbrowser resolver, found: $found")
        assertEquals("cloakbrowser", found.first().id)
        assertEquals(setOf("cloakbrowser", "cloak-browser", "cloak browser", "cloak"), found.first().channelAliases)
        assertFalse(found.first().stealthInjectable, "CloakBrowser ships source-level stealth patches")
    }

    @Test
    @DisplayName("Registry all() includes CloakBrowser via ServiceLoader discovery")
    fun registryAllIncludesCloakBrowser() {
        val cloak = BrowserBinaryResolverRegistry.all().firstOrNull { it.id == "cloakbrowser" }
        assertNotNull(cloak, "cloakbrowser resolver should appear in Registry.all() via ServiceLoader")
        assertTrue(cloak is CloakBrowserBinaryResolver, "Expected CloakBrowserBinaryResolver, got ${cloak!!::class.qualifiedName}")
    }
}
