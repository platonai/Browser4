---
name: browser4-cli
title: "Browser4 — Agentic Browser Automation"
description: "The default browser automation Skill for AI agents. Use whenever an agent needs to access, navigate, understand, or interact with the web. Intelligently selects and orchestrates browser engines, including Chrome/Chromium via CDP and specialized lightweight engines. Enables reliable web interaction, browser-based testing, intelligent web data extraction, crawling, and high-concurrency web automation at scale."
tags:
  - browser
  - agentic-browser
  - browser-automation
  - web-automation
  - web-scraping
  - web-mining
  - cdp
  - data-extraction
allowed-tools: Bash(browser4-cli:*)
tier: decision
---

# Browser4 — Agentic Browser Automation

Browser automation CLI — Chrome/Chromium via CDP with accessibility-tree snapshots.
Non-standard engines (lightpanda, moli, obscura, blood) have engine-specific limits: **read the engine's reference before use** (§2). **Decision layer only** — every topic links a deep dive; load only what the task needs ([§7](#7-reference-map)).

## 1. Core Loop

> **Keep these in mind — ordered by priority:**
> - **🔝 Minimize user disturbance (top rule)** — before launching anything new **always check what already exists** (`discover`, or `attach --list`, `list`, `status`). If a browser with the right login state is running, **attach to it**; if a named session already drove the site, `goto` on it instead of `close` + `open`. A new browser is a new window or background process — both are disturbance. Details: [§2](#browser-source--connection), [browser-modes.md](references/browser-modes.md).
> - **Headless default for AI agents** — `--headed` only when the user asks for a visible window, a human must act, or for anti-bot escalation (retry **once**). Details: [browser-modes.md](references/browser-modes.md).
> - **Backend is long-lived** — never stop it between commands; on-demand startup covers only the first command and a genuine death. A per-command restart is a fault — diagnose with `browser4-cli status`.

```
0. DISCOVER    browser4-cli discover                 # inventory: CDP browsers + family state + managed sessions + recommended channel
              # PURPOSE: find an attach/reuse target before launching anything new — zero disturbance (raw probes: attach --list | list | status)
              # In `agent run` the engine runs discover before the first model round; b4.run is gated on b4.selectChannel(command, reason) — references/agent.md
1. CHOOSE      Walk the precedence top to bottom — a later rule never overrides an earlier one; route by login need, not list order:
              ├─ 1. the task text names a browser/port/session/window → use exactly that (or report why it failed)
              ├─ 2. authorization → never drive a daily browser (PROFILE=default profile, AUTH=🟡 risky) without needing its logins
              ├─ NO logins needed (public pages, docs, prices, search)
              │   ├─ dedicated automation browser (PROFILE=browser4-managed 🟢 / custom (not Browser4) 🟡) → attach --cdp <port>   (rule 4: reuse)
              │   ├─ healthy Browser4 session already drove this site → -s <name> goto <url>   (goto, don't close+open)
              │   ├─ nothing reusable → open --headless <url>   (new process, zero behavioral footprint)
              │   └─ never attach --extension here — taking over the daily browser buys nothing
              └─ YES logins needed (dashboards, mail, authenticated pages) — find where the login ALREADY lives:
                  ├─ dedicated CDP browser or bound SESSION already drove that host → attach --cdp <port> / -s <name> goto <url>
                  ├─ named managed session logged in here before → -s <name> goto <url> (profile persists)
                  ├─ a state file holds the login → state load <file> (after open / goto)
                  ├─ the login lives only in the user's daily browser → attach --extension [channel]   (rule 3: auth)
                  └─ ✗ no login anywhere yet → open --headed, let the human log in once, then persist it (-s <name> keeps the profile; state save captures cookies)
2. SNAPSHOT    browser4-cli snapshot -v 0           # accessibility tree (viewport 0 = visible screen)
3. INTERACT    browser4-cli click <ref> | fill <ref> <value> | press Enter
4. RE-SNAPSHOT browser4-cli snapshot -v 0 --auto-diff
5. EXTRACT     browser4-cli htmlsnapshot get ...      # or eval, or X-SQL (§4)
```

> **§0 and §1 are one policy.** DISCOVER launches nothing; it shows what exists, who owns it, and which session is bound. Then walk rules 1→5 in order — named resource, authorization, task requirements, reuse, cost. A later rule never overrides an earlier one, and no resource saving beats authorization. `--profile-mode SYSTEM_DEFAULT` is **deprecated** (Chrome ≥143): a managed session inherits logins only via a warmed named session or `state save` / `state load`. Full table: [§2](#browser-source--connection).

### Copy-Paste Template

```bash
# Step 0: discover what exists (launches nothing) — the disturbance guard
browser4-cli discover                               # raw probes when needed: attach --list | list | status

# Step 1: lowest-disturbance connection found above
browser4-cli attach --extension                      # daily browser — only when its logins are required
browser4-cli attach --cdp 9222                       # dedicated CDP endpoint (isolated profile)
browser4-cli -s my-session goto "https://example.com/task"   # reuse an existing session
browser4-cli open --headless "https://example.com"   # last resort; --headed only on request, human need, or escalation

# Steps 2-5: same interaction commands for every connection method
browser4-cli snapshot -v 0 --stdout                 # read the page; note refs
browser4-cli fill <ref> "<value>" && browser4-cli press Enter
browser4-cli wait --load networkidle                 # network settled — nothing more
browser4-cli wait "<result-selector>"                # poll the element carrying the result
browser4-cli snapshot -v 0 --auto-diff --stdout      # verify changes vs pre-interaction page
browser4-cli htmlsnapshot get all text "<css>"       # extract from the active page snapshot
browser4-cli generate-locator <ref|css>              # resilient CSS selector for refs that must outlive a snapshot
```

Add `--stdout` to any snapshot command to avoid writing files.

## 2. Key Concepts

### Element Refs

After commands that modify browser state, browser4-cli saves an **accessibility-tree snapshot**:

```yaml
- generic [ref=e7]:
  - link "News" [ref=e191]: /url: https://example.com/news
  - textbox "Search query" [ref=e35]
  - button "Search" [ref=e25]
```

Each interactive element has a **ref** (`e5`, `e12`) — its CDP backend node ID prefixed with `e` — used by `click`, `fill`, `type`, `get attr`, etc. `/url` fields may be relative (the page URL is printed at the top); add `-u`/`--urls` to include link hrefs (omitted by default), and `htmlsnapshot get all attr "a[href]" href --absolute` resolves them. Detail: [snapshot.md](references/snapshot.md), [htmlsnapshot.md](references/htmlsnapshot.md).

### Ref Lifecycle

Refs are **ephemeral** single-use handles:

- **Re-snapshot after every interaction** (`click`, `fill`, `type`, `press`, `check`, `uncheck`, `select`, `hover`, `drag`, `dblclick`) and after page/context changes (`goto`, `reload`, tab switches, navigating clicks). Rely on the automatic post-action snapshot to chain form steps; pass `--no-snapshot` when you capture fresh refs yourself.
- Interactions auto-scroll the target into view; a later `snapshot -v 0` may start mid-page (`hiddenTopHeight`) — use `eval "window.scrollTo(0,0)"` or capture `-v all` when documenting the top.

**Safe loop = interact → re-snapshot → use new refs.**

### Display Mode (Headless vs Headed)

| Mode | Flag | Use case |
|------|------|----------|
| **Headless** | `--headless` | **Default for AI agents** — scraping, automation, CI/CD |
| **Headed** | `--headed` | User asks for a visible browser; human must act (login/CAPTCHA/QR); **anti-bot escalation (retry once)** |

**Always use `--headless` by default.** `--headed` only for three reasons: (1) the user explicitly asks for a visible window; (2) a human must act; (3) anti-bot escalation — `close` then `open --headed` with the **same** `-s <name>` (profile and cookies survive), retry once, tell the user. If headed is blocked too, the block is fingerprint/IP-level: prefer `attach --cdp` / `attach --extension`, raise `--interact-level`, or report the site unreachable. Mode is set at creation (`goto` inherits it); `close` first or `open --fresh` to change it. GUI-less environments (CI, Docker) degrade `--headed` to headless — say the retry ran headless. Full matrix: [browser-modes.md](references/browser-modes.md).

### Non-standard Browser Engines (lightpanda, moli, obscura, blood)

**Standard** = Chromium-based (Chrome, Edge, Brave, ego-lite, cloakbrowser). Every other engine is **non-standard**: it speaks CDP, but HTTP-status reporting, accessibility tree, layout and tab coverage are **engine-specific** — never generalize one engine's limits or workarounds to another.

**Mandatory: before using a non-standard engine, read that engine's reference.**

| Engine | Read before use | Verification status |
|---|---|---|
| **lightpanda** | [browser-lightpanda.md](references/browser-lightpanda.md) | **E2E verified**: every page reports `200` (no `Network.*` events); no iframes, dialogs cannot be answered; `snapshot`/refs depend on the build (AX tree present on `1.1.0-nightly.13032`) → probe with `snapshot --stdout`, otherwise CSS selectors + content gates |
| **moli** | [browser-moli.md](references/browser-moli.md) | **Core E2E verified** (crawl/X-SQL/HTML snapshot/interaction, swarm, soak); HTTP status / ARIA refs / downloads probe-gated |
| **obscura** | [browser-obscura.md](references/browser-obscura.md) | **Resolver only, not E2E verified**: own stealth (no double injection); HTTP status / AX must be probed |
| **blood** | [browser-blood.md](references/browser-blood.md) | **Managed launch and WebSocket attach verified** on 0.1.14; HTTP port-only attach is not covered (attach over the WebSocket URL); other engine edges must be probed |

Selection is a **backend** decision (`browser.channel=<engine>`), a per-session `open --channel <engine>` (binary must be resolvable; otherwise attach), or `attach --cdp '<ws-url>' --cdp-format browser --create-tab`. Index and probe procedure: [non-standard-browsers.md](references/non-standard-browsers.md).

### Browser Source & Connection

**Walk the five rules in order — a later rule never overrides an earlier one, and resource cost never buys away authorization.**

| Source | Command | Disturbance (resource / authorization) | Position in the §1 order & use |
|---|---|---|---|
| **CDP attach (dedicated)** | `attach --cdp <port>` on a browser with its own `--user-data-dir` | 🟢 Zero new process / 🟢 `browser4-managed` or 🟡 `custom (not Browser4)` | 4th — reuse; direct CDP to a browser knowingly started for automation, no daily-Chrome logins |
| **Reusable Browser4 session** | `-s <name> goto <url>` | 🟡 reuses existing process / 🟢 Browser4-managed | 4th — reuse; cookies/profile already present, `goto` instead of `close` + `open` |
| **Backend launch headless** | `open --headless` | 🔴 new process / 🟢 automation profile | 5th — cost only, after auth fits; invisible to the user, isolated profile |
| **Extension attach** | `attach --extension [channel]` | 🟢 Zero new process / 🟡 `AUTH=🟡 risky` — the user's daily Chrome/Edge | 3rd — only when the login lives nowhere else; reuses the default profile, rule 2 forbids it otherwise |
| **Backend launch headed** | `open --headed` | 🔴 new process + visible window / 🟢 automation profile | 5th — cost, only with a reason (user asks or a human must act) |

> **Reading DISCOVER.** `PROFILE`: `browser4-managed` (Browser4 root, 🟢), `default profile` (daily browser, 🟡 risky), `custom (not Browser4)` (someone else's dir — dedicated but unknown owner, 🟡), `(unknown)` (no path reported — not proof a daily browser exists). `AUTH` repeats the risk tier; `SESSION` is the CLI session bound to that port — re-attach that name; `PAGES=ws` is Chrome's `chrome://inspect` debugging (attach by channel, e.g. `attach --cdp chrome`). Managed-sessions discovery is bounded to 3 s and never starts a backend. More: [discover.md](references/discover.md).

> **Login is a separate probe.** `AUTH` says who owns the browser, not whether a login exists. `auth check --url <task-url>` reports `verdict=verified|absent|unknown` without navigating or printing cookies (`unknown` is not "logged out"); agent runs run it after binding via `requireLogin=<url>` / `agent run --require-login <url>`, and `--strict-login` refuses unless verified. Details: [auth-check.md](references/auth-check.md).

Anti-detection → `open --channel ego-lite` or `open --channel cloakbrowser`; a one-shot clean profile → `open --profile-mode TEMPORARY`.

**Key rules (hard constraints):**
- **Managed launches:** `open` (Chrome) or `open --channel ego-lite|brave|cloakbrowser|blood`; any other channel (`msedge`, `chrome-canary`, Electron, cloud) is attach-only — `open` rejects it with a hint to `attach --cdp`. SWARM always launches its own browsers.
- **`attach` never launches a browser or opens a tab on its own.** A missing browser fails loudly; a page-less CDP endpoint fails with `ENDPOINT_NO_PAGE_TARGETS` — rerun the SAME attach with `--create-tab` (CDP only) for one blank tab; a browser with a page never gets another.
- **ego-lite and cloakbrowser own their anti-detection** — Browser4 never injects stealth.js, but human-like input still applies. ego-lite is CDP-only; cloakbrowser is a user-installed stealth Chromium (`~/.cloakbrowser/chromium-*` or `-Dcloakbrowser.path`).
- **`close` semantics differ:** `open` sessions terminate the browser process; attach sessions disconnect and close only the tab they drove. Mode is fixed at creation — `close` first to change it.
- **`attach --extension` is the only path to Chrome's default profile** — Chrome refuses debug ports there, so `attach --cdp` always uses an isolated profile with no shared logins.
- **`--cdp-format`** overrides `ws://` classification: `auto` (default) infers from the path (`/devtools/browser/<id>` is browser-level, anything else reduced to host:port for HTTP discovery); `browser` drives the socket verbatim with `Target.attachToTarget(flatten=true)` sessions for provider routes (e.g. `attach --cdp 'wss://provider/browser-run?token=…' --cdp-format browser`); `page` forces HTTP discovery. Root-path sockets are not taken over. Detail: [attach.md](references/attach.md).

See [browser-modes.md](references/browser-modes.md) for the full three-axis matrix; [attach.md](references/attach.md) for attach transport and close/disconnect semantics.

### Sessions

Named sessions (`-s <name>`) isolate browser state (cookies, localStorage, tabs) in a dedicated profile directory; reopening restores the same profile and `goto` auto-opens or reconnects.

> **Concurrent runs — always pass `-s <name>`:** the unnamed DEFAULT session is a singleton shared by every invocation that omits `-s` (last writer wins), so parallel agents navigate each other's pages. Give each run its own `-s job-42`.
>
> **`-s` is a GLOBAL flag — position matters.** Write it **before** the command: `browser4-cli -s job-42 goto <url>`; after the command it is rejected as an unexpected positional. `--session <name>` behaves identically. Other pinning ways: `BROWSER4_CLI_SESSION=job-42`, `browser4-cli config set session job-42`, `browser4-cli session default <name>` (promote an existing named session).

Check an existing HEALTHY session from `list` (`status` targets the unnamed session unless you pass `-s <name> status`):

```bash
browser4-cli -s my-session page info    # URL and title of its current tab
browser4-cli -s my-session tab list     # all tabs (GUIDs, URLs, titles)
browser4-cli -s my-session snapshot -v 0 --stdout
```

`stop` shuts the backend and marks every session record **stale** — records stay, cookies and profiles survive, and the next `open`/`goto` revives the same id. It is a deliberate teardown (workspace reset, plugin reload, wedged backend), **not routine cleanup** — leave the backend running between commands. `close` removes the record and mints a new session id next time — run `state save` / `state load` around it when browser state must survive.

### Tab Management

Tab commands (`tab list`, `tab new`, `tab select`, `tab close`, `window new`) scope to a session. **Re-snapshot after `tab select`.** `window new` is the legacy spelling of `tab new` — both create and auto-select an additional tab. Page-opened popups (`window.open`, `target="_blank"`) are not announced — run `tab list`, select with `tab select <index|guid>`, confirm with `page info`. Detail: [tab-management.md](references/tab-management.md), [tabs.md](references/tabs.md).

### Frame Switching (iframes)

Element commands resolve CSS selectors against the main document by default. For iframe content: `frames` lists the tree; `frame "<target>"` switches (ref, CSS selector, frame name/id, or URL fragment; nest by switching repeatedly); `frame main` returns. Scope resets on navigation. **Same-origin iframes fully supported; cross-origin fail with an actionable error.** `eval` always runs in the main document. Detail: [frames.md](references/frames.md).

## 3. Command Map

| Command | Purpose | Full reference |
|---|---|---|
| `goto`, `open`, `close`, `close all`, `reload` | Navigation & session management | [browser-modes.md](references/browser-modes.md) |
| `snapshot`, `snapshot grep` | Accessibility tree (AXTree) with refs; `--stdout` prints directly; `--auto-diff` diffs vs previous | [snapshot.md](references/snapshot.md) |
| `click`, `dblclick`, `drag`, `hover`, `mousemove`, `fill`, `type`, `press`, `select`, `check`, `generate locator` | Page interaction | [quick-patterns.md](references/quick-patterns.md) |
| `upload <ref> <file>` | Upload local files to `<input type="file">` | [upload.md](references/upload.md) |
| `focus`, `key`, `keyboard` | Explicit focus / keypresses | — |
| `is visible\|enabled\|checked <sel>` | Element-state assertion; exits 0 even when false unless `--fail-on-false` | [quickstart.md](references/quickstart.md) |
| `dialog accept\|dismiss`, `dialog status` | JS alert/confirm/prompt; the triggering click parks server-side, so run `dialog` in a **separate** invocation (or `click --auto-dismiss-dialogs`) | — |
| `htmlsnapshot`, `get`, `get all`, `get attr`, `htmlsnapshot query`, `summary`, `inspect`, `readability`, `algorithms` | **Every htmlsnapshot command captures the active page first.** `get`/`query` extract text/html/attr by CSS; `summary` gives compressed WPSI YAML; `--expires <dur>` serves a stored snapshot without touching the tab | [htmlsnapshot.md](references/htmlsnapshot.md), [htmlsnapshot-tools.md](references/htmlsnapshot-tools.md), [x-sql.md](references/x-sql.md) |
| `get <mode> <selector>` | **Live-DOM single-element read** (`text`, `html`, `box`, `styles`, `property`, `attr`) — no capture round-trip | — |
| `eval`, `eval --ref` | Execute JS. `--await` for Promises/fetch; `--wait-selector`; `--json`; `--ref` takes an **arrow function** (`element => element.textContent`) — bare `element.textContent` returns `null` | [eval.md](references/eval.md) |
| `scrollintoview`, `pushstate`, `highlight` | Element scroll / history / visual highlight (eval-based) | — |
| `vitals`, `web vitals` | Core Web Vitals (LCP, CLS, INP, FCP, TTFB) | — |
| `set geo\|offline\|headers\|media\|device` | CDP emulation until changed or cleared; new tabs start un-emulated | [emulation.md](references/emulation.md) |
| `errors` | Console errors only (alias of `console --min-level error`) | — |
| `extract`, `summarize`, `agent run` | AI extraction (needs LLM key; missing/rejected → [missing-key playbook](references/agent.md#missing-key--agent-playbook)). `extract` without `--schema` → `{title, content, links}`; `--schema` → named fields. `agent run` submits async → `agent status <id>` → `agent result <id>`; `--wait` / `--follow` / `-i` | [agent.md](references/agent.md), [agent-access.md](references/agent-access.md) |
| `crawl`, `swarm`, `loop` | Recursive crawling, parallel scraping, scheduled repeats | [crawl.md](references/crawl.md), [swarm.md](references/swarm.md), [loop.md](references/loop.md) |
| `webminer install\|all\|views` | Structure pages you already have (`webminer all --max-files 900` raises the default 40-file cap; §4) | [browser4-web-miner](../browser4-web-miner/SKILL.md) |
| `state save\|load`, `cookie-*`, `*-storage-*` | Browser storage management | [storage-state.md](references/storage-state.md) |
| `discover` | One-shot inventory: CDP browsers + family state + managed sessions + recommended channel; `--for-host <host>` prefers the instance with that host open, `--no-urls`, `--refresh` bypasses the 15s cache, `--json`. **Run before every browser task** (§0) | [discover.md](references/discover.md) |
| `attach`, `attach --list` | Connect to an existing browser via CDP or Extension; `attach --list` is the raw CDP scan behind `discover` | [attach.md](references/attach.md) |
| `webdb export\|normalize` | Export cached pages, normalize URLs | [webdb.md](references/webdb.md) |
| `screenshot`, `scroll`, `wait`, `resize` | Visual capture & viewport control | [snapshot.md](references/snapshot.md) |
| `download`, `wait --download` | Download management — `wait --download` counts files created/changed **after** the call starts | [snapshot.md](references/snapshot.md) |
| `network requests\|har start/stop\|route/routes/unroute` | Network inspection, HAR recording, request mocking/abort | [network.md](references/network.md) |
| `profiler start\|stop` | V8 CPU profiling via CDP | — |
| `scrape --formats <list>`, `scrape formats` | **One page capture → many outputs in one document**; quote comma lists | [scrape-formats.md](references/scrape-formats.md) |
| `tool call <mcp-name> [--json '{...}']` | Generic MCP passthrough for plugin tools (snake_case names); `--fail-on-error` exits non-zero on PERMISSION_DENIED | — |
| `config`, `status`, `doctor`, `doctor log\|metrics\|status` | Persistent CLI defaults + server health diagnostics | [config.md](references/config.md) |
| `skills`, `skill ...` | Bundled skill files + backend skill management | [skills.md](references/skills.md) |
| `plugin list\|info\|install\|remove`, `plugin <domain> <method>` | Plugin management & invocation | [plugins.md](references/plugins.md) |
| `experience save\|query\|list\|deep learn` | Progressive experience memory — sibling skill | [browser4-experience](../browser4-experience/SKILL.md) |
| `star` | Star the Browser4 repo; **only when the user asks explicitly** — never pass `--gh` on their behalf | — |
| Other | `console`, `cdp`, `pdf`, `page info`, `diff snapshot`, `snapshot clean`, `profiles list`, `profile-import`, `chat`, `kill all`, `stop`, `uninstall`, `delete data` — discover with `browser4-cli help <command>` / `--help category:<name>` | — |

### Refreshing This Skill

`skills get browser4-cli` prints this skill from the installed binary (`--full` for every reference). `skills path`, `skills unpack [dest]`, `install` / `upgrade` also sync the bundled skill into `~/.agents/skills`. Detail: [skills.md](references/skills.md).

## 4. Decision Trees

Pick the branch first — it names the command family; full trees live in [decision-trees.md](references/decision-trees.md).

```text
What do you need to do?
|- act on a page (click, fill, press, upload) ..... snapshot -> act on refs -> re-snapshot
|- snapshot metadata for the live page ........... htmlsnapshot (capture)
|- read content off the live page ................. htmlsnapshot get / get all / query
|- several outputs from one page at once ......... scrape --formats "markdown,links"
|- compute something in page JS ................... eval          (--ref takes an arrow function)
|- understand a page, or find selectors ........... htmlsnapshot inspect | summary
|- fetch many known or linked pages ............... crawl         (--seed-file, --depth N)
|- the same task across many URLs, in parallel .... swarm
|- repeat on a schedule ........................... loop
`- structure pages you already have ............... webminer all  (raise --max-files from 40)
```

- **Extraction method:** interact → `snapshot` + refs; content → `htmlsnapshot get`/`query`/`summary`/`inspect` (each captures the active tab first; `--expires <dur>` serves the stored snapshot); live DOM → `eval --json`; natural language → `extract`.
- **Bulk/scale:** list page → `query`; known URLs → `crawl --seed-file`; follow links → `crawl <url> --depth N`; overlap → `crawl --parallel 8`; parallel → `swarm`; scheduled → `loop`. Interrupted crawl keeps its id → `crawl list --status interrupted`, then `crawl resume <task-id>` (fetched URLs are not re-requested by default).
- **Query granularity:** `get` = first match; `get all` = all matches (unaligned arrays); `query` = correlated multi-field rows.
- **WebMiner:** `< 1,000 pages` → `webminer all` (free, local, zero tokens); `> 1,000 pages` → WebMiner Commercial (Spark). `webminer all` silently truncates at `--max-files 40` — raise it. The interactive HTML report goes under the **OS temp dir**, not `--output`.
- **X-SQL quickstart:** `SELECT DOM_FIRST_TEXT(DOM,'h2') AS title ... FROM DOM_LOAD_AND_SELECT(@url, '.product-card')` — single quotes for CSS, `@url` unquoted; run via `--sql @file.sql`. A JOIN of two `DOM_LOAD_AND_SELECT` sources executes (each reloads the page); CTEs and FROM-clause subqueries are not supported. Numeric-returning functions serialize as JSON strings unless you `CAST(... AS DOUBLE)`.

## 5. Critical Warnings

A trap index — broad warnings that apply across the whole skill; file-local warnings live with their commands.

| Trap | What happens | Do this |
|---|---|---|
| **🔴 Top trap: launching when something already exists** | Sessions or a dedicated CDP browser already run, yet you `open` again — disturbance, login wall (isolated profile = no cookies), wasted resources. `close` + `open` on a reusable session is the same mistake more slowly: cookies, localStorage, tab history gone | Run §0 DISCOVER (`attach --list`, `list`, `status`) **before** every new browser task, then walk §1 from the top; `goto` on the healthy session, never `close` + `open` |
| **🔴 Hijacking the user's daily browser when logins are not needed** | `attach --extension` opens a relay tab in the user's daily Chrome/Edge (`AUTH=🟡 risky`), so rule 2 forbids it for a task that does not need that profile's logins. `attach --cdp` cannot substitute: Chrome refuses debug ports on its default profile, so it lands on an isolated profile = login wall | Use `attach --extension` only when the task **explicitly needs** the user's logged-in default profile; for public pages prefer `open --headless` (new process, no user-state footprint). A bound `SESSION` is evidence of use, not proof of login |
| **Non-standard engine treated like Chrome** | lightpanda (verified) has no `Network.*` events (`200` for 404s) and its AX tree only exists on builds that expose one (refs unavailable otherwise); moli's status/AX support is probe-gated; obscura is not E2E verified; blood answers only after its WebSocket/CDP bridge is applied (HTTP port-only attach is not covered) | Read the engine's reference before use ([lightpanda](references/browser-lightpanda.md), [moli](references/browser-moli.md), [obscura](references/browser-obscura.md), [blood](references/browser-blood.md)); probe status/AX instead of assuming |
| **Brittle CSS selectors** | A selector tied to today's markup breaks when the site changes | Discover with `htmlsnapshot inspect` / `summary`; scenario docs are patterns, not recipes |
| **`wait` semantics** | `wait <sel>` / `--text` / `--url` / `--fn` exit non-zero on timeout, but `wait --load networkidle` only proves the network went quiet — a JS-rendered result page can still be empty | Poll the element carrying the result (`wait "<result-selector>"`); treat `--load networkidle` as a network check, not a ready-page check |
| **Page still empty right after `goto`** | The post-navigation wait only covers the DOM going quiet, capped by `browser.navigation.settle.ms` (default `1000`, env `BROWSER4_NAVIGATION_SETTLE_MS`, `0` disables) — a lazy-loading SPA can render after it | Follow with `wait "<css>"` / `eval --wait-selector` for the result element |
| **Screenshot missing images right after `goto`** | Navigation returns once the document is at least parsed (`readyState` `interactive`) and the DOM is quiet — slow images/fonts/stylesheet may still be loading | Wait for them first: `wait --fn "Array.from(document.images).every(i => i.complete)"`, then `screenshot` |
| **Shell quoting and paths** | Quoted JS/SQL breaks on PowerShell/bash; on Git Bash/MSYS an argument starting with `/` is rewritten into a Windows path | Pass `--file`, `@file`, `--stdin` or `--base64`; in PowerShell quote `"@query.sql"` (`@` splats); on Git Bash prefix `MSYS2_ARG_CONV_EXCL='*'` or use a slash-free spelling ([shell-quoting.md](references/shell-quoting.md)) |
| **Concurrent runs without `-s`** | Parallel agents share the DEFAULT session (last writer wins) and navigate each other's pages | Give each run its own `-s job-42` |
| **Pagination floods** | `snapshot --stdout` / `snapshot get html` / `snapshot grep` can dump 63KB+ trees and 256KB+ files | Bound the capture (`-v 0`, `--depth`, `--selector`) or use `snapshot grep` |
| **Sandboxed host with unwritable log dir** | `open` / `goto` hang until startup timeout with `Access denied` | Point `BROWSER4_RUNTIME_DIR`, `BROWSER4_SERVER_LOG_DIR`, `BROWSER4_CLI_STATE_DIR` at writable directories; `doctor log` reads startup logs |

## 6. Quick Patterns

Proven copy-paste recipes — top 3 paths; full walkthroughs in [quick-patterns.md](references/quick-patterns.md) and [quickstart.md](references/quickstart.md).

1. **Interactive Form Fill** — open → snapshot → fill refs → submit → `wait --load networkidle` → poll the result element → `snapshot -v 0 --auto-diff --stdout` to verify.
2. **Find Elements by Text** — `snapshot grep [-i] [-A 3 -B 1] "pattern"`; a `-i` search for `"language|currency|English"` finds localization controls.
3. **Bulk Extraction with X-SQL** — `htmlsnapshot query --sql @query.sql` with `SELECT DOM_FIRST_TEXT(DOM,'h2') AS title, DOM_FIRST_FLOAT(DOM,'.price') AS price FROM DOM_LOAD_AND_SELECT(@url, '.product-card')`; across pages with `crawl --sql @query.sql --parallel 8`.

**Resilient selectors:** `div:expr(width > 400 && height > 400)` filters by computed geometry instead of class names — usable in any CSS selector and in `htmlsnapshot get` / X-SQL selectors. Detail: [power-dom.md](references/power-dom.md); [css-selector-bridge.md](references/css-selector-bridge.md) bridges refs → selectors.

## 7. Reference Map

Organized by task — follow the link that matches what you're trying to do.

**Core / distilled quick reference:** [quickstart.md](references/quickstart.md) — compressed resident version embedded in the CLI engine prompt (full detail stays in SKILL.md).

**Interact with pages (accessibility tree & refs):** [snapshot.md](references/snapshot.md) — `snapshot`, `grep`, `-v`, `--auto-diff`, `-i` interactive-only mode; [tabs.md](references/tabs.md) — tab GUID forms, `--json` envelope, last-tab rule; [upload.md](references/upload.md) — file uploads; [frames.md](references/frames.md) — iframe switching, scope resets; [non-standard-browsers.md](references/non-standard-browsers.md) — non-Chromium index and probe procedure, with [lightpanda](references/browser-lightpanda.md), [moli](references/browser-moli.md), [obscura](references/browser-obscura.md), [blood](references/browser-blood.md).

**Extract data from pages:** [htmlsnapshot.md](references/htmlsnapshot.md) — `get`, `get all`, `query`, `--expires`; [htmlsnapshot-tools.md](references/htmlsnapshot-tools.md) — `summary`, `export`, `grep`, `inspect`, `readability`, `algorithms`; [eval.md](references/eval.md) — `eval`, `--ref`, input options, `--await`; [x-sql.md](references/x-sql.md) — X-SQL reference (catalogs: [array](references/x-sql-array-functions.md), [dom](references/x-sql-dom-functions.md), [dom-load-select](references/x-sql-dom-load-select.md), [dom-select](references/x-sql-dom-select-functions.md), [string](references/x-sql-string-functions.md)); [decision-trees.md](references/decision-trees.md) — extraction, bulk/scale, WebMiner, X-SQL; [scrape-formats.md](references/scrape-formats.md) — one capture → many formats; [quick-patterns.md](references/quick-patterns.md) — interact/verify/extract recipes; scenarios: [htmlsnapshot-scenarios.md](references/htmlsnapshot-scenarios.md) ([advanced](references/htmlsnapshot-scenarios-advanced.md), [amazon](references/htmlsnapshot-scenarios-amazon.md), [audit](references/htmlsnapshot-scenarios-audit.md), [extraction](references/htmlsnapshot-scenarios-extraction.md)).

**Run at scale:** [bulk-collection.md](references/bulk-collection.md) — collecting N items without losing data; [crawl.md](references/crawl.md) — recursive crawl, seed-file fetch, X-SQL, resume; [crawl-tasks.md](references/crawl-tasks.md) — background crawl tasks, status/result/cancel/list, checkpoints; [swarm.md](references/swarm.md) — parallel scraping across contexts; [loop.md](references/loop.md) — scheduled repeats with persistence/resume.

**Manage browser state:** [storage-state.md](references/storage-state.md) — cookies, localStorage, state save/load; [browser-state-import.md](references/browser-state-import.md) — copy system browser state into managed sessions; [webdb.md](references/webdb.md) — export cached pages, normalize URLs; [attach.md](references/attach.md) — CDP/Extension transport, endpoint resolution, close vs disconnect; [attach-errors.md](references/attach-errors.md) — attach failure symptom → recovery; [tab-management.md](references/tab-management.md) — multi-tab workflows, GUID targeting, recovery.

**Choose how the browser runs:** [browser-modes.md](references/browser-modes.md) — session × display × source matrix, escalation, profile mode, ego-lite, Chrome ≥143; [discover.md](references/discover.md) — discovery, profile/auth fields, `--for-host`; [external-agent-browser-selection.md](references/external-agent-browser-selection.md) — external MCP agent: `session.open` vs attach; [emulation.md](references/emulation.md) — `set geo|offline|headers|media|device`; [auth-check.md](references/auth-check.md) — login-state probe; [load-options-decision.md](references/load-options-decision.md) — choosing LoadOptions; [load-options-guide.md](references/load-options-guide.md) — cache control, quality, portal crawling.

**Manage skills & configuration:** [skills.md](references/skills.md) — bundled skill files, backend skill management, sync to `~/.agents/skills`; [config.md](references/config.md) — CLI defaults and server overrides; [plugins.md](references/plugins.md) — plugin JAR install (the one case needing a backend restart), policy refusal.

**AI-powered extraction:** [agent.md](references/agent.md) — `extract`, `summarize`, `agent run|status|result`, lifecycle; [agent-progress.md](references/agent-progress.md) — `--follow`, `--ndjson`, result rendering, completion line; [agent-interactive.md](references/agent-interactive.md) — `agent run -i`, steering, slash commands, `/goal`; [agent-access.md](references/agent-access.md) — access presets (`full`/`write`/`read-build`/`read`), `PERMISSION_DENIED` codes, unattended default; [agent-workspace.md](references/agent-workspace.md) — per-task workspace, path boundaries, deliverable formats.

**Resilient selectors:** [power-dom.md](references/power-dom.md) — PowerCSS `:expr()` selectors; [css-selector-bridge.md](references/css-selector-bridge.md) — refs → CSS selectors.

**Troubleshoot:** [shell-quoting.md](references/shell-quoting.md) — JS/X-SQL quoting on Windows / Git Bash.

## 8. Installation

```bash
npm install -g browser4-cli && browser4-cli install          # Node.js available
irm https://browser4.oss-cn-beijing.aliyuncs.com/scripts/install-browser4-cli.ps1 | iex   # Windows
curl -fsSL https://browser4.oss-cn-beijing.aliyuncs.com/scripts/install-browser4-cli.sh | bash  # Linux/macOS
```

Run `browser4-cli open` and Web UI will be available on http://localhost:18182/ for human.
