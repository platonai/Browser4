package ai.platon.pulsar.agentic.memory

import ai.platon.pulsar.common.Strings
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper

/**
 * Write-path redaction for the agent memory system.
 *
 * Every text field that reaches [MemoryEvent] or the [TaskScratchpad] passes
 * through here: sensitive parameter names (password/token/secret/...) are
 * masked, whitespace is compacted, and lengths are capped. This is the
 * engine-side counterpart of the `CliProcessManager` env whitelist (defense
 * in depth): secrets never enter the memory log in the first place.
 */
object Sanitizer {

    private val mapper = pulsarObjectMapper()

    private val SENSITIVE_KEY = Regex(
        "(?i)(password|passwd|pwd|token|secret|authorization|cookie|credential|api[_-]?key|session[_-]?id)"
    )

    /**
     * 匹配 URL 到第一个终止字符为止。
     * 终止条件: 空白、引号、尖括号、CJK 统一汉字(基本区 + 扩展 A)、
     * CJK 兼容汉字、日语假名、韩语音节、CJK 符号与标点、全角 ASCII 标点。
     * 这些字符不会合法出现在 URL 中, 但经常跟在 URL 后面作为自然语言的一部分。
     */
    private val URL_RE = Regex(
        """https?://[^\s"'<>\u3000-\u303f\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff\u3040-\u30ff\uac00-\ud7af\uff00-\uffef]+"""
    )

    /** Mask the value of a sensitive key; otherwise return it unchanged. */
    fun sanitizeKeyValue(key: String, value: String): String =
        if (SENSITIVE_KEY.containsMatchIn(key)) "****" else value

    /**
     * Compact + truncate free text to [maxLen] chars (single line).
     */
    fun brief(text: String?, maxLen: Int = 200): String {
        if (text.isNullOrBlank()) return ""
        return Strings.compactInline(text, maxLen)
    }

    /**
     * Redact a tool-call arguments JSON: recursively mask values whose keys
     * match sensitive names, then compact + truncate to [maxLen] chars.
     * Falls back to a regex mask on the raw text when the JSON cannot be parsed.
     */
    fun sanitizeArgsJson(argsJson: String, maxLen: Int = 300): String {
        if (argsJson.isBlank()) return ""
        val sanitized = try {
            val node = mapper.readTree(argsJson)
            maskNode(node)
            mapper.writeValueAsString(node)
        } catch (e: Exception) {
            SENSITIVE_KEY.replace(argsJson) { "****" }
        }
        return Strings.compactInline(sanitized, maxLen)
    }

    /** First http(s):// URL in the text, or null. */
    fun extractUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = URL_RE.find(text)?.value ?: return null
        // 剥离尾部的常见句末/括号标点 (ASCII 范围, CJK 字符已由正则排除)
        return match.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '"', '\'')
    }

    private fun maskNode(node: com.fasterxml.jackson.databind.JsonNode) {
        when {
            node.isObject -> node.fields().forEach { (key, value) ->
                if (value.isValueNode) {
                    if (SENSITIVE_KEY.containsMatchIn(key)) (node as com.fasterxml.jackson.databind.node.ObjectNode).put(key, "****")
                } else {
                    maskNode(value)
                }
            }
            node.isArray -> node.forEach { maskNode(it) }
        }
    }
}
