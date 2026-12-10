---
title: "lightpanda — verified capability notes"
description: "Required reading before using lightpanda with Browser4. E2E-verified limits (HTTP status always 200, no accessibility tree/refs), attach setup, tab model, and the CSS-selector workflow."
tier: procedure
---

# lightpanda (non-standard engine)

**Status: E2E verified in Browser4** — 2026-12-10. The run covered interaction,
tabs, crawl, X-SQL and failure paths. Full evidence:
`docs-dev/copilot/20261210-lightpanda-e2e-test-report.md`.

lightpanda is a Rust headless browser, **not Chromium**. It speaks CDP, but two
domains are missing; both limits below are **measured**, not inferred.

## 1. HTTP status is always `200` (verified)

lightpanda emits no CDP `Network.*` events, so a page has no `responseReceived`
to read a status from. Browser4 falls back to the protocol default: **404, DNS
failure and connection timeout all read as `200`**.

Do **not** use `statusCode` / `httpStatus` to decide success. Gate on content:

```bash
# Crawl: require the element that only a real page has
browser4-cli crawl "https://shop.example/list" -d 1 --args "-requireNotBlank '.product-title'"

# One page: inspect the content instead of the status
browser4-cli htmlsnapshot get all text ".product-title"
browser4-cli eval "() => document.title"
```

This is a limitation of the engine/base library, not of the CLI; the fix belongs
upstream (see the E2E report).

## 2. No accessibility tree → `snapshot` fails, refs unavailable (verified)

lightpanda answers the accessibility query with only the viewport header and no
`- role …` nodes. Browser4 now fails explicitly instead of returning an empty
snapshot:

```text
ariaSnapshot: the browser returned no accessibility tree. This browser does not
expose ARIA nodes, so refs (`@eN`) are unavailable; use CSS selectors with
`htmlsnapshot` or `eval` instead.
```

- `snapshot` / refs (`@e5`) do not work; `click @e5`, `fill @e5` cannot work.
- Use CSS selectors everywhere: `click '#submit'`, `fill '#email' "a@b.com"`,
  `wait '#result'`, `htmlsnapshot get all text '.price'`,
  `eval "() => document.querySelector('.x').click()"`.
- Discover selectors with `htmlsnapshot inspect` / `summary`, or
  `htmlsnapshot get all attr 'a[href]' href --absolute`.

## Connecting

lightpanda serves **one root WebSocket** and scopes targets to the connection
that created them; Chrome's `/json/list` and per-page sockets answer 404. Browser4
handles that in `ai.platon.pulsar.browser.compat.patch.lightpanda`.

```bash
# Managed backend
BROWSER4_SERVER_OPTS="-Dbrowser.channel=lightpanda" ...
# Or attach to a running lightpanda server (attach-only; open --channel is Chromium-only)
browser4-cli attach --cdp 'ws://127.0.0.1:9411/' --cdp-format browser --create-tab
browser4-cli goto "https://example.com"
browser4-cli eval "() => document.title"
```

Each tab owns its own socket; tabs created by other CDP clients are not visible
(no server-wide target list). Multi-tab key collisions in the compat layer were
fixed in the E2E round.

## Safe loop

```bash
browser4-cli goto "https://example.com"
browser4-cli wait "main" --timeout 15000          # poll the element, not the status
browser4-cli htmlsnapshot inspect                 # find CSS selectors
browser4-cli fill "#email" "a@b.com"
browser4-cli click "#submit"
browser4-cli wait "#result"
browser4-cli htmlsnapshot get all text "#result"  # verify content, not statusCode
```

## Verified working

Navigation, `eval`/JS, form filling by CSS selector, tabs, crawl (with a quality
gate), X-SQL extraction. See the E2E report for the measured matrix and for the
remaining engine limits.
