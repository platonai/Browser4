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

class CloakBrowserBinaryResolverTest {

    private val executableName =
        if (System.getProperty("os.name").lowercase().contains("win")) "chrome.exe" else "chrome"

    @Test
    @DisplayName("an explicit cloakbrowser.path wins over install-dir discovery")
    fun resolveBinaryHonoursConfiguredPath(@TempDir tempDir: Path) {
        val fake = Files.writeString(tempDir.resolve(executableName), "MZ")
        check(fake.toFile().setExecutable(true)) { "failed to make fixture executable" }
        val conf = MutableConfig().apply {
            set(CloakBrowserBinaryResolver.CLOAKBROWSER_PATH_PROPERTY, fake.toString())
        }

        assertEquals(fake.toAbsolutePath(), CloakBrowserBinaryResolver().resolveBinary(conf))
    }

    @Test
    @DisplayName("a configured path that is missing fails loudly instead of falling back to Chrome")
    fun resolveBinaryThrowsForMissingConfiguredPath(@TempDir tempDir: Path) {
        val missing = tempDir.resolve("no-such-$executableName")
        val conf = MutableConfig().apply {
            set(CloakBrowserBinaryResolver.CLOAKBROWSER_PATH_PROPERTY, missing.toString())
        }

        val exception = assertThrows(IllegalStateException::class.java) {
            CloakBrowserBinaryResolver().resolveBinary(conf)
        }
        assertTrue(exception.message!!.contains("CloakBrowser"), "message: ${exception.message}")
    }

    @Test
    @DisplayName("the newest chromium-<version> install dir is preferred")
    fun resolveBinaryPrefersNewestVersionDirectory(@TempDir tempDir: Path) {
        val older = Files.createDirectories(
            tempDir.resolve("chromium-146.0.7680.100.0").resolve("chrome-win")
        ).resolve(executableName)
        val newer = Files.createDirectories(
            tempDir.resolve("chromium-150.0.7680.10.0").resolve("chrome-win")
        ).resolve(executableName)
        for (binary in listOf(older, newer)) {
            Files.writeString(binary, "MZ")
            check(binary.toFile().setExecutable(true)) { "failed to make fixture executable" }
        }

        val resolved = CloakBrowserBinaryResolver(tempDir).resolveBinary(null)

        assertEquals(newer.toAbsolutePath(), resolved)
    }

    @Test
    @DisplayName("a binary placed directly in the install root is used as a fallback")
    fun resolveBinaryFallsBackToInstallRoot(@TempDir tempDir: Path) {
        val binary = Files.writeString(tempDir.resolve(executableName), "MZ")
        check(binary.toFile().setExecutable(true)) { "failed to make fixture executable" }

        assertEquals(binary.toAbsolutePath(), CloakBrowserBinaryResolver(tempDir).resolveBinary(null))
    }

    @Test
    @DisplayName("no binary anywhere fails loudly with installation guidance")
    fun resolveBinaryThrowsWhenNothingIsInstalled(@TempDir tempDir: Path) {
        val exception = assertThrows(IllegalStateException::class.java) {
            CloakBrowserBinaryResolver(tempDir).resolveBinary(null)
        }
        assertTrue(exception.message!!.contains("CloakBrowser binary not found"), "message: ${exception.message}")
    }

    @Test
    @DisplayName("CloakBrowser owns its fingerprint: Browser4 stealth is not injectable")
    fun stealthIsNotInjectable() {
        assertFalse(CloakBrowserBinaryResolver().stealthInjectable)
    }

    @Test
    @DisplayName("CloakBrowser is a Chromium build, so it launches through the Chromium path")
    fun isChromiumBased() {
        assertTrue(CloakBrowserBinaryResolver().isChromiumBased)
    }
}
