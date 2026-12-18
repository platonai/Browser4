---
title: "moli — capability notes (not E2E verified)"
description: "Required reading before using moli with Browser4. What the resolver configures, the 1.1.32 multi-tab capability (no declared concurrency ceiling), and which capabilities (HTTP status, accessibility refs) are still unverified."
tier: procedure
---

# moli — capability notes (not E2E verified)

> **Verification status: resolver integrated, not E2E verified in Browser4.**
> The notes below come from the resolver (`MoliBinaryResolver`) and its recorded
> measurements, not from a full Browser4 E2E run. Do **not** copy lightpanda's
> limits to moli: HTTP-status reporting and accessibility-tree support are
> **unverified** here. Probe them before relying on them (see
> [non-standard-browsers.md](non-standard-browsers.md#how-to-probe-a-new-engine-before-relying-on-it)).

moli is a Rust headless browser (Lexmount) with a **non-Chromium engine**, aimed
at AI agents. It speaks CDP natively (also WebDriver Classic and BiDi), ships as
a single binary, and runs on Windows/macOS/Linux.

## Quick Start

- Managed backend channel: `browser.channel=moli` (aliases: `moli-engine`,
  `lexmount`). The resolver starts `moli serve --host … --port … --layout`.
- Binary lookup: `moli.path` first, then `PATH`, then common install locations.
- An already-running CDP server can be attached with
  `attach --cdp '<ws-url>' --cdp-format browser --create-tab`.

```bash
browser4-cli goto "https://example.com"
browser4-cli eval "() => document.title"
```

## When to Use

Use moli when a probe passes: it is an AI-agent-oriented headless engine, so it
fits selector-based extraction and multi-page work. A moli process is one
browser context (its default native context, bound to `--profile-dir`); it can
host **multiple tabs** that share cookies/storage like Chrome tabs in one
browser context. Do not rely on any capability listed under Errors & Recovery
until you have measured it.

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

Record the probe results in this document when they are measured.

## Flags

Resolver options (`moli.*`):

| Key | Default | Effect |
|---|---|---|
| `moli.path` | — | Explicit binary path (takes precedence over `PATH`). |
| `moli.resource` | `false` | Load images/fonts/media (off saves bandwidth). |
| `moli.block-private-networks` | `true` | Block private IPs; the resolver adds the flag unless disabled. Set it as a **server property** (`--moli.block-private-networks=false` or in `application-private.properties`) when a test target is on localhost — a `MOLI_BLOCK_PRIVATE_NETWORKS=false` environment variable does not reach the resolver, and every page then comes back as 0 bytes. |
| `moli.http-proxy` | — | Proxy passed to `--http-proxy`. |
| `moli.user-agent` | — | User-Agent override. |

## Errors & Recovery

Unverified — probe before use:

- HTTP status: moli may or may not emit `Network.*` events; do not assume `200`
  is accurate, and do not assume it is wrong either. Probe a 404 and a bad host.
- Accessibility tree: `snapshot` / refs may work; run `snapshot --stdout` first.
  Until verified, use CSS selectors and content assertions.
- Screenshots, downloads, dialogs, `networkidle` and visual coordinates beyond
  the `--layout` claim.