package ai.platon.pulsar.rest.api.controller

import ai.platon.browser4.common.DataDirResolver
import ai.platon.pulsar.agentic.context.AgenticContext
import ai.platon.pulsar.common.config.AppConstants
import ai.platon.pulsar.skeleton.common.metrics.MetricsSystem
import com.codahale.metrics.*
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import kotlin.text.Charsets
import java.io.File
import java.io.RandomAccessFile

@RestController
@CrossOrigin
@RequestMapping("api/doctor")
class DoctorController(
    private val agenticContext: AgenticContext,
) {
    @Value("\${logging.dir:logs}")
    lateinit var loggingDir: String

    @GetMapping("log-files")
    fun logFiles(): ResponseEntity<Map<String, Any?>> {
        val logDir = File(loggingDir)
        if (!logDir.exists() || !logDir.isDirectory) {
            return ResponseEntity.ok(
                mapOf(
                    "files" to emptyList<Map<String, Any?>>(),
                    "directory" to logDir.absolutePath,
                    "exists" to false
                )
            )
        }

        val logFiles = logDir.listFiles { f ->
            f.isFile && f.name.endsWith(".log")
        }?.sortedBy { it.name } ?: emptyList<File>()

        val fileInfos = logFiles.map { f ->
            mapOf(
                "name" to f.name,
                "nameWithoutExt" to f.nameWithoutExtension,
                "size" to f.length(),
                "sizeHuman" to formatFileSize(f.length()),
                "lastModified" to f.lastModified(),
                "path" to f.absolutePath
            )
        }

        return ResponseEntity.ok(
            mapOf(
                "files" to fileInfos,
                "directory" to logDir.absolutePath,
                "count" to fileInfos.size
            )
        )
    }

    @GetMapping("logs")
    fun logs(
        @RequestParam(defaultValue = "pulsar") file: String,
        @RequestParam(defaultValue = "50") lines: Int,
        @RequestParam(defaultValue = "") filter: String
    ): ResponseEntity<Map<String, Any?>> {
        val sanitizedFile = file.replace(Regex("[/\\\\]"), "")
        val cappedLines = lines.coerceIn(1, 5000)
        val logFile = File(loggingDir, "$sanitizedFile.log")

        if (!logFile.exists() || !logFile.isFile) {
            return ResponseEntity.ok(
                mapOf(
                    "file" to logFile.name,
                    "path" to logFile.absolutePath,
                    "lines" to emptyList<String>(),
                    "totalLines" to 0,
                    "returnedLines" to 0
                )
            )
        }

        val result = try {
            tailLines(logFile, cappedLines)
        } catch (e: Exception) {
            logger.warn("Failed to tail log file {}: {}", logFile.absolutePath, e.message)
            return ResponseEntity.ok(
                mapOf(
                    "file" to logFile.name,
                    "path" to logFile.absolutePath,
                    "error" to (e.message ?: "Unknown error"),
                    "lines" to emptyList<String>(),
                    "totalLines" to 0,
                    "returnedLines" to 0
                )
            )
        }

        val (allLines, totalLines) = result
        val filteredLines = if (filter.isBlank()) {
            allLines
        } else {
            val regex = try {
                Regex(filter, setOf(RegexOption.IGNORE_CASE))
            } catch (e: Exception) {
                Regex(Regex.escape(filter), setOf(RegexOption.IGNORE_CASE))
            }
            allLines.filter { regex.containsMatchIn(it) }
        }

        return ResponseEntity.ok(
            mapOf(
                "file" to logFile.name,
                "path" to logFile.absolutePath,
                "lines" to filteredLines,
                "totalLines" to totalLines,
                "returnedLines" to filteredLines.size,
                "matchedLines" to if (filter.isNotBlank()) filteredLines.size else null
            )
        )
    }

    /**
     * Report whether an LLM is configured, and which provider the requests will
     * actually go to, including configured key sources and selection policy details.
     * See [LlmStatusReporter].
     */
    @GetMapping("llm-status")
    fun llmStatus(): ResponseEntity<Map<String, Any?>> {
        return ResponseEntity.ok(LlmStatusReporter.report(agenticContext.configuration))
    }

    /**
     * Set or clear the explicit `llm.provider` selection in the enabled LLM
     * configuration file without touching any other property.
     */
    @PostMapping("llm-config/provider")
    fun setLlmProvider(@RequestParam provider: String): ResponseEntity<Map<String, Any?>> {
        return try {
            val update = LlmConfigTemplate.setProvider(provider)
            ResponseEntity.ok(
                mapOf(
                    "provider" to update.provider,
                    "enabledPath" to update.enabledPath.toAbsolutePath().toString(),
                    "enabledPathDisplay" to LlmConfigTemplate.displayPath(update.enabledPath),
                    "restartRequired" to true,
                    "message" to if (update.provider == "auto") {
                        "Removed llm.provider; the backend will auto-detect the provider after restart."
                    } else {
                        "Set llm.provider=${update.provider}; restart the backend to apply it."
                    },
                )
            )
        } catch (e: IllegalArgumentException) {
            ResponseEntity.badRequest().body(mapOf("error" to (e.message ?: "invalid provider")))
        } catch (e: Exception) {
            ResponseEntity.internalServerError().body(mapOf("error" to (e.message ?: "unknown error")))
        }
    }

    /**
     * Write the bundled LLM configuration template and enable it.
     *
     * `browser4-cli doctor --fix` calls this so that a user who needs to keep an API
     * key in a file is handed the exact writable path instead of a directory name.
     * Both paths are idempotent: an existing file is never overwritten, so a user's
     * edited configuration always wins.  See [LlmConfigTemplate].
     */
    @PostMapping("llm-config/enable")
    fun enableLlmConfigTemplate(): ResponseEntity<Map<String, Any?>> {
        val enabledPathDisplay = LlmConfigTemplate.displayPath(LlmConfigTemplate.enabledPath())

        val installation = try {
            LlmConfigTemplate.install()
        } catch (e: Exception) {
            logger.warn("Failed to install the LLM config template: {}", e.message)
            return ResponseEntity.internalServerError().body(
                mapOf(
                    "installed" to false,
                    "error" to (e.message ?: "unknown error"),
                    "enabledPathDisplay" to enabledPathDisplay,
                )
            )
        }

        if (installation == null) {
            return ResponseEntity.ok(
                mapOf(
                    "installed" to false,
                    "error" to "The bundled LLM config template is missing from the classpath",
                    "enabledPathDisplay" to enabledPathDisplay,
                )
            )
        }

        val message = if (installation.enabledWritten) {
            "A commented template was created — add your API key to it, then restart the " +
                "backend ('browser4-cli stop')."
        } else {
            "The file already exists and was left untouched."
        }

        return ResponseEntity.ok(
            mapOf(
                "installed" to true,
                "fileName" to installation.fileName,
                "availablePath" to installation.availablePath.toAbsolutePath().toString(),
                "availablePathDisplay" to LlmConfigTemplate.displayPath(installation.availablePath),
                "enabledPath" to installation.enabledPath.toAbsolutePath().toString(),
                "enabledPathDisplay" to enabledPathDisplay,
                "templateWritten" to installation.templateWritten,
                "enabledWritten" to installation.enabledWritten,
                "restartRequired" to installation.restartRequired,
                "message" to message,
            )
        )
    }

    @GetMapping("metrics")
    fun metrics(
        @RequestParam(defaultValue = "") filter: String
    ): Map<String, Any> {
        val registry = MetricsSystem.reg
        // The CDP transport keeps its own registry, so base-internal counters such as
        // `c.i.BasicDevTools.global.dropped_events` never appear in [MetricsSystem.reg]. Merge
        // that registry in so an operator can read the dropped-event count here and on
        // /api/system/status without depending on a new base release (issue #664 / I2-C).
        val metricMap = registry.metrics + transportMetrics()

        val gauges = mutableMapOf<String, Any?>()
        val counters = mutableMapOf<String, Long>()
        val meters = mutableMapOf<String, Map<String, Any>>()
        val histograms = mutableMapOf<String, Map<String, Any>>()
        val timers = mutableMapOf<String, Map<String, Any>>()

        val filterRegex = if (filter.isBlank()) null else {
            try {
                Regex(filter, setOf(RegexOption.IGNORE_CASE))
            } catch (e: Exception) {
                Regex(Regex.escape(filter), setOf(RegexOption.IGNORE_CASE))
            }
        }

        for ((name, metric) in metricMap) {
            if (filterRegex != null && !filterRegex.containsMatchIn(name)) {
                continue
            }
            when (metric) {
                is Gauge<*> -> {
                    val value = metric.value
                    gauges[name] = value?.toString() ?: "null"
                }
                is Counter -> {
                    counters[name] = metric.count
                }
                is Meter -> {
                    meters[name] = mapOf(
                        "count" to metric.count,
                        "meanRate" to metric.meanRate,
                        "m1Rate" to metric.oneMinuteRate,
                        "m5Rate" to metric.fiveMinuteRate,
                        "m15Rate" to metric.fifteenMinuteRate,
                        "rateUnit" to "events/second"
                    )
                }
                is Histogram -> {
                    val snapshot = metric.snapshot
                    histograms[name] = mapOf(
                        "count" to metric.count,
                        "min" to snapshot.min,
                        "max" to snapshot.max,
                        "mean" to snapshot.mean,
                        "stddev" to snapshot.stdDev,
                        "median" to snapshot.median,
                        "p75" to snapshot.get75thPercentile(),
                        "p95" to snapshot.get95thPercentile(),
                        "p99" to snapshot.get99thPercentile(),
                        "p999" to snapshot.get999thPercentile()
                    )
                }
                is Timer -> {
                    val snapshot = metric.snapshot
                    timers[name] = mapOf(
                        "count" to metric.count,
                        "meanRate" to metric.meanRate,
                        "m1Rate" to metric.oneMinuteRate,
                        "m5Rate" to metric.fiveMinuteRate,
                        "m15Rate" to metric.fifteenMinuteRate,
                        "min" to snapshot.min,
                        "max" to snapshot.max,
                        "mean" to snapshot.mean,
                        "stddev" to snapshot.stdDev,
                        "median" to snapshot.median,
                        "p75" to snapshot.get75thPercentile(),
                        "p95" to snapshot.get95thPercentile(),
                        "p99" to snapshot.get99thPercentile(),
                        "durationUnit" to "nanoseconds"
                    )
                }
            }
        }

        return mapOf(
            "gauges" to gauges,
            "counters" to counters,
            "meters" to meters,
            "histograms" to histograms,
            "timers" to timers
        )
    }

    /**
     * Report every data-directory path that Browser4 will actually read and write to,
     * together with each one's on-disk footprint (top-level, not recursive — the
     * recursive size is expensive and doctors should be cheap).
     *
     * Tells the user at a glance whether `browser4.data.root` / `app.data.dir` /
     * `browser4.data.dir` / any of the per-system overrides have been applied,
     * and which sub-system is consuming the most disk.
     */
    /** Metrics registered outside [MetricsSystem.reg] — the CDP transport's own registry. */
    private fun transportMetrics(): Map<String, Metric> {
        return runCatching {
            SharedMetricRegistries.getOrCreate(AppConstants.DEFAULT_METRICS_NAME).metrics
        }.getOrDefault(emptyMap())
    }

    @GetMapping("data-paths")
    fun dataPaths(): ResponseEntity<Map<String, Any?>> {
        val root = DataDirResolver.resolveRoot()
        val rows = listOf(
            "root" to root,
            "crawl" to DataDirResolver.crawlDir(),
            "agent" to DataDirResolver.agentDir(),
            "swarm" to DataDirResolver.swarmDir(),
            "knowledge" to DataDirResolver.knowledgeDir(),
            "logs" to DataDirResolver.logsDir(),
            "memory" to DataDirResolver.memoryDir(),
            "browser" to DataDirResolver.browserDir(),
            "config" to DataDirResolver.configDir(),
            "coworker" to DataDirResolver.coworkerDir(),
        )

        val entries = rows.map { (name, path) ->
            val file = path.toFile()
            mapOf(
                "name" to name,
                "path" to path.toAbsolutePath().toString(),
                "exists" to file.exists(),
                "isDirectory" to (file.exists() && file.isDirectory),
                "directSize" to if (file.exists()) file.length() else 0L,
                "directSizeHuman" to formatFileSize(if (file.exists()) file.length() else 0L),
            )
        }

        // Which JVM property actually won the chain?  Report each of the three
        // candidates so the user sees whether they're relying on an override
        // or the default.
        val effective = when {
            System.getProperty(DataDirResolver.PROPERTY_ROOT).isNotBlank() -> DataDirResolver.PROPERTY_ROOT
            System.getProperty(DataDirResolver.PROPERTY_APP_DATA_DIR).isNotBlank() -> DataDirResolver.PROPERTY_APP_DATA_DIR
            System.getProperty(DataDirResolver.PROPERTY_LEGACY_PARENT).isNotBlank() -> DataDirResolver.PROPERTY_LEGACY_PARENT
            else -> "~/.browser4 (default)"
        }

        return ResponseEntity.ok(
            mapOf(
                "root" to root.toAbsolutePath().toString(),
                "effectiveProperty" to effective,
                "entries" to entries,
            )
        )
    }

    /**
     * Efficiently read the last [numLines] lines from a file using RandomAccessFile.
     * Returns a pair of (lines, totalLineCount).
     *
     * Reads the raw bytes and decodes them as UTF-8, because
     * [RandomAccessFile.readLine] uses the platform default charset which
     * corrupts non-ASCII characters on Windows (e.g. GBK instead of UTF-8).
     */
    private fun tailLines(file: File, numLines: Int): Pair<List<String>, Int> {
        val buffer = ArrayDeque<String>(numLines)
        var totalLines = 0

        RandomAccessFile(file, "r").use { raf ->
            val fileLength = raf.length()
            if (fileLength == 0L) {
                return Pair(emptyList(), 0)
            }

            // Estimate start position: assume ~200 bytes per line, read backward
            val estimatedBytes = numLines.toLong() * 200
            val startPos = (fileLength - estimatedBytes).coerceAtLeast(0)
            raf.seek(startPos)

            // Skip partial first line if not at the beginning
            if (startPos > 0) {
                skipPartialLine(raf)
            }

            var rawLine: ByteArray? = readUtf8Line(raf)
            while (rawLine != null) {
                totalLines++
                val line = String(rawLine, Charsets.UTF_8)
                buffer.addLast(line)
                if (buffer.size > numLines) {
                    buffer.removeFirst()
                }
                rawLine = readUtf8Line(raf)
            }
        }

        return Pair(buffer.toList(), totalLines)
    }

    /**
     * Skip to the end of the current (possibly partial) line.
     */
    private fun skipPartialLine(raf: RandomAccessFile) {
        var b = raf.read()
        while (b != -1 && b.toByte() != '\n'.code.toByte()) {
            b = raf.read()
        }
    }

    /**
     * Read a single line as raw UTF-8 bytes, handling CR, LF, and CR+LF.
     * Returns null at EOF.
     */
    private fun readUtf8Line(raf: RandomAccessFile): ByteArray? {
        val lineBytes = java.io.ByteArrayOutputStream()
        var b = raf.read()
        if (b == -1) return null

        while (b != -1) {
            val byte = b.toByte()
            if (byte == '\n'.code.toByte()) {
                // LF — end of line (handles LF and CR+LF)
                break
            }
            if (byte == '\r'.code.toByte()) {
                // CR — peek ahead for LF
                val next = raf.read()
                if (next != -1 && next.toByte() != '\n'.code.toByte()) {
                    // Not CR+LF — seek back one byte
                    raf.seek(raf.filePointer - 1)
                }
                break
            }
            lineBytes.write(b)
            b = raf.read()
        }
        return lineBytes.toByteArray()
    }

    companion object {
        private val logger = LoggerFactory.getLogger(DoctorController::class.java)

        private fun formatFileSize(bytes: Long): String {
            val units = arrayOf("B", "KB", "MB", "GB")
            var size = bytes.toDouble()
            var unitIndex = 0
            while (size >= 1024 && unitIndex < units.size - 1) {
                size /= 1024
                unitIndex++
            }
            return "%.1f %s".format(size, units[unitIndex])
        }
    }
}
