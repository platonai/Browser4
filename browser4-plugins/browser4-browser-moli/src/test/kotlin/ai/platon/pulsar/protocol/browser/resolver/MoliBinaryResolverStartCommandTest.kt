package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.config.MutableConfig
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * `moli.http-max-host-connections` 是诊断用的连接池开关：默认不出现，配置为正整数时
 * 才追加到 `moli serve` 命令行。E1（同 profile 多 tab 时延）的判别实验依赖这条透传，
 * 所以这里锁住「配置了就有、没配置就没有」两个方向。
 */
class MoliBinaryResolverStartCommandTest {

    private val resolver = MoliBinaryResolver()

    @Test
    @DisplayName("moli.http-max-host-connections adds the engine flag")
    fun httpMaxHostConnectionsAddsFlag() {
        val cmd = resolver.buildCdpStartCommand("127.0.0.1", 9222, config("32"))

        val index = cmd.indexOf("--http-max-host-connections")
        assertTrue(index >= 0, "expected the flag in $cmd")
        assertTrue(cmd.getOrNull(index + 1) == "32", "expected the configured value in $cmd")
    }

    @Test
    @DisplayName("moli.http-max-host-connections is absent by default")
    fun httpMaxHostConnectionsAbsentByDefault() {
        val unset = resolver.buildCdpStartCommand("127.0.0.1", 9222, config(null))
        assertFalse(unset.contains("--http-max-host-connections"), "unset config must not add the flag: $unset")

        val zero = resolver.buildCdpStartCommand("127.0.0.1", 9222, config("0"))
        assertFalse(zero.contains("--http-max-host-connections"), "0 means 'keep the engine default': $zero")
    }

    @Test
    @DisplayName("moli.layout is on by default and can be turned off for diagnostics")
    fun layoutTogglesTheEngineFlag() {
        val default = resolver.buildCdpStartCommand("127.0.0.1", 9222, config(null))
        assertTrue(default.contains("--layout"), "layout is needed for click/screenshot: $default")

        val off = resolver.buildCdpStartCommand("127.0.0.1", 9222, config(null, layout = "false"))
        assertFalse(off.contains("--layout"), "moli.layout=false must drop the flag: $off")
    }

    private fun config(httpMaxHostConnections: String?, layout: String? = null): ImmutableConfig {
        // MutableConfig 持有自己的 MultiSourceProperties；ImmutableConfig.copy 会丢掉内存值，
        // 所以这里必须用 MutableConfig 写入，而不是构造一个已有 props 的 ImmutableConfig。
        val conf = MutableConfig()
        // resolveBinary 需要一个可执行文件；用当前 JVM 的 java 可执行文件代替真实 moli 二进制。
        conf.set("moli.path", javaExecutable().toString())
        httpMaxHostConnections?.let { conf.set("moli.http-max-host-connections", it) }
        layout?.let { conf.set("moli.layout", it) }
        return conf
    }

    private fun javaExecutable(): Path {
        val name = if (System.getProperty("os.name").lowercase().contains("win")) "java.exe" else "java"
        return Path.of(System.getProperty("java.home"), "bin", name).toAbsolutePath()
    }
}
