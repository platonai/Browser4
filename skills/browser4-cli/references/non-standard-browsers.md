---
title: "Non-standard browser engines — required reading and engine index"
description: "Entry point for non-Chromium engines in Browser4: which engines exist, how each is selected, their verification status, and the mandatory per-engine reference to read before running any command."
tier: procedure
---

# Non-standard browser engines — required reading and engine index

**Standard** means a Chromium-based engine (Chrome, Edge, Brave, ego-lite,
cloakbrowser). Every other engine — **lightpanda**, **moli**, **obscura**, **blood** — is
**non-standard**: it speaks CDP, but its CDP coverage, HTTP-status reporting and
accessibility-tree support are **engine-specific**.

> **Mandatory before using a non-standard engine:** read that engine's reference.
> Do not infer one engine's behaviour from another, and do not copy a workaround
> from one engine to another — their CDP coverage differs.

## Quick Start

```bash
# Managed launch: pick the engine as a backend channel
BROWSER4_SERVER_OPTS="-Dbrowser.channel=lightpanda" ...

# Attach to an engine server you started yourself
browser4-cli attach --cdp 'ws://127.0.0.1:9411/' --cdp-format browser --create-tab
```

Then open that engine's reference (table below) before issuing task commands.

## When to Use

Read this when a task targets a non-Chromium engine, or when you do not yet know
whether the selected browser follows Chromium semantics. Every assumption —
HTTP status, `snapshot`/refs, screenshots, downloads, `networkidle` — must be
checked on that engine before it is used in a task.

## How It Works

Selection is a **backend** decision: `browser.channel=<engine>` for a managed
launch, `open --channel blood` to select Blood for a new named session (also
when a backend is already running), or `attach --cdp '<ws-url>' --cdp-format
browser --create-tab` for an already-running server. Check each engine's
reference before assuming `open --channel` applies to another non-standard
engine.

All of them are **headless-first**. Do not assume window activation, visual
layout, or the full `Target`/`Page` domain until the engine's doc or a probe
confirms it.

### Engine index

| Engine | Channel / attach id | Reference | Verification status |
|---|---|---|---|
| **lightpanda** | `browser.channel=lightpanda`; attach `--cdp-format browser` | [browser-lightpanda.md](browser-lightpanda.md) | **E2E verified** in Browser4 (2026-12-10). Its limits are measured, not assumed. |
| **moli** | `browser.channel=moli` (`moli`, `moli-engine`, `lexmount`, `moli browser`) | [browser-moli.md](browser-moli.md) | **Core E2E verified** (launch, crawl/X-SQL, HTML snapshot, interaction, 4×8 swarm, 3,680-page soak on 1.1.32); HTTP status / ARIA refs / downloads still probe-gated. |
| **obscura** | `browser.channel=obscura` (`obscura-browser`, `obscura-headless`) | [browser-obscura.md](browser-obscura.md) | **Resolver integrated, not E2E verified** in Browser4. Capabilities must be probed. |
| **blood** | `browser.channel=blood` (`blood-browser`, `blood browser`); attach its WebSocket URL | [browser-blood.md](browser-blood.md) | **Managed launch and WebSocket attach verified** on 0.1.14 (Linux); HTTP port-only attach is not covered (use the WebSocket URL). Native Windows build is CLI-only (no CDP/WebDriver); managed launch needs Browser4 on Linux/macOS, and attaching from Windows to a Blood WebSocket in WSL is untested. Other engine edges still need probing. |

## Patterns

### How to probe a new engine before relying on it

```bash
# 1. Does it report a real HTTP status? A 404 must not read as 200.
browser4-cli goto "https://httpbin.org/status/404"
browser4-cli eval "() => document.title"

# 2. Does it expose an accessibility tree / refs?
browser4-cli snapshot --stdout

# 3. Does CSS extraction and interaction work?
browser4-cli htmlsnapshot get all text "body"
browser4-cli click "a[href]"
```

Record the answers in the engine's reference before writing a scenario that
depends on them. If a capability is missing, prefer CSS selectors + content
gates over emulating Chromium behaviour.

## Flags

| Flag / setting | Purpose |
|---|---|
| `browser.channel=<engine>` | Select the engine for a managed backend launch (`BROWSER4_SERVER_OPTS`). |
| `attach --cdp '<ws-url>'` | Attach to an engine server that is already running. |
| `--cdp-format browser` | The endpoint is the engine's browser-level socket, not a page socket. |
| `--create-tab` | Open the first target when the endpoint starts with zero pages. |
| `open --channel blood` | Select Blood for a new named session; works when a backend is already running. |

## Errors & Recovery

- **Chromium semantics assumed but missing** — the engine may not reproduce
  them: re-probe HTTP status, `snapshot`/refs, screenshots, downloads and
  `networkidle`, then fall back to CSS selectors with content assertions.
- **A workaround copied from another engine does not apply** — CDP coverage
  differs per engine; read that engine's own reference and probe before reuse.
- **A capability is confirmed missing** — prefer CSS selectors + content gates
  over emulating Chromium behaviour, and record the result in the engine's
  reference.