package ai.platon.pulsar.agentic.common

import ai.platon.pulsar.common.AppContext
import ai.platon.pulsar.common.AppPaths
import ai.platon.browser4.common.B4ProjectUtils
import ai.platon.pulsar.common.DateTimes
import ai.platon.pulsar.common.getLogger
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Agent-owned directory layout under the application data directory
 * ([AppContext.APP_DATA_DIR], typically `~/.browser4`).
 *
 * Trace/run logs live under `AGENT_TRACE_DIR` (`<data dir>/logs/agent`), NOT
 * under the logback `logs` directory: the data directory is the durable home
 * for non-logback auxiliary logs. In development (when
 * [B4ProjectUtils.findProjectRootDir] resolves a project root), a symbolic
 * link `<project root>/logs/agent -> AGENT_TRACE_DIR` is created so traces
 * stay visible under `./logs` while developing.
 */
object AgentPaths {

    val AGENT_BASE_DIR: Path = AppContext.APP_DATA_DIR.resolve("agent")

    val SKILLS_DIR: Path = AGENT_BASE_DIR.resolve("skills")

    /** Durable home of agent trace/run logs (cli-prompt, tool trace, events...). */
    val AGENT_TRACE_DIR: Path = AppContext.APP_DATA_DIR.resolve("logs").resolve("agent")

    /**
     * Default retention for per-task workspaces
     * (`<data>/agent/<yyyy>/<MM>/<dd>/<uuid>/workspace.<taskId>`) in days.
     *
     * `0` keeps everything. Unlike trace dirs, a task workspace holds the
     * deliverables a user asked for, so the default is deliberately longer than
     * the 7-day trace retention (`browser4.agent.trace.retentionDays`).
     */
    const val DEFAULT_TASK_WORKSPACE_RETENTION_DAYS = 14

    /** Directory names of task workspaces under one agent directory. */
    private const val WORKSPACE_NAME = "workspace"
    private const val WORKSPACE_PREFIX = "workspace."
    private const val WORKSPACE_ARCHIVE_NAME = "workspace.archive"

    private val YEAR_DIR = Regex("\\d{4}")
    private val MONTH_OR_DAY_DIR = Regex("\\d{1,2}")
    private val TASK_ID_DIR = Regex("[A-Za-z0-9_-]{1,64}")

    private val logger = getLogger(AgentPaths::class)

    /** One-shot guard so the dev symlink is attempted at most once per JVM. */
    private val traceLinkAttempted = AtomicBoolean(false)

    init {
        // browser4-base 4.12 removed `@RequiredDirectory` / `createRequiredResources`,
        // so the layout is materialized explicitly here (`createDirectories` is idempotent).
        listOf(AGENT_BASE_DIR, SKILLS_DIR, AGENT_TRACE_DIR).forEach { Files.createDirectories(it) }
    }

    fun resolveTimedDirectory(time: Instant): Path {
        val path = AGENT_BASE_DIR
            .resolve(DateTimes.PATH_SAFE_YEAR.format(time))
            .resolve(DateTimes.PATH_SAFE_MONTH.format(time))
            .resolve(DateTimes.PATH_SAFE_DAY.format(time))

        Files.createDirectories(path)

        return path
    }

    /**
     * Resolve one agent run's trace directory: `<data dir>/logs/agent/<time>/<uuid>`.
     * Keeps the same layout the CLI loop tracer historically used under
     * `./logs/agent`, so development paths (`./logs/agent/...`) do not change.
     */
    fun resolveTraceRunDir(time: Instant, uuid: UUID): Path {
        val path = AGENT_TRACE_DIR.resolve(AppPaths.fromTime(time)).resolve(uuid.toString())
        Files.createDirectories(path)
        // Best-effort dev convenience link; safe to call repeatedly (attempted once).
        linkTraceDirToProjectLogs()
        return path
    }

    /**
     * In development, link `<project root>/logs/agent` to [AGENT_TRACE_DIR] so
     * traces written under the data directory stay visible in `./logs`.
     *
     * No-op (returns null) when:
     * - no project root is resolvable (production packaging), or
     * - a `logs/agent` entry already exists (real directory or previous link), or
     * - the platform refuses symbolic links (e.g. Windows without Developer Mode) —
     *   the failure is logged and the durable data directory remains authoritative.
     */
    fun linkTraceDirToProjectLogs(): Path? {
        val projectRoot = B4ProjectUtils.findProjectRootDir() ?: return null
        if (!traceLinkAttempted.compareAndSet(false, true)) return null
        return createTraceLinkIfPossible(projectRoot, AGENT_TRACE_DIR)
    }

    /**
     * Delete trace run dirs whose last activity is older than [olderThan].
     *
     * Every run writes its full prompt, complete tool payloads and page timeline under
     * `<data>/logs/agent/<time>/<uuid>/`, and nothing ever removed them: a month of self-
     * development runs left tens of thousands of files behind (issue #652, gap 5). Retention
     * is the other half of "keep the full audit trail" — an audit trail nobody can afford to
     * keep is not an audit trail.
     *
     * A run dir is removed whole, and a date dir that becomes empty is removed with it, so the
     * trace root keeps the `<time>/<uuid>` shape a reader expects.
     *
     * @param olderThan cutoff: dirs last modified before it are deleted
     * @return how many run dirs were removed
     */
    fun pruneTraceRuns(olderThan: Instant): Int = pruneTraceRuns(AGENT_TRACE_DIR, olderThan)

    /**
     * The same retention over an explicit [traceRoot].
     *
     * Split out so a caller (and a test) can point it at a directory it owns: the default is the
     * process-wide data dir, and a retention run deleting a developer's real traces because a
     * test asked it to would be a bug, not a feature.
     *
     * @param traceRoot the trace root (`<data>/logs/agent` in production)
     * @param olderThan cutoff: dirs last modified before it are deleted
     * @return how many run dirs were removed
     */
    fun pruneTraceRuns(traceRoot: Path, olderThan: Instant): Int {
        if (!Files.isDirectory(traceRoot)) return 0
        val cutoff = olderThan.toEpochMilli()
        var removed = 0
        runCatching {
            Files.list(traceRoot).use { dates ->
                dates.filter { Files.isDirectory(it) }.forEach { dateDir ->
                    runCatching {
                        Files.list(dateDir).use { runs ->
                            runs.filter { Files.isDirectory(it) }.forEach { runDir ->
                                val modified = runCatching {
                                    Files.getLastModifiedTime(runDir).toMillis()
                                }.getOrDefault(Long.MAX_VALUE)
                                if (modified < cutoff && deleteRecursively(runDir)) removed++
                            }
                        }
                        // The date dir is empty once every run of that day has aged out.
                        Files.deleteIfExists(dateDir)
                    }.onFailure {
                        logger.debug("could not prune trace dir {}: {}", dateDir, it.message)
                    }
                }
            }
        }.onFailure { logger.debug("could not list the trace root {}: {}", traceRoot, it.message) }
        if (removed > 0) {
            logger.info("removed {} expired agent trace run dir(s) under {}", removed, traceRoot)
        }
        return removed
    }

    /** Delete [dir] and everything under it; true when it is gone afterwards. */
    private fun deleteRecursively(dir: Path): Boolean = runCatching {
        Files.walk(dir).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
        !Files.exists(dir)
    }.getOrDefault(false)

    /**
     * Delete per-task workspaces under [agentBaseDir]
     * (`<yyyy>/<MM>/<dd>/<uuid>/workspace.<taskId>`) whose day directory is
     * older than [olderThan].
     *
     * A task workspace holds the files the task produced; it used to stay on
     * disk forever (observed: 6.8 GB in four sessions). The sweep is
     * conservative and junction-safe:
     *
     * - only `workspace.<taskId>` directories are candidates — the legacy shared
     *   `workspace` and `workspace.archive` (aborted tasks' deliverables) are
     *   never touched;
     * - a task id in [activeTaskIds] (a live runner still owns it, including a
     *   `--resume` target) is skipped;
     * - the dated directory is only a *coarse* prefilter: one agent directory is
     *   created per session (`BasicBrowserAgent`), and a long-lived agent keeps
     *   creating tasks inside an old `<yyyy>/<MM>/<dd>` directory. A workspace
     *   is therefore deleted only when its whole tree's newest modification
     *   time is also older than [olderThan];
     * - `walkFileTree` without `FOLLOW_LINKS` deletes a link/junction entry
     *   itself and never descends into the checkout it points at.
     *
     * @param agentBaseDir the agent tree (`<data>/agent`)
     * @param olderThan cutoff: both the day directory and every entry in the workspace tree must be older
     * @param activeTaskIds task ids that must be kept (running/queued/resumed tasks)
     * @return how many task workspace directories were removed
     */
    fun pruneTaskWorkspaces(
        agentBaseDir: Path,
        olderThan: Instant,
        activeTaskIds: Set<String> = emptySet(),
    ): Int {
        if (!Files.isDirectory(agentBaseDir)) return 0
        val cutoffDate = olderThan.atZone(ZoneId.systemDefault()).toLocalDate()
        val cutoffMillis = olderThan.toEpochMilli()
        var removed = 0
        runCatching {
            for (yearDir in listDirectories(agentBaseDir).filter { YEAR_DIR.matches(it.fileName.toString()) }) {
                for (monthDir in listDirectories(yearDir).filter { MONTH_OR_DAY_DIR.matches(it.fileName.toString()) }) {
                    for (dayDir in listDirectories(monthDir).filter { MONTH_OR_DAY_DIR.matches(it.fileName.toString()) }) {
                        val day = parseDay(yearDir, monthDir, dayDir) ?: continue
                        if (!day.isBefore(cutoffDate)) continue
                        for (agentDir in listDirectories(dayDir)) {
                            val expired = listDirectories(agentDir).filter { isPrunableWorkspace(it, activeTaskIds) }
                            for (workspace in expired) {
                                if (!isTreeOlderThan(workspace, cutoffMillis)) continue
                                if (deleteEntryTree(workspace)) removed++
                            }
                            deleteDirectoryIfEmpty(agentDir)
                        }
                        deleteDirectoryIfEmpty(dayDir)
                    }
                    deleteDirectoryIfEmpty(monthDir)
                }
                deleteDirectoryIfEmpty(yearDir)
            }
        }.onFailure { logger.debug("could not sweep task workspaces under {}: {}", agentBaseDir, it.message) }
        if (removed > 0) {
            logger.info("removed {} expired agent task workspace(s) under {}", removed, agentBaseDir)
        }
        return removed
    }

    /**
     * Whether every directory and file under [dir] was last modified before [cutoffMillis].
     *
     * Stops at the first fresh entry. An unreadable entry counts as "not old"
     * (conservative: keep a tree we cannot inspect). Links are judged by the
     * link entry itself, never by their target.
     */
    private fun isTreeOlderThan(dir: Path, cutoffMillis: Long): Boolean = runCatching {
        var fresh = false
        Files.walkFileTree(dir, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(d: Path, attrs: BasicFileAttributes): FileVisitResult {
                // `Files.isSymbolicLink` misses a Windows junction, so walkFileTree treats it as a
                // plain directory and would judge freshness by the checkout it points at. Judge the
                // link entry itself and never descend into its target.
                if (isLinkEntry(d)) {
                    return if (attrs.lastModifiedTime().toMillis() >= cutoffMillis) {
                        fresh = true
                        FileVisitResult.TERMINATE
                    } else {
                        FileVisitResult.SKIP_SUBTREE
                    }
                }
                if (attrs.lastModifiedTime().toMillis() >= cutoffMillis) {
                    fresh = true
                    return FileVisitResult.TERMINATE
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.lastModifiedTime().toMillis() >= cutoffMillis) {
                    fresh = true
                    return FileVisitResult.TERMINATE
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult {
                fresh = true
                return FileVisitResult.TERMINATE
            }
        })
        !fresh
    }.getOrDefault(false)

    private fun isPrunableWorkspace(dir: Path, activeTaskIds: Set<String>): Boolean {
        val name = dir.fileName?.toString() ?: return false
        if (name == WORKSPACE_NAME || name == WORKSPACE_ARCHIVE_NAME) return false
        if (!name.startsWith(WORKSPACE_PREFIX)) return false
        val taskId = name.removePrefix(WORKSPACE_PREFIX)
        if (!TASK_ID_DIR.matches(taskId)) return false
        return taskId !in activeTaskIds
    }

    private fun parseDay(yearDir: Path, monthDir: Path, dayDir: Path): LocalDate? = runCatching {
        LocalDate.of(
            yearDir.fileName.toString().toInt(),
            monthDir.fileName.toString().toInt(),
            dayDir.fileName.toString().toInt(),
        )
    }.getOrNull()

    private fun listDirectories(dir: Path): List<Path> = runCatching {
        Files.newDirectoryStream(dir).use { stream -> stream.filter { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }.toList() }
    }.getOrElse { e ->
        logger.debug("could not list {}: {}", dir, e.message)
        emptyList()
    }

    /** Junction-safe delete: a link is removed as an entry, never followed. */
    private fun deleteEntryTree(root: Path): Boolean = runCatching {
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                // A Windows junction is not reported by `Files.isSymbolicLink` and walkFileTree
                // would descend into the checkout it points at and delete its files (see
                // WorkspaceTaskLifecycle.cleanupScratch). Unlink the entry and skip its subtree.
                if (isLinkEntry(dir)) {
                    Files.deleteIfExists(dir)
                    return FileVisitResult.SKIP_SUBTREE
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
        !Files.exists(root, LinkOption.NOFOLLOW_LINKS)
    }.getOrElse { e ->
        logger.debug("could not remove expired task workspace {}: {}", root, e.message)
        false
    }

    /**
     * Whether [p] is a symlink or a Windows junction (a name surrogate).
     *
     * Resolving the parent first gives an expectation that is only violated by the entry itself
     * being a link; a dangling link counts as a link so it can be removed.
     */
    private fun isLinkEntry(p: Path): Boolean {
        if (Files.isSymbolicLink(p)) return true
        return runCatching {
            val parent = p.parent ?: return@runCatching false
            p.toRealPath() != parent.toRealPath().resolve(p.fileName)
        }.getOrElse {
            Files.exists(p, LinkOption.NOFOLLOW_LINKS) && !Files.exists(p)
        }
    }

    private fun deleteDirectoryIfEmpty(dir: Path) {
        runCatching {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return
            val empty = Files.list(dir).use { !it.findAny().isPresent }
            if (empty) Files.deleteIfExists(dir)
        }.onFailure { logger.debug("could not remove empty directory {}: {}", dir, it.message) }
    }

    /**
     * Pure link creation, separated for testing: creates
     * `projectRoot/logs/agent -> traceDir` when the target entry is absent.
     *
     * @param projectRoot project root whose `logs` subdirectory hosts the link.
     * @param traceDir the durable trace directory the link points to.
     * @return the created link path, or null when nothing was created.
     */
    fun createTraceLinkIfPossible(projectRoot: Path, traceDir: Path): Path? {
        val link = projectRoot.resolve("logs").resolve("agent")
        return try {
            Files.createDirectories(traceDir)
            Files.createDirectories(link.parent)
            val alreadyThere = Files.exists(link, LinkOption.NOFOLLOW_LINKS)
            if (alreadyThere) {
                logger.debug("Agent trace link already exists: {}", link)
                null
            } else {
                Files.createSymbolicLink(link, traceDir)
                logger.info("Linked agent trace dir for development: {} -> {}", link, traceDir)
                link
            }
        } catch (e: Exception) {
            logger.warn("Failed to link agent trace dir {} -> {}: {}", link, traceDir, e.message)
            null
        }
    }
}
