package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.pulsar.common.config.ImmutableConfig
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path

/**
 * Brave 浏览器 resolver。
 *
 * Brave 是 Chromium 内核浏览器，不会自己管理 anti-detection 行为，
 * 所以 Browser4 的 stealth.js / UA 重写应正常注入（[stealthInjectable] = true）。
 *
 * 二进制查找优先级：
 * 1. 配置项 `brave.path`（session/launch config 优先，system property 兜底）
 * 2. 跨平台 install dirs（Windows ProgramFiles / LOCALAPPDATA / macOS / Linux）
 *
 * 没有 post-launch hook —— Brave 自带严格的隐私默认设置（Shields、Fingerprinting
 * 保护等），Browser4 不需要额外硬化 profile。
 */
class BraveBinaryResolver : BrowserBinaryResolver {
    private val logger = LoggerFactory.getLogger(BraveBinaryResolver::class.java)

    companion object {
        /** 显式 binary override 配置键 */
        const val BRAVE_PATH_PROPERTY = "brave.path"
    }

    override val id: String = "brave"
    override val channelAliases: Set<String> = setOf("brave", "brave-browser", "brave browser")
    override val stealthInjectable: Boolean = true

    override fun resolveBinary(config: ImmutableConfig?): Path? {
        val configured = config?.get(BRAVE_PATH_PROPERTY)?.takeIf { it.isNotBlank() }
            ?: System.getProperty(BRAVE_PATH_PROPERTY)?.takeIf { it.isNotBlank() }
        if (configured != null) {
            val path = Path.of(configured).toAbsolutePath()
            if (Files.isExecutable(path)) {
                return path
            }
            logger.warn("{} points to a non-executable file: {}", BRAVE_PATH_PROPERTY, path)
            return null
        }
        return installDirCandidates().firstOrNull { Files.isExecutable(it) }?.toAbsolutePath()
    }

    /**
     * 跨平台 Brave 安装路径候选列表。
     *
     * 参考 Brave 官方文档和社区惯例：
     * - Windows: ProgramFiles / ProgramFiles(x86) / LOCALAPPDATA
     * - macOS: /Applications/Brave Browser.app
     * - Linux: /opt/brave.com/brave / snap / flatpak
     */
    private fun installDirCandidates(): List<Path> {
        val candidates = mutableListOf<Path>()

        // === Windows ===
        val windowsApp = """BraveSoftware\Brave-Browser\Application\brave.exe"""
        System.getenv("ProgramFiles")?.let { candidates.add(Path.of(it, windowsApp)) }
        System.getenv("ProgramFiles(x86)")?.let { candidates.add(Path.of(it, windowsApp)) }
        System.getenv("LOCALAPPDATA")?.let { candidates.add(Path.of(it, windowsApp)) }
        // 硬编码兜底，兼容环境变量缺失的情况
        candidates.add(Path.of("""C:\Program Files""", windowsApp))
        candidates.add(Path.of("""C:\Program Files (x86)""", windowsApp))

        // === macOS ===
        candidates.add(Path.of("""/Applications/Brave Browser.app/Contents/MacOS/Brave Browser"""))

        // === Linux ===
        candidates.add(Path.of("""/opt/brave.com/brave/brave-browser"""))
        candidates.add(Path.of("""/usr/bin/brave-browser"""))
        candidates.add(Path.of("""/snap/bin/brave"""))
        val home = System.getenv("HOME")
        if (home != null) {
            candidates.add(Path.of(home, """.local/share/flatpak/exports/bin/com.brave.Browser"""))
        }
        candidates.add(Path.of("""/var/lib/flatpak/exports/bin/com.brave.Browser"""))

        return candidates
    }
}
