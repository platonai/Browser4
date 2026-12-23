package ai.platon.pulsar.protocol.browser.impl

import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.protocol.browser.CdpLivenessProbe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * [NonChromiumBrowser] is the only component that can reap a non-Chromium engine process.
 *
 * The tests use a real child process (not a mocked [Process]) because the defect being guarded
 * against is precisely "the OS process outlives `close()`": a mock would always agree to die.
 * A real, portable child (`ping` on Windows, `sleep` elsewhere) is started per case and killed
 * in teardown, so the class stays fast.
 *
 * The delegate is a mock that looks *alive* ([liveDelegate]): the wrapper's watcher reaps an
 * engine whose delegate is closed or no longer active, and a default mock reports `isActive =
 * false`, i.e. it would look dead before the test starts.
 */
@Tag("Unit")
@Tag("Fast")
class NonChromiumBrowserTest {

    private val started = mutableListOf<Process>()

    @AfterEach
    fun tearDown() {
        started.forEach { runCatching { it.destroyForcibly() } }
        started.clear()
    }

    @Test
    @DisplayName("close terminates the engine child process and closes the CDP session")
    fun closeTerminatesProcessAndClosesDelegate() {
        val process = startEngineLikeProcess()
        val delegate = liveDelegate()
        val browser = NonChromiumBrowser(delegate, process, "moli")

        assertTrue(browser.isBrowserProcessAlive(), "the fake engine should be running before close")

        browser.close()

        assertFalse(browser.isBrowserProcessAlive(), "close() must reap the engine process")
        assertTrue(browser.isClosed, "the wrapper must report closed after close()")
        verify(delegate).close()
        verify(delegate, never()).destroyForcibly()
    }

    @Test
    @DisplayName("close is idempotent: the delegate is closed once and the second call is a no-op")
    fun closeIsIdempotent() {
        val process = startEngineLikeProcess()
        val delegate = liveDelegate()
        val browser = NonChromiumBrowser(delegate, process, "moli")

        browser.close()
        browser.close()

        verify(delegate, times(1)).close()
        assertFalse(browser.isBrowserProcessAlive())
    }

    @Test
    @DisplayName("close still reaps the process when the CDP session close throws")
    fun closeReapsProcessWhenDelegateCloseFails() {
        val process = startEngineLikeProcess()
        val delegate = liveDelegate()
        doThrow(IllegalStateException("cdp connection is gone")).whenever(delegate).close()
        val browser = NonChromiumBrowser(delegate, process, "moli")

        browser.close()

        assertFalse(browser.isBrowserProcessAlive(), "a failing CDP close must not leak the engine process")
    }

    @Test
    @DisplayName("close on an already exited child process does not throw")
    fun closeOnExitedProcessIsSafe() {
        val process = startEngineLikeProcess()
        process.destroyForcibly()
        assertTrue(process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
        val delegate = liveDelegate()
        val browser = NonChromiumBrowser(delegate, process, "moli")

        assertFalse(browser.isBrowserProcessAlive())
        browser.close()

        verify(delegate).close()
    }

    @Test
    @DisplayName("destroyForcibly terminates the engine and delegates the forcible CDP close")
    fun destroyForciblyTerminatesProcess() {
        val process = startEngineLikeProcess()
        val delegate = liveDelegate()
        val browser = NonChromiumBrowser(delegate, process, "moli")

        browser.destroyForcibly()

        assertFalse(browser.isBrowserProcessAlive(), "destroyForcibly() must reap the engine process")
        verify(delegate).destroyForcibly()
        verify(delegate, never()).close()
    }

    @Test
    @DisplayName("pid exposes the engine process id, or -1 once the handle is gone")
    fun pidExposesTheEngineProcess() {
        val process = startEngineLikeProcess()
        val browser = NonChromiumBrowser(mock<Browser>(), process, "moli")

        assertEquals(process.pid(), browser.pid)
    }

    @Test
    @DisplayName("a delegate closed outside the wrapper still reaps the engine process")
    fun delegateCloseReapsProcess() {
        // The product never closes the object this factory returned: the session closes the
        // browser its driver holds, which is the delegate. The watcher is what covers that path.
        val process = startEngineLikeProcess()
        val delegate = liveDelegate()
        val browser = NonChromiumBrowser(delegate, process, "moli")
        assertTrue(browser.isBrowserProcessAlive())

        // Observed on a real session close: the base browser reports Inactive/Disconnected while
        // `isClosed` still reads false — the watcher must key on that, not on isClosed alone.
        whenever(delegate.isActive).thenReturn(false)

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && browser.isBrowserProcessAlive()) {
            Thread.sleep(50)
        }
        assertFalse(browser.isBrowserProcessAlive(), "the watcher must reap the engine process")
        assertTrue(browser.isClosed)
    }

    @Test
    @DisplayName("a live delegate keeps the engine process running")
    fun liveDelegateKeepsProcessAlive() {
        val process = startEngineLikeProcess()
        val browser = NonChromiumBrowser(liveDelegate(), process, "moli")

        Thread.sleep(600)

        assertTrue(browser.isBrowserProcessAlive(), "the watcher must not kill a live session's engine")
        assertFalse(browser.isClosed)
        browser.close()
    }

    @Test
    @DisplayName("an engine that loses its CDP session is reaped although the process and isActive survive")
    fun lostCdpSessionReapsTheEngine() {
        // 现场：moli 的浏览器级 socket 断掉后进程照旧活着、照旧把自己报成 Active（readableState
        // = "Active,Disconnected"），并且一直占着它独占的 profile 锁 —— 于是替换会话的那次启动
        // 永远起不来，每个步骤都以 15 s 超时收场。
        val process = startEngineLikeProcess()
        val delegate = liveDelegate(connected = false)
        val browser = NonChromiumBrowser(delegate, process, "moli")
        assertTrue(browser.isBrowserProcessAlive())

        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && browser.isBrowserProcessAlive()) {
            Thread.sleep(50)
        }

        assertFalse(browser.isBrowserProcessAlive(), "a session-less engine must be reaped to release its profile lock")
        assertTrue(browser.isClosed)
    }

    @Test
    @DisplayName("a short disconnect does not kill the engine")
    fun shortDisconnectKeepsTheEngine() {
        // 一次失败的探测不足以判定引擎死了：探活是真实的 `Browser.getVersion`（2 s 超时），
        // 忙时偶发超时很常见，误杀一个正常引擎的代价远大于多等一次探测。
        val process = startEngineLikeProcess()
        val delegate = liveDelegate(connected = false)
        val browser = NonChromiumBrowser(delegate, process, "moli")

        // 探测间隔 2 s，这里只覆盖第一次失败的探测
        Thread.sleep(2_600)

        assertTrue(
            browser.isBrowserProcessAlive(),
            "one failed probe must not reap a working engine | closed=${browser.isClosed} pid=${process.pid()}"
        )
        assertFalse(browser.isClosed)
        browser.close()
    }

    @Test
    @DisplayName("a probe that times out keeps the engine: a busy engine is not a dead one")
    fun unresponsiveProbeKeepsTheEngine() {
        // Browser4base #29：`isConnected` 把 2 s 超时和断线都报成 false，按它回收就是在杀一个
        // 只是忙的引擎。三元探活给出 UNRESPONSIVE 时，引擎必须留着。
        val process = startEngineLikeProcess()
        val browser = NonChromiumBrowser(
            liveDelegate(connected = false),
            process,
            "moli",
            null,
            FixedProbe { CdpLivenessProbe.Result.UNRESPONSIVE },
        )

        // 跨过两次以上的探测点（间隔 2 s），仍然不能被回收
        Thread.sleep(4_600)

        assertTrue(
            browser.isBrowserProcessAlive(),
            "an unresponsive-but-open engine must not be reaped | closed=${browser.isClosed}"
        )
        assertFalse(browser.isClosed)
        browser.close()
    }

    @Test
    @DisplayName("a probe that reports a closed socket reaps the engine")
    fun closedProbeReapsTheEngine() {
        // 反方向的保证：socket 真的没了就必须回收，否则引擎继续占着它独占的 profile 锁。
        val process = startEngineLikeProcess()
        val browser = NonChromiumBrowser(
            liveDelegate(connected = true),
            process,
            "moli",
            null,
            FixedProbe { CdpLivenessProbe.Result.CLOSED },
        )
        assertTrue(browser.isBrowserProcessAlive())

        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && browser.isBrowserProcessAlive()) {
            Thread.sleep(50)
        }

        assertFalse(browser.isBrowserProcessAlive(), "a closed CDP socket must reap the engine")
        assertTrue(browser.isClosed)
    }

    // ---- helpers ------------------------------------------------------------------------

    /**
     * A tri-state probe with a fixed answer, standing in for the single-socket transport's own
     * probe so the watcher's "slow is not dead" decision can be driven directly.
     */
    private class FixedProbe(private val result: () -> CdpLivenessProbe.Result) : CdpLivenessProbe {
        override fun probe(timeoutMillis: Long): CdpLivenessProbe.Result = result()
    }

    /** A delegate that looks like a live browser: active, not closed, CDP session as requested. */
    private fun liveDelegate(connected: Boolean = true): Browser = mock<Browser>().also {
        whenever(it.isActive).thenReturn(true)
        whenever(it.isConnected).thenReturn(connected)
        whenever(it.isClosed).thenReturn(false)
    }

    /** A portable child that stays alive long enough for the teardown assertions. */
    private fun startEngineLikeProcess(): Process {
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        val builder = if (isWindows) {
            ProcessBuilder("cmd", "/c", "ping -n 30 127.0.0.1 > nul")
        } else {
            ProcessBuilder("sleep", "30")
        }
        return builder.start().also { started += it }
    }
}
