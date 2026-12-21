---
title: "Agent Progress — Live Steps, NDJSON, Result Rendering"
description: "Use when you need the exact shape of a live agent run: the --follow step stream, its --ndjson events, result rendering, the completion line, backend requirements, and step-stream failure handling."
tier: catalog
---

# Agent Progress — Live Steps, NDJSON, Result Rendering

## Overview

`agent run` has three levels of visibility, and they all submit the SAME async task — they differ
only in what the CLI does while it runs. Read this when you need the exact shape of a live run —
the step list, the `--ndjson` events, the completion line — or when a step stream misbehaves.
The interactive session (`agent run -i`) is in [agent-interactive.md](agent-interactive.md).

| Mode | What you see |
|---|---|
| `agent run "<task>"` (default) | The task id, immediately. Poll later. |
| `agent run "<task>" --wait` | A progress line every few seconds, then the result. |
| `agent run "<task>" --follow` | Every step: tool calls, the model's own text, slow/failed tools, then the result. |
| `agent supervise <task-id>` | One panel judging the run: counters vs file changes, gate/verify verdicts, repair rounds, pending approvals. Works on a live or finished task, and after a restart. |

## Quick Index

| Question | Read |
|---|---|
| What does one `--follow` step line look like, and what is truncated or redacted? | [`--follow`: watch the steps](#--follow-watch-the-steps) |
| How do I consume the same stream from a script? | [`--ndjson`](#--follow-watch-the-steps) |
| How is a finished task's payload printed? | [Result rendering](#result-rendering) |
| What do the numbers on the final line mean? | [The completion line](#the-completion-line) |
| Which backend endpoints does the live view need? | [Backend requirements and compatibility](#backend-requirements-and-compatibility) |
| The live view is stuck or a step is unreadable — what now? | [When the step stream fails](#when-the-step-stream-fails) |

## Reference

### `--follow`: watch the steps

```bash
browser4-cli agent run "Collect the top 5 products and their prices" --follow
```

```
Task submitted: 3b27930e-48bc-4460-aae7-be521f0a9194
[00:00] ▶ Collect the top 5 products and their prices
[00:03] #1 b4.run(args="goto https://example.com/products")
[00:04] #2 browser_snapshot
[00:09]   ↳ #1 b4.run ok in 6.2s
[00:12]   ⋯ The grid shows prices in a second column; I will extract both.
[00:12]   » Intent: query the price column — to build the CSV with both fields
[00:15] #3 htmlsnapshot_query(sql="...")
✔ Agent completed in 41.3s · 3b27930e-48bc-4460-aae7-be521f0a9194 · 3 round(s) · 39 tool(s) · 54.4k tokens

Summary
  Top 5 products extracted, with both the name and the price column.

Files written (1) · workspace: ~/.browser4/agent/workspace.3b27…
  products.csv
```

- One line per tool **call**; a completion line only for a **slow** (>2 s) or **failed** tool, so a 100-tool run stays readable. Failures always print the first ~240 characters of the tool output.
- The result line repeats the call's index (`↳ #2 browser_click failed after 120ms: …`), so two calls of the same tool are tellable apart. The backend also sends the exact `callId` on both steps (`--ndjson`), so a programmatic follower pairs them without the name heuristic.
- **The engine's own verdicts are visible**: `⏱ gate rejected: 2 violation(s) — …` when a completion report fails the finish gate, `🔁 repair round 1/3 — compile browser4-browser failed (exit 1)` when a failing `coding.verify` is fed back, and `✔ finish report amended from the mutation trace: +3 file(s)` when the report's file list is completed from the trace. A passing gate stays silent — the completion line already reports success.
- **A run parked on a permission is labelled, not mistaken for a slow tool**: `⏸ waiting for approval: fs.write /etc/hosts (req-1) — /approve req-1 in `agent run -i`, or POST …` when `coding.requestAccess` queues a request, and `✔ access approved: req-1` / `✖ access denied: req-1 — <reason>` once someone answers.
- **A run waiting for an answer is labelled the same way**: `❓ waiting for an answer (q-…): <question> [options: …] — /answer <text> (a plain line still steers the task)` when `system.askUser` asks, and `✔ answered (q-…, cli): <text>` / `⌛ question not answered (q-…): <reason>` once it ends. The answer is plain data, not a permission: `/answer` or `agent answer <id> --question-id <qid> "<text>"` resumes the tool, a steer would queue behind the block. `agent status`, `agent supervise`, `--wait` and `--follow` read both channels — the question from the status envelope (`pendingQuestion`), pending approvals from `GET /api/agent/{id}/access` — and print one `⏸ waiting for you: <N question(s)>, <N pending approval(s)>` line with the commands that unblock it (the question text/options follow on the next line); an idle run prints nothing, and a polling wait reprints only when the question or a request id changes.
- Arguments are shown as `key="value"` for the keys a reader can act on (`selector`, `ref`, `url`, `path`, `file`, `args`, `text`, `query`, `sql`, `command`) — at most three, then `+N` for the rest. A shape with none of those keys falls back to the compact JSON, so nothing is hidden.
- Prose lines (the model's own text, steering) are marked `⋯` / `↪` and wrap to `COLUMNS` (clamped 40–400, default 100), the continuation indented under the marker instead of running back to column 0. Structured lines (calls and results) deliberately stay one line — they are what people grep and copy.
- **The purpose of the next step is its own line**: `» Intent: <what> — <why>` is the text the model writes together with a tool call (that text used to be dropped, so the view showed only WHICH tool ran). `/intent off` hides it and also stops the backend asking for it — the line costs tokens, so hiding it must not keep paying for it; `/tools off` hides the tool rows instead. Both switches are live for a running task and remembered for the next ones.
- **Long silences are not a hang.** After 30 s without a step the live view prints `[00:39]   ⋯ still running · 5 step(s) · 30s since the last step`, then at most one more every 30 s. A single slow tool (three minutes inside one `b4.run`) used to print nothing at all in between. Terminal only — a piped log, `--quiet`, `--json` and `--ndjson` carry steps and nothing else. `-i` behaves the same.
- **A gap in the step stream is reported, never silent.** Steps live in a bounded per-task buffer (1000); if the follower falls behind it, the backend says `resynced=true` and the live view prints `⚠ fell behind the retained step window — N step(s) dropped, resumed at seq M` (in `--ndjson` the same fact arrives as `{"type":"events.resynced","firstRetainedSeq":…,"dropped":N,"after":…}`). Before this, the page was simply empty and a lost stretch looked like a stalled agent.
- **The steps survive a backend restart.** Each task's steps are written to `<data>/agent/events/<taskId>.jsonl` (write-behind; the same bounded window, rotated at ~4 MB, aged out with the task TTL), and the endpoint restores them on demand, keeping their original `seq` — so a follower that reconnects after a restart continues from its cursor instead of finding an empty process next to a terminal status row. A restored window starts `dropped` at 0: what was evicted before the restart is gone from the shard too, and `firstRetainedSeq` says where the remaining window begins.
- **Prefer push over polling when you are not the CLI.** The same steps are served as Server-Sent Events at `GET /api/commands/{id}/events/stream`: every frame carries `id: <seq>` (so a reconnect sends `Last-Event-ID` and resumes exactly there; `?after=` wins when both are given), the stream completes right after the terminal step, a silent run still gets a comment keep-alive every 15 s, and `?maxSeconds=<n>` bounds it. The CLI's own follower polls `/events` (400 ms) — that stays true; this endpoint is for dashboards and other agents.
- `--follow` has **no default timeout** (unlike `--wait`); pass `--wait-timeout <secs>` to bound it. On timeout the CLI exits non-zero and the task keeps running server-side.
- **Ctrl+C cancels the task** (the same thing `agent cancel <task-id>` does) and exits — it no longer leaves an orphan running in the background.

> **A run cannot stop its own backend.** The agent drives the CLI through `b4.run`, which refuses `stop`, `close all`, `kill all`, `install`, `uninstall`, `upgrade`, `delete data` and `doctor --fix` with `PERMISSION_DENIED | code=COMMAND_NOT_ALLOWED`: those commands end or rewrite the process the task is running in. Before this guard existed, a task that could not launch a browser ran `b4.run("stop")` as a "fix", killed its own backend, and was reported as `server restarted`. When the browser is
> broken, read `b4.run("doctor log …")` / take stock of the real error and report the blocker through `system.taskComplete(problems=[...])`.

`--ndjson` turns the same stream into machine output — one JSON object per stdout line:

```bash
browser4-cli agent run "Collect the top 5 products" --follow --ndjson | jq -c 'select(.type=="tool.call")'
```

```json
{"type":"task.submitted","taskId":"…","task":"Collect the top 5 products"}
{"taskId":"…","seq":3,"type":"tool.call","epochMillis":1761…,"tool":"b4.run","arguments":"{\"args\":\"goto …\"}","turn":1,"callId":"call_a1"}
{"taskId":"…","seq":4,"type":"tool.result","epochMillis":1761…,"tool":"b4.run","ok":true,"durationMs":6200,"text":"…","turn":1,"callId":"call_a1"}
{"taskId":"…","seq":5,"type":"run.usage","epochMillis":1761…,"turn":1,"inputTokens":4821,"outputTokens":212,"totalTokens":5033,"cachedInputTokens":3900,"cacheWriteInputTokens":0}
{"taskId":"…","seq":6,"type":"round.start","epochMillis":1761…,"turn":2,"mutations":3,"readOnlyRounds":0,"schemaVersion":1}
{"taskId":"…","seq":7,"type":"gate.evaluated","epochMillis":1761…,"schemaVersion":1,"detail":{"passed":false,"strict":true,"violations":["filesChanged lists 1 file(s) neither git nor this run's file trace shows: ev.js"],"unlistedFiles":["ev.js"]}}
{"taskId":"…","type":"task.result","status":"done","elapsedMs":41300,"result":{"summary":"…"}}
```

Beyond the step types above, `--ndjson` forwards the **decision events** and their bounded `detail` payload unchanged, so a script can judge a run the way the engine does:

| type | when | `detail` |
|---|---|---|
| `verify.verdict` | a `coding.verify` result was parsed | `passed`, `module`, `failureReason`, `checks[{name,target,ran,ok,required,exitCode}]` |
| `gate.evaluated` | every finish-gate evaluation, pass included | `passed`, `strict`, `violations[]`, `unlistedFiles[]`, `warnings[]`, `requiredGates[]` |
| `repair.round` | a failing verdict was fed back | `round`, `maxRounds`, `reason` |
| `repair.exhausted` | the repair budget ran out (before `task.failed`) | `roundsUsed`, `maxRounds`, `passed`, `failureReason` |
| `finish.repair` / `finish.amend` | the report's file list is repaired / completed from the trace | `round`, `missing[]` / `added[]`, `source`, `filesChanged` |
| `nudge` | the engine injected a correction | `kind=coding` (`readOnlyRounds`, `mutations`) or `kind=budget` (`percent`, `consumed`, `limit`) |
| `isolation.merge` | the worktree merge was applied or refused | `decision`, `changedFiles`, `reason` |
| `access.requested` / `access.resolved` | a `coding.requestAccess` is waiting / was answered | `requestId`, `effect`, `target`, `reason`, `requestedBy` / `decision`, `expiresAt` |
| `browser.channel.selected` | `b4.selectChannel` succeeded and the gate opened | `policyVersion`, `action` (`reuse`/`attach`/`open`), `target` (e.g. `cdp:9222`), `command`, `reason` (redacted), `durationMs` (selecting command wall time), `discoverMs` (environment preflight actually paid; 0 on a cache hit) |
| `steer` / `follow_up` | a typed line was delivered | `inputIds` — the `inputId` the input call answered with |

`round.start` also carries the progress gauges `mutations` (cumulative file mutations, a **gauge**, not a delta) and `readOnlyRounds` (consecutive rounds that changed no file). "Hundreds of tool calls, `mutations: 0`" is the earliest reliable sign a run will not converge. Every step now also carries `schemaVersion`, and the `detail` payload is bounded (strings ~240 chars, ≤12 keys, ≤20 items, ≤2 levels, ≤4 KB) with `detail.truncated=true` whenever it had to be cut.

`run.usage` is one line per model request, carrying the provider's token counts (`inputTokens`/`outputTokens`/`totalTokens`, omitted when the provider reports none) — the same numbers `/stats` sums — plus, when the provider discloses it, the prompt-cache breakdown: `cachedInputTokens` are the prompt tokens served from its cache (cache *read*; `null`/absent when it reported no cache details — unknown, not `0`), `cacheWriteInputTokens` the tokens written into that cache (Anthropic-style APIs; `0`/absent elsewhere).

`inputTokens` is **cache-inclusive across protocols**: OpenAI-compatible APIs (DeepSeek, OpenRouter, …) already count cache hits inside `prompt_tokens`, while Anthropic reports them separately and Browser4 folds them in. `cachedInputTokens / inputTokens` is therefore a comparable hit ratio, and `totalTokens` is `inputTokens` + output.

The visible detail is deliberately bounded: tool arguments and results are truncated to ~240 characters, and values whose key names a credential (`password`, `token`, `apiKey`, …) are redacted to `***`, as is typed text whose selector names a credential field (`input[type=password]`).

### Result rendering

When a task finishes, the CLI renders the `command_result` payload as sections instead of printing the envelope as one JSON line. One renderer serves every human path — `agent result <id>`, `agent run --wait`, `agent run --follow` and `agent run -i`:

```
✔ Agent completed in 18.4s · 5b0c3f2a · 3 round(s) · 39 tool(s) · 54.4k tokens

Summary
  The pricing page lists four plans; enterprise pricing is quote-only, so the
  three published tiers were collected.

Key findings (2)
  • Starter is $19/mo, billed yearly
  • Team is $49/mo per seat, 10-seat minimum

Files written (1) · workspace: ~/.browser4/agent/workspace.5b0c3f2a
  pricing.csv

Problems (1)
  ⚠ Enterprise pricing is not published anywhere on the page

Data (3 rows × 3 columns)
  plan     | price | seats
  ---------+-------+------
  Starter  | 19    | 1
  Team     | 49    | 10
  Business | 89    | 25
```

- A section appears only when the payload carries it, and every list states its total (`Key findings (7)`) — a capped list (10 findings, 10 files, 5 problems, 5 links, 20 rows) ends with `… and N more`. `/result --full` lifts both the fold and those per-section caps, so "show me everything" really means everything.
- `fields` and `xsqlResultSet` become aligned tables; a string payload is printed as text, without JSON quotes.
- The `Timings` section answers "where did the wall clock go" from the task's own result: one line for what the tool loop measured (`3 rounds · model 4.8s · tools 171ms · callbacks 54ms · tokens 12.8k in / 12.0k cached in / 555 out`), then — when the run recorded them — a second line for the phases around the loop (`setup 3.2s (isolation 2.8s) · merge 120ms · finalize 45ms`), where `isolation` is the worktree share of `setup` and the merge/finalize parts only appear when they took time. Zero parts are omitted throughout, so a read-only run claims no build time and a task that never ran claims no round. The phases get their own line deliberately: appended to the bucket line they pushed the token summary past the line width and it was clipped away. `--json` carries the whole object, including `runOverheadMs` (the part of the run that happened outside the tool loop), which the human line omits.
- The envelope's transport fields (`taskId`, `status`, `statusTool`, `resultTool`, `cancelTool`, `processed`, `statusCode`) are never printed.
- A payload field this renderer does not know yet stays visible under `Other (N field(s))`, so a backend addition is never silently dropped.
- The model's own `nextSuggestions` render as a trailing `Suggested next steps` section in one-shot runs (`agent result`, `--wait`, `--follow`). Inside `-i` they are the numbered menu instead, so they are not printed twice.
- Lines wrap to `COLUMNS` (default 100); a payload longer than 40 lines is folded with `… N more line(s) — /result --full shows everything`. The hint names the command that exists where you are: `/result --full` (or the global `--pretty`) inside `-i`, `agent result <id> --pretty` everywhere else. `agent result` with the global `--json` flag still emits the machine envelope.
- Machines are unaffected: `--ndjson` is byte-identical, `-i` ignores `--ndjson` (it says so on stderr), and the envelope is available through `agent result <id> --json`, `/result --json` (pretty-printed, still valid JSON), or the `--json` envelope's `raw` field.

### The completion line

`agent run -i`, `--follow` and `--wait` all end a task with the same line — verdict word, elapsed time, task id, and the run's cost:

```
✔ Agent completed in 41.3s · 3b27930e-48bc-4460-aae7-be521f0a9194 · 3 round(s) · 39 tool(s) · 54.4k tokens
✖ failed · 3b27930e-48bc-4460-aae7-be521f0a9194 · 12.1s — the page was blocked by a captcha
⏹ cancelled · 3b27930e-48bc-4460-aae7-be521f0a9194 · 41.3s · 39 tool(s)
```

- Each cost part appears only when it is known: a coding task that never called the model prints no `0 round(s)`, and a provider that sends no usage block prints no token count (unknown is not zero).
- The counters come from the same `GET /api/commands/{id}/stats` that `/stats` reads, with a **2 s budget**. A slow or missing endpoint costs the line nothing — the part is omitted rather than delaying the end of the run — and `--json` / `-q` never ask at all (they do not print the line).
- Elapsed time is compact and scales: `18.4s`, `3m12s`, `1h04m`.

### Backend requirements and compatibility

Live steps use `GET /api/commands/{id}/events` (a per-task in-memory step log polled with a sequence cursor) and steering uses `POST /api/commands/{id}/input` — both on a current backend. Against an **older backend** the CLI degrades instead of failing: `--follow` prints one notice and falls back to status polling, and `-i` reports that steering is unavailable and ignores the typed line (the task keeps running). The `queued`/`running`/`done`/`failed`/`cancelled` vocabulary and the result payload
are identical in every mode.

### When the step stream fails

The live view is a convenience over a task that keeps running server-side, so the CLI never lets a *display* problem end it:

- **A page the CLI cannot parse** (a proxy error page, a truncated response, a preview that is not strict JSON) is not retried unchanged — that could never succeed. The follower narrows the page until the offending step stands alone, steps over it, and prints `… skipped 1 unreadable step (up to seq N)`: one preview line is lost, not the stream.
- **`-i` keeps following a running task.** If the follower exhausts its window (e.g. the backend restarted), the session warns and keeps following while the backend still reports the task as `running` — the steps resume when it answers. It gives up only when the task finished or the id is unknown; `/status` and `/result` keep answering from what the session already saw.
- **`--follow` gives up after ~5 min** without a usable response, exits non-zero and names the task id. On the way out it probes the backend once (`GET /actuator/health`, 2 s timeout) so the message says **which** failure this is instead of the old one-size hint:
  - the server still answers → `(the backend still answers /actuator/health, so the server is up and the task or this endpoint is the problem — 'agent status <id>' reports it)`;
  - nothing serves the request (connection refused **or** the probe timing out — a healthy backend answers it in milliseconds) → `(the backend is not serving any more: it exited, is restarting, or is wedged, and a task cannot outlive it — run 'browser4-cli status' and read the backend log before retrying)`;
  - the probe itself failed ambiguously → the older, careful `(the task itself may still be running …)`.

  The distinction matters: a task cannot outlive its backend, so "may still be running" sent an operator looking for something that no longer exists after a backend crash. Any HTTP answer counts as alive, including a 503 from a starting Spring context — it still proves a process owns the port.

## Related

- [agent-interactive.md](agent-interactive.md) — `agent run -i`: session context, steering, slash commands, `/stats`, `/goal`
- [agent.md](agent.md) — `agent run|status|result`, lifecycle, flags
