package ai.platon.pulsar.agent.tool

import ai.platon.browser4.common.model.BoxContract
import ai.platon.browser4.common.model.BoxSpace
import ai.platon.pulsar.agentic.model.ToolExample
import ai.platon.pulsar.agentic.model.ToolSpec
import ai.platon.pulsar.agentic.tools.advanced.crawl.ScrapeRequest
import ai.platon.pulsar.agentic.tools.advanced.crawl.common.ScrapeAPIUtils
import ai.platon.pulsar.agentic.tools.builtin.AbstractToolExecutor
import ai.platon.pulsar.agentic.tools.specs.ToolResultSchemas
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import ai.platon.pulsar.common.sql.SQLTemplate
import ai.platon.pulsar.dom.FeaturedDocument
import ai.platon.pulsar.dom.select.PowerQueryParser
import ai.platon.pulsar.persist.WebPage
import ai.platon.pulsar.rest.api.service.ScrapeService
import ai.platon.pulsar.rest.mcp.controller.*
import ai.platon.pulsar.rest.session.PulsarSessionManager
import ai.platon.pulsar.skeleton.workflow.parse.html.PageSummaryAlgorithmRegistry
import ai.platon.pulsar.skeleton.workflow.parse.html.PageSummaryIndexService
import ai.platon.pulsar.skeleton.workflow.parse.html.PageSummaryInput
import ai.platon.pulsar.skeleton.workflow.parse.html.ReadabilityExtractor
import ai.platon.pulsar.skeleton.workflow.parse.html.ReadabilityResult
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import ai.platon.pulsar.rest.session.ManagedSession
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import kotlin.reflect.KClass

/**
 * Tool executor that exposes DOM/HTML snapshot operations as MCP tools.
 *
 * Domain: `html_snapshot`
 *
 * ## The contract: a fresh snapshot of the active page, then the operation
 *
 * This family is about the page the session is *showing*, so no command trusts an older copy of
 * it: a command first **captures** the active tab — serializing the document the tab already
 * shows, without navigating — and then operates on that snapshot.
 *
 *  - `capture` *returns* the snapshot: page metadata (url, href, title, size, timestamps,
 *    interactive elements, link groups).
 *  - every read (`get`, `get all`, `export`, `summary`, `inspect`, `readability`, `query`)
 *    *consumes* it, so a read sees the tab as it is right now — form submissions, SPA updates,
 *    `eval` mutations, login state — with no separate capture step.
 *
 * ## `expires`: how old a stored snapshot may be before a read replaces it
 *
 * Every read takes an `expires` duration (default `0`, i.e. [DEFAULT_EXPIRES]) with the
 * `LoadOptions.expires` meaning: the maximum age of a stored snapshot the read is allowed to serve.
 *
 *  - `expires = 0s` (the default) — no stored copy is ever reused, because every stored copy is
 *    already older than 0: the read captures the live page, exactly as it always has.
 *  - `expires = 1d` — the stored snapshot of the **active page** is served when it is younger than
 *    a day *and the tab is not touched at all*; the read then answers from the previous snapshot
 *    version.  When the store has nothing, or its copy is older than the window, the read captures
 *    the live page as usual — the same "expired → fetch" rule the load pipeline applies.
 *
 * A read of a **url the tab does not show** is unaffected: that target is already store-first (and
 * otherwise read-only loaded), because a url the tab does not show cannot be captured — so an
 * offline corpus query keeps answering from the store with no browser at all.
 *
 * Two consequences, and both are deliberate:
 *
 *  1. A read of the active page also archives it, under the tab's **own** normalized url, with
 *     [MUST_WRITE_OPTION] semantics (it overwrites the stored copy — the flag is a *cache* flag,
 *     not a reload; see its KDoc).
 *  2. A read **never files a document under a url the caller passed.**  A url the tab does not
 *     show cannot be captured (a capture labels the document with the *tab's own* url), so such a
 *     target keeps the read-only path: the stored copy of that url, or an independent read-only
 *     load when the store has nothing — fetched on the shared scrape session, never on the
 *     session's own tab, so a read of another url cannot move the page out from under the caller.
 *     This is the trap the family used to fall into: the read fallback captured the live tab *and
 *     labelled it with the requested url*, so `readability <other-url>` returned the current page
 *     as if it were `<other-url>` and poisoned that url's store row.
 *
 * The url/href invariant holds throughout: the *normalized url* is the store identity, and the
 * *original href* travels beside it as the browser-facing address.
 *
 * ## Methods
 *
 * - `capture(sessionId)` — Serialize the live tab's document, persist it, and return metadata
 * - `scrape(sessionId, field, selector?, attrName?)` — Extract text/textcontent/html/outerhtml/attr from a single element
 * - `scrape_all(sessionId, field, selector?, attrName?, offset?, limit?, includeMeta?)` — Extract from all matching
 *   elements (with `includeMeta`, the answer also carries the total match count the slice was taken from)
 * - `query(sessionId?, sql, url?)` — Execute an X-SQL query against the active page, or against a stored url
 * - `export(sessionId)` — Export the full HTML of the current page
 * - `summary(sessionId, algorithm?)` — Generate a page summary (built-in WPSI YAML by default; plugin algorithms selectable)
 * - `algorithms(sessionId?)` — List available summary algorithm ids (no session required)
 * - `inspect(sessionId, selector?, max?, depth?)` — Inspect the HTML snapshot for selector suggestions
 * - `readability(sessionId, url?)` — Extract the readable article text of the active page, or of a stored url
 */
class HTMLSnapshotToolExecutor(
    private val sessionManager: PulsarSessionManager,
    private val scrapeService: ScrapeService? = null,
) : AbstractToolExecutor() {

    private val logger = LoggerFactory.getLogger(HTMLSnapshotToolExecutor::class.java)

    /**
     * Resolve the ManagedSession from either the receiver (passed by
     * [dispatchToCustomExecutor] from the controller's sessionManager)
     * or by looking it up via the injected sessionManager.
     */
    private fun resolveSession(args: Map<String, Any?>, receiver: Any): ManagedSession {
        if (receiver is ManagedSession) return receiver
        val sessionId = requireSessionId(args)
        return sessionManager.getOrRecoverSession(sessionId)
            ?: throw IllegalArgumentException("Session not found: $sessionId")
    }

    override val domain: String = "html_snapshot"
    override val receiverClass: KClass<*> = PulsarSessionManager::class

    init {
        toolSpec["capture"] = ToolSpec(
            domain = domain,
            method = "capture",
            arguments = listOf(
                ToolSpec.Arg("sessionId", "String", null),
            ),
            returnType = "String",
            description = "Capture the active tab as an HTML snapshot and return its metadata: url, href, title, size, " +
                "timestamps, interactive elements (tag, class, id, aria, bounding box) and link groups. Capturing first is " +
                "what every htmlsnapshot command does — the reads (get, get all, export, summary, inspect, readability, " +
                "query) capture the active page too, then operate on that fresh snapshot, so the snapshot this command " +
                "returns is the same one they see. Use it when the metadata itself is what you need.",
            examples = listOf(
                ToolExample(
                    title = "Snapshot the page the session is on",
                    args = mapOf("sessionId" to "<session-id>"),
                ),
            ),
        )

        toolSpec["scrape"] = ToolSpec(
            domain = domain,
            method = "scrape",
            arguments = listOf(
                ToolSpec.Arg("sessionId", "String", null),
                ToolSpec.Arg("field", "String", null, "One of $SNAPSHOT_FIELD_LIST."),
                ToolSpec.Arg("selector", "String", ":root"),
                ToolSpec.Arg("attrName", "String?", "null", "Attribute to read when field=attr."),
                ToolSpec.Arg("absoluteUrls", "Boolean", "false", ABSOLUTE_URLS_ARG_DESCRIPTION),
                ToolSpec.Arg("expires", "String", DEFAULT_EXPIRES, EXPIRES_ARG_DESCRIPTION),
            ),
            returnType = "String",
            description = "Extract text, textcontent, html, outerhtml, or an attribute value from a single element " +
                "matching a CSS selector. " +
                "text is normalized inner text; textcontent is the raw textContent (whitespace kept); html is the " +
                "element's INNER markup; outerhtml is the element ITSELF (`<article class=\"product_pod\">…</article>`). " +
                "A selector the CSS engine cannot parse is rejected as invalid instead of answering \"no elements " +
                "matched\". " +
                "Operates on a FRESH snapshot of the active page: the live tab is captured first, then read, so form " +
                "submissions, SPA updates and `eval` mutations are visible without a separate capture. Pass expires=1d " +
                "to serve the stored snapshot instead when it is younger than that, so the read works on the previous " +
                "snapshot version without touching the tab. With field=attr and absoluteUrls=true, URL-valued " +
                "attributes (href, src, …) are resolved against the page URL.",
            examples = listOf(
                ToolExample(
                    title = "Read one field",
                    args = mapOf("sessionId" to "<session-id>", "field" to "title", "selector" to "h1"),
                ),
                ToolExample(
                    title = "Read a link target",
                    args = mapOf(
                        "sessionId" to "<session-id>",
                        "field" to "attr",
                        "selector" to "a",
                        "attrName" to "href",
                    ),
                    notes = "field=attr requires attrName",
                ),
            ),
        )

        toolSpec["scrape_all"] = ToolSpec(
            domain = domain,
            method = "scrape_all",
            arguments = listOf(
                ToolSpec.Arg("sessionId", "String", null),
                ToolSpec.Arg("field", "String", null, "One of $SNAPSHOT_FIELD_LIST."),
                ToolSpec.Arg("selector", "String", ":root"),
                ToolSpec.Arg("attrName", "String?", "null", "Attribute to read when field=attr."),
                ToolSpec.Arg("absoluteUrls", "Boolean", "false", ABSOLUTE_URLS_ARG_DESCRIPTION),
                ToolSpec.Arg("offset", "Int", "0"),
                ToolSpec.Arg("limit", "Int", "-1"),
                ToolSpec.Arg("expires", "String", DEFAULT_EXPIRES, EXPIRES_ARG_DESCRIPTION),
                ToolSpec.Arg("includeMeta", "Boolean", "false", SNAPSHOT_INCLUDE_META_ARG),
            ),
            returnType = "String",
            outputSchema = ToolResultSchemas.HTML_SNAPSHOT_SCRAPE_ALL,
            description = "Extract text, textcontent, html, outerhtml, or attribute values from ALL elements matching " +
                "a CSS selector. " +
                "text is normalized inner text; textcontent is the raw textContent (whitespace kept); html is each " +
                "element's INNER markup; outerhtml is each element ITSELF. " +
                "A selector the CSS engine cannot parse is rejected as invalid instead of answering \"no elements " +
                "matched\". " +
                "Operates on a FRESH snapshot of the active page: the live tab is captured first, then read, so form " +
                "submissions, SPA updates and `eval` mutations are visible without a separate capture. Pass expires=1d " +
                "to serve the stored snapshot instead when it is younger than that. With field=attr and " +
                "absoluteUrls=true, URL-valued attributes are resolved against the page URL. " +
                "With includeMeta=true the answer is {values, totalMatches, returned, offset, limit} instead of the " +
                "bare array, so the selector's TOTAL match count stays visible under offset/limit.",
            examples = listOf(
                ToolExample(
                    title = "Read every product title",
                    args = mapOf(
                        "sessionId" to "<session-id>",
                        "field" to "text",
                        "selector" to ".product > h2",
                        "limit" to "20",
                    ),
                ),
            ),
        )

        toolSpec["query"] = ToolSpec(
            domain = domain,
            method = "query",
            arguments = listOf(
                ToolSpec.Arg("sql", "String", null),
                ToolSpec.Arg("url", "String?", "null", "Page to query; defaults to the session's current page."),
                ToolSpec.Arg("sessionId", "String", null),
                ToolSpec.Arg("expires", "String", DEFAULT_EXPIRES, EXPIRES_ARG_DESCRIPTION),
            ),
            returnType = "String",
            outputSchema = ToolResultSchemas.HTML_SNAPSHOT_QUERY,
            description = "Execute an X-SQL query against a FRESH snapshot of the active page (the live tab is captured " +
                "first, then queried, so the query sees the page as it is now). With a url argument instead: the query " +
                "targets THAT url's stored page — a url the tab does not show cannot be captured — and it runs " +
                "without a session, so offline corpus queries keep working. Pass expires=1d to query the stored " +
                "snapshot of the active page instead when it is younger than that (the tab is not touched). " +
                "IMPORTANT: CSS selectors in X-SQL must use " +
                "single quotes (SQL syntax); double quotes mean SQL identifiers.",
            examples = listOf(
                ToolExample(
                    title = "Run X-SQL against the current page",
                    args = mapOf(
                        "sessionId" to "<session-id>",
                        "sql" to "select dom_first_text(dom, 'h1') as title",
                    ),
                ),
            ),
        )

        toolSpec["export"] = ToolSpec(
            domain = domain,
            method = "export",
            arguments = listOf(
                ToolSpec.Arg("sessionId", "String", null),
                ToolSpec.Arg("clean", "Boolean", "false"),
                ToolSpec.Arg("expires", "String", DEFAULT_EXPIRES, EXPIRES_ARG_DESCRIPTION),
            ),
            returnType = "String",
            description = "Export the full, pretty-printed HTML of a FRESH snapshot of the active page (the live tab is " +
                "captured first, so the export is the page as it is now). Set clean=true to strip <script>, <style>, and " +
                "non-standard attributes (keeps the vi attribute). Pass expires=1d to export the stored snapshot " +
                "instead when it is younger than that.",
            examples = listOf(
                ToolExample(
                    title = "Export the page HTML",
                    args = mapOf("sessionId" to "<session-id>", "clean" to "true"),
                ),
            ),
        )

        toolSpec["summary"] = ToolSpec(
            domain = domain,
            method = "summary",
            arguments = listOf(
                ToolSpec.Arg("sessionId", "String", null),
                ToolSpec.Arg("expires", "String", DEFAULT_EXPIRES, EXPIRES_ARG_DESCRIPTION),
                ToolSpec.Arg(
                    "algorithm", "String?", "null",
                    "Summary algorithm id. Defaults to the server-configured default ('wpsi' unless overridden " +
                        "via browser4.htmlsnapshot.summary.algorithm). Additional algorithms can be contributed " +
                        "by plugins; list them with the algorithms method (CLI: htmlsnapshot algorithms)."
                ),
            ),
            returnType = "String",
            description = "Generate a compressed page summary from a FRESH snapshot of the active page " +
                "(the live tab is captured first, so the summary is the page as it is now). The default " +
                "'wpsi' algorithm returns YAML containing page type, landmarks, scored key content nodes " +
                "with selector hints, repeated lists, link groups, tables and statistics. Pass expires=1d " +
                "to summarize the stored snapshot instead when it is younger than that. Use the algorithm " +
                "argument to select a plugin-contributed summary algorithm.",
            examples = listOf(
                ToolExample(title = "Summarise the current page", args = mapOf("sessionId" to "<session-id>")),
                ToolExample(
                    title = "Summarise with a specific algorithm",
                    args = mapOf("sessionId" to "<session-id>", "algorithm" to "wpsi"),
                ),
            ),
        )

        toolSpec["algorithms"] = ToolSpec(
            domain = domain,
            method = "algorithms",
            arguments = listOf(
                ToolSpec.Arg("sessionId", "String?", "null"),
            ),
            returnType = "String",
            description = "List the page summary algorithms available to html_snapshot.summary as a JSON " +
                "array. Each entry has id, displayName, description, version, builtin and default. The built-in " +
                "'wpsi' algorithm is always present; other algorithms are contributed by installed plugins; " +
                "default marks the effective server-side default (overridable via " +
                "browser4.htmlsnapshot.summary.algorithm). Does not require a session or an active page.",
            examples = listOf(
                ToolExample(title = "List available summary algorithms", args = mapOf<String, String>()),
            ),
        )

        toolSpec["inspect"] = ToolSpec(
            domain = domain,
            method = "inspect",
            arguments = listOf(
                ToolSpec.Arg("sessionId", "String", null),
                ToolSpec.Arg("selector", "String", ":root"),
                ToolSpec.Arg("max", "Int", "20"),
                ToolSpec.Arg("depth", "Int", "5"),
                ToolSpec.Arg("expires", "String", DEFAULT_EXPIRES, EXPIRES_ARG_DESCRIPTION),
            ),
            returnType = "String",
            outputSchema = ToolResultSchemas.HTML_SNAPSHOT_INSPECT,
            description = "Inspect the HTML snapshot and suggest CSS selectors for recurring patterns. Operates on a FRESH " +
                "snapshot of the active page: the live tab is captured first, then inspected. Pass expires=1d to " +
                "inspect the stored snapshot instead when it is younger than that.",
            examples = listOf(
                ToolExample(
                    title = "Find selectors for repeated cards",
                    args = mapOf("sessionId" to "<session-id>", "selector" to ".product", "max" to "10"),
                ),
            ),
        )

        toolSpec["readability"] = ToolSpec(
            domain = domain,
            method = "readability",
            arguments = listOf(
                ToolSpec.Arg("sessionId", "String", null),
                ToolSpec.Arg("url", "String?", "null", "Read this URL's stored page instead of the active page."),
                ToolSpec.Arg("expires", "String", DEFAULT_EXPIRES, EXPIRES_ARG_DESCRIPTION),
            ),
            returnType = "String",
            outputSchema = ToolResultSchemas.HTML_SNAPSHOT_READABILITY,
            description = "Extract the main article content (title, byline, site name, excerpt, cleaned HTML, plain text) with a " +
                "Readability-style heuristic. Without url it reads a FRESH snapshot of the active page (the live tab is " +
                "captured first). With url it reads THAT url's own stored page — or loads it read-only on the shared " +
                "scrape session, never on the caller's tab, when the store has nothing — because a url the tab does not " +
                "show cannot be captured, so the tab's document is never filed under it. Pass expires=1d to read the " +
                "stored snapshot of the active page instead when it is younger than that.",
            examples = listOf(
                ToolExample(
                    title = "Extract the article of the current page",
                    args = mapOf("sessionId" to "<session-id>"),
                ),
            ),
        )
    }

    override suspend fun callFunctionOn(
        domain: String, functionName: String, args: Map<String, Any?>, receiver: Any
    ): Any? {
        require(domain == this.domain) { "Unsupported domain: $domain" }

        return when (functionName) {
            "capture" -> capture(args, receiver)
            "scrape" -> scrape(args, receiver)
            "scrape_all", "scrapeAll" -> scrapeAll(args, receiver)
            "query" -> query(args, receiver)
            "export" -> export(args, receiver)
            "summary" -> summary(args, receiver)
            "algorithms" -> algorithms()
            "inspect" -> inspect(args, receiver)
            "readability" -> readability(args, receiver)
            else -> throw IllegalArgumentException("Unsupported html_snapshot method: $functionName")
        }
    }

    // =========================================================================
    // Tool methods
    // =========================================================================

    /**
     * Snapshot the session's active tab into the page store and return the snapshot's metadata.
     *
     * The snapshot is keyed by the *normalized* url of the tab — the identity every other lookup uses
     * (see `NormURL` and `PulsarSession.normalize`) — the raw address travels beside it as the
     * metadata `href`, and the row overwrites whatever the store held for that url.  Re-capturing is
     * therefore how a page that changed in the tab (a form submitted, a list sorted, `eval`-inserted
     * markup) reaches the store, and it is exactly what every read command in this family does first:
     * this command exists for the metadata (title, size, timestamps, interactive elements, link
     * groups) that the reads do not return.
     *
     * The capture never navigates: it serializes the document the tab already shows, with the capture
     * annotations (vi bounding boxes and the `normalizedURI` link) produced by the fetch pipeline.  A
     * tab that shows no archivable document (`about:blank`, a `chrome-error` page) is refused here by
     * name, instead of failing deeper in the pipeline with an internal message.
     */
    private suspend fun capture(args: Map<String, Any?>, receiver: Any = Any()): String {
        val managed = resolveSession(args, receiver)

        return managed.withLock {
            val address = requireArchivableActivePage(
                runCatching { managed.driver.currentUrl() }.getOrNull(),
                action = "capture",
            )

            // [MUST_WRITE_OPTION] is what makes the write real — it is a *cache* flag, not a reload:
            // see its KDoc for what it does, what it deliberately does not do (capture never
            // navigates), and why the second capture of a url needs it.
            val page = captureActivePage(managed, address)
            val document = parseSnapshotPage(managed, page, noCache = true)

            // The capture itself must not scroll the page (base 4.11.31+), so this
            // is the offset the boxes were annotated at. Best effort by design: a
            // transport hiccup on this read must not fail a capture that worked.
            val scrollTopAtCapture = runCatching {
                (managed.driver.evaluateValue("window.scrollY") as? Number)?.toDouble()
            }.getOrNull()

            htmlSnapshotMetadataJson(
                document = document,
                url = page.url,
                href = page.href ?: page.url,
                sizeBytes = page.contentLength.toLong(),
                capturedAt = page.prevFetchTime.toString(),
                contentType = page.contentType,
                scrollTopAtCapture = scrollTopAtCapture,
            )
        }
    }

    /**
     * True when [url] is a document this family archives: an http(s) page, or a local file.
     */
    private fun isArchivableAddress(url: String): Boolean =
        url.startsWith("http://") || url.startsWith("https://") || url.startsWith("file://")

    /**
     * The active tab's address, refusing a tab that shows nothing this family can snapshot — with the
     * address named, so the caller learns *what* was refused instead of reading an internal error.
     *
     * [action] is the command being attempted ("capture", "read", "query"), so the same refusal reads
     * naturally from either half of the family.
     */
    private fun requireArchivableActivePage(address: String?, action: String): String {
        val archivable = address?.takeIf { isArchivableAddress(it) }
        require(archivable != null) {
            // A browser-internal (WebUI) page is the one case where "navigate somewhere else"
            // is not the actionable answer: the caller usually wants what the page *shows*,
            // and the a11y capture reads WebUI pages this family cannot serialize (observed
            // on a chrome://downloads run: `snapshot grep` returned the download rows while
            // `htmlsnapshot get` could only report "nothing to read").
            // `about:` is deliberately *not* in this set: a tab showing about:blank has usually
            // lost its document, and "re-navigate it with goto" is the answer there, not "this is
            // a WebUI page".
            val scheme = address?.substringBefore(':')?.lowercase()
            val browserInternal = scheme == "chrome" || scheme == "edge"
            if (browserInternal) {
                "Nothing to $action: the active tab shows <$address>. That is a browser-internal " +
                    "(WebUI) page and htmlsnapshot serializes a page document, which it cannot " +
                    "read. Use `snapshot` or `snapshot grep` for this page (the a11y capture works " +
                    "on chrome:// pages), or `goto <url>` an http(s) page when you need the html."
            } else {
                "Nothing to $action: the active tab shows <${address ?: "no page"}>. Navigate to an " +
                    "http(s) or file:// page first — about:blank and browser error pages have no " +
                    "snapshot. If you were already on such a page, the tab lost its document: " +
                    "re-navigate it with `goto <url>` (a navigation is cheap and restores the tab), " +
                    "then retry."
            }
        }
        return archivable
    }

    /**
     * Serialize the live document of the active tab into the page store and return the page that was
     * written — the snapshot this family operates on, keyed by the tab's own normalized url.
     *
     * [MUST_WRITE_OPTION] rides inside the url because `PulsarSession.capture(driver, url)` has no
     * options parameter; without it a second capture of the same url reports the tab while the store
     * keeps the older document (see the constant's KDoc).
     */
    private suspend fun captureActivePage(managed: ManagedSession, address: String): WebPage =
        managed.agenticSession.capture(managed.driver, url = "$address $MUST_WRITE_OPTION")

    /**
     * The normalized identity of the page the active tab shows, or null when the tab shows nothing
     * archivable (`about:blank`, a browser error page, no tab at all).
     */
    private suspend fun activePageKeyOrNull(managed: ManagedSession): String? {
        val address = runCatching { managed.driver.currentUrl() }.getOrNull() ?: return null
        if (!isArchivableAddress(address)) return null
        return normalizeOrNull(managed, address)
    }

    /** [url] normalized to the store identity, or null when it cannot be normalized at all. */
    private suspend fun normalizeOrNull(managed: ManagedSession, url: String): String? =
        runCatching { managed.agenticSession.normalize(url).urlString }.getOrNull()

    /**
     * The snapshot a command operates on: **the active page, captured a moment ago**, the active
     * page's **stored snapshot** when [expires] allows it, or — for a url the tab does not show —
     * that url's stored page.
     *
     * [requestedUrl] is what the caller asked for (`readability` and `query` accept one); null means
     * "whatever the tab is showing".
     *
     * When the target *is* the active page (no url, or a url that normalizes to the tab's own key) the
     * tab is captured first and the page that was just written is returned.  That is the family's
     * contract, and it is why a read sees form submissions, SPA updates and `eval` mutations without a
     * capture of its own — no read ever serves an older copy of the page on screen.
     *
     * [expires] relaxes exactly that last clause, on the caller's explicit request: a stored snapshot
     * younger than the window is served **without touching the tab**, so the read operates on the
     * previous snapshot version instead of the live one.  The default `0` never reuses a stored copy
     * (every copy is older than nothing), which keeps the contract above the default behavior; see
     * [storedSnapshotOrNull] for the rule and [parseExpires] for the accepted values.
     *
     * A url the tab does *not* show cannot be captured — a capture labels the document with the tab's
     * own url, never with an argument — so that target stays on the read-only path
     * ([storedPageOrIndependentLoad]).  Nothing is ever filed under the requested url; that is the
     * invariant this branch exists for.  That path is deliberately **not** governed by [expires]: it is
     * already store-only, and a corpus query of a url the tab does not show must keep answering from
     * the store (never by fetching the network) for offline queries to work at all.
     */
    private suspend fun snapshotPageFor(
        managed: ManagedSession,
        requestedUrl: String?,
        expires: Duration,
    ): WebPage {
        if (requestedUrl != null) {
            val requestedKey = normalizeOrNull(managed, requestedUrl) ?: requestedUrl
            if (requestedKey != activePageKeyOrNull(managed)) {
                return storedPageOrIndependentLoad(managed, requestedKey)
            }
        }

        val address = requireArchivableActivePage(
            runCatching { managed.driver.currentUrl() }.getOrNull(),
            action = "read",
        )
        storedSnapshotOrNull(managed, address, expires)?.let { return it }
        return captureActivePage(managed, address)
    }

    /**
     * The **stored** snapshot of the active page, when [expires] allows serving it — or null, which
     * means "capture the live page".
     *
     * Two guards, and both must hold:
     *
     *  * [expires] is positive — `0s` (the default) never reuses a stored copy, because every stored
     *    copy is already older than 0 seconds.  This is the whole difference between `expires 0s`
     *    ("the live page, now") and `expires 1d` ("the page as the store has it, if it is fresh"):
     *    the first is the family's live-snapshot contract, the second is a store-only read.
     *  * the stored page is **not** expired under the same rule the load pipeline uses
     *    ([isExpiredFromStore]) — a copy older than the window is treated exactly like a missing one,
     *    and the read captures the live page as usual (the pipeline's "expired → fetch" rule).
     *
     * The lookup goes through `getOrNull`, the page-store read: it never loads, never navigates and
     * never creates a browser, so serving a stored snapshot touches no page at all.  Nothing is
     * written either — a store-only read is a read.
     */
    private suspend fun storedSnapshotOrNull(
        managed: ManagedSession,
        address: String,
        expires: Duration,
    ): WebPage? {
        if (expires <= Duration.ZERO) return null

        val key = normalizeOrNull(managed, address) ?: return null
        val stored = managed.agenticSession.getOrNull(key) ?: return null
        return stored.takeIf { !isExpiredFromStore(it.prevFetchTime, expires) }
    }

    /**
     * Parse a page into a [FeaturedDocument] for a read, after dropping the Pulsar runtime's
     * text-analysis markers (`lz`/`tp`).
     *
     * The runtime now emits those attributes only into the serialized HTML (they never exist
     * on the live DOM), but they are still runtime bookkeeping rather than the site's markup,
     * so the html snapshot family strips them at parse time — the `vi` boxes and the
     * `normalizedURI` link are wanted annotations and stay.
     */
    private fun parseSnapshotPage(
        managed: ManagedSession,
        page: WebPage,
        noCache: Boolean,
    ): FeaturedDocument {
        val document = managed.agenticSession.parse(page, noCache)
        stripRuntimeTextMarkers(document.document)
        return document
    }

    /**
     * The url an X-SQL query targets, refreshing the active page's snapshot when the query is about
     * the page on screen.
     *
     * Without [explicitUrl] the target *is* the active page: it is captured first (the family's
     * contract) and the normalized identity that was just written is returned, so
     * `load_and_select(@url, ...)` serves the document the tab shows now.  [expires] relaxes that the
     * same way it does for the other reads: a stored snapshot younger than the window is queried
     * **without capturing**, so the query runs over the previous snapshot version.
     *
     * With [explicitUrl] the query may be about a page the session is not showing — an offline corpus
     * query, say — which no capture can produce.  Such a query stays session-optional: the session is
     * looked up **without recovery** and the url passes through untouched, unless the session is
     * showing exactly that page — then the caller asked about the active page, and it is refreshed
     * like any other read.
     */
    private suspend fun resolveQueryTarget(
        args: Map<String, Any?>,
        receiver: Any,
        explicitUrl: String?,
        expires: Duration,
    ): String {
        if (explicitUrl == null) {
            val managed = resolveSession(args, receiver)
            val address = requireArchivableActivePage(
                runCatching { managed.driver.currentUrl() }.getOrNull(),
                action = "query",
            )
            // A fresh store hit is the query target — the page the caller asked to query as the store
            // has it.  Otherwise capture, then query the identity that was just written — the same
            // snapshot a read sees.
            storedSnapshotOrNull(managed, address, expires)?.let { stored ->
                return stored.url.ifBlank { normalizeOrNull(managed, address) ?: address }
            }
            val page = captureActivePage(managed, address)
            return page.url.ifBlank { normalizeOrNull(managed, address) ?: address }
        }

        val managed = liveSessionOrNull(args, receiver) ?: return explicitUrl
        val address = boundAddressOrNull(managed)?.takeIf { isArchivableAddress(it) } ?: return explicitUrl
        val requestedKey = normalizeOrNull(managed, explicitUrl) ?: return explicitUrl
        if (normalizeOrNull(managed, address) != requestedKey) return explicitUrl

        // The caller named the very page the session is showing: refresh it like any other read —
        // unless the store already has a copy the caller declared fresh enough to query.
        storedSnapshotOrNull(managed, address, expires)?.let { return requestedKey }
        captureActivePage(managed, address)
        return requestedKey
    }

    /**
     * The session named by the arguments **without creating or recovering anything** — or null.
     *
     * This is the manager's read-only lookup: it never launches a browser, never health-checks and
     * never recreates a session.  That matters for a url-targeted query, which is often a pure
     * page-store query about a page the session is not showing: asking whether the session is on that
     * url must not resurrect a browser as a side effect.
     */
    private fun liveSessionOrNull(args: Map<String, Any?>, receiver: Any): ManagedSession? {
        if (receiver is ManagedSession) return receiver
        val sessionId = args["sessionId"]?.toString()?.takeIf { it.isNotBlank() } ?: return null
        return sessionManager.getSession(sessionId)
    }

    /**
     * The address the session's **already bound** tab is showing, or null when the session has no
     * bound driver.  Never creates one: see [liveSessionOrNull].
     */
    private suspend fun boundAddressOrNull(managed: ManagedSession): String? =
        managed.agenticSession.boundDriver?.let { runCatching { it.currentUrl() }.getOrNull() }

    /**
     * The stored page of [url], or an independent read-only load when the store has nothing.
     *
     * This is the path for a url the active tab does **not** show — the only one that cannot be
     * captured.  Two invariants hold here:
     *
     *  * nothing is ever filed under [url] (no capture is involved at all), and
     *  * **the session's own tab is never touched.**  A browser load resolves its driver from the
     *    page config, which inherits the *session's* bound driver, so `agenticSession.load(...)` would
     *    navigate the tab the caller is looking at — a read that moves the page out from under the
     *    user.  (`HtmlSnapshotScenariosE2ETest#test1h` pins this: it reads a foreign url that is not in
     *    the store and then asserts the tab still shows the original page.)  The load therefore goes to
     *    the shared scrape session, which has no bound driver, so the fetch runs on a privacy-scoped
     *    driver — exactly the path `html_snapshot_query --url` takes for a corpus page.
     */
    private suspend fun storedPageOrIndependentLoad(managed: ManagedSession, url: String): WebPage {
        // The store first: the copy a capture (or any earlier load) filed is the cheapest answer, and
        // it needs no browser at all.
        managed.agenticSession.getOrNull(url)?.let { return it }

        val readOnlyUrl = "$url ${ScrapeAPIUtils.READ_ONLY_OPTION}"
        return sessionManager.ensureSwarmSession().agenticSession.load(readOnlyUrl)
    }

    private suspend fun scrape(args: Map<String, Any?>, receiver: Any = Any()): String {
        val field = paramString(args, "field", "scrape")!!
        val selector = paramString(args, "selector", "scrape", required = false, default = ":root")?.ifEmpty { ":root" } ?: ":root"
        val attrName = paramString(args, "attrName", "scrape", required = false)
        val absoluteUrls = paramBool(args, "absoluteUrls", "scrape", required = false, default = false) ?: false
        val expires = parseExpires(args, "scrape")

        if (field !in SNAPSHOT_FIELDS) {
            throw IllegalArgumentException("Unknown field '$field'. Use $SNAPSHOT_FIELD_LIST.")
        }
        if (field == "attr" && attrName.isNullOrBlank()) {
            throw IllegalArgumentException("The 'attr' field requires an attribute name.")
        }
        if (isElementReference(selector)) {
            throw IllegalArgumentException("Element references ('$selector') are not supported in htmlsnapshot get. Use a CSS selector instead.")
        }
        requireParsableSnapshotSelector(selector)

        val managed = resolveSession(args, receiver)

        return managed.withLock {
            // The active page's FRESH snapshot: the live tab is captured first, then read — see the
            // contract at the bottom of this file.  With `expires` the caller may instead serve the
            // stored snapshot, keyed by the tab's own url, when it is younger than the window.
            // `get` follows querySelector semantics: return the first match only.
            // (`get all` — scrapeAll — returns the full array via querySelectorAll.)
            val document = parseSnapshotPage(
                managed, snapshotPageFor(managed, requestedUrl = null, expires), noCache = true
            )
            extractSnapshotField(document, field, selector, attrName, absoluteUrls)
        }
    }

    private suspend fun scrapeAll(args: Map<String, Any?>, receiver: Any = Any()): String {
        val field = paramString(args, "field", "scrape_all")!!
        val selector = paramString(args, "selector", "scrape_all", required = false, default = ":root")?.ifEmpty { ":root" } ?: ":root"
        val attrName = paramString(args, "attrName", "scrape_all", required = false)
        val absoluteUrls = paramBool(args, "absoluteUrls", "scrape_all", required = false, default = false) ?: false
        val offset = paramInt(args, "offset", "scrape_all", required = false, default = 0) ?: 0
        val limit = paramInt(args, "limit", "scrape_all", required = false, default = -1) ?: -1
        val expires = parseExpires(args, "scrape_all")
        // Opt-in envelope: the bare array is the historical answer, and only a caller
        // that asks for the pagination metadata gets the object form.  See
        // [SNAPSHOT_INCLUDE_META_ARG] for why the total cannot be derived from the array.
        val includeMeta = paramBool(args, "includeMeta", "scrape_all", required = false, default = false) ?: false

        if (field !in SNAPSHOT_FIELDS) {
            throw IllegalArgumentException("Unknown field '$field'. Use $SNAPSHOT_FIELD_LIST.")
        }
        if (field == "attr" && attrName.isNullOrBlank()) {
            throw IllegalArgumentException("The 'attr' field requires an attribute name.")
        }
        if (isElementReference(selector)) {
            throw IllegalArgumentException("Element references ('$selector') are not supported in htmlsnapshot get. Use a CSS selector instead.")
        }
        requireParsableSnapshotSelector(selector)

        val managed = resolveSession(args, receiver)

        val page = managed.withLock {
            // The active page's FRESH snapshot, as `get` does — see the contract at the bottom of this
            // file.
            val document = parseSnapshotPage(
                managed, snapshotPageFor(managed, requestedUrl = null, expires), noCache = true
            )
            extractSnapshotFieldPage(document, field, selector, attrName, absoluteUrls, offset, limit)
        }

        return payloadMapper().writeValueAsString(
            if (includeMeta) page.toJsonNode() else page.values
        )
    }

    /**
     * The `includeMeta` answer: the extracted slice *and* the count it was sliced from.
     *
     * The value array alone cannot answer "how many elements does this selector match?" once
     * `offset`/`limit` have sliced it — a paginated `get all` used to report the slice length
     * (`--offset 5 --limit 5` said 5 for a 20-element selector), which is exactly the number
     * callers verify a selector with.  [SnapshotFieldPage.totalMatches] is counted before the
     * slice, so it is.
     */
    private fun SnapshotFieldPage.toJsonNode(): ObjectNode =
        pulsarObjectMapper().createObjectNode().apply {
            put("offset", offset)
            put("limit", limit)
            put("returned", values.size)
            put("totalMatches", totalMatches)
            val valuesArray = pulsarObjectMapper().createArrayNode()
            values.forEach { valuesArray.add(it) }
            set<ArrayNode>("values", valuesArray)
        }

    /**
     * The mapper every JSON payload of this family is written with: empty values included, so an
     * empty extraction is an empty string in the array, never a missing element.
     */
    private fun payloadMapper() =
        pulsarObjectMapper().copy().setSerializationInclusion(JsonInclude.Include.ALWAYS)

    private suspend fun query(args: Map<String, Any?>, receiver: Any = Any()): String {
        val scrapeService = this.scrapeService
            ?: throw IllegalArgumentException("ScrapeService is not available")

        val sql = paramString(args, "sql", "query")!!

        // Reject queries that use '.' as a literal URL
        val dotUrlPattern = Regex(
            """(?:DOM_)?LOAD_AND_SELECT\s*\(\s*['"]\.['"]""",
            RegexOption.IGNORE_CASE
        )
        if (dotUrlPattern.containsMatchIn(sql)) {
            throw IllegalArgumentException(
                "Invalid URL '.' in DOM_LOAD_AND_SELECT. " +
                    "Use the unquoted @url placeholder to reference the current page URL."
            )
        }

        val explicitUrl = paramString(args, "url", "query", required = false)?.takeIf { it.isNotBlank() }
        val expires = parseExpires(args, "query")
        val url = resolveQueryTarget(args, receiver, explicitUrl, expires)

        // The query runs against what [resolveQueryTarget] just captured whenever it is about the
        // active page, so `load_and_select(@url, ...)` serves the live document without the caller
        // having to capture first — the family's contract, see the banner at the bottom of this file.
        // For a url the tab does not show it is a pure page-store query: the engine's read-only load
        // path answers from the page cache when it can and otherwise loads the page independently.
        //
        // This used to seed the store from the live tab whenever the target happened to be the current
        // page — a read that wrote, on a target the caller never asked to capture.  Now the capture is
        // unconditional for the active page and always keyed by the tab's own url, so a query of
        // another page can never be answered with the tab's document.
        val processedSql = SQLTemplate(sql).createSQL(url)
        val response = scrapeService.executeQuery(ScrapeRequest(processedSql))

        // H2 reports errors through the response body (statusCode 417) rather
        // than an exception.  H2 treats double quotes as identifier quotes, so
        // a CSS selector written as DOM_LOAD_AND_SELECT(@url, "a") fails with a
        // confusing "Column a not found" message.  Only append the single-quote
        // hint when the failing statement actually contains a double-quoted
        // argument inside a DOM_LOAD_AND_SELECT call — unrelated quoted-column
        // errors (e.g. a genuinely missing table column) pass through untouched.
        val rawMessage = response.message
        if (rawMessage != null && shouldAppendSelectorQuoteHint(rawMessage, processedSql)) {
            response.message = rawMessage + " — CSS selectors inside DOM_LOAD_AND_SELECT must use " +
                "SINGLE quotes (H2 treats double quotes as identifier quotes). " +
                "Example: DOM_LOAD_AND_SELECT(@url, 'a')"
        }

        // DOM_FIRST_FLOAT/DOM_FIRST_INTEGER return a custom H2 value type, so
        // comparing them to a numeric literal in WHERE/HAVING makes H2 fall
        // back to hex-decoding the value's string form ("899.99") and die with
        // the opaque 'Hexadecimal string contains non-hex character' error
        // (SQL 90004-197) — while the same expression works in SELECT and
        // ORDER BY.  Append a corrective hint only when the failing statement
        // actually calls one of these functions.
        val castHintMessage = response.message
        if (castHintMessage != null && shouldAppendDomFirstFloatCastHint(castHintMessage, processedSql)) {
            response.message = castHintMessage + " — DOM_FIRST_FLOAT/DOM_FIRST_INTEGER return a custom " +
                "value type that H2 cannot compare to a numeric literal in WHERE/HAVING (it tries to " +
                "hex-decode the value). Wrap the function in a numeric cast: " +
                "WHERE CAST(DOM_FIRST_FLOAT(DOM, '.price', 0.0) AS DOUBLE) >= 25.0 — or use " +
                "STR_FIRST_FLOAT(DOM_FIRST_TEXT(DOM, '.price'), 0.0)."
        }

        // A 5xx is not a statement problem: the engine never ran the statement (its session or
        // the Spring context behind it is gone, the scrape session died).  Returning that body
        // would let the caller read an empty result set as "the page has no such element" —
        // nightly 2026-12-30 reported eleven `Expected 1 body row, got 0` failures whose real
        // cause was `...GenericWebApplicationContext has been closed already`.  4xx stays a
        // body on purpose (417 and the H2 diagnostics above are the caller's own statement).
        if (response.statusCode >= 500) {
            throw IllegalStateException(
                "X-SQL query failed (${response.statusCode}): ${response.message ?: "no detail"}"
            )
        }

        return pulsarObjectMapper().copy()
            .setSerializationInclusion(JsonInclude.Include.ALWAYS)
            .writeValueAsString(response)
    }

    private suspend fun export(args: Map<String, Any?>, receiver: Any = Any()): String {
        val clean = paramBool(args, "clean", "export", required = false, default = false) ?: false
        val expires = parseExpires(args, "export")
        val managed = resolveSession(args, receiver)

        return managed.withLock {
            // The active page's FRESH snapshot — see the contract at the bottom of this file.
            val document = parseSnapshotPage(
                managed, snapshotPageFor(managed, requestedUrl = null, expires), noCache = true
            )

            if (clean) {
                // --clean must change the serialized OUTPUT, not just the parsed
                // tree.  FeaturedDocument.outerHtml can serve a cached annotated
                // serialization that ignores in-place mutations, which made the
                // clean export byte-identical to the raw one.  Re-parse the
                // serialized HTML into a fresh jsoup tree, clean that, and
                // serialize it — the mutations provably reach the output.
                val rawHtml = document.outerHtml
                val fresh = org.jsoup.Jsoup.parse(rawHtml)
                cleanDocument(fresh)
                fresh.outerHtml()
            } else {
                document.outerHtml
            }
        }
    }

    /**
     * Strip scripts, styles, and non-standard attributes from HTML.
     *
     * Removes:
     * - `<script>` and `<style>` elements (including their content)
     * - `<noscript>` elements
     * - HTML comments (within elements)
     * - Non-standard attributes on all elements (keeps `vi`, standard HTML5 attrs,
     *   `aria-*`, `role`, `data-*`, and microdata `item*` attrs)
     */
    private fun cleanDocument(document: org.jsoup.nodes.Document) {
        document.select("script, style, noscript").remove()

        for (el in document.select("*")) {
            val comments = el.childNodes().filterIsInstance<org.jsoup.nodes.Comment>()
            for (c in comments) {
                c.remove()
            }

            val attrsToRemove = el.attributes().asList()
                .map { it.key }
                .filter { key -> !STANDARD_HTML_ATTRIBUTES.contains(key) && !isStandardAttributePrefix(key) }
                .toList()
            for (key in attrsToRemove) {
                el.removeAttr(key)
            }
        }
    }

    private fun isStandardAttributePrefix(name: String): Boolean {
        return name.startsWith("aria-") ||
            name.startsWith("data-") ||
            (name.startsWith("item") && (name == "itemscope" || name == "itemtype" ||
                name == "itemprop" || name == "itemid" || name == "itemref"))
    }

    companion object {
        /** The `expires` value every read defaults to: never reuse a stored snapshot. */
        internal const val DEFAULT_EXPIRES = "0s"

        /**
         * The `field` values `scrape` / `scrape_all` accept.
         *
         * `html` is the element's INNER markup (`element.html()`), `outerhtml` the element itself
         * (`element.outerHtml()`) — asking for "the HTML of the container" used to be answerable only
         * through `eval "….outerHTML"`, because the field set stopped at `html`.
         */
        internal val SNAPSHOT_FIELDS: Set<String> = setOf("text", "textcontent", "html", "outerhtml", "attr")

        /** [SNAPSHOT_FIELDS] spelled for an error message or a tool description. */
        internal const val SNAPSHOT_FIELD_LIST = "text, textcontent, html, outerhtml, or attr"

        /**
         * The `includeMeta` argument of `scrape_all`.
         *
         * Without it the answer is the bare JSON array of extracted values — the historical shape,
         * unchanged.  With it the answer is `{values, totalMatches, returned, offset, limit}`, because
         * the array cannot say how many elements the selector matched: `offset`/`limit` have already
         * sliced it, so `[a,b,c,d,e]` is what a 20-element selector returns for `offset=5 limit=5`.
         * `totalMatches` is counted before the slice.
         */
        internal const val SNAPSHOT_INCLUDE_META_ARG =
            "Ask for the pagination envelope {values, totalMatches, returned, offset, limit} instead of the " +
                "bare array. totalMatches is the selector's full match count measured BEFORE offset/limit are " +
                "applied, so it answers \"does this selector match N elements?\" even when the returned slice " +
                "is shorter."

        /** The `expires` tool argument, documented once for every read that accepts it. */
        internal const val EXPIRES_ARG_DESCRIPTION =
            "How old a stored snapshot of the ACTIVE page may be before the read replaces it, " +
                "e.g. 0s (default), 30s, 10m, 2h, 1d — the same meaning as LoadOptions -expires. " +
                "0s never reuses a stored copy, so the read captures the live page; a positive " +
                "value serves the stored snapshot while it is younger than the window and captures " +
                "only when it is older or missing. Used to work on the previous snapshot version " +
                "without touching the tab."

        /**
         * The `absoluteUrls` tool argument, documented once for the reads whose `field` may be
         * `attr` (the CLI spells it `--absolute`).
         */
        internal const val ABSOLUTE_URLS_ARG_DESCRIPTION =
            "With field=attr, resolve URL-valued attributes (href, src, action, …) against the " +
                "page URL and return the absolute URL; without it the raw (often relative) " +
                "attribute value is returned. Non-URL attributes are always returned verbatim."

        /**
         * The load option that makes a capture actually **write**: `-expires 0s`.
         *
         * ### What it does
         *
         * `-expires 0s` is `LoadOptions`' own spelling for "no stored copy is current": it makes the
         * load pipeline build a fresh page shell instead of reusing the process-wide page-cache copy
         * (`LoadComponent.getCachedPageOrNull` rejects a cached page whose `prevFetchTime + expires`
         * has passed, which `0s` makes true of every page).
         *
         * The option used to be `-refresh`, which sets the same `expires = 0s` plus
         * `ignoreFailure` and `expireAt = epoch`.  `-expires 0s` says what the capture actually needs
         * — *write the snapshot that was just taken, do not serve the stored one* — while `-refresh`
         * reads like "reload the page", which is exactly what a capture must **not** do.  The two
         * spellings differ only in paths a capture never takes: `ignoreFailure` and the reset retry
         * counter (`fetchRetries = 0`) affect the load/navigate branch selected by
         * `LoadComponent.fetchContentIfNecessaryDeferred`, while a capture is dispatched by
         * `page.hasVar(VAR_CAPTURE)` regardless of the fetch state.
         *
         * ### What it does NOT do
         *
         * It does **not** reload, re-navigate or re-fetch the page.  Which of the two things a
         * pipeline fetch does is decided by `page.hasVar(VAR_CAPTURE)` inside
         * `InteractiveBrowserEmulator.browseWithWebDriver`: capture mode calls `captureLivePage`
         * (serialize the document the tab already shows — no `driver.navigate`, no scroll, no
         * network), while the navigate path (`navigateAndInteract`) is the *other* branch.  The
         * document keeps coming from the tab, so interactions survive the capture.
         *
         * ### Why capture needs it
         *
         * A cached page shell poisons a capture twice over, and both bites land on the **second**
         * capture of a url — the first one is what puts that url into the page cache (`onLoaded`
         * caches every non-readonly load, capture included):
         *
         *  1. `createPageShell` pins the shell's content to the cached bytes: it calls
         *     `clearPersistContent()`, which sets `tmpContent`, and `GoraWebPage.content` returns
         *     `tmpContent` whenever that is non-null.  The freshly serialized live document is
         *     written into the persist buffer and then never read, so capture *reports* the previous
         *     document instead of the tab.
         *  2. `persist` deliberately drops the CONTENT field of a cached page
         *     (`if (page.isCached) page.unbox().clearDirty(GWebPage.Field.CONTENT.index)`), so the
         *     store keeps the previous bytes as well — with a fresh `prevFetchTime` on top, and
         *     served for the whole default `EXPIRES` window.
         *
         * `HtmlSnapshotScenariosE2ETest#test1f` is the regression test: it captures, mutates the tab,
         * captures again, and reads the store back.  As a negative control, dropping this option from
         * the call below makes it fail (the second capture returns the first capture's document).
         *
         * Every command of the family captures at least once — that is the contract
         * (`captureActivePage` is the one place that loads the tab) — so every one of them inherits
         * this option.  A read *may* skip the capture when the caller asked it to serve a stored
         * snapshot ([storedSnapshotOrNull]); whenever it does capture, this option rides along.
         *
         * ### Why it travels inside the url string
         *
         * `PulsarSession.capture(driver, url)` has no `LoadOptions` parameter, and the normalizer
         * splits trailing arguments off the url (`URLUtils.splitUrlArgs`, see
         * `CombinedUrlNormalizer.normalize`), so `"$url -expires 0s"` is the supported spelling —
         * the same one `AbstractPulsarSession.open` uses.
         */
        internal const val MUST_WRITE_OPTION = "-expires $DEFAULT_EXPIRES"

        /**
         * The duration grammar `expires` accepts — the one `LoadOptions`' `DurationConverter`
         * understands, minus the values it silently swallows.
         *
         * `LoadOptions.parse("-expires …")` maps anything it cannot parse to
         * `Duration.ofSeconds(Int.MIN_VALUE)` — an always-expired sentinel — so a typo would look like
         * the default "live page" behavior instead of an error.  The value is therefore parsed by
         * [parseExpiresValue], which rejects anything outside this grammar (plus a bare `0`) by name.
         */
        private val SIMPLE_EXPIRES_PATTERN = Regex("""^\d+(ms|s|m|h|d)$""", RegexOption.IGNORE_CASE)

        /**
         * Parse the `expires` tool argument into the duration it names.
         *
         * Accepted spellings (case-insensitive): `0s`, `500ms`, `30s`, `10m`, `2h`, `1d`, or an
         * ISO-8601 duration such as `PT30S` / `P1D`.  A bare `0` is accepted too — it is how the
         * option's default is usually spelled — but no other bare number is, because `LoadOptions`
         * does not read `5` as five seconds.  The empty value and an absent argument both mean
         * [DEFAULT_EXPIRES].
         *
         * @throws IllegalArgumentException when the value is not a duration — failing here keeps a
         *   typo from silently behaving like `0s` (or, worse, like a decades-long window).
         */
        internal fun parseExpiresValue(raw: String?, functionName: String): Duration {
            val value = raw?.trim().orEmpty()
            if (value.isEmpty() || value == "0") return Duration.ZERO

            return runCatching {
                if (SIMPLE_EXPIRES_PATTERN.matches(value)) {
                    val unit = value.takeLastWhile { it.isLetter() }.lowercase()
                    val amount = value.dropLast(unit.length).toLong()
                    when (unit) {
                        "ms" -> Duration.ofMillis(amount)
                        "s" -> Duration.ofSeconds(amount)
                        "m" -> Duration.ofMinutes(amount)
                        "h" -> Duration.ofHours(amount)
                        else -> Duration.ofDays(amount)
                    }
                } else {
                    Duration.parse(value.uppercase())
                }
            }.getOrElse {
                throw IllegalArgumentException(
                    "Invalid expires value '$value' for $functionName. Expected a duration such as " +
                        "0s, 30s, 10m, 2h or 1d (or an ISO-8601 duration such as PT30S); outside `0`, a " +
                        "bare number is not a duration. 0s (the default) reads the live page, a " +
                        "positive value serves the stored snapshot while it is younger than the window."
                )
            }
        }

        /**
         * True when a snapshot fetched at [prevFetchTime] is too old for an [expires] window.
         *
         * This is the `expires` clause of `LoadOptions.isExpired` — the rule the load pipeline
         * applies when it decides whether a page-store copy may be served, so `expires` behaves the
         * same here as it does in `goto "<url> -expires 1d"`.  The other two clauses of that method
         * (`refresh`, `expireAt`) cannot apply: this family sets neither (see [MUST_WRITE_OPTION]).
         *
         * A page that was never fetched carries the epoch as its `prevFetchTime`, so it is expired
         * for every window and the read captures the live page.
         */
        internal fun isExpiredFromStore(prevFetchTime: Instant, expires: Duration): Boolean =
            Instant.now() >= prevFetchTime + expires

        internal fun shouldAppendSelectorQuoteHint(message: String, sql: String): Boolean =
            message.contains("not found") &&
                message.contains("SQL statement") &&
                Regex("""DOM_LOAD_AND_SELECT\s*\([^)]*"[^"]*"""", RegexOption.IGNORE_CASE).containsMatchIn(sql)

        /**
         * True when the H2 error message is the hex-decoding failure produced by
         * comparing DOM_FIRST_FLOAT / DOM_FIRST_INTEGER (custom H2 value type)
         * to a numeric literal in WHERE/HAVING, and the failing SQL actually
         * calls one of those functions — i.e. a query that works in SELECT /
         * ORDER BY but dies in a predicate, not a user typo.
         */
        internal fun shouldAppendDomFirstFloatCastHint(message: String, sql: String): Boolean =
            message.contains("Hexadecimal string contains non-hex character") &&
                Regex("""DOM_FIRST_(FLOAT|INTEGER)\s*\(""", RegexOption.IGNORE_CASE).containsMatchIn(sql)

        private val STANDARD_HTML_ATTRIBUTES: Set<String> = setOf(
            "accesskey", "autocapitalize", "autofocus", "class", "contenteditable",
            "dir", "draggable", "enterkeyhint", "hidden", "id", "inert", "inputmode",
            "is", "lang", "nonce", "popover", "slot", "spellcheck", "style",
            "tabindex", "title", "translate", "writingsuggestions",
            "accept", "action", "align", "alt", "async", "autocomplete",
            "autoplay", "charset", "checked", "cite", "cols", "colspan",
            "content", "controls", "coords", "crossorigin", "datetime", "decoding",
            "default", "defer", "dirname", "disabled", "download",
            "enctype", "for", "form", "formaction", "formenctype", "formmethod",
            "formnovalidate", "formtarget", "headers", "height", "high", "href",
            "hreflang", "http-equiv", "integrity", "kind", "label", "list",
            "loading", "loop", "low", "max", "maxlength", "media", "method",
            "min", "minlength", "multiple", "muted", "name", "nomodule",
            "novalidate", "open", "optimum", "pattern", "ping", "placeholder",
            "playsinline", "popovertarget", "popovertargetaction", "poster",
            "preload", "readonly", "referrerpolicy", "rel", "required",
            "reversed", "rows", "rowspan", "sandbox", "scope", "selected",
            "shape", "size", "sizes", "span", "src", "srcdoc", "srclang",
            "srcset", "start", "step", "target", "type", "usemap", "value",
            "width", "wrap",
            "role",
            "vi",
        )
    }

    private suspend fun summary(args: Map<String, Any?>, receiver: Any = Any()): String {
        val expires = parseExpires(args, "summary")
        val managed = resolveSession(args, receiver)

        return managed.withLock {
            // The active page's FRESH snapshot — see the contract at the bottom of this file.
            val page = snapshotPageFor(managed, requestedUrl = null, expires)
            val document = parseSnapshotPage(managed, page, noCache = true)

            val registry = PageSummaryAlgorithmRegistry.instance
            val algorithmId = paramString(args, "algorithm", "summary", required = false)
                ?.trim()?.takeIf { it.isNotEmpty() }
            val algorithm = registry.resolve(algorithmId)
                ?: throw IllegalArgumentException(
                    if (algorithmId != null) {
                        "Unknown summary algorithm '$algorithmId'. " +
                            "Available: ${registry.availableIds().joinToString(", ")}"
                    } else {
                        "Default summary algorithm '${registry.defaultId()}' " +
                            "(configured via ${PageSummaryAlgorithmRegistry.CONFIG_KEY_DEFAULT_ALGORITHM}) " +
                            "is not registered. Available: ${registry.availableIds().joinToString(", ")}"
                    }
                )
            algorithm.generate(PageSummaryInput(document, page.url, document.title))
        }
    }

    /**
     * List the page summary algorithms available to [summary] as a JSON array.
     *
     * Reads only the global [PageSummaryAlgorithmRegistry], so it neither needs
     * nor resolves a session — the CLI `htmlsnapshot algorithms` subcommand and
     * MCP clients without an active page can call it directly.
     */
    private fun algorithms(): String {
        val mapper = pulsarObjectMapper()
        val array = mapper.createArrayNode()
        val registry = PageSummaryAlgorithmRegistry.instance
        registry.list().forEach { algorithm ->
            array.addObject().apply {
                put("id", algorithm.id)
                put("displayName", algorithm.displayName)
                put("description", algorithm.description)
                put("version", algorithm.version)
                put("builtin", algorithm.builtin)
                put("default", algorithm.id == registry.defaultId())
            }
        }
        return mapper.writeValueAsString(array)
    }

    private suspend fun inspect(args: Map<String, Any?>, receiver: Any = Any()): String {
        val expires = parseExpires(args, "inspect")
        val selector = paramString(args, "selector", "inspect", required = false, default = ":root")?.ifEmpty { ":root" } ?: ":root"
        val maxMatches = paramInt(args, "max", "inspect", required = false, default = 20) ?: 20
        val maxDepth = paramInt(args, "depth", "inspect", required = false, default = 5) ?: 5

        // Validate before the capture, for two reasons: a typo must not cost a snapshot, and
        // `inspectDocument` evaluates the selector through an engine that swallows the parse
        // failure — an unparsable selector would otherwise be treated as "matched nothing" and
        // silently answered with an auto-discovered pattern instead of an error.
        requireParsableSnapshotSelector(selector)

        val managed = resolveSession(args, receiver)

        return managed.withLock {
            // The active page's FRESH snapshot — see the contract at the bottom of this file.
            val document = parseSnapshotPage(
                managed, snapshotPageFor(managed, requestedUrl = null, expires), noCache = true
            )

            val payload = inspectDocument(document, selector, maxMatches, maxDepth)

            // The payload says which selector was analysed, never how many elements the caller's own
            // selector matched, and its truncation hints are standalone element references rather than
            // container-relative paths — see [annotateInspectPayload] for both.
            annotateInspectPayload(document, payload)
        }
    }

    /**
     * Extract the main article content from the HTML snapshot using a Readability-style heuristic
     * (deterministic, no LLM).
     *
     * @param args `url` (optional) — the page to read.
     *   - Without it: a fresh snapshot of the **active page** (the live tab is captured first, then
     *     read), so the article is the one the tab shows right now.
     *   - With it: that url's **own** stored copy, or an independent read-only load when the store has
     *     nothing (loaded on the shared scrape session — the caller's tab is never navigated).  A url
     *     the tab does not show cannot be captured — a capture labels the document with the tab's own
     *     url — so the requested url's row is never filled with the tab's document.
     *     (This is the trap the old code fell into: its fallback called `capture(driver, url)`, so
     *     `readability <other-url>` stored the live tab's document — and returned its article — under
     *     `<other-url>`, poisoning every later lookup of that url.)
     *
     * @return JSON with title, byline, siteName, excerpt, length, confidence,
     *   textContent and cleaned article content HTML.
     */
    private suspend fun readability(args: Map<String, Any?>, receiver: Any = Any()): String {
        val managed = resolveSession(args, receiver)

        return managed.withLock {
            val requestedUrl = paramString(args, "url", "readability", required = false)
                ?.takeIf { it.isNotBlank() }
            val expires = parseExpires(args, "readability")

            val page = snapshotPageFor(managed, requestedUrl, expires)
            val document = parseSnapshotPage(managed, page, noCache = true)

            val result = ReadabilityExtractor().extract(document.document)
                ?: throw IllegalArgumentException(
                    "No readable article content found on this page (text below threshold or no article-like structure). " +
                        "Try a page with substantial text, or use `htmlsnapshot get text \"<selector>\"` for explicit extraction."
                )

            readabilityPayload(result, page.url).toString()
        }
    }

    /**
     * The `html_snapshot readability` payload: the nine fields of [ReadabilityResult]
     * plus the page URL the extractor could not know.
     *
     * Extracted from the `withLock` block so the shape the contract promises can be
     * tested without a session — [ToolResultSchemas.HTML_SNAPSHOT_READABILITY]
     * describes exactly this, and `HTMLSnapshotResultSchemaTest` drives it with a
     * real `ReadabilityExtractor` result.
     */
    internal fun readabilityPayload(result: ReadabilityResult, fallbackUrl: String): ObjectNode =
        pulsarObjectMapper().createObjectNode().apply {
            put("url", result.url.ifBlank { fallbackUrl })
            put("title", result.title)
            put("byline", result.byline)
            put("siteName", result.siteName)
            put("excerpt", result.excerpt)
            put("length", result.length)
            put("confidence", result.confidence)
            put("textContent", result.textContent)
            put("content", result.content)
        }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun requireSessionId(args: Map<String, Any?>): String {
        return args["sessionId"]?.toString()
            ?: throw IllegalArgumentException("Missing required parameter: sessionId")
    }

    /**
     * The `expires` window of a read: how old a stored snapshot of the active page may be before the
     * read captures the live page instead ([DEFAULT_EXPIRES] when the caller passed nothing).
     *
     * Read by every method of the read half of the family, so the option means the same thing
     * everywhere; see [parseExpiresValue] for the accepted values.
     */
    private fun parseExpires(args: Map<String, Any?>, functionName: String): Duration =
        parseExpiresValue(
            paramString(args, "expires", functionName, required = false, default = DEFAULT_EXPIRES),
            functionName,
        )
}

// =========================================================================
// The html snapshot family's contract: a fresh snapshot, then the operation
//
// This family is about the page the session is SHOWING, so every command
// captures the active tab first — serializing the document the tab already
// shows, without navigating — and then works on that snapshot:
//
//   * `capture` returns the snapshot: page metadata, interactive elements,
//     link groups;
//   * `get`, `get all`, `export`, `summary`, `inspect`, `readability` and
//     `query` consume it, so a read sees form submissions, SPA updates and
//     `eval` mutations with no capture of its own.
//
// The capture is always keyed by the ACTIVE TAB's own normalized url, never by
// a url the caller passed.  A url the tab does not show therefore cannot be
// captured, and that target keeps the read-only path: the stored copy of that
// url, or an independent read-only load when the store has nothing — so nothing
// is ever filed under the requested url.
//
// The distinction matters because the underlying documents differ: the stored
// page is what the fetch pipeline produced, while form submissions, toggles and
// `eval` mutations exist only in the interactive tab.  Reads used to capture
// implicitly *under the requested url*, which is why `readability <other-url>`
// could return the tab's document as if it were `<other-url>` and poison that
// url's store row.  The fix is not "never capture on a read" — a read must see
// the page as it is now — it is "capture, keyed by the tab's own url".
//
// The one caller-requested exception is `expires`: a read told that a stored
// snapshot may be up to N old serves that snapshot WITHOUT capturing, because
// the caller asked for the previous snapshot version rather than the live page.
// `expires 0s` (the default) reuses nothing, so the live-snapshot contract above
// is what every read does unless it is asked otherwise.
// =========================================================================

// =========================================================================
// Field extraction (text / textcontent / html / outerhtml / attr)
//
// File-level so the exact field semantics are unit-testable against a plain
// jsoup document, without a browser session.
// =========================================================================

/**
 * Reject a CSS selector the PowerCSS selector engine cannot parse, naming the selector and the
 * underlying parse error.
 *
 * Without this check a typo (`article[[`, `div:not(`, `p > >`) is indistinguishable from a valid
 * selector that matches nothing: `FeaturedDocument.select` parses through the engine's
 * `parseOrNull`, which **swallows** the parse failure (it logs it and returns an empty result), so
 * every read answered `[]` / "No elements matched" with a success status — and the CLI then told
 * the user "the element is simply not there", sending them to look for a missing element instead of
 * a missing bracket.
 *
 * The selector is parsed with the very parser the evaluation uses
 * ([ai.platon.pulsar.dom.select.PowerQueryParser]), so a PowerCSS extension (`:expr(…)`) stays
 * valid: only what the engine itself would refuse is rejected here.
 *
 * @throws IllegalArgumentException when [selector] cannot be parsed as a selector.
 */
internal fun requireParsableSnapshotSelector(selector: String) {
    try {
        PowerQueryParser.parse(selector)
    } catch (e: Exception) {
        val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
        throw IllegalArgumentException(
            "Invalid CSS selector \"$selector\": $detail. " +
                "A selector the CSS engine cannot parse is a syntax error, not a selector that matched " +
                "nothing — fix the selector (or drop it to use the default :root) and retry."
        )
    }
}

/**
 * Read ONE field from the first element matching [selector] (querySelector
 * semantics). Returns "" when nothing matches.
 *
 * - `text` — jsoup `text()`: whitespace-normalized combined text.
 * - `textcontent` — jsoup `wholeText()`: the RAW, unnormalized textContent
 *   (original whitespace/newlines kept). Neither field can recover text the
 *   site itself truncated in the HTML source; an attribute (e.g. `title`) or
 *   the detail page is the only source for that.
 * - `html` — the element's inner HTML.
 * - `outerhtml` — the element ITSELF, markup included (`<article class="…">…</article>`),
 *   which is what "the HTML of the container" means.
 * - `attr` — an attribute value; with [absoluteUrls], URL-valued attributes
 *   are resolved against the document base URI.
 */
internal fun extractSnapshotField(
    document: FeaturedDocument,
    field: String,
    selector: String,
    attrName: String?,
    absoluteUrls: Boolean
): String {
    val element = document.selectFirstOrNull(selector) ?: return ""
    return readSnapshotField(element, field, attrName, absoluteUrls)
}

/**
 * A page of extracted values together with the count the page was sliced from.
 *
 * @property totalMatches how many elements the selector matched, measured **before**
 *   `offset`/`limit` — the number that answers "does this selector match N elements?".
 * @property values the extracted slice, in document order.
 */
internal data class SnapshotFieldPage(
    val totalMatches: Int,
    val values: List<String>,
    val offset: Int,
    val limit: Int,
)

/** All-elements (querySelectorAll) variant of [extractSnapshotField], paginated. */
internal fun extractSnapshotFields(
    document: FeaturedDocument,
    field: String,
    selector: String,
    attrName: String?,
    absoluteUrls: Boolean,
    offset: Int,
    limit: Int
): List<String> = extractSnapshotFieldPage(document, field, selector, attrName, absoluteUrls, offset, limit).values

/**
 * [extractSnapshotFields] plus the count of the elements the selector matched **before** pagination.
 *
 * The slice alone cannot answer "how many elements does this selector match?" — that is the whole
 * reason the total travels beside it (see `scrape_all`'s `includeMeta`).
 */
internal fun extractSnapshotFieldPage(
    document: FeaturedDocument,
    field: String,
    selector: String,
    attrName: String?,
    absoluteUrls: Boolean,
    offset: Int,
    limit: Int
): SnapshotFieldPage {
    val elements = document.select(selector)
    val paginated = if (offset > 0) elements.drop(offset) else elements
    val limited = if (limit > 0) paginated.take(limit) else paginated
    return SnapshotFieldPage(
        totalMatches = elements.size,
        values = limited.map { element -> readSnapshotField(element, field, attrName, absoluteUrls) },
        offset = offset,
        limit = limit,
    )
}

/** The per-element half of [extractSnapshotField] / [extractSnapshotFields]. */
private fun readSnapshotField(
    element: org.jsoup.nodes.Element,
    field: String,
    attrName: String?,
    absoluteUrls: Boolean
): String = when (field) {
    "text" -> element.text()
    "textcontent" -> element.wholeText().trim()
    "html" -> element.html()
    "outerhtml" -> element.outerHtml()
    "attr" -> readSnapshotAttribute(element, attrName!!, absoluteUrls)
    else -> ""
}

/**
 * HTML/SVG attributes whose value is a URL reference (HTML living standard,
 * plus a few deprecated-but-still-encountered ones). jsoup's `absUrl()` makes
 * NO such distinction itself — it happily resolves `new URL(base, "51.77")`
 * into `https://host/51.77` — so the caller must restrict resolution to this
 * set or `--absolute` corrupts non-URL attributes.
 */
private val URL_VALUED_ATTRIBUTES: Set<String> = setOf(
    "href", "xlink:href",
    "src", "action", "formaction", "data", "cite", "poster",
    "background", "longdesc", "manifest", "profile", "codebase", "archive"
)

/**
 * Read an attribute value. By default jsoup returns the RAW, often relative
 * value (`catalogue/x/index.html`); [absoluteUrls] resolves URL-valued
 * attributes (see [URL_VALUED_ATTRIBUTES]) against the document base URI (the
 * live page URL for live reads). Non-URL attributes are returned verbatim,
 * and values jsoup cannot resolve fall back to the raw value, so the flag
 * never corrupts or blanks out a legitimate attribute.
 */
private fun readSnapshotAttribute(
    element: org.jsoup.nodes.Element,
    attrName: String,
    absoluteUrls: Boolean
): String {
    val raw = element.attr(attrName)
    if (!absoluteUrls || attrName.lowercase() !in URL_VALUED_ATTRIBUTES) return raw
    return element.absUrl(attrName).ifBlank { raw }
}

/**
 * Text-analysis marker attributes the Pulsar browser runtime
 * (`js/__pulsar_utils__.js` in the pulsar-browser dependency) emits into the
 * serialized HTML:
 *
 * - `lz` — `"1"` marks a text-bearing element whose type was first seen on a
 *   non-initial pass (i.e. the text appeared after load — "lazy").
 * - `tp` — `"st"` (short text) or `"nm"` (number-like short text), the
 *   element's classified text type.  Runtime-internal: the serializer does not
 *   emit it, so it normally appears only if a caller hand-writes it.
 *
 * These are runtime bookkeeping, not the site's markup, so the html snapshot
 * family strips them at parse time.  The `vi` boxes and the `normalizedURI`
 * link are wanted annotations and stay.
 */
internal val RUNTIME_TEXT_MARKER_ATTRIBUTES: Set<String> = setOf("lz", "tp")

/**
 * Remove Pulsar runtime text-analysis markers ([RUNTIME_TEXT_MARKER_ATTRIBUTES])
 * from a parsed document. In place; preserves every other attribute,
 * including the wanted `vi` boxes and the `normalizedURI` head link.
 */
internal fun stripRuntimeTextMarkers(document: org.jsoup.nodes.Document) {
    for (name in RUNTIME_TEXT_MARKER_ATTRIBUTES) {
        document.select("[$name]").forEach { it.removeAttr(name) }
    }
}

// =========================================================================
// Capture metadata (html snapshot family)

/**
 * Build the html snapshot capture metadata JSON from a parsed [document].
 *
 * Pure function — the output structure consumed by downstream get / get all / inspect / export /
 * summary and the CLI's metadata rendering.  Only `capture` *returns* it (the reads in this family
 * work on the same snapshot but return their own results — see the contract at the bottom of this
 * file).
 *
 * ## Coordinate contract
 *
 * `interactiveElements[].box` is the runtime's `vi` value: a document-absolute box (origin = the
 * document's top-left corner, unaffected by scrolling) on base 4.11.31+. The payload states this
 * instead of leaving consumers to guess:
 *
 * - `boxSpace: "document"` — the space of every `box` in this payload;
 * - `schemaVersion: 2` — the version that introduced the field. A payload **without** `boxSpace`
 *   is schema 1, whose `vi` boxes were measured relative to the body border box ("body" space);
 *   old data must be interpreted that way, never as the current document space.
 * - `scrollTopAtCapture` — the scroll offset at capture time (when readable). Not needed to read a
 *   document-space box, but it is what converts one to the viewport coordinates `mousemove`
 *   expects, and it is the only record of the scroll position the capture saw.
 *
 * @param url The document URL: the normalized url, which is the store identity.
 * @param href The browser-facing address of the document (the raw url, query and fragment included).
 * @param sizeBytes Serialized content length.
 * @param capturedAt Capture timestamp (ISO-8601).
 * @param contentType The document content type.
 * @param scrollTopAtCapture The window's `scrollY` at capture time, or null when it could not be read.
 */
internal fun htmlSnapshotMetadataJson(
    document: FeaturedDocument,
    url: String,
    href: String,
    sizeBytes: Long,
    capturedAt: String,
    contentType: String,
    scrollTopAtCapture: Double? = null,
): String {
    val imageCount = document.select("img").size
    val linkCount = document.select("a").size

    val interactiveSelector = "a[href], button, input:not([type=hidden]), select, textarea, " +
            "details, summary, " +
            "[role=button], [role=link], [role=checkbox], [role=radio], " +
            "[role=tab], [role=menuitem], [role=switch], [role=combobox], " +
            "[role=searchbox], [role=textbox], [role=slider], [role=spinbutton], " +
            "[role=option], [role=treeitem], " +
            "[tabindex]:not([tabindex=\"-1\"]), [contenteditable=true], " +
            "[onclick], [onkeydown], [onsubmit]"
    val maxInteractive = 100
    val allInteractive = document.select(interactiveSelector).take(maxInteractive * 2)
    val weighted = computeInteractiveWeights(allInteractive).take(maxInteractive)
    val interactiveElements = weighted.map { (el, weight, tier) ->
        val obj = pulsarObjectMapper().createObjectNode()
        obj.put("ref", buildElementRef(el))
        val box = el.attr("vi")
        if (box.isNotBlank()) obj.put("box", box)
        val ownText = truncateText(el.text().trim())
        if (ownText.isNotBlank()) obj.put("text", ownText)
        obj.put("weight", weight)
        obj.put("tier", tier)
        obj.put("semanticGroup", findSemanticGroup(el))
        obj
    }

    val linkGroups = PageSummaryIndexService.detectLinkGroups(document)

    return pulsarObjectMapper().createObjectNode().apply {
        put("url", url)
        put("href", href)
        put("sizeBytes", sizeBytes.toString())
        put("capturedAt", capturedAt)
        put("contentType", contentType)
        put("title", document.title)
        put("imageCount", imageCount)
        put("linkCount", linkCount)
        // Coordinate contract (see the KDoc): label the space of every `box`
        // below, and keep the schema version so old payloads can be told apart.
        put(BoxContract.FIELD_SCHEMA_VERSION, BoxContract.SCHEMA_VERSION)
        put(BoxContract.FIELD_SPACE, BoxSpace.DOCUMENT.wireName)
        scrollTopAtCapture?.let { put(BoxContract.FIELD_SCROLL_TOP, it) }
        putArray("interactiveElements").addAll(interactiveElements)
        if (linkGroups.isNotEmpty()) {
            set<ArrayNode>("linkGroups", linkGroupsToJson(linkGroups))
        }
    }.toString()
}
