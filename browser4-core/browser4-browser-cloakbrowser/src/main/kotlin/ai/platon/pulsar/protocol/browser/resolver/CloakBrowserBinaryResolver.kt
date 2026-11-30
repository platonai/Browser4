package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.pulsar.common.config.ImmutableConfig
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.stream.Collectors

/**
 * CloakBrowser resolver.
 *
 * CloakBrowser (CloakHQ) is a **stealth Chromium**: a standard Chromium build with
 * source-level fingerprint patches compiled into the binary (canvas / WebGL / audio /
 * fonts / GPU / screen / WebRTC / automation signals). It is driven exactly like Chrome —
 * same command line, same CDP — so the factory launches it through the regular Chromium
 * path (`ChromeLauncher`), not the native-CDP path.
 *
 * 二进制查找优先级：
 * 1. 配置项 `cloakbrowser.path`（config 优先，system property 兜底）
 * 2. 环境变量 `CLOAKBROWSER_BINARY_PATH`
 * 3. `CLOAKBROWSER_HOME`（默认 `~/.cloakbrowser`）下的 `chromium-<version>` 安装目录，
 *    新版本优先；也接受该目录下直接放的二进制
 *
 * 与 Lightpanda / Obscura 不同，CloakBrowser 没有自己的 CDP server 子命令：它就是一个
 * Chromium，工厂用 `ChromeLauncher` 拼接 `--remote-debugging-port` / `--user-data-dir`
 * 启动后直接连接，因此 [isChromiumBased] 保持默认的 `true`。
 *
 * stealth 注入：[stealthInjectable] = false。它把反检测编译进了二进制（启动时生成随机
 * 指纹种子），Browser4 再注入 stealth.js / 重写 UA 会与指纹种子冲突，等于破坏它唯一的
 * 卖点。人类化输入（trusted click、分段鼠标轨迹、键入抖动）不受此开关影响。
 *
 * profile 硬化：无 postLaunchHook。CloakBrowser 的 Profile 由它自己管理，写入
 * Preferences 会改变它构造出的指纹一致性。
 *
 * ⚠️ 许可：CloakBrowser 二进制为 CloakHQ 专有资产（禁止再分发），Browser4 不下载、不打包，
 * 只解析用户自己装好的二进制。最新版需要 `CLOAKBROWSER_LICENSE_KEY`；把它设在启动后端
 * 的环境里即可，浏览器子进程会继承。
 *
 * @param homeDirOverride 覆盖 `~/.cloakbrowser` 的安装根目录（测试与非常规安装用）。
 */
class CloakBrowserBinaryResolver(
    private val homeDirOverride: Path? = null,
) : BrowserBinaryResolver {

    private val logger = LoggerFactory.getLogger(CloakBrowserBinaryResolver::class.java)

    companion object {
        /** 显式 binary override 配置键，镜像 chrome.path / ego.path / obscura.path 约定 */
        const val CLOAKBROWSER_PATH_PROPERTY = "cloakbrowser.path"

        /** 官方 wrapper 使用的二进制路径环境变量 */
        const val CLOAKBROWSER_BINARY_PATH_ENV = "CLOAKBROWSER_BINARY_PATH"

        /** 官方 wrapper 使用的安装根目录环境变量 */
        const val CLOAKBROWSER_HOME_ENV = "CLOAKBROWSER_HOME"

        /** 安装根目录名（`$HOME` / `%USERPROFILE%` 下） */
        private const val DEFAULT_INSTALL_DIR_NAME = ".cloakbrowser"

        /** 版本目录前缀，官方 wrapper 的缓存约定：`chromium-146.0.7680.177.5` */
        private const val VERSION_DIR_PREFIX = "chromium-"

        /** 安装目录里最多向下找几层（Chromium zip 通常在 `<dir>/chrome-win/chrome.exe`） */
        private const val MAX_SEARCH_DEPTH = 3

        private const val INSTALL_HINT =
            "Install CloakBrowser first: run 'bin/setup-cloakbrowser.ps1 -DownloadOnly' (or download " +
                "a release from https://github.com/CloakHQ/CloakBrowser/releases), then point " +
                "'$CLOAKBROWSER_PATH_PROPERTY' (or $CLOAKBROWSER_BINARY_PATH_ENV) at the " +
                "Chrome executable inside it."
    }

    override val id: String = "cloakbrowser"

    override val channelAliases: Set<String> = setOf("cloakbrowser", "cloak-browser", "cloak browser", "cloak")

    /**
     * CloakBrowser 把反检测编译进了二进制（源码级指纹补丁 + 启动时随机指纹种子），
     * Browser4 不应再注入自己的 stealth 层，否则两层指纹互相冲突。
     */
    override val stealthInjectable: Boolean = false

    /**
     * 解析 CloakBrowser 的可执行文件。
     *
     * **找不到时抛异常而不是返回 null**：`resolveBinary` 返回 null 的语义是「交给外部库
     * 默认查找」，对 `cloakbrowser` 通道来说那会静默启动系统 Chrome —— 通道名说 CloakBrowser，
     * 跑起来却是普通 Chrome，这是最糟糕的失败方式。错误消息里带上安装与配置指引。
     */
    override fun resolveBinary(config: ImmutableConfig?): Path? {
        // 1. 显式配置（config → system property）
        val configured = config?.get(CLOAKBROWSER_PATH_PROPERTY)?.takeIf { it.isNotBlank() }
            ?: System.getProperty(CLOAKBROWSER_PATH_PROPERTY)?.takeIf { it.isNotBlank() }
        if (configured != null) {
            val path = Path.of(configured.trim()).toAbsolutePath()
            if (Files.isExecutable(path)) return path
            logger.warn("{} points to a non-executable file: {}", CLOAKBROWSER_PATH_PROPERTY, path)
            throw IllegalStateException(
                "CloakBrowser channel is selected but '$CLOAKBROWSER_PATH_PROPERTY' points to a " +
                    "non-executable file: $path. $INSTALL_HINT"
            )
        }

        // 2. 官方 wrapper 的二进制路径环境变量
        val fromEnv = System.getenv(CLOAKBROWSER_BINARY_PATH_ENV)?.takeIf { it.isNotBlank() }
        if (fromEnv != null) {
            val path = Path.of(fromEnv.trim()).toAbsolutePath()
            if (Files.isExecutable(path)) return path
            logger.warn("{} points to a non-executable file: {}", CLOAKBROWSER_BINARY_PATH_ENV, path)
        }

        // 3. 安装目录（版本目录新版本优先）
        installDirCandidates().firstOrNull { Files.isExecutable(it) }?.let { return it.toAbsolutePath() }

        throw IllegalStateException("CloakBrowser binary not found for channel '$id'. $INSTALL_HINT")
    }

    /** 安装根目录：构造参数（测试）→ 环境变量 → `$HOME/.cloakbrowser`。 */
    private fun installRoot(): Path? {
        homeDirOverride?.let { return it }
        System.getenv(CLOAKBROWSER_HOME_ENV)?.takeIf { it.isNotBlank() }
            ?.let { return Path.of(it.trim()) }
        val home = System.getenv("HOME") ?: System.getenv("USERPROFILE") ?: return null
        return Path.of(home, DEFAULT_INSTALL_DIR_NAME)
    }

    /**
     * 安装目录下的候选二进制，按版本从新到旧：
     * `chromium-<version>/.../chrome[.exe]`，最后是根目录下直接放的二进制。
     */
    private fun installDirCandidates(): List<Path> {
        val root = installRoot() ?: return emptyList()
        if (!Files.isDirectory(root)) return emptyList()

        val versionDirs = runCatching {
            Files.list(root).use { stream ->
                stream.filter { Files.isDirectory(it) }
                    .filter { it.fileName.toString().startsWith(VERSION_DIR_PREFIX) }
                    .collect(Collectors.toList())
            }
        }.getOrElse {
            logger.warn("Failed to list CloakBrowser install root {}: {}", root, it.message)
            emptyList()
        }

        val candidates = mutableListOf<Path>()
        versionDirs
            .sortedWith { left, right -> compareVersions(versionOf(right), versionOf(left)) }
            .forEach { dir -> candidates += binariesUnder(dir) }
        candidates += binariesUnder(root)
        return candidates
    }

    /** 目录（含 [MAX_SEARCH_DEPTH] 层子目录）里名为 `chrome` / `chrome.exe` 的可执行文件。 */
    private fun binariesUnder(dir: Path): List<Path> {
        return runCatching {
            Files.walk(dir, MAX_SEARCH_DEPTH).use { stream ->
                stream.filter { Files.isRegularFile(it) }
                    .filter { it.fileName.toString() in executableNames() }
                    .collect(Collectors.toList())
            }
        }.getOrElse {
            logger.warn("Failed to scan CloakBrowser install dir {}: {}", dir, it.message)
            emptyList()
        }
    }

    private fun executableNames(): Set<String> {
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        return if (isWindows) setOf("chrome.exe") else setOf("chrome")
    }

    /** `chromium-146.0.7680.177.5` → `[146, 0, 7680, 177, 5]`，用于版本排序。 */
    private fun versionOf(dir: Path): List<Int> {
        val name = dir.fileName.toString().removePrefix(VERSION_DIR_PREFIX)
        return name.split(Regex("[^0-9]+")).mapNotNull { it.toIntOrNull() }
    }

    /** 逐段比较版本号；缺段按 0 处理，`146.0.7680` 新于 `146.0`。 */
    private fun compareVersions(left: List<Int>, right: List<Int>): Int {
        for (i in 0 until maxOf(left.size, right.size)) {
            val a = left.getOrElse(i) { 0 }
            val b = right.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }
}
