package ai.platon.pulsar.coding

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/**
 * Controlled sync of workspace changes back to the source checkout the workspace mirrors.
 *
 * A self-development workspace is a **mirror** of a real checkout ([WorkspaceMirror]): its
 * reactor module directories are junctions/symlinks into the source checkout, so edits inside
 * them already live in the repository. Only files that exist as **real files inside the
 * workspace** (root files copied at provisioning time such as `pom.xml`, `VERSION`, `ROOT.md`,
 * `AGENTS.md`, or new files in non-linked directories) need to be copied back. This object
 * plans and applies exactly that copy, with bounded, previewable semantics:
 *
 * - the source checkout comes from the workspace's mirror manifest ([MirrorRoots.sourceRoot]),
 *   never from a caller-supplied absolute path;
 * - only workspace-relative paths are accepted; absolute paths, `..` traversal and non-deliverable
 *   locations (`.b4scratch`, `.browser4`, `.b4inputs`, `.git`, `target`, build output, ...) are
 *   rejected;
 * - a file whose real location is already inside the source checkout (a linked module) is
 *   reported as `SKIP` — nothing is copied twice;
 * - planning has no side effects and is what the tool shows by default (`dryRun=true`);
 * - deletion is opt-in (`includeDeleted=false` by default), requires explicit [plan] paths and
 *   never leaves the selected paths;
 * - [apply] re-verifies every destination is still inside the source checkout (no link escape)
 *   before copying; authorization (policy + boundary) is the caller's responsibility and must be
 *   checked before [apply];
 * - [commit] stages and commits exactly the synced paths in the source checkout with git.
 */
object SourceRepoSync {

    enum class Kind { CREATE, UPDATE, DELETE, UNCHANGED, SKIP }

    /** One planned file operation, with a workspace-relative forward-slash [path]. */
    data class Entry(
        val path: String,
        val kind: Kind,
        val source: Path,
        val bytes: Long = 0L,
        val detail: String = "",
    ) {
        val pending: Boolean
            get() = kind == Kind.CREATE || kind == Kind.UPDATE || kind == Kind.DELETE
    }

    data class Plan(
        val workspaceRoot: Path,
        val sourceRoot: Path,
        val entries: List<Entry> = emptyList(),
        val rejected: List<String> = emptyList(),
    ) {
        val pending: List<Entry> get() = entries.filter { it.pending }
        val unchanged: Int get() = entries.count { it.kind == Kind.UNCHANGED }
        val skipped: List<Entry> get() = entries.filter { it.kind == Kind.SKIP }
        val isEmpty: Boolean get() = pending.isEmpty()
    }

    data class Applied(
        val copied: List<String> = emptyList(),
        val deleted: List<String> = emptyList(),
        val failures: List<String> = emptyList(),
    ) {
        val ok: Boolean get() = failures.isEmpty()
        val changed: List<String> get() = copied + deleted
    }

    data class GitOutcome(val ok: Boolean, val output: String)

    private const val GIT_TIMEOUT_SECONDS = 60L

    /** Directory names that never sync (scratch, runtime state, VCS metadata, build output). */
    private val EXCLUDED_DIRS = setOf(
        ".git", ".b4scratch", ".browser4", ".b4inputs", "node_modules", "target", "build",
        "out", "dist", ".gradle", ".idea", ".vscode", "__pycache__", ".pytest_cache",
    )

    private val EXCLUDED_FILES = setOf(".DS_Store", "Thumbs.db")

    /** Test seam for the git invocation used by [commit]. */
    @Volatile
    internal var gitRunner: (Path, List<String>) -> GitOutcome = { root, args -> runGit(root, args) }

    /**
     * Resolves the source checkout [workspaceRoot] mirrors.
     *
     * Returns `null` when the workspace has no usable mirror manifest (a plain checkout, a fresh
     * scratch directory or a mirror whose links no longer match), so the caller refuses instead
     * of guessing a destination.
     */
    fun resolveSourceRepo(workspaceRoot: Path): Path? = MirrorRoots.sourceRoot(workspaceRoot)

    /**
     * Plans the sync without touching disk.
     *
     * @param paths workspace-relative files or directories to sync; empty (or `"."`) means every
     *   real workspace file that differs from the source checkout.
     * @param includeDeleted also plan removal of source files that no longer exist in the
     *   workspace; requires explicit [paths] and is limited to the selected path(s).
     */
    fun plan(
        workspaceRoot: Path,
        sourceRoot: Path,
        paths: List<String> = emptyList(),
        includeDeleted: Boolean = false,
    ): Plan {
        val ws = canonical(workspaceRoot)
        val src = canonical(sourceRoot)
        val rejected = mutableListOf<String>()
        val entries = LinkedHashMap<String, Entry>()
        val linkedRoots = MirrorRoots.readManifest(workspaceRoot)?.entries?.keys.orEmpty()
            .mapNotNull { normalizeRequest(it) }
            .filter { it != "." }
            .toSet()

        fun record(entry: Entry) {
            entries.putIfAbsent(entry.path, entry)
        }

        fun reject(rel: String, reason: String) {
            rejected += "$rel — $reason"
        }

        fun inspectFile(file: Path, rel: String) {
            val exclusion = exclusionReason(rel)
            if (exclusion != null) {
                reject(rel, exclusion)
                return
            }
            val target = src.resolve(rel).normalize()
            if (!withinCheckout(src, target)) {
                reject(rel, "escapes the source checkout")
                return
            }
            val real = runCatching { file.toRealPath() }.getOrNull()
            if (real != null && real.startsWith(src)) {
                record(Entry(rel, Kind.SKIP, target, sizeOf(file), "already in the source checkout (mirrored link)"))
                return
            }
            if (isLink(target)) {
                reject(rel, "source path is a link")
                return
            }
            if (Files.isDirectory(target)) {
                reject(rel, "a directory exists at the source path")
                return
            }
            when {
                !Files.exists(target, LinkOption.NOFOLLOW_LINKS) ->
                    record(Entry(rel, Kind.CREATE, target, sizeOf(file), "new file"))
                Files.isRegularFile(target) && sameBytes(file, target) ->
                    record(Entry(rel, Kind.UNCHANGED, target, sizeOf(file)))
                else ->
                    record(Entry(rel, Kind.UPDATE, target, sizeOf(file), "differs from the source file"))
            }
        }

        fun scanDeletions(rel: String) {
            val srcDir = src.resolve(rel).normalize()
            if (!withinCheckout(src, srcDir) || isLink(srcDir) || !Files.isDirectory(srcDir)) return
            val wsDir = ws.resolve(rel).normalize()
            walkDir(srcDir, src) { file, fileRel ->
                if (isExcluded(fileRel)) return@walkDir
                if (!fileRel.startsWith("$rel/")) return@walkDir
                val counterpart = wsDir.resolve(fileRel.removePrefix("$rel/")).normalize()
                if (!Files.exists(counterpart, LinkOption.NOFOLLOW_LINKS)) {
                    record(Entry(fileRel, Kind.DELETE, file, sizeOf(file), "missing in the workspace"))
                }
            }
        }

        val requested = paths.map { it.trim() }.filter { it.isNotEmpty() }
        if (requested.isEmpty()) {
            val skipTop = linkedRoots.map { it.substringBefore('/') }.toSet() + EXCLUDED_DIRS
            walkDir(ws, ws, skipTop) { file, rel -> inspectFile(file, rel) }
        } else {
            if (includeDeleted && requested.any { normalizeRequest(it) == "." }) {
                rejected += "includeDeleted requires explicit file or directory paths (not '.')"
                return Plan(ws, src, entries.values.toList(), rejected)
            }
            for (raw in requested) {
                val rel = normalizeRequest(raw)
                if (rel == null) {
                    rejected += "$raw — path must be relative to the workspace and must not contain '..'"
                    continue
                }
                if (rel == ".") {
                    val skipTop = linkedRoots.map { it.substringBefore('/') }.toSet() + EXCLUDED_DIRS
                    walkDir(ws, ws, skipTop) { file, fileRel -> inspectFile(file, fileRel) }
                    continue
                }
                val exclusion = exclusionReason(rel)
                if (exclusion != null) {
                    reject(rel, exclusion)
                    continue
                }
                val wsPath = ws.resolve(rel).normalize()
                if (!wsPath.startsWith(ws)) {
                    reject(rel, "escapes the workspace")
                    continue
                }
                if (isLink(wsPath)) {
                    record(
                        Entry(
                            rel, Kind.SKIP, src.resolve(rel).normalize(), 0L,
                            "mirrored link — edits already live in the source checkout",
                        )
                    )
                    continue
                }
                when {
                    Files.isRegularFile(wsPath) -> inspectFile(wsPath, rel)
                    Files.isDirectory(wsPath) -> {
                        walkDir(wsPath, ws) { file, fileRel ->
                            if (!isExcluded(fileRel)) inspectFile(file, fileRel)
                        }
                        if (includeDeleted) scanDeletions(rel)
                    }
                    includeDeleted && Files.isRegularFile(src.resolve(rel).normalize(), LinkOption.NOFOLLOW_LINKS) -> {
                        val target = src.resolve(rel).normalize()
                        when {
                            !withinCheckout(src, target) -> reject(rel, "escapes the source checkout")
                            isLink(target) -> reject(rel, "source path is a link")
                            else -> record(Entry(rel, Kind.DELETE, target, sizeOf(target), "missing in the workspace"))
                        }
                    }
                    else -> reject(rel, "no such file or directory in the workspace")
                }
            }
        }
        return Plan(ws, src, entries.values.toList(), rejected)
    }

    /**
     * Copies/deletes every pending entry of [plan] in the source checkout.
     *
     * Per-entry failures are collected and reported instead of aborting the pass; the caller
     * should check [Applied.ok] before committing.
     */
    fun apply(plan: Plan): Applied {
        val copied = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val failures = mutableListOf<String>()
        val src = plan.sourceRoot
        for (entry in plan.pending) {
            try {
                val dest = entry.source.toAbsolutePath().normalize()
                if (!withinCheckout(src, dest)) {
                    failures += "${entry.path}: destination escapes the source checkout"
                    continue
                }
                when (entry.kind) {
                    Kind.CREATE, Kind.UPDATE -> {
                        val source = plan.workspaceRoot.resolve(entry.path).normalize()
                        if (!Files.isRegularFile(source)) {
                            failures += "${entry.path}: workspace file is missing"
                            continue
                        }
                        if (isLink(dest)) {
                            failures += "${entry.path}: destination is a link"
                            continue
                        }
                        dest.parent?.let { Files.createDirectories(it) }
                        if (!withinCheckout(src, dest)) {
                            failures += "${entry.path}: destination escapes the source checkout"
                            continue
                        }
                        Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING)
                        copied += entry.path
                    }
                    Kind.DELETE -> {
                        if (Files.deleteIfExists(dest)) deleted += entry.path
                    }
                    else -> {}
                }
            } catch (e: Exception) {
                failures += "${entry.path}: ${e.message}"
            }
        }
        return Applied(copied, deleted, failures)
    }

    /**
     * Stages and commits exactly [paths] in the source checkout with [message].
     *
     * Returns the git result verbatim; a missing repository or a failed git command is reported
     * as a failed [GitOutcome] rather than thrown.
     */
    fun commit(sourceRoot: Path, paths: List<String>, message: String): GitOutcome {
        val root = canonical(sourceRoot)
        val list = paths.distinct()
        if (list.isEmpty()) return GitOutcome(false, "nothing to commit")
        if (!Files.exists(root.resolve(".git"))) return GitOutcome(false, "not a git repository: $root")
        val add = gitRunner(root, listOf("add", "-A", "--") + list)
        if (!add.ok) return add
        return gitRunner(root, listOf("commit", "-m", message, "--") + list)
    }

    /** Renders [plan] (and the [applied] / [git] outcome when present) for a tool result. */
    fun render(
        plan: Plan,
        dryRun: Boolean,
        applied: Applied? = null,
        git: GitOutcome? = null,
    ): String = buildString {
        val mode = if (dryRun) "dry run — nothing written" else "applied"
        appendLine("syncBack → ${plan.sourceRoot} ($mode)")
        appendLine("workspace: ${plan.workspaceRoot}")
        val pending = plan.pending
        val creates = pending.count { it.kind == Kind.CREATE }
        val updates = pending.count { it.kind == Kind.UPDATE }
        val deletes = pending.count { it.kind == Kind.DELETE }
        appendLine("pending: ${pending.size} file(s) — create $creates, update $updates, delete $deletes")
        for (entry in pending) {
            val verb = entry.kind.name.lowercase().padEnd(6)
            val detail = if (entry.detail.isBlank()) "" else " — ${entry.detail}"
            appendLine("  $verb  ${entry.path}  (${entry.bytes} bytes)$detail")
        }
        appendLine("unchanged: ${plan.unchanged}")
        if (plan.skipped.isNotEmpty()) {
            appendLine("skipped: ${plan.skipped.size}")
            for (entry in plan.skipped) appendLine("  skip    ${entry.path} — ${entry.detail}")
        }
        if (plan.rejected.isNotEmpty()) {
            appendLine("rejected: ${plan.rejected.size}")
            for (item in plan.rejected) appendLine("  rejected  $item")
        }
        if (applied != null) {
            appendLine("✓ synced: ${applied.copied.size} copied, ${applied.deleted.size} deleted")
            for (path in applied.copied) appendLine("  ✓ write  $path")
            for (path in applied.deleted) appendLine("  ✓ delete $path")
            if (applied.failures.isNotEmpty()) {
                appendLine("✗ failures: ${applied.failures.size}")
                for (failure in applied.failures) appendLine("  ✗ $failure")
            }
        } else if (dryRun && pending.isNotEmpty()) {
            appendLine(
                "Apply with coding.syncBack(paths=[...], dryRun=false) — add commit=true to commit in the source checkout."
            )
        }
        if (git != null) {
            if (git.ok) {
                appendLine("✓ git commit: ${git.output.lineSequence().firstOrNull().orEmpty()}")
            } else {
                appendLine("✗ git commit failed: ${git.output}")
            }
        }
        if (!dryRun && applied == null && pending.isEmpty()) {
            appendLine("Nothing to sync — the workspace matches the source checkout.")
        }
    }.trimEnd()

    // ------------------------------------------------------------------
    // Internal helpers
    // ------------------------------------------------------------------

    private fun runGit(root: Path, args: List<String>): GitOutcome {
        return try {
            val command = listOf("git", "-C", root.toString()) + args
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val finished = process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return GitOutcome(false, "git ${args.firstOrNull().orEmpty()} timed out after ${GIT_TIMEOUT_SECONDS}s")
            }
            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            GitOutcome(process.exitValue() == 0, output)
        } catch (e: Exception) {
            GitOutcome(false, "git could not run: ${e.message}")
        }
    }

    private fun canonical(path: Path): Path =
        runCatching { path.toRealPath() }.getOrElse { path.toAbsolutePath().normalize() }

    private fun samePath(a: Path, b: Path): Boolean =
        if (isWindows()) a.toString().equals(b.toString(), ignoreCase = true) else a == b

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("win")

    /** A symlink or a Windows junction: its real path differs from its lexical path. */
    private fun isLink(path: Path): Boolean {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return false
        if (Files.isSymbolicLink(path)) return true
        val real = runCatching { path.toRealPath() }.getOrNull() ?: return false
        return !samePath(real, path.toAbsolutePath().normalize())
    }

    /** Whether [target] is inside [sourceRoot] lexically and through its existing ancestor. */
    private fun withinCheckout(sourceRoot: Path, target: Path): Boolean {
        val normalized = target.toAbsolutePath().normalize()
        if (!normalized.startsWith(sourceRoot)) return false
        var ancestor: Path? = normalized.parent
        while (ancestor != null && !Files.exists(ancestor, LinkOption.NOFOLLOW_LINKS)) {
            ancestor = ancestor.parent
        }
        if (ancestor == null) return false
        val realAncestor = runCatching { ancestor.toRealPath() }.getOrNull() ?: return false
        return realAncestor.startsWith(sourceRoot) || samePath(realAncestor, sourceRoot)
    }

    private fun exclusionReason(rel: String): String? {
        val segments = rel.split('/')
        for (segment in segments.dropLast(1)) {
            if (segment in EXCLUDED_DIRS) return "excluded location (contains '$segment')"
        }
        val name = segments.lastOrNull().orEmpty()
        if (name in EXCLUDED_DIRS) return "excluded location ('$name')"
        if (name in EXCLUDED_FILES) return "excluded file ('$name')"
        return null
    }

    private fun isExcluded(rel: String): Boolean = exclusionReason(rel) != null

    /**
     * Walks regular files below [root] without following links (junctions included) and without
     * descending into excluded directories. [visit] receives the file and its forward-slash path
     * relative to [base].
     */
    private fun walkDir(
        root: Path,
        base: Path,
        skipTop: Set<String> = EXCLUDED_DIRS,
        visit: (Path, String) -> Unit,
    ) {
        val stack = ArrayDeque<Path>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = runCatching { Files.newDirectoryStream(dir).use { it.toList() } }.getOrNull() ?: continue
            for (child in children) {
                val name = child.fileName?.toString() ?: continue
                val rel = relative(base, child) ?: continue
                if (isLink(child)) continue
                if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                    if (name in EXCLUDED_DIRS) continue
                    if (samePath(dir, base) && name in skipTop) continue
                    stack.addLast(child)
                    continue
                }
                if (name in EXCLUDED_FILES) continue
                if (Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) visit(child, rel)
            }
        }
    }

    private fun relative(base: Path, child: Path): String? =
        runCatching { base.relativize(child.toAbsolutePath().normalize()).toString().replace('\\', '/') }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() && !it.startsWith("..") && !it.startsWith("/") }

    /**
     * Normalises a caller-supplied workspace-relative path to forward slashes; returns `null`
     * for absolute paths, empty input and `..` traversal, and `"."` for the workspace root.
     */
    private fun normalizeRequest(raw: String): String? {
        val text = raw.trim().replace('\\', '/')
        if (text.isEmpty()) return null
        if (text.startsWith("/") || Regex("^[A-Za-z]:/").containsMatchIn(text)) return null
        val parts = mutableListOf<String>()
        for (segment in text.split('/')) {
            when (segment) {
                "", "." -> {}
                ".." -> return null
                else -> parts += segment
            }
        }
        return if (parts.isEmpty()) "." else parts.joinToString("/")
    }

    private fun sameBytes(a: Path, b: Path): Boolean =
        runCatching { Files.size(a) == Files.size(b) && Files.mismatch(a, b) == -1L }.getOrDefault(false)

    private fun sizeOf(path: Path): Long = runCatching { Files.size(path) }.getOrDefault(0L)
}
