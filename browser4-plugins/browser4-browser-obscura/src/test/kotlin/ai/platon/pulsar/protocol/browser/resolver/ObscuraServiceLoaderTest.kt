package ai.platon.pulsar.protocol.browser.resolver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.ServiceLoader

/** Verifies the Obscura resolver jar is discoverable through ServiceLoader. */
class ObscuraServiceLoaderTest {

    @Test
    @DisplayName("ServiceLoader discovers ObscuraBinaryResolver from this jar")
    fun serviceLoaderDiscoversObscuraResolver() {
        val found = ServiceLoader.load(BrowserBinaryResolver::class.java)
            .filter { it.id == "obscura" }.toList()

        assertEquals(1, found.size, "Expected exactly one obscura resolver, found: $found")
        assertEquals("obscura", found.first().id)
        assertEquals(setOf("obscura", "obscura-browser", "obscura-headless"), found.first().channelAliases)
        assertFalse(found.first().stealthInjectable, "Obscura has built-in stealth")
        assertTrue(!found.first().isChromiumBased, "Obscura is not Chromium-based")
    }

    @Test
    @DisplayName("Registry all() includes Obscura via ServiceLoader discovery")
    fun registryAllIncludesObscura() {
        val ob = BrowserBinaryResolverRegistry.all().firstOrNull { it.id == "obscura" }
        assertNotNull(ob, "obscura resolver should appear in Registry.all() via ServiceLoader")
        assertTrue(ob is ObscuraBinaryResolver, "Expected ObscuraBinaryResolver, got ${ob!!::class.qualifiedName}")
    }
}
