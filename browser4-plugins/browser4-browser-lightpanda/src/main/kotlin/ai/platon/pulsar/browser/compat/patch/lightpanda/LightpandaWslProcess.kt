package ai.platon.pulsar.browser.compat.patch.lightpanda

import org.slf4j.LoggerFactory
import java.util.concurrent.TimeUnit

/**
 * Reaps the lightpanda engine that runs inside WSL on Windows.
 *
 * There is no native Windows lightpanda build: `lightpanda` on Windows is a shim that starts
 * the real `/…/lightpanda serve --port <port>` inside WSL. Killing the Windows shim — what
 * [ai.platon.pulsar.protocol.browser.impl.NonChromiumBrowser] can do with its `Process` handle
 * — only closes the interop client. The Linux process stays alive and keeps its CDP socket
 * open, so every browser a suite opens leaks one engine process (observed as 6 → 18 processes
 * and 234 → 598 MiB across the fair-comparison rounds, while a single-wave swarm run showed
 * none because its four processes were still in use).
 *
 * The engine is killed by the port it was allocated: every launch picks a free port, and the
 * anchored pattern only matches the Linux binary (a `bash -lc …` command line carrying the
 * pattern does not start with `/…lightpanda serve`, so it cannot match itself).
 */
internal object LightpandaWslProcess {
    private val logger = LoggerFactory.getLogger(LightpandaWslProcess::class.java)

    private const val REAP_TIMEOUT_SECONDS = 5L

    /** The ERE passed to `pkill -f`; anchored to the engine binary and the exact port. */
    internal fun killPattern(cdpPort: Int): String =
        "^/[^ ]*lightpanda serve .*--port $cdpPort( |$)"

    /** Whether the engine is the WSL shim (Windows hosts only; there is no native build). */
    internal fun isWindows(osName: String = System.getProperty("os.name", "")): Boolean =
        osName.lowercase().contains("win")

    /**
     * Kill the WSL-side engine listening on [cdpPort], if there is one.
     *
     * No-op on non-Windows hosts, where the engine is the `Process` itself and is already
     * reaped through its handle. [execute] and [osName] exist for tests only.
     *
     * @return true when the command ran (whether or not a process matched).
     */
    internal fun reap(
        cdpPort: Int,
        osName: String = System.getProperty("os.name", ""),
        execute: (List<String>) -> Boolean = ::runPkill,
    ): Boolean {
        if (!isWindows(osName)) return false
        if (cdpPort <= 0) return false
        val command = listOf("wsl", "-e", "bash", "-lc", "pkill -f '${killPattern(cdpPort)}'")
        return runCatching { execute(command) }
            .onFailure {
                logger.debug("Failed to reap the WSL lightpanda engine for port {}: {}", cdpPort, it.message)
            }
            .getOrDefault(false)
    }

    private fun runPkill(command: List<String>): Boolean {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val exited = runCatching { process.waitFor(REAP_TIMEOUT_SECONDS, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!exited) {
            runCatching { process.destroyForcibly() }
            logger.debug("Reaping the WSL lightpanda engine timed out after {}s", REAP_TIMEOUT_SECONDS)
            return false
        }
        // pkill exits 0 after signalling a match and 1 when nothing matched (the engine already
        // exited); anything else means the command itself failed.
        val code = runCatching { process.exitValue() }.getOrDefault(-1)
        return code in 0..1
    }
}
