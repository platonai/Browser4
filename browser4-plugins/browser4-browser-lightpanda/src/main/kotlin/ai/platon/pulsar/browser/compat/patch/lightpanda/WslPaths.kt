package ai.platon.pulsar.browser.compat.patch.lightpanda

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode

/**
 * File-path translation for a lightpanda process running inside WSL.
 *
 * On Windows the `lightpanda` binary is a WSL shim, so the engine only sees WSL's Linux file
 * system. `DOM.setFileInputFiles` is the one CDP command that carries host file paths: a
 * Windows path such as `C:\Users\me\AppData\Local\Temp\upload.txt`, `D:/tmp/upload.txt` or
 * the extended-length form `\\?\D:\tmp\upload.txt` is unreadable there and the upload fails
 * with `FileNotFound`. The same file inside WSL lives under `/mnt/<drive>/...` (WSL's default
 * automount root), so the compat layer rewrites just those paths before sending.
 *
 * Translation is keyed on the path syntax, not on the host OS: a Windows drive path is never
 * a valid POSIX path for the engine, so rewriting it is safe on every host. Only
 * `DOM.setFileInputFiles` frames are parsed; every other command passes through untouched, as
 * do POSIX, relative, drive-relative and UNC paths and non-string array entries.
 */
internal object WslPaths {
    private const val FILE_INPUT_COMMAND = "DOM.setFileInputFiles"
    private const val EXTENDED_LENGTH_PREFIX = "\\\\?\\"
    private const val FORWARD_EXTENDED_LENGTH_PREFIX = "//?/"
    private val WINDOWS_ABSOLUTE = Regex("""^([A-Za-z]):[\\/](.*)$""")

    /**
     * Maps a Windows absolute path to its WSL path:
     * `D:\a\b.txt`, `D:/a/b.txt` and `\\?\D:\a\b.txt` → `/mnt/d/a/b.txt`.
     * Returns null for anything else (POSIX, relative, drive-relative, UNC).
     */
    fun toWslPath(path: String): String? {
        val candidate = when {
            path.startsWith(EXTENDED_LENGTH_PREFIX) -> path.removePrefix(EXTENDED_LENGTH_PREFIX)
            path.startsWith(FORWARD_EXTENDED_LENGTH_PREFIX) -> path.removePrefix(FORWARD_EXTENDED_LENGTH_PREFIX)
            else -> path
        }
        val match = WINDOWS_ABSOLUTE.matchEntire(candidate) ?: return null
        val drive = match.groupValues[1].lowercase()
        val rest = match.groupValues[2].replace('\\', '/').trimStart('/')
        return if (rest.isEmpty()) "/mnt/$drive/" else "/mnt/$drive/$rest"
    }

    /**
     * Rewrites the `files` of a `DOM.setFileInputFiles` request to their WSL paths.
     * Returns [raw] unchanged when it is another command, already POSIX, or not JSON-RPC.
     */
    fun rewriteFileInputPaths(raw: String): String {
        if (!raw.contains(FILE_INPUT_COMMAND)) return raw
        val node = runCatching { CDP_JSON.readTree(raw) }.getOrNull() as? ObjectNode ?: return raw
        if (node.path("method").asText("") != FILE_INPUT_COMMAND) return raw
        val params = node.path("params") as? ObjectNode ?: return raw
        val files = params.path("files")
        if (!files.isArray) return raw

        val rewritten = CDP_JSON.createArrayNode()
        var changed = false
        files.forEach { file ->
            val wslPath = if (file.isTextual) toWslPath(file.asText()) else null
            if (wslPath != null) {
                changed = true
                rewritten.add(wslPath)
            } else {
                rewritten.add(file)
            }
        }
        if (!changed) return raw
        params.set<JsonNode>("files", rewritten)
        return CDP_JSON.writeValueAsString(node)
    }
}
