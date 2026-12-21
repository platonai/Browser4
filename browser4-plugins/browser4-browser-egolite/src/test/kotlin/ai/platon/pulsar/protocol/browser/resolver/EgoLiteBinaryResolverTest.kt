package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.pulsar.common.config.MutableConfig
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class EgoLiteBinaryResolverTest {

    private val resolver = BrowserBinaryResolverRegistry.egoLiteResolver as EgoLiteBinaryResolver

    // -- resolveBinary priority -----------------------------------------------

    @Test
    fun resolveBinaryHonoursConfiguredEgoPath(@TempDir tempDir: Path) {
        val fakeEgo = Files.writeString(tempDir.resolve("ego.exe"), "MZ")
        check(fakeEgo.toFile().setExecutable(true)) { "failed to make fixture executable" }
        val conf = MutableConfig().apply { set(EgoLiteBinaryResolver.EGO_PATH_PROPERTY, fakeEgo.toString()) }

        val resolved = resolver.resolveBinary(conf)

        assertEquals(fakeEgo.toAbsolutePath(), resolved)
    }

    @Test
    fun resolveBinaryReturnsNullForNonExecutableConfiguredPath(@TempDir tempDir: Path) {
        val missing = tempDir.resolve("no-such-ego.exe")
        val conf = MutableConfig().apply { set(EgoLiteBinaryResolver.EGO_PATH_PROPERTY, missing.toString()) }

        assertNull(resolver.resolveBinary(conf))
    }

    // -- postLaunchHook WebRTC policy -----------------------------------------

    @Test
    @org.junit.jupiter.api.DisplayName("WebRTC IP policy preference is written into a fresh profile")
    fun webRtcPolicyWrittenIntoFreshProfile(@TempDir tempDir: Path) {
        resolver.postLaunchHook(tempDir)

        val preferences = tempDir.resolve("Default").resolve("Preferences")
        assertTrue(Files.isRegularFile(preferences))
        val root = ObjectMapper().readTree(Files.readString(preferences))
        assertEquals(
            EgoLiteBinaryResolver.WEBRTC_IP_HANDLING_POLICY_VALUE,
            root.get("webrtc").get("ip_handling_policy").asText()
        )
    }

    @Test
    @org.junit.jupiter.api.DisplayName("WebRTC IP policy merge preserves existing preferences")
    fun webRtcPolicyMergePreservesExistingPreferences(@TempDir tempDir: Path) {
        val preferences = tempDir.resolve("Default").resolve("Preferences")
        Files.createDirectories(preferences.parent)
        Files.writeString(preferences, """{"homepage": "https://example.com"}""")

        resolver.postLaunchHook(tempDir)

        val root = ObjectMapper().readTree(Files.readString(preferences))
        assertEquals("https://example.com", root.get("homepage").asText())
        assertEquals(
            EgoLiteBinaryResolver.WEBRTC_IP_HANDLING_POLICY_VALUE,
            root.get("webrtc").get("ip_handling_policy").asText()
        )
    }

    @Test
    @org.junit.jupiter.api.DisplayName("an existing WebRTC IP policy preference always wins")
    fun webRtcPolicyKeepsExistingPreferenceValue(@TempDir tempDir: Path) {
        val preferences = tempDir.resolve("Default").resolve("Preferences")
        Files.createDirectories(preferences.parent)
        Files.writeString(preferences, """{"webrtc": {"ip_handling_policy": "default"}}""")

        resolver.postLaunchHook(tempDir)

        val root = ObjectMapper().readTree(Files.readString(preferences))
        assertEquals("default", root.get("webrtc").get("ip_handling_policy").asText())
    }
}
