---
title: "Agent Interactive Sessions (`agent run -i`)"
description: "Use when driving the interactive agent session (agent run -i): session context, steering, slash commands, /stats, /goal, prompt-line editing, --continue, and backend requirements."
tier: catalog
---

# Agent Interactive Sessions (`agent run -i`)

## Overview

`agent run -i` opens a session that runs tasks one after another, forwards typed lines as steering,
and exposes slash commands for status, results, cost and the task goal. It submits the same async
task as the one-shot modes; the step stream and result rendering are shared and documented in
[agent-progress.md](agent-progress.md). Read this for the session itself — its context, commands,
editor keys, `/stats`, `/goal` and `--continue`.

## Quick Index

| Question | Read |
|---|---|
| How do I start a session, and what do the prompts show? | [`agent run -i`: the interactive session](#agent-run--i-the-interactive-session) |
| How does the next task inherit earlier tasks? | [Session context](#session-context-the-next-task-inherits-the-whole-conversation) |
| Which slash commands exist? | [Session commands](#session-commands) |
| What did the run cost (tokens, cache, tools)? | [`/stats`: what the run cost](#stats-what-the-run-cost) |
| What was this run asked to do, and what does it still owe? | [`/goal`: what the run is for](#the-goal-and-the-plan-goal) |
| How do I edit the prompt line / come back later? | [Editing the prompt line](#editing-the-prompt-line), [Coming back](#coming-back-after-closing-the-terminal) |
| Which backend endpoints does the live view need? | [agent-progress.md](agent-progress.md#backend-requirements-and-compatibility) |

## Reference

### `agent run -i`: the interactive session

```bash
browser4-cli agent run -i
```

```
agent> Summarize the pricing page
[00:02] #1 b4.run(args="goto https://example.com/pricing")
...
✔ Agent completed in 18.4s · 5b0c… · 3 round(s) · 39 tool(s) · 54.4k tokens

Summary
  The pricing page lists four plans; enterprise pricing is quote-only.

Key findings (2)
  • Starter is $19/mo, billed yearly
  • Team is $49/mo per seat, 10-seat minimum

Files written (1) · workspace: ~/.browser4/agent/workspace.5b0c…
  pricing.csv

agent> now compare it with the enterprise page
```

The payload is rendered as sections (see [Result rendering](agent-progress.md#result-rendering)), and `/result` re-prints it at any time without re-running the task: `--json` prints the `command_result` envelope as pretty-printed JSON (still valid JSON for a script), `--full` keeps the section layout but lifts the fold and the per-section caps.

#### Session context: the next task inherits the whole conversation

Every task of a session is a new agent run, so the backend appends a `## Session context` block to the next instruction — but it is not a summary: it is the **actual conversation of the earlier tasks**, with what the user asked, the model's own messages, every tool call and its result, and the steering lines typed into them, each task closed with its outcome, files and the workspace they live in. The next run therefore continues the session instead of being told about it. `/new` starts a new session (and a new context); two `agent run -i` invocations against the same session share one. Backing up is cheaper than starting over: `-i`'s `/rewind <task-id>` (one-shot: `agent run --rewind <task-id> "<task>"`) continues the session's conversation from the point where that task **began**, and the backend summarizes the branch being abandoned first — what it tried, what it learned, what not to repeat — so going back to re-plan does not lose the knowledge. A rewind applies to exactly one task; `/rewind off` cancels it. The rewind point is part of the persisted session log, so it still works after a backend restart (a checkpoint the model's compaction folded away is reported as unknown instead of silently rewinding to an empty conversation); it cannot be combined with `--resume`, which starts a new run from another task's workspace instead.

The transcript is compacted **by the model** when it grows: once it crosses `browser4.agent.session.contextTokens` (default 24000 tokens, estimated at 4 characters per token) the backend sends it with a dedicated **compression instruction** that asks for a **factual record** — the instructions as they were worded, decisions, paths, URLs, selectors, ids, formats, error strings, numbers, and how each task ended — and for no goals, priorities, recommendations or conclusions the transcript does not contain. The block and the compression instruction state facts only: they do not tell the model which instruction is the current goal, which was abandoned, or how to treat the history. The result (about `browser4.agent.session.memoryTokens`, default 2000) replaces the folded turns and is carried into every later compression, so nothing is lost across folds; the newest task's turns are never folded. If the compression call fails the transcript is sent uncompressed and the failure is logged. `browser4.agent.session.contextEnabled=false` (or `contextTokens=0`) turns the block off; a one-shot `agent run` is unaffected either way (a session's first task has nothing to remember). To add your own framing or guidance, set `browser4.agent.systemPrompt.file` / `.extra` (appended last) or `.overrideFile` / `.override` (replaces the role preamble; the tool/permission/completion contract stays).

While the backend process lives this is not a rendering at all: the next task continues the session's **real message list** (the earlier assistant messages and their tool calls *with the results*), so the model never has to re-run a tool whose output it already has; the tool loop's own compressor keeps that list bounded under the same window-aware pressure as a single task. The session log persists those messages, so a backend restart still continues the real conversation; only a file written by an older build, or a session past its TTL, falls back to the compacted transcript described above.

Three details matter in practice:

- **The context survives a backend restart.** The conversation is persisted per session (`agent-session-context.jsonl`, 12 h TTL by default — `browser4.agent.session.contextTtlMinutes`), so a backend that restarts between two tasks of your `-i` does not silently reset the session's memory. The anonymous `DEFAULT` session is never persisted: an `-i` started without `-s` uses its own `interactive-<hash>` id (visible in the banner, reusable as `-s`), so two interactive sessions never inherit each other's context or queue behind each other.
- **The files of an earlier task carry their directory** (`workspace: …` in that task's closing line). Each task runs in its own workspace, so a bare relative name would point at an empty directory; a workspace that no longer exists (a merged coding worktree) is not advertised.
- **A line that arrives too late is not lost silently.** If the task ends between your steering message and the next model round, the live view prints `⚠ steering not delivered — the task ended first: …`, and the line is appended to the transcript as an undelivered user instruction for the next task instead of dying with the run.
What the session's own chrome says:

- **The banner lists only what you changed.** `Browser4 agent · session=abc` plus `· coding=on`, `· access=read-build`, `· budget=5.00M`, `· quiet` when they apply — then `  type a task · /help for commands · Ctrl+C cancels the running task`. A default session prints no knob at all, so the line that does appear is the one that matters. There is no `engine=` field: the CLI tool loop is the only engine.
- **The banner also names this session's web console** — `  web console: http://127.0.0.1:18182/agent.html?session=abc  ·  same session`. That single static page is served by the backend and drives the same REST endpoints: submit a task, watch the steps live (SSE, with cursor polling as the fallback), steer, stop, and read the result. It is deliberately narrower than the terminal — `/goal`, `/approve`, `/rewind`, `--resume` and permission approvals stay in `agent run -i`.
- **The console's sidebar lists every session this backend remembers, grouped by workspace** (`GET api/agent/sessions`). A session belongs to the directory its newest `agent run --workspace` task named; sessions whose tasks never named one are grouped under **临时工作区** (each task wrote into its own throw-away directory). The whole panel and each workspace fold independently (remembered in the browser), and clicking a session switches the page to it — URL, stored session and composer follow — and restores its context (`GET api/agent/sessions/{id}/context`): the conversation turns the next task would inherit plus the tasks it ran, with a button to follow the newest one while it is still running. Switching is refused while a task runs, because a run belongs to the session that started it. The page is a left-right shell: the session list is a fixed left column; the right column opens with the composer **centered** under a short headline and **docks it to the bottom** as soon as a task runs (or a session is opened), so the steps get the space.
- **The console's composer can pick the workspace** for its next tasks: the dropdown beside the input lists the workspaces the session index knows and is remembered in the browser; choosing one submits `POST /api/commands/plain?…&workspace=<dir>`, which the backend validates before the task starts (a missing/invalid directory is a `400`, not a task that fails later). Opening a session adopts that session's workspace, so "continue this conversation" also means "write where it wrote".
- **The composer has one button and two ways to submit.** The button is an up arrow (`↑`): it starts the task, or sends the typed line as a steering message while one runs. A bare `Enter` is only a newline — `Ctrl+Enter` (`⌘+Enter` on macOS) or `Shift+Enter` submits — so a multi-line task can be written without sending it half-way. While a task runs with an empty box the same button becomes `■` and stops it (same confirmation as 停止任务); type something and it returns to `↑` so the stop click cannot be mistaken for a send.
- **The console's run view leads with intent and names the task.** The panel heading is a short title the model writes shortly after the task starts (a `task.titled` step; the instruction stands in until it arrives, and the session list names the task the same way). While the task runs, the log shows one card per stated intent (`model.intent`) with the tool calls behind it folded under that card's "▸ N 次工具调用" toggle; the `工具调用` switch (off by default) unfolds every group at once — the four view switches (下一步意图 / 工具调用 / 技术细节 / 自动滚动) live in `⚙ 设置`, so the run panel stays a read-only view of the run. The result card opens with the outcome — status badge, the title, the task's own text, then the model's conclusion stated once — followed by the evidence sections (key findings, fields, files written, links, …) in a two-column grid. `browser4.agent.title.enabled=false` keeps the instruction as the heading.
- **The console follows the system's light/dark preference, and can be pinned.** Appearance lives in the settings dialog (`⚙ 设置`) as **跟随系统 / 浅色 / 深色**, remembered in the browser; the first paint already uses the resolved palette, so a light page never flashes dark. A pinned choice wins over the OS, and while it is 跟随系统 a system switch is picked up without a reload.
- **执行过程默认折叠成一条标题栏**,让结果独占主阅读区。要看每一步,点执行过程面板的标题栏,或者在结果卡片右上角的 `▾ 执行过程` 按钮(状态翻转按钮)。折叠偏好跨任务保留,只要不手动打开,每次新任务都会自动回到极简模式。
- **侧边栏默认折叠**,首次打开只显示顶栏的 `☰ 会话` 按钮,留出整屏给结果。展开一次后会记住偏好,下次自动恢复。
- **composer 悬浮在右下角**,不再占满底部一整条。宽度 500px,距离边距 24px,可以最小化成一条短栏(只留提交/最小化/工作区三个按钮)。空闲态仍是居中 hero + composer 的布局。
- **结果面板是纯净容器**,不再有外层卡片/渐变背景。每个证据分区(发现/字段/文件/…)之间只留 1px 分隔线,结论区用 2px 绿色顶边强调。任务运行中顶栏会瘦成一条紧凑条(h1 标题隐藏、logo 缩小、链接收起),把呼吸空间让给结果。
- **Each task starts on a blank line**, headed `▶ task 5b0c3f2a — Summarize the pricing page` (the task text is collapsed to one line and capped at 60 characters).
- **The prompt says what the next line will do.** `agent> ` — a new task; `steer> ` — the line steers the running one; `steer[2]> ` — two steering lines are accepted but the agent has not seen them yet; `steer!> ` — an access request is waiting for you (`/approve`). The prompt used to be a fixed `agent> `: whether typing interrupted the run was something you had to remember.
- **An access request is announced, not hidden.** While a coding task runs the session polls `GET /api/agent/<task>/access` (throttled, 1.5 s budget, only for tasks that can request) and prints `⚠ access request req-7 · fs.write src/generated — /approve req-7 · /deny req-7` once per request. A task that ends with requests still pending repeats the list with the same hint, and a session that is leaving names the REST call instead — before this only `/access` said anything, and the closing summary was printed for non-TTY sessions only, i.e. never for the person who could approve.
- **`/status` names the work**: `task 5b0c3f2a · running · 12 step(s) · 1m23s — #7 b4.run(args="goto …") (12s ago)`. The step in flight beats the backend's generic message ("Agent is working"), because that is what "is it moving?" actually needs.
- **`/tasks` lists the session**: `tasks (3, newest first):` with `agent-task-1  running  18.4s  collect the top 5 products` per row — the ids `/result`, `/resume` and `/rewind` take. `/result <task-id>` reads a named task instead of only the last one.
- **A mistyped command names the nearest one**: `/stat` answers `unknown command /stat — did you mean /stats?`, and `/help <command>` describes one command instead of the whole list.
- **A failure names its cause and the way out**: `✖ failed · 5b0c3f2a · 3.2s — page_blocked: the page was blocked` followed, when the backend says the run can continue, by `    resume: agent run --resume 5b0c3f2a · /status for the envelope`.
- **Quitting does not silently orphan a run.** `/quit` (or stdin EOF) while a task is still running prints `⚠ task 5b0c3f2a keeps running — agent status 5b0c3f2a · agent cancel 5b0c3f2a`.
- **The prompt line belongs to the CLI.** A step line printed while you are typing clears the prompt row first and draws the prompt and your half-typed text again below it, so a streamed step never lands on top of your input. The terminal is also handed back on the way out: `/quit`, Ctrl+D and SIGTERM restore the previous settings (before this, a Linux session could end in cbreak mode with the shell no longer echoing what you typed).
- **A piped stdout is never touched.** `agent run -i | tee log` (or any redirected stdout) gets plain lines only — no prompt, no erase/redraw escape codes — because the session draws its prompt only when stdin *and* stdout are terminals. `--quiet` and `--json` behave the same way.
- **ANSI follows `NO_COLOR`**: any non-empty value disables colour even on a terminal (`--quiet` and `--json` already do).

#### Editing the prompt line

The prompt is a real line editor (cbreak mode, keys decoded as they arrive), not a cooked-mode read:

| Key | Effect |
|---|---|
| `←` / `→`, `Home` / `End`, `Ctrl+B` / `Ctrl+F`, `Ctrl+A` / `Ctrl+E` | move the caret |
| `Alt+←` / `Alt+→` (`Ctrl+←/→` on terminals that send `ESC[1;3D/C`) | move by word |
| `Ctrl+W`, `Ctrl+U`, `Ctrl+K` | delete the word before the caret / to the line start / to the line end |
| `Backspace`, `Delete` | delete one character |
| `↑` / `↓` (`Ctrl+P` / `Ctrl+N`) | walk the history — it is **persisted across sessions** |
| `Tab` | complete a `/command`, an `on`/`off` value, a task id of this session, or a folder for `/add-dir`; several candidates extend to their common prefix, then list |
| `Ctrl+L` | clear the screen and redraw the prompt with the draft |
| `Enter` | submit the line (`Enter` inside a paste or after a trailing `\` continues it instead) |
| `Ctrl+C` | cancel the running task; with nothing running, clear the typed line; on an empty line, warn once and leave on the second press |
| `Ctrl+D` | leave (the shell's end-of-input) |

History lives in `<state dir>/agent-repl-history` (mode `0600` on Unix, newest 200 lines, compacted on load). `BROWSER4_CLI_NO_HISTORY=1` turns it off — the file is then neither read nor written — and `/history [n]` shows what is remembered while `/history clear` forgets it. Tasks are what a person asked for, so the history is per user, not per session.

#### Coming back after closing the terminal

Every `-i` process uses its own session id (`interactive-<hash>`, printed in the banner) and records it in `<state dir>/agent-interactive-session.json`. `agent run -i --continue` reuses that id, so a later process continues the same conversation while the backend still holds it — `browser4.agent.session.contextTtlMinutes`, 12 h by default. The banner says `· resumed`; when the record is older than that window the session warns that the context may already be gone instead of pretending it was restored. On the way out it prints both ways back:

```
↻ resume this session: agent run -i --continue (or -s interactive-ab12cd)
```

`--continue` cannot be combined with `-s` (they name different sessions) and needs `-i` — `agent run --continue "task"` fails with `add -i`. With nothing recorded yet it says so and starts a fresh session that the next `/quit` records, and `/new` records its new generation, so `--continue` always resumes the newest one.

A **pasted multi-line task is one task**: the terminal brackets a paste (`ESC[200~` … `ESC[201~`), the line breaks inside it become spaces, and the whole thing is submitted once. Before this, pasting three lines submitted the first as a task and steered the running one with the other two. The same applies to a typed instruction that ends in `\`: the backslash is consumed and the continuation joins with a space, so the instruction stays on one logical line.

**Windows console**: there is no `stty` there, so the session keeps the console's own line editing — the terminal echoes and edits the line as you type, and `←`/`→`, `Home`/`End` and the console's current-line history work as usual. What it cannot do is the table above: no persisted `↑`/`↓` history, no `Tab` completion, no bracketed paste (a pasted multi-line task submits line by line), no `Ctrl+L`. Everything else is the same — steering, `/` commands, the prompt saying what the next line does, `Ctrl+C` cancelling the running task and a second press on an empty prompt leaving. A true raw-mode implementation on the Windows console is a known follow-up, not a behaviour regression: before this work the console was the only implementation there was.

`-i --json` keeps the scalars `task_id` / `raw` / `stats` describing the **last** task (unchanged, so existing readers keep working) and adds `tasks[]`, one entry per task of the session in order (with the capped `task` text `/tasks` shows):

```json
{"task_id":"…","raw":{…},"stats":{…},"tasks":[{"taskId":"5b0c3f2a","status":"done","isDone":true,"elapsedMs":18400,"steps":39,"task":"collect the top 5 products"},{"taskId":"7f21ab9c","status":"cancelled","isDone":true,"elapsedMs":2100,"steps":4,"task":"compare the plans"}]}
```

A line typed while a task is running is **steering**, not a new task: it is sent to the running task and injected into the agent as a user message at its next model round-trip. `/followup <text>` is the other delivery point: it is queued and delivered when the agent would otherwise stop, as a real user message in the SAME conversation — the task keeps running with it (same task id, same workspace), so it is the right way to add "one more thing" without interrupting the step in flight. The live view labels it `↪ follow-up delivered`; a follow-up that arrives after the task really ended is reported (`⚠ follow-up not delivered`) and kept for the next task. A backend hiccup does not end the session either — the live view keeps following a task that is still running (see [When the step stream fails](agent-progress.md#when-the-step-stream-fails)).

> **"Queued" is verifiable.** The REST/MCP answer to an input carries `inputId`, and the delivered `steer` / `follow_up` step repeats it in `detail.inputIds` (`--ndjson` forwards it). So a script that submits steering can prove the step it observes is its own message, instead of inferring it from the text — and an `inputId` that never shows up in a delivered step means the line arrived after the last model round (it is then reported as `steering.undelivered`).

Steering is chosen whenever this session's task is still running — the CLI asks the backend rather than trusting its own bookkeeping, so a line can never be queued as a second task behind a live one (`↪ steering queued` confirms it). If the session had stopped following the task, accepting the line re-attaches the live view (`… following task <id> again`). To start a *different* task, `/cancel` the running one first; after `/new` the previous task belongs to the old agent context, so a later line is a new task. Steering is best-effort by design: it lands at the next model round (immediately for browser tasks that call a tool per round; possibly after a long tool round for coding tasks). If the task finished while you were typing, the CLI says so and keeps the session open.

#### Session commands

| Command | Effect |
|---|---|
| `/help [command]` | List the commands, grouped (observe / task control / session), or one command's description |
| `/status` | Status of the running (or last) task: step count, elapsed time, the step in flight |
| `/tasks [n]` | The tasks this session ran, newest first — the ids `/result`, `/resume` and `/rewind` take |
| `/stats [task-id]` | Run statistics: LLM rounds and requests, token usage (prompt-cache reads/writes and hit ratio included when the provider reports them), tool calls, and — for a coding task — `files  N changed` next to the tool count (`⚠ … not converging` when tools ran without a single file change) |
| `/goal [--json] [--task <id>]` | The task's goal — the instruction the engine pins into every model request — with the plan the run committed to and the steps it still owes (`--json`: the same facts as one object) |
| `/goal <text>` | Replace the running task's goal (the operator's only channel; the model cannot reach it) |
| `/result [<task-id>] [--json] [--full]` | Print a finished task's result as sections (`--json`: the envelope as pretty JSON; `--full`: no fold, no per-section caps) |
| `/resume [--budget <n>] [task-id]` | Continue an interrupted/stalled task with its workspace and files. After a budget abort pass a larger `--budget` (the numbered continue choice does this with a doubled cap) |
| `/cancel` | Cancel the running task (same as Ctrl+C) |
| `/new` | Start a new session — the next task gets a fresh agent context |
| `1` / `2` / `3` | Run one of the predicted next steps while the numbered block is on screen (any other input, a task or a `/command`, supersedes it) |
| `/session` | Print the current session id |
| `/coding [on\|off]` | Treat following tasks as coding tasks |
| `/quiet [on\|off]` | Silence the session's human lines — the same effect as the global `-q`, for the rest of this session (bare `/quiet` flips it) |
| `/verbose [on\|off]` | Also print round markers (`· round 2`) and fast successful tools (`↳ #1 b4.run ok in 40ms`) — the troubleshooting view, off by default |
| `/intent [on\|off]` | Show the purpose the model states for each next step (`» Intent: open the product page — to read its price`). Off also stops the backend asking for it, so the line costs no tokens |
| `/tools [on\|off]` | Show the tool call/result lines (`#1 b4.run`, `↳ #1 b4.run ok in 40ms`); the steps stay recorded, so turning it back on shows the next ones |
| `/noop-limit <n>` | Consecutive no-op abort threshold (blank resets) |
| `/events [n]` | Raw JSON of the last n steps (default 20) |
| `/history [n]` | Tasks typed in earlier sessions (default 20 entries); `/history clear` forgets them |
| `/quit` | Leave the session |

#### `/stats`: what the run cost

```
agent> /stats
5b0c3f2a · running · 3m12s
  llm     3 round(s) · 11 request(s)
  tokens  in 48,231 · out 6,120 · total 54,351
  cache   38,585 read · 120 written (80.0% hit)
  tools   39 call(s) · 2 failed (b4.run 12, browser_snapshot 8)
  steps   132 · 1 steering message(s)
```

- **llm**: outer agent `round`s (each may issue several model requests) and the model `request`s — the honest "how many LLM calls" count.
- **tokens**: what the provider reported, summed per request. `not reported by the provider` means the calls happened but no usage block arrived (a local model, a gateway that drops it) — it is not a measured zero. `in` counts the whole prompt the model processed, prompt-cache reads included (see **cache** below), so it stays comparable across providers.
- **cache**: prompt tokens the provider served from its prompt cache (`read`), how many the run wrote into that cache (`written`, Anthropic-style APIs), and the hit ratio (`read ÷ in`). The line appears **only** when at least one request reported cache details — an unreported cache is unknown, not `0%`. Reads bill at roughly a tenth of the base input price and writes above it, so a high hit rate is the cheapest way to run a long loop.
- **tools**: tool calls, how many failed, and the most-called tools.
- **steps**: every step the run emitted; `dropped from the buffer` means the bounded step log evicted older steps (the counters still include them).

The numbers come from `GET /api/commands/{id}/stats`, which counts every step as it is appended — exact even for steps the step log no longer retains. `/stats <task-id>` reports another task of this session; against a backend without that endpoint the report is labelled `counted by this session` and can only undercount. A backend that predates the prompt-cache counters simply omits the **cache** line (its `cachedInputTokens` / `cacheWriteInputTokens` / `cacheReported` fields are missing).

The completion line already carries a compact version of these numbers (`· 3 round(s) · 39 tool(s) · 54.4k tokens · cache 80%`), so `/stats` is for the breakdown — rounds vs individual requests, input/output tokens, cache reads/writes, failures and the per-tool counts.

An optional task runs immediately: `agent run -i "Summarize this page"`. With piped stdin the banner and prompt are omitted, so a harness can drive the session: `printf 'task one\n/quit\n' | browser4-cli agent run -i`.

## The goal and the plan (`/goal`)

Every agent task runs under a **goal**: the instruction it was submitted with. The goal is
engine state, not part of the message history, so it is re-rendered into **every** model
request — compaction, repair rounds and hours of elapsed time cannot make the run forget
what it was asked to do. A task may also record what it intends to do with the `goal.plan`
tool (a short plan of steps with `done`/`dropped` status), and a completion report that
leaves a declared step open is rejected instead of accepted as "done".

```
agent> /goal
task 5b0c3f2a · goal r2 · replaced by the operator · round 7
  only the three cheapest offers
  reason: operator: /goal
  plan 2/4 done, 1 dropped, 1 pending
    ✔ 1. open the offers page
    ✔ 2. read the prices
    ✖ 3. export csv — no csv writer
    ▢ 4. answer with the list
  done when:
    - the three prices are in the answer
  ⚠ 1 step(s) pending — the engine rejects a completion that leaves them open
  /goal <text> replaces it (the only way to move a running task's goal)
```

The plan is what the run itself recorded with `goal.plan`; a `✖` step counts as closed only when it
carries the reason it was dropped. The supervision panel carries the same fact as one line
(`goal  <text> · plan 2/5`).

Replacing the goal is the **operator's channel only**: no tool and no prompt lets the model
reach it, which is what makes "the run does not drift" a property of the engine rather than
a hope about the model. `/goal <text>` posts to `POST /api/commands/{id}/goal` and is applied at
the next round boundary — the change is announced to the model as a user turn and recorded as a
`goal.changed` step, while the plan survives it (the plan is progress, the goal is the target),
so the run continues from where it was toward a different target. An unattended `agent run` has
nobody typing at it either, so its goal moves only when an operator explicitly replaces it over the
API; an unknown or finished task is refused with `accepted=false` and the reason. Without `--task`
the command reports the task this session is following (or last saw).

The same target is served without the CLI:

| Surface | Shape |
|---|---|
| REST | `GET /api/commands/{id}/goal` → `{taskId, goal, isDone}`; `POST /api/commands/{id}/goal` `{text, reason?}` → `{accepted, message, amendmentId, revision}` |
| MCP | `command.goal(id)` reads, `command.goal(id, text)` replaces |
| Status envelope | `goal` on every `command_status` / `agent status` / `agent supervise` |

Configuration (`docs/config.md`): `browser4.agent.goal.mode` (`pinned` default, `off` restores
the pre-goal-mode engine), `browser4.agent.goal.maxChars` (800), `browser4.agent.goal.maxSteps`
(12), `browser4.agent.goal.reassertEveryRounds` (6) and `browser4.agent.finish.planCheck`
(`reject`, `warn` logs only). Design and residual risks:
`docs-dev/copilot/agent-goal-mode.md`.

## Related

- [agent-progress.md](agent-progress.md) — `--follow`, `--ndjson`, result rendering, completion line, stream failures
- [agent.md](agent.md) — `agent run|status|result`, lifecycle, flags
