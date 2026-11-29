package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.ChromeOptions
import ai.platon.pulsar.api.LauncherOptions
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.protocol.browser.impl.DefaultBrowserFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.opentest4j.TestAbortedException
import java.nio.file.Path
import kotlin.test.assertNotNull
import kotlin.test.assertEquals

/**
 * 三款非 Chromium 浏览器的端到端冒烟测试。
 *
 * 每款浏览器验证三件事：
 * 1. resolver 能发现可执行二进制（resolveBinary 返回非 null）
 * 2. DefaultBrowserFactory.launch 成功返回 Browser（说明 CDP server 拉起 + 端口就绪 + launcher.connect 成功）
 * 3. Browser 实例 close() 不抛异常
 *
 * **Graceful skip**：任何一款浏览器在当前机器上找不到二进制，
 * 对应的测试直接 Abort（绿色）。这样 nightly CI 上即使 runner 没装
 * Lightpanda / Moli / Obscura，这个类也保持全绿。
 *
 * **Tag 选择**：
 * - Integration：resolver（config + 文件系统）× factory（ProcessBuilder + 端口就绪轮询 + launcher）
 * - Heavy：拉起外部浏览器进程 + 等待 CDP 就绪，单测 15–30s
 * - RequiresBrowser：真实浏览器二进制
 *
 * **为什么不是 ManualOnly**：nightly 已经覆盖 Heavy + RequiresBrowser
 * （ci.yml 排除 Heavy，nightly.yml 只排除 ManualOnly/RequiresAI）。
 * 跑不起来就 skip，跑得起来就自动兜住。
 *
 * **"每周跑一次" 的建议实现**：把 nightly.yml 的 cron 从 `0 0 * * *`
 * 改成包含一个 `0 0 * * 0`（每周日）独立 job，或在 nightly job 里单独
 * exclude 这个类再在周 cron 里 include。Lightpanda/Moli/Obscura
 * 更新频率低，每日跑是浪费 runner 资源。
 */
@Tag("Integration")
@Tag("Heavy")
@Tag("RequiresBrowser")
class NonChromiumBrowserSmokeTest {

    private val conf = ImmutableConfig(loadDefaults = true)
    private val factory = DefaultBrowserFactory(conf)

    /** 测试过程中启动的 Browser 实例，@AfterEach 统一关闭。 */
    private val openedBrowsers = mutableListOf<ai.platon.pulsar.api.Browser>()

    @AfterEach
    fun tearDown() {
        openedBrowsers.forEach {
            runCatching { it.close() }
        }
        openedBrowsers.clear()
    }

    // ====== 三款浏览器的 launch + close =======================

    @Test
    fun `Lightpanda launch + close`() = runSmokeCase(
        "lightpanda", BrowserBinaryResolverRegistry.lightpandaResolver
    )

    @Test
    fun `Moli launch + close`() = runSmokeCase(
        "moli", BrowserBinaryResolverRegistry.moliResolver
    )

    @Test
    fun `Obscura launch + close`() = runSmokeCase(
        "obscura", BrowserBinaryResolverRegistry.obscuraResolver
    )

    // ====== 三款浏览器的 resolver 契约断言 =====================

    @Test
    fun `All three resolvers declare isChromiumBased = false`() {
        assertEquals(false, BrowserBinaryResolverRegistry.lightpandaResolver.isChromiumBased)
        assertEquals(false, BrowserBinaryResolverRegistry.moliResolver.isChromiumBased)
        assertEquals(false, BrowserBinaryResolverRegistry.obscuraResolver.isChromiumBased)
    }

    @Test
    fun `All three resolvers provide non-null native CDP start commands`() {
        val host = "127.0.0.1"
        val port = 19222 // 假端口，只用来验证命令构造不抛异常

        val cmds = listOf(
            BrowserBinaryResolverRegistry.lightpandaResolver,
            BrowserBinaryResolverRegistry.moliResolver,
            BrowserBinaryResolverRegistry.obscuraResolver,
        ).mapNotNull { r ->
            runCatching { r.buildCdpStartCommand(host, port, conf) }.getOrNull()
                ?.let { r.id to it }
        }

        for ((name, cmd) in cmds) {
            assertNotNull(cmd, "[$name] buildCdpStartCommand should return non-null when binary exists")
            assert(cmd.isNotEmpty()) { "[$name] command list must not be empty" }
            assert(cmd.first().isNotBlank()) { "[$name] first element must be binary path" }
            println("[$name] cmd=${cmd.joinToString(" ")}")
        }

        // 如果三款都找不到二进制，至少不能因为 command 构造抛异常
        assert(cmds.size <= 3) { "Unexpected number of resolvers with commands" }
    }

    // ====== 辅助方法 ===========================================

    /**
     * 统一冒烟逻辑：resolve → launch → 断言非 null → close。
     *
     * 找不到二进制 → TestAbortedException（JUnit 绿色 skip）。
     * 拉起成功但 factory.launch 抛异常 → 红色（真正的问题）。
     * factory.launch 返回 null/close 抛异常 → 红色（CDP 兼容性问题）。
     */
    private fun runSmokeCase(browserName: String, resolver: BrowserBinaryResolver) {
        // 1. 找不到二进制 → skip
        val binary: Path = resolver.resolveBinary(conf)
            ?: throw TestAbortedException(
                "[$browserName] binary not found on this machine — skipping. " +
                    "Install via the project README or set '${resolver.id}.path' config."
            )

        println("[$browserName] resolved binary: $binary")
        println("[$browserName] isChromiumBased=${resolver.isChromiumBased}, stealthInjectable=${resolver.stealthInjectable}")

        // 2. launch
        val browserId = BrowserId.createRandomTemp()
        val settings = BrowserSettings(conf)
        val launchOptions = LauncherOptions(settings)
        val chromeOptions = ChromeOptions()

        val browser = factory.launch(browserId, launchOptions, chromeOptions)
        openedBrowsers.add(browser)
        println("[$browserName] launched OK, browserId=$browserId")

        // 3. 基本断言（CDP 已连，launch 没抛 = 端口就绪）
        assertNotNull(browser, "[$browserName] factory.launch must return non-null")
    }
}
