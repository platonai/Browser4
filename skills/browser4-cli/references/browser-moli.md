---
title: "moli — capability notes"
description: "Required reading before using moli with Browser4. What the resolver configures, how one process owns one profile (there is no --max-open-tabs launch flag), the measured per-process page-concurrency trade-off, which core workflows are E2E verified, and which engine edges (HTTP status, ARIA refs, downloads) still need a probe."
tier: procedure
---

# moli — capability notes

> **Verification status: core workflows E2E verified; engine edges still probe-gated.**
> Verified on moli 1.1.32 in Browser4: launch/close (`NonChromiumBrowserSmokeTest`),
> crawl + X-SQL + HTML snapshot + cookie path (core stage 50/50), MCP interaction 18/18
> (form, screenshot, mouse/dialog/tab, frame, batch), 4 contexts × 8 tabs throughput
> (160/160 pages, 0 empty) and a 3,680-page soak. Still **unverified**: HTTP status
> reporting, ARIA refs, downloads and `networkidle`. Probe those before relying on
> them (see
> [non-standard-browsers.md](non-standard-browsers.md#how-to-probe-a-new-engine-before-relying-on-it)).
>
> **Concurrency figures re-measured 2026-12-27** at a verified 32/32 pages in flight:
> a moli process loading 8 tabs at once pays 4–5× per-page navigation, and the same
> engine at one page per process matches Chrome — see
> [Concurrency and session shape](#concurrency-and-session-shape-measured). The `disc-*`
> runs of that day were paced by the older CLI (one task-registry write per submitted
> URL, ~326 ms/URL, so the wave started at ~3/s and ran 10–15 in flight instead of 32);
> that defect, fixed in `b262a84c3a`, limits only those runs — the 2026-12-26 P3/P4 runs
> did reach their declared concurrency, but their `pages/min` is an arm wall clock
> (engine start included) and still cannot be compared across arms.

moli is a Rust headless browser (Lexmount) with a **non-Chromium engine**, aimed
at AI agents. It speaks CDP natively (also WebDriver Classic and BiDi), ships as
a single binary, and runs on Windows/macOS/Linux.

## Quick Start

- Managed backend channel: `browser.channel=moli` (aliases: `moli-engine`,
  `lexmount`, `moli browser`). The resolver starts
  `moli serve --host … --port … --layout`.
- Binary lookup: `moli.path` first, then `PATH`, then common install locations.
- Attach path: standard `--cdp` attach — see [non-standard-browsers.md](non-standard-browsers.md).

```bash
browser4-cli goto "https://example.com"
browser4-cli eval "() => document.title"
```

## When to Use

moli is an AI-agent-oriented headless engine: the core paths above are E2E
verified, so it fits selector-based extraction and multi-page work. A moli
process is one browser context (its default native context, bound to
`--profile-dir`); it can host **multiple tabs** that share cookies/storage like
Chrome tabs in one browser context. Probe the engine edges listed under Errors &
Recovery before relying on them.

## How It Works

`--layout` is always added: without it moli exposes DOM only, and
coordinates/screenshots do not work.

### Browser context and multiple tabs

moli 1.1.32 was probed directly against its CDP server:

- `Target.createBrowserContext` creates additional **ephemeral** isolated
  contexts inside one process (`persistentPartitionId` is rejected);
- `Target.createTarget` with `browserContextId` opens tabs in a context; tabs in
  the same context share `localStorage`/cookies and have isolated `sessionStorage`
  and JS realms. They do load in parallel (8 tabs in one context, or 4 contexts ×
  8 tabs in one process, all finish), but "finish" is wall clock: at 8 tabs per
  process each page's navigation takes 4–5× longer than when it owns the process —
  see [Concurrency and session shape](#concurrency-and-session-shape-measured);
- `Target.disposeBrowserContext` tears down all tabs of a context without
  affecting others;
- persistence requires `moli serve --profile-dir <dir>` on the process; the
  default context of that process is the persistent context.

Browser4 therefore maps **one Browser4 browser context to one `moli serve`
process** with its own `--profile-dir` (the `BrowserProfiles` context directory
for DEFAULT/SEQUENTIAL/TEMPORARY). Tabs inside that context are driven over a
single browser-level WebSocket using flattened
`Target.attachToTarget(flatten=true)` sessions (the same multi-tab model
Playwright uses against moli).

`moli serve` has **no `--max-open-tabs` flag** (see `moli serve --help`): how many
tabs a context opens is a Browser4 pool setting, and every tab of that context
lands on the process's default native context, i.e. in the one `--profile-dir`
that process owns. A shape such as `--channel moli --max-browser-contexts 4
--max-open-tabs 8 --profile-mode TEMPORARY` therefore reports `contexts=4,
max-tabs=8` like Chrome and shares one profile across the 8 tabs of each context.

Historical note: moli 1.1.28 on real Amazon pages was observed returning empty
bodies with 6–12 concurrent tabs per process (upstream #664), so it previously
declared `maxConcurrentPagesPerContext = 1` and clamped `4×8 → 4×1`. That clamp
has been removed after the 1.1.32 multi-tab probe; real-site runs should still be
watched for the old empty-page symptom.

### Concurrency and session shape (measured)

A moli process loads several tabs at once, but each page pays for the others.
Measured 2026-12-27 on MockSite (160 pages, verified 32/32 in flight, B-load
options `-scrollCount 0 -requireNotBlank`, per-arm medians over ~192 pages from
`[B4-DIAG] stage=page`; n=1 per shape, two swapped orders for chrome/moli):

| Session shape | `navigate` median | Page median | Starts/s | RSS / processes |
|---|---|---|---|---|
| 4×8, browser-level single socket (default) | 734–865 ms | 5.2–5.8 s | 5.5–6.4 | 0.85 GB / 4 |
| 4×8, one socket per tab (A/B only) | 799 ms | 5.0 s | 6.4 | 0.93 GB / 4 |
| 32×1, one page per process | **165 ms** | **3.9 s** | **8.0** | 2.3 GB / 32 |
| Chrome 4×8 (reference) | 108–115 ms | 3.8–4.0 s | 8.0–8.4 | 17 GB / 250 |

Reading it:

- The cost is **inside the engine process**, not the transport: giving every tab
  its own socket leaves `navigate` at 799 ms. The engine's backend CPU stays at
  40–48% in the 4×8 arms (it is waiting) and rises to ~117% at one page per
  process (it is computing).
- Sharing a profile **requires** sharing the process: moli takes an exclusive lock
  on `--profile-dir`, and a second process on the same directory fails to start.
  So "one page per process" and "tabs of one login share a profile" are mutually
  exclusive, and Browser4 keeps the Chrome-like mapping (1 context = 1 process =
  1 profile).
- Practical rule: keep the default shape when tabs must share cookies/storage. If
  raw throughput matters more than shared state, raise the context count and keep
  1–2 tabs per context, and move state across processes with
  `moli serve --cookie-jar <file>` (cookies exported on graceful shutdown) or
  `moli fetch --profile-dir <dir>` (reads previously persisted `localStorage`).

Measurement pitfalls this table already accounts for:

- `Pages/min` measured over the arm wall is **not** comparable across arms — an
  engine's startup can spend 35–40 s of the window before the first page starts.
  Use `Starts/s` or the task span, or report startup separately.
- Before `b262a84c3a` the CLI wrote its task registry once per submitted URL
  (264–327 ms/URL), so a 160-page wave that asked for 32 in flight really ran
  ~10–12 and its throughput figures are not a concurrency measurement.

### Stealth

`stealthInjectable = true`: Browser4 injects its stealth script and UA rewrite.
This differs from Obscura, which has its own stealth layer.

## Patterns

### Safe starting loop

```bash
# Start with a smoke test, then add interaction only after the probe passes.
browser4-cli goto "https://example.com"
browser4-cli eval "() => document.title"
browser4-cli htmlsnapshot get all text "body"
browser4-cli snapshot --stdout        # does this engine expose refs?
```

Baselines and evidence paths live in
`docs-dev/copilot/moli/moli-multi-browser-tab-baselines-2026-12-19.json`; the
investigation record is
`docs-dev/copilot/moli/moli-multi-browser-tab-simulation-plan-2026-12-17.md`.

## Flags

Resolver options (`moli.*`):

| Key | Default | Effect |
|---|---|---|
| `moli.path` | — | Explicit binary path (takes precedence over `PATH`). |
| `moli.resource` | `false` | Load images/fonts/media (off saves bandwidth). |
| `moli.block-private-networks` | `true` | Block private IPs; the resolver adds the flag unless disabled. Set it as a **server property** (`--moli.block-private-networks=false` or in `application-private.properties`) when the target is on localhost, and set `MOLI_BLOCK_PRIVATE_NETWORKS=false` in the backend process environment as belt-and-braces. A misconfigured launch shows up as a 60 s `Timeout to wait for document ready` or 0-byte pages; check the channel config chain before blaming the engine. |
| `moli.http-proxy` | — | Proxy passed to `--http-proxy`. |
| `moli.user-agent` | — | User-Agent override. |

## Errors & Recovery

Engine edges — probe before use (procedure: [non-standard-browsers.md](non-standard-browsers.md#how-to-probe-a-new-engine-before-relying-on-it)):

- HTTP status: moli may or may not emit `Network.*` events — probe a 404 and a bad host
  instead of assuming `200` is accurate or wrong.
- ARIA tree / `snapshot` refs: probe `snapshot --stdout` before relying on refs; use CSS
  selectors and content assertions until it is verified.
- Downloads and `networkidle` remain unverified. Screenshots, dialogs, mouse and
  visual coordinates are covered by the interaction stage (18/18 on 1.1.32).