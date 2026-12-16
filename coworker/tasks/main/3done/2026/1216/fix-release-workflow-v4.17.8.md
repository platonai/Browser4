Title: Fix release.yml failure for tag v4.17.8
Description: The release.yml workflow run 49743577962 (tag v4.17.8) failed. Investigate the root cause, apply a fix, verify with tests, and commit.
Prompt: The workflow $WorkflowName (run 49743577962) for tag $Tag failed in CI.

## Context

- **Workflow:** release.yml
- **Tag:** v4.17.8
- **Run ID:** 49743577962
- **Run URL:** https://github.com/platonai/Browser4/actions/runs/49743577962


## Failed Jobs

- **Publish GitHub release** (job ID: 153266420420)

## Release Changelog

```text
Commits since v4.17.7:
0b5760454b feat(showcase): add 12 industry demo categories 05a8a1bc40 fix(agent): close an overflowed round in place instead of stacking digests 39254aed20 fix(agent): carry the round conversation and loop services across outer rounds 66b3460b77 Bump version to v4.17.8 35e41efa0e ci(build): retry transient Maven failures in the build action
```

## Reproduce

`ash
# View all failed logs
gh run view 49743577962 --log-failed

# View the run in browser
gh run view 49743577962 --web
`

## Error Diagnostics

## Error Details

══ block 1 ══
Publish GitHub release	Verify release assets	2026-12-16T08:20:59.3793136Z # The installer is optional per the job gate, but when the job ran the
Publish GitHub release	Verify release assets	2026-12-16T08:20:59.3793750Z # artifact must be here — a silently missing installer is worse than a
Publish GitHub release	Verify release assets	2026-12-16T08:20:59.3794232Z # failed release.
Publish GitHub release	Verify release assets	2026-12-16T08:20:59.3794610Z if [ "success" = "success" ]; then
Publish GitHub release	Verify release assets	2026-12-16T08:20:59.3795221Z   INSTALLER_COUNT=$(find release-assets -maxdepth 1 -type f -name 'Browser4-Setup-*.exe' | wc -l)
Publish GitHub release	Verify release assets	2026-12-16T08:20:59.3795849Z   if [ "$INSTALLER_COUNT" -lt 1 ]; then

══ block 2 ══
Publish GitHub release	Reconcile release assets	2026-12-16T08:21:23.3917998Z 
Publish GitHub release	Reconcile release assets	2026-12-16T08:21:23.3918302Z if [ "success" != "success" ]; then
Publish GitHub release	Reconcile release assets	2026-12-16T08:21:23.3919000Z   echo "::warning::Create or update GitHub Release reported a failure; re-uploading whatever the release is missing"
Publish GitHub release	Reconcile release assets	2026-12-16T08:21:23.3920051Z fi
Publish GitHub release	Reconcile release assets	2026-12-16T08:21:23.3920557Z 
Publish GitHub release	Reconcile release assets	2026-12-16T08:21:23.3921455Z printf '%s\n' "$RELEASE_ASSET_MANIFEST" > "$RUNNER_TEMP/release-asset-manifest.txt"

══ block 3 ══
Publish GitHub release	Sync to Aliyun OSS CDN	2026-12-16T08:21:46.5904979Z run 49752435572: status=in_progress (15s elapsed, 3885s left)
Publish GitHub release	Sync to Aliyun OSS CDN	2026-12-16T08:22:17.9175833Z run 49752435572: status=completed (47s elapsed, 3853s left)
Publish GitHub release	Sync to Aliyun OSS CDN	2026-12-16T08:22:17.9199953Z ##[error]sync-to-oss.yml run 49752435572 concluded 'failure' -- the OSS CDN may still serve an older release.
Publish GitHub release	Sync to Aliyun OSS CDN	2026-12-16T08:22:17.9208880Z ##[error]Run URL: https://github.com/platonai/Browser4/actions/runs/49752435572
Publish GitHub release	Sync to Aliyun OSS CDN	2026-12-16T08:22:17.9211283Z ##[error]Re-check it, then re-trigger with: gh workflow run sync-to-oss.yml -f tag_name=v4.17.8
Publish GitHub release	Sync to Aliyun OSS CDN	2026-12-16T08:22:17.9214053Z ##[error]Process completed with exit code 1.

══ block 4 ══
Publish GitHub release	Sync to Aliyun OSS CDN	2026-12-16T08:22:17.9208880Z ##[error]Run URL: https://github.com/platonai/Browser4/actions/runs/49752435572
Publish GitHub release	Sync to Aliyun OSS CDN	2026-12-16T08:22:17.9211283Z ##[error]Re-check it, then re-trigger with: gh workflow run sync-to-oss.yml -f tag_name=v4.17.8
Publish GitHub release	Sync to Aliyun OSS CDN	2026-12-16T08:22:17.9214053Z ##[error]Process completed with exit code 1.
Publish GitHub release	Post Checkout repository	﻿2026-12-16T08:22:17.9325707Z Post job cleanup.
Publish GitHub release	Post Checkout repository	2026-12-16T08:22:18.0198383Z [command]/usr/bin/git version
Publish GitHub release	Post Checkout repository	2026-12-16T08:22:18.0246829Z git version 2.56.1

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
