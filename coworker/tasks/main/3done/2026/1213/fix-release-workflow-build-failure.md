Title: Fix release.yml failure for tag v4.17.7
Description: The release.yml workflow run 49100664079 (tag v4.17.7) failed. Investigate the root cause, apply a fix, verify with tests, and commit.
Prompt: The workflow $WorkflowName (run 49100664079) for tag $Tag failed in CI.

## Context

- **Workflow:** release.yml
- **Tag:** v4.17.7
- **Run ID:** 49100664079
- **Run URL:** https://github.com/platonai/Browser4/actions/runs/49100664079


## Failed Jobs

- **Build core artifacts and Docker image** (job ID: 151037849758)

## Release Changelog

```text
Commits since v4.17.6:
36d5a2d4f7 docs(browser4-cli): trim the attach and crawl references under the 500-line target bfd39fba37 test(swarm): cover task store, config wiring and controller error paths 9557f8970c fix(crawl): let a round settle its in-flight pages before reporting them lost 0aa4124881 ci(nightly): stop labelling finished stages as still running 2ab5800f36 ci(nightly): report measured per-stage durations after the run 3b0c92654b feat(crawl): expose waitAfterLoad and clickBeforeCapture as public API options 7fe32b54bb feat(attach): drive browser-only CDP providers over one socket adc5bdaede chore: ignore crawl deliverables and page archives left in the repo root 9f84e83518 feat(crawl): carry load options as fields and keep the normalized identity 921f1cd647 build(plugins): version first-party plugins with the project 9794340bf7 docs(release): record the locked-plugin incidents and trim the crawl reference e2dd8e4a1b feat(crawl): opt-in post-load waits and pre-capture click e3ffd3bd29 docs(agents): prefer test-scraping-sites.md sites for tests and examples bc4c2bbec7 docs(comparison): move moli vs Chrome fair run to 03:00 slot 479a744afb chore: ignore rest-tests knowledge store and agent-console screenshots 4d027297c5 ci(permission-e2e): run A22 (POSIX CRLF) on ubuntu-latest 7e45fb47bd feat(coding-shell): harden script-file encoding and interpreter paths b1ebb7c7b4 feat(coding-shell): write and run a script file in one call e6859c1972 test(moli): record capability probes and add a Chrome comparison harness acd898c003 fix(coding-shell): make script files survive BOM, CRLF and OEM decoding e2589fd97f fix(agent-console): start a new session when the URL carries none ed2c0d77bc docs(showcase): drop stale case-count comment 5affb10557 Merge remote-tracking branch 'origin/4.17.x' into 4.17.x 93e447aefc docs(browser): position lightpanda and moli as lightweight crawl engines 0f22f32143 Merge branch 'fix/showcase-asin-b0chwrxh8b' into 4.17.x 6bf5f4194d Merge branch 'fix/showcase-powercss-guardian' into 4.17.x 3e4f210ac8 fix(version): sync the PDK BOM pin in the auto bump 9e6bc10dd9 chore(release): add the v4.17.7 winget manifest 9cf7a21a1d Auto-bump version to 4.17.7-SNAPSHOT 187474faa3 fix(showcase): use a layout condition that matches on the main-column case fa8bac6d3a ci(showcase): run the showcase ASIN guard when showcase files change 806487b1a0 chore(showcase): guard against dead / hardcoded ASINs in showcase cases 76435616ff fix(showcase): make ASIN-based cases self-healing instead of pinning one ASIN fc0e3aee3f fix(showcase): replace nonexistent ASIN B0D1XNGKWE with B0CHWRXH8B
```

## Reproduce

`ash
# View all failed logs
gh run view 49100664079 --log-failed

# View the run in browser
gh run view 49100664079 --web
`

## Error Diagnostics

## Error Details

══ block 1 ══
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1852947Z  * [new branch]            fix/headless-stealth-consistency -> origin/fix/headless-stealth-consistency
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1853850Z  * [new branch]            fix/isolation-no-work-loss -> origin/fix/isolation-no-work-loss
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1854488Z  * [new branch]            fix/nightly-cli-e2e-failures -> origin/fix/nightly-cli-e2e-failures
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1855058Z  * [new branch]            fix/ps1-m6-crawl-cap    -> origin/fix/ps1-m6-crawl-cap
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1855647Z  * [new branch]            fix/showcase-asin-b0chwrxh8b -> origin/fix/showcase-asin-b0chwrxh8b
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1856346Z  * [new branch]            fix/showcase-powercss-guardian -> origin/fix/showcase-powercss-guardian

══ block 2 ══
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1875954Z  * [new branch]            worktree-experience-workflow -> origin/worktree-experience-workflow
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1877066Z  * [new branch]            worktree-fingerprint-loader-tests -> origin/worktree-fingerprint-loader-tests
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1877772Z  * [new branch]            worktree-fix-7-e2e-test-failures -> origin/worktree-fix-7-e2e-test-failures
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1878403Z  * [new branch]            worktree-fix-all-plugin-issues -> origin/worktree-fix-all-plugin-issues
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1878988Z  * [new branch]            worktree-fix-build-ps51 -> origin/worktree-fix-build-ps51
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1879584Z  * [new branch]            worktree-fix-chat-e2e-coverage -> origin/worktree-fix-chat-e2e-coverage

══ block 3 ══
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1884184Z  * [new branch]            worktree-fix-daily-maintenance-workflow -> origin/worktree-fix-daily-maintenance-workflow
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1885023Z  * [new branch]            worktree-fix-dsh-ps1-resolution -> origin/worktree-fix-dsh-ps1-resolution
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1885770Z  * [new branch]            worktree-fix-e2e-test-failures -> origin/worktree-fix-e2e-test-failures
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1886659Z  * [new branch]            worktree-fix-edit-file-in-editor -> origin/worktree-fix-edit-file-in-editor
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1887328Z  * [new branch]            worktree-fix-editor-startprocess -> origin/worktree-fix-editor-startprocess
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1887991Z  * [new branch]            worktree-fix-goto-enter-runs -> origin/worktree-fix-goto-enter-runs

══ block 4 ══
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1908937Z  * [new branch]            worktree-merge-3-prs-to-412 -> origin/worktree-merge-3-prs-to-412
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1909383Z  * [new branch]            worktree-merge-prs-ci-threshold -> origin/worktree-merge-prs-ci-threshold
Build core artifacts and Docker image	Checkout repository	2026-12-13T10:53:39.1909931Z  * [new branch]            worktree-monitor-workflow-failure-handler -> origin/worktree-monitor-workflow-failure-handler
Build core a

... (truncated — run gh run view 49100664079 --log-failed for full logs)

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
