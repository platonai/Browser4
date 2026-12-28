/**
 * Copyright (c) Vincent Zhang, ivincent.zhang@gmail.com, Platon.AI.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package ai.platon.pulsar.protocol.browser.emulator.impl

import ai.platon.browser4.common.B4DiagStages
import ai.platon.pulsar.api.AbstractWebDriver
import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.BrowserManager
import ai.platon.pulsar.api.model.IllegalWebDriverStateException
import ai.platon.pulsar.api.model.WebDriverCancellationException
import ai.platon.pulsar.api.model.WebDriverException
import ai.platon.pulsar.browser.privacy.PrivacyManager
import ai.platon.pulsar.common.AppContext
import ai.platon.pulsar.common.brief
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.stringify
import ai.platon.pulsar.api.WebDriver
import ai.platon.pulsar.persist.AbstractWebPage
import ai.platon.pulsar.persist.WebPage
import ai.platon.pulsar.skeleton.common.persist.ext.browseEventHandlers
import ai.platon.pulsar.skeleton.workflow.fetch.FetchResult
import ai.platon.pulsar.skeleton.workflow.fetch.FetchTask
import ai.platon.pulsar.skeleton.workflow.fetch.WebDriverFetcher
import ai.platon.pulsar.skeleton.workflow.protocol.ForwardingResponse
import ai.platon.pulsar.skeleton.workflow.protocol.Response
import ai.platon.pulsar.skeleton.workflow.protocol.browser.AbstractBrowserFetcher
import ai.platon.pulsar.skeleton.workflow.protocol.browser.BrowserEmulator
import ai.platon.pulsar.skeleton.workflow.protocol.browser.IncognitoBrowserFetcher
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Created by Vincent on 18-1-1.
 * Copyright @ 2013-2023 Platon AI. All rights reserved
 */
open class BrowserWebDriverFetcher(
    val browserEmulator: BrowserEmulator,
    val conf: ImmutableConfig
) : WebDriverFetcher {
    private val logger = LoggerFactory.getLogger(BrowserWebDriverFetcher::class.java)!!

    enum class EventType {
        willFetch,
        fetched
    }

    @Throws(Exception::class)
    override suspend fun fetchDeferred(url: String, driver: WebDriver): FetchResult {
        return fetchDeferred(FetchTask.create(url, conf.toVolatileConfig()), driver)
    }

    @Throws(Exception::class)
    override suspend fun fetchDeferred(task: FetchTask, driver: WebDriver): FetchResult {
        B4DiagStages.mark(task.page.id, B4DiagStages.WILL_FETCH_START)
        emit(EventType.willFetch, task.page, driver)
        B4DiagStages.mark(task.page.id, B4DiagStages.WILL_FETCH_END)

        val result = try {
            browserEmulator.visit(task, driver)
        } catch (e: IllegalWebDriverStateException) {
            logger.warn("Illegal webdriver, cancel the task | {}", e.message)
            FetchResult.canceled(task)
        }

        emit(EventType.fetched, task.page, driver)

        return result
    }

    private suspend fun emit(type: EventType, page: WebPage, driver: WebDriver) {
        val event = page.browseEventHandlers ?: return
        when (type) {
            EventType.willFetch -> notify(type.name) { event.onWillFetch(page, driver) }
            EventType.fetched -> notify(type.name) { event.onFetched(page, driver) }
        }
    }

    private suspend fun notify(name: String, action: suspend () -> Unit) {
        val e = kotlin.runCatching { action() }.exceptionOrNull()

        if (e != null) {
            handleEventException(name, e)
        }
    }

    private fun handleEventException(name: String, e: Throwable) {
        when (e) {
            is WebDriverCancellationException -> logger.info("Web driver is cancelled")
            is WebDriverException -> logger.warn(e.brief("[Ignored][$name] "))
            is Exception -> logger.warn(e.brief("[Ignored][$name] "))
            else -> logger.error(e.stringify("[Unexpected][$name] "))
        }
    }
}

/**
 * Created by Vincent on 18-1-1.
 * Copyright @ 2013-2023 Platon AI. All rights reserved
 */
open class PrivacyManagedBrowserFetcher constructor(
    val browserManager: BrowserManager,
    override val privacyManager: PrivacyManager,
    override val browserEmulator: BrowserEmulator,
    override val conf: ImmutableConfig,
    private val closeCascaded: Boolean = false
) : AbstractBrowserFetcher(), IncognitoBrowserFetcher {
    private val logger = LoggerFactory.getLogger(PrivacyManagedBrowserFetcher::class.java)!!

    override val webdriverFetcher by lazy { BrowserWebDriverFetcher(browserEmulator, conf) }

    private val closed = AtomicBoolean()
    private val illegalState = AtomicBoolean()
    override val isActive get() = !illegalState.get() && !closed.get() && AppContext.isActive

    /**
     * One lease per web driver, keyed by the driver identity: a tab a session is
     * bound to is driven by one fetch at a time, see [fetchDeferred].
     */
    private val driverLeases = DriverLeaseRegistry()

    /**
     * Active fetch tasks, so [cancel] / [cancelAll] can actually transition task and driver state.
     * */
    private val runningTasks = ConcurrentHashMap<Int, FetchTask>()
    private val taskDrivers = ConcurrentHashMap<Int, WebDriver>()

    /**
     * Fetch page content
     * */
    @Throws(Exception::class)
    override suspend fun fetchContentDeferred(page: WebPage): Response {
        if (!isActive) {
            return ForwardingResponse.canceled(page)
        }

        if (page.isInternal) {
            logger.warn("Unexpected internal page | {}", page.url)
            return ForwardingResponse.canceled(page)
        }

        val task = FetchTask.create(page)
        return fetchDeferred(task)
    }

    /**
     * Fetches the content of a web page asynchronously using the provided fetch task.
     *
     * This method attempts to retrieve a web driver for the given page. If a specific driver is found,
     * it is used to fetch the page content. Otherwise, the task is executed within a privacy context
     * using the `PrivacyManager` to obtain a driver.
     *
     * @param task The fetch task containing the details of the page to be fetched.
     * @return A `Response` object containing the result of the fetch operation.
     * @throws Exception If an error occurs during the fetch process.
     */
    @Throws(Exception::class)
    suspend fun fetchDeferred(task: FetchTask): Response {
        runningTasks[task.id] = task
        B4DiagStages.mark(task.page.id, B4DiagStages.REQUEST_START)
        try {
            // Attempt to get a specified web driver for the page
            val driver = getWebDriver(task.page)
            if (driver != null) {
                // A driver that did not come from the pool is used by whoever asks
                // for it, so two concurrent fetches can end up driving the same tab:
                // the second navigation advances the tab while the first is still
                // capturing, and the capture then reads a document another fetch
                // produced (the snapshot-origin guard refuses it, and before the
                // guard existed the page was recorded under the wrong URL).
                // Drive it under a per-driver lease so a tab only ever has one
                // fetch's navigation in flight.
                if (driverLeases.tryAcquire(driver.id, DRIVER_LEASE_TIMEOUT_MILLIS)) {
                    try {
                        taskDrivers[task.id] = driver
                        B4DiagStages.mark(task.page.id, B4DiagStages.DRIVER_ACQUIRED)
                        return webdriverFetcher.fetchDeferred(task, driver).response
                    } finally {
                        taskDrivers.remove(task.id)
                        driverLeases.release(driver.id)
                    }
                }

                // The driver stayed busy for longer than a whole fetch should take.
                // Waiting any longer would stall the caller, and driving the tab
                // concurrently is what corrupts the capture, so lease an independent
                // tab from the pool instead.
                logger.warn(
                    "{}. The specified web driver #{} is busy with another fetch for more than {}ms, " +
                            "leasing an independent driver instead of sharing the tab | {}",
                    task.page.id, driver.id, DRIVER_LEASE_TIMEOUT_MILLIS, task.url
                )
            }

            // If no driver is specified, execute the task within a privacy context
            // The PrivacyManager will provide a driver for the task
            return privacyManager.run(task) { _, driver2 ->
                taskDrivers[task.id] = driver2
                B4DiagStages.mark(task.page.id, B4DiagStages.DRIVER_ACQUIRED)
                try {
                    webdriverFetcher.fetchDeferred(task, driver2)
                } finally {
                    taskDrivers.remove(task.id)
                }
            }.response
        } finally {
            runningTasks.remove(task.id)
            taskDrivers.remove(task.id)
        }
    }

    override fun reset() {
        privacyManager.reset("reset")
    }

    override fun cancel(page: WebPage) {
        runningTasks.values
            .filter { it.page.id == page.id || it.page.url == page.url }
            .forEach { cancelTask(it) }
    }

    override fun cancelAll() {
        runningTasks.values.toList().forEach { cancelTask(it) }
    }

    private fun cancelTask(task: FetchTask) {
        val driver = taskDrivers.remove(task.id)
        if (driver is AbstractWebDriver) {
            driver.cancel()
        }
        browserEmulator.cancelNow(task)
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            if (closeCascaded) {
                browserEmulator.close()
                privacyManager.close()
            }
        }
    }

    /**
     * Get the web driver for the given page.
     * * If the page has a specified web driver, it will be used.
     * * If the page has a specified browser, a random web driver from that browser will be used.
     * * If neither is specified, the PrivacyManager will be used to get a web driver.
     * */
    private fun getWebDriver(page: WebPage): WebDriver? {
        val driver = getSpecifiedWebDriver(page)
        if (driver != null) {
            return driver
        }

        val browser = getSpecifiedBrowser(page) ?: return null

        // Only when the browser is specified, we can get a random driver, otherwise,
        // we will use the PrivacyManager to get a driver
        return getRandomWebDriver(browser)
    }

    /**
     * Get the specified web driver.
     *
     * You can set the web driver using the following ways:
     *
     * ```kotlin
     * session.bindDriver(driver)
     * ```
     *
     * Or internally:
     *
     * ```kotlin
     * page.putBean(driver)
     * session.sessionConfig.putBean(driver)
     * ```
     *
     * @param page The page to fetch
     * */
    private fun getSpecifiedWebDriver(page: WebPage): WebDriver? {
        require(page is AbstractWebPage)
        // Specified driver is always used
        val driver = page.getBeanOrNull(WebDriver::class.java)
            ?: page.conf.getBeanOrNull(WebDriver::class) // page.conf data inherits from session.sessionConfig
            ?: page.conf.getBeanOrNull(WebDriver::class.java)
        return driver as? WebDriver
    }

    private fun getSpecifiedBrowser(page: WebPage): Browser? {
        val browser = page.getBeanOrNull(Browser::class.java)
            ?: page.conf.getBeanOrNull(Browser::class)
            ?: page.conf.getBeanOrNull(Browser::class.java)
        return browser as? Browser
    }

    private fun getRandomWebDriver(browser: Browser): WebDriver {
        val drivers = browser.drivers.values
        if (drivers.isEmpty()) {
            return browser.newDriver()
        }

        return drivers.shuffled().firstOrNull() ?: browser.newDriver()
    }

    companion object {
        /**
         * How long a fetch waits for the specified driver's lease before falling
         * back to an independent driver from the pool.
         *
         * The lease is meant to be held for the duration of one fetch (seconds on
         * a healthy page), so this only fires when a tab is genuinely stuck.  It
         * is deliberately much longer than a page load: falling back too eagerly
         * would move pages off the session's tab (losing its cookies and login
         * state) for a queue that is merely a few fetches deep.
         */
        const val DRIVER_LEASE_TIMEOUT_MILLIS = 60_000L
    }
}
