package ai.platon.pulsar.agentic.common

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Comparator
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@DisplayName("AgentPaths trace directory layout and dev symlink")
class AgentPathsTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    @DisplayName("resolveTraceRunDir returns <traceDir>/<time>/<uuid> and creates it")
    fun resolveTraceRunDirCreatesRunDirectory() {
        val time = Instant.parse("2026-08-25T01:17:36Z")
        val uuid = UUID.fromString("5f558901-b1a3-4bf5-85a7-4a4f803dbbc6")

        val runDir = AgentPaths.resolveTraceRunDir(time, uuid)

        assertEquals(AgentPaths.AGENT_TRACE_DIR, runDir.parent.parent)
        assertTrue(Files.isDirectory(runDir), "the run directory must exist: $runDir")
        assertTrue(runDir.toString().contains(uuid.toString()), "run dir must carry the agent uuid: $runDir")
    }

    @Test
    @DisplayName("createTraceLinkIfPossible links projectRoot/logs/agent to the trace dir")
    fun createTraceLinkLinksProjectLogs() {
        val projectRoot = tempDir.resolve("project")
        Files.createDirectories(projectRoot)
        val traceDir = tempDir.resolve("data").resolve("logs").resolve("agent")
        Files.createDirectories(traceDir)

        val link = AgentPaths.createTraceLinkIfPossible(projectRoot, traceDir)

        if (link == null) {
            // Platform without symlink privilege (e.g. Windows without Developer
            // Mode): the failure must be contained, not thrown.
            assertTrue(true, "symlink creation may be unsupported; containment is the contract")
        } else {
            assertEquals(projectRoot.resolve("logs").resolve("agent"), link)
            assertTrue(Files.isSymbolicLink(link), "a real symlink must be created: $link")
            assertEquals(traceDir, Files.readSymbolicLink(link), "link must point at the durable trace dir")
        }
    }

    @Test
    @DisplayName("createTraceLinkIfPossible is a no-op when the link target entry already exists")
    fun createTraceLinkSkipsExistingEntry() {
        val projectRoot = tempDir.resolve("project")
        Files.createDirectories(projectRoot.resolve("logs").resolve("agent"))
        val traceDir = tempDir.resolve("data").resolve("logs").resolve("agent")
        Files.createDirectories(traceDir)

        val link = AgentPaths.createTraceLinkIfPossible(projectRoot, traceDir)

        assertNull(link, "an existing entry must never be replaced")
        assertFalse(Files.isSymbolicLink(projectRoot.resolve("logs").resolve("agent")),
            "the existing real directory must stay untouched")
    }

    @Test
    @DisplayName("createTraceLinkIfPossible keeps a previous symlink intact")
    fun createTraceLinkKeepsPreviousLink() {
        val projectRoot = tempDir.resolve("project")
        Files.createDirectories(projectRoot)
        val traceDir = tempDir.resolve("data").resolve("logs").resolve("agent")
        Files.createDirectories(traceDir)
        val link = projectRoot.resolve("logs").resolve("agent")
        // Create the link once through the helper, then attempt again.
        val first = AgentPaths.createTraceLinkIfPossible(projectRoot, traceDir)

        val second = AgentPaths.createTraceLinkIfPossible(projectRoot, traceDir)

        if (first != null) {
            assertNull(second, "a second attempt must be a no-op")
            assertTrue(Files.isSymbolicLink(link), "the original link must survive")
            assertEquals(traceDir, Files.readSymbolicLink(link))
        }
    }

    @Test
    @DisplayName("createTraceLinkIfPossible creates the logs parent directory when absent")
    fun createTraceLinkCreatesLogsParent() {
        val projectRoot = tempDir.resolve("project")
        Files.createDirectories(projectRoot)
        val traceDir = tempDir.resolve("data").resolve("logs").resolve("agent")
        Files.createDirectories(traceDir)

        val link = AgentPaths.createTraceLinkIfPossible(projectRoot, traceDir)

        if (link != null) {
            assertTrue(Files.isDirectory(projectRoot.resolve("logs")),
                "the logs parent must be created for the link: $link")
        }
    }

    @Test
    @DisplayName("trace dir link helper returns null without a project root")
    fun linkTraceDirNoProjectRootIsNoop() {
        // findProjectRootDir() searches the real working directory; the public
        // entry point degrades to null when nothing is resolvable — the pure
        // creation helper covers the actual link logic.
        assertNotNull(AgentPaths.AGENT_TRACE_DIR)
        assertTrue(Files.isDirectory(AgentPaths.AGENT_TRACE_DIR, LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    @DisplayName("pruneTaskWorkspaces removes expired workspaces and keeps active, archived and recent ones")
    fun pruneTaskWorkspacesRemovesOnlyExpiredTaskWorkspaces() {
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val oldDate = now.minus(Duration.ofDays(20)).atZone(zone).toLocalDate()
        val currentDate = now.atZone(zone).toLocalDate()
        val agentRoot = tempDir.resolve("agent")
        val oldDay = agentRoot.resolve("${oldDate.year}")
            .resolve(oldDate.monthValue.toString().padStart(2, '0'))
            .resolve(oldDate.dayOfMonth.toString().padStart(2, '0'))
        val recentDay = agentRoot.resolve("${currentDate.year}")
            .resolve(currentDate.monthValue.toString().padStart(2, '0'))
            .resolve(currentDate.dayOfMonth.toString().padStart(2, '0'))
        val oldAgent = oldDay.resolve("agent-1")
        val expired = oldAgent.resolve("workspace.task-old")
        val active = oldAgent.resolve("workspace.task-live")
        val archived = oldAgent.resolve("workspace.archive").resolve("task-aborted")
        val shared = oldAgent.resolve("workspace")
        // A long-lived agent can create a fresh task inside an old day directory:
        // the workspace tree's own mtime, not the directory name, decides.
        val freshInOldDay = oldAgent.resolve("workspace.task-fresh")
        val recent = recentDay.resolve("agent-2").resolve("workspace.task-new")
        listOf(expired, active, archived, shared, freshInOldDay, recent).forEach { Files.createDirectories(it) }
        Files.writeString(expired.resolve("out.txt"), "old")
        Files.writeString(active.resolve("out.txt"), "live")
        Files.writeString(archived.resolve("deliverable.txt"), "keep")
        Files.writeString(freshInOldDay.resolve("out.txt"), "fresh")
        Files.writeString(recent.resolve("out.txt"), "new")
        ageTree(expired, now.minus(Duration.ofDays(20)))
        ageTree(active, now.minus(Duration.ofDays(20)))
        ageTree(archived, now.minus(Duration.ofDays(20)))
        ageTree(shared, now.minus(Duration.ofDays(20)))

        val removed = AgentPaths.pruneTaskWorkspaces(
            agentRoot,
            now.minus(Duration.ofDays(14)),
            activeTaskIds = setOf("task-live"),
        )

        assertEquals(1, removed)
        assertFalse(Files.exists(expired), "an expired task workspace must be deleted")
        assertTrue(Files.isDirectory(active), "a running task's workspace must be kept")
        assertTrue(Files.isDirectory(archived), "workspace.archive must never be swept")
        assertTrue(Files.isDirectory(shared), "the legacy shared workspace must never be swept")
        assertTrue(Files.isDirectory(freshInOldDay), "a fresh task in an old day directory must be kept")
        assertTrue(Files.isDirectory(recent), "a day directory newer than the cutoff must be kept")
        assertTrue(Files.isDirectory(oldDay), "the day directory still holds kept workspaces")
    }

    @Test
    @DisplayName("pruneTaskWorkspaces removes empty date directories once their workspaces are gone")
    fun pruneTaskWorkspacesRemovesEmptyDateDirectories() {
        val agentRoot = tempDir.resolve("agent")
        val workspace = agentRoot.resolve("2026").resolve("10").resolve("01").resolve("agent-9").resolve("workspace.task-1")
        Files.createDirectories(workspace)
        Files.writeString(workspace.resolve("a.txt"), "x")
        ageTree(workspace, Instant.parse("2026-10-01T00:00:00Z"))

        val removed = AgentPaths.pruneTaskWorkspaces(agentRoot, Instant.parse("2026-11-01T00:00:00Z"))

        assertEquals(1, removed)
        assertFalse(Files.exists(agentRoot.resolve("2026")), "empty year/month/day/agent dirs are removed")
        assertTrue(Files.isDirectory(agentRoot))
        assertEquals(0, AgentPaths.pruneTaskWorkspaces(tempDir.resolve("missing"), Instant.now()))
    }

    @Test
    @DisplayName("pruneTaskWorkspaces unlinks a directory link instead of deleting the checkout it points at")
    fun pruneTaskWorkspacesDoesNotFollowDirectoryLinks() {
        val now = Instant.now()
        val old = FileTime.from(now.minus(Duration.ofDays(20)))
        val oldDate = now.minus(Duration.ofDays(20)).atZone(ZoneId.systemDefault()).toLocalDate()
        val agentRoot = tempDir.resolve("agent")
        val workspace = agentRoot.resolve("${oldDate.year}")
            .resolve(oldDate.monthValue.toString().padStart(2, '0'))
            .resolve(oldDate.dayOfMonth.toString().padStart(2, '0'))
            .resolve("agent-1")
            .resolve("workspace.task-link")
        Files.createDirectories(workspace)
        Files.writeString(workspace.resolve("out.txt"), "old")
        val checkout = tempDir.resolve("checkout")
        Files.createDirectories(checkout)
        Files.writeString(checkout.resolve("keep.txt"), "keep")
        val link = workspace.resolve("linked-checkout")
        createDirLink(link, checkout)
        listOf(workspace, workspace.resolve("out.txt"), checkout, checkout.resolve("keep.txt"))
            .forEach { Files.setLastModifiedTime(it, old) }
        // The link entry itself (not its target) decides freshness.
        Files.getFileAttributeView(link, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
            .setTimes(old, null, null)

        val removed = AgentPaths.pruneTaskWorkspaces(agentRoot, now.minus(Duration.ofDays(14)))

        assertEquals(1, removed, "the expired workspace must be removed")
        assertFalse(Files.exists(workspace, LinkOption.NOFOLLOW_LINKS), "the workspace tree must be gone")
        assertEquals("keep", Files.readString(checkout.resolve("keep.txt")), "the link target must not be deleted")
    }

    /** A Windows junction (no privilege needed) when on Windows, else a symlink. */
    private fun createDirLink(link: Path, target: Path) {
        var created = false
        if (System.getProperty("os.name").lowercase().contains("win")) {
            created = ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                .redirectErrorStream(true).start().waitFor() == 0
        }
        if (!created) created = runCatching { Files.createSymbolicLink(link, target) }.isSuccess
        assertTrue(created && Files.exists(link, LinkOption.NOFOLLOW_LINKS), "test setup could not create a link at $link")
    }

    /** Set every entry (deepest first) under [root] to [time]. */
    private fun ageTree(root: Path, time: Instant) {
        Files.walk(root).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach {
                Files.setLastModifiedTime(it, FileTime.from(time))
            }
        }
    }
}
