package ai.platon.pulsar.protocol.browser.context

import ai.platon.pulsar.protocol.browser.DefaultWebDriverPoolManager
import ai.platon.pulsar.api.BrowserProfile
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.UserAgent
import ai.platon.pulsar.browser.privacy.PrivacyContext
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.browser.fingerprint.Fingerprint
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.common.printlnPro
import ai.platon.pulsar.api.WebDriver
import ai.platon.pulsar.persist.WebPageExt
import ai.platon.pulsar.protocol.browser.driver.WebDriverPoolManager
import ai.platon.pulsar.protocol.browser.emulator.context.MultiPrivacyContextManager
import ai.platon.pulsar.skeleton.PulsarSettings
import ai.platon.pulsar.skeleton.workflow.fetch.FetchResult
import ai.platon.pulsar.skeleton.workflow.fetch.FetchTask
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.apache.commons.lang3.RandomStringUtils
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import java.net.URI
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds

@Tag("RequiresBrowser")
class PrivacyContextManagerTests {
    private val logger = getLogger(this)
    private val contextPathBase = Files.createTempDirectory("test-")
    private val contextPath = contextPathBase.resolve("cx.5kDMDS2")
    private val contextPath2 = contextPathBase.resolve("cx.7KmtAC2")
    private val conf = MutableConfig()
    private lateinit var driverPoolManager: WebDriverPoolManager

    @BeforeTest
    fun setup() {
        // Keep these settings in the session config: the conf-less overloads write JVM-wide
        // system properties (browser.context.number, browser.max.open.tabs, ...), which leak
        // into every other test sharing this fork.
        PulsarSettings.maxBrowserContexts(6, conf).maxOpenTabs(10, conf)
        BrowserSettings.withSequentialBrowsers(15, conf)
        driverPoolManager = DefaultWebDriverPoolManager(conf)
    }

    @AfterTest
    fun tearDown() {
        driverPoolManager.close()
        try {
            if (Files.exists(contextPathBase)) {
                Files.walk(contextPathBase)
                    .filter { it.fileName.toString().startsWith("cx.") }
                    .forEach { Files.delete(it) }
            }
        } catch (_: java.nio.file.NoSuchFileException) {
            // Directory may have been cleaned up concurrently
        }
    }

    @Test
    fun testPrivacyContextReport() {
        var report = String.format(
            "Privacy context has lived for %s | %s | %s" +
                    " | success: %s(%s pages/s) | small: %s(%s) | traffic: %s(%s/s) | tasks: %s total run: %s | proxy: %s",
            // Privacy context has lived for {} | {} | {}
            Duration.ofMinutes(1), "03092518dNOgA1", "active ready",
            // success: {}({} pages/s)
            1023, String.format("%.2f", 0.45),
            // small: {}({})
            101, String.format("%.1f%%", 100 * 0.01),
            // traffic: {}({}/s)
            "1G",
            "1M",
            // tasks: {} total run: {}
            123, 234,
            // proxy: {}
            "8.8.8.8"
        )

        // logPrintln(report)

        assertTrue { report.contains("Privacy context has lived for PT1M | 03092518dNOgA1 | active ready") }
        assertTrue { report.contains("success: 1023(0.45 pages/s)") }
        assertTrue { report.contains("small: 101(1.0%)") }
        assertTrue { report.contains("traffic: 1G(1M/s)") }
        assertTrue { report.contains("tasks: 123 total run: 234") }
    }

    @Test
    fun testPrivacyContextComparison() {
        val privacyManager = MultiPrivacyContextManager(driverPoolManager, conf)
        val fingerprint = Fingerprint(BrowserType.PULSAR_CHROME)

        val pc = privacyManager.tryGetNextReadyPrivacyContext(fingerprint)
        assertTrue { pc.isActive }
        assertTrue { pc.isReady }
        privacyManager.close(pc)
        assertTrue { !pc.isActive }
        assertFalse { privacyManager.temporaryContexts.containsKey(pc.profile) }
        assertFalse { privacyManager.temporaryContexts.containsValue(pc) }

        val pc2 = privacyManager.tryGetNextReadyPrivacyContext(fingerprint)
        assertTrue { pc2.isActive }
        assertTrue { pc2.isReady }
        printlnPro(pc.profile.contextDir)
        printlnPro(pc2.profile.contextDir)
        assertNotEquals(pc.profile, pc2.profile)
        assertNotEquals(pc, pc2)
        assertTrue { privacyManager.temporaryContexts.containsKey(pc2.profile) }
        assertTrue { privacyManager.temporaryContexts.containsValue(pc2) }
    }

    @Test
    fun testPrivacyContextClosingConcurrently() {
        val privacyManager = MultiPrivacyContextManager(driverPoolManager, conf)
        val userAgents = UserAgent()

        val volatileContexts = ConcurrentLinkedDeque<PrivacyContext>()
        val producer = Executors.newScheduledThreadPool(50)
        val closer = Executors.newScheduledThreadPool(5)

        producer.scheduleWithFixedDelay({
            val proxyServer = "127.0.0." + Random.nextInt(200)
            val userAgent = userAgents.getRandomUserAgent()
            val fingerprint = Fingerprint(BrowserType.DEFAULT, proxyServer, userAgent = userAgent)
            val pc = privacyManager.tryGetNextReadyPrivacyContext(fingerprint)
            volatileContexts.add(pc)

            logger.info("Produced privacy context {} | {}", pc.display, pc.id)

            assertTrue { pc.isActive }
        }, 100, 500, TimeUnit.MILLISECONDS)

        closer.scheduleWithFixedDelay({
            volatileContexts.forEach { pc ->
                // proxy server can be changed, which will be improved in the further
                pc.profile.fingerprint.proxyURI = URI("127.0.0." + Random.nextInt(200))

                privacyManager.close(pc)
                volatileContexts.remove(pc)

                logger.info("Closed privacy context {} | {}", pc.display, pc.id)

                assertTrue { !pc.isActive }
                assertFalse { privacyManager.temporaryContexts.containsKey(pc.profile) }
                assertFalse { privacyManager.temporaryContexts.containsValue(pc) }
            }
        }, 2, 1, TimeUnit.SECONDS)

        producer.shutdown()
        closer.shutdown()

        producer.awaitTermination(10, TimeUnit.SECONDS)
        closer.awaitTermination(10, TimeUnit.SECONDS)

        producer.shutdownNow()
        closer.shutdownNow()

        producer.awaitTermination(5, TimeUnit.SECONDS)
        closer.awaitTermination(5, TimeUnit.SECONDS)
    }

    @Test
    @DisplayName("When a privacy context closed then it's removed from the active queue")
    fun whenAPrivacyContextClosedThenItSRemovedFromTheActiveQueue() {
        val manager = MultiPrivacyContextManager(driverPoolManager, conf)

        val agent = BrowserProfile(contextPath, BrowserType.DEFAULT)
        val privacyContext = manager.getOrCreate(agent)

        assertTrue { manager.temporaryContexts.containsKey(agent) }
        manager.close(privacyContext)
        assertFalse { manager.temporaryContexts.containsKey(agent) }
    }

    @Test
    @Tag("Slow")
    @DisplayName("When tasks run then contexts rotates")
    fun whenTasksRunThenContextsRotates() {
        val manager = MultiPrivacyContextManager(driverPoolManager, conf)
        val url = "about:blank"
        val page = WebPageExt.newTestWebPage(url)

        runBlocking {
            repeat(10) {
                val task = FetchTask.create(page)
                task.fingerprint.userAgent = RandomStringUtils.secure().nextAlphanumeric(10)
                manager.run(task) { _, driver -> mockFetch(task, driver) }
                assertTrue { manager.temporaryContexts.size <= manager.allowedPrivacyContextCount }
            }
        }
    }

    @Ignore("Failed, will correct the test later")
    @Test
    @DisplayName("When task run then maintainer started")
    fun whenTaskRunThenMaintainerStarted() {
        val manager = MultiPrivacyContextManager(driverPoolManager, conf)
        val url = "about:blank"
        val page = WebPageExt.newTestWebPage(url)

        runBlocking {
            val task = FetchTask.create(page)
            manager.run(task) { _, driver -> mockFetch(task, driver) }
            var n = 3600
            while (n-- > 0 && manager.maintainCount.get() <= 0) {
                delay(1000.milliseconds)
            }

            assertTrue { n > 0 }
            assertTrue { manager.maintainCount.get() > 0 }
        }
    }

    private suspend fun mockFetch(task: FetchTask, driver: WebDriver): FetchResult {
        return FetchResult.canceled(task)
    }
}
