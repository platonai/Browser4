package ai.platon.pulsar.protocol.browser.impl

import ai.platon.pulsar.common.config.ImmutableConfig
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * 非 Chromium 引擎启动失败的可见性与失败速度。
 *
 * 这两件事曾让一个真实的排查链条完全断掉：引擎因为 "profile 已被上一个进程锁住" 而立刻退出，
 * 但工厂既不读它的控制台、也不看它是否已经退出，于是每次失败都报成同一句
 * `did not become ready within 15s`，并且让上层的每个重试都白等满 15 s。
 */
@Tag("Unit")
@Tag("Fast")
class NonChromiumLaunchFailureTest {

    private val factory = DefaultBrowserFactory(ImmutableConfig())

    private val processes = mutableListOf<Process>()
    private val dirs = mutableListOf<Path>()

    @AfterEach
    fun tearDown() {
        processes.forEach { runCatching { it.destroyForcibly() } }
        processes.clear()
        dirs.forEach { runCatching { it.toFile().deleteRecursively() } }
        dirs.clear()
    }

    @Test
    @DisplayName("stops waiting for the CDP port as soon as the engine process exits")
    fun failsFastWhenTheEngineExitsDuringStartup() {
        val process = startQuickExitingProcess()
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS), "the fake engine should exit")

        val port = pickFreePort()
        val startedAt = System.currentTimeMillis()
        val ready = factory.waitForPort("127.0.0.1", port, process, timeoutMs = 15_000)
        val elapsed = System.currentTimeMillis() - startedAt

        assertFalse(ready, "a dead engine never opens its CDP port")
        assertTrue(
            elapsed < 3_000,
            "a dead engine must fail the wait immediately instead of burning the 15 s budget, took $elapsed ms"
        )
    }

    @Test
    @DisplayName("quotes the engine's own console output when the launch fails")
    fun reportsTheEngineConsoleOutput() {
        val dir = tempDir()
        val consoleLog = dir.resolve("browser4-engine-console.log")
        // 真实 moli 1.1.32 在 profile 被占用时的 stderr 原文
        val engineMessage = "Error: browser profile `$dir\\PULSAR_CHROME` is already locked by " +
            "`$dir\\PULSAR_CHROME\\moli-profile.lock`"
        Files.writeString(consoleLog, engineMessage + System.lineSeparator())
        val process = startQuickExitingProcess()
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))

        val detail = factory.engineStartFailureDetail(process, consoleLog)

        assertTrue(detail.contains("exited with code"), "the exit status must be part of the message: $detail")
        assertTrue(detail.contains("already locked"), "the engine's own reason must survive: $detail")
        assertTrue(detail.contains(consoleLog.toString()), "the console log path must be discoverable: $detail")
    }

    @Test
    @DisplayName("states that there was no console output instead of quoting nothing")
    fun reportsMissingConsoleOutput() {
        val dir = tempDir()
        val process = startQuickExitingProcess()
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))

        val detail = factory.engineStartFailureDetail(process, dir.resolve("absent.log"))

        assertTrue(detail.contains("(no console output)"), "an empty console must be stated explicitly: $detail")
    }

    @Test
    @DisplayName("quotes the tail of a large console log without reading all of it")
    fun reportsTheTailOfALargeConsoleLog() {
        val dir = tempDir()
        val consoleLog = dir.resolve("browser4-engine-console.log")
        // Much larger than the read window: only the end can be quoted.
        val filler = "old noise line\n".repeat(100_000)
        Files.writeString(consoleLog, "BEGIN-OF-LOG\n" + filler + "profile is already locked\n")
        val process = startQuickExitingProcess()
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))

        val detail = factory.engineStartFailureDetail(process, consoleLog)

        assertTrue(detail.contains("already locked"), "the real cause lives at the end: ${detail.take(200)}")
        assertFalse(detail.contains("BEGIN-OF-LOG"), "the head of the log must not be read or quoted")
    }

    @Test
    @DisplayName("rotates the console log once it grows past the cap, keeping one generation")
    fun rotatesAConsoleLogThatGrewPastTheCap() {
        val dir = tempDir()
        val consoleLog = dir.resolve("browser4-engine-console.log")
        Files.write(consoleLog, ByteArray(6 * 1024 * 1024) { 'x'.code.toByte() })

        factory.rotateEngineConsoleLog(consoleLog)

        val previous = dir.resolve("browser4-engine-console.log.1")
        assertTrue(Files.exists(previous), "the previous generation must be kept for diagnosis")
        assertTrue(Files.size(previous) >= 6L * 1024 * 1024, "the rotated file must hold the whole log")
        assertFalse(Files.exists(consoleLog), "the next launch appends to a fresh log")
    }

    @Test
    @DisplayName("leaves a console log below the cap alone")
    fun keepsASmallConsoleLogInPlace() {
        val dir = tempDir()
        val consoleLog = dir.resolve("browser4-engine-console.log")
        Files.writeString(consoleLog, "profile is already locked\n")

        factory.rotateEngineConsoleLog(consoleLog)

        assertFalse(Files.exists(dir.resolve("browser4-engine-console.log.1")))
        assertTrue(Files.readString(consoleLog).contains("already locked"))
    }

    // ---- helpers ------------------------------------------------------------------------

    private fun tempDir(): Path = Files.createTempDirectory("non-chromium-launch").also { dirs.add(it) }

    private fun pickFreePort(): Int =
        java.net.ServerSocket(0).use { it.localPort }

    /** 一个立刻退出的子进程：模拟启动期就死掉的引擎。 */
    private fun startQuickExitingProcess(): Process {
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val builder = if (isWindows) {
            ProcessBuilder("cmd", "/c", "exit 1")
        } else {
            ProcessBuilder("sh", "-c", "exit 1")
        }
        return builder.start().also { processes += it }
    }
}
