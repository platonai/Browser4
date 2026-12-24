---
title: "Browser Modes — Session, Display, and Browser Source"
description: "Decision guide for browser4-cli's three orthogonal choices — session (default/named/SWARM), display (headless/headed/SUPERVISED), and browser source (backend-launched / attach --cdp / attach --extension) — plus bot-detection escalation, secondary knobs (profile mode, interact level, browser contexts, proxy) and the failure modes of each combination."
tier: decision
---

# Browser Modes — Session, Display, and Browser Source

Three **independent** choices decide how a `browser4-cli` run behaves — every run picks one value on each axis:

```
session (whose state container) × display (how it renders) × source (whose browser process)
```

**Decision order:** source first (does it reuse an existing login? who owns the process?) → session (concurrency, state isolation) → display (must a human participate?) → secondary knobs (§4).

> **Two hard constraints** limit the combinations:
> 1. **SWARM always launches its own browsers** — it cannot attach. `swarm create` accepts only `--profile-mode`, `--max-open-tabs`, `--max-browser-contexts`, `--display-mode`, `--channel`, `--clear-stale`, and the shared-profile `--session`/`--profile`.
> 2. **Display mode and channel are fixed when the session is created.** Reconnecting with `open --headed` or `open --channel` on an existing session ignores the flag (warning only when the requested mode differs from the active one); use `close` + `open` or `open --fresh` to change it.

---

## Quick Comparison

| Axis | Option | Choose it when | Cost / caveat |
|---|---|---|---|
| **Session** | default (unnamed) | one task, sequential script, CI one-liner | singleton — two processes without `-s` navigate each other's pages |
| | named `-s <name>` | **any parallelism**, per-task isolation, login survives reopens | one permanent profile dir per name, no automatic eviction |
| | `SWARM` | bulk, non-interactive, throughput | launches its own browsers only; needs the `browser4-swarm` plugin; first jobs wait ~30–60 s |
| **Display** | `HEADLESS` (default) | AI agents, CI, Docker, batch extraction | likelier to be fingerprinted as automation; nobody can intervene |
| | `GUI` (`--headed`) | a human must act (login, CAPTCHA, QR code); demos; visual debugging; one-shot bot-block retry | uses the desktop; impossible in CI / no-display environments |
| | `SUPERVISED` | external supervisor process (in practice an Xvfb-based wrapper on Linux) | inert unless a supervisor is configured; **not** implicitly headless |
| **Source** | backend-launched (`open`) | production batches, clean environments, CI | `close` terminates the browser process |
| | `attach --cdp` | debugging live issues, cloud browsers, Electron, SSH-tunnelled remote Chrome | needs a debugging endpoint (explicit on Linux/macOS); a channel name resolves common cases, else pass `--cdp <url\|port\|host:port>` |
| | `attach --extension` | "just use my own browser" with zero flags/ports | not for CI; one relay connection per browser; extension required |

## 1. Axis 1 — Session

| | Default (unnamed) | Named `-s <name>` | SWARM |
|---|---|---|---|
| Slot / state | one slot, `~/.browser4/cli-state.json` | one per name, `~/.browser4/sessions/<name>.json` | fixed id `SWARM`, `sessions/SWARM.json` |
| Second session | **refused** (`An unnamed session already exists…`) | always allowed | reused when the shape matches; a changed `--channel` / `--max-open-tabs` / `--max-browser-contexts` rebuilds it (pending tasks aborted) |
| Browser profile | shared Browser4 profile (`DEFAULT`) | dedicated `…/context/groups/named/PULSAR_CHROME/cx.<sessionUuid>` | rotation (`SEQUENTIAL`) or one-shot (`TEMPORARY`) |
| Concurrency | singleton | isolated per name, parallel-safe | parallel browser contexts + job queue |
| Commands | full set | full set | jobs only: `create` / `submit` / `query` / `status` / `result` / `list` / `close` |
| Footprint | 1 browser | 1 browser per session | 2 browser contexts × 8 tabs |

- Single task, sequential script, CI one-liner → default. **Any parallelism → always pass `-s <name>`:** the unnamed slot is shared by every invocation that omits `-s`, and `goto` silently reconnects to it (last writer wins). Named sessions keep their own cookies/login state across runs.
- `session default <name>` promotes an existing named session into the unnamed slot.
- Bulk, non-interactive, throughput → **SWARM** (`swarm create` → `swarm query --sql @q.sql --seed-file urls.txt --refresh`). Sequential multi-page crawling with link discovery is `crawl`; periodic repeats are `loop` — not swarm.
- `attach` and `open` share the session namespace: `attach --extension` fails with `An unnamed session already exists` unless you pass `-s <name>` or `close` first.
- A swarm session is isolated and needs the `browser4-swarm` runtime plugin — without it (or with `swarm.enabled=false`) the API answers `503 {"error":"Swarm not installed","message":"..."}`.
- On a fresh swarm session the first jobs stay `queued` ~30–60 s while the browser contexts boot — normal, not a stall.
- One `close` = one session; `close all` closes all sessions and clears local state but leaves the backend running. Named sessions create one permanent profile directory each; there is no automatic retention/eviction.

## 2. Axis 2 — Display Mode

| Mode | Flag | When it is right | Cost / risk |
|---|---|---|---|
| **HEADLESS** (default) | `--headless` (implicit) | agents, CI, Docker, batch extraction | likelier fingerprint; nobody can intervene |
| **GUI** | `--headed` / `open --display-mode GUI` | a human must act (login, CAPTCHA, QR code); demos; visual debugging; keeping a browser open for inspection; the **one-shot retry** after a headless bot block (see below) | uses the desktop; impossible in CI/no-display environments |
| **SUPERVISED** | `open --display-mode SUPERVISED` (swarm: `--display-mode SUPERVISED`) | external supervisor wraps Chrome — in practice an Xvfb-based wrapper on Linux | inert unless a supervisor is configured (see below) |

`--headed`/`--headless` and `--display-mode GUI|HEADLESS|SUPERVISED` are two spellings of one axis; `open` accepts exactly one (combining them is a usage error). `open --max-open-tabs <n>` caps tabs in the session's context.

**Resolution order:** (1) server `browser.display.mode` (shipped default `HEADLESS`); (2) the session's own preference — an explicit `displayMode` capability beats the `headed` boolean, and both beat the server default; (3) `open` always sends an explicit preference, so the server default applies only to sessions created by other clients.

**Environment overrides:** a GUI-less environment (headless CI, Docker) launches headless regardless of `--headed` — it degrades instead of failing. The standalone MCP server (`java -jar Browser4.jar --app mcp`) has no Spring config, so `--headless` is the only guard against a visible window; the last of `--headless`/`--headed` wins.

**Bot-detection escalation — headless → headed, once.** Headless stays the default, but a blocked page justifies going visible **for exactly one retry**:

1. **Recognise the block:** CAPTCHA or "verify you are human" widget, an interstitial/challenge page (Cloudflare, DataDome, Akamai, PerimeterX, hCaptcha), Google's `/sorry/` page, "unusual traffic" / "access denied" / "请求过于频繁" wording, or a page with an implausibly empty body. A wrong selector, slow SPA or 404 is not bot detection.
2. **Switch once**, keeping the session name so profile and cookies survive:

   ```bash
   browser4-cli -s <name> close                        # drop -s when the default session is in use
   browser4-cli -s <name> open --headed "<url>"        # retry the same step
   ```

   `goto` never changes the mode and `--headed` on a live session is ignored — `close` or `open --fresh` is mandatory.
3. **Notify the user** that the mode changed and why — a visible window must never appear silently: *"The site blocked the headless browser (bot detection), so I switched to headed mode and retried."*
4. **Stop after one retry.** If headed is blocked too, the block is fingerprint/IP-level: use the attach paths (§3), raise `--interact-level`, or report the site unreachable. Never oscillate.
5. **GUI-less environments degrade** `--headed` to headless — report that the retry actually ran headless instead of claiming a visible window.

**`SUPERVISED` caveat.** It does not mean "headless with a virtual display": Browser4 launches `supervisorProcess supervisorArgs chromeBinary chromeArgs` instead of Chrome, so the mode has an effect only when a supervisor is configured (`browser.launch.supervisor.process`, args in `browser.launch.supervisor.process.args` — typically `xvfb-run` on Linux). An unresolvable supervisor binary is dropped with a warning and Chrome starts normally. `SUPERVISED` does **not** imply headless: without a supervisor it behaves like GUI on a desktop, and Docker/headless environments force headless anyway.

**Headed-mode reliability and anti-bot notes**

- After `open --headed`, the CLI checks whether a visible window exists for **this session**; it warns only when the result is *hidden* (launched headless anyway or minimized) — then `close` and retry once. The check runs only for a freshly created session and returns `VISIBLE` (not launched headless **and** `Browser.getWindowForTarget` shows a non-minimized window), `HIDDEN`, or `UNKNOWN` (driver not created yet, missing PID marker, unreadable state) — "could not check" is neither success nor warning. It is session-scoped on every platform (this session's `launcher.pid`, its command line, its CDP driver); scripts get the same JSON from `browser_window_state` (`{visibility, verified, source, reason, observation{…}}`).
- Browser4 passes plain `--headless` (never `--headless=new`), forces `--disable-blink-features=AutomationControlled`, and leaves UA rotation off (rotation itself is detectable).
- **Stealth payload is conditional on `navigator.webdriver`:** the default stealth provider ships the puppeteer-extra-plugin-stealth bundle as `browser4-core/browser4-behavior-default/src/main/resources/js/browser4-stealth.js` and delivers it through `BrowserStealthProvider.documentStartScripts()`; it runs only when `navigator.webdriver === true` (CDP-driven browsers: `attach --cdp`, Puppeteer/Playwright) to hide automation flags, and for `false` (extension-attached real browsers, every Browser4 launch) it does nothing (the base library's unguarded `js/stealth.js` is suppressed; pinned by `PageWorldStealthPayloadTest`). Evidence: `docs-dev/copilot/bot-stealth-probes/README.md`.
- **`HeadlessChrome` UA token is replaced at launch, headless only:** an explicit `--user-agent` sets Chrome's reduced native form (`<major>.0.0.0`) for the host platform, reaching every JS scope; headed already reports it natively and is untouched. Tune with `browser.launch.user.agent`, disable with `browser.launch.user.agent.stealth=false`; an unresolvable Chrome major warns and keeps the native UA (expect `HeadlessChrome`).
- **Master switch `browser.stealth.enabled` (default `true`):** `false` turns off every Browser4 stealth injection (page-world `browser4-stealth.js` and the headless UA replacement) while human-like input and the isolated-world runtime keep working — use it for a fingerprint browser. Set in `application.properties` or `-Dbrowser.stealth.enabled=false`. **ego-lite and CloakBrowser skip the stealth layer automatically.**
- `navigator.deviceMemory` / `maxTouchPoints` are Chrome's own host readings, not overrides — compare with plain `chrome --headless` before filing a bug. A driven tab reports **visible and focused** via `Emulation.setFocusEmulationEnabled` without being activated; `browser.focus.emulation=false` keeps the real window state (background throttling preserved, at the cost of `hidden` / `hasFocus()==false` readings).
- `console` reads via the protocol (no page patch) from the first `console` call of a session; an extension relay that cannot enable the domain falls back once to a page-side buffer, and a relay that drops events prints an empty list ("capture unavailable"). `browser.console.capture=false` opts into the page-side patch.
- Pointer movement is humanised: the pre-click move lands within ±2 px of the element center (clamped to the box); explicit `mousemove` coordinates are not jittered. Clicks are **trusted** (`Input.dispatchMouseEvent`, real coordinates) with a DOM-dispatch fallback for occluded / `pointer-events:none` / in-frame targets. `mousemove` coordinates are **main-frame viewport CSS pixels** (same as `getBoundingClientRect()`/`get box`), outside-viewport = "leave the page"; `snapshot`/`htmlsnapshot` boxes are document-absolute — pass with `mousemove --space document` or use `snapshot --viewport-boxes`. `--steps`/`--duration` replace the human-like path.
- Strong bot protection may still block: prefer attach paths (axis 3), raise `--interact-level` (§4), or report it. GUI mode is also diagnosis mode (the pool closer can keep the browser open at `chrome://version/` / `chrome://history/`). No mode-specific video/clipboard/download behaviour exists.

## 3. Axis 3 — Browser Source

| | Backend-launched (`open`) | `attach --cdp` | `attach --extension` |
|---|---|---|---|
| Browser | Chrome by default, or ego lite / Brave / CloakBrowser via `open --channel` — launched by Browser4 | any already-running CDP endpoint: Chrome/Edge/Electron/cloud | running Chrome/Edge **with the Browser4 extension installed** |
| Setup | none | `--remote-debugging-port=N` + non-default `--user-data-dir`, or `chrome://inspect/#remote-debugging` → "Allow remote debugging for this browser instance" | install the extension; optionally `BROWSER4_EXTENSION_TOKEN` skips the approval dialog |
| Login state | whatever the Browser4 profile holds (or `state save`/`state load`) | the real profile you are using | the real profile you are using |
| Connection check | — | candidates from `DevToolsActivePort` + process listeners are probed; the first endpoint that can host a page wins (HTTP `/json` page targets, or a browser-level WebSocket answering `Target.getTargets`); loud errors otherwise | session stays pending until the extension connects; pending connections expire after ~2 min |
| `close` behaviour | **terminates the browser process** | disconnects; the browser keeps running, but the driven tab is closed | disconnects the relay; the browser keeps running, driven tabs removed (`chrome.tabs.remove`) |
| Connection drops | a new session can be created | **never silently replaced** — the command errors and asks you to re-attach | same, and a stale extension session is auto-reconnected once |
| Concurrency | one browser per session | several sessions may attach to the same browser | **one relay connection per browser** — a new attach tears down the previous one |
| Works in CI | yes | only with an explicitly started browser/endpoint | no (needs an interactive Chrome with the extension) |
| Best for | production batches, clean environments, CI | live debugging, cloud browsers, Electron, SSH-tunnelled remote Chrome | "just use my own browser" with zero flags/ports |

**Managed browser channel (`open --channel`)** — `chrome` (default), `brave`, `ego-lite`, `cloakbrowser`. `ego-lite` resolves from `ego.path` or the standard install locations (`Program Files` / `Program Files (x86)` / `LOCALAPPDATA` under `Citro Labs\ego lite\Application\ego.exe`); `cloakbrowser` is user-installed (`cloakbrowser.path`, `CLOAKBROWSER_BINARY_PATH`, or newest `~/.cloakbrowser/chromium-*`), and a missing binary fails the launch instead of silently running Chrome. Everything after the binary choice (CDP transport, profile modes, `close` reaping) is standard managed-launch machinery. The channel is fixed at creation (reconnect ignores it; use `close` or `open --fresh`). Any other channel name (`msedge`, …) is attach-only — `open` rejects it with a hint to `attach --cdp`.

> **ego lite and CloakBrowser own their anti-detection behaviour.** Browser4 injects no stealth layer into those sessions — no page-world `browser4-stealth.js` and no `--user-agent` rewrite, regardless of `browser.stealth.enabled`; human-like input still applies, automatically. Managed ego launches also write `webrtc.ip_handling_policy = disable_non_proxied_udp` into the profile's `Preferences` (the `--force-webrtc-ip-handling-policy` switch is ignored by Chromium 156; an existing value wins). Attaching instead? Set the same key in the running profile's `Default/Preferences` while ego is closed, then restart.

**`attach --cdp` endpoint resolution** — `--cdp` takes a channel name (`chrome`, `msedge`, `ego-lite`, …), an HTTP endpoint, a WebSocket URL, a bare port, or `host:port`. A channel resolves in tiers (the browser's `DevToolsActivePort`/debug port first, then its other listeners, the channel default and a 9222–9333 scan), so a `--remote-debugging-port=0` browser is found on every platform while `chrome://inspect/#remote-debugging` stays attachable over its browser-level socket. The endpoint is verified (page targets + browser family) before anything binds. Attaching binds an existing page tab or a new `about:blank`; `close` closes that tab and leaves the browser running. See [attach.md](attach.md#endpoint-resolution-channel-name), [close semantics](attach.md#close-vs-disconnect).

**`attach --extension` constraints** — non-debuggable pages (`chrome://`, `edge://`, `devtools://`, extension pages) are filtered, and navigating to `chrome://` can drop the relay; every attach creates a new session/tab scope (use `-s <name>` to keep one across re-attach); `--extension` combines with neither `--cdp` nor `--endpoint`; `BROWSER4_EXTENSION_TOKEN` only auto-approves the connect page (not a security boundary); `--extension <channel>` opens the connect page only in that channel and fails on a wrong family ([attach.md](attach.md#verify-the-actual-browser-after-attach)).

**`SYSTEM_DEFAULT` profile mode is deprecated.** Pointing Browser4 at an everyday profile no longer works with Chrome ≥143: use an attach path to act as the logged-in user, or `state save` / `state load` to move authentication into a managed session.

## 4. Secondary Knobs

| Knob | Values / default | Why it matters |
|---|---|---|
| `--profile-mode` | `DEFAULT` (shared) · `SEQUENTIAL` (rotating pool) · `TEMPORARY` (one-shot) · `SYSTEM_DEFAULT` (deprecated) · `PROTOTYPE` (advanced) | Isolation vs state retention vs proxy rotation. `DEFAULT`/`SYSTEM_DEFAULT`/`PROTOTYPE` use 1 context and no tab limit; `SEQUENTIAL`/`TEMPORARY` rotate a pool |
| `--interact-level` | `FASTEST` … `DEFAULT` … `BEST_DATA` | Interaction profile + delay preset: higher = more human-like, more complete data, slower. The main "behave less like a bot" knob |
| `--max-browser-contexts` / `--max-open-tabs` | swarm: 2 contexts × 8 tabs | Each context is a browser instance — the throughput/memory dial |
| Browser contexts (server) | `browser.context.number=2`, `browser.max.open.tabs=8` | Global defaults for managed browsers |
| Navigation settle | `browser.navigation.settle.ms` (default `1000`; env `BROWSER4_NAVIGATION_SETTLE_MS`; `0` disables) | `goto`/`open`/`reload`/history return when the page stops changing; the budget caps only pages that keep mutating. Not a substitute for `wait "<css>"` |
| Proxy rotation | `proxy.rotation.url`, only `SEQUENTIAL`/`TEMPORARY` | Rotation requires giving up the shared `DEFAULT` profile. Fixed proxy: `browser.launch.chrome.args=--proxy-server=…`; [ip-proxy.md](../../../docs/ip-proxy.md) |
| Browser channel | managed = Chrome / Brave / ego lite / CloakBrowser; attach = chrome*/msedge*/ego-lite | ego lite and CloakBrowser need their binary installed; Edge/Canary/Electron/cloud → attach only |
| Platform | GUI-less envs force headless; sandboxed shells need writable `BROWSER4_RUNTIME_DIR` / `BROWSER4_CLI_STATE_DIR` | Whether headed is possible and whether the backend can start |
| Lifecycle | `close` · `close all` · `swarm close` | `swarm close` also aborts pending tasks; forgetting it holds contexts and the worker pool |
| Observability | `list` (Connection shows the **actual** browser, flagging channel mismatches; Display shows creation-time mode) · `status` · `screenshot` | Confirm the real browser after attach — the wrong profile looks like "lost login state" |
| Cold start / concurrency | first `open` starts the runtime; first swarm jobs wait 30–60 s; commands on one session are serialized | Do not diagnose a cold start as a hang; parallelism comes from multiple sessions/contexts |

## Decision Tree

```
Need to drive a browser
├─ Need the login/state of the browser you already use, a live page, a cloud
│  browser, or Electron?
│  ├─ No debugging-port setup wanted → attach --extension [channel]
│  │    (avoid chrome:// pages; one session per browser; not for CI)
│  └─ Controlled/remote endpoint → attach --cdp <url|host:port|channel>
│       (a channel finds DevToolsActivePort on every platform; close leaves it running)
├─ Bulk, non-interactive, throughput?
│  └─ swarm create [--profile-mode TEMPORARY] [--max-browser-contexts N]
│     → swarm query --sql @q.sql --seed-file urls.txt --refresh   (plugin required; always swarm close)
├─ Parallel work, several tasks, or isolated state?
│  └─ one `-s <name>` per task (dedicated profile; login survives reopens)
└─ Otherwise → default session, `open --headless <url>`
   ├─ Human must act (login/CAPTCHA/demo) → `open --headed` (mode fixed at creation: close/--fresh to change)
   ├─ Blocked as a bot (CAPTCHA / challenge / empty body)?
   │    → close → open --headed with the same `-s`, retry ONCE, tell the user;
   │      if headed fails too → attach (§3), raise --interact-level, or report it
   ├─ Throwaway environment → `--profile-mode TEMPORARY`
   └─ Page withholds data from "robots" → raise `--interact-level` or switch to attach
```

## When to Use Each

| Scenario | Session | Display | Source |
|---|---|---|---|
| Routine AI-agent automation | default, or one `-s` per task when parallel | headless | managed |
| Authenticated site with bot protection | `-s <name>` (keep the profile) | headed for the first login, else headless | `attach --extension` |
| Headless session blocked as a bot (CAPTCHA / challenge / empty body) | same `-s <name>` so the profile survives | **headed retry once**, then stop and report | managed; attach if the retry is blocked too |
| Human-in-the-loop (CAPTCHA, 2FA, demo) | default/named | **headed** | managed or attach |
| Bulk extraction (hundreds–thousands of URLs) | SWARM | `HEADLESS` | managed (swarm's own contexts) |
| Debugging a live issue / user's session | `-s debug` | n/a | `attach --cdp` |
| Cloud browser / headless server / Electron | `-s cloud` | n/a | `attach --cdp <ws\|url>` |
| CI / Docker | default | headless (forced) | managed |
| One-off clean scrape | default | headless | managed + `--profile-mode TEMPORARY` |

## Quick Patterns

```bash
browser4-cli open --headless https://example.com                   # one-off in the default (singleton) session
browser4-cli -s task-a open --headless https://example.com         # parallel work, isolated profile
browser4-cli -s task-a open --headed https://example.com           # human must act; profile reused afterwards
browser4-cli attach --extension                                    # reuse your own logged-in browser
browser4-cli attach --cdp http://localhost:9222                    # remote endpoint; `close` leaves it running
browser4-cli swarm create --profile-mode TEMPORARY --max-browser-contexts 4
browser4-cli swarm query --sql @q.sql --seed-file urls.txt --refresh
browser4-cli swarm close
```

Display mode is fixed at session creation — `close` + `open`, or `open --fresh`, to change it. When a page withholds data from "robots", raise `--interact-level`.

## Limits Worth Verifying Before You Rely On Them

Both behaviours are documented but unasserted; runnable scripts under `browser4-tests/tests-production/` print a verdict and always exit 0.

- **A. Named-session profile across a backend restart** — the backend's name→UUID map is in memory, so after a restart reopening by name may resolve to a new UUID and an empty profile: `pwsh browser4-tests/tests-production/verify-named-session-profile.ps1 -RestartBackend`. `STABLE` = same session id and marker cookie returned; `REBOUND` = identity lost — persist auth with `state save`/`state load`. The restart step is destructive: `browser4-cli stop` also sweeps every Browser4-launched browser.
- **B. What `close` does to attached-session tabs** — start `chrome --remote-debugging-port=9222 https://example.com`, then `pwsh browser4-tests/tests-production/verify-attach-close-tabs.ps1 -Cdp 9222`; it reports `PROCESS SURVIVED`/`KILLED` and `TABS CLOSED`/`UNTOUCHED`. Extension sessions: compare `tab list` before/after `close` (the relay removes driven tabs via `chrome.tabs.remove`).

**Measured (2026-09-11, CLI 4.13.17 / bundle 4.13.14-SNAPSHOT — re-run after a bundle rebuild):** named session across a restart = **REBOUND** (id changed `b8c986c7…` → `8d99d197…`, persistent marker cookie gone); `close` on a CDP-attached session = **PROCESS SURVIVED + TABS CLOSED** (pre-existing tab stayed open). Confirms [attach.md](attach.md#close-vs-disconnect).

**Other open points:** `PROTOTYPE` is documented as the base for `SEQUENTIAL`/`TEMPORARY`, but its in-repo generator creates a default profile — treat it as advanced/unverified. Mode-specific media behaviour (video, clipboard, downloads) is not implemented per mode.

## Reference Map

- [attach.md](attach.md) — full `attach` reference (CDP and extension)
- [swarm.md](swarm.md) — swarm session, jobs, and lifecycle
- [decision-trees.md](decision-trees.md) — which extraction method to use
- [storage-state.md](storage-state.md) — moving auth state into managed sessions
- [load-options-guide.md](load-options-guide.md) — `-interactLevel` and friends
- [external-agent-browser-selection.md](external-agent-browser-selection.md) — how an external MCP agent picks `session.open` vs `session.attach` (capabilities, channel/display/profileMode matrix, escalation, examples)
