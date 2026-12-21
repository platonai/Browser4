#!/bin/bash
# ---------------------------------------------------------------------------
# smoke-test-runtime-bundle.sh — Minimal CLI smoke test against a runtime bundle
# ---------------------------------------------------------------------------
# Usage:
#   smoke-test-runtime-bundle.sh <cli-binary> <bundle-archive> [test-port] [timeout-secs]
#
# This script:
#   1. Extracts the platform runtime bundle (.tar.gz or .zip)
#   2. Sets up a local "installed" runtime directory (no network download)
#   3. Starts a Python HTTP server serving a minimal interactive page
#   4. Runs CLI commands: open → goto → snapshot → type → click → get → eval → screenshot → wait → close → kill-all
#   5. Reports pass/fail for each step
#
# Designed for CI (GitHub Actions) but also runs on developer machines.
# ---------------------------------------------------------------------------
set -euo pipefail

CLI_BINARY="${1:?Usage: $0 <cli-binary> <bundle-archive> [test-port] [timeout-secs]}"
BUNDLE_ARCHIVE="${2:?}"
TEST_PORT="${3:-0}"   # 0 = OS picks a free port
TIMEOUT_SECS="${4:-300}"

# ---------------------------------------------------------------------------
# helpers
# ---------------------------------------------------------------------------
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m' # No Color

pass()  { echo -e "${GREEN}[PASS]${NC} $*"; }
fail()  { echo -e "${RED}[FAIL]${NC} $*"; }
info()  { echo -e "${YELLOW}[INFO]${NC} $*"; }

cleanup() {
    if [ -n "${HTTP_PID:-}" ] && kill -0 "$HTTP_PID" 2>/dev/null; then
        kill "$HTTP_PID" 2>/dev/null || true
        wait "$HTTP_PID" 2>/dev/null || true
    fi
    if [ -n "${TEMP_DIR:-}" ] && [ -d "$TEMP_DIR" ]; then
        # On Windows the JVM/Chrome may hold jar and log handles open for a
        # few seconds after kill-all ("Device or resource busy").  Retry
        # briefly, and never let a cleanup failure override the script's
        # PASS/FAIL exit status — the test result is what matters, and CI
        # runners are ephemeral anyway.
        local attempt
        for attempt in 1 2 3 4 5; do
            if rm -rf "$TEMP_DIR" 2>/dev/null; then
                break
            fi
            sleep 2
        done
    fi
    return 0
}
trap cleanup EXIT

# Resolve a free TCP port (port 0 not universally supported by Python http.server)
find_free_port() {
    python3 -c '
import socket
s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
s.bind(("127.0.0.1", 0))
print(s.getsockname()[1])
s.close()
' 2>/dev/null || python -c '
import socket
s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
s.bind(("127.0.0.1", 0))
print(s.getsockname()[1])
s.close()
'
}

# ---------------------------------------------------------------------------
# validate inputs
# ---------------------------------------------------------------------------
if [ ! -f "$CLI_BINARY" ]; then
    fail "CLI binary not found: $CLI_BINARY"
    exit 1
fi
if [ ! -f "$BUNDLE_ARCHIVE" ]; then
    fail "Bundle archive not found: $BUNDLE_ARCHIVE"
    exit 1
fi

if [ "$TEST_PORT" -eq 0 ]; then
    TEST_PORT=$(find_free_port)
fi

# ---------------------------------------------------------------------------
# step 1: set up installed runtime directory
# ---------------------------------------------------------------------------
info "Setting up runtime directory..."

TEMP_DIR=$(mktemp -d)
RUNTIME_DIR="$TEMP_DIR/runtime-data"
VERSIONS_DIR="$RUNTIME_DIR/runtime"          # daemon.rs: RUNTIME_VERSIONS_DIR_NAME
BUNDLE_TAG="v99.99.99-smoke"
BUNDLE_DIR="$VERSIONS_DIR/$BUNDLE_TAG"       # versioned_install_dir(tag)
STATE_DIR="$TEMP_DIR/state"
WORKSPACE_DIR="$TEMP_DIR/workspace"
# Honour a caller-provided log directory so CI can upload the logs on failure:
# release.yml sets BROWSER4_SERVER_LOG_DIR=${{ runner.temp }}/browser4-server-logs
# and uploads exactly that path.  Overriding it with a directory under $TEMP_DIR
# made every failed run upload nothing ("No files were found ..."), which is why
# the v4.14.3 Windows navigation failure had no server log to diagnose.
SERVER_LOG_DIR="${BROWSER4_SERVER_LOG_DIR:-$TEMP_DIR/server-logs}"

mkdir -p "$BUNDLE_DIR" "$STATE_DIR" "$WORKSPACE_DIR" "$SERVER_LOG_DIR"
EXTRACT_DIR="$TEMP_DIR/extract"
mkdir -p "$EXTRACT_DIR"

# Extract archive (supports both .tar.gz and .zip)
case "$BUNDLE_ARCHIVE" in
    *.tar.gz)
        tar xzf "$BUNDLE_ARCHIVE" -C "$EXTRACT_DIR"
        ;;
    *.zip)
        # On Windows (Git Bash / MSYS2), Python is a native Windows program.
        # MSYS2 auto-converts command-line *arguments* that look like Unix
        # paths, but it cannot see paths embedded inside a -c string literal.
        # Pass the paths as sys.argv entries so they are correctly translated
        # to Windows-native paths before Python receives them.
        python3 -c "
import zipfile, sys
with zipfile.ZipFile(sys.argv[1], 'r') as z:
    z.extractall(sys.argv[2])
" "$BUNDLE_ARCHIVE" "$EXTRACT_DIR" 2>/dev/null || unzip -q "$BUNDLE_ARCHIVE" -d "$EXTRACT_DIR"
        ;;
    *)
        fail "Unsupported archive format: $BUNDLE_ARCHIVE (expected .tar.gz or .zip)"
        exit 1
        ;;
esac

# Find the bundle root (the directory containing runtime-bundle.json)
BUNDLE_ROOT=$(find "$EXTRACT_DIR" -name 'runtime-bundle.json' -maxdepth 5 | head -1 | xargs dirname 2>/dev/null || true)
if [ -z "$BUNDLE_ROOT" ] || [ ! -d "$BUNDLE_ROOT" ]; then
    fail "Could not find runtime-bundle.json in extracted archive"
    find "$EXTRACT_DIR" -maxdepth 3 -type d | while read -r d; do info "  $d"; done
    exit 1
fi
info "Bundle root: $BUNDLE_ROOT"

# Copy bundle contents into the versioned install directory
cp -r "$BUNDLE_ROOT"/* "$BUNDLE_DIR/" 2>/dev/null || cp -r "$BUNDLE_ROOT"/. "$BUNDLE_DIR/"

# Write minimal installation metadata (daemon.rs: BROWSER4_INSTALL_METADATA_FILE_NAME)
cat > "$BUNDLE_DIR/browser4-installation.json" <<META
{"tag":"$BUNDLE_TAG","asset_name":"smoke-test","download_url":"local","installed_at":"2026-01-01T00:00:00Z"}
META

# Write current.tag marker (daemon.rs: CURRENT_TAG_FILE_NAME)
echo "$BUNDLE_TAG" > "$VERSIONS_DIR/current.tag"

# On Unix, make the bundled java executable
if [ -f "$BUNDLE_DIR/runtime/bin/java" ]; then
    chmod +x "$BUNDLE_DIR/runtime/bin/java" 2>/dev/null || true
fi

info "Runtime directory: $RUNTIME_DIR"
info "Bundle version dir: $BUNDLE_DIR"

# ---------------------------------------------------------------------------
# step 2: start test page server
# ---------------------------------------------------------------------------
info "Starting test HTTP server on port $TEST_PORT..."

TEST_PAGE="$TEMP_DIR/test.html"
cat > "$TEST_PAGE" <<'HTML'
<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>Smoke Test</title></head><body>
<h1>Browser4 Smoke Test</h1>
<input id="input1" type="text" value="">
<button id="btn1" onclick="document.getElementById('input1').value='clicked'">Click Me</button>
<span id="output">ready</span>
</body></html>
HTML

# Serve the fixture from $TEMP_DIR: without --directory, python http.server
# serves the *current working directory* (the CI workspace / repo checkout),
# so every run browsed Python's 404 "Error response" page instead of the
# fixture.  Backends that tolerate type/click on a missing element let that
# pass silently; the loud "no element found for selector [#input1]" failure
# exposed the harness bug on all three platforms.
TEST_URL="http://127.0.0.1:$TEST_PORT/test.html"

# Start (or restart) the fixture server and wait until it actually serves the
# page.  curl -f fails on 4xx/5xx, so a server serving the wrong directory (or
# not yet ready) cannot silently hand the browser an error page.
start_test_server() {
    python3 -m http.server "$TEST_PORT" --bind 127.0.0.1 --directory "$TEMP_DIR" > /dev/null 2>&1 &
    HTTP_PID=$!
    local attempt
    for attempt in $(seq 1 20); do
        if curl -sf -o /dev/null "$TEST_URL" 2>/dev/null; then
            return 0
        fi
        sleep 0.5
    done
    return 1
}

# A navigation failure can be the fixture server dying mid-run, not a browser
# problem.  Verify (and if needed restart) it before a retry so the retry tests
# the browser path instead of repeatedly navigating to a dead port.
ensure_test_server() {
    if curl -sf -o /dev/null "$TEST_URL" 2>/dev/null; then
        return 0
    fi
    info "Test fixture is not answering; restarting the test HTTP server..."
    if [ -n "${HTTP_PID:-}" ] && kill -0 "$HTTP_PID" 2>/dev/null; then
        kill "$HTTP_PID" 2>/dev/null || true
        wait "$HTTP_PID" 2>/dev/null || true
    fi
    HTTP_PID=""
    if start_test_server; then
        info "Test fixture is serving again at $TEST_URL"
        return 0
    fi
    return 1
}

if ! start_test_server; then
    info "FATAL: test page not served at $TEST_URL (python http.server not serving $TEMP_DIR?)"
    exit 1
fi

# ---------------------------------------------------------------------------
# step 3: determine server URL (let CLI auto-start the server)
# ---------------------------------------------------------------------------
# The CLI auto-starts the Browser4 server on the first command that needs it.
# We DON'T pass --server so the CLI manages the server lifecycle itself.
# This tests the full "CLI starts jlink JRE server" code path.

SERVER_PORT=$(find_free_port)
SERVER_URL="http://127.0.0.1:$SERVER_PORT"

run_cli() {
    # Set env vars that the CLI checks:
    #   BROWSER4_RUNTIME_DIR  → where the installed runtime lives
    #   BROWSER4_CLI_STATE_DIR → where CLI session state is persisted
    #   BROWSER4_SERVER_LOG_DIR → where server startup logs go
    #   BROWSER4_CLI_FORCE_REMOTE_BUNDLE → skip the "build local bundle from
    #     the repo checkout" dev path.  Without this, the CLI prefers a
    #     Maven rebuild of browser4-bundle when run inside a checkout
    #     (and hard-fails when Maven cannot run, e.g. no/mismatched JDK).
    #     The smoke test must exercise the *downloaded archive*, not a
    #     locally rebuilt bundle, so force the installed-runtime path.
    BROWSER4_CLI_FORCE_REMOTE_BUNDLE=1 \
    BROWSER4_CLI_STATE_DIR="$STATE_DIR" \
    BROWSER4_RUNTIME_DIR="$RUNTIME_DIR" \
    BROWSER4_SERVER_LOG_DIR="$SERVER_LOG_DIR" \
    "$CLI_BINARY" --server "$SERVER_URL" "$@"
}

FAILED_STEPS=0
TOTAL_STEPS=0

# Attempts for the navigation gates (`open`, `goto`).  A single transient
# navigation failure on a CI runner used to fail the whole release gate even
# though the same bundle passed on the other two platforms (v4.14.3, Windows
# x64).  Navigation replaces the document, so replaying it is safe; `type` and
# `click` mutate the page and are deliberately NOT retried.
NAVIGATION_ATTEMPTS=3
RETRY_DELAY_SECS=2

dump_server_logs() {
    # On first failure, dump the server log if available
    if [ -d "$SERVER_LOG_DIR" ] && [ -n "$(ls -A "$SERVER_LOG_DIR" 2>/dev/null)" ]; then
        info "--- server log (last 80 lines) ---"
        find "$SERVER_LOG_DIR" -type f -name '*.log' -exec tail -80 {} \; 2>/dev/null || true
    fi
    # Also check the temp dir for server logs (default location)
    local default_log_dir="${TMPDIR:-/tmp}/browser4/browser4-cli/tmp/cli"
    if [ -d "$default_log_dir" ] && [ -n "$(ls -A "$default_log_dir" 2>/dev/null)" ]; then
        info "--- default server log (last 80 lines) ---"
        find "$default_log_dir" -type f -name '*.log' -exec tail -80 {} \; 2>/dev/null || true
    fi
}

# Wait until `kill-all` has actually released the backend port.  On Windows the
# JVM and Chrome can outlive the command by a few seconds; reopening against the
# dying server reproduces the same failure, so a retry that only sleeps can be
# useless.
wait_for_server_port_to_close() {
    local port="${SERVER_URL##*:}"
    local attempt
    for attempt in $(seq 1 20); do
        # `-f` is deliberately not used: any HTTP response means the port is
        # still owned by the old server.
        if ! curl -s --connect-timeout 1 -o /dev/null "http://127.0.0.1:$port/" 2>/dev/null; then
            return 0
        fi
        sleep 1
    done
    return 0
}

# Put the backend back into a known state before a retry.  A failed navigation
# can leave a wedged browser as well as a wedged session, so restart the whole
# backend (`kill-all`) before every retry, not just the last one; `close` alone
# only detaches the session and leaves the broken browser process behind.
reset_before_retry() {
    local attempt="$1"
    local attempts="$2"
    info "restarting the backend before retry $attempt/$attempts..."
    run_cli kill-all >/dev/null 2>&1 || true
    wait_for_server_port_to_close
}

check_step() {
    local label="$1"
    local attempts="$2"
    shift 2
    local attempt=1
    # Optional extra arguments applied only to a retry.  `open` uses this to
    # pass `--fresh`, which forces a brand-new session even when the preceding
    # `close` failed and the stale session is still recorded.
    local retry_args="${RETRY_EXTRA_ARGS:-}"
    TOTAL_STEPS=$((TOTAL_STEPS + 1))
    while :; do
        echo ""
        if [ "$attempts" -gt 1 ]; then
            info "--- $label (attempt $attempt/$attempts) ---"
        else
            info "--- $label ---"
        fi
        local succeeded=0
        if [ "$attempt" -gt 1 ] && [ -n "$retry_args" ]; then
            # Word splitting is intentional: retry_args is a flag list.
            # shellcheck disable=SC2086
            if run_cli "$@" $retry_args 2>&1; then
                succeeded=1
            fi
        else
            if run_cli "$@" 2>&1; then
                succeeded=1
            fi
        fi
        if [ "$succeeded" -eq 1 ]; then
            pass "$label"
            return 0
        fi
        if [ "$attempt" -lt "$attempts" ]; then
            info "$label failed (attempt $attempt/$attempts); retrying in ${RETRY_DELAY_SECS}s"
            reset_before_retry "$attempt" "$attempts"
            ensure_test_server || true
            sleep "$RETRY_DELAY_SECS"
            attempt=$((attempt + 1))
            continue
        fi
        fail "$label"
        FAILED_STEPS=$((FAILED_STEPS + 1))
        if [ "$FAILED_STEPS" -eq 1 ]; then
            dump_server_logs
        fi
        # Keep going so one failure reports the state of every step, as before.
        return 0
    done
}

# ---------------------------------------------------------------------------
# step 4: run CLI commands
# ---------------------------------------------------------------------------

# 4a. open — starts the server, opens a browser session, navigates to the page.
# A retry must not reconnect to the failed session: `--fresh` closes it and
# creates a new one even if the pre-retry `close` did not clear the CLI state.
RETRY_EXTRA_ARGS="--fresh" \
    check_step "open" "$NAVIGATION_ATTEMPTS" open "$TEST_URL" --profile-mode SEQUENTIAL --interact-level FASTEST

# 4b-4i. page steps — everything that needs the test page to have loaded.
#
# They are wrapped in a function so a failed `open` can skip straight to the
# cleanup steps below.  A bundle that cannot navigate has nothing left to
# assert: every remaining command would burn its own 120 s client timeout, and
# on Windows x64 that pushed the job past its 20-minute limit (v4.17.4), where
# GitHub *cancels* the job — and release.yml's publish gate tolerates a failed
# smoke test (`failure`) but not a cancelled one, so the whole release run was
# cancelled and the release never published.  Failing fast after the navigation
# gates keeps the signal (exit 1) without letting a hung CLI erase it.
run_page_steps() {
    # 4b. goto — navigate to the page (should be a no-op or refresh)
    check_step "goto" 2 goto "$TEST_URL"

    # goto is the last navigation gate: if it failed too, the page is not there
    # and the interaction steps below can only time out one by one.
    if [ "$FAILED_STEPS" -gt 0 ]; then
        info "goto failed — skipping the interaction steps (the page never loaded)"
        return 0
    fi

    # 4c. type — fill the input field
    check_step "type" 1 type "hello-smoke" "#input1"

    # 4d. click — click the button
    check_step "click" 1 click "#btn1"

    # 4e. snapshot — capture page accessibility tree
    check_step "snapshot" 1 snapshot

    # 4f. get text — extract text content from an element
    check_step "get text" 1 get text "#output"

    # 4g. eval — execute JavaScript on the page
    check_step "eval" 1 eval "document.title"

    # 4h. screenshot — capture page screenshot
    check_step "screenshot" 1 screenshot

    # 4i. wait — wait for an element to be present
    check_step "wait" 1 wait "#output"
}

if [ "$FAILED_STEPS" -eq 0 ]; then
    run_page_steps
else
    info "open failed — skipping navigation and interaction steps (the page never loaded)"
fi

# 4j. close — close the active session.  Cleanup always runs: it releases the
# browser and the port even when the page never loaded.
check_step "close" 1 close

# 4k. kill-all — stop the server and clean up
check_step "kill-all" 1 kill-all

# ---------------------------------------------------------------------------
# step 5: report
# ---------------------------------------------------------------------------
echo ""
echo "========================================"
if [ "$FAILED_STEPS" -eq 0 ]; then
    pass "SMOKE TEST PASSED ($TOTAL_STEPS/$TOTAL_STEPS steps OK)"
    exit 0
else
    fail "SMOKE TEST FAILED ($FAILED_STEPS/$TOTAL_STEPS steps failed)"
    info "Server logs at: $SERVER_LOG_DIR"
    info "Temp directory: $TEMP_DIR"
    exit 1
fi
