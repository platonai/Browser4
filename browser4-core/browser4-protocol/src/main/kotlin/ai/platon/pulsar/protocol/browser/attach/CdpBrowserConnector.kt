package ai.platon.pulsar.protocol.browser.attach

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.chrome.PulsarBrowser
import org.slf4j.LoggerFactory
import java.util.ServiceConfigurationError
import java.util.ServiceLoader

/**
 * 连接一个**外部已存在**的 CDP 端点（`attach --cdp ws://…`）的扩展点。
 *
 * 默认的 attach 链路用 `PulsarBrowser(browserWebSocketUrl=…)` 包装基库的 WebSocket 传输，
 * 而该传输会为每个标签页再开一条 `ws://host:port/devtools/page/<id>` 页面 socket。
 * 对只提供**根路径**一条 WebSocket 的引擎（lightpanda 的 `/json/new`、
 * `/devtools/page/...`、`/devtools/browser/...` 全部 404），这条路走不通，
 * 必须由引擎自己的插件构造 [Browser]（自带 `ChromeService`）。
 *
 * 实现通过 `META-INF/services/ai.platon.pulsar.protocol.browser.attach.CdpBrowserConnector`
 * 注册；注册表按顺序询问 [supports]，第一个认领端点的连接器负责构造。
 */
interface CdpBrowserConnector {
    /** 稳定标识，用于日志与诊断（例如 `lightpanda`）。 */
    val id: String

    /**
     * 该连接器是否认领 [browserWebSocketUrl]。
     *
     * 必须只做结构性判断（scheme/path），不要在这里发起网络连接：注册表在
     * attach 前依次询问所有连接器。
     */
    fun supports(browserWebSocketUrl: String): Boolean

    /**
     * 构造一个能驱动 [browserWebSocketUrl] 的浏览器。
     *
     * 只有在 [supports] 返回 true 时才会被调用；失败必须抛出异常（带端点信息），
     * 不能返回一个连不上的浏览器。
     */
    fun connect(
        browserWebSocketUrl: String,
        browserId: BrowserId?,
        settings: BrowserSettings,
    ): PulsarBrowser
}

/**
 * [CdpBrowserConnector] 的 ServiceLoader 注册表。
 *
 * 与 [ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolverRegistry] 相同的容错策略：
 * 同时查询本类 classLoader 与线程 contextClassLoader，坏掉的服务注册降级跳过而不是让
 * attach 崩溃。
 */
object CdpBrowserConnectorRegistry {
    private val logger = LoggerFactory.getLogger(CdpBrowserConnectorRegistry::class.java)

    @Volatile
    private var cache: List<CdpBrowserConnector>? = null

    /** 认领 [browserWebSocketUrl] 的连接器，没有则返回 null（沿用默认链路）。 */
    fun find(browserWebSocketUrl: String): CdpBrowserConnector? =
        all().firstOrNull { connector ->
            runCatching { connector.supports(browserWebSocketUrl) }
                .onFailure { logger.warn("CDP connector '{}' failed to classify {}: {}", connector.id, browserWebSocketUrl, it.message) }
                .getOrDefault(false)
        }

    fun all(): List<CdpBrowserConnector> {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            val discovered = discover()
            cache = discovered
            return discovered
        }
    }

    /** 测试辅助：丢弃缓存，让下次访问重新发现。 */
    fun resetForTest() {
        synchronized(this) { cache = null }
    }

    private fun discover(): List<CdpBrowserConnector> {
        val loaders = LinkedHashSet<ClassLoader>()
        CdpBrowserConnectorRegistry::class.java.classLoader?.let { loaders += it }
        Thread.currentThread().contextClassLoader?.let { loaders += it }

        val found = loaders.flatMap { loader -> loadFrom(loader) }.distinctBy { it.id }
        logger.info("Discovered CDP browser connectors: {}", found.map { it.id })
        return found
    }

    private fun loadFrom(loader: ClassLoader): List<CdpBrowserConnector> {
        val providers = mutableListOf<CdpBrowserConnector>()
        val iterator = ServiceLoader.load(CdpBrowserConnector::class.java, loader).iterator()
        while (true) {
            val hasNext = try {
                iterator.hasNext()
            } catch (e: ServiceConfigurationError) {
                logger.warn("Broken CdpBrowserConnector service registration: {}", e.message)
                false
            }
            if (!hasNext) break
            try {
                providers += iterator.next()
            } catch (e: ServiceConfigurationError) {
                logger.warn("Broken CdpBrowserConnector service registration: {}", e.message)
            } catch (e: Exception) {
                logger.warn("Could not instantiate a CdpBrowserConnector: {}", e.message)
            }
        }
        return providers
    }
}
