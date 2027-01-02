---
title: "blood — capability notes"
description: "Required reading before using Blood Browser with Browser4. Resolver configuration, the Security.enable bridge, supported WebSocket attach, and the limits of this integration."
tier: procedure
---

# blood — capability notes

> **Verification status: managed launch and WebSocket attach functional flow verified on
> Blood 0.1.14 on Linux.** The native Windows build is CLI-only and cannot serve CDP; see
> [Limits](#limits).

Blood is a native, non-Chromium headless browser written in Blood, with its own engine and
CDP server. It intentionally rejects `Security.enable` with `-32601`.

## Quick Start

- Managed backend channel: `browser.channel=blood` (aliases `blood-browser`,
  `blood browser`). The resolver starts
  `blood-browser serve --cdp --host … --port …`.
- Binary lookup: `blood.path` first, then `blood-browser` on `PATH`, then common install
  locations (`~/.local/bin/blood-browser`, `/usr/local/bin/blood-browser`; on Windows,
  `%LOCALAPPDATA%\Programs\Blood Browser`, `%USERPROFILE%\.local\bin` and
  `%USERPROFILE%\bin`, where the native build is CLI-only — see Limits).
- Attach to a running Blood over its browser-level WebSocket URL from `GET /json/version`:

```bash
WS_URL=$(curl -fsS http://127.0.0.1:9222/json/version | jq -r .webSocketDebuggerUrl)
browser4-cli -s blood-ws attach --cdp "$WS_URL" --create-tab
browser4-cli -s blood-ws goto "https://example.com"
```

## When to Use

Use Blood for headless extraction and interaction when a native non-Chromium engine is
wanted. Blood does not hide: its upstream documentation says it gives its own name and that
sites blocking bots will block it too. It has no built-in stealth layer; Browser4's standard `stealth.js`
injection applies (`stealthInjectable = true`). Managed Blood keeps its own User-Agent
(`… blood-browser/0.1`); Browser4's Chromium User-Agent rewrite does not apply. Do not use
Blood for workflows that depend on Chromium-only CDP domains.

## How It Works

### The `Security.enable` bridge

Browser4's base protocol sends `Security.enable` while enabling the network domain. The
plugin (`browser4-plugins/browser4-browser-blood`) wraps each Blood CDP session's browser
and page transports in `BloodCdpTransport` under
`ai.platon.pulsar.browser.compat.patch.blood`. It answers **only** a command whose method is
exactly `Security.enable`, locally, with a synthetic `{"id":<same id>,"result":{}}` reply;
the command never reaches Blood. Every other command and error passes through unchanged —
including `Security.disable` (not intercepted; not sent during verification),
`Security.setIgnoreCertificateErrors`, and other `-32601` errors. No core or base-library
code is changed, and Chrome remains the default browser.

The plugin also registers `BloodCdpConnector`, which claims an attach WebSocket after
reading the `blood-browser` marker from `/json/version` on the same host and port (Blood
disguises its `Browser` field as `Chrome/151`).

### Tabs and CDP service

`BloodChromeService` wraps the standard `ChromeService` and builds DevTools sessions over
`BloodCdpTransport`. Managed launch and WebSocket attach both use the browser-level
WebSocket service (`PulsarBrowser(browserWebSocketUrl)`), which discovers and manages tabs
with `Target.getTargets` / `Target.createTarget` on the browser socket; an HTTP-backed
delegate would keep its `/json/*` behavior. Managed launch resolves the browser WebSocket
URL from `/json/version` on the configured `cdpHost:cdpPort`.

## Limits

- **Native Windows build is CLI-only.** The experimental Windows x64 binary (0.1.14) rejects
  `serve --cdp` and `serve --webdriver` with `CDP and WebDriver servers are not available in
  the experimental Windows build. Use WSL`; its page commands (`html`, `text`, `screenshot`,
  etc.) work. The Windows installer installs this CLI-only binary. Browser4 managed launch
  needs Browser4 itself running on Linux or macOS with the Linux/macOS Blood binary;
  `blood.path` is a binary path, so a Windows Browser4 backend cannot launch a Linux binary
  from WSL. Attaching a Windows Browser4 backend to the browser-level WebSocket address of a
  Blood server running in WSL is a possible route, but it is untested.
- **HTTP-port-only attach is not covered.** `attach --cdp http://127.0.0.1:9222` or
  `--cdp 9222` takes the local HTTP path in `PulsarSessionManager`, constructs
  `PulsarBrowser(port = port)` directly, and bypasses `CdpBrowserConnector`; navigation fails
  at `Security.enable`. Use the advertised browser-level WebSocket URL instead.
- **Only unauthenticated `ws://` browser-level `/devtools/browser/...` URLs are claimed.**
  Token-protected Blood servers (`--token` / `BLOOD_BROWSER_TOKEN` or `?token=`) and `wss://`
  servers are not supported; URLs with credentials, root sockets, page sockets, and other
  WebSocket routes are not claimed. Root, token and other unsupported `ws://` addresses can
  appear to attach through the unbridged fallback, then fail at `goto` with
  `'Security.enable' wasn't found`; `wss://` fails at attach. `--cdp-format browser` does not
  broaden this claim. Use the advertised URL.
- **Managed stop race:** after `browser4-cli stop`, a managed Blood process can sometimes
  keep running (also seen with Lightpanda), so check for it and end it.
- **Engine edges are partial:** Blood implements only part of CDP, so HTTP-status reporting,
  accessibility refs, downloads and `networkidle` are not guaranteed; probe them with
  [non-standard-browsers.md](non-standard-browsers.md#how-to-probe-a-new-engine-before-relying-on-it).

## Patterns

### Managed session with Blood

Use a new named session with `open --channel blood`; this selects Blood even
when a backend is already running (`BROWSER4_SERVER_OPTS` only affects a newly
started backend, and `goto` can reuse an existing session).

```bash
browser4-cli -s blood-managed open --channel blood "https://example.com"
browser4-cli -s blood-managed eval "() => navigator.userAgent"
```

The User-Agent output includes `blood-browser/0.1` when the session is running
Blood.

### Read the page after an attached session

```bash
browser4-cli -s blood-ws eval "() => document.title"
```

## Flags

| Key / flag | Default | Effect |
|---|---|---|
| `blood.path` | — | Explicit path to the `blood-browser` executable (takes precedence over `PATH`). |
| `browser.channel=blood` | — | Selects the Blood resolver for a managed backend launch; aliases are `blood-browser` and `blood browser`. |
| `open --channel blood` | — | Selects Blood for a new named session, including when a backend is already running. |
| `-s blood-ws` | — | Names the attach session; `-s` is a global flag and must come before the command. |
| `--cdp '<ws-url>'` | — | Attach to a running Blood over its browser-level WebSocket URL. |
| `--create-tab` | off | Create the first page when the attached endpoint has no page target. |

## Errors & Recovery

- **`blood-browser` not found on managed launch** — set `blood.path` to the executable or
  install Blood and put `blood-browser` on `PATH`.
- **Chromium endpoint mistakenly expected to use Blood** — Blood connector verification
  requires the `blood-browser` marker in `/json/version`; Chromium endpoints stay on the
  default transport. Blood's `/json/version` reports `Browser: Chrome/151…`, so read the
  User-Agent marker when probing it.
- **Other `-32601` errors still appear** — expected: the plugin answers only
  `Security.enable`. Prefer CSS selectors and content assertions over Chromium-only domains.
