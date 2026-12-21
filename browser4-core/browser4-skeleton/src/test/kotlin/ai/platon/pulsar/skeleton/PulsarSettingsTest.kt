package ai.platon.pulsar.skeleton

import ai.platon.pulsar.api.InteractSettings
import ai.platon.pulsar.api.model.DisplayMode
import ai.platon.pulsar.common.browser.InteractLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith

class PulsarSettingsTest {
    @Test
    fun parseAcceptsFastestInteractLevelAlias() {
        val settings = PulsarSettings.parse(
            mapOf(
                "interactLevel" to "FASTEST",
            )
        )

        assertEquals(InteractSettings.create(InteractLevel.FASTEST), settings.interactSettings)
    }

    @Test
    fun parseAcceptsKebabCaseInteractLevelCapability() {
        val settings = PulsarSettings.parse(
            mapOf(
                "interact-level" to "FAST",
            )
        )

        assertEquals(InteractSettings.create(InteractLevel.FAST), settings.interactSettings)
    }

    // -- displayMode / headed -------------------------------------------------

    @Test
    fun parseDisplayModeStringHeadless() {
        val settings = PulsarSettings.parse(mapOf("displayMode" to "HEADLESS"))
        assertEquals(DisplayMode.HEADLESS, settings.displayMode)
    }

    @Test
    fun parseDisplayModeStringGUI() {
        val settings = PulsarSettings.parse(mapOf("displayMode" to "GUI"))
        assertEquals(DisplayMode.GUI, settings.displayMode)
    }

    @Test
    fun parseHeadedBooleanTrue() {
        val settings = PulsarSettings.parse(mapOf("headed" to true))
        assertEquals(DisplayMode.GUI, settings.displayMode)
    }

    @Test
    fun parseHeadedBooleanFalse() {
        val settings = PulsarSettings.parse(mapOf("headed" to false))
        assertEquals(DisplayMode.HEADLESS, settings.displayMode)
    }

    @Test
    fun parseHeadedStringTrue() {
        val settings = PulsarSettings.parse(mapOf("headed" to "true"))
        assertEquals(DisplayMode.GUI, settings.displayMode)
    }

    @Test
    fun parseHeadedStringFalse() {
        val settings = PulsarSettings.parse(mapOf("headed" to "false"))
        assertEquals(DisplayMode.HEADLESS, settings.displayMode)
    }

    @Test
    fun parseDisplayModeTakesPriorityOverHeaded() {
        // displayMode string should win even when headed is also set.
        val settings = PulsarSettings.parse(
            mapOf("displayMode" to "HEADLESS", "headed" to true)
        )
        assertEquals(DisplayMode.HEADLESS, settings.displayMode)
    }

    @Test
    fun parseWithoutDisplayModeOrHeadedReturnsNullDisplayMode() {
        val settings = PulsarSettings.parse(mapOf<String, Any>())
        assertNull(settings.displayMode)
    }

    @Test
    fun parseWithNullCapabilitiesReturnsNullDisplayMode() {
        val settings = PulsarSettings.parse(null)
        assertNull(settings.displayMode)
    }

    @Test
    fun parseWithHeadedInvalidStringReturnsNullDisplayMode() {
        // An unparseable value for "headed" should not blow up; it falls through.
        val settings = PulsarSettings.parse(mapOf("headed" to "not-a-bool"))
        assertNull(settings.displayMode)
    }

    // -- channel ----------------------------------------------------------------

    @Test
    fun parseChannelCapability() {
        val settings = PulsarSettings.parse(mapOf("channel" to "ego-lite"))
        assertEquals("ego-lite", settings.channel)
    }

    @Test
    fun parseChannelIsTrimmed() {
        val settings = PulsarSettings.parse(mapOf("channel" to "  ego-lite  "))
        assertEquals("ego-lite", settings.channel)
    }

    @Test
    fun parseBlankChannelIsDropped() {
        val settings = PulsarSettings.parse(mapOf("channel" to "   "))
        assertNull(settings.channel)
    }

    @Test
    fun parseWithoutChannelReturnsNullChannel() {
        val settings = PulsarSettings.parse(mapOf<String, Any>())
        assertNull(settings.channel)
    }

    @Test
    fun overrideConfigurationWritesBrowserChannel() {
        val conf = ai.platon.pulsar.common.config.MutableConfig()
        PulsarSettings.parse(mapOf("channel" to "ego-lite")).overrideConfiguration(conf)
        assertEquals("ego-lite", conf.get(ai.platon.browser4.common.B4Constants.BROWSER_CHANNEL))
    }

    @Test
    fun overrideConfigurationWithoutChannelLeavesBrowserChannelUnset() {
        val conf = ai.platon.pulsar.common.config.MutableConfig()
        PulsarSettings.parse(emptyMap()).overrideConfiguration(conf)
        assertNull(conf.get(ai.platon.browser4.common.B4Constants.BROWSER_CHANNEL))
    }

    @Test
    fun parseAcceptsMaxBrowserContextsAsTheContextCount() {
        // `swarm create --max-browser-contexts N` sends this spelling; before the fallback the
        // capability was stored and reported but never read, so the flag silently did nothing.
        val settings = PulsarSettings.parse(mapOf("maxBrowserContexts" to "3"))
        assertEquals(3, settings.maxBrowsers)
    }

    @Test
    fun overrideConfigurationWritesMaxBrowserContextsIntoTheSessionConf() {
        // `maxBrowserContexts` used to be applied with conf = null, which wrote JVM-wide system
        // properties instead of the session config: one session's 4 contexts leaked into every
        // other config and the session layer itself had no context count.
        val contextNumberKey = "browser.context.number"
        val privacyContextNumberKey = "privacy.context.number"
        val previousContextNumber = System.getProperty(contextNumberKey)
        val previousPrivacyContextNumber = System.getProperty(privacyContextNumberKey)
        System.setProperty(contextNumberKey, "99")
        System.setProperty(privacyContextNumberKey, "99")
        try {
            val conf = ai.platon.pulsar.common.config.MutableConfig()
            PulsarSettings.parse(mapOf("maxBrowserContexts" to "4")).overrideConfiguration(conf)

            assertEquals("4", conf.get(contextNumberKey), "the session conf must carry the requested context count")
            assertEquals("4", conf.get(privacyContextNumberKey))
            assertEquals("99", System.getProperty(contextNumberKey), "the session count must not leak to the JVM")
            assertEquals("99", System.getProperty(privacyContextNumberKey))
        } finally {
            if (previousContextNumber == null) System.clearProperty(contextNumberKey)
            else System.setProperty(contextNumberKey, previousContextNumber)
            if (previousPrivacyContextNumber == null) System.clearProperty(privacyContextNumberKey)
            else System.setProperty(privacyContextNumberKey, previousPrivacyContextNumber)
        }
    }

    @Test
    fun parsePrefersMaxBrowsersOverMaxBrowserContexts() {
        val settings = PulsarSettings.parse(mapOf("maxBrowsers" to "4", "maxBrowserContexts" to "1"))
        assertEquals(4, settings.maxBrowsers)
    }

    // -- config isolation / override semantics --------------------------------

    @Test
    fun defaultProfileModeWritesMaxOpenTabsIntoSessionConfWithoutSystemPollution() {
        val tabsKey = "browser.max.open.tabs"
        val previous = System.getProperty(tabsKey)
        System.clearProperty(tabsKey)
        try {
            val conf = ai.platon.pulsar.common.config.MutableConfig()
            PulsarSettings.parse(mapOf("profileMode" to "DEFAULT", "maxOpenTabs" to "8"))
                .overrideConfiguration(conf)

            assertEquals("8", conf.get(tabsKey), "explicit maxOpenTabs must win over the mode's default 50")
            assertNull(System.getProperty(tabsKey), "the mode's max tabs must stay in the session conf")
        } finally {
            if (previous == null) System.clearProperty(tabsKey) else System.setProperty(tabsKey, previous)
        }
    }

    @Test
    fun defaultProfileModeDefaultTabsIsScopedToSessionConf() {
        val tabsKey = "browser.max.open.tabs"
        val previous = System.getProperty(tabsKey)
        System.clearProperty(tabsKey)
        try {
            val conf = ai.platon.pulsar.common.config.MutableConfig()
            PulsarSettings.parse(mapOf("profileMode" to "DEFAULT")).overrideConfiguration(conf)

            assertEquals("50", conf.get(tabsKey))
            assertNull(System.getProperty(tabsKey))
        } finally {
            if (previous == null) System.clearProperty(tabsKey) else System.setProperty(tabsKey, previous)
        }
    }

    @Test
    fun parseWithoutInteractCapabilitiesLeavesInteractSettingsUnset() {
        val settings = PulsarSettings.parse(emptyMap())
        assertNull(settings.interactSettings)
        val conf = ai.platon.pulsar.common.config.MutableConfig()
        settings.overrideConfiguration(conf)
        assertNull(conf.unbox().getVolatile("browser.interact.settings"))
        assertNull(conf.unbox().getVolatile("fetch.scroll.down.count"))
        assertNull(conf.unbox().getVolatile("fetch.page.load.timeout"))
    }

    @Test
    fun maxOpenTabsRejectsOutOfRangeValuesInConfMode() {
        val conf = ai.platon.pulsar.common.config.MutableConfig()
        assertFailsWith<IllegalArgumentException> {
            PulsarSettings.parse(mapOf("maxOpenTabs" to "0")).overrideConfiguration(conf)
        }
        assertFailsWith<IllegalArgumentException> {
            PulsarSettings.parse(mapOf("maxOpenTabs" to "51")).overrideConfiguration(conf)
        }
    }

    @Test
    fun explicitFalseSpaOverridesDefaultProfileModeSpa() {
        val conf = ai.platon.pulsar.common.config.MutableConfig()
        PulsarSettings.parse(mapOf("profileMode" to "DEFAULT", "spa" to false)).overrideConfiguration(conf)

        assertEquals("false", conf["browser.spa.mode"])
        assertNull(conf.unbox().getVolatile("fetch.task.timeout"))
        assertNull(conf.unbox().getVolatile("privacy.context.idle.timeout"))
    }

    @Test
    fun invalidDisplayModeDoesNotSilentlyBecomeGui() {
        assertNull(PulsarSettings.parse(mapOf("displayMode" to "headles")).displayMode)
        assertNull(PulsarSettings.parse(mapOf("displayMode" to "bogus", "headed" to "nope")).displayMode)
    }

    @Test
    fun displayModeAndProfileModeCapabilitiesAreTrimmed() {
        assertEquals(DisplayMode.HEADLESS, PulsarSettings.parse(mapOf("displayMode" to "  headless  ")).displayMode)
        assertEquals(
            ai.platon.pulsar.common.browser.BrowserProfileMode.SEQUENTIAL,
            PulsarSettings.parse(mapOf("profileMode" to "  sequential  ")).profileMode,
        )
        assertEquals("C:/tmp/profile", PulsarSettings.parse(mapOf("profilePath" to "  C:/tmp/profile  ")).profilePath)
    }
}
