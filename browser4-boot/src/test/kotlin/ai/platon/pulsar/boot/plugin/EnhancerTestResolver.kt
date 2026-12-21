package ai.platon.pulsar.boot.plugin

import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolver
import java.nio.file.Path

/**
 * A minimal [BrowserBinaryResolver] used as the SPI provider in
 * [PluginResolverDiscoveryTest]. The class lives on the boot test classpath so the
 * test can copy its bytes into a synthetic jar; discovery itself keys on the
 * `META-INF/services` entry written into that jar.
 */
class EnhancerTestResolver : BrowserBinaryResolver {
    override val id: String = "enhancer-test-browser"
    override val channelAliases: Set<String> = setOf("enhancer-test")
    override val stealthInjectable: Boolean = true
    override val isChromiumBased: Boolean = true

    override fun resolveBinary(config: ImmutableConfig?): Path? = null
}
