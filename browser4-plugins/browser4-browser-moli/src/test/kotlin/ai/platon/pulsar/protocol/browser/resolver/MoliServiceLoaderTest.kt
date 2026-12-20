package ai.platon.pulsar.protocol.browser.resolver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.ServiceLoader

/** Verifies the Moli resolver jar is discoverable through ServiceLoader. */
class MoliServiceLoaderTest {

    @Test
    @DisplayName("ServiceLoader discovers MoliBinaryResolver from this jar")
    fun serviceLoaderDiscoversMoliResolver() {
        val found = ServiceLoader.load(BrowserBinaryResolver::class.java)
            .filter { it.id == "moli" }.toList()

        assertEquals(1, found.size, "Expected exactly one moli resolver, found: $found")
        assertEquals("moli", found.first().id)
        assertEquals(setOf("moli", "moli-engine", "lexmount", "moli browser"), found.first().channelAliases)
        assertTrue(found.first().stealthInjectable)
        assertTrue(!found.first().isChromiumBased, "Moli is not Chromium-based")
    }

    @Test
    @DisplayName("Registry all() includes Moli via ServiceLoader discovery")
    fun registryAllIncludesMoli() {
        val moli = BrowserBinaryResolverRegistry.all().firstOrNull { it.id == "moli" }
        assertNotNull(moli, "moli resolver should appear in Registry.all() via ServiceLoader")
        assertTrue(moli is MoliBinaryResolver, "Expected MoliBinaryResolver, got ${moli!!::class.qualifiedName}")
    }

    @Test
    @DisplayName("Moli resolver allows multiple tabs per browser context like Chrome")
    fun moliResolverAllowsMultipleTabsPerContext() {
        val moli = ServiceLoader.load(BrowserBinaryResolver::class.java)
            .first { it.id == "moli" }
        assertNull(
            moli.maxConcurrentPagesPerContext,
            "moli emulates Chrome's browser context model: one context process hosts multiple concurrent tabs"
        )
        assertNull(
            moli.maxConcurrentPages,
            "moli declares no engine-wide cap either: 4 contexts x 8 tabs must reach the pool unchanged"
        )
    }
}
