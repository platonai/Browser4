package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.browser4.common.B4Constants
import ai.platon.pulsar.common.config.ImmutableConfig
import org.slf4j.LoggerFactory
import java.util.ServiceConfigurationError
import java.util.ServiceLoader
import java.util.concurrent.ConcurrentHashMap

/**
 * BrowserBinaryResolver 注册表。
 *
 * 解析策略（三级合并，按 [BrowserBinaryResolver.id] 去重）：
 *
 * 1. **配置优先** —— 启动时从全局 [ImmutableConfig] 读取
 *    `browser.channels = chrome, ego-lite, edge, ...`，为每个声明的 channel
 *    构造 [ConfigDrivenBrowserResolver]。channel 的所有属性
 *    （aliases / stealth / binary / post-launch）都在
 *    `browser.channel.<name>.*` 配置块里声明。
 *
 * 2. **ServiceLoader 发现** —— 扫描 classpath 上实现了 [BrowserBinaryResolver]
 *    的服务注册（`META-INF/services/ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolver`）。
 *    每个浏览器可以独立成一个 jar（类似 Spring Boot starter），在 pom.xml 里声明依赖即启用，
 *    无需改源码、无需重新编译核心模块。
 *
 * 3. **代码兜底** —— 对于配置和 ServiceLoader 都没覆盖到的 channel，回退到内建的
 *    [DefaultChromiumBinaryResolver] 等。
 *
 * 同 [BrowserBinaryResolver.id] 只保留优先级最高的那个：配置 > ServiceLoader > 内建。
 *
 * 调用方：[ai.platon.pulsar.protocol.browser.impl.DefaultBrowserFactory]
 * 以及需要判断浏览器通道属性的场景（如 stealth 是否应注入）。
 */
object BrowserBinaryResolverRegistry {

    private val logger = LoggerFactory.getLogger(BrowserBinaryResolverRegistry::class.java)

    /**
     * 内建代码注册 resolver —— 作为配置和 ServiceLoader 都未覆盖时的兜底。
     *
     * 所有内建 resolver 都可以被配置或 ServiceLoader 里同 id 的实现覆盖。
     * 历史上 Brave / Ego Lite / Lightpanda / Moli / Obscura / CloakBrowser 曾
     * 硬编码在此列表里，2026-11 起全部拆到各自的独立 jar（browser4-browser-*），
     * 通过 ServiceLoader 发现；新增浏览器不应再往此列表添加条目，应拆成独立
     * 模块。当前列表只保留 [DefaultChromiumBinaryResolver] 作为 Chrome 通道的兜底。
     */
    private val builtInResolvers: List<BrowserBinaryResolver> = listOf(
        DefaultChromiumBinaryResolver(),
    )

    private val resolversField = mutableListOf<BrowserBinaryResolver>()
    private val resolversLock = Any()

    /**
     * 宿主显式注册的加载器（插件目录动态安装的 jar）。
     *
     * 只靠线程 contextClassLoader 不足以覆盖插件场景：宿主通常在启动线程上包装
     * classpath，而首次 resolver 查找可能发生在别的线程（早于包装创建的线程池
     * worker、后台调度线程），那些线程的 contextClassLoader 是父加载器，看不到插件。
     * 显式注册让发现结果与调用线程无关。
     */
    private val extraClassLoaders: MutableSet<ClassLoader> = ConcurrentHashMap.newKeySet()

    /**
     * 注册一个额外的 provider 加载器，并丢弃已缓存的 resolver 列表。
     *
     * 宿主安装新 jar 后调用（`browser4-boot` 的 `plugins/` 目录就是这么做的），
     * 使发现结果不依赖哪个线程先解析出第一个 driver。
     */
    fun registerProviderClassLoader(loader: ClassLoader) {
        if (extraClassLoaders.add(loader)) {
            logger.info("Registered browser resolver class loader: {}", loader)
            invalidate()
        }
    }

    /** 注销一个加载器并丢弃缓存；插件目录卸载时调用，它贡献的 resolver 随之消失。 */
    fun unregisterProviderClassLoader(loader: ClassLoader) {
        if (extraClassLoaders.remove(loader)) {
            logger.info("Unregistered browser resolver class loader: {}", loader)
            invalidate()
        }
    }

    /**
     * 最终生效的 resolver 列表：配置 > ServiceLoader > 内建兜底，
     * 按 [BrowserBinaryResolver.id] 全局去重。
     *
     * 首次访问时用全局 [ImmutableConfig] 加载；也可通过 [reloadFromConfig] 显式刷新
     * （测试和需要动态变更配置的场景）。
     */
    private val resolvers: List<BrowserBinaryResolver>
        get() = synchronized(resolversLock) {
            if (resolversField.isEmpty()) {
                val globalConf = ImmutableConfig(loadDefaults = true)
                resolversField += discoverFromConfig(globalConf)
                resolversField += discoverFromServiceLoader().filter { r -> r.id !in resolversField.map { it.id } }
                resolversField += builtInResolvers.filter { r -> r.id !in resolversField.map { it.id } }
                if (logger.isDebugEnabled) {
                    logger.debug(
                        "BrowserBinaryResolver registry loaded: {} configured, {} ServiceLoader, {} built-in → {} total",
                        discoverFromConfig(globalConf).size,
                        discoverFromServiceLoader().size,
                        builtInResolvers.size,
                        resolversField.size
                    )
                }
            }
            resolversField.toList()
        }

    /** 显式用指定 config 刷新 resolver 列表（测试辅助 + 运维热加载）。 */
    fun reloadFromConfig(config: ImmutableConfig) = synchronized(resolversLock) {
        val configured = discoverFromConfig(config)
        val serviceLoaded = discoverFromServiceLoader()
        resolversField.clear()
        resolversField += configured
        resolversField += serviceLoaded.filter { r -> r.id !in resolversField.map { it.id } }
        resolversField += builtInResolvers.filter { r -> r.id !in resolversField.map { it.id } }
    }

    /** 丢弃缓存的 resolver 列表，让下次访问重新合并。 */
    private fun invalidate() = synchronized(resolversLock) { resolversField.clear() }

    /** 测试辅助：重置为未加载状态，让下次访问走全局默认 config。跨模块调用（如 browser4-boot 的插件集成测试）需要公开。 */
    fun resetForTest() = invalidate()

    internal fun discoverFromConfig(config: ImmutableConfig): List<BrowserBinaryResolver> {
        val declared = PlaceholderExpander.expandList(config.get("browser.channels"), config)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

        if (declared.isEmpty()) {
            logger.debug("browser.channels not configured — falling back to ServiceLoader + built-in resolvers")
            return emptyList()
        }

        val result = mutableListOf<BrowserBinaryResolver>()
        for (channel in declared) {
            // 用 aliases 键是否存在来判断配置块是否实际声明了（至少要有 aliases）
            val aliasesKey = "browser.channel.$channel.aliases"
            if (config.get(aliasesKey) != null) {
                result += ConfigDrivenBrowserResolver(channel, config)
            } else {
                logger.debug("browser.channel.$channel has no aliases configured — skipping (will rely on ServiceLoader/built-in fallback)")
            }
        }
        return result
    }

    /**
     * 扫描 classpath 上通过 ServiceLoader 注册的 [BrowserBinaryResolver] 实现。
     *
     * 采用与 [ai.platon.browser4.behavior.BrowserBehavior.loadProviders] 相同的容错策略：
     * - 遍历过程中 catch [ServiceConfigurationError]（half-installed jar / 类缺失 / 构造器异常），
     *   降级为「这个 provider 不存在」而不是让整个浏览器启动崩溃
     * - 同时查询当前线程的 contextClassLoader（覆盖插件目录动态安装的 jar）和本类的 classLoader
     * - 以及通过 [registerProviderClassLoader] 显式注册的加载器（覆盖 worker 线程
     *   contextClassLoader 未继承插件 loader 的情况）
     */
    internal fun discoverFromServiceLoader(): List<BrowserBinaryResolver> {
        val loaders = LinkedHashSet<ClassLoader>()
        BrowserBinaryResolverRegistry::class.java.classLoader?.let { loaders += it }
        Thread.currentThread().contextClassLoader?.let { loaders += it }
        loaders += extraClassLoaders

        val found = loaders.flatMap { loader -> loadFromSingleLoader(loader) }

        // 按 id 去重：同 id 的 resolver 可能在多个 classLoader 可见（插件目录 + 父类加载器），
        // 保留第一个发现的即可
        return found.distinctBy { it.id }
    }

    /** 从单个 [loader] 加载，遇到 ServiceConfigurationError 降级跳过。 */
    private fun loadFromSingleLoader(loader: ClassLoader): List<BrowserBinaryResolver> {
        val serviceLoader = ServiceLoader.load(BrowserBinaryResolver::class.java, loader)
        val providers = mutableListOf<BrowserBinaryResolver>()
        val iterator = serviceLoader.iterator()
        while (true) {
            val hasNext = try {
                iterator.hasNext()
            } catch (e: ServiceConfigurationError) {
                logger.warn("Broken BrowserBinaryResolver service registration: {}", e.message)
                false
            }
            if (!hasNext) break
            val provider = try {
                iterator.next()
            } catch (e: ServiceConfigurationError) {
                logger.warn("Broken BrowserBinaryResolver service registration: {}", e.message)
                continue
            } catch (e: Exception) {
                logger.warn("Could not instantiate a BrowserBinaryResolver: {}", e.message)
                continue
            }
            providers += provider
        }
        return providers
    }

    /**
     * 按 channel 字符串选择 resolver。
     *
     * - null 或空白 → Chrome resolver
     * - 小写化后匹配 channelAliases → 对应 resolver
     * - 未匹配 → 抛出 IllegalArgumentException，错误消息包含 channel 值和所有已知通道
     */
    fun select(channel: String?): BrowserBinaryResolver {
        val normalized = channel?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()
        if (normalized == null) return chromeResolver

        for (resolver in resolvers) {
            if (normalized in resolver.channelAliases) return resolver
        }

        val supported = resolvers.flatMap { it.channelAliases }.distinct().sorted()
        throw IllegalArgumentException(
            "Unknown ${B4Constants.BROWSER_CHANNEL}: '$channel'. " +
                "Supported channels: ${supported.joinToString(", ") { "'$it'" }}"
        )
    }

    /** 默认 Chrome resolver，便于直接引用。 */
    val chromeResolver: BrowserBinaryResolver by lazy {
        resolvers.first { it.id == "chrome" }
    }

    /** Ego Lite resolver，便于直接引用。 */
    val egoLiteResolver: BrowserBinaryResolver by lazy {
        resolvers.first { it.id == "ego-lite" }
    }

    /** Lightpanda resolver，便于直接引用。 */
    val lightpandaResolver: BrowserBinaryResolver by lazy {
        resolvers.first { it.id == "lightpanda" }
    }

    /** Brave resolver，便于直接引用。 */
    val braveResolver: BrowserBinaryResolver by lazy {
        resolvers.first { it.id == "brave" }
    }

    /** Moli resolver，便于直接引用。 */
    val moliResolver: BrowserBinaryResolver by lazy {
        resolvers.first { it.id == "moli" }
    }

    /** Obscura resolver，便于直接引用。 */
    val obscuraResolver: BrowserBinaryResolver by lazy {
        resolvers.first { it.id == "obscura" }
    }

    /** CloakBrowser resolver，便于直接引用。 */
    val cloakBrowserResolver: BrowserBinaryResolver by lazy {
        resolvers.first { it.id == "cloakbrowser" }
    }

    /**
     * True 当 channel 属于指纹浏览器（Browser4 不应注入自己的 stealth 层）。
     *
     * 委托给 resolver 的 [BrowserBinaryResolver.stealthInjectable] 取反。
     */
    fun isFingerprintBrowserChannel(channel: String?): Boolean {
        val resolver = runCatching { select(channel) }.getOrNull() ?: return false
        return !resolver.stealthInjectable
    }

    /**
     * True 当 Browser4 的 stealth 层应注入到此 channel 的浏览器。
     *
     * 委托给 resolver 的 [BrowserBinaryResolver.stealthInjectable]。
     */
    fun stealthAppliesTo(channel: String?): Boolean {
        val resolver = runCatching { select(channel) }.getOrNull() ?: return true
        return resolver.stealthInjectable
    }

    /** 注册的所有 resolver（只读视图，供诊断/测试）。 */
    fun all(): List<BrowserBinaryResolver> = resolvers.toList()
}
