---
title: "HTML Snapshot — Static DOM Extraction, Inspection & X-SQL Querying"
description: "Reference for htmlsnapshot commands (capture, get, query, summary, export, grep, inspect). Extract structured data from the captured DOM — an annotated serialization of the page, not its View-Source — via CSS selectors and X-SQL queries."
tier: catalog
---

# HTML Snapshot — Static DOM Extraction, Inspection & X-SQL Querying

## Overview

The `htmlsnapshot` family operates on a **static HTML snapshot** — the current page's DOM serialized with its capture annotations and parsed into a queryable DOM. It is *not* the page's View-Source: every element carries a `vi="x y w h"` visual box and `<head>` gains synthetic `<link>` elements during serialization (see Export). Unlike interactive `snapshot` (accessibility-tree refs for `click`/`type`/`fill`), `htmlsnapshot` extracts structured data via CSS selectors and X-SQL queries.

## Comparison: snapshot vs htmlsnapshot

| Feature | `snapshot` | `htmlsnapshot` |
|---|---|---|
| Data source | Accessibility tree | Raw HTML DOM |
| Element addressing | Refs (`e5`) | CSS selectors only |
| X-SQL support | No | Yes (`query`) |
| Interactive element list | No | Yes (`htmlsnapshot` capture returns interactiveElements) |
| Selector discovery | No | Yes (`inspect`) |
| Output | YAML accessibility tree | HTML (`export`), structured data (`get`/`query`/`inspect`) |

## Commands

```bash
browser4-cli htmlsnapshot                                # capture the active tab and return its metadata (the same capture every htmlsnapshot command runs)
browser4-cli htmlsnapshot get <field> [selector] [name] [--absolute] [--page N] [--page-size N] [--all] [--expires DUR]  # read text/textcontent/html/attr via CSS from a fresh snapshot of the active page; html paginated at 2K lines, text not paginated
browser4-cli htmlsnapshot query [url] --sql <query> [--format json|csv|table] [--expires DUR]  # X-SQL over the active page's fresh snapshot, or over an explicit url's stored page (see Query below)
browser4-cli htmlsnapshot summary [--expires DUR]        # compressed page summary (WPSI) of the active page's fresh snapshot
browser4-cli htmlsnapshot export [--file <path>] [--clean] [--expires DUR]  # save a fresh snapshot of the active page to a file
browser4-cli htmlsnapshot get all <field> [selector] [name] [--offset N] [--limit N] [--absolute] [--page N] [--page-size N] [--all] [--expires DUR]  # read ALL matches; html paginated at 2K lines, text not paginated
browser4-cli htmlsnapshot grep [OPTIONS] <pattern> [--page N] [--page-size N] [--all] [--expires DUR]  # search a fresh snapshot of the active page with regex; paginated by default (2K lines)
browser4-cli htmlsnapshot inspect [selector] [--max N] [--depth D] [--expires DUR]  # analyze a fresh snapshot of the active page, suggest CSS selectors
browser4-cli htmlsnapshot readability [url] [--text-only] [--page N] [--page-size N] [--all] [--expires DUR]  # one-step article extraction from the active page (or an explicit url's stored page); no LLM, no selectors
```

`htmlsnapshot` (capture) serializes the document the active tab is showing, stores it under that tab's normalized URL, and returns enriched metadata including image/link counts and a list of interactive elements (with tag, class, id, aria attributes, and bounding box).

**Every command works on a fresh snapshot of the active page.** A command first *captures* the active tab — serializing the document the tab already shows, without navigating — and then operates on that snapshot:

- `htmlsnapshot` (capture) **returns** the snapshot's metadata;
- `get` / `get all` / `inspect` / `summary` / `grep` / `export` / `query` / `readability` **consume** it.

So a read already sees the page as it is right now — form results, SPA updates, `eval` mutations, login state — with no separate capture. Two consequences are worth knowing:

1. **A read of the active page also archives it**, under the tab's own normalized URL, overwriting the stored copy (the capture rides on `-expires 0s`, a *cache* flag, not a reload — capture never navigates).
2. **A read never files a document under a URL you passed.** A URL the tab does not show cannot be captured, so `readability <url>` and `query <url>` keep the read-only path: that URL's own stored copy, or an independent read-only load when the store has nothing.

> **Note:** a read resolves its target from the browser's current URL (after any redirects/navigations), so `get` / `get all` / `summary` / `inspect` / `export` always describe the page the tab is on now, and re-running a read is how you see a page that changed in the tab.

### `--expires` — read the tab, or read the store

Every read accepts `--expires <dur>` (alias `-expires`, default `0s`), with the same meaning as the load option: **how old the stored snapshot of the active page may be before the read takes a new one.**

| Value | What the read serves |
|---|---|
| `--expires 0s` (default) | The **live page**: the tab is captured first, exactly as described above. Nothing stored is reused. |
| `--expires 1d` | The **stored snapshot** while it is younger than a day — the read never touches the tab, so it works on the *previous* snapshot version. When the store has nothing, or its copy is older than the window, the read captures the live page as usual. |

```bash
# Capture once, then keep reading that exact stored version even while the tab changes
browser4-cli htmlsnapshot
browser4-cli htmlsnapshot get text ".price" --expires 1d
browser4-cli htmlsnapshot query --sql @query.sql --expires 30m
```

- Prefer `--expires 0s` over the older `-refresh` spelling in scripts: it says *do not reuse a stored copy* and never implies the page is re-fetched.
- Durations use the `LoadOptions` grammar: `0`, `0s`, `500ms`, `30s`, `10m`, `2h`, `1d`, or ISO-8601 (`PT30S`, `P1D`). A bare non-zero number (`--expires 5`) is **rejected** — `LoadOptions` reads `5` as its always-expired sentinel, so accepting it would silently mean `0s`.
- `--expires` governs the **active page** only. A read aimed at a URL the tab does not show (`readability <url>`, `query <url>`) is already store-only and is never captured, so the option does not change it.
- `htmlsnapshot` / `htmlsnapshot capture` has no `--expires`: a capture always writes the live document, which is its purpose. Use a read when you want the stored copy.


## Get — Extract data via CSS selectors

Only CSS selectors are accepted — element refs (`e5`) are rejected.

```bash
# First match only (querySelector semantics)
browser4-cli htmlsnapshot get <text|textcontent|html|outerhtml|attr> <selector> [name] [--absolute]

# All matches (querySelectorAll semantics)
browser4-cli htmlsnapshot get all <text|textcontent|html|outerhtml|attr> <selector> [name] [--offset N] [--limit N] [--absolute]
```

| Field | Description | Requires `name`? |
|---|---|---|
| `text` | Normalized text of the matched element(s) — whitespace runs collapsed and trimmed (jsoup-style) | No |
| `textcontent` | Raw `textContent` of the matched element(s) — original whitespace and line breaks preserved, only end-trimmed. Neither field is a rendered-text (`innerText`) read, so CSS overflow does not clip them | No |
| `html` | Inner HTML of matched element(s) | No |
| `outerhtml` | The matched element **itself**, wrapper tag and classes included (`<article class="product_pod">…</article>`) — the field for "the HTML of the container"; `html` would drop the `<article …>` element | No |
| `attr` | Raw value of a named attribute (often a *relative* URL for `href`/`src`); add `--absolute` to resolve URL-valued attributes against the page URL | **Yes** (3rd argument) |

Neither `text` nor `textcontent` can recover text that is truncated in the page HTML itself (e.g. ellipsized titles); read the full value from the attribute holding it (e.g. `htmlsnapshot get attr h3 a title`). `--absolute` only affects URL-valued attributes (`href`, `src`, `action`, …); other attributes such as `title` are always returned verbatim.

**`get` returns only the first match.** For multiple results, use `htmlsnapshot get all` (returns a JSON array) or `htmlsnapshot query`.

> **Warning:** Correlating multiple fields: Each `get all` call scans the whole document independently — running `get all text ".title"` and `get all text ".price"` produces two unaligned arrays (different lengths, different order). To extract correlated fields (title + price + URL per item), use `htmlsnapshot query` with X-SQL's `DOM_LOAD_AND_SELECT` scoped to a parent container. See the [list-page scraping pattern](x-sql-dom-load-select.md#dom_load_and_select).

### `get` (single)

```bash
browser4-cli htmlsnapshot get text ".product-title"
browser4-cli htmlsnapshot get attr ".product-image" data-src
```

### `get all` (multiple)

Returns a JSON array of strings.  Supports `--offset` (skip first N) and `--limit` (max results).

**Element counts:** human output ends with a count line — `N elements matched.` (`1 element matched.` for a single match), and **`K of N elements matched.`** when `--offset`/`--limit` returned only part of the matches. That `N` is the selector's *total* match count, measured before the slice, so the line stays the reliable "does my selector match N elements?" answer even when paginating. `--json` reports the same two numbers: `match_count` (total) and `returned_count` (the slice). Do **not** use `grep -c` for this — it counts matching *lines* of HTML, which coincides with the element count only on pretty-printed one-element-per-line markup and returns 1 for minified HTML.

**Human output is one numbered value per line** (`get all` only): `   1. Books to Scrape`, `   2. …` — a 93-element result reads top-to-bottom instead of scrolling sideways through one JSON line. Values are printed verbatim, so an empty value is an empty item after its index (a matched element whose field is empty, not a missing row). `--json` (and `--quiet`) keep the raw JSON array of strings for scripts.

**A selector that cannot be parsed is an error, not an empty result:** `htmlsnapshot get all text "article[["` fails with `Invalid CSS selector "article[[" …` and a non-zero exit code. A malformed selector never reaches you as "No elements matched" — that message means the selector is valid and the page simply has no such element.

```bash
browser4-cli htmlsnapshot get all text "h2 a"                  # all product titles
browser4-cli htmlsnapshot get all attr "h2 a" href             # raw, often relative links
browser4-cli htmlsnapshot get all attr "h2 a" href --absolute  # links resolved against the page URL
browser4-cli htmlsnapshot get all attr ".product-image" src --absolute  # all absolute image URLs
browser4-cli htmlsnapshot get all text ".result" --limit 5     # first 5 results
browser4-cli htmlsnapshot get all text ".result" --offset 10   # skip first 10
```

### Troubleshooting empty results

If `htmlsnapshot get` returns an empty string when the page clearly has matching elements:

1. **Check the page and the selector first** — the read captured the tab first, so the snapshot *is* the page as it is now; an empty result means the selector did not match it. If the content arrives asynchronously, wait for it (`wait "<css>"`) and read again
2. **Verify the CSS selector** with `htmlsnapshot inspect "<selector>"` (shows the match count) or bare `htmlsnapshot inspect` (auto-discovers patterns); `htmlsnapshot grep <pattern>` only searches captured HTML *text* — the annotated serialization, not the page's View-Source — and its pattern is a Rust regex, not a CSS selector
3. **Use `htmlsnapshot query` or `htmlsnapshot get all`** for multiple results or complex queries
4. **Check page load:** ensure the page finished loading before the capture (AJAX content may take time)

## Query — X-SQL over the stored page

The `--sql` flag is **required**. Use `@url` as a placeholder for the target URL.

X-SQL uses the **H2 database** SQL dialect with DOM UDFs. Only simple `SELECT ... FROM DOM_LOAD_AND_SELECT(url, cssQuery)` queries are supported — no CTEs, subqueries, `EXPLODE`, or joins.

> **`query` refreshes the active page first: it captures the tab, then queries that snapshot.**
> - **No URL argument, or a URL matching the page the session is showing:** the query
>   captures the active tab, then runs over the snapshot it just took — so login
>   state, SPA updates and `eval` mutations are visible without a separate
>   `htmlsnapshot` capture.
> - **An explicit URL of another page (with or without a session):** the SQL runs
>   over that URL's stored copy; when the store has nothing for it, the page is
>   fetched independently through the read-only scrape path (no session state).
>   This is the offline/corpus path — querying pages that are not open in any
>   session still works without a browser. A URL the tab does not show cannot be
>   captured, so the tab's document is never filed under it.
>
> The same contract holds for every other read (`get` / `get all` / `inspect` /
> `summary` / `grep` / `export` / `readability`): a read of the active page
> captures it first and then serves that snapshot; a read of another URL serves
> that URL's stored copy. A `query` run without an explicit URL argument always
> targets the current page URL.

> **Important:** `@url` must appear **unquoted** in SQL. `SQLTemplate.createSQL(url)` handles escaping internally.
> - ✅ `FROM DOM_LOAD_AND_SELECT(@url, ':root')`
> - ❌ `FROM DOM_LOAD_AND_SELECT('@url', ':root')`
> - ❌ `FROM DOM_LOAD_AND_SELECT('.', ':root')` — the literal `'.'` is not a valid URL. Use the `@url` placeholder to reference the current page.

### Four ways to provide the SQL query

**1. File (recommended — no shell escaping issues):**
Prefix the `--sql` value with `@` to read from a `.sql` file:

```bash
# Write query to file (no escaping needed)
cat > query.sql << 'SQLEOF'
SELECT
  DOM_BASE_URI(dom) AS url,
  DOM_FIRST_TEXT(dom, '#productTitle') AS title
FROM DOM_LOAD_AND_SELECT(@url, 'body')
WHERE DOM_FIRST_TEXT(dom, '#productTitle') != 'Sponsored'
SQLEOF

# Run it (add --format table for human-readable output — the default is a raw JSON envelope)
browser4-cli htmlsnapshot query "https://www.amazon.com/dp/B08PP5MSVB" --sql @query.sql --format table
```

> **Note:** X-SQL function names are case-insensitive. `DOM_FIRST_TEXT` and `dom_first_text` are equivalent. This reference uses UPPERCASE for clarity.

**2. Stdin (for piped/scripted workflows — also avoids quoting):**

```bash
cat query.sql | browser4-cli htmlsnapshot query --sql-stdin
# or
browser4-cli htmlsnapshot query --sql-stdin < query.sql
# with a URL
browser4-cli htmlsnapshot query "https://example.com" --sql-stdin < query.sql
```

**3. Base64 (transport-safe — no quoting, works across all platforms):**

```bash
# Encode once, pass anywhere without escaping
base64 -w0 query.sql > query.b64
browser4-cli htmlsnapshot query "https://example.com" --sql @query.b64 --sql-base64

# Or inline the base64 value directly
browser4-cli htmlsnapshot query "https://example.com" --sql "$(base64 -w0 query.sql)" --sql-base64
```

**4. Inline (requires careful shell escaping on Windows):**

```bash
# Simple queries without quotes in selectors work inline:
browser4-cli htmlsnapshot query --sql "
  SELECT DOM_BASE_URI(dom) AS url, DOM_FIRST_TEXT(dom, 'h1') AS title
  FROM DOM_LOAD_AND_SELECT(@url, 'body');
"

# Queries with quoted selectors or != require escaping — prefer @file, --sql-stdin, or --sql-base64
```

### Output format and exit codes

Default output is the **raw JSON response envelope** (statusCode, status,
resultSet, …) — machine-readable but noisy. Pick a friendlier format with
`--format`:

```bash
browser4-cli htmlsnapshot query "https://example.com" --sql @query.sql --format table  # aligned table + "N rows returned."
browser4-cli htmlsnapshot query "https://example.com" --sql @query.sql --format csv    # CSV rows
browser4-cli htmlsnapshot query "https://example.com" --sql @query.sql --result-only   # just the resultSet (JSON)
browser4-cli htmlsnapshot query "https://example.com" --sql @query.sql --format json   # explicit raw envelope (default)
browser4-cli htmlsnapshot query "https://example.com" --sql @query.sql --format csv -o rows.csv  # same CSV, written to a file
```

| Flag | What prints to stdout |
|---|---|
| *(none)* / `--format json` | Raw JSON response envelope — `statusCode`, `status`, `message`, `resultSet` … (machine-readable default) |
| `--format table` | Aligned column table + a `N rows returned.` summary line (human-readable) |
| `--format csv` | CSV rows (pipe to a file: `browser4-cli htmlsnapshot query … --format csv > rows.csv`) |
| `--result-only` | Just the JSON `resultSet` array (drop the envelope; combine with `--format table` for table output) |
| `-o <file>` / `--output-file <file>` | Nothing but `Output written to: <file>` — the payload (in the chosen `--format`) goes to the file. `-o` is the short form |

Exit codes (for scripts — don't parse stdout to detect errors):

- `0` — the response envelope reports success (`200`). An **empty** resultSet
  is still exit `0`: "no rows matched" is not an error.
- Nonzero — the server returned an **error envelope** with `statusCode >= 400`:
  `400 Bad Request` (X-SQL syntax error — the server `message` carries the H2
  parser detail), or `417 Expectation Failed` (a query/SQL error or the scrape
  session closed before the query executed — re-run, or use `htmlsnapshot get`
  / `eval` for simple extractions). Such an envelope still prints to stdout (or
  `--output-file`) so you can inspect it; key off the exit code. A `5xx` is not
  an envelope: the backend failed before a result set existed, so the command
  fails with `ERROR: [INTERNAL] … X-SQL query failed (500): <cause>` and prints
  no result set — an empty resultSet therefore only ever means "no rows matched".

To control caching or rendering, append load options to the URL (e.g. `https://example.com/page -i 1d -njr 3`).

## Summary, Export, Grep, Inspect, Readability

The analysis, archival and search commands — `summary` (and `algorithms`), `export`, `grep`,
`inspect` and `readability` — are documented in [htmlsnapshot-tools.md](htmlsnapshot-tools.md).

## Error Handling

- `htmlsnapshot` capture fails if backend is unreachable or page cannot be loaded.
- `htmlsnapshot get` / `get all` print a diagnostic ("No elements matched …") and exit `0` when the CSS selector matches nothing — consistent with `query`'s "no rows matched is not an error". A non-zero exit means the backend call failed: an element ref like `e5` (which `get` does not accept), a field outside `text`/`textcontent`/`html`/`attr`, or a **selector the CSS engine cannot parse** — `Invalid CSS selector "article[[" …`. A malformed selector is a syntax error, never an empty match: only a selector that parses can report "No elements matched".
- `htmlsnapshot query` exits nonzero on invalid X-SQL syntax (`400 Bad Request`), a missing `--sql`, or a server error envelope (any `4xx`, including `417 Expectation Failed`), or a `5xx` (the message carries the cause, e.g. `X-SQL query failed (500): …`). A `200` envelope with an empty resultSet ("no rows matched") is exit 0.
- `htmlsnapshot export` / `summary` / `inspect` / `readability` / `get` / `query` capture the active page first and then serve that snapshot (another URL's command serves that URL's stored copy, or an independent read-only load when the store has nothing). They fail only when the tab shows nothing archivable (about:blank, a non-http(s) document, a browser error page, or a dead session) or when there is no loaded page to resolve an explicit URL against. An unparsable `--expires` value fails the read by name (`Invalid expires value '5' for scrape …`) rather than being ignored.

## Notes

- `htmlsnapshot get` only accepts CSS selectors. For interactive element interaction, use the standard `snapshot` + ref-based commands.
- X-SQL queries through `htmlsnapshot query` follow the same constraints as `swarm query`. See [X-SQL reference](x-sql.md) for full function documentation.
- Every `htmlsnapshot` command **captures the active page first and then operates on that snapshot** — the family is about the page the tab is showing, so by default no command serves an older copy of it. `htmlsnapshot` (capture) *returns* the snapshot: it serializes the document the active tab is showing and stores it under the tab's **normalized** URL (the store identity), overwriting whatever the store held for that URL. That overwrite relies on the load option `-expires 0s` inside the capture call: it bypasses the process-wide page cache, because `persist` deliberately drops the content of a page whose shell came from that cache (a capture that skipped the cache bypass would report the new document while the store kept the old one). **`-expires 0s` here is a cache flag, not a reload** — capture never navigates, scrolls or re-fetches: the document always comes from the tab, so interactions, SPA state and `eval` mutations survive it, and every read command (`get`, `get all`, `inspect`, `summary`, `grep`, `export`, `query`, `readability`) sees them without a capture of its own. (It replaced the older `-refresh` spelling, which says the same thing — `-refresh` == `-expires 0s -ignoreFailure` — but reads like a page reload, which a capture never does.)
- The metadata `url` is the normalized identity; `href` is the raw address the tab reported (query and fragment included). The href is what the browser should be given when something has to be *opened*, the url is what everything is *looked up* by.
- `htmlsnapshot grep` performs matching **entirely client-side** in the CLI — the full HTML is fetched from the backend once, then all regex matching happens locally. No backend round-trips for the search itself.
- `htmlsnapshot` capture now returns enriched metadata: `imageCount`, `linkCount`, and `interactiveElements` (tag, class, id, aria attributes, bounding-box). The bounding box comes from the `vi` (visual-information) data the Browser4 runtime computes from the live layout and injects **while serializing** the HTML — `vi` itself is deliberately not a DOM attribute, so it only exists in HTML the driver serialized. The capture produces that data on demand, so a session that only navigated (`goto`, tab switch, form submission) still gets boxes, and `htmlsnapshot export` writes `vi` attributes for offline consumers.
- The capture metadata **labels the coordinate space** instead of leaving consumers to guess: `boxSpace: "document"` (the space of every `box` in the payload), `schemaVersion: 2` (the version that introduced the field), and `scrollTopAtCapture` when the offset could be read. A payload **without** `boxSpace` is schema 1: its `vi` boxes were measured relative to the `body` border box and must be interpreted that way. `box` values are document-absolute, so they survive scrolling but not a layout change — use `get box` (viewport space, and labeled `boxSpace: "viewport"`) or `snapshot --viewport-boxes` when the number feeds `mousemove`.
- The visual-information pass keeps its text-analysis markers (`tp="st"`/`tp="nm"` for short-text / number-like elements, `lz="1"` for text first seen on a later pass) **in runtime memory**, not on the live DOM: since base 4.11.31 the serializer writes them into the exported HTML only, and the html snapshot read path strips both at parse time — `get` / `get all` (including `field=html`), `inspect`, and `summary` never return them, and `export --clean` removes them with the other non-standard attributes. A plain `export` (no `--clean`) is an **annotated** archive and may still contain them, exactly as it contains `vi`; a page's own scripts can no longer observe them on the live DOM.
- Exported HTML also carries synthetic `<link>` elements in `<head>` — one per capture-meta entry, i.e. `<link rel="normalizedURI" href="…">` (the page URL after `PulsarSession.normalize()`, the store identity) and `<link rel="href" href="…">` (the browser-facing address) — injected during serialization the same way `vi` is, never present in the live DOM. Because they are appended at every serialization, a document captured repeatedly accumulates several `normalizedURI` links. Together with `vi`, they make the exported artifact self-describing — an offline consumer can tell both *where* each element sits and *which page* the document is — but they are also markup a naive consumer did not ask for, and `export --clean` keeps them (`link`/`rel`/`href` are standard), so filter `link[rel="normalizedURI"], link[rel="href"]` when the head must be pristine. (A subtree read through the driver, e.g. `outerHTML(selector)`, intentionally has no such link: the URL describes the document, not a fragment.)
- `htmlsnapshot inspect` computes relative CSS selectors using tag + class + id. It does not use AI — the algorithm is fully deterministic and based on structural recurrence across matching elements. When run without a selector (or any single-match selector like `:root`), **auto-discovery** finds the page's most prominent repeating content pattern automatically — no prior knowledge of the page's markup is needed.
- **Output pagination:** `get html` and `grep` paginate output by default at 2000 lines per page. `get all …` (any field) and the `text` / `textcontent` fields print in full, unpaginated. Use `--page N` for subsequent pages, `--page-size N` to change the page size, or `--all` to disable pagination entirely. Pagination is automatically skipped in `--json` and `--quiet` modes. Use `--all` when piping output to external tools.
