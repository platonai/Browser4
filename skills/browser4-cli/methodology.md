---
title: "SKILL Document Methodology"
description: "Use when creating, editing, or reviewing any document under skills/: read this first to learn the governing principles, document tiers and templates, frontmatter schema, and conformance rules."
tier: decision
version: 2.7
x-exempt: P4
---

# SKILL Document Methodology

## Scope and Authority

- Governs **every** file under the `skills/` tree: all `SKILL.md` manifests and all files in their `references/` directories.
- This file is a **governance document**: it is exempt from the section templates in Principle 4 (it defines them), but it must obey its own frontmatter schema, style conventions, and conformance checklist.
- This file is the sole authority for its rules. A document that conflicts with it is non-conformant; a document that extends it must say so explicitly (see [Exemptions](#exemptions)).

## Principles

Every principle ends with a **test**. A rule without a test is a suggestion; tests are what make conformance checkable.

### Principle 1: SKILL.md Is a Decision Guide, Not a Reference

SKILL.md teaches the agent **how to choose** between approaches. It does not exhaustively document flags or functions.

- **Target length:** hard cap **500** physical lines, and **no minimum** — a short document that answers the four questions beats a padded one. Length is counted in physical lines (blank lines, code blocks, and table rows all count — they consume the same context budget).
- **Keep:** core interaction loop, key concepts, command map, decision trees, critical warnings, quick patterns, reference map
- **Move out:** complete flag lists, exhaustive function catalogs, detailed procedural walkthroughs, scenario recipes

**Test P1 (machine):** SKILL.md ≤ 500 physical lines; no section whose body is a flag table of 20+ rows.

**Overflow procedure:** move the offending content to a `references/` file, add a one-line summary plus link in SKILL.md, and re-run the test. If the core loop itself cannot fit in 250 lines, the skill boundary is too large — split the skill rather than stretching the cap.

**Context-cost budgets (v2.6):** lines are a poor proxy for context cost — a 316-line decision doc can still be ~10k tokens. Every tier is therefore also bounded in **estimated tokens**, measured as `CJK chars × 0.9 + other chars ÷ 4` (deterministic, documented in the linter so authors can predict it):

| Document | Advisory over | Hard ceiling |
|---|---:|---:|
| SKILL.md | 12,000 tokens | 16,000 tokens |
| decision / procedure reference | 12,000 tokens | 18,000 tokens |
| catalog | 10,000 tokens | 16,000 tokens |
| distilled copy (`x-role: distilled`) | — | 20,000 characters |

Catalogs have no line limit (they may be long by nature) but they are **not** unbounded in context cost: the token ceiling applies to them too, so labelling an oversized document `catalog` does not dodge the size gate. Over target is advisory; over the hard ceiling is an issue and a split candidate.

### Principle 2: One Fact, One Place

Every fact lives in exactly one file. SKILL.md may **reference** a fact via a link but never **duplicate** it. The canonical copy lives in the most specific file that needs it; all other occurrences are links.

**Snippet exemption (bounded):** a reference file may include a *minimal executable snippet* of a fact from another file, subject to all of:

1. The snippet is executable code or a command — never a normative statement (rule, warning, definition, semantics).
2. The snippet is ≤ 12 lines.
3. The snippet carries a one-line pointer to the canonical location.

Anything larger, or any normative statement, is a duplicate and must be replaced by a link.

**Test P2 (machine):** delete the canonical copy, then grep the tree: no other file may still contain the fact's normative wording. (grep + spot-check per fact)

### Principle 3: Three-Tier Document Model

Every document is classified into exactly one tier, signaled by `tier:` in its frontmatter.

| Tier | Purpose | Target Length | Example |
|------|---------|---------------|---------|
| **decision** | Comparison tables, decision trees, trade-off analysis. Answers "which approach should I use?" | target ≤ 500, no minimum (SKILL.md is a hard 500; a reference is advisory to 700) | SKILL.md, scenario comparison docs |
| **procedure** | End-to-end workflows. Answers "I want to do X, show me the steps." | target ≤ 500, no minimum (advisory to 700) | Operation walkthroughs, how-to guides |
| **catalog** | Exhaustive reference listings. Answers "what are all the options for Y?" Only consulted on demand. | No line limit; context-cost ceiling (see P1) | API references, flag listings, function catalogs |

**Critical rule:** a decision document never contains a complete flag listing; a procedure document never contains an exhaustive function catalog; a catalog never contains a decision tree.

**Tier selection procedure** (apply in order):

1. Is the content primarily *comparison/choice*? → `decision`
2. Is it primarily *step-by-step execution*? → `procedure`
3. Is it primarily *exhaustive enumeration*? → `catalog`
4. Content mixes two tiers? → **split into separate files**, one per tier, linked: decision → procedure → catalog (one direction only). Never label a mixed document with one tier and hide the rest.

**Test P3 (machine):** frontmatter `tier` present and one of the three values; decision files contain no 20+ row flag tables; catalogs contain no `## Decision Tree` section; procedures contain no function catalog sections.

### Principle 4: Consistent Skeleton Per Tier

Every document of the same tier follows the identical section template for that tier. Sections marked **(required)** must exist in order; additional sections are allowed only if they are declared in a single `## Additional Sections` note at the end of the template section list.

**Decision template:**

```text
# Title
## Quick Comparison        — (required) table: approach vs approach on key dimensions
## Decision Tree           — (required) ASCII tree or numbered flow
## When to Use Each        — (required) 1 paragraph per approach
## Quick Patterns          — (required) minimal copy-paste for the top 3 paths
## Reference Map           — (required) "I want to do X" → reference file
```

**SKILL.md variant (the only allowed SKILL.md skeleton):**

```text
# Title
## 1. Core Loop            — (required) the interaction loop, taught before anything else
## 2. Key Concepts         — (required) refs, snapshots, sessions — only what the loop needs
## 3. Command Map          — (required) command → one-line purpose
## 4. Decision Trees       — (required) how to choose between approaches
## 5. Critical Warnings    — (required) the central home for broad warnings (see P5)
## 6. Quick Patterns       — (required) top 3 copy-paste paths
## 7. Reference Map        — (required) task-organized links (see P6)
```

This variant *is* the decision template adapted for SKILL.md: sections 4-7 map to the decision template's Decision Tree / When to Use Each / Quick Patterns / Reference Map; sections 1-3 (Core Loop, Key Concepts, Command Map) and 5 (Critical Warnings) are SKILL.md-specific. A SKILL.md whose `tier` is `procedure` (a fixed-workflow skill) uses the procedure template instead.

**Procedure template:**

```text
# Title
## Quick Start             — (required) copy-paste command block (the 80% case)
## When to Use             — (required) vs alternatives (link to decision doc, don't repeat)
## How It Works            — (required) 1 paragraph, no code
## Patterns                — (required) numbered recipes: Problem → Solution → Example
## Flags / Options         — (required) compact table (≤ 20 rows; larger → catalog)
## Errors & Recovery       — (required) symptom → cause → fix table
```

**Catalog template:**

```text
# Title
## Overview                — (required) 1 paragraph: what this covers, when to read it
## Quick Index             — (required) table: function/option name | returns/type | one-line description
## Reference               — (required) grouped by category: signature + description + example per entry
```

The index section may use an equivalent heading that serves the same role — `Quick Reference`, `Table of Contents`, `Commands`, or `Function Index` are all accepted; the table must still map name → type → one-line description. The reference section's heading name is free (e.g. `2.1 Page Loading`); what matters is that the body is grouped by category with a signature, description, and example per entry.

**Short-catalog exception (v2.6):** a small catalog (≤ 80 physical lines) may omit `## Quick Index`; `## Overview` is still required. This avoids adding an index table purely to satisfy the template when a short split-out document has only a few entries.

**Procedure section-name aliases:** `Quick start` (case-insensitive), `Flags / Options`, and `Error handling` are accepted equivalents of `Quick Start`, `Flags`, and `Errors & Recovery` respectively.

**Test P4 (machine):** required sections present, in template order, for the file's tier.

### Principle 5: Warning Centralization

- **Broad warnings** (apply to the whole skill or most of it) live **only** in the skill's own SKILL.md, in `## 5. Critical Warnings`. Reference files point back with a single-line pointer — never the warning text:

```text
> **Note:** Warning: refs are single-use — see [SKILL.md §5](../SKILL.md#5-critical-warnings)
```

- **File-local warnings** (specific to one command or function) may stay in their file, in the standard format below.

**Warning taxonomy (sole authority):**

| Prefix | Meaning | Example |
|--------|---------|---------|
| `> **Warning:**` | Will cause silent failure or wrong results if ignored | "Refs are single-use — re-snapshot after every interaction" |
| `> **Note:**` | Important context, but won't break things if missed | "Output is paginated at 2K lines by default" |
| `> **Tip:**` | Non-obvious optimization or workflow improvement | "Use --auto-diff to verify interactions" |

**Callout formatting:** no emoji and no colored text anywhere in a callout line (prefix and body) — rendering is inconsistent across terminals. "Emoji" means pictographic characters (supplementary-plane pictographs, dingbats, symbols blocks, and variation selectors); arrows such as `→` are not emoji and are allowed.

**Test P5 (machine):** every warning text that appears in SKILL.md §5 appears nowhere else except as a one-line pointer of the form shown above; callout lines contain no emoji.

### Principle 6: Max Two Hops to Answer

An agent should answer **80% of questions** using SKILL.md plus **at most one reference file**. Because "80%" is not directly testable, it is enforced through these checkable mechanisms:

1. **Decision documents embed the top 3 patterns** — the common case never needs a hop to a procedure doc. (Test: Quick Patterns section non-empty with code blocks.)
2. **Every SKILL.md link target is self-contained** — its topic's common uses are completable from that file alone (snippets allowed per P2). (Test: human spot-check, one target per review.)
3. **The Reference Map is task-organized** — entries read "I want to do X" → file, never a bare document name. (Test: machine-checkable entry format.)
4. **Index documents never sit on the critical path.** An index (a file whose job is to list other files, e.g. a master function index) must be `tier: catalog` with `x-role: index`, and SKILL.md must not link to it — SKILL.md links its leaf documents directly, so the path SKILL.md → index → leaf never occurs. (Test: machine check, no index links in SKILL.md.)
5. **Every reference document is linked directly from its SKILL.md.** The runtime reference index is built from SKILL.md links only; a reference reachable only through another reference is invisible to the index and to an agent that follows it. (Test: machine check, every `references/*.md` filename appears in SKILL.md; advisory M7.)

**Test P6:** all four checks above pass.

### Principle 7: Minimize User Disturbance

When a skill provides resources that can disturb the user — browsers, processes, visible windows, notifications, new files on disk — the **lowest-disturbance option that works is always the first branch in every decision tree**, before any path that starts something new. This is not an optimization; it is a hard constraint on agent behavior.

**Scope:** applies to any skill that can launch, create, or start something the user did not explicitly ask to be started. Browser automation is the canonical case (see SKILL.md §1 Core Loop and §2 Browser Source & Connection), but the principle generalizes to: background processes, visible UI elements, system-wide file writes, network daemons, and any other resource the user must later clean up or acknowledge.

**Two independent disturbance dimensions, combined by a precedence order — never by a maximum score:**

#### Dimension A: Resource Creation

What does the agent **create or spawn**? Lower = better.

| Tier | Meaning |
|------|---------|
| 🟢 Zero | No new process, no new window, no new file. Uses something already running. |
| 🟡 Low | Reuses a process/window that was created for automation; avoids spawning a second one. |
| 🔴 Medium+ | Creates something new the user must later handle (new browser process, visible window, new daemon). |

#### Dimension B: Authorization & Ownership

Who did the user **explicitly authorize** the agent to touch? The agent must never hijack resources that belong to the user's daily workflow — even if those resources are already running and reusable.

| Tier | Meaning |
|------|---------|
| 🟢 Authorized | The resource exists for automation: a dedicated CDP browser (`--user-data-dir=automation-profile`), a Browser4-managed session, a cloud browser, an Electron app. The user knows it exists. |
| 🟡 Risky | The resource is the user's daily-use tool (their default Chrome/Edge profile, their normal terminal, their personal desktop). The user did **not** authorize the agent to observe or control it. Touching it creates behavioral disturbance: new tabs open, existing pages scroll, screenshots of unrelated content, relay artifacts the user later cleans up. |

#### Precedence order, not a combined score

The two dimensions are **not** added or averaged. Flattening them into one "effective tier" makes a
zero-cost hijack and a new dedicated process look equally acceptable, which is how wrong picks get
justified. They are applied as an ordered list instead — a later rule never overrides an earlier one:

| # | Rule |
|---|---|
| 1 | The resource the user explicitly named — use it, or report why it failed |
| 2 | Authorization: never touch a resource that belongs to the user's daily workflow unless the task needs what only it holds |
| 3 | Task requirements: existing login state, page state that must survive, isolation, capability |
| 4 | Resource reuse: something authorized that already satisfies 1–3 |
| 5 | Cost: processes, windows, files — only once 1–4 are satisfied |

| Example | Resource A | Auth B | Where it sits |
|---------|-----------|--------|-----------|
| `attach --cdp` on a browser started with a dedicated `--user-data-dir` | 🟢 Zero | 🟢 Authorized | Rule 4 — the default reuse choice |
| `goto` on an existing Browser4 session | 🟡 Low | 🟢 Authorized | Rule 4 — reuse the session that already has the cookies |
| `open --headless` (new invisible browser) | 🔴 Medium+ | 🟢 Authorized (creating for automation) | Rule 5 — the acceptable cost when nothing is reusable |
| `attach --extension` on the user's daily Chrome/Edge | 🟢 Zero | 🟡 Risky (hijacks daily browser) | Rule 3 only — **and only when the task requires the user's logged-in state**; rule 2 forbids it otherwise |
| `open --headed` (new visible window) | 🔴 Medium+ | 🟢 Authorized | Rule 5 — only when the user asks or a human must act |

**This table resolves the apparent contradiction:** `attach --extension` looks 🟢 on the resource
dimension (no new process) but drives a user-owned resource, so it is a rule-3 decision and cannot
be reachable for a task that needs no login. For such a task `open --headless` is the right pick: a
new process with a zero behavioral footprint, rather than a zero-cost process that disturbs the
user's browser.

**Decision rule:** walk rules 1 → 5 and take the first path that satisfies every earlier rule and all
task requirements. Resource savings never compensate an authorization cost, and "the task might need
a login" never promotes a user-owned resource — verify the login first, then decide.

**Task requirements that raise the floor:**

| Requirement | Why the floor rises |
|-------------|------------------------------|
| User's logged-in state needed | Only `attach --extension` gives the default profile; that is what makes rule 3 reachable instead of rule 4 |
| Human must act (login/CAPTCHA/QR) | Requires visible window → `--headed` (rule 5, with a stated reason) |
| Anti-detection / fingerprint isolation | May require a dedicated browser (`ego-lite`) — new process, justified under rule 3 |

If no path satisfies the earlier rules and all requirements, the agent must escalate to the next rule and **tell the user why**.

**Mandatory implementation in SKILL.md:**

1. **The top of §1 Core Loop** must declare this as the first principle in its "Keep these in mind" block, before any other rule (headless default, backend behavior, etc.). The declaration must use the word **"disturbance"** or **"disturb"**.
2. **The §0 DISCOVER step** (or its equivalent) must carry a one-line PURPOSE comment that explicitly ties it to minimizing disturbance — DISCOVER exists so the agent knows what is already there before it launches anything new.
3. **The connection/source decision table** (in §2 Key Concepts or §4 Decision Trees) must have a **disturbance dimension** that covers **both** resource creation **and** authorization risk (two separate columns, or one column that names both tiers).
4. **The decision tree root** must branch on the rule order and **explicitly differentiate** between "attach to user's daily browser (authorization 🟡, rule 3)" and "attach to a dedicated automation browser (authorization 🟢, rule 4)".
5. **§5 Critical Warnings** must carry at least two rows: one for "launching when something already exists" (resource dimension), and one for "hijacking user's daily browser when a dedicated one would work" (authorization dimension). Both rows must name the specific disturbance consequence.

**Anti-patterns this principle rules out:**

- Skipping DISCOVER and going straight to `open` (resource 🔴 when 🟢 or 🟡 existed)
- `close` + `open` when `goto` on an existing session would have worked (resource 🔴 when 🟡 existed)
- `attach --extension` to the user's daily Chrome when the task does **not** need login state (authorization 🟡 risk for zero benefit — should have used `attach --cdp` on a dedicated browser or `open --headless`)
- `attach --cdp` on a browser that has its own isolated profile when the task **does** need the user's logged-in state (it satisfies rule 4 but fails a rule-3 requirement — should have used `attach --extension`)
- Launching `--headed` when `--headless` works (visible window = resource 🔴 when 🟡 is achievable)
- Treating attach and goto as "equivalent to 🟢" without checking whether the target is dedicated for automation

**Test P7 (human review, H6 — automation deferred):** in every SKILL.md that provides disturbance-capable resources, all five mandatory implementation items above are present. Detect by grepping for the required keywords in the required sections (section heading anchors are machine-checkable); failure on any item is non-conformant. The authorization-dimension check (item 3 + item 5 second row) is the key differentiator from a one-tier model. The linter does not implement this check yet; it is listed under Human review (H6) instead of claiming a machine check that does not exist.

### Principle 8: SKILL.md Describes the Installed Product, Not Development Mode

SKILL.md is loaded by agents operating the **installed** `browser4-cli`. It must document that product only; repository / development-mode workflow is not part of the product surface.

- **Forbidden in SKILL.md:** source-checkout and development-mode topics — wrapper scripts (`./b4w.sh`, `./b4w.ps1`), checkout detection (`ROOT.md`, `pom.xml`), development ports (`8282+`), per-checkout state namespaces, stale-bundle rebuild hints, `AGENTS.md` links, and links to a development-mode reference.
- **Commands use the installed binary name** (`browser4-cli …`), never a source-tree wrapper. Cross-shell guidance (Git Bash / PowerShell quoting, `MSYS2_ARG_CONV_EXCL`) is still product usage and stays, expressed for a normal invocation of `browser4-cli`.
- **Where developer material lives:** repository docs outside the skill tree (`docs/`, `AGENTS.md`). A reference document devoted to development mode must not sit under `skills/*/references/`; when the last SKILL.md link to it is removed, move it out of the skill (or delete it) instead of leaving an unlinked reference.
- **Distilled copies** (`x-role: distilled`, e.g. `quickstart.md`) follow the same rule — they ship inside prompts.
- **Why:** installed users cannot run checkout wrappers; development content consumes manifest context on every activation and invites agents to execute scripts that do not exist.

**Test P8 (machine, M11):** a SKILL.md or distilled copy contains no `b4w.sh`, `b4w.ps1`, `development-mode`, `8282` or `source checkout` wording, and its examples invoke `browser4-cli`. Broader development-mode phrasing (`ROOT.md`/`pom.xml` detection, checkout setup) is covered by human review (H7), since developer-oriented skills legitimately mention repository files.

## Document Frontmatter

Every file must have YAML frontmatter. `title`, `description`, and `tier` are required in all documents; other fields depend on the document's role.

```yaml
---
title: "<Document Title>"
description: "<One sentence, starting with 'Use when' or 'Read this when'. Answers: when should I read this?>"
tier: decision | procedure | catalog
---
```

- `title` — matches the document's `#` heading exactly
- `description` — one sentence, agent-oriented, beginning with "Use when…" or "Read this when…"
- `tier` — exactly one of `decision`, `procedure`, `catalog`

**SKILL.md manifests** add:

```yaml
name: <kebab-case, must match the directory name>
tags: [ ... ]            # optional
allowed-tools: [ ... ]   # optional, space or comma separated
```

**Distilled copies** (a compressed duplicate of another document, e.g. one embedded in an engine prompt) are the one deliberate exception to P2. They must declare their nature and never drift from their source:

```yaml
x-role: distilled
source: <relative path of the canonical document>
```

A distilled copy may compress its source but must not add, remove, or reword any fact, and must state that details live in the source.

**Index documents** declare:

```yaml
x-role: index
```

### Exemptions

Any document that must deviate from this methodology declares it in frontmatter and justifies it in the `description`:

```yaml
x-exempt: P5        # comma-separated principle or section ids
```

An exemption must name the rule it breaks, and is itself reviewed under Conformance.

## Style Conventions

| Rule | Detail | Authority |
|------|--------|-----------|
| Callout taxonomy | `> **Warning:**` / `> **Note:**` / `> **Tip:**` with the meanings and format rules defined there | [Principle 5](#principle-5-warning-centralization) — not repeated here |
| Aligned table pipes | Every table uses aligned `|` separators; applies to prose tables, not example tables inside code blocks | this file |
| Consistent code block tags | `bash`, `sql`, `yaml`, `json`, `text` — never bare blocks | this file |
| Verified cross-references | Every `[text](file.md)` link must resolve to an existing file; relative paths correct for the link's location. Links inside code blocks are examples and are not checked | this file |
| No dead links | Remove references to files that no longer exist | this file |

## Conformance & Maintenance

### Machine-checkable (run as a lint script or CI step; also part of every review)

- M1. Frontmatter exists; `title`, `description`, `tier` present and valid (P3, Frontmatter)
- M2. `title` equals the `#` heading (Frontmatter)
- M3. `name` in SKILL.md manifests matches the directory name (Frontmatter)
- M4. Required template sections present in order (P4). A short catalog (≤ 80 lines) may omit `Quick Index`; `Overview` is still required (P4 short-catalog exception)
- M5. Tier-content rules: no 20+ row flag tables in decision files, no decision-tree section in catalogs (any heading matching `decision tree` / `决策树`, not just the literal `## Decision Tree`), no function catalogs in procedures (P3)
- M6. Size budgets (P1):
  - lines — SKILL.md is a **hard gate** at ≤ 500 lines (it loads in full on every activation). A `decision`/`procedure` *reference* is read on demand, so its 500-line target is **advisory** to 700 lines and a **hard failure** past 700 — that is a split candidate, not a style nit. No minimum; `catalog` documents have no line limit.
  - context cost — estimated tokens (`CJK chars × 0.9 + other chars ÷ 4`): SKILL.md target 12,000 / hard 16,000; decision & procedure references target 12,000 / hard 18,000; catalogs target 10,000 / hard 16,000; distilled copies hard 20,000 characters.
- M7. All relative links resolve, **including their `#anchor`** (the heading must exist in the target `.md`); no dead links; no index links in SKILL.md; every `references/*.md` is directly linked from its SKILL.md (advisory when reachable only through another reference) (Style, P6)
- M8. Callout lines contain no emoji; warning text unique outside SKILL.md §5 (P5)
- M10. Duplicated prose wording across documents (P2, advisory only) — an identical prose line ≥ 60 chars (outside code, tables, callouts, headings, link-only list items, frontmatter, and `x-role: distilled`/`index` docs) flags a possible P2 violation for review. Paraphrased duplication still requires human review (H2).
- M11. SKILL.md and distilled copies contain no development-mode content (P8): no `b4w.sh`/`b4w.ps1` wrappers, `development-mode` reference, dev port `8282`, or `source checkout` wording

### Human review (part of every document review)

- H1. Spot-check P6: one SKILL.md link target is self-contained for its common use
- H2. Spot-check P2: one fact's deletion test passes
- H3. Description is agent-oriented and begins with "Use when" / "Read this when"
- H4. Exemptions (if any) are declared with justification; distilled copies are current with their source
- H5. No dead content: every referenced command, flag, and behavior exists in the current CLI
- H6. P7 (minimize user disturbance) — in every disturbance-capable SKILL.md: §1 Core Loop opens with disturbance as the top rule, DISCOVER carries the disturbance PURPOSE comment, the connection/source decision table covers both resource creation and authorization risk, the decision tree differentiates the user's daily browser from a dedicated automation resource, and §5 Critical Warnings carries both the "launching when something exists" row and the "hijacking user's daily browser" row. Maintained as a human check until a machine implementation lands.
- H7. P8 (installed product only) — SKILL.md reads as an installed-CLI guide: no source-checkout setup, development ports/state namespaces, stale-bundle rebuild hints, or developer-doc links; developer workflow lives in repository docs (`docs/`, `AGENTS.md`), and no development-mode document remains under `skills/*/references/`.

### Revision procedure

- This document is versioned (`version` in frontmatter). Any change to a rule bumps the version.
- A rule change requires: updating this file, updating the corresponding test, and fixing all non-conformant documents found by re-running the checklist — in the same change.
- When the checklist or templates change, update this file's own frontmatter and re-run M1-M10 against it (this file must pass everything except P4, from which it is exempt by [Scope and Authority](#scope-and-authority)).
