package ai.platon.pulsar.rest.mcp.controller

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * `attach_browser(createTab=true)` is the only way Browser4 opens a tab in a browser it does not
 * own. The switch must be parsed strictly: a typo has to be an error, not a silent `false`
 * (which would read as "the user did not authorize touching that browser") or a silent `true`
 * (which would create a tab nobody asked for).
 */
@DisplayName("attach_browser createTab switch is parsed strictly")
class AttachCreateTabFlagTest {

    @Test
    @DisplayName("null and explicit false never create a tab")
    fun absentAndFalseAreOff() {
        assertFalse(parseAttachCreateTabFlag(null))
        assertFalse(parseAttachCreateTabFlag(false))
        assertFalse(parseAttachCreateTabFlag("false"))
        assertFalse(parseAttachCreateTabFlag("FALSE"))
        assertFalse(parseAttachCreateTabFlag(""))
        assertFalse(parseAttachCreateTabFlag("  "))
    }

    @Test
    @DisplayName("true and its string spelling create exactly one tab")
    fun trueAndSpellingsAreOn() {
        assertTrue(parseAttachCreateTabFlag(true))
        assertTrue(parseAttachCreateTabFlag("true"))
        assertTrue(parseAttachCreateTabFlag("TRUE"))
        assertTrue(parseAttachCreateTabFlag(" true "))
    }

    @Test
    @DisplayName("any other value is refused instead of guessed")
    fun anythingElseIsRefused() {
        listOf("yes", "on", "create", 1, 0).forEach { value ->
            val error = assertThrows(IllegalArgumentException::class.java) {
                parseAttachCreateTabFlag(value)
            }
            assertTrue(
                error.message.orEmpty().contains("createTab"),
                "the error must name the switch and what it accepts: ${error.message}"
            )
        }
    }
}
