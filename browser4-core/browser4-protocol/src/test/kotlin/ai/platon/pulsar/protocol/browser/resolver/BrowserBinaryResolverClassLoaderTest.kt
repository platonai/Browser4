package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.pulsar.common.config.ImmutableConfig
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path

/**
 * 验证 [BrowserBinaryResolverRegistry.discoverFromServiceLoader] 在插件场景下的行为。
 *
 * 背景：resolver 已经拆成独立 jar，下一步要把它们（以及 ghostcursor 之类的可选实现）
 * 移到 `browser4-plugins` 下，由宿主在运行时按需装载。插件 jar 通常由独立的
 * URLClassLoader 加载，父加载器看不到插件里的类 —— 只有把该 loader 设为
 * contextClassLoader 才可能被发现。本测试锁住这条链路。
 *
 * 为了让「插件里的类只有插件 loader 能看到」这一前提成立，
 * [HidingClassLoader] 会把指定的类名从父加载器中屏蔽掉。
 */
class BrowserBinaryResolverClassLoaderTest {

    @Test
    @DisplayName("contextClassLoader 上动态安装的 resolver 会被发现")
    fun discoversResolverInstalledOnContextClassLoader(@TempDir tmp: Path) {
        val pluginDir = tmp.resolve("plugin")
        installClass(pluginDir, PluginOnlyTestResolver::class.java)
        writeServiceRegistration(pluginDir, PluginOnlyTestResolver::class.java.name)

        val name = PluginOnlyTestResolver::class.java.name
        val hidden = setOf(name)
        URLClassLoader(pluginUrls(pluginDir), HidingClassLoader(interfaceClassLoader(), hidden)).use { pluginLoader ->
            // 前置校验：确保测试真的有鉴别力 —— 父加载器看不到这个类，只有插件 loader 能看到。
            // 否则下面的断言即使 ServiceLoader 走的是父加载器也会通过，测试就是空转的。
            assertThrows(ClassNotFoundException::class.java) {
                Class.forName(name, false, pluginLoader.parent)
            }
            assertDoesNotThrow {
                Class.forName(name, false, pluginLoader)
            }

            withContextClassLoader(pluginLoader) {
                val ids = BrowserBinaryResolverRegistry.discoverFromServiceLoader().map { it.id }
                assertTrue(
                    ids.contains(PluginOnlyTestResolver::class.java.getDeclaredConstructor().newInstance().id),
                    "插件目录里的 resolver 应当被发现，实际发现: $ids"
                )
            }
        }
    }

    @Test
    @DisplayName("未设为 contextClassLoader 的插件 jar 不会被发现")
    fun pluginJarNotSetAsContextClassLoaderIsNotDiscovered(@TempDir tmp: Path) {
        val pluginDir = tmp.resolve("passive-plugin")
        installClass(pluginDir, PluginOnlyTestResolver::class.java)
        writeServiceRegistration(pluginDir, PluginOnlyTestResolver::class.java.name)

        val hidden = setOf(PluginOnlyTestResolver::class.java.name)
        URLClassLoader(pluginUrls(pluginDir), HidingClassLoader(interfaceClassLoader(), hidden)).use { pluginLoader ->
            // 不设置 contextClassLoader —— 模拟宿主忘了切上下文
            withContextClassLoader(interfaceClassLoader()) {
                val ids = BrowserBinaryResolverRegistry.discoverFromServiceLoader().map { it.id }
                assertFalse(
                    ids.contains(PluginOnlyTestResolver::class.java.getDeclaredConstructor().newInstance().id),
                    "没有通过 contextClassLoader 暴露的插件 jar 不应被发现，实际发现: $ids"
                )
            }
        }
    }

    @Test
    @DisplayName("同一个插件 jar 里的多个 resolver 会被全部发现")
    fun discoversAllResolversFromSinglePluginLoader(@TempDir tmp: Path) {
        val pluginDir = tmp.resolve("multi-plugin")
        installClass(pluginDir, PluginOnlyTestResolver::class.java)
        installClass(pluginDir, SecondPluginOnlyTestResolver::class.java)
        writeServiceRegistration(
            pluginDir,
            PluginOnlyTestResolver::class.java.name,
            SecondPluginOnlyTestResolver::class.java.name
        )

        val hidden = setOf(
            PluginOnlyTestResolver::class.java.name,
            SecondPluginOnlyTestResolver::class.java.name
        )
        URLClassLoader(pluginUrls(pluginDir), HidingClassLoader(interfaceClassLoader(), hidden)).use { pluginLoader ->
            withContextClassLoader(pluginLoader) {
                val expected = setOf(
                    PluginOnlyTestResolver::class.java.getDeclaredConstructor().newInstance().id,
                    SecondPluginOnlyTestResolver::class.java.getDeclaredConstructor().newInstance().id
                )
                val ids = BrowserBinaryResolverRegistry.discoverFromServiceLoader().map { it.id }.toSet()
                assertTrue(ids.containsAll(expected), "期望 $expected 全部被发现，实际发现: $ids")
            }
        }
    }

    @Test
    @DisplayName("同一 id 在多个 classLoader 可见时只保留一个")
    fun sameIdVisibleThroughMultipleLoadersIsDeduplicated(@TempDir tmp: Path) {
        // 自身 loader 已经能发现的一部分 provider，再通过插件 loader 注册一遍，
        // 两个 loader 都会产出同 id 的实例，结果必须去重。
        val pluginDir = tmp.resolve("duplicate-plugin")
        writeServiceRegistration(pluginDir, DefaultChromiumBinaryResolver::class.java.name)

        URLClassLoader(pluginUrls(pluginDir), interfaceClassLoader()).use { pluginLoader ->
            withContextClassLoader(pluginLoader) {
                val ids = BrowserBinaryResolverRegistry.discoverFromServiceLoader().map { it.id }
                assertEquals(ids.size, ids.distinct().size, "同一 id 不应重复出现: $ids")
            }
        }
    }

    @Test
    @DisplayName("损坏的服务注册不会中断整个发现流程")
    fun brokenServiceRegistrationDoesNotAbortDiscovery(@TempDir tmp: Path) {
        val pluginDir = tmp.resolve("broken-plugin")
        // 类名不存在 —— 触发 ServiceConfigurationError
        writeServiceRegistration(pluginDir, "com.example.NoSuchBrowserBinaryResolver")

        URLClassLoader(pluginUrls(pluginDir), interfaceClassLoader()).use { pluginLoader ->
            withContextClassLoader(pluginLoader) {
                var discovered: List<BrowserBinaryResolver> = emptyList()
                assertDoesNotThrow {
                    discovered = BrowserBinaryResolverRegistry.discoverFromServiceLoader()
                }
                assertTrue(
                    discovered.none { it.id.startsWith("com.example") },
                    "损坏的注册不应产出 resolver: ${discovered.map { it.id }}"
                )
            }
        }
    }

    @Test
    @DisplayName("contextClassLoader 为 null 时回退到自身 loader")
    fun nullContextClassLoaderFallsBackToOwnLoader() {
        withContextClassLoader(null) {
            assertDoesNotThrow {
                BrowserBinaryResolverRegistry.discoverFromServiceLoader()
            }
        }
    }

    @Test
    @DisplayName("显式注册的加载器不受调用线程影响")
    fun registeredLoaderIsVisibleFromAnyThread(@TempDir tmp: Path) {
        // 宿主（PluginClasspathEnhancer.enhance）在启动线程上包装 classpath，但首次
        // resolver 查找可能发生在别的线程（早于包装创建的线程池 worker、后台调度线程），
        // 那些线程的 contextClassLoader 是父加载器。显式注册后必须仍然能看到插件。
        val pluginDir = tmp.resolve("thread-scoped-plugin")
        installClass(pluginDir, PluginOnlyTestResolver::class.java)
        writeServiceRegistration(pluginDir, PluginOnlyTestResolver::class.java.name)
        val pluginId = PluginOnlyTestResolver::class.java.getDeclaredConstructor().newInstance().id
        val hidden = setOf(PluginOnlyTestResolver::class.java.name)

        URLClassLoader(pluginUrls(pluginDir), HidingClassLoader(interfaceClassLoader(), hidden)).use { pluginLoader ->
            // 模拟宿主：只在启动线程上设 contextClassLoader，同时显式注册
            withContextClassLoader(pluginLoader) {
                BrowserBinaryResolverRegistry.registerProviderClassLoader(pluginLoader)
            }
            try {
                var otherThreadIds: Set<String> = emptySet()
                val worker = Thread { otherThreadIds = discoveredIds().toSet() }
                worker.contextClassLoader = interfaceClassLoader()
                worker.start()
                worker.join()

                assertTrue(
                    otherThreadIds.contains(pluginId),
                    "显式注册后，其他线程也应发现插件: $otherThreadIds"
                )
            } finally {
                BrowserBinaryResolverRegistry.unregisterProviderClassLoader(pluginLoader)
            }
        }
    }

    @Test
    @DisplayName("注销加载器后插件不再被发现")
    fun unregisteredLoaderDisappearsFromDiscovery(@TempDir tmp: Path) {
        val pluginDir = tmp.resolve("unregister-plugin")
        installClass(pluginDir, PluginOnlyTestResolver::class.java)
        writeServiceRegistration(pluginDir, PluginOnlyTestResolver::class.java.name)
        val pluginId = PluginOnlyTestResolver::class.java.getDeclaredConstructor().newInstance().id
        val hidden = setOf(PluginOnlyTestResolver::class.java.name)

        URLClassLoader(pluginUrls(pluginDir), HidingClassLoader(interfaceClassLoader(), hidden)).use { pluginLoader ->
            withContextClassLoader(interfaceClassLoader()) {
                BrowserBinaryResolverRegistry.registerProviderClassLoader(pluginLoader)
                try {
                    assertTrue(discoveredIds().contains(pluginId), "注册后应能发现: ${discoveredIds()}")
                } finally {
                    BrowserBinaryResolverRegistry.unregisterProviderClassLoader(pluginLoader)
                }
                assertFalse(
                    discoveredIds().contains(pluginId),
                    "注销后不应再发现: ${discoveredIds()}"
                )
            }
        }
    }

    // -- helpers ---------------------------------------------------------------

    private fun discoveredIds(): List<String> =
        BrowserBinaryResolverRegistry.discoverFromServiceLoader().map { it.id }

    private fun interfaceClassLoader(): ClassLoader = BrowserBinaryResolver::class.java.classLoader

    private fun pluginUrls(pluginDir: Path) = arrayOf(pluginDir.toUri().toURL())

    private fun <T> withContextClassLoader(loader: ClassLoader?, block: () -> T): T {
        val previous = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = loader
        try {
            return block()
        } finally {
            Thread.currentThread().contextClassLoader = previous
        }
    }

    /** 把测试 classpath 上的 class 文件复制到插件目录，模拟「只有插件 loader 能看到」。 */
    private fun installClass(pluginDir: Path, type: Class<*>) {
        val entry = type.name.replace('.', '/') + ".class"
        val target = pluginDir.resolve(entry)
        Files.createDirectories(target.parent)
        val resource = type.classLoader?.getResourceAsStream(entry)
            ?: type.getResourceAsStream("/$entry")
            ?: error("找不到 $entry 的字节码")
        resource.use { input ->
            Files.newOutputStream(target).use { output -> input.copyTo(output) }
        }
    }

    private fun writeServiceRegistration(pluginDir: Path, vararg implementations: String) {
        val file = pluginDir.resolve("META-INF/services/${BrowserBinaryResolver::class.java.name}")
        Files.createDirectories(file.parent)
        Files.write(file, implementations.toList())
    }

    /** 把指定类名从父加载器中屏蔽，模拟父加载器看不到插件里的类。 */
    private class HidingClassLoader(parent: ClassLoader, private val hidden: Set<String>) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name in hidden) {
                throw ClassNotFoundException(name)
            }
            return super.loadClass(name, resolve)
        }
    }
}

/** 只存在于插件目录里的测试用 resolver。 */
class PluginOnlyTestResolver : BrowserBinaryResolver {
    override val id: String = "plugin-only-test"
    override val channelAliases: Set<String> = setOf("plugin-only-test")
    override val stealthInjectable: Boolean = false

    override fun resolveBinary(config: ImmutableConfig?): Path? = null
}

/** 第二个只存在于插件目录里的测试用 resolver，用于验证单 jar 多实现。 */
class SecondPluginOnlyTestResolver : BrowserBinaryResolver {
    override val id: String = "second-plugin-only-test"
    override val channelAliases: Set<String> = setOf("second-plugin-only-test")
    override val stealthInjectable: Boolean = false

    override fun resolveBinary(config: ImmutableConfig?): Path? = null
}
