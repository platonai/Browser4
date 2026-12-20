---
title: "HTML Snapshot Tools — Summary, Export, Grep, Inspect, Readability"
description: "Use when you need the analysis, archival and search commands of the htmlsnapshot family: WPSI page summary, export, regex grep, selector inspect, and readability article extraction."
tier: catalog
---

# HTML Snapshot Tools — Summary, Export, Grep, Inspect, Readability

## Overview

The analysis, archival and search commands of the `htmlsnapshot` family. They share the snapshot contract documented in [htmlsnapshot.md](htmlsnapshot.md): every command captures the active page first (or serves the stored copy with `--expires <dur>`), and a command aimed at another URL reads that URL's stored copy.

## Quick Index

| Command | Returns | One-line description |
|---------|---------|----------------------|
| `htmlsnapshot summary` | WPSI YAML outline (or `--raw` content) | Compressed, AI-readable page summary with structure landmarks and selector hints |
| `htmlsnapshot algorithms` | algorithm table (or JSON) | List installed summarization algorithms (no page/session needed) |
| `htmlsnapshot export` | file path | Save the full annotated snapshot HTML to a file (`--clean` strips noise) |
| `htmlsnapshot grep` | matching lines | Client-side Rust-regex search over the captured HTML |
| `htmlsnapshot inspect` | sample structure + ranked selectors | Discover CSS selectors for recurring content patterns |
| `htmlsnapshot readability` | metadata header + article text | Deterministic, Readability-style article extraction (no LLM, no selectors) |

## Reference

### Summary — Web Page Summary Index (WPSI)

Generates a deterministic, AI-readable compressed page summary as a YAML file (typically <1% of the original HTML, but the compression ratio depends on page structure: text-heavy pages surrounded by boilerplate collapse dramatically, while compact, dense listing pages — many short repeated items with little surrounding markup — can leave the summary at a sizeable fraction of the original, so no fixed ratio is guaranteed). Includes page metadata, structure landmarks, key content nodes with CSS selector hints, list/table detection, and stats. Summarizes a **fresh snapshot of the active page** — the tab is captured first, so the summary is the page as it is now.

```bash
browser4-cli htmlsnapshot summary
browser4-cli htmlsnapshot summary --algorithm wpsi   # explicit built-in algorithm (default)
browser4-cli htmlsnapshot summary --expires 1d       # summarize the stored snapshot instead of the live page
browser4-cli htmlsnapshot summary --raw              # print the summary content, not the outline
browser4-cli htmlsnapshot summary -v                 # outline with internal scores and legend
```

**Page type (`- Type:` in the outline):** the classifier reports one of `Product Detail`, `Product Listing`, `Listing / Grid`, `Search Results`, `Article / Content`, `Login / Auth`, `Form Page`, `Media Page`, `Homepage`, `News / Content`, `Blog`, `Forum`, `Documentation`, `General Page`. A repeated multi-column card grid is a **listing** — `Product Listing` when it carries a price signal, `Listing / Grid` otherwise — even when every card is an `<article>` element (the books.toscrape.com product grid) or carries its own add-to-cart control; one buy box still classifies a page as `Product Detail`, so a detail page that also shows a "customers also viewed" rail keeps its type.

The summarization algorithm is **pluggable**. The built-in algorithm is `wpsi`; installed Browser4 plugins can contribute additional algorithm ids. List what is installed with:

```bash
browser4-cli htmlsnapshot algorithms          # human-readable table, the default is marked
browser4-cli htmlsnapshot algorithms --json   # raw JSON array (id/displayName/description/version/builtin/default)
```

`htmlsnapshot algorithms` needs no open page or session. An unknown `--algorithm <id>` fails with the list of available ids. Output of non-`wpsi` algorithms is printed verbatim (the full content is still saved to a file).

**Overriding the default algorithm:**
The server-side default can be changed with the Spring property
`browser4.htmlsnapshot.summary.algorithm=<id>` (e.g. in
`application.properties` or as a `-D` system property). After plugins are
wired, `PluginManager` applies the configured value so that plain
`htmlsnapshot summary` (no `--algorithm`) runs your algorithm. If the id
is not registered, summary calls fail fast with the available list.

### Export

Save full snapshot HTML to a local file. The exported HTML is pretty-formatted for direct use with tools like `grep`. Use `--clean` to produce a minimal HTML file suitable for LLM consumption — strips `<script>`, `<style>`, `<noscript>`, comments, and non-standard attributes while preserving semantic structure.

**The artifact is an annotated serialization, not the site's View-Source.** The annotation is written *while serializing* — the live DOM contains none of it (`eval "document.querySelectorAll('[vi]').length"` returns `0`) — and consists of:

- **`vi="x y w h"` on elements** — the element's visual box in CSS pixels (left top width height, space-separated), plus `tv0`, `tv1`, … for its text-node rects. Since base 4.11.31 the numbers are **document-absolute** (origin = the document's top-left corner, so they do not shift when the page scrolls); before that they were relative to the `body` border box. The serialized document labels the current space on the capture metadata input (`box-space="document"`); a document without that attribute is legacy body-relative data. This is what `inspect`/`summary` visual clustering reads, and `export --clean` deliberately keeps it: `vi` is on the `--clean` attribute allowlist, while the runtime `lz`/`tp` text markers are not.
- **Synthetic `<link>` elements in `<head>`** — one per capture-meta entry, typically `<link rel="normalizedURI" href="…">` (the page URL after normalization, i.e. the store identity) and `<link rel="href" href="…">` (the browser-facing address). They are appended on every serialization, so a document captured repeatedly accumulates several `normalizedURI` links.

Consequences for a consumer of the file: a pattern or selector sees tool-generated markup as well (`grep vi=` matches, `[vi]` selects every element), and the synthetic `<link>` elements reach the head of your copy. `--clean` strips scripts, styles, comments and non-standard attributes (`lz`/`tp` included) but keeps both `vi` and the injected links — filter `link[rel="normalizedURI"], link[rel="href"]` yourself when you need a pristine head.

```bash
browser4-cli htmlsnapshot export [--file page-snapshot.html] [--clean]
```

### Grep — Search snapshot HTML

Search the HTML snapshot HTML with regex patterns and grep-style output. Performs matching client-side (no backend changes) by fetching the HTML via `html_snapshot_export` then matching locally. What it searches is the **captured** HTML text — the annotated serialization described under Export, not the page's View-Source — so a pattern can match `vi="…"` boxes and the synthetic `<link rel="normalizedURI">`/`rel="href"` elements; the runtime `lz`/`tp` text markers are stripped before the search, and script/style *content* is stripped unless `--raw-html` is given.

```bash
browser4-cli htmlsnapshot grep [OPTIONS] <pattern>
```

#### Flags

| Flag | Description |
|------|-------------|
| `-i` | Case-insensitive matching |
| `-A N` | Show N lines after each match |
| `-B N` | Show N lines before each match |
| `-C N` | Show N lines before and after each match |
| `-v` | Invert match (select non-matching lines) |
| `-c` | Print only the count of matching **lines** (NOT a count of matched elements, and not a count of occurrences: against minified/single-line HTML it returns 1 however many times the pattern occurs; use `-o … \| wc -l` for occurrences, and `htmlsnapshot get all`'s count line / `match_count` for element counts) |
| `-o` / `--only-matching` | Print each matched part on its own line (GNU `grep -o`), one entry per **occurrence**, prefixed with the 1-based line it came from (`12:$19.99`) unless `--no-line-number`. This is how you count occurrences, since `-c` counts lines: `htmlsnapshot grep -o '[$][0-9.]+' \| wc -l`. Combined with `-v` it prints nothing and exits 1 (an inverted line has no matched part) |
| `-l` | Print only whether matches exist (grep-style "files-with-matches"; exits 0 if found) |
| `-F` | Treat pattern as a literal string, not regex |
| `-w` | Match only whole words (wraps pattern with `\b` word boundaries) |
| `-n` / `--line-number` | GNU grep `-n` compatibility — line numbers are printed by default, so `-n` is accepted and does nothing extra |
| `--no-line-number` | Suppress line numbers in output (line numbers are shown by default) |
| `--selector <CSS>` | Scope search to a specific CSS element (fetches inner HTML via `html_snapshot_scrape`; the fetched markup carries the `vi` boxes) |
| `--selector-all <CSS>` | Scope search to all elements matching the selector (querySelectorAll); each element's inner HTML is searched independently and results are annotated with the element index |
| `--raw-html` | Also search `<script>`/`<style>` **content** of the captured HTML (by default those tags are stripped to avoid JS false positives; this widens *what* is searched, it does not switch to the site's source) |
| `--page N` | Show page N of paginated output (default: 1) |
| `--page-size N` | Characters per page (default: 1024) |
| `--all` | Show all output, disabling pagination |

Line numbers are **on by default** (unlike GNU grep where you opt in with `-n`). `-n` is still accepted so GNU-grep muscle memory works — it is a no-op. Use `--no-line-number` to suppress the line-number prefix.

#### Regex dialect

Patterns are **Rust regex** (`regex` crate) matched **per line** — not POSIX/PCRE, and not shell globs:

- **Alternation** is `|` — `price|rating` matches "price" or "rating".
- **Anchors:** `^` and `$` anchor to the **start/end of a line** of the snapshot, not the whole document — a bare `$` matches every line, so it looks like "everything matched".
- **A literal `$`:** write it as `[$]` (e.g. `'[$][0-9]+\.[0-9]{2}'` matches "$19.99"). The escaped form `\$` is *also* accepted by the Rust regex engine (a `$` is a metacharacter, so escaping it is valid), but `[$]` is the portable habit — it survives any number of shell-quoting layers without ambiguity.
- `\b` word boundaries and `\s`/`\d`/`\w` classes work as in most engines; other backslash escapes may be invalid.
- **Literal text:** pass `-F` to match a string exactly with no regex interpretation (no anchors, no alternation, no escaping needed).
- `-E` (extended regexp) is accepted for `grep -E` compatibility — ERE-like behavior is already the default.

`snapshot grep` shares the same Rust-regex dialect and flag set (it searches the AX-tree YAML instead of HTML); the HTML grep adds `--selector-all` and `--raw-html`, which only make sense over the captured HTML.

For CI pass/fail checks, use `-l` (prints "htmlsnapshot" if matches exist) or `-c` (prints the count of matching **lines** — not elements, and not occurrences; do not use it to assert "the selector matches N elements", use `htmlsnapshot get all` and its count line / `match_count` JSON field for that, and `-o … | wc -l` to count occurrences). Check the CLI exit code (`browser4-cli ... && echo PASS || echo FAIL`) — a non-zero exit means the backend call failed, not that matches were absent. `-l` always exits 0 when the backend call succeeds; the match/no-match result is in the output text.

#### Examples

```bash
# Find all lines containing "error" (case-insensitive)
browser4-cli htmlsnapshot grep -i error

# Literal string match with 2 lines of context
browser4-cli htmlsnapshot grep -F -C 2 "404 Not Found"

# Count how many lines contain TODO, FIXME, or HACK
browser4-cli htmlsnapshot grep -c 'TODO|FIXME|HACK'

# Search only within <main> element
browser4-cli htmlsnapshot grep --selector main "Submit"

# Whole-word search for "password"
browser4-cli htmlsnapshot grep -w password

# Show non-empty lines (invert match on empty/whitespace-only)
browser4-cli htmlsnapshot grep -v '^\s*$'

# Search with pagination (page 2, custom page size)
browser4-cli htmlsnapshot grep -i error --page 2 --page-size 500

# Show all matches (disable pagination, useful for piping)
browser4-cli htmlsnapshot grep --all "pattern"
```

#### Output format

Matches are printed with `N:` (line number + colon) followed by the line content. Context lines use `N:-` (line number, colon, dash) to distinguish them visually from match lines. Non-contiguous context groups are separated by `--`.

```
42:    <h1>Welcome to My Page</h1>
43:-    <nav>
44:      <a href="/login">Login</a>
45:-    </nav>
--
108:    <footer>Copyright 2026</footer>
```

When `--no-line-number` is passed, the line-number prefix is omitted entirely. Match and context lines are then distinguished only by the `-` prefix on context lines.

Only match output is written to **stdout** — the freshness note (`# live page HTML @ <timestamp>` for `htmlsnapshot grep`, `# snapshot content @ <timestamp>` for `snapshot grep`) goes to **stderr**, so piped stdout stays pure grep output (e.g. `... | wc -l` or `... > out.txt` is never contaminated by a header line).

### Inspect — Discover CSS selectors for recurring patterns

Analyzes the HTML snapshot and suggests CSS selectors for recurring content patterns. Essential for complex pages where you don't know the right selectors ahead of time (e.g., e-commerce search results, news listings).

```bash
browser4-cli htmlsnapshot inspect [selector] [--max N] [--depth D]
```

| Parameter | Default | Description |
|---|---|---|
| `selector` | `:root` | CSS selector to scope inspection. When it matches multiple elements (e.g. `.product-card`), the command compares child structures across matches to find recurring patterns. |
| `--max N` | 20 | Max matching elements to analyze. |
| `--depth D` | 5 | Max descendant depth for **selector suggestions** only. It does NOT deepen the printed "Sample structure" tree, which always shows the matched elements' direct children (one level). |

#### How it works

When `selector` matches **multiple elements** (e.g. `.product-card`):
1. Finds all elements matching `selector`
2. For each match, walks descendants up to `--depth` and computes relative CSS selectors (tag + class + id)
3. Counts how many matches each selector appears in
4. Filters to selectors appearing in **≥50%** of matches (minimum 2)
5. Returns sample structures and ranked selector suggestions

When `selector` matches only **1 element** (e.g. default `:root`, or `body`), **auto-discovery** activates:
1. Walks the DOM to find groups of sibling elements sharing the same CSS signature
2. Scores each group by size × specificity × content-variance × structural-richness
3. Picks the best repeating pattern (e.g. `.product-card`) and re-runs the pipeline against it
4. Adds `autoDiscovered: true` and `originalSelector` to the response

#### Output

```
### Inspect: ".product_pod" (20 matches, 20 analyzed)

  Sample structure (3 of 20):
  -- Element 1: article.product_pod
      img.thumbnail  "A Light in the Attic"
      h3              ""
       a              "A Light in the..."
      div.product_price
       p.price_color  "£51.77"
  ...

  Suggested selectors (recurring across matches):
   20/20 (100%)  h3 a                                         → "A Light in the..."
   20/20 (100%)  img.thumbnail                                → ""
   20/20 (100%)  p.price_color                                → "£51.77"
   16/20 ( 80%)  p.instock.availability                       → "In stock"
```

The "Sample structure" tree lists each match's **direct children only** (one level), regardless of `--depth`; `--depth` only deepens the descendant walk behind the "Suggested selectors" list.

#### Tips

- **List pages vs detail pages:** `inspect` finds **recurring** patterns — it shines on list/grid pages (search results, product cards, tables). A single product/article/detail page has no repeating block, so inspect may surface nothing (or an unrelated side rail). For detail pages use `htmlsnapshot summary` (visual clustering) to discover the main content selectors, then read them with explicit selectors (`htmlsnapshot get text "h1"`). When inspect finds nothing recurring it prints "No recurring pattern found" and points to `summary`.
- **Start without arguments:** `htmlsnapshot inspect` (no selector) triggers auto-discovery and finds the page's most prominent repeating content pattern. This is the quickest way to discover selectors on an unfamiliar page. It answers **"what repeats on this page?"** (product cards, article lists) — it does NOT show page landmarks; for a header/nav/main/aside/footer outline, run `htmlsnapshot summary`.
- **Start broad, then narrow:** First run without a selector to find the repeating container (e.g. `.product_pod`, `.s-result-item`), then inspect that container explicitly.
- **Inspect the live page:** `inspect` captures the active page itself and analyzes that snapshot, so it always inspects the page as the tab shows it now — there is no cached document to load first and no capture step to remember.
- **Use with `get`:** Take the suggested selectors and use them with `htmlsnapshot get all` or `htmlsnapshot query` for batch extraction.
- **Clipped sample values:** when a `→ "..."` sample ends with `…`/`...`, the full value may be truncated in the page's own markup — no `text`/`textcontent` field can recover it. inspect points at the carrying attribute (`title`/`aria-label`/`alt`) with a ready `htmlsnapshot get all attr "<selector>" <attribute>` line when it detects one. The selector it prints is **relative to the repeating container** (`h3 a`, not the standalone `a`) and is validated against every analysed match, so the printed command returns the values shown next to it; each row-scoped X-SQL snippet (`DOM_FIRST_ATTR(DOM, 'h3 a', 'title')`) is evaluated inside one match, which is why the container-relative path is the one that works. If no selector can return the attribute for every match, inspect prints no hint rather than one that comes back empty.
- **A selector that matched nothing is not a repeating pattern:** when the auto-discovery substitutes another element set, the payload reports how many elements *your* selector matched (`originalMatchCount`) — `0` means the analysis below is about a different, auto-discovered pattern, and `1` means your selector picked a single container whose repeating children were analysed.
- **Copy-paste quoting:** the "Try these next" commands quote selectors so they survive both PowerShell and POSIX shells (selectors with embedded double quotes, like `[data-loading-text="Adding..."]`, are single-quoted). The rare selector containing BOTH quote styles is printed as two labeled variants — or pass it to inspect itself via `--stdin` / `--selector-base64` / `@file`.
- **Avoid quoting hell:** Use `--sql @file.sql` (file), `--sql-stdin` (piped), or `--sql-base64` (encoded) instead of inline `--sql "..."` on Windows — quoted CSS selectors and `!=` operators break inline SQL.
- **Base64 for portability:** `--sql "$(base64 -w0 query.sql)" --sql-base64` passes SQL safely through any shell, CI pipeline, or HTTP transport with zero quoting issues.
- **`@file` paths resolve against the Browser4 repo root first**, then fall back to the current working directory — so `cargo run` from `cli/browser4-cli` still finds `query.sql` at the workspace root, while a file that exists only relative to the CWD is picked up by the fallback.

### Readability — One-step article extraction

Extracts the main article content using a deterministic, Readability-style heuristic (the same family of algorithms behind Firefox Reader View). **No LLM, no tokens, no CSS selectors required.** Without a URL it runs on a fresh snapshot of the active page (the tab is captured first); with a URL it reads that URL's own stored copy — or loads it read-only on the shared scrape session when the store has nothing, so **your tab is never navigated** by a read of another page.

```bash
# Extract the article from the active page's fresh snapshot
browser4-cli htmlsnapshot readability

# Plain text only (no metadata header), no pagination
browser4-cli htmlsnapshot readability --text-only --all

# Fetch and extract a specific article URL independently
browser4-cli htmlsnapshot readability "https://example.com/article"
```

#### Output

Prints a metadata header (title, byline, site name, URL, character count, confidence) followed by the article text, paginated at 2000 lines by default. Use `--text-only` for just the text and `--json` for the full result (cleaned content HTML included under `content`).

| Field | Meaning |
|---|---|
| `title` | Page title (falls back to the article H1) |
| `byline` | Author, when discoverable (`meta[name=author]`, `rel=author`) |
| `siteName` | Site name, when discoverable (`og:site_name`) |
| `excerpt` | Meta description, when available |
| `length` | Article plain-text character count |
| `confidence` | Coverage ratio — fraction of the page's text captured by the article region |
| `content` | Cleaned article HTML (classes stripped by default) |
| `textContent` | Article plain text |

#### How it works

1. Pre-clean: scripts, styles, forms, navigation landmarks, and hidden elements are dropped.
2. Candidate scoring: containers accumulate paragraph text density; link-heavy regions (nav, link farms) score near zero.
3. The best container is chosen (preferring a real article region over the whole `<body>`), then sanitized: noise widgets, empty elements, and class/id attributes are removed.
4. Metadata (title, byline, site name, excerpt) is extracted from the document head.

#### Positioning vs other commands

- **`readability`** = heuristic article extraction (offline, deterministic, zero tokens) — best for long-form articles and news pages.
- **`get text "<selector>"`** = explicit CSS extraction — use when you know the structure.
- **`extract`** = LLM-based natural-language extraction — use for complex instructions (needs an LLM key).
- **`export --clean`** = whole-page minimal HTML for LLM consumption.

#### Error handling

- Fails loudly when the page has no article-like content (text below the ~500-char threshold or no article structure). Try a page with substantial text, or fall back to `htmlsnapshot get text "<selector>"` / `htmlsnapshot inspect`.
- Reads the active page like `get`/`inspect`/`summary` — capturing the tab first and then extracting from that snapshot — when no URL is given; with a URL argument it reads **that URL's** stored copy, fetched read-only on the shared scrape session when the store has nothing (your tab is never navigated). It never files the tab's document under the URL you pass.

## Related

- [htmlsnapshot.md](htmlsnapshot.md) — capture, `get`, `get all`, `query`, `--expires`, error handling
- [x-sql.md](x-sql.md) — X-SQL function reference for `htmlsnapshot query`
- [htmlsnapshot-scenarios.md](htmlsnapshot-scenarios.md) — scenario index for real-world extraction workflows
