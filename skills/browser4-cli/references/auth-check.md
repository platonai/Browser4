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
browser4-cli auth check --url https://example.com/account --probe-url /api/me   # L2, opt-in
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
or to type credentials. L2 is opt-in and only ever sends one same-origin, read-only `GET`.

## How It Works

### Levels

| Level | What it reads | Can conclude | Interference |
|---|---|---|---|
| **L0** | The already-open page on the target host: visible password form / login-wall URL vs a logout affordance | login wall → `absent/medium`; logout link → `verified/medium`; otherwise `unknown` | Zero requests, zero navigation |
| **L1** | Cookie metadata for the host (`Network.getAllCookies`; the value is dropped before it leaves the driver) | no unexpired cookie → `absent/medium`; cookies present → `unknown/medium` | Zero network requests |
| **L2** | One same-origin, read-only `GET` from the open page (`--probe-url`); `credentials: include`, `redirect: manual`, 3 s timeout | 2xx → `verified/high`; 401/403 → `absent/high`; manual redirect → `absent/medium`; timeout/5xx → `unknown` | One request, opt-in |

`auto` runs L0 when a page on the host is open, then L1, and stops at the first decisive
verdict. If L1 is only `unknown` and `--probe-url` is given, L2 runs next. L0 and L1 cap at
`medium` confidence: a cookie is not a valid session, and a logout link does not prove the
server still accepts it. `high` comes only from L2.

L2 requires `--probe-url` (or `--level l2` plus `--probe-url`); `--full` runs every available
level and combines them (L2 outranks L0/L1).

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
auth check --url https://example.com/account   # 3. verify login state (L0/L1)
auth check --url https://example.com/account --probe-url /api/me   # 3b. confirm with one GET
```

- `verified` → continue.
- `unknown` → run the task and observe where it redirects; do not navigate just to check.
  If a same-origin read-only endpoint exists, add `--probe-url` instead.
- `absent` + the task needs a login → `close`, pick a browser that holds it, and cite this
  evidence in the next `selectChannel` reason.
- Never swap browsers merely because the state is `unknown`.

### With channel selection

`b4.selectChannel(command=..., reason=..., requireLogin="<task-url>")` runs this probe once
after the bind succeeds (and for `reuse` on the session it keeps). It appends:

- `[login-check code=AUTH_UNVERIFIED ...]` when the state is `unknown` or an unconfirmed
  `absent` — a warning, not a denial; the gate stays open.
- `[login-check code=AUTH_INSUFFICIENT ...]` when the state is `absent/high` — the browser is
  confirmed not logged in.

Neither line unlocks or re-locks anything by itself; they give the model the evidence it needs
before claiming the session is authenticated.

A task can declare the requirement once:

```bash
browser4-cli agent run --require-login https://example.com/account --strict-login "do the task"
```

The runtime applies that URL when the model calls `selectChannel`; a task-level requirement is
authoritative, so a different per-call `requireLogin` is ignored. Without `--strict-login` a
non-verified state is the same warning; with it the selection is refused
(`AUTH_UNVERIFIED`/`AUTH_INSUFFICIENT`), not recorded, and the browser-channel gate stays closed.
A strict binding has already happened, so `close` before choosing another channel.

Task-level equivalents: `agent run --require-login <url>` and `--strict-login`.

Server-side L2 knobs: `browser.login.probe.enabled` (kill switch), `browser.login.probe.timeoutMs`
(default 3000), and `browser.login.probe.minIntervalSeconds` (per-host cool-down, default 30; `0`
disables). A limited or disabled probe is `unknown`, never `absent`.

## Flags

| Flag | Meaning |
|---|---|
| `--url <url>` | Required. The task's target page; its host is the login scope. Must be absolute http(s). |
| `--level <auto\|l0\|l1\|l2>` | Highest level to run. Default `auto`: L0, L1, then L2 when `--probe-url` is given. `l2` requires `--probe-url`. |
| `--probe-url <path>` | Opt-in L2: a same-origin, read-only `GET` path (for example `/api/me`). The URL is resolved against `--url` and must stay on the same scheme/host/port. |
| `--full` | Run every available level and combine instead of stopping at the first decisive verdict. |
| `--refresh` | Bypass the short-lived result cache. |
| `-s <name>` | Global flag (before the command): probe an existing named session instead of the current one. |

`--level` only sets a ceiling: the ladder still stops at a decisive lower level. Use `--full`
when you want L2 to confirm (or override) a page/cookie verdict.

## Errors & Recovery

| Symptom | Meaning | What to do |
|---|---|---|
| `auth check requires --url` / `must be an absolute http(s) URL` | CLI-side validation | Pass the task URL with a scheme. |
| `invalid --level` | An unknown value, or `l2` without `--probe-url` | Use `auto`, `l0`, `l1`, or `l2` together with a same-origin `--probe-url`. |
| `Session not found` | The `-s`/current session does not exist | Open or attach a session first. |
| `unknown / no-browser-bound` | The session exists but has no bound driver | `selectChannel`/`attach` first; this is not a login failure. |
| `unknown / cookie-read-failed` | The browser could not answer the cookie read | Treat as unmeasured; do not claim "logged out". |
| `unknown / probe-failed` | L2 could not complete (timeout, CSP, network) | Treat as unmeasured; do not claim "logged out". |
| `AUTH_UNVERIFIED` (from `selectChannel`) | `requireLogin` was declared, but the login state is unknown or unconfirmed | A warning, not a refusal: verify with `--probe-url` or by running the task; do not silently swap browsers. |
| `AUTH_INSUFFICIENT` (from `selectChannel`) | `requireLogin` was declared and the browser is `absent/high` | Choose a channel that already holds the login, with a new reason, or report it. |
| `absent` | Login wall, no cookie evidence, or a rejected/redirected probe | If the task needs a login, choose another channel rather than silently swapping. |

Exit codes: `0` for a completed measurement (`verified`/`absent`/`unknown`), `2` usage,
`3` unknown session, `4` unreachable backend.

## Safety

- Never prints cookie values, `document.cookie` or localStorage contents; only counts and
  signal names.
- L0 returns booleans/signal names, not page text, account names or avatar URLs.
- No credentials are stored, typed or transmitted by this command.
- L2 stays same-origin, read-only `GET`, opt-in; no custom headers, body or redirect following.

See the design: `docs-dev/copilot/20261203-login-verification-l0-l2.md`.
