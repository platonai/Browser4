package ai.platon.pulsar.browser.compat.patch.lightpanda

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class LightpandaWslProcessTest {

    @Test
    @DisplayName("killPattern matches only the engine binary on the exact port")
    fun killPatternMatchesOnlyTheEngineOnTheExactPort() {
        val pattern = Regex(LightpandaWslProcess.killPattern(19334))
        assertTrue(pattern.containsMatchIn("/home/vincent/.local/bin/lightpanda serve --host 0.0.0.0 --port 19334"))
        assertTrue(pattern.containsMatchIn("/usr/local/bin/lightpanda serve --host 0.0.0.0 --port 19334 --obey-robots"))
        // A sibling engine on a port that shares the digits as a prefix must survive.
        assertFalse(pattern.containsMatchIn("/home/vincent/.local/bin/lightpanda serve --host 0.0.0.0 --port 193340"))
        assertFalse(pattern.containsMatchIn("/home/vincent/.local/bin/lightpanda serve --host 0.0.0.0 --port 119334"))
        // The bash that runs pkill carries the pattern in its own command line; anchored to
        // '/', the engine binary path, it cannot match itself.
        assertFalse(
            pattern.containsMatchIn(
                "bash -lc pkill -f '^/[^ ]*lightpanda serve .*--port 19334( |\$)'"
            )
        )
    }

    @Test
    @DisplayName("reap does nothing on non-Windows hosts")
    fun reapDoesNothingOnNonWindowsHosts() {
        var called = false
        val reaped = LightpandaWslProcess.reap(19334, osName = "Linux") {
            called = true
            true
        }
        assertFalse(reaped)
        assertFalse(called, "the WSL command must not run on a non-Windows host")
    }

    @Test
    @DisplayName("reap on Windows runs an anchored pkill inside WSL for the port")
    fun reapOnWindowsRunsAnchoredPkillInsideWsl() {
        var invoked: List<String>? = null
        val reaped = LightpandaWslProcess.reap(19334, osName = "Windows 11") { command ->
            invoked = command
            true
        }
        assertTrue(reaped)
        assertEquals(listOf("wsl", "-e", "bash", "-lc", "pkill -f '${LightpandaWslProcess.killPattern(19334)}'"), invoked)
    }

    @Test
    @DisplayName("reap reports failure instead of throwing when the WSL command fails")
    fun reapReportsFailureWhenTheWslCommandFails() {
        val reaped = LightpandaWslProcess.reap(19334, osName = "Windows 11") {
            throw IllegalStateException("wsl.exe not found")
        }
        assertFalse(reaped)
    }

    @Test
    @DisplayName("isWindows is true only for Windows hosts")
    fun isWindowsIsTrueOnlyForWindowsHosts() {
        assertTrue(LightpandaWslProcess.isWindows("Windows 11"))
        assertTrue(LightpandaWslProcess.isWindows("Windows Server 2022"))
        assertFalse(LightpandaWslProcess.isWindows("Linux"))
        assertFalse(LightpandaWslProcess.isWindows("Mac OS X"))
    }

    @Test
    @DisplayName("reap ignores an invalid port")
    fun reapIgnoresAnInvalidPort() {
        var called = false
        val reaped = LightpandaWslProcess.reap(0, osName = "Windows 11") {
            called = true
            true
        }
        assertFalse(reaped)
        assertFalse(called)
    }
}
