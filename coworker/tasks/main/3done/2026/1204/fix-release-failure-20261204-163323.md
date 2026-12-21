Title: Fix release.yml failure for tag v4.17.4
Description: The release.yml workflow run 47363876119 (tag v4.17.4) failed. Investigate the root cause, apply a fix, verify with tests, and commit.
Prompt: The workflow $WorkflowName (run 47363876119) for tag $Tag failed in CI.

## Context

- **Workflow:** release.yml
- **Tag:** v4.17.4
- **Run ID:** 47363876119
- **Run URL:** https://github.com/platonai/Browser4/actions/runs/47363876119


## Failed Jobs

- **Smoke test (Windows x64)** (job ID: 145181482459)
- **Smoke test (macOS ARM64)** (job ID: 145181482483)
- **Build Windows installer** (job ID: 145181483965)

## Release Changelog

```text
Commits since v4.17.3:
9053ca7740 docs(cli): document the zero-page attach decision and its --create-tab remedy 355c7e4381 feat(agent): lease browser resources, create a zero-page tab on request, cover tab self-heal (#15, #16, #18) 89fe136133 feat(agent): reuse without a browser refuses browser commands (#13) ef08572694 feat(agent): aggregate channel selections with agent channels (#12) be59a430dc test: execute the two tests JUnit was silently skipping b2ef77227c test: make the full JVM suite green after the gate changes 01ccc50ad2 fix(agent): forward task-level require-login and cover selectChannel e2e 301047c758 feat(login): probe config, per-host rate limit and CLI e2e 5894d2bcef fix(agent): scope the channel-selection gate to the run (#10) 8b823cdf50 test(agent): real-browser e2e for login verifier L0-L2 (#14) 903614a237 feat(agent): task-level require-login and strict gate (#11) daf5d0814c feat(agent): emit AUTH_UNVERIFIED for declared login requirements (#11) bb94e664bb feat(agent): add opt-in L2 probe to auth check (#14) 7ab9249d02 feat(agent): add read-only auth check L0/L1 (#14) 8c8bf4e9ea docs(agent): design login verification L0-L2 (#14) 0207562cd0 fix(cli): drop the P7 policy number from model-facing discover copy 6871801495 docs(agent): align discover help and remaining docs with 4.17.x fields a21be44d6d Merge origin/4.17.x into feat/agent-browser-channel-selection 20093186fc feat(agent): bound browser preflight and recover attached sessions 3a44f7604a fix(agent): remove the four slowdowns behind a 90-minute run b0dc37c19a feat(cli): deprecate the batch command; fix the release-notes examples 71efe9c941 fix(agentic): remove the b4.batch agent tool (#661) 6696fc2f63 chore(cli): sync CLI version to 4.17.4 7cf9e830de Bump version to v4.17.4 05908f1a2f docs(agent): 通道策略对齐与实施记录 032238404b feat(cli): discover 逐行 CDP/OWNERSHIP/SITE_AUTH 与打开页面 URL 3a3802923a feat(agent): 浏览器通道选择门禁与任务级决策记录
```

## Reproduce

`ash
# View all failed logs
gh run view 47363876119 --log-failed

# View the run in browser
gh run view 47363876119 --web
`

## Error Diagnostics

## Error Details

══ block 1 ══
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9474220Z # unreviewed runner-image browser upgrade.  Fall back to the
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9474679Z # preinstalled Chrome when the pinned build cannot be downloaded, so
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9475110Z # a download hiccup does not add a new failure mode.
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9475430Z CHROME_VERSION="155.0.8059.40"
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9475746Z CHROME_ZIP="$RUNNER_TEMP/chrome-for-testing.zip"
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9476160Z CHROME_DIR="$RUNNER_TEMP/chrome-for-testing"

══ block 2 ══
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9475746Z CHROME_ZIP="$RUNNER_TEMP/chrome-for-testing.zip"
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9476160Z CHROME_DIR="$RUNNER_TEMP/chrome-for-testing"
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9476498Z if curl -fsSL --retry 3 --retry-connrefused \
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9477078Z     "https://storage.googleapis.com/chrome-for-testing-public/${CHROME_VERSION}/win64/chrome-win64.zip" \
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9477615Z     -o "$CHROME_ZIP"; then
Smoke test (Windows x64)	Install Chrome for Testing (Windows)	2026-12-04T16:12:22.9477962Z   # Pass the paths as argv so MSYS2 converts them for the native

══ block 3 ══
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.7538765Z ##[group]Run if ! command -v rustup &>/dev/null; then
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.7539168Z if ! command -v rustup &>/dev/null; then
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.7539933Z   curl --proto '=https' --tlsv1.2 --retry 10 --retry-connrefused --location --silent --show-error --fail https://win.rustup.rs/x86_64 --output 'D:\a\_temp\rustup-init.exe'
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.7540821Z   'D:\a\_temp\rustup-init.exe' --default-toolchain none --no-modify-path -y
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.7541270Z   echo "$CARGO_HOME\bin" >> $GITHUB_PATH
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.7541553Z fi

══ block 4 ══
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.8416675Z     status=$?
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.8416868Z   fi
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.8417145Z   if [[ $attempt == 5 ]] || ! grep -Fq 'checksum failed for ' "$log" \
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.8417689Z       || ! grep -Fq 'this is likely due to an ongoing update of the official release server' "$log"; then
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.8418275Z     exit "$status"
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:29.8418483Z   fi

══ block 5 ══
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:35.1157894Z ##[end-action id=__dtolnay_rust-toolchain.__run_8;outcome=success;conclusion=success;duration_ms=192]
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:35.1161860Z ##[start-action display=Work around spurious network errors in curl 8.0;id=__dtolnay_rust-toolchain.__run_9]
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:35.1301175Z ##[group]Run # https://rust-lang.zulipchat.com/#narrow/stream/246057-t-cargo/topic/timeout.20investigation
Smoke test (Windows x64)	Setup Rust toolchain	2026-12-04T16:12:35.1302102Z # https://rust-lang.zulipchat.com/#narrow/str

... (truncated — run gh run view 47363876119 --log-failed for full logs)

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
