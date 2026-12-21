package ai.platon.pulsar.browser.privacy

import ai.platon.pulsar.browser.privacy.BrowserProfileGeneratorFactory.Companion.BROWSER_CONTEXT_MODE_TO_AGENTS
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.skeleton.PulsarSettings
import org.junit.jupiter.api.Assertions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrowserProfileGeneratorFactoryTest {
    @Test
    fun testOverrideBrowserContextMode() {
        System.setProperty("browser.profile.mode", "prototype")

        val conf = ImmutableConfig()
        val factory = BrowserProfileGeneratorFactory(conf)
        val generator = factory.generator
        assertEquals(PrototypeBrowserProfileGenerator::class, generator::class)
        Assertions.assertTrue(generator is PrototypeBrowserProfileGenerator)

        // cached
        val generator2 = factory.generator
        Assertions.assertTrue { generator === generator2 }


        // BrowserProfileGeneratorFactory.generators is a companion, and the conf from the last test case is used
        // might be a bug
        // assertTrue { generator2.conf === conf }
    }

    @Test
    fun testOverridePulsarSettings() {
        val factory = BrowserProfileGeneratorFactory(ImmutableConfig())

        PulsarSettings.withSystemDefaultBrowser()

        val generator = factory.generator
        assertEquals(SystemDefaultBrowserProfileGenerator::class, generator::class)
        Assertions.assertTrue(generator is SystemDefaultBrowserProfileGenerator)
    }

    @Test
    fun generatorDoesNotWriteJvmWideBrowserSystemProperties() {
        // Creating a generator used to call BrowserSettings.overrideBrowserContextMode(conf),
        // which writes JVM-wide System properties: browser.profile.mode, the context numbers
        // (1) and browser.max.open.tabs (50). Any session's pool could therefore rewrite another
        // session's shape. Reading the generator must be side-effect free.
        val keys = listOf(
            "browser.profile.mode",
            "browser.context.number",
            "privacy.context.number",
            "browser.max.open.tabs",
            "browser.type",
            "privacy.agent.generator.class",
            "browser.spa.mode",
        )
        val previous = keys.associateWith { System.getProperty(it) }
        keys.forEach { System.clearProperty(it) }
        try {
            val conf = MutableConfig().apply {
                set("browser.profile.mode", "SEQUENTIAL")
                set("browser.context.number", "4")
                set("privacy.context.number", "4")
                set("browser.max.open.tabs", "8")
            }

            val generator = BrowserProfileGeneratorFactory(conf).generator

            assertTrue(generator is SequentialBrowserProfileGenerator)
            keys.forEach { key ->
                assertNull(System.getProperty(key), "reading the generator must not write $key to System properties")
            }
        } finally {
            keys.forEach { key ->
                previous[key]?.let { System.setProperty(key, it) } ?: System.clearProperty(key)
            }
        }
    }

    @Test
    fun testOverrideBrowserContextModeMatrix() {
        val conf = ImmutableConfig()
        val factory = BrowserProfileGeneratorFactory(conf)

        for ((modeValue, expectedClass) in BROWSER_CONTEXT_MODE_TO_AGENTS.entries) {
            System.setProperty("browser.profile.mode", modeValue.name)

            val generator = factory.generator
            Assertions.assertTrue(generator::class.java.isAssignableFrom(expectedClass.java)) {
                "Expected ${expectedClass.simpleName}, but got ${generator::class.java.simpleName}"
            }

            // Verify caching: the same instance should be returned
            val generator2 = factory.generator
            Assertions.assertTrue(generator === generator2) {
                "Instance was not cached for mode '$modeValue'"
            }

            // BrowserProfileGeneratorFactory.generators is a companion, and the conf from the last test case is used
            // might be a bug
            // assertTrue { generator2.conf === conf }
        }
    }
}
