---
title: "moli — capability notes"
description: "Required reading before using moli with Browser4. What the resolver configures, the 1.1.32 multi-tab capability (no declared concurrency ceiling), which core workflows are E2E verified, and which engine edges (HTTP status, ARIA refs, downloads) still need a probe."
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
  the same context share `localStorage`/cookies, have isolated `sessionStorage`
  and JS realms, and load concurrently (8 tabs in one context, or 4 contexts ×
  8 tabs in one process, complete in parallel apart from the default 6 HTTP
  connections per host);
- `Target.disposeBrowserContext` tears down all tabs of a context without
  affecting others;
- persistence requires `moli serve --profile-dir <dir>` on the process; the
  default context of that process is the persistent context.

Browser4 therefore maps **one Browser4 browser context to one `moli serve`
process** with its own `--profile-dir` (the `BrowserProfiles` context directory
for DEFAULT/SEQUENTIAL/TEMPORARY). Tabs inside that context are driven over a
single browser-level WebSocket using flattened
`Target.attachToTarget(flatten=true)` sessions (the same multi-tab model
Playwright uses against moli). `--max-open-tabs` is honored as requested, e.g.
`--channel moli --max-browser-contexts 4 --max-open-tabs 8 --profile-mode TEMPORARY`
reports `contexts=4, max-tabs=8` like Chrome and opens up to 8 tabs per moli
context.

Historical note: moli 1.1.28 on real Amazon pages was observed returning empty
bodies with 6–12 concurrent tabs per process (upstream #664), so it previously
declared `maxConcurrentPagesPerContext = 1` and clamped `4×8 → 4×1`. That clamp
has been removed after the 1.1.32 multi-tab probe; real-site runs should still be
watched for the old empty-page symptom.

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