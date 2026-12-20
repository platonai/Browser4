package ai.platon.pulsar.coding

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

class WorkspaceScratchCleanupTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    @DisplayName("cleanupScratch removes .b4scratch and leaves deliverables untouched")
    fun removesScratchOnly() {
        val ws = Files.createDirectories(tempDir.resolve("workspace.task-1"))
        Files.writeString(ws.resolve("report.csv"), "a,b\n")
        val profile = Files.createDirectories(ws.resolve(".b4scratch/edge-profile/Default"))
        Files.writeString(profile.resolve("Cookies"), "x")
        Files.writeString(ws.resolve(".b4scratch/helper.py"), "print(1)\n")

        assertTrue(WorkspaceTaskLifecycle.cleanupScratch(ws))

        assertFalse(Files.exists(ws.resolve(".b4scratch"), LinkOption.NOFOLLOW_LINKS))
        assertTrue(Files.isRegularFile(ws.resolve("report.csv")), "deliverables must stay")
        assertFalse(WorkspaceTaskLifecycle.cleanupScratch(ws), "second call is a no-op")
    }

    @Test
    @DisplayName("cleanupScratch never follows a link to a checkout outside the scratch tree")
    fun doesNotFollowLinks() {
        val ws = Files.createDirectories(tempDir.resolve("workspace.task-2"))
        val outside = Files.createDirectories(tempDir.resolve("checkout"))
        Files.writeString(outside.resolve("keep.txt"), "keep")
        val scratch = Files.createDirectories(ws.resolve(".b4scratch"))
        val link = scratch.resolve("linked-checkout")
        createDirLink(link, outside)

        assertTrue(WorkspaceTaskLifecycle.cleanupScratch(ws))

        assertFalse(Files.exists(ws.resolve(".b4scratch"), LinkOption.NOFOLLOW_LINKS))
        assertEquals("keep", Files.readString(outside.resolve("keep.txt")), "link target must not be deleted")
    }

    @Test
    @DisplayName("a .b4scratch that is itself a link is unlinked without touching its target")
    fun scratchRootLinkIsNotFollowed() {
        val ws = Files.createDirectories(tempDir.resolve("workspace.task-3"))
        val outside = Files.createDirectories(tempDir.resolve("checkout"))
        Files.writeString(outside.resolve("keep.txt"), "keep")
        val scratch = ws.resolve(".b4scratch")
        createDirLink(scratch, outside)

        assertTrue(WorkspaceTaskLifecycle.cleanupScratch(ws))

        assertFalse(Files.exists(scratch, LinkOption.NOFOLLOW_LINKS), "the link entry itself is removed")
        assertTrue(Files.isRegularFile(outside.resolve("keep.txt")), "the link target must survive")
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
}
