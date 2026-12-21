Title: Fix release.yml failure for tag v4.17.0
Description: The release.yml workflow run 46331656152 (tag v4.17.0) failed. Investigate the root cause, apply a fix, verify with tests, and commit.
Prompt: The workflow $WorkflowName (run 46331656152) for tag $Tag failed in CI.

## Context

- **Workflow:** release.yml
- **Tag:** v4.17.0
- **Run ID:** 46331656152
- **Run URL:** https://github.com/platonai/Browser4/actions/runs/46331656152


## Failed Jobs

- **Build core artifacts and Docker image** (job ID: 141562774840)

## Release Changelog

```text
Commits since v4.16.13:
19be8189a6 feat(cli): add discover command — one-shot browser inventory + P7 recommendation 44ac96e766 ci(nightly): run the known-red Heavy crawl acceptance classes report-only 9de8898b76 fix(ci): run the non-Chromium smoke via run-tests and set the channel per case 4b65035c22 chore(version-check): allow dependencies on locked plugin artifacts c80fe6408a build: depend on the swarm plugin's real version in browser4-rest-tests 042558d366 docs: regenerate the machine-readable MCP tool index alongside the reference 239491d65a docs: regenerate the MCP tool reference for command.run's new arguments 6465dc7a0f feat(agent-console): explain both deliveries, name the task under the result, keep colours in palettes 9c4cb18b76 test: assert plugin sdkVersion against the host SDK in the markdown manifest test c0e59ff70c fix: plugin manifest sdkVersion tracks host SDK via parent.version a049211c5c fix(nightly): providers.json LINGYI alias, skillDocIndex 预算与长度阈值 7261181ccd fix(jvm): DataDirResolverTest platform-independent path separator assertions 6a1f9985c7 fix(nightly): plugin version skip, relocate spaced form, skill-doc M4 50f84d8a3a feat: 非 Chromium 内核浏览器 SPI 接入与发布门禁加固 4413252b44 config(browser): add Brave Browser channel configuration blocks 0dc6ded9ad test(rest): update session tests for Brave browser family support 55b0eae9c0 feat(cli): BrowserChannel enum gains Brave and BraveBeta variants 05cc83d6f5 fix(config): PlaceholderExpander regex now matches parenthesized env var names e28fbc235e feat(browser): add BraveBinaryResolver as built-in hardcoded resolver 7bbc092565 docs(config): document browser.channels and browser.channel.* config block c028511b45 refactor(browser): drop BraveBinaryResolver in favor of config-driven approach afd6f6f72c docs(browser4-cli): refactor SKILL.md to decision-layer only 98bc80e9b4 feat(agentic): 智能体控制台 UI 优化与 Extension 浏览器通道展示 d931a5f228 feat(launcher): add a Windows tray launcher with an Inno Setup installer 5426bb805a feat(agent): lead the web console with intent and a model-written task title 67ab682ac7 fix(agent): harden auto-generated skill summaries against leaks and duplicates 539d0859de build(plugins): pin plugin versions independently of the repo version f7e3a33673 merge: origin/main → 4.17.x ed81cd55fe merge: origin/4.16.x → 4.17.x 820d9e96f4 feat(llm): sync default models to cc-switch 2026-11 catalog + reasoning fields 1efedae800 feat: browser binary resolver + agent web UX polish + workspace folder picker 01fe7030a9 feat(browser): unify browser resolver layer with config-driven channels 601dc51246 fix(session): unify DEFAULT-session profile mode across getOrCreateSession overloads 40cc197403 fix(session): unify DEFAULT-session profile mode across getOrCreateSession overloads 48c3d1cee7 docs: add external MCP agent browser selection guide e492b4ad13 Merge remote-tracking branch 'origin/main' into 4.17.x 337e9264a2 Auto-bump version to 4.16.14-SNAPSHOT 13ef76ef66 fix(cli): drop agent-supervise and agent-trace E2E scenario registrations 296a68991e fix(cli): mark agent-supervise and agent-trace E2E coverage excluded 79857287f0 fix(cli): deduplicate parse_env_assignment and correct intent_override semantics 60381ca94e Merge remote-tracking branch 'origin/main' into 4.17.x 5720b490d4 Merge remote-tracking branch 'origin/4.17.x' into 4.17.x bd01c11ea8 chore(deps): bump browser4-base from 4.11.32 to 4.11.34 8aceadb20d fix(cli): restore Editor struct, wire human output path, clean renderer 2802acf835 Merge origin/main into 4.17.x 1d67b27aad Merge origin/4.16.x into 4.17.x 5448875699 Merge origin/main into 4.17.x c800946522 move: Amazon category monitor examples from bin/example/ to examples/amazon-category-monitor/ 40c6e6274e fix(agent): close review findings in skill summary and intent toggle 0f2fa81b62 feat(agent): summarize successful runs into draft skills ed29c53cf4 feat(agent): show each next step's purpose, independently toggleable with the tool rows 7afe070652 feat(rest): index agent sessions by workspace and restore them in the console 92c65b1b58 feat(agent): run a task in place with 'agent run --workspace <dir>' eb7f8e2a52 fix(agent): redact secrets with a linear scan, not a recursive regex a6f8fd8bc6 feat(rest): add a guided web console for 'agent run -i' 59a6d5d1e6 docs(agent): state the goal channel's real boundary — the model has no route, an operator does ca2422f522 feat(agent): make every run a goal run — pin the goal, plan it, gate it, `/goal` a80abd9afe Merge branch '4.16.x' into 4.17.x f20ac5d265 chore(cli): store main.rs with LF and pin .gitattributes for Rust 1ac4806c87 docs(agent): point the remaining P2 supervision items at #653 7ec2f0a314 feat(cli): add 'agent trace' - read a run's full audit trail by task id (#652) 6ee3f16f33 feat(agent): redact the prompt dump per message and serve it (#652) edf6524313 feat(rest): read a task's full run trace by its task id (#652) fc088d75a2 feat(agent): redact the run trace on write and age it out (#652) 3e389aacf8 feat(rest): push the step log over SSE with Last-Event-ID (#652) 89c2e31720 feat(agent): persist the step log so a run survives a backend restart (#652) 9fc3fcdcd4 feat(cli): add 'agent supervise' — one view judging a run (#652) 83d7c53f4a feat(agent): put permission approvals on the task's step stream (#652) 809a495210 feat(agent): keep the tail of tool output and correlate steering deliveries (#652) 3391e77138 test(e2e): cover the supervision surface through the mock backend (#652) 17b1ef843f feat(agent): export gate verdicts, repair rounds and progress to the step stream (#652) b8170345dc Bump version to v4.17.0 7f103350e2 Merge branch 4.16.x into 4.17.x 602179aee8 docs(engine): add the pluggable browser engine SPI design f89d161de7 Merge origin/main into 4.17.x 865179d35c Merge branch 'origin/4.17.x' into 4.17.x 5be031d3d3 Merge origin/main into 4.17.x d8ba309337 Merge branch 'main' into 4.17.x 7775afb3ac docs(skills): trim attach.md and browser-modes.md under the M6 500-line cap 9fdcebaefa feat(behavior): add ghostcursor humanizer and plugin provider discovery ece1fad95f fix(build): finish the 4.16.4 version sync and keep the module map honest d24cb26ea5 docs(testing): document the version-consistency pre-step in ci/nightly c3d0d77dd3 docs(mcp-tools): regenerate the tool reference after the optional-selector wheel f0b9b60bf9 fix(build): re-parent behavior modules to the root pom at the current version 4e24748e85 Merge branch '4.16.x' into main 3331bae931 Merge origin/4.16.x into 4.17.x 42f19c482d Merge origin/main into 4.17.x 5948d1dc34 fix(cli): allow batch under b4.run without an explicit --server override 06ab113055 fix(cli): only use WMI backend spawn under tree-killing shell hosts 39ab471ac7 ci: replace retired macos-14 runner with macos-latest 5beeed6127 ci(pr): compile the Rust CLI on Linux in the PR gate 5bfbfd0745 fix(cli): drop the Windows creation-flag block from the non-Windows branch 48d241afe1 fix(cli): sync the backend-survival fix from 4.16.x to main (#632) db2f554211 fix(test): make ego binary fixture executable so resolveBinaryOrNull honours it e4f2a06cb0 fix(nightly): restore per-tab network observers and sync module map a7c2e7817e fix(ci): stop reporting skill-doc drift as a PowerShell test failure 70723b14b2 fix(tests-production): render a real help page and quiet AI analysis output 093786641b refactor(browser): extract stealth and interaction humanization into replaceable modules
```

## Reproduce

`ash
# View all failed logs
gh run view 46331656152 --log-failed

# View the run in browser
gh run view 46331656152 --web
`

## Error Diagnostics

## Error Details

══ block 1 ══
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8252700Z  * [new branch]            fix/headless-stealth-consistency -> origin/fix/headless-stealth-consistency
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8253437Z  * [new branch]            fix/isolation-no-work-loss -> origin/fix/isolation-no-work-loss
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8254133Z  * [new branch]            fix/nightly-cli-e2e-failures -> origin/fix/nightly-cli-e2e-failures
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8254837Z  * [new branch]            fix/ps1-m6-crawl-cap    -> origin/fix/ps1-m6-crawl-cap
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8255622Z  * [new branch]            fix/smoke-paths-and-storage-state-test -> origin/fix/smoke-paths-and-storage-state-test
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8256575Z  * [new branch]            fix/stealth-pointer-jitter-and-page-hygiene -> origin/fix/stealth-pointer-jitter-and-page-hygiene

══ block 2 ══
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8276002Z  * [new branch]            worktree-experience-workflow -> origin/worktree-experience-workflow
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8276801Z  * [new branch]            worktree-fingerprint-loader-tests -> origin/worktree-fingerprint-loader-tests
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8277597Z  * [new branch]            worktree-fix-7-e2e-test-failures -> origin/worktree-fix-7-e2e-test-failures
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8278614Z  * [new branch]            worktree-fix-all-plugin-issues -> origin/worktree-fix-all-plugin-issues
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8279839Z  * [new branch]            worktree-fix-build-ps51 -> origin/worktree-fix-build-ps51
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8280978Z  * [new branch]            worktree-fix-chat-e2e-coverage -> origin/worktree-fix-chat-e2e-coverage

══ block 3 ══
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8288252Z  * [new branch]            worktree-fix-daily-maintenance-workflow -> origin/worktree-fix-daily-maintenance-workflow
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8289103Z  * [new branch]            worktree-fix-dsh-ps1-resolution -> origin/worktree-fix-dsh-ps1-resolution
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8289854Z  * [new branch]            worktree-fix-e2e-test-failures -> origin/worktree-fix-e2e-test-failures
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8290609Z  * [new branch]            worktree-fix-edit-file-in-editor -> origin/worktree-fix-edit-file-in-editor
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8291747Z  * [new branch]            worktree-fix-editor-startprocess -> origin/worktree-fix-editor-startprocess
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8292890Z  * [new branch]            worktree-fix-goto-enter-runs -> origin/worktree-fix-goto-enter-runs

══ block 4 ══
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8317373Z  * [new branch]            worktree-merge-3-prs-to-412 -> origin/worktree-merge-3-prs-to-412
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8318105Z  * [new branch]            worktree-merge-prs-ci-threshold -> origin/worktree-merge-prs-ci-threshold
Build core artifacts and Docker image	Checkout repository	2026-11-30T00:54:53.8318959Z  * [new branch]            worktree-monitor-workflow-failure-handler -> origin/worktree

... (truncated — run gh run view 46331656152 --log-failed for full logs)

## Instructions

1. **Categorize the failure:** Is it a test assertion change, a real regression, or an
   infrastructure/flake issue? Check the release changelog above to see what code changed.
2. **If tests need updating** (assertion format changed, output text changed):
   - Update the test assertions to match the new expected output
   - Check cli/browser4-cli/tests/e2e/scenarios/ for Rust E2E tests
   - Look at the recent commits for patterns in how test assertions are structured
3. **If it is a real regression:**
   - Identify the root cause from the error diagnostics
   - Trace the code path using the repository structure
   - Apply the minimal fix
4. **If it is a flaky test** (same test fails sporadically across runs):
   - Do NOT delete or skip the test
   - Add retry logic or fix the race condition
   - Check CLAUDE.md "Known CDP pitfalls" for common causes
5. **Verify:** Run the relevant test suite locally or examine the CI output for
   the specific test that failed. Make sure your change would resolve it.
6. **Commit:** Use a conventional-commit message, e.g.:
   `fix(test): update test assertions for changed CLI output`
