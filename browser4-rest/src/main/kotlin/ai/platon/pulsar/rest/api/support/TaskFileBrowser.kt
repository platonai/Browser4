package ai.platon.pulsar.rest.api.support

import ai.platon.pulsar.coding.ReadablePaths
import ai.platon.pulsar.rest.api.entities.CommandFileContent
import ai.platon.pulsar.rest.api.entities.CommandFileEntry
import ai.platon.pulsar.rest.api.entities.CommandFileListing
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Read-only browsing of one finished task's workspace, for the console's result panel.
 *
 * The result names two places — the files the task wrote and the workspace it wrote them into —
 * and both are paths on the **backend's** disk, which a page cannot open by itself. This is the
 * resolution behind `GET /api/commands/{id}/files` / `.../file`: the console asks by path, the
 * backend answers with a directory listing or a file's head.
 *
 * ## The boundary is the task, not the machine
 *
 * The caller does not name a root: the task does ([ai.platon.pulsar.agentic.tools.advanced.agent.AgentTaskStatus.workspace],
 * with the checkout and the isolated worktree as extra roots for a coding task). A requested
 * path is resolved against those roots and then has to stay inside one of them — lexically and
 * after resolving symlinks — so a task id can never be used as a file browser for the whole
 * disk. Credential stores ([ReadablePaths.isAlwaysRefused]) stay refused even inside a root,
 * the same rule the folder picker follows.
 *
 * ## Paths the agent reports are often relative
 *
 * `filesChanged` entries are written by the model as `data/prices.csv`, not as an absolute path
 * (a coding task lists checkout-relative paths). A relative request is therefore resolved
 * against every root, first hit wins, and falls back to the first root so the error names the
 * path the caller can actually fix.
 *
 * ## What a preview will not do
 *
 * It returns at most [MAX_CONTENT_BYTES], says so with `truncated`, and refuses to pretend a
 * binary file is text (`binary`), because rendering a PNG as mojibake is worse than saying
 * "not text".
 */
object TaskFileBrowser {

    /** Upper bound of one preview, so a 2 GB log cannot be pulled into a browser tab. */
    const val MAX_CONTENT_BYTES = 524_288

    /** Lower bound of a preview: a caller asking for less could not see a single line. */
    private const val MIN_CONTENT_BYTES = 1_024

    /** How many directory rows one listing returns; the panel is for finding a file, not auditing. */
    private const val MAX_ENTRIES = 500

    /** How many leading bytes are inspected for a NUL before the content is called binary. */
    private const val SNIFF_BYTES = 8 * 1024

    /**
     * List one directory of task [taskId]'s workspace.
     *
     * @param roots the task's workspace roots, most specific first
     * @param requested an absolute path, a workspace-relative one, or blank/absent for the
     *   workspace itself
     * @return the listing; [CommandFileListing.error] is set when the request was refused
     */
    fun listing(taskId: String, roots: List<Path>, requested: String?): CommandFileListing {
        val usable = usableRoots(roots)
        if (usable.isEmpty()) return CommandFileListing(taskId, error = missingWorkspace(roots))

        val target = locate(usable, requested)
            ?: return CommandFileListing(taskId, error = notReadable(requested))
        if (!Files.isDirectory(target)) {
            return CommandFileListing(taskId, path = target.toString(), error = "'$target' is not a directory")
        }

        val entries = runCatching {
            Files.newDirectoryStream(target).use { stream ->
                stream.asSequence()
                    .filterNot { ReadablePaths.isAlwaysRefused(it.toAbsolutePath().normalize()) }
                    .map { path ->
                        val absolute = path.toAbsolutePath().normalize()
                        CommandFileEntry(
                            name = leafName(absolute),
                            path = absolute.toString(),
                            dir = Files.isDirectory(path),
                            bytes = if (Files.isRegularFile(path)) {
                                runCatching { Files.size(path) }.getOrDefault(0L)
                            } else 0L,
                        )
                    }
                    .sortedWith(compareByDescending<CommandFileEntry> { it.dir }.thenBy { it.name.lowercase() })
                    .take(MAX_ENTRIES)
                    .toList()
            }
        }.getOrElse {
            return CommandFileListing(taskId, path = target.toString(), error = it.message ?: "cannot list the directory")
        }

        return CommandFileListing(
            taskId = taskId,
            path = target.toString(),
            parent = browseableParent(usable, target),
            entries = entries,
        )
    }

    /**
     * Read the head of one file of task [taskId]'s workspace.
     *
     * @param roots the task's workspace roots, most specific first
     * @param requested an absolute path or a workspace-relative one (never blank)
     * @param maxBytes how much to return, clamped between 1 KB and [MAX_CONTENT_BYTES]
     * @return the content; [CommandFileContent.error] is set when the request was refused
     */
    fun content(
        taskId: String,
        roots: List<Path>,
        requested: String?,
        maxBytes: Int = MAX_CONTENT_BYTES,
    ): CommandFileContent {
        val usable = usableRoots(roots)
        if (usable.isEmpty()) return refusedContent(taskId, requested, missingWorkspace(roots))

        val raw = requested?.trim().orEmpty()
        if (raw.isEmpty()) return refusedContent(taskId, raw, "no file was named")

        val target = locate(usable, raw) ?: return refusedContent(taskId, raw, notReadable(raw))
        if (!Files.isRegularFile(target)) {
            return refusedContent(taskId, target.toString(), "'$target' is not a file")
        }

        val size = runCatching { Files.size(target) }.getOrDefault(0L)
        val limit = maxBytes.coerceIn(MIN_CONTENT_BYTES, MAX_CONTENT_BYTES)
        val bytes = runCatching { Files.newInputStream(target).use { it.readNBytes(limit) } }
            .getOrElse { return refusedContent(taskId, target.toString(), it.message ?: "cannot read the file") }

        val binary = bytes.take(SNIFF_BYTES).any { it == 0.toByte() }
        return CommandFileContent(
            taskId = taskId,
            path = target.toString(),
            name = leafName(target),
            parent = browseableParent(usable, target),
            bytes = size,
            truncated = size > bytes.size,
            binary = binary,
            text = if (binary) null else decode(bytes),
        )
    }

    /** The roots that still are directories on this machine, absolute and de-duplicated. */
    private fun usableRoots(roots: List<Path>): List<Path> = roots.asSequence()
        .mapNotNull { root -> runCatching { root.toAbsolutePath().normalize() }.getOrNull() }
        .filter { Files.isDirectory(it) }
        .distinct()
        .toList()

    /**
     * The path [requested] names inside [roots], or `null` when it cannot be read there.
     *
     * A blank request means "the workspace", which is the first root. A relative request is
     * resolved against each root in turn (the one where the file exists wins) so the paths the
     * agent reports — `data/prices.csv` — open where they were written.
     */
    private fun locate(roots: List<Path>, requested: String?): Path? {
        val raw = requested?.trim().orEmpty()
        if (raw.isEmpty()) return roots.first()

        val candidate = runCatching { Path.of(raw) }.getOrNull() ?: return null
        val resolved = if (candidate.isAbsolute) {
            candidate.normalize()
        } else {
            roots.firstOrNull { Files.exists(it.resolve(candidate).normalize()) }
                ?.resolve(candidate)?.normalize()
                ?: roots.first().resolve(candidate).normalize()
        }
        return contained(roots, resolved)
    }

    /**
     * [path] normalized when it lies inside one of [roots], `null` otherwise.
     *
     * Both the lexical and the real path are checked: a junction inside the workspace can point
     * somewhere that is not part of it.
     */
    private fun contained(roots: List<Path>, path: Path): Path? {
        if (ReadablePaths.isAlwaysRefused(path)) return null
        val absolute = path.toAbsolutePath().normalize()
        if (roots.any { absolute.startsWith(it) }) return absolute
        val real = runCatching { absolute.takeIf { Files.exists(it) }?.toRealPath() }.getOrNull() ?: return null
        val realRoots = roots.mapNotNull { root -> runCatching { root.toRealPath() }.getOrNull() }
        return real.takeIf { candidate -> realRoots.any { candidate.startsWith(it) } }
    }

    /** The parent directory a client may step up into, `null` at the workspace boundary. */
    private fun browseableParent(roots: List<Path>, path: Path): String? {
        val parent = path.parent ?: return null
        return contained(roots, parent)?.toString()
    }

    /** [bytes] as text: UTF-8 (malformed sequences replaced), with a leading BOM dropped. */
    private fun decode(bytes: ByteArray): String {
        val offset = if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) 3 else 0
        return String(bytes, offset, bytes.size - offset, StandardCharsets.UTF_8)
    }

    /** The last path segment (the path itself when there is none). */
    private fun leafName(path: Path): String {
        val name = path.fileName?.toString()
        return if (name.isNullOrBlank()) path.toString().trimEnd('\\', '/').ifEmpty { path.toString() } else name
    }

    private fun refusedContent(taskId: String, requested: String?, reason: String): CommandFileContent {
        val raw = requested?.trim().orEmpty()
        return CommandFileContent(taskId = taskId, path = raw, name = rawName(raw), error = reason)
    }

    /** The leaf name of a request that may not even be a valid path; never blank. */
    private fun rawName(raw: String): String = runCatching { Path.of(raw).fileName?.toString() }
        .getOrNull().orEmpty().ifBlank { raw }

    private fun notReadable(requested: String?): String {
        val raw = requested?.trim().orEmpty()
        return if (raw.isEmpty()) "no path was named" else "'$raw' is not readable inside this task's workspace"
    }

    private fun missingWorkspace(roots: List<Path>): String = if (roots.isEmpty()) {
        "this task reported no workspace to read"
    } else {
        "the task's workspace no longer exists on disk: " + roots.joinToString(", ") { it.toString() }
    }
}
