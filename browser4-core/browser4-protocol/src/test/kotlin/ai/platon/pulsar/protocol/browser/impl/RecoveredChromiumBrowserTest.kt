package ai.platon.pulsar.protocol.browser.impl

import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.chrome.ChromeLauncher
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [RecoveredChromiumBrowser] is the only component that can reap a Chromium process Browser4
 * adopted from a published DevTools endpoint: the launcher no longer holds the child handle, and
 * the browser built from the port has no launcher of its own.
 *
 * The endpoint is simulated with a real [ServerSocket] instead of a mocked connect, because the
 * behaviour under test is "kill only while the adopted endpoint still answers" — a mock would
 * always agree with whatever the test asserts. The launcher mock closes that socket when asked to
 * kill, the observable effect of a kill that works; the real browser scenario lives in
 * [ChromiumProfileAdoptionE2ETest].
 */
@Tag("Unit")
@Tag("Fast")
class RecoveredChromiumBrowserTest {

    @Test
    @DisplayName("close closes the delegate and reaps the adopted process")
    fun closeClosesDelegateAndReaps() {
        ServerSocket(0).use { endpoint ->
            val delegate = liveBrowser(endpoint.localPort)
            val launcher = stoppingLauncher(endpoint)
            val browser = newWrapper(delegate, launcher)

            browser.close()

            verify(delegate).close()
            verify(launcher).destroyForcibly()
            assertTrue(browser.isClosed)
        }
    }

    @Test
    @DisplayName("close is idempotent: the browser is closed and reaped once")
    fun closeIsIdempotent() {
        ServerSocket(0).use { endpoint ->
            val delegate = liveBrowser(endpoint.localPort)
            val launcher = stoppingLauncher(endpoint)
            val browser = newWrapper(delegate, launcher)

            browser.close()
            browser.close()

            verify(delegate, times(1)).close()
            verify(launcher, times(1)).destroyForcibly()
        }
    }

    @Test
    @DisplayName("does not kill anything when the adopted endpoint is already gone")
    fun doesNotReapWhenEndpointIsGone() {
        val closedEndpoint = ServerSocket(0).use { it.localPort }
        val delegate = liveBrowser(closedEndpoint)
        val launcher = mock<ChromeLauncher>()
        val browser = newWrapper(delegate, launcher)

        browser.close()

        verify(delegate).close()
        verify(launcher, never()).destroyForcibly()
    }

    @Test
    @DisplayName("reaps the process when the delegate is closed outside the wrapper")
    fun reapsWhenDelegateIsClosedElsewhere() {
        ServerSocket(0).use { endpoint ->
            val delegateClosed = AtomicBoolean(false)
            val delegate = mock<Browser> {
                on { port } doReturn endpoint.localPort
                on { isActive } doAnswer { !delegateClosed.get() }
                on { isClosed } doAnswer { delegateClosed.get() }
            }
            val launcher = stoppingLauncher(endpoint)
            val browser = newWrapper(delegate, launcher)

            // In the product the session closes the browser its driver holds, i.e. the delegate.
            delegateClosed.set(true)

            val deadline = System.currentTimeMillis() + 3_000
            var reaped = false
            while (!reaped && System.currentTimeMillis() < deadline) {
                reaped = runCatching { verify(launcher).destroyForcibly(); true }.getOrDefault(false)
                if (!reaped) {
                    Thread.sleep(50)
                }
            }

            assertTrue(reaped, "the wrapper must reap a browser whose delegate was closed elsewhere")
            assertTrue(browser.isClosed, "the wrapper must follow a delegate closed elsewhere")
        }
    }

    @Test
    @DisplayName("destroyForcibly reaps the process and destroys the delegate")
    fun destroyForciblyReaps() {
        ServerSocket(0).use { endpoint ->
            val delegate = liveBrowser(endpoint.localPort)
            val launcher = stoppingLauncher(endpoint)
            val browser = newWrapper(delegate, launcher)

            browser.destroyForcibly()

            verify(launcher).destroyForcibly()
            verify(delegate).destroyForcibly()
            assertTrue(browser.isClosed)
        }
    }

    /** Short reap waits: without a browser socket the CDP close fallback is not attempted. */
    private fun newWrapper(delegate: Browser, launcher: ChromeLauncher) =
        RecoveredChromiumBrowser(
            delegate, launcher,
            browserWebSocketUrl = null,
            reapWaitMillis = 50,
            cdpCloseWaitMillis = 50,
        )

    /** A launcher whose kill releases the simulated endpoint, so the reap is observed as done. */
    private fun stoppingLauncher(endpoint: ServerSocket): ChromeLauncher = mock {
        on { destroyForcibly() } doAnswer { endpoint.close() }
    }

    /** A delegate that looks alive: a default mock reports `isActive = false` and would be reaped at once. */
    private fun liveBrowser(endpointPort: Int): Browser = mock {
        on { port } doReturn endpointPort
        on { isActive } doReturn true
        on { isClosed } doReturn false
    }
}
