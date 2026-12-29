Title: Fix release.yml failure for tag v4.17.10
Description: The release.yml workflow run 52264592032 (tag v4.17.10) failed. Investigate the root cause, apply a fix, verify with tests, and commit.
Prompt: The workflow $WorkflowName (run 52264592032) for tag $Tag failed in CI.

## Context

- **Workflow:** release.yml
- **Tag:** v4.17.10
- **Run ID:** 52264592032
- **Run URL:** https://github.com/platonai/Browser4/actions/runs/52264592032


## Failed Jobs

- **Build runtime bundle (macOS ARM64)** (job ID: 161641947973)
- **Build macOS** (job ID: 161626588087)

## Release Changelog

```text
Commits since v4.17.9:
0ab7a649f9 docs(skills): drop the stale seed-only advisory note to stay inside the crawl.md line budget 26cd1ccd5f fix(coding): sync ModuleMap dependents for the lightpanda test-classpath dependency 966de7ccd6 docs(moli): publish Moli upstream issues and open questions 6f98c689c7 docs(skills): stop claiming lightpanda has no AX tree or refs 9aa6fe741f revert(browser): roll back selector hardening until browser4-base 4.11.37 is published 47fba309bd Merge branch '4.17.x' into main 1cade72a22 docs(moli): archive the 12-27 discovery runs and fix the plan's cross-arm numbers 53710d8362 docs(moli): CrawlParallelTabsTest passes on the moli channel 44df5704d2 docs(moli): replace the stale throughput conclusions and the retired concurrency cap eeb27ddba1 docs(moli): put the pacing caveat at the top of every moli/swarm throughput doc 5cfb1421d9 docs(moli): carry the 2026-12-27 re-measurement into the moli design docs d9b7a46f30 docs(moli): correct the profile/tab semantics and add the measured shape trade-off 3967351abb docs(copilot): correct the L3/E conclusions and flag the pre-fix sections 3a82600999 docs(copilot): record the submit-pacing defect and the fair four-arm concurrency data 1d14c81760 docs(moli): describe how tabs share one profile, not a flag moli does not have b262a84c3a fix(cli): register a swarm submission batch in one registry write 59fddce921 docs(copilot): fix the lightpanda throughput direction and record the D-tier and vi findings 59404aa098 fix(release): strip the snapshot suffix before building stable runtime bundles (#684) d32aab335c test(perf): add per-page stage timing and record non-Chromium baselines ce95033503 docs(driver-specs): describe the validated unique-selector behaviour of generateLocator ac12327264 fix(mock-site): restore placeholder.png and wait for images before the screenshot step 47bd1e92f5 docs(cli): document that goto returns before slow images and fonts finish 111f29d77e docs(copilot): record the P2 reruns, the WSL reap fix and the N=1248 capacity probes 0a8f3598fd test(harness): probe large tab batches over one root connection and fix moli -Targets parsing 28f3d78635 fix(rest-tests): pass open_session capabilities nested in CaptureIgnoreDomFeaturesE2ETest 2c7c4ac649 test(protocol): cover a control RPC completing under browser-manager monitor contention 40dfd52443 fix(lightpanda): reap the WSL engine when a browser closes or the JVM exits d4e08cf2b6 test(harness): attribute Chrome RSS by creation time, record P2-P5 round results c97d07e5b7 fix(navigation): stop waiting for slow sub-resources before reporting a page ready 45aaa694e8 fix(protocol): prevent single-socket control RPC hanging on concurrent swarm startup 3c1e02fe06 docs: add reviewed next-round non-chromium comparison test plan 8208394e71 test(harness): add E-tier CPU/MockSite sampling and -Site custom mode 0ff0341cc6 test(harness): fix fair RSS sampling/aggregation and record build provenance 8f29cdd53d test(real-world-scenarios): exclude llm-status and llm-use from command coverage 74fb8061e9 fix(browser): harden selector resolution and interaction guards eb685fb804 test(lightpanda): record the fair 3-round metrics and fix memory totals a157e7d388 docs(lightpanda): record snapshot, upload, iframe and dialog behavior 53b3c5c488 test(lightpanda): add the stage comparison, throughput and fair harness 42e0eea407 fix(lightpanda): keep the shared CDP socket usable and adapt WSL/DOM quirks b144055439 Bump version to v4.17.10
```

## Reproduce

`ash
# View all failed logs
gh run view 52264592032 --log-failed

# View the run in browser
gh run view 52264592032 --web
`

## Error Diagnostics

## Error Details

══ block 1 ══
(No failed logs available — use gh run view 52264592032 --web to inspect the run)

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
