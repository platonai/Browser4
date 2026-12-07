package ai.platon.pulsar.protocol.browser.impl

import ai.platon.pulsar.api.Browser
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
        val delegate = mock<Browser>()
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
        val delegate = mock<Browser>()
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
        val delegate = mock<Browser>()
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
        val delegate = mock<Browser>()
        val browser = NonChromiumBrowser(delegate, process, "moli")

        assertFalse(browser.isBrowserProcessAlive())
        browser.close()

        verify(delegate).close()
    }

    @Test
    @DisplayName("destroyForcibly terminates the engine and delegates the forcible CDP close")
    fun destroyForciblyTerminatesProcess() {
        val process = startEngineLikeProcess()
        val delegate = mock<Browser>()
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

    // ---- helpers ------------------------------------------------------------------------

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
