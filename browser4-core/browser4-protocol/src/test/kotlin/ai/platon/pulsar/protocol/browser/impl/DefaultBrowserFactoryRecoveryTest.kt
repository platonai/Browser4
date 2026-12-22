package ai.platon.pulsar.protocol.browser.impl

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/**
 * The launch-recovery decision of [DefaultBrowserFactory] rests entirely on what
 * `<userDataDir>/DevToolsActivePort` says, so the readers are tested on their own: adopting an
 * endpoint that this launch attempt did not publish would attach a session to an unrelated browser
 * that happens to own that port today.
 */
@Tag("Unit")
@Tag("Fast")
class DefaultBrowserFactoryRecoveryTest {

    private val dirs = mutableListOf<Path>()

    @AfterEach
    fun tearDown() {
        dirs.forEach { dir -> dir.toFile().deleteRecursively() }
        dirs.clear()
    }

    @Test
    @DisplayName("reads the port from the first line of DevToolsActivePort")
    fun readsPortFromFirstLine() {
        val userDataDir = tempDir()
        writePortFile(userDataDir, "9222\n/devtools/browser/6f2f0a3c-1d1b-4a5f-9a1e-2b3c4d5e6f70")

        assertEquals(9222, readPublishedDevToolsPort(userDataDir, publishedAfter = null))
    }

    @Test
    @DisplayName("builds the browser WebSocket URL from the published port and path")
    fun buildsWebSocketUrlFromPublishedEndpoint() {
        val userDataDir = tempDir()
        writePortFile(userDataDir, "9222\n/devtools/browser/6f2f0a3c-1d1b-4a5f-9a1e-2b3c4d5e6f70")

        val endpoint = readPublishedDevToolsEndpoint(userDataDir, publishedAfter = null)

        assertEquals(9222, endpoint?.port)
        assertEquals(
            "ws://127.0.0.1:9222/devtools/browser/6f2f0a3c-1d1b-4a5f-9a1e-2b3c4d5e6f70",
            endpoint?.webSocketUrl()
        )
    }

    @Test
    @DisplayName("has no WebSocket URL when the port file carries no browser path")
    fun hasNoWebSocketUrlWithoutBrowserPath() {
        val userDataDir = tempDir()
        writePortFile(userDataDir, "9222")

        val endpoint = readPublishedDevToolsEndpoint(userDataDir, publishedAfter = null)

        assertEquals(9222, endpoint?.port)
        assertNull(endpoint?.webSocketUrl())
    }

    @Test
    @DisplayName("returns null when the browser published no endpoint")
    fun returnsNullWithoutPortFile() {
        assertNull(readPublishedDevToolsPort(tempDir(), publishedAfter = null))
    }

    @Test
    @DisplayName("ignores a port file left behind by an earlier launch")
    fun ignoresPortFilePublishedBeforeTheAttempt() {
        val userDataDir = tempDir()
        val file = writePortFile(userDataDir, "9222")
        Files.setLastModifiedTime(file, FileTime.fromMillis(1_000L))

        assertEquals(9222, readPublishedDevToolsPort(userDataDir, publishedAfter = 500L))
        assertNull(
            readPublishedDevToolsPort(userDataDir, publishedAfter = 2_000L),
            "a port file older than the launch attempt must not be adopted"
        )
    }

    @Test
    @DisplayName("returns null for an unparsable or non-positive port")
    fun returnsNullForUnusableContent() {
        val notANumber = tempDir()
        writePortFile(notANumber, "Opening in existing browser session")
        assertNull(readPublishedDevToolsPort(notANumber, publishedAfter = null))

        val negative = tempDir()
        writePortFile(negative, "-1")
        assertNull(readPublishedDevToolsPort(negative, publishedAfter = null))

        assertNull(readPublishedDevToolsPort(tempDir(), publishedAfter = null), "no port file at all")
    }

    @Test
    @DisplayName("reports the publication time of DevToolsActivePort")
    fun reportsPublicationTime() {
        val userDataDir = tempDir()
        assertNull(devToolsActivePortModifiedTime(userDataDir), "no file yet")

        val file = writePortFile(userDataDir, "9222")
        Files.setLastModifiedTime(file, FileTime.fromMillis(1_500L))
        assertEquals(1_500L, devToolsActivePortModifiedTime(userDataDir))
    }

    private fun tempDir(): Path {
        val dir = Files.createTempDirectory("b4-devtools-active-port")
        dirs.add(dir)
        return dir.resolve("profile").also { Files.createDirectories(it) }
    }

    private fun writePortFile(userDataDir: Path, content: String): Path {
        val file = userDataDir.resolve("DevToolsActivePort")
        Files.writeString(file, content)
        return file
    }
}
