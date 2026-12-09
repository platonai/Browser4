package ai.platon.pulsar.rest.api.controller

import ai.platon.browser4.common.DataDirResolver
import ai.platon.pulsar.browser.privacy.PrivacyManager
import ai.platon.pulsar.common.config.CapabilityTypes
import ai.platon.pulsar.protocol.browser.driver.WebDriverPoolManager
import ai.platon.pulsar.skeleton.session.PulsarSession
import org.springframework.boot.info.GitProperties
import org.springframework.core.env.Environment
import org.springframework.web.bind.annotation.CrossOrigin
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.Properties

/**
 * System-level endpoints — health checks, diagnostics, and greetings.
 */
@RestController
@CrossOrigin
@RequestMapping("api/system")
class SystemController(
    val session: PulsarSession,
    val driverPoolManager: WebDriverPoolManager,
    val privacyManager: PrivacyManager,
    val environment: Environment,
    val gitProperties: GitProperties? = null
) {
    @GetMapping("health")
    fun health(): Map<String, String> {
        return if (session.context.isActive) {
            mapOf("status" to "healthy")
        } else {
            mapOf("status" to "unhealthy")
        }
    }

    @GetMapping("hello")
    fun hello(): String {
        return "hello"
    }

    @GetMapping("report")
    fun report(): String {
        val sb = StringBuilder()
        sb.appendLine("Pulsar System Report")
        sb.appendLine(driverPoolManager.buildStatusString(true))
        sb.appendLine().appendLine()
        sb.appendLine(privacyManager.buildStatusString())
        return sb.toString()
    }

    @GetMapping("build")
    fun build(): Map<String, Any?> {
        val version = readVersion()
        return mapOf(
            "version" to version,
            "gitCommitId" to gitProperties?.commitId,
            "gitCommitIdAbbrev" to gitProperties?.shortCommitId,
            "gitBranch" to gitProperties?.branch,
            "gitCommitTime" to gitProperties?.commitTime?.toString(),
            "buildTime" to Instant.now().toString()
        )
    }

    /**
     * Read-only configuration of the running process.
     *
     * Complements `GET /api/config` (the runtime-overridable keys): these values
     * describe the deployment itself and cannot be changed from the config page,
     * but they are what an operator needs to understand a running backend —
     * listening port, server-wide browser defaults, data directory, JVM and OS.
     */
    @GetMapping("config")
    fun config(): Map<String, Any?> {
        val configuration = session.configuration
        return mapOf(
            "items" to listOf(
                readOnlyItem("server.port", resolveServerPort()),
                readOnlyItem("browser.display.mode", configValue(CapabilityTypes.BROWSER_DISPLAY_MODE)),
                readOnlyItem("browser.profile.mode", configValue(CapabilityTypes.BROWSER_PROFILE_MODE)),
                readOnlyItem("data.dir", DataDirResolver.resolveRoot().toAbsolutePath().toString()),
                readOnlyItem("java.version", System.getProperty("java.version")),
                readOnlyItem("os", osDescription()),
            )
        )
    }

    /** The port the server actually listens on; `server.port` is the configured value. */
    private fun resolveServerPort(): String? =
        environment.getProperty("local.server.port") ?: environment.getProperty("server.port")

    /** Spring's environment wins (application.properties, system properties, env vars), then the Pulsar config. */
    private fun configValue(key: String): String? =
        environment.getProperty(key) ?: session.configuration[key]

    private fun osDescription(): String = listOfNotNull(
        System.getProperty("os.name"),
        System.getProperty("os.version"),
        System.getProperty("os.arch"),
    ).joinToString(" ")

    private fun readOnlyItem(key: String, value: String?): Map<String, String> =
        mapOf("key" to key, "value" to (value?.trim().orEmpty()))

    private fun readVersion(): String? {
        return try {
            val properties = Properties()
            val resource = Thread.currentThread().contextClassLoader
                .getResourceAsStream("META-INF/maven/ai.platon.pulsar/browser4-rest/pom.properties")
            resource?.use { properties.load(it) }
            properties.getProperty("version")
        } catch (e: Exception) {
            null
        }
    }
}
