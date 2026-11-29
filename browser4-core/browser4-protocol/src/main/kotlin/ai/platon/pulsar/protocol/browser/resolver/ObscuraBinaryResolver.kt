package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.pulsar.common.config.ImmutableConfig
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path

/**
 * Obscura 浏览器 resolver。
 *
 * Obscura 是 h4ckf0r0day/obscura 出品的开源 Rust 无头浏览器，约 36k GitHub star。
 * 它不是 Chromium 内核（自己实现的引擎 + V8 跑 JS），原生支持 CDP、MCP 和内建 stealth 反检测，
 * 单二进制免依赖，内存仅 ~30MB（Chrome 200MB+），启动瞬时。
 *
 * 启动命令（工厂分配好 host/port 后 resolver 填充）：
 * ```
 * obscura serve --host 127.0.0.1 --port 9222 --allow-private-network --allow-file-access
 * ```
 *
 * 二进制查找优先级：
 * 1. 配置项 `obscura.path`（config 优先，system property 兜底）
 * 2. 系统 PATH 中的 `obscura`
 * 3. 常见安装路径（Windows: `%USERPROFILE%\obscura\obscura.exe`, macOS Homebrew, Linux ~/.local/bin）
 *
 * stealth 注入：[stealthInjectable] = false，因为 Obscura 自己内置了 stealth 模式
 * （`--stealth` 开关——随机 UA/viewport、拦截 tracker、阻止 webdriver 暴露）。
 * Browser4 的 stealth.js 再注入会双层冲突，因此关闭。
 *
 * profile 硬化：无 postLaunchHook（Obscura 没有 Chromium 的 Profile/Preferences 结构）。
 */
class ObscuraBinaryResolver : BrowserBinaryResolver {
    private val logger = LoggerFactory.getLogger(ObscuraBinaryResolver::class.java)

    companion object {
        /** 显式 binary override 配置键 */
        const val OBSCURA_PATH_PROPERTY = "obscura.path"
    }

    override val id: String = "obscura"

    override val channelAliases: Set<String> = setOf("obscura", "obscura-browser", "obscura-headless")

    /**
     * Obscura 自己内置 stealth 反检测（随机 UA、拦截 tracker、隐藏 webdriver），
     * 不应再让 Browser4 注入 stealth.js 造成双层冲突。
     */
    override val stealthInjectable: Boolean = false

    /** Obscura 是 Rust 自构建浏览器，非 Chromium 内核。 */
    override val isChromiumBased: Boolean = false

    override fun resolveBinary(config: ImmutableConfig?): Path? {
        // 1. 显式配置优先
        val configured = config?.get(OBSCURA_PATH_PROPERTY)?.takeIf { it.isNotBlank() }
            ?: System.getProperty(OBSCURA_PATH_PROPERTY)?.takeIf { it.isNotBlank() }
        if (configured != null) {
            val path = Path.of(configured).toAbsolutePath()
            if (Files.isExecutable(path)) return path
            logger.warn("{} points to a non-executable file: {}", OBSCURA_PATH_PROPERTY, path)
        }

        // 2. PATH 中的 obscura
        findInPath("obscura")?.let { return it }

        // 3. 常见安装位置
        return installDirCandidates().firstOrNull { Files.isExecutable(it) }?.toAbsolutePath()
    }

    /**
     * 构建 Obscura CDP server 启动命令。
     *
     * 常用参数（来自 Codecept.io 集成、obscura-node npm 包和官方文档）：
     * - `--host` / `--port`：CDP 监听地址（工厂提供）
     * - `--allow-private-network`：允许访问私有 IP（obscura 默认阻止，需显式开启）
     * - `--allow-file-access`：允许 file:// 协议访问（obscura 默认阻止）
     * - `--stealth`：启用 Obscura 内建反检测随机指纹（默认关闭，用户配置）
     * - `--proxy`：HTTP 或 SOCKS5 代理（格式如 http://127.0.0.1:7890 或 socks5://...）
     *
     * 设计决策：默认开启 `--allow-private-network` 和 `--allow-file-access`，
     * 因为 Browser4 在同一个进程内连接 CDP（127.0.0.1），关闭私有网络会把自己也拦掉。
     */
    override fun buildCdpStartCommand(
        cdpHost: String, cdpPort: Int, config: ImmutableConfig?
    ): List<String> {
        val binary = resolveBinary(config)
            ?: throw IllegalStateException(
                "Obscura binary not found. Install via 'cargo install obscura' or download from " +
                    "https://github.com/h4ckf0r0day/obscura/releases, then set 'obscura.path' config."
            )

        return buildList {
            add(binary.toString())
            add("serve")
            add("--host"); add(cdpHost)
            add("--port"); add(cdpPort.toString())

            // 默认开启——Browser4 自己通过私有网络连 CDP，不开会把自己也拦掉
            add("--allow-private-network")
            add("--allow-file-access")

            // 可选参数
            if (config?.getBoolean("obscura.stealth", false) == true) add("--stealth")
            config?.get("obscura.proxy")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                add("--proxy"); add(it)
            }
            config?.get("obscura.log-level")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                add("--log-level"); add(it)
            }
        }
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
            home?.let { candidates.add(Path.of(it, "obscura", "obscura.exe")) }
            home?.let { candidates.add(Path.of(it, ".local", "bin", "obscura.exe")) }
            home?.let { candidates.add(Path.of(it, "bin", "obscura.exe")) }
            System.getenv("LOCALAPPDATA")?.let { candidates.add(Path.of(it, "obscura", "obscura.exe")) }
            candidates.add(Path.of("""C:\Program Files\Obscura\obscura.exe"""))
        } else {
            candidates.add(Path.of("/usr/local/bin/obscura"))
            candidates.add(Path.of("/usr/bin/obscura"))
            candidates.add(Path.of("/opt/homebrew/bin/obscura"))
            candidates.add(Path.of("/home/linuxbrew/.linuxbrew/bin/obscura"))
            home?.let { candidates.add(Path.of(it, ".local", "bin", "obscura")) }
            home?.let { candidates.add(Path.of(it, "obscura")) }
        }

        return candidates
    }
}
