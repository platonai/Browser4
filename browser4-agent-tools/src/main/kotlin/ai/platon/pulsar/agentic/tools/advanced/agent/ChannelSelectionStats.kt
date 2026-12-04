package ai.platon.pulsar.agentic.tools.advanced.agent

import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Locale

/**
 * One aggregated channel bucket: the selection action plus its target (when the action has one).
 *
 * Counts are selections, not attempts that never resolved: only a successful
 * `b4.selectChannel` writes the event. Login counts come from the optional `login` evidence the
 * task-level `requireLogin` / per-call `requireLogin` adds.
 */
data class ChannelSelectionStat(
    val action: String,
    val target: String?,
    val selections: Int,
    val loginVerified: Int,
    val loginAbsent: Int,
    val loginUnknown: Int,
    val noLoginCheck: Int,
    val avgDurationMs: Long,
    val avgDiscoverMs: Long,
    val lastSelectedAt: String?,
)

/** Aggregate of all persisted `browser.channel.selected` task events. */
data class ChannelSelectionStatsReport(
    val eventDir: String,
    val shardsScanned: Int,
    val selections: Int,
    val byAction: Map<String, Int>,
    val byLoginVerdict: Map<String, Int>,
    val channels: List<ChannelSelectionStat>,
    val generatedAtEpochMillis: Long,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "event_dir" to eventDir,
        "shards_scanned" to shardsScanned,
        "selections" to selections,
        "by_action" to byAction,
        "by_login_verdict" to byLoginVerdict,
        "channels" to channels.map { channel ->
            linkedMapOf(
                "action" to channel.action,
                "target" to channel.target,
                "selections" to channel.selections,
                "login_verified" to channel.loginVerified,
                "login_absent" to channel.loginAbsent,
                "login_unknown" to channel.loginUnknown,
                "no_login_check" to channel.noLoginCheck,
                "avg_duration_ms" to channel.avgDurationMs,
                "avg_discover_ms" to channel.avgDiscoverMs,
                "last_selected_at" to channel.lastSelectedAt,
            )
        },
        "generated_at_epoch_ms" to generatedAtEpochMillis,
    )
}

/**
 * Reads the per-task event shards (`<data>/agent/events/<taskId>.jsonl`) and aggregates the
 * `browser.channel.selected` rows.
 *
 * Read-only and tolerant: a missing directory is an empty report, a half-written line is
 * skipped, and an event that does not carry the expected detail is counted under `unknown`
 * rather than failing the whole report. No cookie, page text or reason text is read; the
 * persisted event already has its reason redacted, and this report never includes it.
 */
object ChannelSelectionStatsReader {

    private val mapper = pulsarObjectMapper()

    fun read(eventDir: Path): ChannelSelectionStatsReport {
        val buckets = linkedMapOf<String, MutableBucket>()
        val byAction = linkedMapOf<String, Int>()
        val byVerdict = linkedMapOf(
            "verified" to 0,
            "absent" to 0,
            "unknown" to 0,
            "not_checked" to 0,
        )
        var shards = 0
        var selections = 0

        if (Files.isDirectory(eventDir)) {
            Files.newDirectoryStream(eventDir, "*.jsonl").use { stream ->
                for (file in stream) {
                    shards++
                    Files.newBufferedReader(file).useLines { lines ->
                        lines.forEach { line ->
                            if (!line.contains(EVENT_TYPE)) return@forEach
                            val node = runCatching { mapper.readTree(line) }.getOrNull()
                                ?: return@forEach
                            if (node.path("type").asText() != EVENT_TYPE) return@forEach
                            val detail = node.path("detail")
                            if (detail.isMissingNode || !detail.isObject) return@forEach

                            val action = detail.path("action").asText("unknown").ifBlank { "unknown" }
                            val target = detail.path("target").takeIf { it.isTextual }
                                ?.asText()?.trim()?.takeIf { it.isNotEmpty() }
                            val bucket = buckets.getOrPut("$action|${target.orEmpty()}") {
                                MutableBucket(action, target)
                            }
                            bucket.selections++
                            bucket.durationSum += detail.path("durationMs").asLong(0)
                            bucket.discoverSum += detail.path("discoverMs").asLong(0)
                            bucket.lastAt = detail.path("at").takeIf { it.isTextual }?.asText()
                                ?: node.path("epochMillis").takeIf { it.isNumber }
                                    ?.let { Instant.ofEpochMilli(it.asLong()).toString() }

                            when (detail.path("login").path("verdict").asText("")
                                .lowercase(Locale.ROOT)) {
                                "verified" -> { bucket.verified++; byVerdict["verified"] = byVerdict["verified"]!! + 1 }
                                "absent" -> { bucket.absent++; byVerdict["absent"] = byVerdict["absent"]!! + 1 }
                                "unknown" -> { bucket.unknown++; byVerdict["unknown"] = byVerdict["unknown"]!! + 1 }
                                else -> { bucket.noLoginCheck++; byVerdict["not_checked"] = byVerdict["not_checked"]!! + 1 }
                            }
                            byAction[action] = (byAction[action] ?: 0) + 1
                            selections++
                        }
                    }
                }
            }
        }

        val channels = buckets.values
            .map { bucket ->
                ChannelSelectionStat(
                    action = bucket.action,
                    target = bucket.target,
                    selections = bucket.selections,
                    loginVerified = bucket.verified,
                    loginAbsent = bucket.absent,
                    loginUnknown = bucket.unknown,
                    noLoginCheck = bucket.noLoginCheck,
                    avgDurationMs = if (bucket.selections == 0) 0 else bucket.durationSum / bucket.selections,
                    avgDiscoverMs = if (bucket.selections == 0) 0 else bucket.discoverSum / bucket.selections,
                    lastSelectedAt = bucket.lastAt,
                )
            }
            .sortedWith(compareByDescending<ChannelSelectionStat> { it.selections }
                .thenBy { it.action }
                .thenBy { it.target.orEmpty() })

        return ChannelSelectionStatsReport(
            eventDir = eventDir.toAbsolutePath().normalize().toString(),
            shardsScanned = shards,
            selections = selections,
            byAction = byAction.toList().sortedByDescending { it.second }.toMap(linkedMapOf()),
            byLoginVerdict = byVerdict,
            channels = channels,
            generatedAtEpochMillis = System.currentTimeMillis(),
        )
    }

    private class MutableBucket(val action: String, val target: String?) {
        var selections = 0
        var verified = 0
        var absent = 0
        var unknown = 0
        var noLoginCheck = 0
        var durationSum = 0L
        var discoverSum = 0L
        var lastAt: String? = null
    }

    private const val EVENT_TYPE = "browser.channel.selected"
}
