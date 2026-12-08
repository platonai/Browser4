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

import ai.platon.pulsar.agentic.model.ToolSpec
import ai.platon.pulsar.agentic.tools.builtin.AbstractToolExecutor
import ai.platon.pulsar.document.service.DocumentParseService
import ai.platon.pulsar.document.service.ParsedDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.reflect.KClass

/**
 * LLM agent tool executor for the `document` domain.
 *
 * Supported methods:
 * - `parse(path, maxChars?, outputPath?)` — extract text and metadata from a
 *   PDF, Word, Excel, PowerPoint, RTF or plain-text document.
 *
 * The executor is service-backed and needs no browser receiver: parsing a local
 * file or downloading a URL does not depend on the session's active page.
 */
open class DocumentToolExecutor(
    private val parseService: DocumentParseService,
) : AbstractToolExecutor() {

    override val domain: String = "document"

    override val receiverClass: KClass<*> = DocumentParseService::class

    override val requiresReceiver: Boolean = false

    init {
        toolSpec["parse"] = ToolSpec(
            domain = domain,
            method = "parse",
            arguments = listOf(
                ToolSpec.Arg(
                    "path", "String", null,
                    "Local file path, file: URL, or http(s) URL of the document."
                ),
                ToolSpec.Arg(
                    "maxChars", "Int?", "document.max-chars",
                    "Maximum characters of text to return; may lower, never raise, document.max-chars."
                ),
                ToolSpec.Arg(
                    "outputPath", "String?", "null",
                    "Optional file to write the extracted text to (UTF-8). Useful for long documents."
                ),
            ),
            returnType = "DocumentParseResult",
            description = "Extract plain text and metadata from a document (PDF, Word .doc/.docx, " +
                "Excel .xls/.xlsx, PowerPoint .ppt/.pptx, RTF, plain text). Accepts a local path, " +
                "a file: URL, or an http(s) URL. Content type is detected from the document itself, " +
                "not just the extension.",
            help = """
                document.parse(path)
                document.parse(path, maxChars: Int?)
                document.parse(path, outputPath: String?)

                Extracts text from a document with Apache Tika:
                - PDF: text layer + title/author/page count
                - Word: .doc (OLE2) and .docx (OOXML)
                - Excel: .xls and .xlsx
                - PowerPoint: .ppt and .pptx
                - RTF, plain text, CSV, and other formats supported by the bundled Tika parsers

                Sources:
                - /absolute/or/relative/file.pdf
                - file:///absolute/path/file.docx
                - https://example.com/report.pdf (streamed to a temp file, then parsed)

                Limits:
                - document.max-bytes (default 50 MB) caps both local files and downloads
                - document.max-chars (default 50000) caps extracted text; maxChars may only lower it
                - document.timeout.seconds bounds remote downloads

                Scanned PDFs without a text layer produce empty/partial text; those need OCR.

                Returns a DocumentParseResult with:
                - source: the path or URL that was parsed
                - contentType: MIME type detected by Tika
                - title, author, language: document metadata when present
                - pageCount, wordCount: when the format reports them
                - text: extracted plain text
                - charCount: length of text
                - truncated: true when the document holds more text than maxChars
                - outputPath: file written when outputPath was given
                - metadata: curated metadata (Content-Type, title, creator, dates, ...)
                - durationMs: extraction time
            """.trimIndent()
        )
    }

    override suspend fun callFunctionOn(
        domain: String,
        functionName: String,
        args: Map<String, Any?>,
        receiver: Any,
    ): Any? {
        require(domain == this.domain) { "Unsupported domain: $domain" }

        return when (functionName) {
            "parse" -> {
                validateArgs(args, ALLOWED_ARGS, REQUIRED_ARGS, functionName)

                val source = paramString(args, "path", functionName)!!.trim()
                require(source.isNotEmpty()) { "'path' must not be blank" }

                val maxChars = paramInt(args, "maxChars", functionName, required = false)
                require(maxChars == null || maxChars > 0) {
                    "'maxChars' must be greater than 0 for $functionName | actual='${args["maxChars"]}'"
                }

                val outputPath = paramString(args, "outputPath", functionName, required = false)
                    ?.trim()?.takeIf { it.isNotEmpty() }

                val parsed = withContext(Dispatchers.IO) { parseService.parse(source, maxChars) }
                val savedPath = outputPath?.let {
                    withContext(Dispatchers.IO) { parseService.saveText(parsed.text, it) }
                }

                toPayload(parsed, savedPath)
            }

            else -> throw IllegalArgumentException(
                "Unsupported document method: $functionName. Supported: parse."
            )
        }
    }

    /** Build the MCP result payload for [parsed]. */
    protected fun toPayload(parsed: ParsedDocument, outputPath: Path? = null): Map<String, Any?> = mapOf(
        "source" to parsed.source,
        "contentType" to parsed.contentType,
        "title" to parsed.title,
        "author" to parsed.author,
        "language" to parsed.language,
        "pageCount" to parsed.pageCount,
        "wordCount" to parsed.wordCount,
        "charCount" to parsed.text.length,
        "truncated" to parsed.truncated,
        "text" to parsed.text,
        "outputPath" to outputPath?.toString(),
        "metadata" to parsed.metadata,
        "durationMs" to parsed.durationMillis,
    )

    companion object {
        private val ALLOWED_ARGS = setOf("path", "maxChars", "outputPath")
        private val REQUIRED_ARGS = setOf("path")
    }
}
