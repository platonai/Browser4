package ai.platon.pulsar.skeleton.session

import ai.platon.browser4.common.B4Constants.BROWSER_LAUNCH_POLICY
import ai.platon.browser4.common.B4Constants.BROWSER_LAUNCH_POLICY_ATTACHED
import ai.platon.browser4.common.B4Constants.BROWSER_PROFILE_PATH
import ai.platon.pulsar.common.IllegalApplicationStateException
import ai.platon.pulsar.common.Runtimes
import ai.platon.pulsar.common.browser.BrowserProfileMode
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_DISPLAY_MODE
import ai.platon.pulsar.common.config.VolatileConfig
import ai.platon.pulsar.skeleton.PulsarSettings
import ai.platon.pulsar.skeleton.context.support.AbstractPulsarContext
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for the session-level browser launch behavior introduced to fix
 * `open --headed` launching into a headless browser.
 *
 * The session's explicit display mode (e.g. `headed=true` from
 * `open --headed`) must reach the actual Chrome launch. See
 * [AbstractPulsarSession.createBoundDriver].
 */
class AbstractPulsarSessionTest {

    // ------------------------------------------------------------------
    // browserIdFor: profile mode -> BrowserId mapping (mirrors pulsar's
    // AbstractBrowserFactory.launch(profileMode))
    // ------------------------------------------------------------------

    @Test
    fun `browserIdFor maps SYSTEM_DEFAULT to SYSTEM_DEFAULT`() {
        val id = AbstractPulsarSession.browserIdFor(BrowserProfileMode.SYSTEM_DEFAULT)
        assertTrue(id.profile.isSystemDefault, "expected system-default profile but was ${id.profile.ident}")
    }

    @Test
    fun `browserIdFor maps DEFAULT to DEFAULT`() {
        val id = AbstractPulsarSession.browserIdFor(BrowserProfileMode.DEFAULT)
        assertTrue(id.profile.isDefault, "expected default profile but was ${id.profile.ident}")
    }

    @Test
    fun `browserIdFor maps PROTOTYPE to PROTOTYPE`() {
        val id = AbstractPulsarSession.browserIdFor(BrowserProfileMode.PROTOTYPE)
        assertTrue(id.profile.isPrototype, "expected prototype profile but was ${id.profile.ident}")
    }

    @Test
    fun `browserIdFor maps SEQUENTIAL to a permanent group profile`() {
        // NEXT_SEQUENTIAL advances on every access, so assert the stable
        // profile characteristics (sequential contexts live in cx.NNN groups).
        val id = AbstractPulsarSession.browserIdFor(BrowserProfileMode.SEQUENTIAL)
        assertTrue(id.profile.isGroup, "expected group profile but was ${id.profile.ident}")
        assertFalse(id.profile.isTemporary, "expected non-temporary profile but was ${id.profile.ident}")
    }

    @Test
    fun `browserIdFor maps TEMPORARY to a temporary profile`() {
        val id = AbstractPulsarSession.browserIdFor(BrowserProfileMode.TEMPORARY)
        assertTrue(id.profile.isTemporary, "expected temporary profile but was ${id.profile.ident}")
        assertFalse(id.profile.isPermanent, "expected non-permanent profile but was ${id.profile.ident}")
    }

    // ------------------------------------------------------------------
    // Capability chain: open --headed / --headless -> sessionConfig
    // browser.display.mode. createBoundDriver keys off this value to
    // decide whether to launch with session-level settings.
    // ------------------------------------------------------------------

    @Test
    fun `headed capability sets GUI display mode on the session config`() {
        val sessionConfig = VolatileConfig(false)
        PulsarSettings.parse(mapOf("headed" to true)).overrideConfiguration(sessionConfig)
        // GUI is the requested mode; environments without GUI support
        // (e.g. CI/Docker) fall back to HEADLESS by design.
        val expected = if (Runtimes.hasOnlyHeadlessBrowser()) "HEADLESS" else "GUI"
        assertEquals(expected, sessionConfig[BROWSER_DISPLAY_MODE])
    }

    @Test
    fun `headless capability sets HEADLESS display mode on the session config`() {
        val sessionConfig = VolatileConfig(false)
        PulsarSettings.parse(mapOf("headed" to false)).overrideConfiguration(sessionConfig)
        assertEquals("HEADLESS", sessionConfig[BROWSER_DISPLAY_MODE])
    }

    @Test
    fun `explicit displayMode capability takes priority over headed flag`() {
        val byDisplayMode = VolatileConfig(false)
        PulsarSettings.parse(mapOf("displayMode" to "GUI", "headed" to false)).overrideConfiguration(byDisplayMode)
        val byHeadedTrue = VolatileConfig(false)
        PulsarSettings.parse(mapOf("headed" to true)).overrideConfiguration(byHeadedTrue)
        val byHeadedFalse = VolatileConfig(false)
        PulsarSettings.parse(mapOf("headed" to false)).overrideConfiguration(byHeadedFalse)

        // displayMode (GUI) overrides the headed=false flag: it must resolve to
        // the same mode as headed=true — GUI wherever the environment supports
        // it, otherwise the GUI fallback (HEADLESS in CI/Docker).
        assertEquals(byHeadedTrue[BROWSER_DISPLAY_MODE], byDisplayMode[BROWSER_DISPLAY_MODE])
        assertEquals("HEADLESS", byHeadedFalse[BROWSER_DISPLAY_MODE])
        if (!Runtimes.hasOnlyHeadlessBrowser()) {
            assertEquals("GUI", byDisplayMode[BROWSER_DISPLAY_MODE])
        }
    }

    @Test
    fun `no display capability leaves the display mode unset`() {
        val sessionConfig = VolatileConfig(false)
        PulsarSettings.parse(emptyMap()).overrideConfiguration(sessionConfig)
        assertNull(sessionConfig[BROWSER_DISPLAY_MODE])
    }

    // ------------------------------------------------------------------
    // Capability chain: open --profile <path> -> sessionConfig
    // browser.profile.path. createBoundDriver launches with a custom
    // BrowserId when this value is set.
    // ------------------------------------------------------------------

    @Test
    fun `profilePath capability sets browser profile path on the session config`() {
        val sessionConfig = VolatileConfig(false)
        PulsarSettings.parse(mapOf("profilePath" to "C:/tmp/browser-profile")).overrideConfiguration(sessionConfig)
        assertEquals("C:/tmp/browser-profile", sessionConfig[BROWSER_PROFILE_PATH])
    }

    @Test
    fun `blank profilePath capability is ignored`() {
        val sessionConfig = VolatileConfig(false)
        PulsarSettings.parse(mapOf("profilePath" to "   ")).overrideConfiguration(sessionConfig)
        assertNull(sessionConfig[BROWSER_PROFILE_PATH])
    }

    @Test
    fun `absent profilePath capability leaves the profile path unset`() {
        val sessionConfig = VolatileConfig(false)
        PulsarSettings.parse(emptyMap()).overrideConfiguration(sessionConfig)
        assertNull(sessionConfig[BROWSER_PROFILE_PATH])
    }

    // ------------------------------------------------------------------
    // Browser launch policy: an attached session (CDP / extension relay) must
    // never launch a browser of its own — createBoundDriver fails loudly instead
    // of starting a second, unrelated browser next to the one the user attached.
    // ------------------------------------------------------------------

    @Test
    fun `attached capability sets the attached browser launch policy`() {
        val sessionConfig = VolatileConfig(false)
        PulsarSettings.parse(mapOf("attached" to true)).overrideConfiguration(sessionConfig)
        assertEquals(BROWSER_LAUNCH_POLICY_ATTACHED, sessionConfig[BROWSER_LAUNCH_POLICY])
    }

    @Test
    fun `owned session leaves the browser launch policy unset`() {
        val absent = VolatileConfig(false)
        PulsarSettings.parse(emptyMap()).overrideConfiguration(absent)
        assertNull(absent[BROWSER_LAUNCH_POLICY], "An owned session must be allowed to launch lazily")

        val explicitFalse = VolatileConfig(false)
        PulsarSettings.parse(mapOf("attached" to false)).overrideConfiguration(explicitFalse)
        assertNull(explicitFalse[BROWSER_LAUNCH_POLICY])
    }

    @Test
    fun `attached session refuses to launch a browser`() {
        // The core "never a second browser" guard: an attached session (CDP /
        // extension relay) whose browser is not connected must fail loudly instead
        // of launching a replacement Chrome.
        val context = mockk<AbstractPulsarContext>(relaxed = true)
        val sessionConfig = VolatileConfig(false)
        PulsarSettings.parse(mapOf("attached" to true)).overrideConfiguration(sessionConfig)
        val session = BasicPulsarSession(context, sessionConfig)

        val failure = assertFailsWith<IllegalApplicationStateException> {
            session.getOrCreateBoundDriver()
        }
        val message = failure.message.orEmpty()
        assertTrue(message.contains("attached"), "explain why no browser is launched: $message")
        assertTrue(message.contains("attach --extension"), "name the recovery command: $message")
    }

    // ------------------------------------------------------------------
    // Launch profile source: an explicit `open --profile <path>` must win
    // over the session's computed context dir, otherwise the flag is
    // silently ignored (named sessions always carry a context dir).
    // ------------------------------------------------------------------

    @Test
    fun `explicit profilePath wins over the session context dir`() {
        assertEquals(
            AbstractPulsarSession.LaunchProfileSource.PROFILE_PATH,
            AbstractPulsarSession.resolveLaunchProfileSource(
                contextDir = "D:/tmp/browser4/context/groups/named/PULSAR_CHROME/cx.1",
                profilePath = "D:/profiles/chrome-system-copy",
            )
        )
    }

    @Test
    fun `context dir is used when no profile path was requested`() {
        assertEquals(
            AbstractPulsarSession.LaunchProfileSource.CONTEXT_DIR,
            AbstractPulsarSession.resolveLaunchProfileSource(
                contextDir = "D:/tmp/browser4/context/groups/named/PULSAR_CHROME/cx.1",
                profilePath = null,
            )
        )
    }

    @Test
    fun `no launch profile source when neither value is set`() {
        assertEquals(
            AbstractPulsarSession.LaunchProfileSource.NONE,
            AbstractPulsarSession.resolveLaunchProfileSource(contextDir = null, profilePath = null)
        )
    }

    @Test
    fun `blank launch profile values are treated as absent`() {
        assertEquals(
            AbstractPulsarSession.LaunchProfileSource.CONTEXT_DIR,
            AbstractPulsarSession.resolveLaunchProfileSource(
                contextDir = "D:/tmp/context",
                profilePath = "   ",
            )
        )
        assertEquals(
            AbstractPulsarSession.LaunchProfileSource.NONE,
            AbstractPulsarSession.resolveLaunchProfileSource(contextDir = "  ", profilePath = "")
        )
    }

    @Test
    fun `launch config masks supervisor fallback for headless and gui sessions`() {
        val serverConfig = ai.platon.pulsar.common.config.MutableConfig().apply {
            set("browser.launch.supervisor.process", "/usr/bin/xvfb-run")
            set("browser.launch.supervisor.process.args", "--auto-servernum")
        }
        val sessionConfig = VolatileConfig(serverConfig)
        sessionConfig["browser.display.mode"] = "HEADLESS"

        val view = SessionBrowserSettingsConfig(sessionConfig)

        assertNull(view["browser.launch.supervisor.process"])
        assertNull(view["browser.launch.supervisor.process.args"])
        assertEquals("HEADLESS", view["browser.display.mode"])
    }

    @Test
    fun `launch config keeps supervisor fallback for supervised sessions`() {
        val serverConfig = ai.platon.pulsar.common.config.MutableConfig().apply {
            set("browser.launch.supervisor.process", "/usr/bin/xvfb-run")
        }
        val sessionConfig = VolatileConfig(serverConfig)
        sessionConfig["browser.display.mode"] = "SUPERVISED"

        val view = SessionBrowserSettingsConfig(sessionConfig)

        assertEquals("/usr/bin/xvfb-run", view["browser.launch.supervisor.process"])
    }
}
