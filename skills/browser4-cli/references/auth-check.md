---
title: "auth check — Login State for a Bound Browser"
description: "Read-only login-state probe: L0 page signals plus L1 cookie metadata, verdicts verified/absent/unknown, no navigation and no cookie values; no-browser-bound behavior and the JSON contract."
tier: procedure
---

# auth check — login state for a bound browser

`browser4-cli auth check` answers one question: **does the browser this session is already
driving look logged in on the target host?** It is read-only: no navigation, no reload, no
form submit, no cookie values in its output.

> `discover`'s **`AUTH`** column is a different thing — it classifies the browser's
> *authorization/ownership* (🟢 dedicated vs 🟡 the user's daily browser). `auth check`
> reports the **login state** as `verdict`.

## Quick Start

```bash
browser4-cli discover --no-recommend          # pick a channel (AUTH = ownership, not login)
browser4-cli -s work attach --cdp 9222        # bind the browser to probe
browser4-cli auth check --url https://example.com/account
```

Read `verdict`, not the exit code: `verified`, `absent` and `unknown` all exit `0` because
the measurement completed. `unknown` is not "logged out".

## When to Use

- A task depends on an existing login, and you have bound the browser that should hold it —
  run this once before treating the session as authenticated.
- You are about to `close` a channel because the site redirected to a login wall — this
  distinguishes "no login here" from "not measured".
- You need a scriptable, value-free answer for an audit or a decision record.

Do **not** use it to ask who owns a browser (`discover`'s `AUTH`), to log in automatically,
or to type credentials. L2 (an active same-origin GET) is not available yet.

## How It Works

### Levels

| Level | What it reads | Can conclude | Interference |
|---|---|---|---|
| **L0** | The already-open page on the target host: visible password form / login-wall URL vs a logout affordance | login wall → `absent/medium`; logout link → `verified/medium`; otherwise `unknown` | Zero requests, zero navigation |
| **L1** | Cookie metadata for the host (`Network.getAllCookies`; the value is dropped before it leaves the driver) | no unexpired cookie → `absent/medium`; cookies present → `unknown/medium` | Zero network requests |

`auto` runs L0 when a page on the host is open, then L1, and stops at the first decisive
verdict. L0 and L1 cap at `medium` confidence: a cookie is not a valid session, and a logout
link does not prove the server still accepts it. Only an active probe (L2, later) can reach
`high`.

L2 (an opt-in same-origin `GET`) is designed but **not available yet**; `--level l2` is
rejected.

### Verdicts

```json
{
  "url": "https://example.com/account",
  "host": "example.com",
  "verdict": "unknown",
  "confidence": "medium",
  "level": "L1",
  "levels_run": ["L0", "L1"],
  "evidence": [{"kind": "cookie", "count": 7, "http_only": 5, "secure": 7}],
  "checked_at": "2026-12-03T15:00:00Z",
  "ttl_seconds": 60,
  "cached": false,
  "notes": "cookie presence does not prove a valid session"
}
```

- `verified`: evidence is consistent with a logged-in session (not a guarantee).
- `absent`: the evidence says "not logged in here" at the stated confidence. A missing
  cookie can still be a token-in-localStorage login, hence `medium`, not `high`.
- `unknown`: not measured / ambiguous / unreadable. It is **not** "logged out" and must not
  be treated as one.

### No bound browser

`auth check` never launches a browser. If the session exists but has no bound driver, the
result is `unknown` with `level=null` and:

```text
no-browser-bound: select a channel (or probe an existing session with -s) first
```

This makes the probe safe before `b4.selectChannel` (or before the first page tool): it
answers honestly instead of starting Chrome.

## Patterns

```bash
discover --no-recommend                # 1. pick the channel; AUTH says how safe it is to drive
-s work attach --cdp 9222              # 2. bind the chosen browser
auth check --url https://example.com/account   # 3. verify login state
```

- `verified` → continue.
- `unknown` → run the task and observe where it redirects; do not navigate just to check.
- `absent` + the task needs a login → `close`, pick a browser that holds it, and cite this
  evidence in the next `selectChannel` reason.
- Never swap browsers merely because the state is `unknown`.

## Flags

| Flag | Meaning |
|---|---|
| `--url <url>` | Required. The task's target page; its host is the login scope. Must be absolute http(s). |
| `--level <auto\|l0\|l1>` | Highest level to run. Default `auto`: L0 then L1. `l2` is rejected until the active probe ships. |
| `--refresh` | Bypass the short-lived result cache. |
| `-s <name>` | Global flag (before the command): probe an existing named session instead of the current one. |

## Errors & Recovery

| Symptom | Meaning | What to do |
|---|---|---|
| `auth check requires --url` / `must be an absolute http(s) URL` | CLI-side validation | Pass the task URL with a scheme. |
| `invalid --level` | `l2` or an unknown value | Use `auto`, `l0` or `l1`. |
| `Session not found` | The `-s`/current session does not exist | Open or attach a session first. |
| `unknown / no-browser-bound` | The session exists but has no bound driver | `selectChannel`/`attach` first; this is not a login failure. |
| `unknown / cookie-read-failed` | The browser could not answer the cookie read | Treat as unmeasured; do not claim "logged out". |
| `absent` | Login wall or no cookie evidence at medium confidence | If the task needs a login, choose another channel rather than silently swapping. |

Exit codes: `0` for a completed measurement (`verified`/`absent`/`unknown`), `2` usage,
`3` unknown session, `4` unreachable backend.

## Safety

- Never prints cookie values, `document.cookie` or localStorage contents; only counts and
  signal names.
- L0 returns booleans/signal names, not page text, account names or avatar URLs.
- No credentials are stored, typed or transmitted by this command.
- L2, when it ships, stays same-origin, read-only `GET`, opt-in and rate-limited.

See the design: `docs-dev/copilot/20261203-login-verification-l0-l2.md`.
