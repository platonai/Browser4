package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.browser.compat.patch.moli.MoliCdpCommandPatch
import ai.platon.pulsar.browser.compat.patch.moli.MoliCdpEventPatch
import ai.platon.pulsar.browser.compat.patch.moli.MoliChromeService
import ai.platon.pulsar.browser.compat.patch.moli.PayloadAdaptingTransport
import ai.platon.pulsar.chrome.PulsarBrowser
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.protocol.browser.attach.single.JdkWebSocketTransportFactory
import ai.platon.pulsar.protocol.browser.attach.single.SingleSocketTransportFactory
import ai.platon.pulsar.protocol.browser.attach.single.openSingleSocketChromeService
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path

/**
 * Moli (Engine) 浏览器 resolver。
 *
 * Moli 是 Lexmount 出品的开源 Rust 无头浏览器，专为 AI Agent 设计。它不是 Chromium
 * 内核（没有 v8，用自己的引擎），原生支持 CDP、WebDriver Classic 和 WebDriver BiDi 三种
 * 自动化协议。单二进制，无需额外驱动，Windows/macOS/Linux 全覆盖。
 *
 * 在 Browser4 中的定位：**轻量级采集内核**。主要承担 crawl / swarm 的规模化数据采集，
 * 用更低的资源占用与启动成本换取采集吞吐；不替代 Chrome 做兼容性验证或强交互场景。
 *
 * 启动命令（工厂分配好 host/port 后 resolver 填充）：
 * ```
 * moli serve --host 127.0.0.1 --port 9222 --layout
 * ```
 *
 * 二进制查找优先级：
 * 1. 配置项 `moli.path`（config 优先，system property 兜底）
 * 2. 系统 PATH 中的 `moli`
 * 3. 常见安装路径（Windows: `%USERPROFILE%\moli\moli.exe`, macOS Homebrew, Linux ~/.local/bin）
 *
 * stealth 注入：[stealthInjectable] = true，让 Browser4 的 stealth.js 和 UA 重写正常应用。
 *
 * 注意：Moli 的 CLI 参数名（`--host` / `--port` / `--layout` / `--block-private-networks` 等）
 * 按 Moli 官方文档和 Railway 部署模板假设。如果 Moli 版本参数名有变化，可直接用配置驱动覆盖：
 *
 * ```properties
 * browser.channels = moli
 * browser.channel.moli.engine.type = native-cdp
 * browser.channel.moli.binary.path = /path/to/moli
 * browser.channel.moli.engine.start-command = serve --layout --listen \${cdpHost}:\${cdpPort}
 * ```
 */
class MoliBinaryResolver : BrowserBinaryResolver {
    private val logger = LoggerFactory.getLogger(MoliBinaryResolver::class.java)

    companion object {
        /** 显式 binary override 配置键 */
        const val MOLI_PATH_PROPERTY = "moli.path"
    }

    override val id: String = "moli"

    override val channelAliases: Set<String> = setOf("moli", "moli-engine", "lexmount", "moli browser")

    override val stealthInjectable: Boolean = true

    /** Moli 是 Rust 自构建浏览器，非 Chromium 内核。 */
    override val isChromiumBased: Boolean = false

    /**
     * moli 的 browser context 模拟方式（moli 1.1.32 实测）：
     *
     * moli 的一个 `moli serve` 进程自带一个默认 browser context（CDP `BID-default`），
     * 用 `--profile-dir` 指定独立的存储分区；该 context 内可通过 `Target.createTarget`
     * 打开多个 tab，tab 之间共享 cookie/localStorage、各自拥有独立的 sessionStorage 与
     * JS 执行环境，并且可以并行加载（4 contexts × 8 tabs 在单进程中实测 32 个页面同时完成，
     * 受 `--http-max-host-connections` 默认 6/主机 的正常连接池限制）。
     *
     * 因此 Browser4 的每个 browser context（BrowserProfile）对应一个带独立 `--profile-dir`
     * 的 moli 进程，context 内按 `--max-open-tabs` 打开多个 tab，与 Chrome 通道的
     * “1 个 context = 1 个进程 + 多 tab”语义保持一致，不再声明每进程 1 页的引擎上限。
     *
     * 历史备注：moli 1.1.28 在真实网站并发 6–12 tab 时曾返回空页（issue #664），
     * 该现象在 1.1.32 本地探针中未复现；真实站点仍需继续观察。
     */
    // 不再声明 maxConcurrentPagesPerContext：moli 的 `serve` 没有 tab 数上限参数，一个进程
    // 的默认 native context 内可以按客户端请求（本产品的 maxOpenTabs）开多个 tab，
    // 这些 tab 共享该进程 `--profile-dir` 的存储（cookie/localStorage/IndexedDB）。

    /**
     * 接管 CDP 连接：沿用标准 HTTP 发现链路（moli 提供 `json/list`、`json/version` 等端点），
     * 但把 DevTools 会话建在 moli 兼容层提供的 transport 上。
     *
     * moli 的 `Network.requestWillBeSent` 缺少 schema 必填的 `request.initialPriority`，
     * 基座事件分发器会整条丢弃该事件，导致网络空闲等待、响应状态判定等能力在 moli 上缺数据。
     * 修复只发生在 moli 引擎侧（`ai.platon.pulsar.browser.compat.patch.moli`），不修改
     * 基座的 CDP schema，符合仓库的浏览器兼容代码规范。
     */
    override fun connectCdp(
        browserId: BrowserId, cdpHost: String, cdpPort: Int, settings: BrowserSettings
    ): Browser? {
        // The standard service owns HTTP discovery; the browser-level WebSocket is what moli
        // expects clients to drive its multiple tabs from.
        val discovery = PulsarBrowser(cdpPort, settings)
        try {
            val browserWebSocketUrl = discovery.chrome.version.webSocketDebuggerUrl?.takeIf { it.isNotBlank() }
            if (browserWebSocketUrl != null) {
                // moli 的正确多 tab 用法：一个进程（即一个 browser context）只建立一条 browser 级
                // WebSocket，每个 tab 通过 Target.attachToTarget(flatten=true) 在同一个 socket 上
                // 复用会话。这样 4 contexts × 8 tabs 只需 4 条 socket，而不是每 tab 两条连接。
                val transportFactory = SingleSocketTransportFactory { uri ->
                    PayloadAdaptingTransport(
                        JdkWebSocketTransportFactory.create(uri),
                        MoliCdpEventPatch::patch,
                        MoliCdpCommandPatch::patch,
                    )
                }
                val service = openSingleSocketChromeService(
                    cdpHost, cdpPort, browserWebSocketUrl, transportFactory
                )
                // The discovery browser only served `/json/version`; its HTTP service is not
                // handed to the new browser, so release it instead of leaking it per context.
                runCatching { discovery.close() }
                    .onFailure { logger.debug("Failed to close the moli discovery service | {}", it.message) }
                logger.info(
                    "Creating moli browser with single-socket flattened CDP and payload repair | {}:{}",
                    cdpHost, cdpPort
                )
                return PulsarBrowser(browserId, service, settings, null)
            }

            // Fallback for endpoints without a browser-level socket: keep the legacy per-tab transport path.
            val service = MoliChromeService(discovery.chrome)
            logger.info("Creating moli browser with CDP event repair | {}:{}", cdpHost, cdpPort)
            return PulsarBrowser(browserId, service, settings, null)
        } catch (e: Exception) {
            runCatching { discovery.close() }
            throw e
        }
    }

    override fun resolveBinary(config: ImmutableConfig?): Path? {
        // 1. 显式配置优先
        val configured = config?.get(MOLI_PATH_PROPERTY)?.takeIf { it.isNotBlank() }
            ?: System.getProperty(MOLI_PATH_PROPERTY)?.takeIf { it.isNotBlank() }
        if (configured != null) {
            val path = Path.of(configured).toAbsolutePath()
            if (Files.isExecutable(path)) return path
            logger.warn("{} points to a non-executable file: {}", MOLI_PATH_PROPERTY, path)
        }

        // 2. PATH 中的 moli
        findInPath("moli")?.let { return it }

        // 3. 常见安装位置
        return installDirCandidates().firstOrNull { Files.isExecutable(it) }?.toAbsolutePath()
    }

    /**
     * 构建 Moli CDP server 启动命令。
     *
     * Moli serve 命令的常用参数（来自 moli serve --help）：
     * - `--layout`：启用真实 geometry、坐标输入和截图（默认建议开启）
     * - `--resource`：加载图片、字体、音视频、文本轨道资源（默认跳过，省带宽）
     * - `--block-private-networks`：阻止私有 IP 访问（生产环境建议开启）
     * - `--http-proxy`：HTTP 代理
     * - `--user-agent`：自定义 UA
     * - `--profile-dir`：把 browser context 的存储持久化到该目录（cookie/localStorage/IndexedDB 等）
     * - `--layout`：默认开启（点击/截图/坐标输入依赖布局树），可用配置项 `moli.layout=false` 关闭
     * - `--http-max-host-connections`：每主机连接上限（引擎默认 6，可用配置项 `moli.http-max-host-connections` 覆盖）
     * - `--host` / `--port`：CDP 监听地址
     *
     * 工厂会分配好 cdpHost/cdpPort 后调用本方法。如果参数名不对，用户可用配置
     * 驱动的 `engine.start-command` 完全覆盖。
     */
    override fun buildCdpStartCommand(
        cdpHost: String, cdpPort: Int, config: ImmutableConfig?
    ): List<String> = buildCdpStartCommand(cdpHost, cdpPort, config, null)

    /**
     * 每个 Browser4 browser context 对应一个 moli serve 进程，进程的默认 browser context
     * 通过 `--profile-dir` 绑定到该 context 的 profile 目录，实现与 Chrome 一致的隔离语义：
     * 同一 context 内的多个 tab 共享存储，不同 context 的进程互相隔离。
     */
    override fun buildCdpStartCommand(
        cdpHost: String, cdpPort: Int, config: ImmutableConfig?, profileDir: Path?
    ): List<String> {
        val binary = resolveBinary(config)
            ?: throw IllegalStateException(
                "Moli binary not found. Install via 'irm https://github.com/lexmount/moli/releases/latest/download/moli-installer.ps1 | iex' (Windows) " +
                    "or 'curl https://github.com/lexmount/moli/releases/latest/download/moli-installer.sh | sh' (Linux/macOS), " +
                    "then set 'moli.path' config."
            )

        val cmd = buildList {
            add(binary.toString())
            add("serve")
            add("--host"); add(cdpHost)
            add("--port"); add(cdpPort.toString())

            // 默认开启 --layout，让 Browser4 的点击/截图/坐标输入能正常工作
            // （--layout 按需启用，不开的话只有 DOM 模式，截图空白）。
            // 关闭它只用于诊断：`--layout` 会让每次导航多付一次布局成本。
            if (config?.getBoolean("moli.layout", true) == true) add("--layout")

            profileDir?.let {
                add("--profile-dir"); add(it.toAbsolutePath().toString())
            }

            // 可选参数，均有合理默认值
            if (config?.getBoolean("moli.resource", false) == true) add("--resource")
            if (config?.getBoolean("moli.block-private-networks", true) == true) {
                add("--block-private-networks")
            }
            config?.get("moli.http-proxy")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                add("--http-proxy"); add(it)
            }
            config?.get("moli.user-agent")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                add("--user-agent"); add(it)
            }
            // moli 默认 6 连接/主机（对齐 Chromium 的 HTTP/1 socket 池），同一 profile 下 8 个
            // tab 访问同一主机时分两波完成。该键只用于诊断与吞吐调优，默认不覆盖引擎默认值。
            config?.getInt("moli.http-max-host-connections", 0)?.takeIf { it > 0 }?.let {
                add("--http-max-host-connections"); add(it.toString())
            }
        }

        logger.info("Moli startup command: {}", cmd.joinToString(" "))
        return cmd
    }

    // ---- 二进制查找 --------------------------------------------------------------------

    private fun findInPath(name: String): Path? {
        val pathEnv = System.getenv("PATH") ?: return null
        val pathSep = if (System.getProperty("os.name").lowercase().contains("win")) ';' else ':'
        val pathExt = if (System.getProperty("os.name").lowercase().contains("win")) {
            System.getenv("PATHEXT")?.split(';') ?: listOf("")
        } else {
            listOf("")
        }

        for (dir in pathEnv.split(pathSep)) {
            val dirPath = Path.of(dir.trim())
            for (ext in pathExt) {
                val candidate = if (ext.isEmpty()) dirPath.resolve(name) else dirPath.resolve(name + ext)
                if (Files.isExecutable(candidate)) return candidate.toAbsolutePath()
            }
        }
        return null
    }

    private fun installDirCandidates(): List<Path> {
        val candidates = mutableListOf<Path>()
        val isWin = System.getProperty("os.name").lowercase().contains("win")
        val home = System.getenv("HOME") ?: System.getenv("USERPROFILE")

        if (isWin) {
            home?.let { candidates.add(Path.of(it, "moli", "moli.exe")) }
            home?.let { candidates.add(Path.of(it, ".local", "bin", "moli.exe")) }
            home?.let { candidates.add(Path.of(it, "bin", "moli.exe")) }
            // Moli 官方 installer 装到 %LOCALAPPDATA%\Moli\bin\moli.exe
            System.getenv("LOCALAPPDATA")?.let { candidates.add(Path.of(it, "Moli", "bin", "moli.exe")) }
            System.getenv("LOCALAPPDATA")?.let { candidates.add(Path.of(it, "moli", "moli.exe")) }
            candidates.add(Path.of("""C:\Program Files\Moli\moli.exe"""))
        } else {
            // Linux / macOS
            candidates.add(Path.of("/usr/local/bin/moli"))
            candidates.add(Path.of("/usr/bin/moli"))
            candidates.add(Path.of("/opt/homebrew/bin/moli"))
            candidates.add(Path.of("/home/linuxbrew/.linuxbrew/bin/moli"))
            home?.let { candidates.add(Path.of(it, ".local", "bin", "moli")) }
            home?.let { candidates.add(Path.of(it, "moli")) }
        }

        return candidates
    }
}
