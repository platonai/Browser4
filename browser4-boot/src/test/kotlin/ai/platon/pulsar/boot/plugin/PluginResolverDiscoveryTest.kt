package ai.platon.pulsar.boot.plugin

import ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolverRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

/**
 * [PluginClasspathEnhancer] is the product's entry point for an edition jar: it wraps the
 * classpath in a `URLClassLoader` before Spring starts. This test walks that path end to end —
 * a jar in `plugins/` contributes a [BrowserBinaryResolver], and closing the enhancer takes it
 * away again.
 *
 * Without [BrowserBinaryResolverRegistry.registerProviderClassLoader] wired in
 * [PluginClasspathEnhancer.enhance], the jar is on the classpath but the registry never looks
 * at that loader, so the resolver is silently absent.
 */
@DisplayName("Browser resolvers contributed by a plugins/ jar")
@Tag("Unit")
@Tag("Fast")
class PluginResolverDiscoveryTest {

    @TempDir
    lateinit var tempDir: Path

    private var originalContextLoader: ClassLoader? = null

    @AfterEach
    fun tearDown() {
        PluginClasspathEnhancer.close()
        Thread.currentThread().contextClassLoader = originalContextLoader
        BrowserBinaryResolverRegistry.resetForTest()
    }

    @Test
    @DisplayName("enhance discovers the resolver and close removes it")
    fun pluginJarContributesAResolver() {
        val pluginsDir = tempDir.resolve("plugins")
        Files.createDirectories(pluginsDir)
        writeResolverJar(pluginsDir.resolve("enhancer-test-browser.jar"))

        originalContextLoader = Thread.currentThread().contextClassLoader
        BrowserBinaryResolverRegistry.resetForTest()
        assertFalse(PLUGIN_ID in installedIds(), "before enhance: resolver should be absent, got ${installedIds()}")

        PluginClasspathEnhancer.enhance(pluginsDir)

        assertTrue(PLUGIN_ID in installedIds(), "after enhance: expected $PLUGIN_ID, got ${installedIds()}")

        PluginClasspathEnhancer.close()
        BrowserBinaryResolverRegistry.resetForTest()

        assertFalse(PLUGIN_ID in installedIds(), "after close: $PLUGIN_ID should be gone, got ${installedIds()}")
    }

    @Test
    @DisplayName("enhance finds both plugins/ resolvers and builtin Chrome")
    fun builtinChromeIsStillPresentNextToPluginResolvers() {
        val pluginsDir = tempDir.resolve("plugins")
        Files.createDirectories(pluginsDir)
        writeResolverJar(pluginsDir.resolve("enhancer-test-browser.jar"))

        originalContextLoader = Thread.currentThread().contextClassLoader
        BrowserBinaryResolverRegistry.resetForTest()

        PluginClasspathEnhancer.enhance(pluginsDir)

        val ids = installedIds()
        assertTrue("chrome" in ids, "Chrome builtin should still be present alongside plugin resolvers, got $ids")
        assertTrue(PLUGIN_ID in ids, "Plugin resolver $PLUGIN_ID should be discovered, got $ids")
    }

    // ---- Helpers ----

    private fun installedIds(): List<String> =
        BrowserBinaryResolverRegistry.all().map { it.id }

    /** A jar with no plugin manifest: loaded as-is, so only the SPI entry matters here. */
    private fun writeResolverJar(jarPath: Path) {
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        }
        JarOutputStream(Files.newOutputStream(jarPath), manifest).use { jos ->
            jos.putNextEntry(JarEntry(RESOLVER_CLASS_ENTRY))
            jos.write(resolverClassBytes())
            jos.closeEntry()
            jos.putNextEntry(JarEntry(SERVICES_ENTRY))
            jos.write(EnhancerTestResolver::class.java.name.toByteArray(Charsets.UTF_8))
            jos.closeEntry()
        }
    }

    private fun resolverClassBytes(): ByteArray =
        EnhancerTestResolver::class.java.getResourceAsStream("/$RESOLVER_CLASS_ENTRY")
            ?.use { it.readBytes() }
            ?: error("$RESOLVER_CLASS_ENTRY is missing from the test classpath")

    private companion object {
        const val PLUGIN_ID = "enhancer-test-browser"
        const val RESOLVER_CLASS_ENTRY = "ai/platon/pulsar/boot/plugin/EnhancerTestResolver.class"
        const val SERVICES_ENTRY =
            "META-INF/services/ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolver"
    }
}
