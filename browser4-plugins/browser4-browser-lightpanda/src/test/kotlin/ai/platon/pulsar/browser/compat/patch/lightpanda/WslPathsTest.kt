package ai.platon.pulsar.browser.compat.patch.lightpanda

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class WslPathsTest {
    @Test
    @DisplayName("windows absolute paths map to their /mnt drive path")
    fun windowsPathsMapToWsl() {
        assertEquals("/mnt/c/Users/me/upload.txt", WslPaths.toWslPath("""C:\Users\me\upload.txt"""))
        assertEquals("/mnt/c/Users/me/upload.txt", WslPaths.toWslPath("""c:/Users/me/upload.txt"""))
        assertEquals("/mnt/d/tmp/upload.txt", WslPaths.toWslPath("D:/tmp/upload.txt"))
        assertEquals("/mnt/e/", WslPaths.toWslPath("""E:\"""))
        assertEquals("/mnt/c/", WslPaths.toWslPath("C:/"))
        assertEquals("/mnt/d/tmp/upload.txt", WslPaths.toWslPath("""\\?\D:\tmp\upload.txt"""))
        assertEquals("/mnt/d/tmp/upload.txt", WslPaths.toWslPath("//?/D:/tmp/upload.txt"))
        assertNull(WslPaths.toWslPath("/mnt/c/Users/me/upload.txt"))
        assertNull(WslPaths.toWslPath("upload.txt"))
        assertNull(WslPaths.toWslPath("C:upload.txt"))
        assertNull(WslPaths.toWslPath("""\\server\share\upload.txt"""))
        assertNull(WslPaths.toWslPath("""\\?\UNC\server\share\upload.txt"""))
    }

    @Test
    @DisplayName("DOM.setFileInputFiles files are rewritten and other fields are preserved")
    fun fileInputFilesAreRewritten() {
        val raw = """{"id":7,"sessionId":"SID-1","method":"DOM.setFileInputFiles",""" +
            """"params":{"files":["C:\\Users\\me\\a.txt","/mnt/c/already.txt","D:/tmp/b.txt"],"nodeId":12}}"""

        val rewritten = WslPaths.rewriteFileInputPaths(raw)

        assertTrue(rewritten.contains(""""/mnt/c/Users/me/a.txt""""), rewritten)
        assertTrue(rewritten.contains(""""/mnt/c/already.txt""""), rewritten)
        assertTrue(rewritten.contains(""""/mnt/d/tmp/b.txt""""), rewritten)
        assertTrue(rewritten.contains(""""nodeId":12"""), rewritten)
        assertTrue(rewritten.contains(""""sessionId":"SID-1""""), rewritten)
        assertFalse(rewritten.contains("""Users\\me"""), rewritten)
        assertFalse(rewritten.contains("""D:/tmp"""), rewritten)
    }

    @Test
    @DisplayName("other commands and already POSIX paths pass through untouched")
    fun otherCommandsPassThrough() {
        val other = """{"id":8,"method":"Runtime.evaluate","params":{"expression":"C:\\\\tmp\\\\x"}}"""
        assertEquals(other, WslPaths.rewriteFileInputPaths(other))

        val posix = """{"id":9,"method":"DOM.setFileInputFiles","params":{"files":["/mnt/c/a.txt"],"nodeId":1}}"""
        assertEquals(posix, WslPaths.rewriteFileInputPaths(posix))

        val missingFiles = """{"id":10,"method":"DOM.setFileInputFiles","params":{"nodeId":1}}"""
        assertEquals(missingFiles, WslPaths.rewriteFileInputPaths(missingFiles))

        val notArray = """{"id":11,"method":"DOM.setFileInputFiles","params":{"files":"C:\\a.txt"}}"""
        assertEquals(notArray, WslPaths.rewriteFileInputPaths(notArray))

        assertEquals("not json", WslPaths.rewriteFileInputPaths("not json"))
    }

    @Test
    @DisplayName("non-string entries in the files array are preserved")
    fun nonStringEntriesArePreserved() {
        val raw = """{"id":12,"method":"DOM.setFileInputFiles","params":{"files":["C:\\a.txt",5,"\\\\?\\D:\\b.txt"],"nodeId":3}}"""

        val rewritten = WslPaths.rewriteFileInputPaths(raw)

        assertTrue(rewritten.contains(""""files":["/mnt/c/a.txt",5,"/mnt/d/b.txt"]"""), rewritten)
        assertTrue(rewritten.contains(""""nodeId":3"""), rewritten)
    }
}
