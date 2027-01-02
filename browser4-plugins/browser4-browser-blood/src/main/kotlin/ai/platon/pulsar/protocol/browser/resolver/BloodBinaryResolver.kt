package ai.platon.pulsar.protocol.browser.resolver

import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.browser.compat.patch.blood.BloodChromeService
import ai.platon.pulsar.browser.compat.patch.blood.resolveBloodBrowserWebSocketUrl
import ai.platon.pulsar.chrome.PulsarBrowser
import ai.platon.pulsar.chrome.util.ChromeServiceException
import ai.platon.pulsar.common.config.ImmutableConfig
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path

/**
 * Blood Browser resolver.
 *
 * Blood is a native non-Chromium headless browser with its own engine and CDP server. It is
 * not Chromium, so the factory uses the non-Chromium launch path: [buildCdpStartCommand]
 * supplies the command, the factory starts the process, and [connectCdp] reads the
 * browser-level WebSocket URL from `/json/version` on the configured `cdpHost:cdpPort` and
 * wraps the standard WebSocket service in [BloodChromeService].
 *
 * Browser4's base protocol sends `Security.enable` while enabling the network domain, and
 * Blood intentionally rejects that command with `-32601`. `BloodChromeService` answers only
 * that exact command locally; every other command and error passes through unchanged.
 *
 * Start command (host/port filled by the factory):
 * ```
 * blood-browser serve --cdp --host 127.0.0.1 --port 9222
 * ```
 *
 * Binary lookup order:
 * 1. `blood.path` config (system property fallback)
 * 2. `blood-browser` on `PATH`
 * 3. common install locations (`~/.local/bin`, `/usr/local/bin`, Windows installer path)
 *
 * Stealth injection: [stealthInjectable] = true — Blood has no built-in stealth (it gives
 * its own name and does not hide), so Browser4's standard stealth injection applies.
 */
class BloodBinaryResolver : BrowserBinaryResolver {
    private val logger = LoggerFactory.getLogger(BloodBinaryResolver::class.java)

    companion object {
        /** Explicit binary override key. */
        const val BLOOD_PATH_PROPERTY = "blood.path"
    }

    override val id: String = "blood"

    override val channelAliases: Set<String> = setOf("blood", "blood-browser", "blood browser")

    override val stealthInjectable: Boolean = true

    /** Blood is a native non-Chromium engine. */
    override val isChromiumBased: Boolean = false

    override fun resolveBinary(config: ImmutableConfig?): Path? {
        // 1. Explicit configuration first.
        val configured = config?.get(BLOOD_PATH_PROPERTY)?.takeIf { it.isNotBlank() }
            ?: System.getProperty(BLOOD_PATH_PROPERTY)?.takeIf { it.isNotBlank() }
        if (configured != null) {
            val path = Path.of(configured).toAbsolutePath()
            if (Files.isExecutable(path)) return path
            logger.warn("{} points to a non-executable file: {}", BLOOD_PATH_PROPERTY, path)
        }

        // 2. blood-browser on PATH.
        findInPath("blood-browser")?.let { return it }

        // 3. Common install locations.
        return installDirCandidates().firstOrNull { Files.isExecutable(it) }?.toAbsolutePath()
    }

    /**
     * Build the Blood CDP server command. `--cdp` enables the DevTools WebSocket and HTTP
     * discovery endpoints that Browser4 drives.
     */
    override fun buildCdpStartCommand(
        cdpHost: String, cdpPort: Int, config: ImmutableConfig?
    ): List<String> {
        val binary = resolveBinary(config)
            ?: throw IllegalStateException(
                "Blood binary not found. Install it from " +
                    "https://github.com/context-dot-dev/blood-browser/releases, " +
                    "or set 'blood.path' to the blood-browser executable."
            )

        val cmd = buildList {
            add(binary.toString())
            add("serve")
            add("--cdp")
            add("--host"); add(cdpHost)
            add("--port"); add(cdpPort.toString())
        }
        logger.info("Blood startup command: {}", cmd.joinToString(" "))
        return cmd
    }

    /**
     * Connect to the browser-level WebSocket advertised by `/json/version` on
     * [cdpHost]:[cdpPort], wrapping the standard WebSocket service in [BloodChromeService]
     * so it answers only `Security.enable` locally. Fails instead of falling back to
     * localhost when [cdpHost] has no supported Blood WebSocket endpoint.
     */
    override fun connectCdp(
        browserId: BrowserId, cdpHost: String, cdpPort: Int, settings: BrowserSettings
    ): Browser {
        val browserWebSocketUrl = resolveBloodBrowserWebSocketUrl(cdpHost, cdpPort)
            ?: throw ChromeServiceException(
                "No supported Blood CDP endpoint at http://$cdpHost:$cdpPort/json/version " +
                    "(only unauthenticated ws:// browser-level WebSockets are supported)"
            )
        val discovery = PulsarBrowser(browserWebSocketUrl = browserWebSocketUrl, settings = settings)
        try {
            val service = BloodChromeService(discovery.chrome)
            logger.info(
                "Creating Blood browser with Security.enable compat layer | {}:{} | {}",
                cdpHost, cdpPort, browserWebSocketUrl
            )
            return PulsarBrowser(browserId, service, settings, null)
        } catch (e: Exception) {
            runCatching { discovery.close() }
                .onFailure { logger.debug("Failed to close the Blood discovery service | {}", it.message) }
            throw e
        }
    }

    // ---- Binary lookup -----------------------------------------------------------------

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
            val exe = "blood-browser.exe"
            System.getenv("LOCALAPPDATA")?.let {
                candidates.add(Path.of(it, "Programs", "Blood Browser", exe))
            }
            home?.let {
                candidates.add(Path.of(it, ".local", "bin", exe))
                candidates.add(Path.of(it, "bin", exe))
            }
        } else {
            candidates.add(Path.of("/usr/local/bin/blood-browser"))
            candidates.add(Path.of("/usr/bin/blood-browser"))
            home?.let {
                candidates.add(Path.of(it, ".local", "bin", "blood-browser"))
                candidates.add(Path.of(it, "bin", "blood-browser"))
            }
        }
        return candidates
    }
}
