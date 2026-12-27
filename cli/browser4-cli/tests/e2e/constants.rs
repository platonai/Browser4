use std::time::Duration;

pub const BROWSER_PROFILE_MODE: &str = "SEQUENTIAL";

pub const OPEN_PROFILE_MODE_ARG: &str = "--profile-mode=SEQUENTIAL";

pub const OPEN_INTERACT_LEVEL_ARG: &str = "--interact-level=FASTEST";

pub const USE_MAVEN_STARTUP_FLAG: &str = "--use-maven-startup";

pub const INTERACTIVE_PATH: &str = "/interactive";

pub const OTHER_PATH: &str = "/other";

pub const FORM_PATH: &str = "/form";

pub const MOUSE_PATH: &str = "/mouse";

pub const KEYBOARD_PATH: &str = "/keyboard";

pub const DRAG_PATH: &str = "/drag-test";

/// Selector-accuracy fixture: duplicate cards/buttons/inputs, stable anchors vs
/// dynamic ids/utility classes, CSS-escaped id/class values, pseudo-classes, an
/// occluded and a pointer-events:none target, a drag list, an async button, a
/// shadow-root button and an iframe.
pub const SELECTOR_PATH: &str = "/selector-accuracy";

/// Same-origin frame embedded by the selector-accuracy fixture.
pub const SELECTOR_FRAME_PATH: &str = "/selector-frame.html";

/// Dynamic-page fixture: virtualized list re-render, auto-advancing carousel and
/// lazy-mounted content.
pub const SELECTOR_DYNAMIC_PATH: &str = "/selector-dynamic";

pub const NETWORK_PATH: &str = "/network";

/// Download fixture page (link to a `Content-Disposition: attachment` file).
pub const DOWNLOAD_PATH: &str = "/download";

/// Frame-switch fixture: a page embedding named same-origin iframes
/// (payment form, secondary frame, and a nested frame host).
pub const FRAME_PATH: &str = "/frame-switch";

/// Cross-origin frame fixture: a page embedding an iframe served from a
/// different host (localhost vs 127.0.0.1), i.e. a cross-origin / out-of-process
/// frame that the driver can list and select but cannot operate inside.
pub const FRAME_CROSS_PATH: &str = "/frame-cross";

/// Payment form iframe content (served inside FRAME_PATH via a relative src).
pub const FRAME_PAY_PATH: &str = "/frame-pay.html";

/// Secondary iframe content (served inside FRAME_PATH via a relative src).
pub const FRAME_OTHER_PATH: &str = "/frame-other.html";

/// Nested-frame host content: hosts another iframe.
pub const FRAME_NESTED_PATH: &str = "/frame-nested.html";

/// Innermost iframe content (served inside FRAME_NESTED_PATH).
pub const FRAME_INNER_PATH: &str = "/frame-inner.html";

/// The downloadable file served by the fixture server (attachment download).
pub const DOWNLOAD_FILE_PATH: &str = "/files/download-me.txt";

/// Content of the downloadable fixture file.
pub const DOWNLOAD_FILE_CONTENT: &str = "browser4 download fixture payload\n";

/// 200 JSON endpoint served by the fixture server (fetched by the network fixture).
pub const NETWORK_OK_ENDPOINT: &str = "/api/network-endpoint-ok.json";

/// Not served by the fixture server — resolves to a 404 (fetched by the network fixture).
pub const NETWORK_MISSING_ENDPOINT: &str = "/api/network-endpoint-missing.json";

/// The console serialization probe page: it logs objects carrying getters and a Proxy prototype, so
/// a remote client that serializes console arguments becomes observable to the page.
pub const CONSOLE_PROBE_PATH: &str = "/console-probe";

pub const CONSOLE_PROBE_TITLE: &str = "Browser4 CLI Console Probe Fixture";

/// The device-metrics probe page: it declares `width=device-width`, so an emulation
/// override with `mobile: true` resolves the layout viewport to the emulated width
/// instead of Chrome's 980px mobile default, and `b4Metrics.read()` reports
/// `<innerWidth>x<innerHeight>@<dpr>` for whatever override is active.
pub const EMULATION_PATH: &str = "/emulation";

pub const EMULATION_TITLE: &str = "Browser4 CLI Emulation Fixture";

pub const INTERACTIVE_TITLE: &str = "Browser4 CLI Interactive Fixture";

pub const OTHER_TITLE: &str = "Browser4 CLI Other Fixture";

pub const FORM_TITLE: &str = "Browser4 CLI Form Fixture";

pub const MOUSE_TITLE: &str = "Browser4 CLI Mouse Fixture";

pub const KEYBOARD_TITLE: &str = "Browser4 CLI Keyboard Fixture";

pub const ROOT_SEARCH_START_DIR_ENV: &str = "BROWSER4_CLI_INVOKE_DIR";

pub const USE_MAVEN_STARTUP_ENV: &str = "BROWSER4_E2E_USE_MAVEN_STARTUP";

pub const FORCE_REMOTE_BUNDLE_ENV: &str = "BROWSER4_E2E_FORCE_REMOTE_BUNDLE";

pub const FORCE_REMOTE_BUNDLE_CLI_ENV: &str = "BROWSER4_CLI_FORCE_REMOTE_BUNDLE";

/// Set in the CLI process by `--force-rebuild-bundle`; `daemon.rs` rebuilds the local runtime
/// bundle (Maven + jlink) instead of reusing the one on disk.  The harness itself cannot rebuild
/// the backend an already-running daemon serves, so this is the only lever that guarantees the
/// scenarios exercise the checked-out sources.
pub const FORCE_REBUILD_BUNDLE_CLI_ENV: &str = "BROWSER4_CLI_FORCE_REBUILD_BUNDLE";

pub const LAST_FAILED_SCENARIOS_FILE: &str = "last-failed-scenarios.json";

pub const INTERACTIVE_FIXTURE_FILE: &str = "mcp-tool-controller-interactive-fixture.html";

pub const OTHER_FIXTURE_FILE: &str = "mcp-tool-controller-other-fixture.html";

pub const FORM_FIXTURE_FILE: &str = "mcp-tool-controller-form-fixture.html";

pub const MOUSE_FIXTURE_FILE: &str = "mcp-tool-controller-mouse-fixture.html";

pub const KEYBOARD_FIXTURE_FILE: &str = "mcp-tool-controller-keyboard-fixture.html";

pub const DRAG_FIXTURE_FILE: &str = "drag-test.html";

pub const SELECTOR_FIXTURE_FILE: &str = "selector-accuracy.html";

pub const SELECTOR_FRAME_FIXTURE_FILE: &str = "selector-frame.html";

pub const SELECTOR_DYNAMIC_FIXTURE_FILE: &str = "selector-dynamic.html";

pub const NETWORK_FIXTURE_FILE: &str = "network-fixture.html";

pub const DOWNLOAD_FIXTURE_FILE: &str = "download-test.html";

pub const FRAME_FIXTURE_FILE: &str = "frame-switch.html";

pub const FRAME_PAY_FIXTURE_FILE: &str = "frame-pay.html";

pub const FRAME_OTHER_FIXTURE_FILE: &str = "frame-other.html";

pub const FRAME_NESTED_FIXTURE_FILE: &str = "frame-nested.html";

pub const FRAME_INNER_FIXTURE_FILE: &str = "frame-inner.html";

pub const CONSOLE_PROBE_FIXTURE_FILE: &str = "console-probe-fixture.html";

pub const EMULATION_FIXTURE_FILE: &str = "emulation-fixture.html";

/// Fixture for the `formats` layer: a page with a real article body, navigation
/// noise, a table, three repeated cards carrying `data-*` attributes, an image
/// without `alt`, and internal + external links. It exists because
/// `https://example.com` proves the pipeline but exercises almost none of it —
/// see the comment at the top of the file for what each element is for.
pub const FORMATS_FIXTURE_FILE: &str = "formats-fixture.html";

pub const FORMATS_PATH: &str = "/formats";

/// Experience-replay fixture: a real page whose flow only completes when the
/// selectors recorded by `experience save --facts` are replayed.  The page
/// carries a disabled decoy input so positional guesses cannot drive it.
/// `?nonce=<value>` makes each run's expected query unique.
pub const EXPERIENCE_PATH: &str = "/experience";

pub const EXPERIENCE_TITLE: &str = "Browser4 CLI Experience Replay Fixture";

pub const EXPERIENCE_FIXTURE_FILE: &str = "experience-replay-fixture.html";

/// Input that must receive the expected query (see the fixture page).
pub const EXPERIENCE_SEARCH_BOX_SELECTOR: &str = "#search-box";

/// Disabled decoy input, deliberately the first input on the page.
pub const EXPERIENCE_DECOY_SELECTOR: &str = "#search-box-legacy";

/// Button that completes the flow (see the fixture page).
pub const EXPERIENCE_SEARCH_BUTTON_SELECTOR: &str = "#search-button";

/// Element whose text is the query the page expects for the current nonce.
pub const EXPERIENCE_EXPECTED_SELECTOR: &str = "#expected-query";

/// Element stamped with `ok:<nonce>` once the recorded flow was replayed.
pub const EXPERIENCE_REPLAY_OUTCOME_SELECTOR: &str = "#replay-outcome";

pub const MAX_EMPTY_READ_ATTEMPTS: u32 = 200; // 2 s with 10 ms sleep per attempt

pub const OUTPUT_COLLECTOR_DRAIN_TIMEOUT: Duration = Duration::from_secs(2);

/// Default number of failing scenarios the harness tolerates before the run
/// fails.  Overridable per run with `--max-failures=<count>`; CI gates that must
/// not hide damage pass `--max-failures=0`.
pub const MAX_ALLOWED_FAILED_SCENARIOS: usize = 5;

pub const COVERAGE_TEST_NAME: &str = "test_e2e_command_coverage";

pub const HELP_TEXT: &str = r#"browser4-cli e2e test runner

Usage: cargo test --test e2e -- [OPTIONS]

Scenario selection:
  --scenario=<name|pattern>, -s     Run only scenarios matching this name or
                                    glob pattern (* and ? wildcards)
  --scenario-from=<name>, -f        Run scenarios starting from the named one
  --scenario-limit=<count>, -n      Run at most <count> selected scenarios
  --failed                          Rerun scenarios that failed in the previous run
  --group=<name>, -g                Run only scenarios in the specified group
                                    (repeatable; e.g. --group=open --group=eval)
  --level=<SMOKE|BASIC|EXTENDED|ALL>, -L  Max scenario level (default: BASIC)
                                    SMOKE: critical-path only, sub-15-second gate

Scenario inclusion (disabled by default):
  --enable-all, -a                  Include scenarios excluded by default
                                    (batch-command, install/upgrade, etc.)
  --enable-stealth-scenario, -t     Include the stealth scenarios, which drive real
                                    bot-detection services over the public internet
                                    (takes minutes; also selectable with
                                    --group=stealth)
  --batch-only                      Run only excluded-by-default scenarios

Output control:
  --list, -l                        List all scenario names (dry run)
  --list-groups, -G                 List available groups with scenario counts
  --quiet, -q                       Only show pass/fail summary (no per-step timings)
  --verbose, -v                     Print extra diagnostic info for debugging

Execution:
  --fail-fast, -F                   Stop after the first failure
  --max-failures=<count>            Tolerate up to <count> failing scenarios
                                    before the run fails (default: 5).  Pass 0
                                    in CI gates that must not hide damage;
                                    tolerated failures are printed with the
                                    pass rate and annotated on GitHub Actions
  --force-remote-bundle, -R         Download runtime bundle from remote release
                                    (sets BROWSER4_CLI_FORCE_REMOTE_BUNDLE=1)
  --force-rebuild-bundle            Rebuild the local runtime bundle (Maven package
                                    + jlink) before running scenarios instead of
                                    reusing the bundle on disk, so scenarios cannot
                                    silently test stale backend code; a failed
                                    rebuild aborts the run
                                    (BROWSER4_CLI_FORCE_REBUILD_BUNDLE=1 makes the
                                    CLI daemon rebuild instead)

  --help, -h                        Print this help message

Environment variables:
  BROWSER4_E2E_SERVICE_URL     Connect to an already-running Browser4 service
  BROWSER4_E2E_SERVER_URL      Alias for BROWSER4_E2E_SERVICE_URL
  BROWSER4_E2E_FIXTURE_HOST    Host the Browser4 container uses to reach the
                               fixture HTTP server (default: 127.0.0.1)
  BROWSER4_E2E_CLI_TIMEOUT_SECS Override per-command timeout in seconds
                               (commands with --wait default to 300 s, matching
                               the CLI's built-in wait cap; everything else 120 s)
  BROWSER4_E2E_USE_MAVEN_STARTUP Set to 1/true/yes/on for Maven startup
  BROWSER4_E2E_FORCE_REMOTE_BUNDLE Set to 1/true/yes/on to download runtime
                               bundle from GitHub (equiv. --force-remote-bundle)
  BROWSER4_CLI_FORCE_REMOTE_BUNDLE Set to 1/true/yes/on in the CLI process
                               to skip local Maven/jlink build
  BROWSER4_CLI_FORCE_REBUILD_BUNDLE Set to 1/true/yes/on in the CLI process to
                               rebuild the local runtime bundle (equiv.
                               --force-rebuild-bundle; the CLI daemon reads it)
"#;
