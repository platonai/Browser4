Title: Fix release.yml failure for tag v4.17.3
Description: The release.yml workflow run 47034363298 (tag v4.17.3) failed. Investigate the root cause, apply a fix, verify with tests, and commit.
Prompt: The workflow $WorkflowName (run 47034363298) for tag $Tag failed in CI.

## Context

- **Workflow:** release.yml
- **Tag:** v4.17.3
- **Run ID:** 47034363298
- **Run URL:** https://github.com/platonai/Browser4/actions/runs/47034363298


## Failed Jobs

- **Build core artifacts and Docker image** (job ID: 144006896742)

## Release Changelog

```text
Commits since v4.17.2:
83d18e3a87 chore(cli): sync CLI version to 4.17.3 083c46b474 Bump version to v4.17.3 da0b08c8b7 chore(git): ignore Trae HTML share packages 7566f6b900 feat(agent-console): 设置只留三项，执行过程固定为意图优先视图 977935e0d1 feat(showcase): lead the hero with 'every case is a plain-language prompt' 00e31559ff feat(showcase): read full case prompts in a modal dialog fe5ddb5856 docs(skill): stop implying the backend is meant to be reaped per command 9b68dae8da fix(test): repair CLI unit tests broken by newer behavior 519855a33b fix(test): unpin the host version in plugin version tests 494e25ee56 fix(test): keep the mock-site application out of REST test contexts 12e6191001 docs: clarify Web UI availability in SKILL.md Installation section 8dd851d4ad docs: add Web UI URL to Installation section in SKILL.md e7abacf448 docs: remove bootstrap script and prerequisites from SKILL.md Installation section
```

## Reproduce

`ash
# View all failed logs
gh run view 47034363298 --log-failed

# View the run in browser
gh run view 47034363298 --web
`

## Error Diagnostics

## Error Details

══ block 1 ══
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8275291Z  * [new branch]            fix/headless-stealth-consistency -> origin/fix/headless-stealth-consistency
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8275740Z  * [new branch]            fix/isolation-no-work-loss -> origin/fix/isolation-no-work-loss
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8276152Z  * [new branch]            fix/nightly-cli-e2e-failures -> origin/fix/nightly-cli-e2e-failures
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8276521Z  * [new branch]            fix/ps1-m6-crawl-cap    -> origin/fix/ps1-m6-crawl-cap
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8277045Z  * [new branch]            fix/smoke-paths-and-storage-state-test -> origin/fix/smoke-paths-and-storage-state-test
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8277580Z  * [new branch]            fix/stealth-pointer-jitter-and-page-hygiene -> origin/fix/stealth-pointer-jitter-and-page-hygiene

══ block 2 ══
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8288583Z  * [new branch]            worktree-experience-workflow -> origin/worktree-experience-workflow
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8289018Z  * [new branch]            worktree-fingerprint-loader-tests -> origin/worktree-fingerprint-loader-tests
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8289453Z  * [new branch]            worktree-fix-7-e2e-test-failures -> origin/worktree-fix-7-e2e-test-failures
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8289874Z  * [new branch]            worktree-fix-all-plugin-issues -> origin/worktree-fix-all-plugin-issues
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8290262Z  * [new branch]            worktree-fix-build-ps51 -> origin/worktree-fix-build-ps51
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8290645Z  * [new branch]            worktree-fix-chat-e2e-coverage -> origin/worktree-fix-chat-e2e-coverage

══ block 3 ══
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8293462Z  * [new branch]            worktree-fix-daily-maintenance-workflow -> origin/worktree-fix-daily-maintenance-workflow
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8293926Z  * [new branch]            worktree-fix-dsh-ps1-resolution -> origin/worktree-fix-dsh-ps1-resolution
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8294342Z  * [new branch]            worktree-fix-e2e-test-failures -> origin/worktree-fix-e2e-test-failures
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8294764Z  * [new branch]            worktree-fix-edit-file-in-editor -> origin/worktree-fix-edit-file-in-editor
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8295205Z  * [new branch]            worktree-fix-editor-startprocess -> origin/worktree-fix-editor-startprocess
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8295616Z  * [new branch]            worktree-fix-goto-enter-runs -> origin/worktree-fix-goto-enter-runs

══ block 4 ══
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8309375Z  * [new branch]            worktree-merge-3-prs-to-412 -> origin/worktree-merge-3-prs-to-412
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8309800Z  * [new branch]            worktree-merge-prs-ci-threshold -> origin/worktree-merge-prs-ci-threshold
Build core artifacts and Docker image	Checkout repository	2026-12-03T04:19:50.8310301Z  * [new branch]            worktree-monitor-workflow-failure-handler -> origin/worktree

... (truncated — run gh run view 47034363298 --log-failed for full logs)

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
