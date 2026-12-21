package ai.platon.pulsar.rest.api.support

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The console's "写出的文件" / "工作区" previews read the backend's disk, so the boundary is
 * the test that matters most: a path outside the task's workspace must be refused, not read.
 *
 * These are pure file-system tests — no backend, no browser — because the rules live in
 * [TaskFileBrowser] and the endpoints only supply the task's roots.
 * */
@Tag("Unit")
@Tag("Fast")
@DisplayName("task workspace browser")
class TaskFileBrowserTest {

    @TempDir
    lateinit var workspace: Path

    private fun write(relative: String, text: String): Path {
        val file = workspace.resolve(relative)
        file.parent?.let { Files.createDirectories(it) }
        Files.writeString(file, text)
        return file
    }

    @Test
    @DisplayName("the workspace listing puts directories first and stops at the workspace boundary")
    fun listingRootPutsDirectoriesFirst() {
        write("b.txt", "b")
        write("a.txt", "a")
        Files.createDirectories(workspace.resolve("data"))

        val listing = TaskFileBrowser.listing("t1", listOf(workspace), null)

        assertNull(listing.error)
        assertEquals(workspace.toString(), listing.path)
        assertNull(listing.parent, "the workspace is the boundary: there is no step above it")
        assertEquals(listOf("data", "a.txt", "b.txt"), listing.entries.map { it.name })
        assertTrue(listing.entries.first().dir)
        assertEquals(1L, listing.entries.last().bytes)
    }

    @Test
    @DisplayName("a workspace-relative path resolves inside the workspace, as filesChanged reports it")
    fun relativeFileResolvesInsideTheWorkspace() {
        write("data/prices.csv", "sku,price\n1,9.9\n")

        val content = TaskFileBrowser.content("t1", listOf(workspace), "data/prices.csv")

        assertNull(content.error)
        assertEquals(workspace.resolve("data/prices.csv").toString(), content.path)
        assertEquals(workspace.resolve("data").toString(), content.parent)
        assertEquals("sku,price\n1,9.9\n", content.text)
        assertFalse(content.binary)
        assertFalse(content.truncated)
    }

    @Test
    @DisplayName("a path outside the workspace is refused instead of being read")
    fun escapingPathIsRefused() {
        val outside = workspace.parent.resolve("outside-" + System.nanoTime() + ".txt")
        Files.writeString(outside, "top secret")
        try {
            val content = TaskFileBrowser.content("t1", listOf(workspace), "../" + outside.fileName)

            assertNotNull(content.error, "a path outside the workspace must not be served")
            assertNull(content.text)

            assertNotNull(TaskFileBrowser.listing("t1", listOf(workspace), "..").error)
        } finally {
            Files.deleteIfExists(outside)
        }
    }

    @Test
    @DisplayName("a preview is cut at maxBytes and says it was truncated")
    fun contentIsTruncatedAtTheLimit() {
        write("log.txt", "x".repeat(5_000))

        val content = TaskFileBrowser.content("t1", listOf(workspace), "log.txt", 1_024)

        assertEquals(5_000L, content.bytes)
        assertTrue(content.truncated)
        assertEquals(1_024, assertNotNull(content.text).length)
    }

    @Test
    @DisplayName("a binary file is reported as binary instead of rendered as text")
    fun binaryFileIsReported() {
        Files.write(workspace.resolve("image.png"), byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01))

        val content = TaskFileBrowser.content("t1", listOf(workspace), "image.png")

        assertNull(content.error)
        assertTrue(content.binary)
        assertNull(content.text)
    }

    @Test
    @DisplayName("a directory is not served as a file, a missing path is refused, and a missing workspace too")
    fun directoriesMissingPathsAndMissingWorkspacesAreRefused() {
        Files.createDirectories(workspace.resolve("data"))

        assertNotNull(TaskFileBrowser.content("t1", listOf(workspace), "data").error)
        assertNotNull(TaskFileBrowser.content("t1", listOf(workspace), "nope.txt").error)
        assertNotNull(TaskFileBrowser.content("t1", listOf(workspace), null).error)
        assertNotNull(TaskFileBrowser.listing("t1", emptyList(), null).error, "no workspace means nothing to list")
    }

    @Test
    @DisplayName("a UTF-8 BOM is dropped so the preview does not start with an invisible character")
    fun utf8BomIsDropped() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        Files.write(workspace.resolve("bom.txt"), bom + "hi".toByteArray(StandardCharsets.UTF_8))

        assertEquals("hi", TaskFileBrowser.content("t1", listOf(workspace), "bom.txt").text)
    }
}
