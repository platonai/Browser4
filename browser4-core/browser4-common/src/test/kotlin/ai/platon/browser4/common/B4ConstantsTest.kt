package ai.platon.browser4.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Lightweight sanity checks for [B4Constants]. Constants carry configuration keys and fixed
 * identifiers used across the engine, so we assert their expected literal values once to catch
 * accidental renames or typos.
 */
class B4ConstantsTest {

    @Test
    @DisplayName("session capability and profile keys have the expected literal values")
    fun capabilityKeysHaveExpectedValues() {
        assertEquals("sessionId", B4Constants.SESSION_ID_CAPABILITY)
        assertEquals("profileMode", B4Constants.PROFILE_MODE_CAPABILITY)
        assertEquals("browser.profile.mode", B4Constants.BROWSER_PROFILE_MODE)
    }

    @Test
    @DisplayName("well-known session identifiers are non-blank and distinct")
    fun sessionIdentifiersAreNonBlankAndDistinct() {
        assertFalse(B4Constants.DEFAULT_SESSION_ID.isBlank())
        assertFalse(B4Constants.SWARM_SESSION_ID.isBlank())
        assertFalse(B4Constants.SWARM_SESSION_LABEL.isBlank())
        assertEquals(B4Constants.SWARM_SESSION_ID, B4Constants.SWARM_SESSION_LABEL)
    }

    @Test
    @DisplayName("context config location points at the expected classpath resource")
    fun contextConfigLocationIsExpected() {
        assertEquals("classpath:browser4-beans/app-context.xml", B4Constants.BROWSER4_CONTEXT_CONFIG_LOCATION)
    }

    @Test
    @DisplayName("the console capture key and its default are pinned")
    fun consoleCaptureKeyAndDefaultArePinned() {
        assertEquals("browser.console.capture", B4Constants.CONSOLE_CAPTURE_CDP)
        // The CDP capture stays the default: flipping it silently would change whether the
        // `console` command touches the page world, which is what the key exists to decide.
        assertEquals(true, B4Constants.CONSOLE_CAPTURE_CDP_DEFAULT)
    }

    @Test
    @DisplayName("the focus emulation key and its default are pinned")
    fun focusEmulationKeyAndDefaultArePinned() {
        assertEquals("browser.focus.emulation", B4Constants.FOCUS_EMULATION)
        // The emulation stays the default: without it every driven tab advertises itself as an
        // unfocused background tab, which is the signal the key exists to suppress.
        assertEquals(true, B4Constants.FOCUS_EMULATION_DEFAULT)
    }

    @Test
    @DisplayName("the extensions inherit key and its default are pinned")
    fun extensionsInheritKeyAndDefaultArePinned() {
        assertEquals("browser.extensions.inherit", B4Constants.EXTENSIONS_INHERIT)
        // Inheritance stays the default: extensions carry useful login state for real-world
        // tasks, so the user must opt into a pure environment rather than the other way round.
        assertEquals(true, B4Constants.EXTENSIONS_INHERIT_DEFAULT)
    }

    @Test
    @DisplayName("the stealth injection key and its default are pinned")
    fun stealthKeyAndDefaultArePinned() {
        assertEquals("browser.stealth.enabled", B4Constants.STEALTH_ENABLED)
        // Stealth stays on by default: Browser4's existing sessions must keep their current
        // anti-detection layer until a session explicitly opts into handing stealth over to a
        // fingerprint browser.
        assertEquals(true, B4Constants.STEALTH_ENABLED_DEFAULT)
    }

    @Test
    @DisplayName("ego lite is a fingerprint browser and owns its own stealth")
    fun egoLiteChannelOwnsItsOwnStealth() {
        for (channel in listOf("ego-lite", "egolite", "ego lite", "ego", "EGO-LITE", " Ego ")) {
            assertTrue(B4Constants.isEgoLiteChannel(channel), "channel: $channel")
            // Regardless of the master stealth switch, Browser4's layer never applies here.
            assertFalse(B4Constants.stealthAppliesTo(channel), "channel: $channel")
        }
    }

    @Test
    @DisplayName("CloakBrowser is a fingerprint browser and owns its own stealth")
    fun cloakBrowserChannelOwnsItsOwnStealth() {
        for (channel in listOf("cloakbrowser", "cloak-browser", "cloak browser", "cloak", "CloakBrowser", " CLOAK ")) {
            assertTrue(B4Constants.isCloakBrowserChannel(channel), "channel: $channel")
            assertTrue(B4Constants.isFingerprintBrowserChannel(channel), "channel: $channel")
            // Its patches are compiled into the binary; Browser4 must not stack a second layer.
            assertFalse(B4Constants.stealthAppliesTo(channel), "channel: $channel")
        }
    }

    @Test
    @DisplayName("ordinary channels keep Browser4's stealth layer")
    fun ordinaryChannelsKeepBrowser4Stealth() {
        for (channel in listOf(null, "", "  ", "chrome", "google-chrome", "msedge", "firefox")) {
            assertFalse(B4Constants.isEgoLiteChannel(channel), "channel: $channel")
            assertFalse(B4Constants.isCloakBrowserChannel(channel), "channel: $channel")
            assertTrue(B4Constants.stealthAppliesTo(channel), "channel: $channel")
        }
    }

    @Test
    @DisplayName("the replaceable behavior provider keys are pinned")
    fun behaviorProviderKeysArePinned() {
        // Deployments pin an edition by these ids, so a rename is a breaking configuration change.
        assertEquals("browser.behavior.stealth.provider", B4Constants.BEHAVIOR_STEALTH_PROVIDER)
        assertEquals("browser.behavior.humanization.provider", B4Constants.BEHAVIOR_HUMANIZATION_PROVIDER)
    }
}
