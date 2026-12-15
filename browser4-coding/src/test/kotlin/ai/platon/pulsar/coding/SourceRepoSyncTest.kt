package ai.platon.pulsar.coding

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * Controlled sync of workspace edits back to the source checkout a mirror workspace points at.
 */
class SourceRepoSyncTest {

    @TempDir
    lateinit var tempDir: Path

    private fun repoFixture(modules: List<String> = listOf("browser4-coding", "browser4-rest")): Path {
        val repo = Files.createDirectories(tempDir.resolve("repo"))
        Files.writeString(repo.resolve("ROOT.md"), "# Browser4\n")
        Files.writeString(
            repo.resolve("pom.xml"),
            "<project><modules>\n" +
                modules.joinToString("\n") { "  <module>$it</module>" } +
                "\n</modules></project>\n",
        )
        for (module in modules) {
            val dir = Files.createDirectories(repo.resolve(module))
            Files.writeString(dir.resolve("pom.xml"), "<project><artifactId>$module</artifactId></project>")
        }
        return repo
    }

    /** A mirror workspace: modules are links into [repo]; root files start as local copies. */
    private fun mirrorWorkspace(repo: Path): Path {
        val ws = Files.createDirectories(tempDir.resolve("workspace"))
        Files.writeString(ws.resolve("ROOT.md"), "# Browser4\n")
        Files.writeString(ws.resolve("pom.xml"), "<project/>")
        WorkspaceMirror.ensure(ws, repo)
        return ws
    }

    @Test
    @DisplayName("dry-run plan finds the new/updated root files and never touches the checkout")
    fun plansCreateAndUpdate() {
        val repo = repoFixture()
        val ws = mirrorWorkspace(repo)
        Files.writeString(ws.resolve("AGENTS.md"), "agent rules\n")
        Files.writeString(ws.resolve("ROOT.md"), "# Browser4\nupdated\n")

        val src = SourceRepoSync.resolveSourceRepo(ws)
        assertNotNull(src, "mirror manifest must resolve the source checkout")
        val plan = SourceRepoSync.plan(ws, src!!, listOf("AGENTS.md", "ROOT.md"))

        assertEquals(SourceRepoSync.Kind.CREATE, plan.entries.single { it.path == "AGENTS.md" }.kind)
        assertEquals(SourceRepoSync.Kind.UPDATE, plan.entries.single { it.path == "ROOT.md" }.kind)
        assertTrue(plan.rejected.isEmpty(), "rejected: ${plan.rejected}")
        // Planning alone changes nothing in the checkout.
        assertFalse(Files.exists(repo.resolve("AGENTS.md")))
        assertEquals("# Browser4\n", Files.readString(repo.resolve("ROOT.md")))
    }

    @Test
    @DisplayName("apply copies pending files into the source checkout and is idempotent")
    fun applyCopiesAndBecomesUnchanged() {
        val repo = repoFixture()
        val ws = mirrorWorkspace(repo)
        Files.writeString(ws.resolve("AGENTS.md"), "agent rules\n")
        Files.createDirectories(ws.resolve("docs"))
        Files.writeString(ws.resolve("docs/note.md"), "note\n")

        val plan = SourceRepoSync.plan(ws, repo, listOf("AGENTS.md", "docs"))
        val applied = SourceRepoSync.apply(plan)
        assertTrue(applied.ok, "failures: ${applied.failures}")
        assertEquals(setOf("AGENTS.md", "docs/note.md"), applied.copied.toSet())
        assertEquals("agent rules\n", Files.readString(repo.resolve("AGENTS.md")))
        assertEquals("note\n", Files.readString(repo.resolve("docs/note.md")))

        val second = SourceRepoSync.plan(ws, repo, listOf("AGENTS.md", "docs"))
        assertTrue(second.isEmpty, "second pass must be a no-op: ${second.pending}")
    }

    @Test
    @DisplayName("linked module directories are skipped — edits there already live in the checkout")
    fun skipsLinkedModules() {
        val repo = repoFixture()
        val ws = mirrorWorkspace(repo)
        Files.writeString(repo.resolve("browser4-coding").resolve("New.kt"), "class New")

        val plan = SourceRepoSync.plan(ws, repo, listOf("browser4-coding/New.kt"))
        assertTrue(plan.isEmpty)
        assertEquals(SourceRepoSync.Kind.SKIP, plan.entries.single().kind)
    }

    @Test
    @DisplayName("scratch, build output and workspace-escaping paths are rejected")
    fun rejectsExcludedAndEscapingPaths() {
        val repo = repoFixture()
        val ws = mirrorWorkspace(repo)
        Files.createDirectories(ws.resolve(".b4scratch"))
        Files.writeString(ws.resolve(".b4scratch/tmp.js"), "1")
        Files.createDirectories(ws.resolve("browser4-coding/target"))
        Files.writeString(ws.resolve("browser4-coding/target/x.txt"), "1")

        val plan = SourceRepoSync.plan(ws, repo, listOf(".b4scratch/tmp.js", "../outside.txt"))
        assertTrue(plan.pending.isEmpty(), "nothing may be pending: ${plan.pending}")
        assertTrue(plan.rejected.any { it.startsWith(".b4scratch/tmp.js") }, "rejected: ${plan.rejected}")
        assertTrue(plan.rejected.any { it.startsWith("../outside.txt") }, "rejected: ${plan.rejected}")
        assertFalse(Files.exists(repo.resolve(".b4scratch/tmp.js")))
    }

    @Test
    @DisplayName("includeDeleted proposes deletions for files removed from the workspace")
    fun scansDeletions() {
        val repo = repoFixture()
        val ws = mirrorWorkspace(repo)
        // docs is a real directory (not a mirrored link), absent from the workspace.
        Files.createDirectories(repo.resolve("docs"))
        Files.writeString(repo.resolve("docs/old.md"), "old\n")
        Files.createDirectories(ws.resolve("docs"))

        val plan = SourceRepoSync.plan(ws, repo, listOf("docs"), includeDeleted = true)
        val delete = plan.entries.singleOrNull { it.path == "docs/old.md" }
        assertNotNull(delete, "expected a delete entry: ${plan.entries}")
        assertEquals(SourceRepoSync.Kind.DELETE, delete!!.kind)

        val applied = SourceRepoSync.apply(plan)
        assertTrue(applied.ok, "failures: ${applied.failures}")
        assertFalse(Files.exists(repo.resolve("docs/old.md")))
    }

    @Test
    @DisplayName("commit stages exactly the synced paths and commits in the source checkout")
    fun commitStagesOnlySyncedPaths() {
        val repo = repoFixture()
        Files.createDirectories(repo.resolve(".git"))
        val calls = mutableListOf<List<String>>()
        val previous = SourceRepoSync.gitRunner
        try {
            SourceRepoSync.gitRunner = { _, args ->
                calls += args
                SourceRepoSync.GitOutcome(true, "ok")
            }
            val outcome = SourceRepoSync.commit(repo, listOf("AGENTS.md", "ROOT.md"), "sync")
            assertTrue(outcome.ok)
            assertEquals(listOf("add", "-A", "--", "AGENTS.md", "ROOT.md"), calls.first())
            assertTrue(calls.any { it.firstOrNull() == "commit" && it.contains("sync") }, "calls: $calls")
        } finally {
            SourceRepoSync.gitRunner = previous
        }
    }

    @Test
    @DisplayName("a workspace without a mirror manifest refuses to guess a destination")
    fun refusesWithoutManifest() {
        val plain = Files.createDirectories(tempDir.resolve("plain"))
        assertNull(SourceRepoSync.resolveSourceRepo(plain))
    }
}
