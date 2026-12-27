---
title: "CSS Selector Bridge — From Snapshot Refs to HTML Snapshot Queries"
description: "How to bridge between interactive snapshot refs and HTML snapshot CSS selectors. Three-tier approach for extracting CSS selectors without reading the full DOM."
tier: procedure
---

# CSS Selector Bridge — From Snapshot Refs to HTML Snapshot Queries

## Quick Start

The fastest path from a snapshot ref to a usable CSS selector:

```bash
browser4-cli snapshot -i                  # discover the element (refs like e5, e12)
browser4-cli htmlsnapshot inspect --selector ":root"   # discover stable CSS selectors on the page
browser4-cli htmlsnapshot get text "<css>"             # extract with the discovered selector
```

The three tiers below explain how to construct a selector directly from snapshot output, and the end-to-end workflow ties it all together.

`browser4-cli` has two separate element-addressing systems. This document explains how to bridge between them — so you can discover element structure with the compact interactive `snapshot`, then extract structured data with `htmlsnapshot` — **without ever reading the full HTML snapshot text**.

## When to Use

Use this whenever you interact with a page via `snapshot` refs (click/fill/type) and then need CSS selectors to extract data with `htmlsnapshot` — without reading the full HTML snapshot. The [Two Systems](#the-two-systems) comparison below shows when each addressing scheme applies.

## How It Works

Snapshot refs (`e5`, `backend:15`) are backend node ids; CSS selectors address DOM nodes by structure. The bridge converts one to the other: from the snapshot's ref line you know the element's tag, text, and attributes, and from those you build (or auto-generate) a CSS selector that `htmlsnapshot` accepts.

## Patterns

Pick a tier by how much information the snapshot gives you:

- [Tier 1: Construct selector from snapshot info](#tier-1-construct-selector-from-snapshot-info) — enough text/attributes on the ref line
- [Tier 2: Extract identifying attributes from the ref](#tier-2-extract-identifying-attributes-from-the-ref) — need extra attributes from the element
- [Tier 3: Generate unique selector via generate locator](#tier-3-generate-unique-selector-via-generate-locator) — fastest reliable path when available

## Flags

The bridge itself defines no flags — it composes `snapshot`, `htmlsnapshot inspect`, and `htmlsnapshot get`; see those references for their flags.

## Errors & Recovery

| Symptom | Cause | Fix |
|---------|-------|-----|
| `htmlsnapshot get` rejects `@e5` | It accepts CSS selectors only, not refs | Use one of the three tiers to build a CSS selector |
| Selector matches nothing | Stale or over-specific selector, element not rendered yet, or element is inside an iframe/shadow root | Re-discover with `snapshot -i` + `htmlsnapshot inspect`; for async content use `wait <selector>`; for iframe content run `frame <label>` first; for shadow-root content use the snapshot ref (`eN`) |
| `Invalid CSS selector ...` | Syntax error (unbalanced bracket/quote, unescaped special character) | Fix the selector; escape characters that are special in CSS (`#\31 23numeric`, `.x\:y`, `.disabled\:opacity-50`) or let `generate locator` build it |
| Selector matches too much | Selector too generic | Add structural context (parent/child) from the snapshot, or use a stable anchor; `click`/`fill`/`type` refuse ambiguous selectors that match multiple elements |
| `not clickable ... covered by another element or pointer-events: none` | Target is occluded or non-interactive | Dismiss the overlay, wait for it to close, or choose an actionable element — the click is not dispatched to the wrong element |
| Ref is stale / detached | DOM changed after `snapshot` | Re-run `snapshot` and use a fresh `eN` ref |

## The Two Systems

| System | Command | Addressing | Purpose |
|--------|---------|------------|---------|
| Interactive snapshot | `browser4-cli snapshot` | `@e5`, `@e15` refs | `click`, `type`, `fill` |
| Static HTML snapshot | `browser4-cli htmlsnapshot get` | CSS selectors only | Data extraction (`text`, `html`, `attr`) |

**The gap:** `htmlsnapshot get` rejects element refs (`e5`, `backend:15`). It only accepts CSS selectors. But the interactive snapshot output is compact (~200-400 tokens) while the full HTML snapshot can be hundreds of megabytes. You need a way to get CSS selectors without reading the full snapshot.

## Core Principle

> **Never read the full HTML snapshot text directly.** Always use targeted extraction commands.

| ❌ NEVER | ✅ INSTEAD |
|----------|------------|
| `browser4-cli htmlsnapshot get html ":root"` (entire page HTML) | `browser4-cli htmlsnapshot get text "selector"` (single element) |
| `cat htmlsnapshot-export.html` | `browser4-cli htmlsnapshot get text "selector"` |
| `grep` through an exported snapshot file | `browser4-cli htmlsnapshot query --sql "..."` |
| `browser4-cli htmlsnapshot export` then `cat` | `browser4-cli htmlsnapshot get html "form"` (scoped to one element) |
| Dump entire page HTML into agent context | Use `htmlsnapshot get text` to pull only the fields you need |

## Three-Tier Approach

Choose the tier that fits your situation, from simplest to most robust:

---

### Tier 1: Construct Selector from Snapshot Info

**Best for:** Most cases. The interactive snapshot already shows enough to build a working selector.

The interactive `snapshot` output shows each element's tag, key attributes, and visible text:

```
@e3  [input type="email"] placeholder="Email"
@e4  [input type="password"] placeholder="Password"
@e5  [button type="submit"] "Log In"
@e15 [a href="/products"] "View Products"
@e20 [div class="price"] "$19.99"
```

**Construct a CSS selector directly from what you see:**

| Snapshot shows | CSS selector you write |
|----------------|----------------------|
| `[input type="email"] placeholder="Email"` | `[placeholder="Email"]` or `input[type="email"]` |
| `[button type="submit"] "Log In"` | `button[type="submit"]` |
| `[a href="/products"] "View Products"` | `a[href="/products"]` |
| `[div class="price"] "$19.99"` | `.price` |
| `[h1] "Welcome"` | `h1` (check if unique on page) |

**Then use it with `htmlsnapshot get`:**

```bash
# Extract the current price from a product page
browser4-cli goto "https://shop.example.com/product/42"
browser4-cli snapshot                   # see @e20 [div class="price"] "$19.99"
browser4-cli htmlsnapshot get text ".price"
# → "$19.99"

# Verify a form field exists and get its current value
browser4-cli htmlsnapshot get attr "[name=\"email\"]" value
# → "user@example.com"
```

**When Tier 1 is enough:**
- The element has a distinctive attribute (`id`, `name`, `placeholder`, `data-*`)
- A class name is visible in the snapshot and likely unique to the target
- You only need the first match (no disambiguation needed)

> **Verify uniqueness before extracting.** `htmlsnapshot get` follows `querySelector`
> semantics and returns only the **first** match, so `.price` on a listing page
> silently returns the first product. Confirm the match count first:
>
> ```bash
> browser4-cli htmlsnapshot get all text ".price" --include-meta   # totalMatches must be 1
> # or check in the live page
> browser4-cli eval "document.querySelectorAll('.price').length"
> ```
>
> Prefer `id` > `data-testid` / `aria-label` / `name` > semantic class > scoped path.
> Text-based selectors (`:contains(...)`, attribute values copied from visible labels)
> are a last resort: copy/translations change and the selector breaks; re-verify them
> after localization or content updates.
>
> **Scope limits:** CSS selectors address the active document only. They cannot cross
> a shadow-root boundary, and iframe content needs `frame <label>` first. Use the
> snapshot ref (`eN`) for shadow-root elements; `htmlsnapshot` (static snapshot) does
> not include shadow-root or iframe content at all.

---

### Tier 2: Extract Identifying Attributes from the Ref

**Best for:** When the snapshot doesn't show enough attributes, or you need to confirm an element's `id`/`class`/`data-*` values before building a selector.

Use `browser4-cli get attr <ref> <name>` to pull specific attributes from the interactive element:

```bash
# Discover identifying attributes from a snapshot ref
ELEM_ID=$(browser4-cli get attr e5 id)
ELEM_CLASS=$(browser4-cli get attr e5 class)
ELEM_NAME=$(browser4-cli get attr e5 name)
ELEM_DATA_ID=$(browser4-cli get attr e5 data-testid)

# Now construct a precise selector
browser4-cli htmlsnapshot get text "#${ELEM_ID}"
# or
browser4-cli htmlsnapshot get text ".${ELEM_CLASS}"
# or for React/Vue testing attributes
browser4-cli htmlsnapshot get text "[data-testid=\"${ELEM_DATA_ID}\"]"
```

**Complete example — extract product details:**

```bash
# 1. Open page and get refs
browser4-cli goto "https://shop.example.com/product/42"
browser4-cli snapshot
# @e15 [div] "$29.99"
# @e16 [h1] "Widget Pro"
# @e17 [span] "In Stock"

# 2. Extract class names to build precise selectors
PRICE_CLASS=$(browser4-cli get attr e15 class)    # → "product-price"
TITLE_CLASS=$(browser4-cli get attr e16 class)    # → "product-title"

# 3. Use those selectors with htmlsnapshot for structured extraction
PRICE=$(browser4-cli htmlsnapshot get text ".${PRICE_CLASS}")
TITLE=$(browser4-cli htmlsnapshot get text ".${TITLE_CLASS}")

echo "$TITLE costs $PRICE"
# → "Widget Pro costs $29.99"
```

**Advantages over Tier 1:**
- `id` and `class` values may not be shown in the compact snapshot output
- `get attr` gives you the exact attribute value, not just what the snapshot chose to display
- Works for `data-*` attributes that interactive snapshot typically omits

---

### Tier 3: Generate Unique Selector via generate locator

**Best for:** Complex pages where the element has no `id`, no unique class, and you need a guaranteed-unique, fully-qualified CSS selector.

Use the built-in `generate locator` command:

```bash
# Generate a unique CSS selector for element e5
SELECTOR=$(browser4-cli generate locator e5)

# SELECTOR is now something like (stable anchors win over positional paths):
# [data-testid="checkout-submit"]
# #main-content > div.product-card:nth-of-type(3) > button.buy

# Always validate uniqueness before relying on it
browser4-cli htmlsnapshot get all text "$SELECTOR" --include-meta   # totalMatches == 1

# Use it with htmlsnapshot
browser4-cli htmlsnapshot get text "$SELECTOR"
browser4-cli htmlsnapshot get html "$SELECTOR"
```

**How it works:**

1. The backend resolves the ref (`e5`, `backend:15`) or CSS selector to a DOM element
2. Stable anchors are tried in priority order: unique non-dynamic `#id` →
   `[data-testid="..."]` / `[data-test-id="..."]` → `[aria-label="..."]` → `[name="..."]`
3. Dynamic ids (React `:r1:`, Radix/MUI prefixes, UUIDs, long hex) are ignored
4. Semantic classes are tried next; hash/CSS-in-JS (`css-1q2w3e-container`, `_root__x7f2a`),
   Tailwind utility classes (`flex`, `px-4`) and state classes (`active`, `open`, `disabled`)
   are filtered out
5. Only if no unique anchor exists, it walks ancestors building `tag#id` / `tag.class` /
   `:nth-of-type(n)` segments and stops at the nearest unique anchor (`#id`, data-testid) or `body`
6. The final selector is verified with `querySelectorAll(selector).length === 1`; a selector
   matching 0 or >1 elements is never returned — the command fails with an error instead
7. Shadow-root and iframe elements are rejected with a scope hint: a main-document CSS
   selector cannot reach them (use the snapshot ref or `frame <label>`)

`generate locator` also accepts CSS selectors — pass one to get a unique selector for that element:

```bash
# Resolve a CSS selector to a unique selector
browser4-cli generate locator ".product-card .price"
# → "#main-content > div.product-card:nth-of-type(1) > span.price"
```

> Positional `:nth-of-type` segments still drift if the page inserts siblings before the
> target. Prefer elements carrying `id` / `data-testid` / stable class anchors; if the
> generated selector contains `:nth-of-type`, re-check it after dynamic content loads.

---

## End-to-End Workflow

Here is the complete pattern: snapshot to discover → bridge to selector → extract with htmlsnapshot:

```bash
# 1. Navigate and get a compact snapshot (NO full DOM read)
browser4-cli goto "https://shop.example.com/search?q=laptop"
browser4-cli snapshot
# Output (compact, ~300 tokens):
# @e10 [div class="search-results"]
#   @e11 [div class="product-card"]
#     @e12 [h2] "ThinkPad X1"
#     @e13 [span class="price"] "$1,299"
#     @e14 [a href="/p/123"] "Details"
#   @e15 [div class="product-card"]
#     @e16 [h2] "MacBook Pro"
#     @e17 [span class="price"] "$2,499"
#     @e18 [a href="/p/456"] "Details"

# 2. Option A (Tier 1): Use visible class names directly
browser4-cli htmlsnapshot get text ".price"
# → "$1,299"  (first match only — see note below)

# 2. Option B (Tier 2): Extract class from a specific ref for precision
CARD_CLASS=$(browser4-cli get attr e11 class)
# To get ALL prices, use X-SQL (since get returns only the first match):
browser4-cli htmlsnapshot query --sql "
  SELECT DOM_FIRST_TEXT(dom, '.price') AS price,
         DOM_FIRST_TEXT(dom, 'h2') AS title
  FROM DOM_LOAD_AND_SELECT(@url, '.${CARD_CLASS}')
"
# → [{"price": "$1,299", "title": "ThinkPad X1"},
#    {"price": "$2,499", "title": "MacBook Pro"}]

# 3. Option C (Tier 3): Get a guaranteed-unique selector for a specific element
SELECTOR=$(browser4-cli generate locator e13)
browser4-cli htmlsnapshot get text "$SELECTOR"
# → "$1,299"
```

## Choosing get vs query

| Use `htmlsnapshot get` when… | Use `htmlsnapshot query` when… |
|-----------------------------|-------------------------------|
| You need one value from one element | You need multiple fields from repeating elements |
| The selector is simple and stable | You need filtering (`WHERE`), `expr()`, or aggregation |
| You're in a shell script doing quick checks | You want structured tabular output |
| You want raw text/HTML for piping | You want all matches, not just the first |

> **Important:** `htmlsnapshot get` returns **only the first match**. For extracting data from multiple elements (e.g., all prices on a listing page), use `htmlsnapshot query` with X-SQL's `load_and_select`.

## Anti-Patterns to Avoid

```bash
# ❌ BAD: Exporting full page HTML then reading it
browser4-cli htmlsnapshot export --file page.html
cat page.html  # hundreds of MB!

# ❌ BAD: Getting full page HTML just to find one value
browser4-cli htmlsnapshot get html ":root"  # entire page innerHTML

# ✅ GOOD: Get only what you need
browser4-cli htmlsnapshot get text ".price"

# ✅ GOOD: Scoped HTML for a specific region
browser4-cli htmlsnapshot get html "form#checkout"

# ✅ GOOD: Structured extraction with X-SQL
browser4-cli htmlsnapshot query --sql "
  SELECT DOM_FIRST_TEXT(dom, '.price') AS price
  FROM DOM_LOAD_AND_SELECT(@url, '.product-card')
"
```

## Related References

- [HTML Snapshot Reference](htmlsnapshot.md) — full command reference for `htmlsnapshot get`, `query`, `export`
- [X-SQL Reference](x-sql.md) — DOM and string function reference for `htmlsnapshot query`
- [X-SQL DOM Select Functions](x-sql-dom-select-functions.md) — CSS selector-based extraction functions
- [HTML Snapshot Scenarios](htmlsnapshot-scenarios.md) — real-world recipes
- [SKILL.md](../SKILL.md) — Browser4 CLI automation skill overview
