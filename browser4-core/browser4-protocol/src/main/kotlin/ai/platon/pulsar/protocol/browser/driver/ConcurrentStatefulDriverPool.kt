package ai.platon.pulsar.protocol.browser.driver

import ai.platon.pulsar.api.AbstractWebDriver
import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.common.warnInterruptible
import ai.platon.pulsar.api.BrowserManager
import ai.platon.pulsar.api.WebDriver
import kotlinx.coroutines.runBlocking
import java.util.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class ConcurrentStatefulDriverPool(
    private val browserManager: BrowserManager,
    private val capacity: Int
) {
    private val logger = getLogger(this)

    private val lock = ReentrantLock()
    private val standbyAvailable = lock.newCondition()

    /**
     * The pool no longer accepts work after it is retired or closed. Every queue and driver
     * transition checks this flag under [lock], so a late `put` can not resurrect a driver that
     * has already been drained by [retire] or [closeAll].
     */
    private var retired = false

    /**
     * Keep standby drivers
     * */
    private val _standbyDrivers = ArrayBlockingQueue<WebDriver>(2 * capacity)

    /**
     * Keep working drivers
     * */
    private val _workingDrivers = ConcurrentLinkedQueue<WebDriver>()

    /**
     * Keep retired drivers
     * */
    private val _retiredDrivers = ConcurrentLinkedQueue<WebDriver>()

    /**
     * Keep closed drivers
     * */
    private val _closedDrivers = ConcurrentHashMap.newKeySet<WebDriver>()

    /**
     * Keep standby drivers
     * */
    val standbyDrivers: Queue<WebDriver> get() = _standbyDrivers

    /**
     * Keep working drivers
     * */
    val workingDrivers: Queue<WebDriver> get() = _workingDrivers

    /**
     * Keep retired drivers
     * */
    val retiredDrivers: Queue<WebDriver> get() = _retiredDrivers

    /**
     * Keep closed drivers
     * */
    val closedDrivers: Set<WebDriver> get() = _closedDrivers

    val activeDriverCount
        get() = lock.withLock { workingDrivers.size + standbyDrivers.size }

    @Throws(InterruptedException::class)
    fun poll(timeout: Long, unit: TimeUnit): WebDriver? {
        val timeoutNanos = unit.toNanos(timeout).coerceAtLeast(0L)
        val deadline = System.nanoTime() + timeoutNanos
        val toClose = mutableListOf<AbstractWebDriver>()
        var result: WebDriver? = null

        try {
            lock.lockInterruptibly()
            try {
                while (true) {
                    if (retired) {
                        break
                    }

                    val driver = _standbyDrivers.poll()
                    if (driver != null) {
                        if (driver !is AbstractWebDriver) {
                            continue
                        }
                        if (driver.isRetired || driver.isQuit || driver.isCrashed) {
                            // Never hand out a terminal driver: move it to the closed state.
                            moveToClosedLocked(driver)
                            toClose.add(driver)
                            continue
                        }
                        driver.startWork()
                        _workingDrivers.add(driver)
                        result = driver
                        break
                    }

                    if (timeoutNanos <= 0L) {
                        break
                    }
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0L) {
                        break
                    }
                    standbyAvailable.awaitNanos(remaining)
                }
            } finally {
                lock.unlock()
            }
        } finally {
            toClose.forEach { closeDriverOutsideLock(it) }
        }

        return result
    }

    /**
     * Move a driver back to standby, or close it when it is not in a recyclable state or the
     * pool has already retired/closed.
     *
     * The state checks and the transition happen under the same lock as [retire] and [closeAll]:
     * a driver that was retired to RETIRED can no longer be flipped back to READY and offered
     * to standby.
     */
    fun offer(driver: WebDriver) {
        require(driver is AbstractWebDriver)
        var closeNeeded: AbstractWebDriver? = null

        lock.withLock {
            val recyclable = !retired && driver.isRecyclable &&
                !driver.isRetired && !driver.isQuit && !driver.isCrashed
            if (!recyclable) {
                moveToClosedLocked(driver)
                if (!driver.isRetired && !driver.isQuit) {
                    driver.retire()
                }
                closeNeeded = driver
                return@withLock
            }

            driver.free()
            _workingDrivers.remove(driver)
            if (!_standbyDrivers.offer(driver)) {
                // Standby queue is bounded; never drop a driver silently.
                driver.retire()
                moveToClosedLocked(driver)
                closeNeeded = driver
            } else {
                standbyAvailable.signalAll()
            }
        }

        closeNeeded?.let { closeDriverOutsideLock(it) }
    }

    fun close(driver: WebDriver) {
        require(driver is AbstractWebDriver)
        lock.withLock {
            moveToClosedLocked(driver)
            if (!driver.isRetired && !driver.isQuit) {
                driver.retire()
            }
        }
        closeDriverOutsideLock(driver)
    }

    fun retire() {
        val drivers: List<AbstractWebDriver> = lock.withLock {
            if (retired) {
                emptyList()
            } else {
                retired = true
                val all = _standbyDrivers + _workingDrivers
                val typed = all.map { driver ->
                    require(driver is AbstractWebDriver) {
                        "Only AbstractWebDriver is supported, but got ${driver.javaClass.name}"
                    }
                    driver
                }
                _standbyDrivers.clear()
                _workingDrivers.clear()
                _retiredDrivers.addAll(typed)

                // State transition and queue move are atomic; cancel/retire the drivers before
                // releasing the lock so a late offer() observes the RETIRED state.
                typed.forEach { driver ->
                    // cancel the driver so the fetch task return immediately
                    driver.cancel()
                    // retire the driver, so it should not be used to fetch pages anymore
                    driver.retire()
                }
                standbyAvailable.signalAll()
                typed
            }
        }

        // driver.stop() performs a CDP round trip; never hold the pool lock while waiting.
        drivers.forEach { driver ->
            kotlin.runCatching { runBlocking { driver.stop() } }.onFailure { warnInterruptible(this, it) }
        }
    }

    fun cancelAll() {
        lock.withLock {
            _workingDrivers.forEach { (it as? AbstractWebDriver)?.cancel() }
        }
    }

    /**
     * Transition every driver in this pool to closed and close it. Used by
     * [LoadingWebDriverPool.close] instead of dropping queue references.
     */
    fun closeAll() {
        val drivers: List<AbstractWebDriver>
        lock.withLock {
            retired = true
            val all = _standbyDrivers + _workingDrivers + _retiredDrivers
            drivers = all.distinct().map { driver ->
                require(driver is AbstractWebDriver) {
                    "Only AbstractWebDriver is supported, but got ${driver.javaClass.name}"
                }
                driver
            }
            _standbyDrivers.clear()
            _workingDrivers.clear()
            _retiredDrivers.clear()
            drivers.forEach { driver ->
                if (!driver.isRetired && !driver.isQuit) {
                    driver.cancel()
                    driver.retire()
                }
                _closedDrivers.add(driver)
            }
            standbyAvailable.signalAll()
        }

        drivers.forEach { driver ->
            closeDriverOutsideLock(driver)
        }
    }

    fun clear() {
        lock.withLock {
            standbyDrivers.clear()
            workingDrivers.clear()
            retiredDrivers.clear()
            _closedDrivers.clear()
            standbyAvailable.signalAll()
        }
    }

    private fun moveToClosedLocked(driver: WebDriver) {
        _standbyDrivers.remove(driver)
        _workingDrivers.remove(driver)
        _retiredDrivers.remove(driver)
        _closedDrivers.add(driver)
        standbyAvailable.signalAll()
    }

    private fun closeDriverOutsideLock(driver: WebDriver) {
        if (driver !is AbstractWebDriver) {
            return
        }
        // Close the connection/tab outside the pool lock: a close can block on the CDP transport.
        // runCatching is intentional - a broken driver must not break the pool transition.
        runCatching { browserManager.closeDriver(driver) }.onFailure { warnInterruptible(this, it) }
    }
}
