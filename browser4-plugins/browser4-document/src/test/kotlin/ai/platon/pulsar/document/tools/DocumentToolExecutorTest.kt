/**
 * Copyright (c) Vincent Zhang, iVincent.zhang@gmail.com, Platon.AI.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package ai.platon.pulsar.document.tools

import ai.platon.pulsar.document.service.DocumentParseService
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Tests for [DocumentToolExecutor]: the tool spec and the `document.parse`
 * argument contract.
 */
class DocumentToolExecutorTest {

    @TempDir
    lateinit var tempDir: Path

    private val executor = DocumentToolExecutor(DocumentParseService())

    @Test
    @DisplayName("the executor is service-backed and declares the document domain")
    fun testExecutorIdentity() {
        assertEquals("document", executor.domain)
        assertEquals(DocumentParseService::class, executor.receiverClass)
        assertFalse(executor.requiresReceiver)
        assertTrue(executor.getToolSpecs().containsKey("parse"))
    }

    @Test
    @DisplayName("the parse spec documents path, maxChars and outputPath")
    fun testToolSpecArguments() {
        val spec = executor.getToolSpecs().getValue("parse")

        assertEquals(listOf("path", "maxChars", "outputPath"), spec.arguments.map { it.name })
        assertNotNull(spec.description)
        spec.arguments.forEach { assertNotNull(it.description, "argument ${it.name} must be documented") }
    }

    @Test
    @DisplayName("document.parse returns the text and document metadata")
    fun testParsePayload() = runBlocking {
        val file = tempDir.resolve("note.txt")
        Files.writeString(file, "tool executor text", StandardCharsets.UTF_8)

        val payload = executor.callFunctionOn(
            "document", "parse", mapOf("path" to file.toString()), Any()
        ) as Map<*, *>

        assertEquals("text/plain", payload["contentType"])
        val text = payload["text"] as String
        assertEquals("tool executor text", text.trim())
        assertEquals(text.length, payload["charCount"])
        assertEquals(false, payload["truncated"])
        assertEquals(null, payload["outputPath"])
    }

    @Test
    @DisplayName("document.parse writes extracted text when outputPath is given")
    fun testParseWritesOutputFile() = runBlocking {
        val file = tempDir.resolve("note.txt")
        Files.writeString(file, "saved text", StandardCharsets.UTF_8)
        val output = tempDir.resolve("out/extracted.txt")

        val payload = executor.callFunctionOn(
            "document", "parse",
            mapOf("path" to file.toString(), "outputPath" to output.toString()),
            Any()
        ) as Map<*, *>

        assertEquals(output.toAbsolutePath().normalize().toString(), payload["outputPath"])
        assertEquals("saved text", Files.readString(output, StandardCharsets.UTF_8).trim())
    }

    @Test
    @DisplayName("document.parse rejects a missing path")
    fun testMissingPathArgument() {
        val e = assertThrows<IllegalArgumentException> {
            runBlocking { executor.callFunctionOn("document", "parse", emptyMap(), Any()) }
        }
        assertTrue(e.message!!.contains("path"), e.message)
    }

    @Test
    @DisplayName("document.parse rejects unknown arguments")
    fun testUnknownArgument() {
        val e = assertThrows<IllegalArgumentException> {
            runBlocking {
                executor.callFunctionOn(
                    "document", "parse", mapOf("path" to "a.txt", "pages" to "1-2"), Any()
                )
            }
        }
        assertTrue(e.message!!.contains("pages"), e.message)
    }

    @Test
    @DisplayName("document.parse rejects a non-positive maxChars")
    fun testNonPositiveMaxChars() {
        val e = assertThrows<IllegalArgumentException> {
            runBlocking {
                executor.callFunctionOn("document", "parse", mapOf("path" to "a.txt", "maxChars" to 0), Any())
            }
        }
        assertTrue(e.message!!.contains("maxChars"), e.message)
    }

    @Test
    @DisplayName("an unsupported method names the supported one")
    fun testUnsupportedMethod() {
        val e = assertThrows<IllegalArgumentException> {
            runBlocking { executor.callFunctionOn("document", "convert", emptyMap(), Any()) }
        }
        assertTrue(e.message!!.contains("parse"), e.message)
    }
}
