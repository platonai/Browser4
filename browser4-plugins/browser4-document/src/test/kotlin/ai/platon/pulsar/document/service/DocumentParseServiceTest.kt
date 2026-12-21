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
package ai.platon.pulsar.document.service

import ai.platon.pulsar.document.config.DocumentConfig
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Tests for [DocumentParseService]: the real Tika parsers (PDF, Office, RTF,
 * text) are exercised against documents generated in a temp directory.
 */
class DocumentParseServiceTest {

    @TempDir
    lateinit var tempDir: Path

    private val service = DocumentParseService()

    @Test
    @DisplayName("parse() extracts text, content type and page count from a PDF")
    fun testParsePdf() {
        val file = tempDir.resolve("sample.pdf")
        writePdf(file, "Hello PDF document")

        val doc = service.parse(file.toString())

        assertEquals("application/pdf", doc.contentType)
        assertTrue(doc.text.contains("Hello PDF"), "text was: ${doc.text}")
        assertEquals(1, doc.pageCount)
        assertFalse(doc.truncated)
        assertTrue(doc.durationMillis >= 0)
    }

    @Test
    @DisplayName("parse() extracts text from DOCX through the Office parser")
    fun testParseDocx() {
        val file = tempDir.resolve("sample.docx")
        writeDocx(file, "Hello DOCX document")

        val doc = service.parse(file.toString())

        assertTrue(doc.contentType.contains("wordprocessingml"), "contentType was: ${doc.contentType}")
        assertTrue(doc.text.contains("Hello DOCX"), "text was: ${doc.text}")
        assertFalse(doc.truncated)
    }

    @Test
    @DisplayName("parse() extracts text from RTF (legacy Office parser path)")
    fun testParseRtf() {
        val file = tempDir.resolve("sample.rtf")
        Files.writeString(
            file,
            """{\rtf1\ansi\deff0 {\fonttbl {\f0 Times New Roman;}}\f0\fs24 Hello RTF document}""",
            StandardCharsets.US_ASCII
        )

        val doc = service.parse(file.toString())

        assertTrue(doc.text.contains("Hello RTF"), "text was: ${doc.text}")
    }

    @Test
    @DisplayName("parse() reads plain text through the text parser")
    fun testParsePlainText() {
        val file = tempDir.resolve("notes.txt")
        Files.writeString(file, "plain text document", StandardCharsets.UTF_8)

        val doc = service.parse(file.toString())

        assertEquals("text/plain", doc.contentType)
        assertEquals("plain text document", doc.text.trim())
    }

    @Test
    @DisplayName("parse() stops at maxChars and reports truncation")
    fun testTruncatesAtMaxChars() {
        val file = tempDir.resolve("long.txt")
        Files.writeString(file, "x".repeat(5_000), StandardCharsets.UTF_8)

        val doc = service.parse(file.toString(), maxChars = 100)

        assertTrue(doc.truncated, "the document holds more text than the cap")
        assertEquals(100, doc.text.length)
    }

    @Test
    @DisplayName("parse() never exceeds the configured hard cap")
    fun testMaxCharsCannotRaiseTheConfiguredCap() {
        val file = tempDir.resolve("long.txt")
        Files.writeString(file, "y".repeat(1_000), StandardCharsets.UTF_8)
        val capped = DocumentParseService(DocumentConfig(maxChars = 50))

        val doc = capped.parse(file.toString(), maxChars = 10_000)

        assertEquals(50, doc.text.length)
        assertTrue(doc.truncated)
    }

    @Test
    @DisplayName("parse() reports metadata for a PDF with a title")
    fun testPdfMetadata() {
        val file = tempDir.resolve("titled.pdf")
        writePdf(file, "Body text", title = "Quarterly Report")

        val doc = service.parse(file.toString())

        assertEquals("Quarterly Report", doc.title)
        assertEquals("Quarterly Report", doc.metadata["title"])
        assertNotNull(doc.metadata["Content-Type"])
    }

    @Test
    @DisplayName("parse() fails loudly for a missing file")
    fun testMissingFile() {
        val missing = tempDir.resolve("missing.pdf")
        val e = assertThrows<IllegalArgumentException> { service.parse(missing.toString()) }
        assertTrue(e.message!!.contains("not found"), e.message)
    }

    @Test
    @DisplayName("parse() fails loudly for a file above the size limit")
    fun testTooLargeFile() {
        val file = tempDir.resolve("big.txt")
        Files.writeString(file, "z".repeat(100), StandardCharsets.UTF_8)
        val small = DocumentParseService(DocumentConfig(maxBytes = 10))

        val e = assertThrows<IllegalArgumentException> { small.parse(file.toString()) }
        assertTrue(e.message!!.contains("too large"), e.message)
    }

    @Test
    @DisplayName("parse() accepts a file: URL")
    fun testFileUrl() {
        val file = tempDir.resolve("url.txt")
        Files.writeString(file, "file url content", StandardCharsets.UTF_8)

        val doc = service.parse(file.toUri().toString())

        assertTrue(doc.text.contains("file url content"), "text was: ${doc.text}")
    }

    @Test
    @DisplayName("saveText() writes UTF-8 and creates parent directories")
    fun testSaveText() {
        val target = tempDir.resolve("nested/dir/extracted.txt")

        val written = service.saveText("提取的文本", target.toString())

        assertEquals(target.toAbsolutePath().normalize(), written)
        assertEquals("提取的文本", Files.readString(written, StandardCharsets.UTF_8))
    }

    @Test
    @DisplayName("metadata view omits values the document does not carry")
    fun testMetadataViewHasNoBlankValues() {
        val file = tempDir.resolve("plain.txt")
        Files.writeString(file, "hello", StandardCharsets.UTF_8)

        val doc = service.parse(file.toString())

        assertTrue(doc.metadata.values.none { it.isBlank() }, doc.metadata.toString())
        assertNull(doc.title)
    }

    private fun writePdf(file: Path, text: String, title: String? = null) {
        PDDocument().use { document ->
            title?.let { document.documentInformation.title = it }
            val page = PDPage()
            document.addPage(page)
            PDPageContentStream(document, page).use { content ->
                content.beginText()
                content.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 12f)
                content.newLineAtOffset(72f, 700f)
                content.showText(text)
                content.endText()
            }
            document.save(file.toFile())
        }
    }

    private fun writeDocx(file: Path, text: String) {
        XWPFDocument().use { document ->
            document.createParagraph().createRun().setText(text)
            FileOutputStream(file.toFile()).use { document.write(it) }
        }
    }
}
