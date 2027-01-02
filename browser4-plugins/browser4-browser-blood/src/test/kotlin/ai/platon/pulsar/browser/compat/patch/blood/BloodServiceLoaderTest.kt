package ai.platon.pulsar.browser.compat.patch.blood

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.chrome.PulsarBrowser
import ai.platon.pulsar.chrome.util.ChromeServiceException
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.protocol.browser.resolver.BloodBinaryResolver
import ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolver
import ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolverRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceLoader

/** Verifies the Blood resolver jar is discoverable through ServiceLoader. */
@Tag("Unit")
@Tag("Fast")
class BloodServiceLoaderTest {

    @Test
    @DisplayName("ServiceLoader discovers BloodBinaryResolver from this jar")
    fun serviceLoaderDiscoversBloodResolver() {
        val found = ServiceLoader.load(BrowserBinaryResolver::class.java)
            .filter { it.id == "blood" }.toList()

        assertEquals(1, found.size, "Expected exactly one blood resolver, found: $found")
        assertEquals("blood", found.first().id)
        assertEquals(setOf("blood", "blood-browser", "blood browser"), found.first().channelAliases)
        assertTrue(
            found.first().stealthInjectable,
            "Blood has no built-in stealth; Browser4's standard stealth injection applies",
        )
        assertFalse(BrowserBinaryResolverRegistry.isFingerprintBrowserChannel("blood"))
        assertTrue(BrowserBinaryResolverRegistry.stealthAppliesTo("blood"))
        assertFalse(found.first().isChromiumBased, "Blood is not Chromium-based")
    }

    @Test
    @DisplayName("Registry all() includes Blood via ServiceLoader discovery")
    fun registryAllIncludesBlood() {
        val blood = BrowserBinaryResolverRegistry.all().firstOrNull { it.id == "blood" }
        assertNotNull(blood, "blood resolver should appear in Registry.all() via ServiceLoader")
        assertTrue(blood is BloodBinaryResolver, "Expected BloodBinaryResolver, got ${blood!!::class.qualifiedName}")
    }

    @Test
    @DisplayName("Blood resolver builds the Blood CDP server command")
    fun resolverBuildsBloodCdpStartCommand(@TempDir tempDir: Path) {
        val binary = tempDir.resolve("blood-browser")
        Files.writeString(binary, "#!/bin/sh\nexit 0\n")
        assertTrue(binary.toFile().setExecutable(true), "temp Blood binary must be executable")

        val previous = System.getProperty(BloodBinaryResolver.BLOOD_PATH_PROPERTY)
        System.setProperty(BloodBinaryResolver.BLOOD_PATH_PROPERTY, binary.toString())
        try {
            val resolver = BloodBinaryResolver()
            val conf = ImmutableConfig(loadDefaults = true)
            val cmd = resolver.buildCdpStartCommand("127.0.0.1", 9222, conf)

            assertEquals(binary.toAbsolutePath().toString(), cmd.first())
            assertTrue(cmd.containsAll(listOf("serve", "--cdp", "--host", "127.0.0.1", "--port", "9222")))
        } finally {
            if (previous == null) {
                System.clearProperty(BloodBinaryResolver.BLOOD_PATH_PROPERTY)
            } else {
                System.setProperty(BloodBinaryResolver.BLOOD_PATH_PROPERTY, previous)
            }
        }
    }

    @Test
    @DisplayName("connectCdp reads /json/version from cdpHost and wraps its advertised WebSocket service")
    fun connectCdpUsesConfiguredHost() {
        if (!isLinuxHost()) {
            assumeTrue(canBindLoopbackAlias(), "127.0.0.2 cannot be bound on this non-Linux host")
        }
        withVersionServer("127.0.0.2", body = { port -> bloodVersionJson(port, host = "127.0.0.2") }) { port ->
            val browser = BloodBinaryResolver().connectCdp(
                BrowserId.external("blood-resolver-test"),
                "127.0.0.2",
                port,
                BrowserSettings(),
            )
            try {
                val pulsarBrowser = browser as? PulsarBrowser
                    ?: error("Expected PulsarBrowser, got ${browser::class.qualifiedName}")
                assertEquals("127.0.0.2", pulsarBrowser.host)
                assertEquals(port, pulsarBrowser.port)
                assertTrue(
                    pulsarBrowser.chrome is BloodChromeService,
                    "Expected BloodChromeService, got ${pulsarBrowser.chrome::class.qualifiedName}",
                )
            } finally {
                runCatching { browser.close() }
            }
        }
    }

    private fun isLinuxHost(): Boolean =
        System.getProperty("os.name").orEmpty().contains("Linux", ignoreCase = true)

    private fun canBindLoopbackAlias(): Boolean =
        try {
            ServerSocket(0, 0, InetAddress.getByName("127.0.0.2")).use { true }
        } catch (_: IOException) {
            false
        }

    @Test
    @DisplayName("connectCdp fails instead of falling back to localhost when cdpHost has no endpoint")
    fun connectCdpRejectsUnreachableConfiguredHost() {
        withVersionServer("127.0.0.1", body = { port -> bloodVersionJson(port) }) { port ->
            assertThrows(ChromeServiceException::class.java) {
                BloodBinaryResolver().connectCdp(
                    BrowserId.external("blood-resolver-wrong-host"),
                    "127.0.0.2",
                    port,
                    BrowserSettings(),
                )
            }
        }
    }

    @Test
    @DisplayName("connectCdp rejects token-protected and non-ws Blood endpoints")
    fun connectCdpRejectsUnsupportedEndpoints() {
        val resolver = BloodBinaryResolver()
        withVersionServer("127.0.0.1", status = 401, body = { port -> bloodVersionJson(port) }) { port ->
            assertThrows(ChromeServiceException::class.java) {
                resolver.connectCdp(BrowserId.external("blood-token-401"), "127.0.0.1", port, BrowserSettings())
            }
        }
        withVersionServer("127.0.0.1", body = { port -> bloodVersionJson(port, scheme = "wss") }) { port ->
            assertThrows(ChromeServiceException::class.java) {
                resolver.connectCdp(BrowserId.external("blood-wss"), "127.0.0.1", port, BrowserSettings())
            }
        }
        withVersionServer("127.0.0.1", body = { port -> bloodVersionJson(port, query = "?token=secret") }) { port ->
            assertThrows(ChromeServiceException::class.java) {
                resolver.connectCdp(BrowserId.external("blood-token-query"), "127.0.0.1", port, BrowserSettings())
            }
        }
    }
}
