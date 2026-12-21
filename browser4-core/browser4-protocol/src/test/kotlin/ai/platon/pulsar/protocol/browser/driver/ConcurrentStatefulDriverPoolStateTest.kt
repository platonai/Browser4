package ai.platon.pulsar.protocol.browser.driver

import ai.platon.pulsar.api.AbstractWebDriver
import ai.platon.pulsar.api.BrowserManager
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.TimeUnit

@Tag("Unit")
@Tag("Fast")
@DisplayName("ConcurrentStatefulDriverPool state transitions")
class ConcurrentStatefulDriverPoolStateTest {

    private fun newDriver(): AbstractWebDriver {
        val driver = mock<AbstractWebDriver>()
        whenever(driver.isRecyclable).thenReturn(true)
        return driver
    }

    @Test
    @DisplayName("offer closes a retired driver instead of resurrecting it into standby")
    fun testOfferClosesRetiredDriver() {
        val manager = mock<BrowserManager>()
        val pool = ConcurrentStatefulDriverPool(manager, 2)
        val driver = newDriver()

        pool.offer(driver)
        assertTrue(pool.standbyDrivers.contains(driver))

        // Simulate retire() transitioning the driver right before the task returns it.
        whenever(driver.isRetired).thenReturn(true)
        pool.offer(driver)

        assertTrue(pool.standbyDrivers.isEmpty(), "a retired driver must not be offered to standby")
        assertTrue(pool.workingDrivers.isEmpty(), "a retired driver must not stay in working")
        assertTrue(pool.closedDrivers.contains(driver), "the driver should be recorded as closed")
        verify(manager).closeDriver(driver)
    }

    @Test
    @DisplayName("offer closes a non-recyclable driver instead of leaking it in working")
    fun testOfferClosesNonRecyclableDriver() {
        val manager = mock<BrowserManager>()
        val pool = ConcurrentStatefulDriverPool(manager, 2)
        val driver = newDriver()
        whenever(driver.isRecyclable).thenReturn(false)

        pool.offer(driver)

        assertTrue(pool.standbyDrivers.isEmpty())
        assertTrue(pool.workingDrivers.isEmpty(), "a non-recyclable driver must not occupy a working slot")
        assertTrue(pool.closedDrivers.contains(driver))
        verify(manager).closeDriver(driver)
    }

    @Test
    @DisplayName("retire drains standby drivers and rejects late offers")
    fun testRetireRejectsLateOffer() {
        val manager = mock<BrowserManager>()
        val pool = ConcurrentStatefulDriverPool(manager, 2)
        val driver = newDriver()
        pool.offer(driver)

        pool.retire()

        verify(driver).cancel()
        verify(driver).retire()
        assertTrue(pool.standbyDrivers.isEmpty())
        assertTrue(pool.retiredDrivers.contains(driver))

        // A late put after retirement must close the driver, never re-offer it to standby.
        pool.offer(driver)
        assertTrue(pool.standbyDrivers.isEmpty(), "a retired pool must not accept drivers into standby")
        verify(manager).closeDriver(driver)
    }

    @Test
    @DisplayName("poll returns null after the pool is retired")
    fun testPollReturnsNullAfterRetire() {
        val manager = mock<BrowserManager>()
        val pool = ConcurrentStatefulDriverPool(manager, 2)
        val driver = newDriver()
        pool.offer(driver)

        pool.retire()

        assertNull(pool.poll(0, TimeUnit.MILLISECONDS), "a retired pool must not hand out drivers")
    }

    @Test
    @DisplayName("closeAll retires and closes every driver in the pool")
    fun testCloseAllClosesDrivers() {
        val manager = mock<BrowserManager>()
        val pool = ConcurrentStatefulDriverPool(manager, 2)
        val driver = newDriver()
        pool.offer(driver)

        pool.closeAll()

        verify(driver).cancel()
        verify(driver).retire()
        verify(manager).closeDriver(driver)
        assertTrue(pool.activeDriverCount == 0)
        assertTrue(pool.standbyDrivers.isEmpty())
        assertTrue(pool.workingDrivers.isEmpty())
    }
}
