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

import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.document.config.DocumentConfig
import org.apache.tika.config.TikaConfig
import org.apache.tika.exception.WriteLimitReachedException
import org.apache.tika.metadata.HttpHeaders
import org.apache.tika.metadata.Metadata
import org.apache.tika.metadata.Office
import org.apache.tika.metadata.PagedText
import org.apache.tika.metadata.TikaCoreProperties
import org.apache.tika.parser.AutoDetectParser
import org.apache.tika.parser.ParseContext
import org.apache.tika.parser.Parser
import org.apache.tika.sax.BodyContentHandler
import org.xml.sax.SAXException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Extracted text and metadata of one document.
 *
 * @property source the path or URL the call was made with.
 * @property contentType MIME type detected by Tika.
 * @property title document title, when the format carries one.
 * @property author document author/creator, when available.
 * @property language detected language, when available.
 * @property pageCount page count for paged formats (PDF, Word, ...).
 * @property wordCount word count for office formats.
 * @property text extracted plain text, capped at the requested character limit.
 * @property truncated true when the document produced more text than [text] holds.
 * @property metadata curated document metadata (empty values omitted).
 * @property durationMillis wall-clock extraction time.
 */
data class ParsedDocument(
    val source: String,
    val contentType: String,
    val title: String?,
    val author: String?,
    val language: String?,
    val pageCount: Int?,
    val wordCount: Int?,
    val text: String,
    val truncated: Boolean,
    val metadata: Map<String, String>,
    val durationMillis: Long,
)

/**
 * Extracts plain text and metadata from PDF, Word, Excel, PowerPoint, RTF,
 * plain-text and other documents using Apache Tika.
 *
 * The parser modules live in this plugin's JAR ([AutoDetectParser] discovers
 * them through `META-INF/services`), so `tika-core` alone on the host classpath
 * is enough at runtime.
 *
 * Local paths, `file:` URLs and `http(s)` URLs are accepted. Remote documents
 * are streamed to a temporary file with both a declared-length check and a
 * bounded copy, so a server that lies about `Content-Length` cannot exceed
 * [DocumentConfig.maxBytes].
 */
open class DocumentParseService(
    private val config: DocumentConfig = DocumentConfig(),
) {
    private val logger = getLogger(DocumentParseService::class)

    /**
     * `AutoDetectParser()` (no-arg) resolves its parsers from Tika's *default*
     * configuration, which is built from the loader that loads `tika-core` —
     * the host loader. The PDF/Office/text parsers of this plugin live in a
     * child loader, so the no-arg constructor would silently resolve to
     * `EmptyParser` and return zero text. Passing this plugin's own loader to
     * `TikaConfig` makes Tika discover the shaded `META-INF/services` entries.
     */
    private val parser: Parser = try {
        AutoDetectParser(TikaConfig(DocumentParseService::class.java.classLoader))
    } catch (e: Exception) {
        throw IllegalStateException("Failed to initialize the Tika document parser: ${e.message}", e)
    }

    private val parseContext = ParseContext()

    /**
     * Parse [source] into text.
     *
     * @param source local path, `file:` URL, or `http(s)` URL.
     * @param maxChars character cap for this call; it may lower but never raise
     *   [DocumentConfig.maxChars].
     * @throws IllegalArgumentException when the document is missing, too large,
     *   unreachable, or cannot be parsed.
     */
    fun parse(source: String, maxChars: Int? = null): ParsedDocument {
        require(source.isNotBlank()) { "A document path or http(s) URL is required" }

        val limit = (maxChars ?: config.maxChars).coerceIn(1, config.maxChars)
        val startedAt = System.currentTimeMillis()
        var downloaded: Path? = null

        try {
            val path = when {
                isHttpUrl(source) -> download(source).also { downloaded = it }
                source.startsWith("file:", ignoreCase = true) -> Path.of(URI(source))
                else -> Path.of(source)
            }

            validate(path)

            val metadata = Metadata().apply {
                // Extension hint: helps detection for documents whose magic bytes
                // are ambiguous (e.g. plain text), without overriding real sniffing.
                set(TikaCoreProperties.RESOURCE_NAME_KEY, path.fileName.toString())
            }
            val handler = BodyContentHandler(limit)
            var truncated = false

            try {
                Files.newInputStream(path).buffered().use { input ->
                    parser.parse(input, handler, metadata, parseContext)
                }
            } catch (e: SAXException) {
                // The handler stops writing at the limit; everything before it is
                // valid. Any other SAX failure is a real parse error.
                if (e is WriteLimitReachedException || e.cause is WriteLimitReachedException) {
                    truncated = true
                } else {
                    throw IllegalArgumentException("Failed to parse '$source': ${e.message}", e)
                }
            } catch (e: Exception) {
                throw IllegalArgumentException("Failed to parse '$source': ${e.message}", e)
            }

            if (metadata.get(TikaCoreProperties.WRITE_LIMIT_REACHED).toBoolean()) {
                truncated = true
            }

            val text = handler.toString()
            val contentType = metadata.get(HttpHeaders.CONTENT_TYPE)
                ?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() }
                ?: "application/octet-stream"

            return ParsedDocument(
                source = source,
                contentType = contentType,
                title = metadata.get(TikaCoreProperties.TITLE)?.takeIf { it.isNotBlank() },
                author = metadata.get(TikaCoreProperties.CREATOR)?.takeIf { it.isNotBlank() },
                language = metadata.get(TikaCoreProperties.TIKA_DETECTED_LANGUAGE)
                    ?.takeIf { it.isNotBlank() },
                pageCount = metadata.getInt(PagedText.N_PAGES) ?: metadata.getInt(Office.PAGE_COUNT),
                wordCount = metadata.getInt(Office.WORD_COUNT),
                text = text,
                truncated = truncated,
                metadata = metadataView(metadata),
                durationMillis = System.currentTimeMillis() - startedAt,
            )
        } finally {
            downloaded?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    /**
     * Write extracted [text] to [outputPath] as UTF-8, creating parent
     * directories as needed.
     *
     * @return the absolute, normalized path written.
     */
    fun saveText(text: String, outputPath: String): Path {
        require(outputPath.isNotBlank()) { "outputPath must not be blank" }
        val target = Path.of(outputPath).toAbsolutePath().normalize()
        target.parent?.let { Files.createDirectories(it) }
        Files.writeString(target, text, StandardCharsets.UTF_8)
        return target
    }

    private fun validate(path: Path) {
        require(Files.exists(path)) { "Document not found: ${path.toAbsolutePath()}" }
        require(Files.isRegularFile(path)) { "Not a regular file: ${path.toAbsolutePath()}" }
        val size = Files.size(path)
        require(size <= config.maxBytes) {
            "Document is too large: $size bytes exceeds the ${config.maxBytes} byte limit " +
                "(raise document.max-bytes to parse it)"
        }
    }

    private fun isHttpUrl(source: String): Boolean {
        val lower = source.lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    private fun download(url: String): Path {
        val timeoutMillis = (config.timeoutSeconds * 1000).toInt().coerceAtLeast(1_000)
        val connection = URI(url).toURL().openConnection().apply {
            connectTimeout = timeoutMillis
            readTimeout = timeoutMillis
            setRequestProperty("User-Agent", "Browser4-Document/1.0")
        }
        if (connection is HttpURLConnection) {
            connection.instanceFollowRedirects = true
        }

        val declaredLength = connection.contentLengthLong
        require(declaredLength <= 0 || declaredLength <= config.maxBytes) {
            "Remote document is too large: $declaredLength bytes exceeds the ${config.maxBytes} " +
                "byte limit (raise document.max-bytes to parse it)"
        }

        val temp = Files.createTempFile("browser4-document-", suffixOf(url))
        try {
            connection.getInputStream().use { input ->
                Files.newOutputStream(temp).use { output ->
                    copyBounded(input, output)
                }
            }
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(temp) }
            throw IllegalArgumentException("Failed to download '$url': ${e.message}", e)
        }
        logger.debug("Downloaded {} into {} ({} bytes)", url, temp, Files.size(temp))
        return temp
    }

    private fun copyBounded(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            require(total <= config.maxBytes) {
                "Remote document exceeds the ${config.maxBytes} byte limit (raise document.max-bytes to parse it)"
            }
            output.write(buffer, 0, read)
        }
    }

    /** The URL's extension when it looks like a safe suffix, otherwise "". */
    private fun suffixOf(url: String): String {
        val name = runCatching { URI(url).path }.getOrNull().orEmpty().substringAfterLast('/')
        val extension = name.substringAfterLast('.', "")
        return if (extension.length in 1..8 && extension.all { it.isLetterOrDigit() }) ".$extension" else ""
    }

    private fun metadataView(metadata: Metadata): Map<String, String> {
        val view = linkedMapOf<String, String>()
        fun put(key: String, value: String?) {
            value?.takeIf { it.isNotBlank() }?.let { view[key] = it }
        }

        put("Content-Type", metadata.get(HttpHeaders.CONTENT_TYPE)?.substringBefore(';')?.trim())
        put("title", metadata.get(TikaCoreProperties.TITLE))
        put("creator", metadata.get(TikaCoreProperties.CREATOR))
        put("creatorTool", metadata.get(TikaCoreProperties.CREATOR_TOOL))
        put("created", metadata.get(TikaCoreProperties.CREATED))
        put("modified", metadata.get(TikaCoreProperties.MODIFIED))
        put("subject", metadata.get(TikaCoreProperties.SUBJECT))
        put("description", metadata.get(TikaCoreProperties.DESCRIPTION))
        put("language", metadata.get(TikaCoreProperties.TIKA_DETECTED_LANGUAGE))
        put("pageCount", (metadata.getInt(PagedText.N_PAGES) ?: metadata.getInt(Office.PAGE_COUNT))?.toString())
        put("wordCount", metadata.getInt(Office.WORD_COUNT)?.toString())

        return view
    }
}
