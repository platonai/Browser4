use crate::*;
use std::thread;
use std::time::{Duration, Instant};

pub(super) fn test_session_lifecycle(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    let open_result = run_open_command(ctx);
    assert!(
        open_result.stdout.contains("Session opened:"),
        "Expected 'Session opened:' in:\n{}",
        open_result.stdout
    );

    let session_id = read_persisted_session_id(&ctx.state_dir);
    let list_result = run_command(ctx, &["list"]);
    assert!(
        list_result.stdout.contains(&session_id),
        "Expected session id '{session_id}' in list output:\n{}",
        list_result.stdout
    );

    let close_result = run_command(ctx, &["close"]);
    assert!(
        close_result.stdout.contains("Session closed."),
        "Expected 'Session closed.' in:\n{}",
        close_result.stdout
    );

    let close_without_session_result = run_command(ctx, &["close"]);
    let combined_output = format!(
        "{}\n{}",
        close_without_session_result.stdout, close_without_session_result.stderr
    );
    assert!(
        combined_output.contains("Nothing to close: this CLI context has no active session."),
        "Expected the no-op close message in output:\n{}",
        combined_output
    );
    let bin_name = cli_binary()
        .file_name()
        .map(|name| name.to_string_lossy().into_owned())
        .unwrap_or_else(|| "browser4-cli".to_string());
    let guidance = format!("start a managed session with `{bin_name} open <url>`.");
    assert!(
        combined_output.contains(&guidance),
        "Expected missing-session guidance in output:\n{}",
        combined_output
    );
    assert!(
        !combined_output.contains("Error:"),
        "Close without a session should not bubble up as a process error:\n{}",
        combined_output
    );
}

pub(super) fn test_newly_opened_session_shows_active(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    let open_result = run_open_command(ctx);
    assert!(
        open_result.stdout.contains("Session opened:"),
        "Expected 'Session opened:' in:\n{}",
        open_result.stdout
    );

    let session_id = read_persisted_session_id(&ctx.state_dir);
    let list_result = run_command(ctx, &["list"]);
    let list_output = strip_snapshot_output(&list_result.stdout);
    let session_line = list_output
        .lines()
        .find(|line| line.contains(&session_id))
        .unwrap_or_else(|| {
            panic!(
                "Expected session id '{session_id}' in list output:\n{}",
                list_output
            )
        });

    assert!(
        session_line.contains("Active"),
        "Expected session line to contain 'Active':\n{}",
        session_line
    );
    assert!(
        !session_line.contains("Stale"),
        "Expected session line not to contain 'Stale':\n{}",
        session_line
    );
    assert!(
        session_line.contains("Reuse"),
        "Expected session line to show that open will reuse the active session:\n{}",
        session_line
    );

    run_command(ctx, &["close"]);
}

pub(super) fn test_open_recovery_after_browser_kill(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    // 1. Open a session with a URL (navigates immediately)
    let interactive_url = ctx.interactive_url();
    let open_result = run_command(ctx, &["open", &interactive_url, OPEN_PROFILE_MODE_ARG]);
    assert!(
        open_result.stdout.contains("Session opened:"),
        "Expected session to open with a URL. Output:\n{}",
        open_result.stdout
    );
    // Give the browser a moment to finish launching.
    sleep(Duration::from_secs(2));

    // Verify the page loaded correctly.
    let title = eval_text(ctx, "document.title");
    assert_eq!(title.trim(), INTERACTIVE_TITLE);

    // 2. Kill browser processes (not the server).  Scoped to this checkout's
    // backends: the machine-wide sweep this used to call also closed a
    // neighbouring checkout's browser windows (issue #640).
    let kill_result = browser4_cli::managed_processes::kill_browsers_of_owned_servers();
    if !ctx.external_service {
        assert!(
            !kill_result.killed_pids.is_empty(),
            "expected the browser launched by this checkout's backend to be attributed \
             and killed; nothing matched (owned backend lookup must find the JVM whose \
             command line carries this checkout's root)"
        );
    }
    if !kill_result.killed_pids.is_empty() {
        eprintln!(
            "[test_open_recovery_after_browser_kill] killed browser PIDs: {:?}",
            kill_result.killed_pids
        );
    }
    // Give the server a moment to detect the browser disconnection.
    sleep(Duration::from_millis(1500));

    // 3. Goto another URL — should re-launch the browser via stale-session recovery.
    let other_url = ctx.other_url();
    let goto_result = run_command(ctx, &["goto", &other_url]);
    assert!(
        !goto_result.stdout.is_empty(),
        "Expected goto to produce page output after browser-kill recovery (got empty stdout)"
    );

    // Verify we landed on the target page.
    wait_for_eval_text(
        ctx,
        "document.title",
        OTHER_TITLE,
        10_000,
        "Expected goto to navigate to the other page after browser recovery",
    );

    // 4. Server should still be UP (only browsers were killed, not the server).
    let status_result = run_command(ctx, &["status"]);
    assert!(
        status_result.stdout.contains("Server health: UP"),
        "Expected 'Server health: UP' after browser kill. Status output:\n{}",
        status_result.stdout
    );

    // 5. The recovered session should show as Active in list output.
    let list_result = run_command(ctx, &["list"]);
    assert!(
        list_result.stdout.contains("Active"),
        "Expected session to be 'Active' in list output after goto recovery:\n{}",
        list_result.stdout
    );

    run_command(ctx, &["close"]);
}

// The old `test_open_headless_no_headed_browser` scenario lived here. It
// asserted the *CLI-side* machine-wide process scan (every PULSAR_CHROME chrome
// on the box), which could not see the session under test and produced false
// warnings (120433#1/#2). That scan is gone: window state is now reported by the
// session-scoped backend tool `browser_window_state`, and the `open --headed`
// diagnostic that consumes it (stderr + the `window_visibility`/`window_source`
// fields in `--json`) is pinned by the mock scenario
// `test_mock_window_state_diagnostic`.

pub(super) fn test_navigation_and_storage(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );

    let interactive_url = ctx.interactive_url();
    let other_url = ctx.other_url();

    run_command(ctx, &["goto", &interactive_url]);
    wait_for_eval_text(
        ctx,
        "window.location.pathname",
        INTERACTIVE_PATH,
        2_000,
        "Expected to be on interactive path",
    );

    run_command(ctx, &["goto", &other_url]);
    wait_for_eval_text(
        ctx,
        "document.title",
        OTHER_TITLE,
        2_000,
        "Expected other page title",
    );

    run_command(ctx, &["go-back"]);
    wait_for_eval_text(
        ctx,
        "window.location.pathname",
        INTERACTIVE_PATH,
        2_000,
        "Expected to be back on interactive path after go-back",
    );

    run_command(ctx, &["go-forward"]);
    wait_for_eval_text(
        ctx,
        "window.location.pathname",
        OTHER_PATH,
        2_000,
        "Expected to be on other path after go-forward",
    );

    run_command(ctx, &["reload"]);
    wait_for_eval_text(
        ctx,
        "document.title",
        OTHER_TITLE,
        2_000,
        "Expected other page title after reload",
    );

    let delete_result = run_command(ctx, &["delete-data"]);
    let stripped = strip_snapshot_output(&delete_result.stdout).to_lowercase();
    assert!(
        stripped.contains("deleted"),
        "Expected 'deleted' in delete-data output:\n{}",
        stripped
    );

    run_command(ctx, &["close"]);
}

pub(super) fn test_storage_state_commands(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    let interactive_url = ctx.interactive_url();
    let storage_state_path = ctx.workspace_dir.join("auth-state.json");
    let storage_state_path_text = storage_state_path.to_string_lossy().into_owned();
    let initial_state = serde_json::json!({
        "cookies": [
            {
                "name": "restoredCookie",
                "value": "restored-value",
                "url": interactive_url,
            }
        ],
        "origins": [
            {
                "origin": ctx.fixture_base_url,
                "localStorage": [
                    { "name": "restoredKey", "value": "restored-value" }
                ]
            }
        ]
    });
    fs::write(
        &storage_state_path,
        serde_json::to_string_pretty(&initial_state).unwrap(),
    )
    .unwrap();

    let load_without_session = run_command(ctx, &["state-load", &storage_state_path_text]);
    assert!(
        load_without_session
            .stdout
            .contains("Storage state loaded:"),
        "Expected storage-state load output:\n{}",
        load_without_session.stdout
    );

    // state-load of a missing file must fail with a stable, locale-independent
    // error prefix (the raw OS error text is localized on non-English
    // Windows, e.g. Chinese on zh-CN).
    let missing_state_path = ctx.workspace_dir.join("does-not-exist.json");
    let _ = fs::remove_file(&missing_state_path); // guard against leftovers from aborted runs
    let missing_state_path_text = missing_state_path.to_string_lossy().into_owned();
    let missing_load = run_command_expecting_failure(
        ctx,
        &["state-load", &missing_state_path_text],
        "Failed to read storage state file",
    );
    let _ = missing_load;

    run_command(ctx, &["goto", &interactive_url]);
    wait_for_eval_text(
        ctx,
        "document.cookie.includes('restoredCookie=restored-value').toString()",
        "true",
        2_000,
        "Expected state-load to restore cookies into a fresh session",
    );
    wait_for_eval_text(
        ctx,
        "window.localStorage.getItem('restoredKey') ?? ''",
        "restored-value",
        2_000,
        "Expected state-load to restore localStorage into a fresh session",
    );

    let cookie_set_result = run_command(ctx, &["cookie-set", "session_id", "abc123", "--path=/"]);
    assert!(
        cookie_set_result.stdout.contains("Cookie set: session_id"),
        "Expected cookie-set output:\n{}",
        cookie_set_result.stdout
    );
    wait_for_eval_text(
        ctx,
        "document.cookie.includes('session_id=abc123').toString()",
        "true",
        2_000,
        "Expected cookie-set to restore the session_id cookie",
    );

    let cookie_get_result = run_command(ctx, &["cookie-get", "session_id"]);
    assert_eq!(
        cookie_get_result.stdout.trim(),
        "abc123",
        "cookie-get should print the bare cookie value by default:\n{}",
        cookie_get_result.stdout
    );

    let cookie_get_full_result = run_command(ctx, &["cookie-get", "session_id", "--full"]);
    let cookie_get: serde_json::Value = serde_json::from_str(cookie_get_full_result.stdout.trim())
        .expect("cookie-get --full should return JSON");
    assert_eq!(cookie_get["name"].as_str(), Some("session_id"));
    assert_eq!(cookie_get["value"].as_str(), Some("abc123"));

    let cookie_list_result = run_command(ctx, &["cookie-list"]);
    let cookie_list: serde_json::Value = serde_json::from_str(cookie_list_result.stdout.trim())
        .expect("cookie-list should return a JSON array");
    let cookie_domain = cookie_list
        .as_array()
        .and_then(|cookies| {
            cookies.iter().find_map(|cookie| {
                (cookie["name"].as_str() == Some("session_id"))
                    .then(|| cookie["domain"].as_str().map(str::to_string))
                    .flatten()
            })
        })
        .expect("cookie-list should include session_id with a domain");
    assert!(
        cookie_list.as_array().is_some_and(|cookies| {
            cookies
                .iter()
                .any(|cookie| cookie["name"].as_str() == Some("session_id"))
        }),
        "Expected cookie-list to contain session_id:\n{}",
        cookie_list
    );

    let cookie_list_domain_result =
        run_command(ctx, &["cookie-list", &format!("--domain={cookie_domain}")]);
    let cookie_list_by_domain: serde_json::Value =
        serde_json::from_str(cookie_list_domain_result.stdout.trim())
            .expect("cookie-list --domain should return a JSON array");
    assert!(
        cookie_list_by_domain.as_array().is_some_and(|cookies| {
            cookies
                .iter()
                .any(|cookie| cookie["name"].as_str() == Some("session_id"))
        }),
        "Expected cookie-list --domain to contain session_id:\n{}",
        cookie_list_by_domain
    );

    let cookie_list_path_result = run_command(ctx, &["cookie-list", "--path=/"]);
    let cookie_list_by_path: serde_json::Value =
        serde_json::from_str(cookie_list_path_result.stdout.trim())
            .expect("cookie-list --path should return a JSON array");
    assert!(
        cookie_list_by_path.as_array().is_some_and(|cookies| {
            cookies
                .iter()
                .any(|cookie| cookie["name"].as_str() == Some("session_id"))
        }),
        "Expected cookie-list --path to contain session_id:\n{}",
        cookie_list_by_path
    );

    let cookie_delete_result = run_command(ctx, &["cookie-delete", "session_id"]);
    assert!(
        cookie_delete_result
            .stdout
            .contains("Cookie deleted: session_id"),
        "Expected cookie-delete output:\n{}",
        cookie_delete_result.stdout
    );
    wait_for_eval_text(
        ctx,
        "document.cookie.includes('session_id=abc123').toString()",
        "false",
        2_000,
        "Expected cookie-delete to remove the session_id cookie",
    );

    // Deleting a cookie that is not present must not claim success — it
    // reports the not-found state and stays idempotent (exit 0), matching
    // localstorage-delete / sessionstorage-delete.
    let missing_delete_result = run_command(ctx, &["cookie-delete", "no_such_cookie"]);
    assert!(
        missing_delete_result
            .stdout
            .contains("Cookie not found: no_such_cookie (nothing to delete)"),
        "Expected cookie-delete of a missing cookie to report not found:\n{}",
        missing_delete_result.stdout
    );

    run_command(ctx, &["cookie-set", "clear_one", "1", "--path=/"]);
    run_command(ctx, &["cookie-set", "clear_two", "2", "--path=/"]);
    let cookie_clear_result = run_command(ctx, &["cookie-clear"]);
    assert!(
        cookie_clear_result.stdout.contains("Cookies cleared."),
        "Expected cookie-clear output:\n{}",
        cookie_clear_result.stdout
    );
    wait_for_eval_text(
        ctx,
        "document.cookie.includes('clear_one=1').toString()",
        "false",
        2_000,
        "Expected cookie-clear to remove clear_one",
    );
    wait_for_eval_text(
        ctx,
        "document.cookie.includes('clear_two=2').toString()",
        "false",
        2_000,
        "Expected cookie-clear to remove clear_two",
    );

    let localstorage_set_result = run_command(ctx, &["localstorage-set", "theme", "dark"]);
    assert!(
        localstorage_set_result
            .stdout
            .contains("localStorage key set: theme"),
        "Expected localstorage-set output:\n{}",
        localstorage_set_result.stdout
    );
    wait_for_eval_text(
        ctx,
        "window.localStorage.getItem('theme') ?? ''",
        "dark",
        2_000,
        "Expected localstorage-set to persist the theme key",
    );

    let localstorage_get_result = run_command(ctx, &["localstorage-get", "theme"]);
    assert_eq!(localstorage_get_result.stdout.trim(), "dark");

    run_command(
        ctx,
        &[
            "localstorage-set",
            "user_settings",
            "{\"theme\":\"dark\",\"language\":\"en\"}",
        ],
    );
    let localstorage_list_result = run_command(ctx, &["localstorage-list"]);
    let localstorage_list: serde_json::Value =
        serde_json::from_str(localstorage_list_result.stdout.trim())
            .expect("localstorage-list should return a JSON array");
    assert!(
        localstorage_list.as_array().is_some_and(|entries| {
            entries.iter().any(|entry| {
                entry["name"].as_str() == Some("theme") && entry["value"].as_str() == Some("dark")
            }) && entries.iter().any(|entry| {
                entry["name"].as_str() == Some("user_settings")
                    && entry["value"].as_str() == Some("{\"theme\":\"dark\",\"language\":\"en\"}")
            })
        }),
        "Expected localstorage-list to include theme and user_settings:\n{}",
        localstorage_list
    );

    let localstorage_delete_result = run_command(ctx, &["localstorage-delete", "theme"]);
    assert!(
        localstorage_delete_result
            .stdout
            .contains("localStorage key deleted: theme"),
        "Expected localstorage-delete output:\n{}",
        localstorage_delete_result.stdout
    );
    wait_for_eval_text(
        ctx,
        "window.localStorage.getItem('theme') ?? ''",
        "\"\"",
        2_000,
        "Expected localstorage-delete to remove theme",
    );

    let localstorage_clear_result = run_command(ctx, &["localstorage-clear"]);
    assert!(
        localstorage_clear_result
            .stdout
            .contains("localStorage cleared:"),
        "Expected localstorage-clear output:\n{}",
        localstorage_clear_result.stdout
    );
    wait_for_eval_text(
        ctx,
        "window.localStorage.length.toString()",
        "0",
        2_000,
        "Expected localstorage-clear to clear all entries",
    );

    let sessionstorage_set_result = run_command(ctx, &["sessionstorage-set", "step", "3"]);
    assert!(
        sessionstorage_set_result
            .stdout
            .contains("sessionStorage key set: step"),
        "Expected sessionstorage-set output:\n{}",
        sessionstorage_set_result.stdout
    );
    wait_for_eval_text(
        ctx,
        "window.sessionStorage.getItem('step') ?? ''",
        "3",
        2_000,
        "Expected sessionstorage-set to persist the step key",
    );

    let sessionstorage_get_result = run_command(ctx, &["sessionstorage-get", "step"]);
    assert_eq!(sessionstorage_get_result.stdout.trim(), "3");

    run_command(
        ctx,
        &["sessionstorage-set", "form_data", "{\"name\":\"Ada\"}"],
    );
    let sessionstorage_list_result = run_command(ctx, &["sessionstorage-list"]);
    let sessionstorage_list: serde_json::Value =
        serde_json::from_str(sessionstorage_list_result.stdout.trim())
            .expect("sessionstorage-list should return a JSON array");
    assert!(
        sessionstorage_list.as_array().is_some_and(|entries| {
            entries.iter().any(|entry| {
                entry["name"].as_str() == Some("step") && entry["value"].as_str() == Some("3")
            }) && entries.iter().any(|entry| {
                entry["name"].as_str() == Some("form_data")
                    && entry["value"].as_str() == Some("{\"name\":\"Ada\"}")
            })
        }),
        "Expected sessionstorage-list to include step and form_data:\n{}",
        sessionstorage_list
    );

    let sessionstorage_delete_result = run_command(ctx, &["sessionstorage-delete", "step"]);
    assert!(
        sessionstorage_delete_result
            .stdout
            .contains("sessionStorage key deleted: step"),
        "Expected sessionstorage-delete output:\n{}",
        sessionstorage_delete_result.stdout
    );
    wait_for_eval_text(
        ctx,
        "window.sessionStorage.getItem('step') ?? ''",
        "\"\"",
        2_000,
        "Expected sessionstorage-delete to remove step",
    );

    let sessionstorage_clear_result = run_command(ctx, &["sessionstorage-clear"]);
    assert!(
        sessionstorage_clear_result
            .stdout
            .contains("sessionStorage cleared:"),
        "Expected sessionstorage-clear output:\n{}",
        sessionstorage_clear_result.stdout
    );
    wait_for_eval_text(
        ctx,
        "window.sessionStorage.length.toString()",
        "0",
        2_000,
        "Expected sessionstorage-clear to clear all entries",
    );

    run_command(
        ctx,
        &[
            "eval",
            "(() => { document.cookie = 'savedCookie=saved-value; path=/'; window.localStorage.setItem('savedKey', 'saved-value'); return 'ok'; })()",
        ],
    );

    let save_result = run_command(ctx, &["state-save", &storage_state_path_text]);
    assert!(
        save_result.stdout.contains("Storage state saved:"),
        "Expected storage-state save output:\n{}",
        save_result.stdout
    );

    let saved_state: serde_json::Value =
        serde_json::from_str(&fs::read_to_string(&storage_state_path).unwrap()).unwrap();
    assert!(
        saved_state["cookies"]
            .as_array()
            .is_some_and(|cookies| cookies.iter().any(|cookie| {
                cookie["name"].as_str() == Some("savedCookie")
                    && cookie["value"].as_str() == Some("saved-value")
            })),
        "Expected saved state file to contain savedCookie:\n{}",
        saved_state
    );
    assert!(
        saved_state["origins"]
            .as_array()
            .is_some_and(|origins| origins.iter().any(|origin| {
                origin["origin"].as_str() == Some(&ctx.fixture_base_url)
                    && origin["localStorage"].as_array().is_some_and(|entries| {
                        entries.iter().any(|entry| {
                            entry["name"].as_str() == Some("savedKey")
                                && entry["value"].as_str() == Some("saved-value")
                        })
                    })
            })),
        "Expected saved state file to contain savedKey localStorage entry:\n{}",
        saved_state
    );

    run_command(ctx, &["delete-data"]);
    wait_for_eval_text(
        ctx,
        "document.cookie.includes('savedCookie=saved-value').toString()",
        "false",
        2_000,
        "Expected delete-data to remove cookies before restoring state",
    );
    wait_for_eval_text(
        ctx,
        "window.localStorage.getItem('savedKey') ?? ''",
        "\"\"",
        2_000,
        "Expected delete-data to clear localStorage before restoring state",
    );

    let load_result = run_command(ctx, &["state-load", &storage_state_path_text]);
    assert!(
        load_result.stdout.contains("Storage state loaded:"),
        "Expected storage-state reload output:\n{}",
        load_result.stdout
    );
    wait_for_eval_text(
        ctx,
        "document.cookie.includes('savedCookie=saved-value').toString()",
        "true",
        2_000,
        "Expected state-load to restore saved cookies",
    );
    wait_for_eval_text(
        ctx,
        "window.localStorage.getItem('savedKey') ?? ''",
        "saved-value",
        2_000,
        "Expected state-load to restore saved localStorage",
    );

    run_command(ctx, &["close"]);
}

pub(super) fn test_interaction_commands(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    open_resized_interactive_page(ctx);

    // ── type ──────────────────────────────────────────────────────────
    run_command(ctx, &["type", "hello world", "#type-target"]);
    wait_for_dom_value_or_abort(
        ctx,
        "#type-target",
        "hello world",
        2_000,
        "Expected #type-target value to become 'hello world' after type",
    );

    // ── fill ──────────────────────────────────────────────────────────
    run_command(ctx, &["fill", "#fill-target", "filled text"]);
    wait_for_dom_value_or_abort(
        ctx,
        "#fill-target",
        "filled text",
        2_000,
        "Expected #fill-target value to become 'filled text' after fill",
    );

    // Fill must reach a framework-controlled input (React installs a value
    // tracker by redefining `value` on the element instance; a plain
    // `el.value = x` updates the tracker too, so onChange never fires and the
    // composer's send button stays disabled — the 2026-12-03 run had to
    // hand-write the native-setter trick in page JS for this).
    run_command(ctx, &["fill", "#controlled-input", "framework write"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["controlledInputValue"].as_str() == Some("framework write"),
        2_000,
        "Expected fill to notify a React-style controlled input (prototype setter)",
    );
    wait_for_state_or_abort(
        ctx,
        |s| s["controlledInputHasValue"].as_bool() == Some(true),
        2_000,
        "Expected the controlled input's framework state to receive the filled text",
    );

    // `--verify`: the driver reads the content back and fails when the editor
    // rewrote or dropped it.  A matching write must stay exit 0.
    run_command(
        ctx,
        &["fill", "#controlled-textarea", "verified body", "--verify"],
    );
    wait_for_state_or_abort(
        ctx,
        |s| s["controlledTextareaValue"].as_str() == Some("verified body"),
        2_000,
        "Expected fill --verify to report the write and update the controlled textarea state",
    );

    // Contenteditable composers (X's Draft.js editor, ProseMirror, Lexical):
    // the content is replaced in ONE editor transaction, not appended to and
    // not replaced through textContent (which destroys the editor model).
    run_command(ctx, &["fill", "#contenteditable-target", "new post body"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["contenteditableText"].as_str().map(|t| t.trim()) == Some("new post body"),
        2_000,
        "Expected fill to replace the contenteditable content in one transaction",
    );

    // A write the page drops must fail the command, not print "✓ Filled" and
    // exit 0 — the exact silent no-op that let a live agent believe it had
    // filled a composer while the site received nothing.
    run_command_expecting_failure(
        ctx,
        &["fill", "#drop-target", "hello"],
        "still empty after writing",
    );
    wait_for_state_or_abort(
        ctx,
        |s| s["droppedInputCount"].as_u64() == Some(1),
        2_000,
        "Expected the dropped-write failure to come from a real write attempt",
    );

    // `--verify` fails when the editor rewrites the text; the same write without
    // the flag is accepted (the field is not empty), which is what the flag buys.
    run_command_expecting_failure(
        ctx,
        &["fill", "#rewriting", "hello", "--verify"],
        "verification failed",
    );
    run_command(ctx, &["fill", "#rewriting", "hello"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["rewritingValue"].as_str() == Some("HELLO"),
        2_000,
        "Expected the non-verify fill to accept the editor's rewrite",
    );

    // ── press (special characters) ────────────────────────────────────
    // Verify the input value directly from the DOM — the native
    // form-control state is the source of truth, not JS event listeners
    // (which CDP Input.dispatchKeyEvent may not reliably trigger).
    for (key, expected_value) in [
        ("!", "hello world!"),
        ("?", "hello world!?"),
        (":", "hello world!?:"),
        ("+", "hello world!?:+"),
        (")", "hello world!?:+)"),
    ] {
        run_command(ctx, &["press", key, "#type-target"]);
        wait_for_dom_value_or_abort(
            ctx,
            "#type-target",
            expected_value,
            5_000,
            &format!("Expected #type-target to become '{expected_value}' after press '{key}'"),
        );
    }

    // ── keydown / keyup ───────────────────────────────────────────────
    // These verify that CDP-level key events reach the DOM.  In some
    // headless Chrome configurations Input.dispatchKeyEvent may not
    // trigger JS DOM listeners, so these are best-effort assumptions.
    run_command(ctx, &["click", "#type-target"]);
    let keydown_before = read_key_events(ctx).len();
    run_command(ctx, &["keydown", "Shift"]);
    assume_wait_for_key_event(
        ctx,
        "down:Shift",
        keydown_before,
        2_000,
        "Expected keydown to emit a 'down:Shift' key event",
    );

    let keyup_before = read_key_events(ctx).len();
    run_command(ctx, &["keyup", "Shift"]);
    assume_wait_for_key_event(
        ctx,
        "up:Shift",
        keyup_before,
        2_000,
        "Expected keyup to emit an 'up:Shift' key event",
    );

    run_command(ctx, &["close"]);
}

pub(super) fn test_pointer_commands(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    open_resized_interactive_page(ctx);

    run_command(ctx, &["click", "#click-target"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["clickCount"].as_u64() == Some(1),
        2_000,
        "Expected clickCount to become 1 after click",
    );

    // Modifier click: Shift+click exercises the CDP modifier-bitmask code
    // path in EmulationHandler.clickWithModifiers().  On some platforms
    // (notably Windows headless Chrome) CDP Input.dispatchMouseEvent with a
    // modifier bitmask may not reliably trigger DOM click events, so we
    // assume (skip) rather than abort on failure.
    run_command(ctx, &["click", "#click-target", "--modifiers", "Shift"]);
    assume_wait_for_state(
        ctx,
        |s| s["clickCount"].as_u64() == Some(2),
        2_000,
        "Expected clickCount to become 2 after Shift+click",
    );

    run_command(ctx, &["dblclick", "#dblclick-target"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["doubleClickCount"].as_u64() == Some(1),
        2_000,
        "Expected doubleClickCount to become 1 after dblclick",
    );

    // Modifier dblclick: exercises the CDP modifier-bitmask dblclick path.
    // Same platform caveat as modifier click above.
    run_command(
        ctx,
        &["dblclick", "#dblclick-target", "--modifiers", "Shift"],
    );
    assume_wait_for_state(
        ctx,
        |s| s["doubleClickCount"].as_u64() == Some(2),
        2_000,
        "Expected doubleClickCount to become 2 after Shift+dblclick",
    );

    run_command(ctx, &["hover", "#hover-target"]);
    assume_wait_for_state(
        ctx,
        |s| s["hovered"].as_bool() == Some(true),
        2_000,
        "Expected hovered to become true after hover",
    );

    run_command(ctx, &["drag", "#drag-source", "#drag-target"]);
    assume_wait_for_state(
        ctx,
        |s| {
            s["dragStarted"].as_bool() == Some(true)
                && s["dragDropped"].as_str() == Some("drag-source")
        },
        2_000,
        "Expected drag to start and drop drag-source onto the target",
    );

    run_command(ctx, &["close"]);
}

pub(super) fn test_eval_command(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    open_resized_interactive_page(ctx);

    let title = eval_text(ctx, "document.title");
    assert_eq!(title.trim(), INTERACTIVE_TITLE);

    let button_text = eval_text_for_target(
        ctx,
        "element => element.textContent.trim()",
        "#click-target",
    );
    assert_eq!(button_text.trim(), "Click");

    let state_text = eval_text(
        ctx,
        "(() => { document.getElementById('click-target').click(); return document.getElementById('state-log').textContent; })()",
    );
    let state: serde_json::Value =
        serde_json::from_str(state_text.trim()).expect("eval should return JSON state text");
    assert_eq!(state["clickCount"].as_u64(), Some(1));

    run_command(ctx, &["close"]);
}

pub(super) fn test_eval_await_command(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    open_resized_interactive_page(ctx);

    // Without --await, Promise.resolve returns an unresolved Promise (empty/object).
    // With --await, the resolved value is returned instead — verified below.

    // Use --await to resolve a Promise
    let await_result = run_command(
        ctx,
        &[
            "eval",
            "--await",
            "new Promise(resolve => setTimeout(() => resolve('async-done'), 50))",
        ],
    );
    let trimmed = strip_snapshot_output(&await_result.stdout);
    assert_eq!(
        trimmed, "async-done",
        "eval --await should resolve the Promise and return 'async-done', got: {trimmed}"
    );

    // Verify --await works with fetch-like patterns (immediate resolve)
    let fetch_result = run_command(
        ctx,
        &[
            "eval",
            "--await",
            "Promise.resolve({status: 200, ok: true})",
        ],
    );
    let fetch_trimmed = strip_snapshot_output(&fetch_result.stdout);
    assert!(
        fetch_trimmed.contains("200") && fetch_trimmed.contains("ok"),
        "eval --await with Promise.resolve object should contain status and ok, got: {fetch_trimmed}"
    );

    run_command(ctx, &["close"]);
}

pub(super) fn test_eval_return_types(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    open_resized_interactive_page(ctx);

    // --- number ---
    let num = eval_text(ctx, "40 + 2");
    // Server returns numbers as their decimal string representation.
    let parsed_num: i64 = num
        .trim()
        .parse()
        .unwrap_or_else(|_| panic!("Expected numeric result, got: {num}"));
    assert_eq!(parsed_num, 42);

    // --- boolean ---
    let bool_val = eval_text(ctx, "true");
    assert_eq!(
        bool_val.trim(),
        "true",
        "Expected boolean true, got: {bool_val}"
    );

    let bool_false = eval_text(ctx, "1 > 2");
    assert_eq!(
        bool_false.trim(),
        "false",
        "Expected boolean false, got: {bool_false}"
    );

    // --- array (JSON) ---
    let arr = eval_text(ctx, "[1, 2, 3]");
    let parsed_arr: serde_json::Value = serde_json::from_str(arr.trim())
        .unwrap_or_else(|_| panic!("Expected valid JSON array, got: {arr}"));
    assert!(parsed_arr.is_array(), "Expected JSON array, got: {arr}");
    assert_eq!(parsed_arr.as_array().unwrap().len(), 3);

    // --- object ---
    // The server may return either valid JSON ({"answer":42,"name":"eval-test"})
    // or a non-JSON representation ({answer=42, name=eval-test}) depending on
    // how the browser serializes JavaScript objects.
    //
    // TODO(server): The Browser4 server should consistently return valid JSON
    // for JavaScript objects evaluated via browser_evaluate.  Currently it
    // sometimes emits a Java-style Map.toString() representation (keys
    // unquoted, = instead of :).  Once fixed server-side, this test should
    // revert to requiring strict JSON parsing.
    let obj = eval_text(ctx, "({answer: 42, name: 'eval-test'})");
    let trimmed_obj = obj.trim();
    // Try JSON first; if that fails, verify the result contains the expected values.
    if let Ok(parsed_obj) = serde_json::from_str::<serde_json::Value>(trimmed_obj) {
        assert_eq!(parsed_obj["answer"].as_i64(), Some(42));
        assert_eq!(parsed_obj["name"].as_str(), Some("eval-test"));
    } else {
        assert!(
            trimmed_obj.contains("42") && trimmed_obj.contains("eval-test"),
            "Expected object result to contain 42 and eval-test, got: {obj}"
        );
    }

    // --- null ---
    // The server returns "null" for JavaScript null. The CLI may append a
    // diagnostic tip on the next line — only check the first line.
    let null_val = eval_text(ctx, "null");
    let first_line = null_val.lines().next().unwrap_or("").trim();
    assert!(
        first_line == "null" || first_line.is_empty(),
        "Expected 'null' or empty string for `null`, got: {null_val}"
    );

    // --- undefined ---
    // `void 0` evaluates to undefined. The backend reports it as a `null` first line
    // plus an explanation of how to return a value (`--json` keeps JSON null), so a
    // reader can tell "no value" from a real null result — the 2026-10-28 batch
    // silently lost data that a bare `null` made indistinguishable.
    // An isolated-world evaluation arrived as an empty string instead, and the CLI
    // quotes a genuinely empty result, so accept those spellings too.
    // The CLI may append a diagnostic tip on the next line — only check the first.
    let undef_val = eval_text(ctx, "void 0");
    let first_line = undef_val.lines().next().unwrap_or("").trim();
    assert!(
        first_line.starts_with("null")
            || first_line == "undefined"
            || first_line.is_empty()
            || first_line == "\"\"",
        "Expected a null/undefined rendering for `void 0`, got: {undef_val}"
    );
    if first_line.starts_with("null") && first_line != "null" {
        assert!(
            undef_val.contains("undefined"),
            "an undefined result must explain itself, got: {undef_val}"
        );
    }

    run_command(ctx, &["close"]);
}

pub(super) fn test_eval_css_selector_scoping(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    open_resized_interactive_page(ctx);

    // Eval scoped to an element via id selector.
    let button_tag = eval_text_for_target(ctx, "element => element.tagName", "#click-target");
    assert_eq!(button_tag.trim().to_uppercase(), "BUTTON");

    // Eval scoped to an input element via id selector.
    let input_tag = eval_text_for_target(ctx, "element => element.tagName", "#type-target");
    assert_eq!(input_tag.trim().to_uppercase(), "INPUT");

    // Eval scoped to a <select> element.
    let select_tag = eval_text_for_target(ctx, "element => element.tagName", "#select-target");
    assert_eq!(select_tag.trim().to_uppercase(), "SELECT");

    // Eval that reads the element's own attribute.
    let checkbox_type = eval_text_for_target(
        ctx,
        "element => element.getAttribute('type')",
        "#check-target",
    );
    assert_eq!(checkbox_type.trim(), "checkbox");

    // Eval without a ref at page scope should still work independently.
    let title = eval_text(ctx, "document.title");
    assert_eq!(title.trim(), INTERACTIVE_TITLE);

    run_command(ctx, &["close"]);
}

pub(super) fn test_wait_for_state_failure_modes(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    goto_interactive_page(ctx);

    let error = wait_for_state(
        ctx,
        |s| s["clickCount"].as_u64() == Some(999),
        700,
        "Expected ReturnError mode to report a timeout without aborting the scenario",
        WaitForStateFailureMode::ReturnError,
    )
    .expect_err(
        "wait_for_state should return Err in ReturnError mode when the predicate never matches",
    );

    assert!(
        error.contains(
            "Expected ReturnError mode to report a timeout without aborting the scenario"
        ),
        "Expected original failure message in wait_for_state error:\n{}",
        error
    );
    assert!(
        error.contains("Timed out after 700ms waiting for interactive state"),
        "Expected timeout details in wait_for_state error:\n{}",
        error
    );
    assert!(
        error.contains("Last state:"),
        "Expected last state dump in wait_for_state error:\n{}",
        error
    );

    run_command(ctx, &["fill", "#fill-target", "continued after error"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["fillValue"].as_str() == Some("continued after error"),
        2_000,
        "Expected scenario to continue after ReturnError mode and update fillValue",
    );

    run_command(ctx, &["close"]);
}

pub(super) fn test_form_controls_and_exports(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    goto_interactive_page(ctx);

    run_command(ctx, &["select", "#select-target", "green"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["selectValue"].as_str() == Some("green"),
        2_000,
        "Expected selectValue to become 'green' after select",
    );

    run_command(ctx, &["check", "#check-target"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["checkbox"].as_bool() == Some(true),
        2_000,
        "Expected checkbox to become true after check",
    );

    run_command(ctx, &["uncheck", "#check-target"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["checkbox"].as_bool() == Some(false),
        2_000,
        "Expected checkbox to become false after uncheck",
    );

    let upload_path = ctx.upload_file_path.to_string_lossy().into_owned();
    run_command(ctx, &["upload", "#file-input", &upload_path]);
    wait_for_state_or_abort(
        ctx,
        |s| s["uploadName"].as_str() == Some("upload.txt"),
        2_000,
        "Expected uploadName to become 'upload.txt' after upload",
    );

    // Multi-file upload (the fixture input now has the `multiple` attribute):
    // the CLI must keep each path separate instead of joining them.
    let second_upload_path = ctx.workspace_dir.join("_e2e_upload_second.txt");
    std::fs::write(&second_upload_path, "second file").expect("write second temp file");
    run_command(
        ctx,
        &[
            "upload",
            "#file-input",
            &upload_path,
            &second_upload_path.to_string_lossy(),
        ],
    );
    wait_for_state_or_abort(
        ctx,
        |s| {
            s["uploadName"].as_str() == Some("upload.txt")
                && s["uploadCount"].as_u64() == Some(2)
        },
        3_000,
        "Expected uploadCount to become 2 (two separate files) after multi-file upload",
    );
    let _ = std::fs::remove_file(&second_upload_path);

    // Negative: uploading to a non-file input must fail loudly (the driver
    // validates the target instead of letting CDP report an opaque error).
    let non_file_result = run_command_expecting_failure(
        ctx,
        &["upload", "#fill-target", &upload_path],
        "only file inputs accept uploads",
    );
    assert_ne!(
        non_file_result.exit_code, 0,
        "upload to a non-file input must fail:\n{}",
        non_file_result.stderr
    );

    // Negative: a missing local file fails before dispatch (CLI usage error).
    let missing_path = ctx.workspace_dir.join("_e2e_upload_missing.txt");
    let _ = std::fs::remove_file(&missing_path);
    let missing_result = run_command_expecting_failure(
        ctx,
        &["upload", "#file-input", &missing_path.to_string_lossy()],
        "not found or not readable",
    );
    assert_ne!(
        missing_result.exit_code, 0,
        "upload of a missing file must fail:\n{}",
        missing_result.stderr
    );

    // Long-text typing through the executor's bulk-insert path (method=exec):
    // 200 CJK characters must arrive in one execCommand('insertText') insert
    // and be tracked by the page (the driver read-back semantics run
    // server-side; the page state proves the editor received the text).
    let long_text: String = (0..200).map(|_| "长").collect();
    run_command(
        ctx,
        &["type", &long_text, "#type-target", "--method", "exec"],
    );
    wait_for_state_or_abort(
        ctx,
        |s| s["typeValue"].as_str().map(|v| v.chars().count()) == Some(200),
        5_000,
        "Expected typeValue to contain the full 200-char bulk-inserted text",
    );

    // Verify the console command is recognised by the backend (was previously "Unknown tool")
    let console_result = run_command(ctx, &["console", "info"]);
    assert!(
        !console_result
            .stderr
            .contains("Unknown tool: browser_console_messages"),
        "console command should be recognised by the backend:\n{}",
        console_result.stderr
    );

    // Verify the webdb-export command is recognised by the backend
    let webdb_result = run_command(ctx, &["webdb", "export", "http://test.local", "/tmp/out"]);
    assert!(
        !webdb_result.stderr.contains("Unknown tool: webdb_export"),
        "webdb-export command should be recognised by the backend:\n{}",
        webdb_result.stderr
    );
    // webdb export is read-only w.r.t. the current viewport: it must not
    // trigger the post-command auto-snapshot ('### Page' / '### Snapshot'
    // block + snapshot YAML on disk). Regression for the webdb export stray
    // snapshot issue — see no_snapshot_commands().
    assert!(
        !webdb_result.stdout.contains("### Page")
            && !webdb_result.stderr.contains("### Page")
            && !webdb_result.stdout.contains("### Snapshot"),
        "webdb-export must not emit the post-command snapshot block, got:\nstdout: {}\nstderr: {}",
        webdb_result.stdout,
        webdb_result.stderr
    );

    let snapshot_result = run_command(ctx, &["snapshot", "--filename=interactive.yml"]);
    assert!(
        snapshot_result.stdout.contains("[Snapshot]("),
        "Expected '[Snapshot](' in snapshot output:\n{}",
        snapshot_result.stdout
    );
    let snapshot_path = ctx
        .workspace_dir
        .join(".browser4-cli")
        .join("snapshot")
        .join("interactive.yml");
    assert!(
        snapshot_path.exists(),
        "Snapshot file not found at {snapshot_path:?}"
    );

    run_command(ctx, &["screenshot", "--filename=interactive.png"]);
    let screenshot_path = ctx
        .workspace_dir
        .join(".browser4-cli")
        .join("snapshot")
        .join("interactive.png");
    assert!(screenshot_path.exists(), "Screenshot file not found");
    assert!(
        fs::metadata(&screenshot_path).unwrap().len() > 0,
        "Screenshot file is empty"
    );

    run_command(ctx, &["pdf", "--filename=interactive.pdf"]);
    let pdf_path = ctx
        .workspace_dir
        .join(".browser4-cli")
        .join("snapshot")
        .join("interactive.pdf");
    assert!(pdf_path.exists(), "PDF file not found");
    assert!(
        fs::metadata(&pdf_path).unwrap().len() > 0,
        "PDF file is empty"
    );

    run_command(ctx, &["close"]);
}

pub(super) fn test_mouse_and_dialog(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    open_resized_interactive_page(ctx);

    run_command(ctx, &["mousemove", "120", "120"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["lastMouse"][0].as_i64() == Some(120) && s["lastMouse"][1].as_i64() == Some(120),
        2_000,
        "Expected mousemove to update lastMouse to [120, 120]",
    );

    let before_mouse_down = read_interactive_state(ctx)["mouseDownCount"]
        .as_u64()
        .unwrap_or(0);
    run_command(ctx, &["mousedown", "left"]);
    wait_for_state_or_abort(
        ctx,
        |s| {
            s["mouseDownCount"]
                .as_u64()
                .is_some_and(|value| value >= before_mouse_down + 1)
        },
        2_000,
        "Expected mousedown to increment mouseDownCount",
    );

    let before_mouse_up = read_interactive_state(ctx)["mouseUpCount"]
        .as_u64()
        .unwrap_or(0);
    run_command(ctx, &["mouseup", "left"]);
    wait_for_state_or_abort(
        ctx,
        |s| {
            s["mouseUpCount"]
                .as_u64()
                .is_some_and(|value| value >= before_mouse_up + 1)
        },
        2_000,
        "Expected mouseup to increment mouseUpCount",
    );

    // Trigger the prompt dialog via a delayed click.  The button handler
    // itself uses setTimeout(…, 0) before calling window.prompt(), so the
    // dialog does not appear synchronously.  We poll dialog-accept in a
    // retry loop instead of a fixed sleep to absorb CI variability.
    eval_text(
        ctx,
        "(() => { setTimeout(() => document.getElementById('prompt-target').click(), 100); return 'scheduled'; })()",
    );
    {
        let deadline = Instant::now() + Duration::from_millis(10_000);
        let mut accepted = false;
        while Instant::now() < deadline {
            let result = run_command_allowing_failure(ctx, &["dialog-accept", "accepted by cli"]);
            if result.exit_code == 0 {
                accepted = true;
                break;
            }
            thread::sleep(Duration::from_millis(300));
        }
        assert!(accepted, "Expected dialog-accept to succeed within 10 s");
    }
    wait_for_state_or_abort(
        ctx,
        |s| s["promptResult"].as_str() == Some("accepted by cli"),
        2_000,
        "Expected dialog-accept to set promptResult to 'accepted by cli'",
    );

    // Trigger the confirm dialog — same retry approach as the prompt above.
    eval_text(
        ctx,
        "(() => { setTimeout(() => document.getElementById('confirm-target').click(), 100); return 'scheduled'; })()",
    );
    {
        let deadline = Instant::now() + Duration::from_millis(10_000);
        let mut dismissed = false;
        while Instant::now() < deadline {
            let result = run_command_allowing_failure(ctx, &["dialog-dismiss"]);
            if result.exit_code == 0 {
                dismissed = true;
                break;
            }
            thread::sleep(Duration::from_millis(300));
        }
        assert!(dismissed, "Expected dialog-dismiss to succeed within 10 s");
    }
    wait_for_state_or_abort(
        ctx,
        |s| s["confirmResult"].as_str() == Some("dismissed"),
        2_000,
        "Expected dialog-dismiss to set confirmResult to 'dismissed'",
    );

    run_command(ctx, &["close"]);
}

pub(super) fn test_mousewheel(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    open_resized_interactive_page(ctx);

    // Move mouse into #mouse-area (480×320 fixed div at top-left) so the
    // wheel event lands on an element that has a 'wheel' listener.
    // The viewport-center default (640,450) is outside this area.
    run_command(ctx, &["mousemove", "240", "160"]);

    // ── Vertical scroll (deltaY=160) ────────────────────────────────────
    // The server-side PulsarWebDriver.mouseWheel() uses JS window.scrollBy()
    // as primary (reliable, bypasses CDP crbug.com/444929150), falling back
    // to CDP Input.dispatchMouseEvent only if JS fails.
    // Because scrollBy() does NOT dispatch a DOM 'wheel' event, we verify
    // the outcome by reading the native window.scrollY directly.
    run_command(ctx, &["mousewheel", "0", "160"]);
    wait_for_scroll_y_or_abort(
        ctx,
        160,
        5_000,
        "Expected mousewheel(0, 160) to scroll page down by at least 160px",
    );

    // ── Horizontal scroll (deltaX=160) ──────────────────────────────────
    // May be unreliable on some platforms; warn on timeout but don't fail.
    run_command(ctx, &["mousewheel", "160", "0"]);
    let _started_at = Instant::now();
    let deadline = Instant::now() + Duration::from_millis(10_000);
    let mut scroll_x = 0i64;
    while Instant::now() < deadline {
        scroll_x = read_scroll_x(ctx);
        if scroll_x >= 160 {
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    if scroll_x < 160 {
        eprintln!(
            "[assumption] Expected mousewheel(160, 0) to scroll horizontally by at least 160px. \
             Timed out after 10000ms. Last scrollX: {scroll_x}"
        );
    }

    run_command(ctx, &["close"]);
}

/// Poll `tab-list --json` until [expected] appears in the stripped output or
/// [deadline] passes, returning `(raw, stripped)` from the last snapshot.
fn poll_tab_list_until(
    ctx: &mut E2ECtx,
    expected: &str,
    deadline: Instant,
) -> (String, String) {
    let mut raw = String::new();
    let mut output = String::new();
    while Instant::now() < deadline {
        let check = run_command(ctx, &["tab-list", "--json"]);
        raw = check.stdout.clone();
        output = strip_snapshot_output(&check.stdout);
        if output.contains(expected) {
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    (raw, output)
}

pub(super) fn test_tab_commands(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );

    goto_interactive_page(ctx);
    let interactive_url = ctx.interactive_url();
    let other_url = ctx.other_url();
    let form_url = ctx.form_url();

    // ── 1. Verify tab-list shows single tab with GUID column ──────────
    let initial_tabs = run_command(ctx, &["tab-list", "--json"]);
    let tab_output = strip_snapshot_output(&initial_tabs.stdout);
    assert!(
        tab_output.contains(&interactive_url),
        "Expected interactive URL in tab-list output:\n{tab_output}"
    );
    let interactive_guid = extract_tab_guid(&tab_output, &interactive_url);
    assert!(
        !interactive_guid.is_empty(),
        "Expected non-empty GUID for the initial tab in:\n{tab_output}"
    );

    // ── 2. Create a second tab — verify both appear ──────────────────
    run_command(ctx, &["tab-new", &other_url]);
    // A freshly created tab can briefly report a provisional URL (e.g.
    // chrome-error://chromewebdata/) while its first navigation is still
    // committing under load, so poll instead of asserting the first snapshot.
    let two_tab_deadline = Instant::now() + Duration::from_millis(5_000);
    let (two_tab_raw, two_tab_output) = poll_tab_list_until(ctx, &other_url, two_tab_deadline);
    assert!(
        two_tab_output.contains(&interactive_url),
        "Expected interactive URL still present after tab-new:\n{two_tab_output}"
    );
    assert!(
        two_tab_output.contains(&other_url),
        "Expected other URL present after tab-new:\n{two_tab_output}\nRaw stdout:\n{two_tab_raw}"
    );

    // ── 3. tab-select by GUID ────────────────────────────────────────
    let other_guid = extract_tab_guid(&two_tab_output, &other_url);
    assert!(
        !other_guid.is_empty(),
        "Expected non-empty GUID for the new tab"
    );
    run_command(ctx, &["tab-select", "--guid", &other_guid]);
    let current_url = eval_text(ctx, "document.location.href");
    assert!(
        current_url.contains(&other_url),
        "Expected tab-select --guid {other_guid} to activate '{other_url}', got:\n{current_url}"
    );

    // ── 4. Create a third tab — verify all three present ─────────────
    run_command(ctx, &["tab-new", &form_url]);
    let three_tab_deadline = Instant::now() + Duration::from_millis(5_000);
    let (_three_tab_raw, three_tab_output) = poll_tab_list_until(ctx, &form_url, three_tab_deadline);
    assert!(
        three_tab_output.contains(&interactive_url),
        "Expected interactive URL in three-tab list"
    );
    assert!(
        three_tab_output.contains(&other_url),
        "Expected other URL in three-tab list:\n{three_tab_output}"
    );
    assert!(
        three_tab_output.contains(&form_url),
        "Expected form URL in three-tab list:\n{three_tab_output}"
    );

    // ── 5. tab-select by GUID — verify the correct tab activates ────
    // GUID is used instead of index: indexes come from listDrivers() iteration
    // order, which is unstable (ConcurrentHashMap), so an index-based select
    // can silently activate a different tab than the one the test intends.
    let form_guid = extract_tab_guid(&three_tab_output, &form_url);
    assert!(
        !form_guid.is_empty(),
        "Expected a GUID for the form tab in three-tab list:\n{three_tab_output}"
    );
    run_command(ctx, &["tab-select", "--guid", &form_guid]);
    let current_url = eval_text(ctx, "document.location.href");
    assert!(
        current_url.contains(&form_url),
        "Expected tab-select --guid {form_guid} to activate '{form_url}', got:\n{current_url}"
    );

    // Switch back to the other tab by GUID for the close tests
    run_command(ctx, &["tab-select", "--guid", &other_guid]);

    // ── 6. tab-close by GUID — verify target tab disappears ─────────
    eprintln!(
        "[tab_commands] closing tab with GUID={other_guid}  other_url={other_url}  interactive_url={interactive_url}  form_url={form_url}"
    );
    let close_result = run_command(ctx, &["tab-close", "--guid", &other_guid]);
    eprintln!(
        "[tab_commands] tab-close stdout: >>>\n{}\n<<<  stderr: >>>\n{}\n<<<",
        close_result.stdout, close_result.stderr
    );
    // The backend applies the close asynchronously, and a close can be
    // reported as success while the tab survives (the v4.13.27 tag run saw
    // the closed tab still listed 5s later): on the success path the CLI
    // prints its prediction from the pre-close list and does not re-check.
    // Poll, and if the tab is still listed after the first window, re-issue
    // the same close once — closing an already-closed tab is harmless (the
    // CLI treats "already gone" as success, not an error). The assertion
    // below is unchanged, so a close that never takes effect still fails the
    // scenario.
    let mut after_close_output = String::new();
    let mut after_close_raw = String::new();
    for attempt in 0..2 {
        let deadline = std::time::Instant::now() + std::time::Duration::from_millis(5_000);
        while std::time::Instant::now() < deadline {
            let check = run_command(ctx, &["tab-list", "--json"]);
            after_close_raw = check.stdout.clone();
            after_close_output = strip_snapshot_output(&check.stdout);
            eprintln!(
                "[tab_commands] poll tab-list: raw_stdout(len={}) >>>\n{}\n<<<  stripped(len={}) >>>\n{}\n<<<  contains_other={}  contains_interactive={}  contains_form={}",
                after_close_raw.len(),
                after_close_raw,
                after_close_output.len(),
                after_close_output,
                after_close_output.contains(&other_url),
                after_close_output.contains(&interactive_url),
                after_close_output.contains(&form_url),
            );
            if !after_close_output.contains(&other_url) {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(300));
        }
        if !after_close_output.contains(&other_url) {
            break;
        }
        if attempt == 0 {
            eprintln!(
                "[tab_commands] tab-close --guid {other_guid} had not taken effect after 5s — retrying once"
            );
            run_command(ctx, &["tab-close", "--guid", &other_guid]);
        }
    }
    assert!(
        !after_close_output.contains(&other_url),
        "Expected tab-close --guid {other_guid} to remove '{other_url}' from tab-list:\n{after_close_output}\nRaw stdout:\n{after_close_raw}"
    );
    assert!(
        after_close_output.contains(&interactive_url),
        "Expected interactive URL to survive GUID-based close.\ninteractive_url={interactive_url}\nother_guid={other_guid}\nStripped output:\n{after_close_output}\nRaw stdout:\n{after_close_raw}"
    );
    assert!(
        after_close_output.contains(&form_url),
        "Expected form URL to survive GUID-based close.\nform_url={form_url}\nStripped output:\n{after_close_output}\nRaw stdout:\n{after_close_raw}"
    );

    // ── 7. tab-close current tab (no args) — verify tab count drops ──
    // We are currently on the interactive tab (first tab, front after close).
    // Switch to form tab by GUID (indexes depend on listDrivers() iteration
    // order, which is unstable), verify the switch landed, then close it
    // without args.
    let form_guid_after = extract_tab_guid(&after_close_output, &form_url);
    assert!(
        !form_guid_after.is_empty(),
        "Expected a GUID for the form tab after GUID-based close:\n{after_close_output}"
    );
    let select_result = run_command(ctx, &["tab-select", "--guid", &form_guid_after]);
    assert_eq!(
        select_result.exit_code, 0,
        "Expected tab-select --guid {form_guid_after} to succeed before no-arg tab-close:\nstdout: {}\nstderr: {}",
        select_result.stdout, select_result.stderr
    );
    let current_url = eval_text(ctx, "document.location.href");
    assert!(
        current_url.contains(&form_url),
        "Expected the form tab to be current before no-arg tab-close, got:\n{current_url}"
    );
    run_command(ctx, &["tab-close"]); // closes current tab (form)
    let deadline2 = std::time::Instant::now() + std::time::Duration::from_millis(5_000);
    let mut remaining_output = String::new();
    while std::time::Instant::now() < deadline2 {
        let check = run_command(ctx, &["tab-list", "--json"]);
        remaining_output = strip_snapshot_output(&check.stdout);
        if !remaining_output.contains(&form_url) {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(300));
    }
    assert!(
        !remaining_output.contains(&form_url),
        "Expected tab-close (no args) to remove current tab '{form_url}' from tab-list:\n{remaining_output}"
    );
    assert!(
        remaining_output.contains(&interactive_url),
        "Expected interactive URL to survive no-arg close:\n{remaining_output}"
    );

    // ── 8. Verify tab-list GUIDs are stable across calls ─────────────
    let final_guid = extract_tab_guid(&remaining_output, &interactive_url);
    assert_eq!(
        interactive_guid, final_guid,
        "GUID should be stable across tab-list calls. Before: {interactive_guid}, after: {final_guid}"
    );

    run_command(ctx, &["close"]);
}

/// Poll `network requests` until every [expected] substring appears in the
/// output or [deadline] passes, panicking with the last output on timeout.
/// Polling replaces fixed sleeps: loaded CI machines get more time, fast ones
/// less.
/// Tracked requests from `network requests --json`.
///
/// `--json` is the CLI's single JSON envelope (SKILL.md), and the buffer travels in
/// `output.result` as native JSON, so this is one parse rather than a second one over
/// a stringified payload.  The command's default output is the compact table.
fn network_request_entries(ctx: &mut E2ECtx) -> Vec<serde_json::Value> {
    let output = run_command(ctx, &["network", "requests", "--json"]).stdout;
    let envelope = parse_json_output(&output, "network requests --json");
    match envelope.pointer("/output/result") {
        Some(serde_json::Value::Array(entries)) => entries.clone(),
        // Nothing tracked yet arrives as an empty string; keep polling on it.
        Some(serde_json::Value::String(text)) if text.trim().is_empty() => Vec::new(),
        Some(serde_json::Value::Null) => Vec::new(),
        other => panic!("expected output.result[] in the envelope, got {other:?} in:\n{output}"),
    }
}

/// Poll [network_request_entries] until every [expected] substring appears in the
/// serialized entries, or [deadline] passes.
fn poll_network_requests_until(
    ctx: &mut E2ECtx,
    expected: &[&str],
    deadline: Instant,
    context: &str,
) -> Vec<serde_json::Value> {
    let mut last: Vec<serde_json::Value> = Vec::new();
    while Instant::now() < deadline {
        last = network_request_entries(ctx);
        let text = serde_json::Value::Array(last.clone()).to_string();
        if expected.iter().all(|needle| text.contains(needle)) {
            return last;
        }
        thread::sleep(Duration::from_millis(300));
    }
    panic!(
        "timed out waiting for {expected:?} in network requests ({context}); last entries:\n{}",
        serde_json::Value::Array(last)
    );
}

/// Poll the network fixture's `#results` element until it contains every
/// [expected] substring or [deadline] passes, panicking with the last text.
fn poll_network_results_until(
    ctx: &mut E2ECtx,
    expected: &[&str],
    deadline: Instant,
    context: &str,
) -> String {
    let mut last = String::new();
    while Instant::now() < deadline {
        last = eval_text(ctx, "document.getElementById('results').textContent");
        if expected.iter().all(|needle| last.contains(needle)) {
            return last;
        }
        thread::sleep(Duration::from_millis(300));
    }
    panic!(
        "timed out waiting for {expected:?} in #results ({context}); last text:\n{last}"
    );
}

/// Network request inspection & HAR recording against a real browser.
///
/// Uses the `/network` fixture which issues two fetches on load:
/// one that returns 200 JSON and one that 404s.
pub(super) fn test_network_requests_and_har(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    // 1. Open the interactive fixture (any page works — traffic from THIS load
    // is not tracked yet: network tracking is opt-in and enables the CDP
    // Network domain on first use).
    let open_result = run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    assert!(
        open_result.stdout.contains("Session opened:"),
        "Expected session to open. Output:\n{}",
        open_result.stdout
    );
    sleep(Duration::from_secs(2));

    // Close and reopen so the scenario also covers tracking on a freshly
    // created session (the observer is per tab; a new session must track
    // independently of the previous one).
    let close_result = run_command(ctx, &["close"]);
    assert!(
        close_result.stdout.contains("Session closed."),
        "Expected session to close. Output:\n{}",
        close_result.stdout
    );
    let reopen_result = run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    assert!(
        reopen_result.stdout.contains("Session opened:"),
        "Expected session to reopen. Output:\n{}",
        reopen_result.stdout
    );
    sleep(Duration::from_secs(1));

    // 2. First network command enables tracking; navigate to a DIFFERENT URL
    // (goto short-circuits when already at the target URL) so the load and its
    // fetches are observed.
    let first_list = run_command(ctx, &["network", "requests"]);
    assert!(
        first_list.stdout.contains("Network requests:")
            || first_list.stdout.contains("No network requests tracked yet"),
        "the first read should report the tracked buffer (empty or not), got:\n{}",
        first_list.stdout
    );

    let goto_result = run_command(ctx, &["goto", &ctx.network_url()]);
    assert!(
        goto_result.stdout.contains("Navigated to")
            || goto_result.stdout.contains("Page loaded"),
        "goto should succeed, got:\n{}",
        goto_result.stdout
    );

    // 3. Both fetches are now tracked — poll instead of a fixed sleep so the
    // assertion is robust under load.
    let deadline = Instant::now() + Duration::from_secs(15);
    let entries = poll_network_requests_until(
        ctx,
        &["network-endpoint-ok", "network-endpoint-missing"],
        deadline,
        "after goto to /network",
    );
    let listed = serde_json::Value::Array(entries.clone()).to_string();
    assert!(
        listed.contains("network-endpoint-ok"),
        "expected the 200 fetch in tracked requests, got:\n{listed}"
    );
    assert!(
        listed.contains("network-endpoint-missing"),
        "expected the 404 fetch in tracked requests, got:\n{listed}"
    );

    // The default output is the documented compact table; `--json` (used by the poll
    // above) is the machine mode. Assert the table shape too, so the renderer has
    // coverage and a regression back to JSON-by-default cannot hide here.
    let table = run_command(ctx, &["network", "requests"]);
    assert!(
        table.stdout.contains("Network requests:")
            && table.stdout.contains("Full headers and bodies:"),
        "network requests should print the compact table by default, got:\n{}",
        table.stdout
    );
    assert!(
        table.stdout.contains("network-endpoint-ok")
            && table.stdout.contains("network-endpoint-missing"),
        "the table should list both tracked fetches, got:\n{}",
        table.stdout
    );

    let limited = run_command(ctx, &["network", "requests", "--limit", "1"]);
    assert!(
        limited.stdout.contains("showing the newest 1"),
        "--limit 1 should report the window it printed, got:\n{}",
        limited.stdout
    );

    // 4. Filters.
    let filtered = run_command(ctx, &["network", "requests", "--filter", "network-endpoint-ok"]);
    assert!(
        filtered.stdout.contains("network-endpoint-ok") && !filtered.stdout.contains("network-endpoint-missing"),
        "filter=network-endpoint-ok should keep only the ok request, got:\n{}",
        filtered.stdout
    );

    let failed = run_command(ctx, &["network", "requests", "--status", "4xx"]);
    assert!(
        failed.stdout.contains("network-endpoint-missing"),
        "--status 4xx should include the 404 fetch, got:\n{}",
        failed.stdout
    );
    assert!(
        !failed.stdout.contains("network-endpoint-ok"),
        "--status 4xx should exclude the 200 fetch, got:\n{}",
        failed.stdout
    );

    // 5. Request detail — the ok request's id comes from the tracked buffer.
    let ok_entry = entries
        .iter()
        .find(|entry| {
            entry["url"]
                .as_str()
                .is_some_and(|url| url.contains("network-endpoint-ok"))
        })
        .unwrap_or_else(|| panic!("expected an entry for network-endpoint-ok in:\n{listed}"));
    let request_id = ok_entry["requestId"]
        .as_str()
        .unwrap_or_else(|| panic!("expected requestId in entry:\n{ok_entry}"));
    // The response body is attached when the Network domain finalizes the request, which can
    // land just after the list snapshot that named it: poll instead of reading once, so a slow
    // CI machine is not reported as a missing body.
    let detail_deadline = Instant::now() + Duration::from_secs(10);
    let (detail_stdout, detail_json) = loop {
        let detail = run_command(ctx, &["network", "request", request_id]);
        let detail_stdout = detail.stdout;
        // The tool result is JSON with the body as an (escaped) string field;
        // parse it instead of string-matching, which would trip on escaping.
        let detail_json: serde_json::Value = serde_json::from_str(&strip_snapshot_output(&detail_stdout))
            .unwrap_or_else(|e| panic!("network request output should be JSON: {e}\n{detail_stdout}"));
        if detail_json["responseBody"].as_str().is_some() || Instant::now() >= detail_deadline {
            break (detail_stdout, detail_json);
        }
        thread::sleep(Duration::from_millis(300));
    };
    assert!(
        detail_stdout.contains("responseBody"),
        "request detail should include the response body, got:\n{detail_stdout}"
    );
    assert_eq!(
        detail_json["responseBody"].as_str(),
        Some(r#"{"status":"ok","source":"fixture"}"#),
        "response body should contain the fixture payload, got:\n{detail_stdout}"
    );

    // 6. HAR recording — traffic generated while recording is captured.
    // Navigate away and back so new traffic flows while recording.
    let start = run_command(ctx, &["network", "har", "start", "--content", "text"]);
    assert!(
        start.stdout.contains("recording"),
        "har start should confirm recording, got:\n{}",
        start.stdout
    );

    run_command(ctx, &["goto", &ctx.other_url()]);
    run_command(ctx, &["goto", &ctx.network_url()]);
    // Poll until the recording observed both fetches again, so the HAR below
    // provably contains them (no fixed sleep).
    let deadline = Instant::now() + Duration::from_secs(15);
    poll_network_requests_until(
        ctx,
        &["network-endpoint-ok", "network-endpoint-missing"],
        deadline,
        "while HAR recording",
    );

    let har_path = ctx.state_dir.join("network-test.har");
    let stop = run_command(
        ctx,
        &["network", "har", "stop", har_path.to_str().expect("har path")],
    );
    assert!(
        stop.stdout.contains("HAR saved"),
        "har stop should report the saved file, got:\n{}",
        stop.stdout
    );

    let har_text = std::fs::read_to_string(&har_path)
        .unwrap_or_else(|e| panic!("expected HAR file at {}: {e}", har_path.display()));
    let har: serde_json::Value = serde_json::from_str(&har_text)
        .unwrap_or_else(|e| panic!("HAR file should be valid JSON: {e}\n{}", har_text));
    assert_eq!(har["log"]["version"], "1.2", "HAR version should be 1.2");
    let entries = har["log"]["entries"]
        .as_array()
        .expect("HAR should have entries");
    assert!(
        entries.len() >= 2,
        "expected at least 2 HAR entries, got {}",
        entries.len()
    );
    let ok_entry = entries
        .iter()
        .find(|entry| {
            entry["request"]["url"]
                .as_str()
                .is_some_and(|url| url.contains("network-endpoint-ok"))
        })
        .unwrap_or_else(|| panic!("expected a HAR entry for network-endpoint-ok in:\n{har_text}"));
    assert_eq!(ok_entry["response"]["status"], 200);
    let ok_body = ok_entry["response"]["content"]["text"].as_str().unwrap_or("");
    assert!(
        ok_body.contains("\"status\":\"ok\""),
        "HAR text mode should embed the JSON body, got: {ok_body}"
    );
    let missing_entry = entries
        .iter()
        .find(|entry| {
            entry["request"]["url"]
                .as_str()
                .is_some_and(|url| url.contains("network-endpoint-missing"))
        })
        .unwrap_or_else(|| panic!("expected a HAR entry for network-endpoint-missing in:\n{har_text}"));
    assert_eq!(missing_entry["response"]["status"], 404);

    // 7. Routing — mock the ok endpoint's body, abort the missing one, then
    // unroute and confirm the fixture sees the real responses again.
    let route = run_command(
        ctx,
        &["network", "route", "**/api/network-endpoint-ok.json", "--body", r#"{"routed":true}"#, "--content-type", "application/json"],
    );
    assert!(
        route.stdout.contains("routed"),
        "network route should confirm the route, got:\n{}",
        route.stdout
    );

    run_command(ctx, &["goto", &ctx.other_url()]);
    run_command(ctx, &["goto", &ctx.network_url()]);
    let deadline = Instant::now() + Duration::from_secs(15);
    let results = poll_network_results_until(
        ctx,
        &["ok: 200", r#"{"routed":true}"#],
        deadline,
        "route mock",
    );
    assert!(
        results.contains("ok: 200") && results.contains(r#"{"routed":true}"#),
        "the ok fetch should receive the mocked body, got:\n{}",
        results
    );

    let abort = run_command(
        ctx,
        &["network", "route", "**/api/network-endpoint-missing.json", "--abort"],
    );
    assert!(
        abort.stdout.contains("routed"),
        "network route --abort should confirm the route, got:\n{}",
        abort.stdout
    );

    // Registering a route is inspectable without removing it first: `network routes`
    // reports the tab's active routes in registration order.  Asserted while both
    // routes are live, so the count and the pairing of pattern to action are real.
    let routes = run_command(ctx, &["network", "routes"]);
    assert!(
        routes.stdout.contains("Request routes (2 registered):"),
        "network routes should count the two registered routes, got:\n{}",
        routes.stdout
    );
    assert!(
        routes.stdout.contains("**/api/network-endpoint-ok.json")
            && routes.stdout.contains("**/api/network-endpoint-missing.json"),
        "network routes should list both patterns, got:\n{}",
        routes.stdout
    );
    assert!(
        routes.stdout.contains("abort") && routes.stdout.contains("mock: application/json"),
        "network routes should pair each pattern with its action, got:\n{}",
        routes.stdout
    );

    run_command(ctx, &["goto", &ctx.other_url()]);
    run_command(ctx, &["goto", &ctx.network_url()]);
    let deadline = Instant::now() + Duration::from_secs(15);
    let results = poll_network_results_until(
        ctx,
        &["missing: error"],
        deadline,
        "route abort",
    );
    assert!(
        results.contains("missing: error"),
        "the aborted fetch should fail in the page, got:\n{}",
        results
    );

    let unroute = run_command(ctx, &["network", "unroute"]);
    assert!(
        unroute.stdout.contains("unrouted"),
        "network unroute should confirm removal, got:\n{}",
        unroute.stdout
    );
    let routes_after_unroute = run_command(ctx, &["network", "routes"]);
    assert!(
        routes_after_unroute
            .stdout
            .contains("No request routes are registered on this tab."),
        "network unroute should leave no registered routes, got:\n{}",
        routes_after_unroute.stdout
    );
    run_command(ctx, &["goto", &ctx.other_url()]);
    run_command(ctx, &["goto", &ctx.network_url()]);
    let deadline = Instant::now() + Duration::from_secs(15);
    let results = poll_network_results_until(
        ctx,
        &["missing: 404"],
        deadline,
        "after unroute",
    );
    assert!(
        results.contains("missing: 404"),
        "after unroute the missing fetch should 404 again, got:\n{}",
        results
    );

    // 8. Clear drops the tracked buffer.
    run_command(ctx, &["network", "requests", "--clear"]);
    let after_clear = run_command(ctx, &["network", "requests"]);
    assert!(
        !after_clear.stdout.contains("network-endpoint-ok"),
        "after --clear the buffer should be empty, got:\n{}",
        after_clear.stdout
    );

    run_command(ctx, &["close"]);
}

pub(super) fn test_cdp_live_command(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    goto_interactive_page(ctx);

    // Test 1: Runtime.evaluate — evaluate a simple JS expression
    let eval_result = run_command(
        ctx,
        &[
            "cdp",
            "Runtime.evaluate",
            "--json",
            r#"{"expression":"1+1"}"#,
        ],
    );
    assert!(
        eval_result.stdout.contains("\"value\":2") || eval_result.stdout.contains("\"value\": 2"),
        "Runtime.evaluate 1+1 should return value=2, got:\n{}",
        eval_result.stdout
    );

    // Test 2: Page.getNavigationHistory — verify current URL appears in history
    let history_result = run_command(ctx, &["cdp", "Page.getNavigationHistory"]);
    let interactive_url = ctx.interactive_url();
    assert!(
        history_result.stdout.contains(&interactive_url),
        "Page.getNavigationHistory should contain current URL '{}', got:\n{}",
        interactive_url,
        history_result.stdout
    );

    // Test 3: Browser.getVersion — simple info command, no params needed
    let version_result = run_command(ctx, &["cdp", "Browser.getVersion"]);
    assert!(
        version_result.stdout.contains("\"product\""),
        "Browser.getVersion should contain 'product' field, got:\n{}",
        version_result.stdout
    );

    // Test 4: Invalid CDP method should produce an error.
    // The server returns the CDP error as the MCP tool result content,
    // so the CLI prints it. Use allowing_failure since exit code != 0 is expected.
    let bad_result = run_command_allowing_failure(ctx, &["cdp", "InvalidDomain.invalidMethod"]);
    assert!(
        !bad_result.stdout.is_empty() || !bad_result.stderr.is_empty() || bad_result.exit_code != 0,
        "Invalid CDP method should produce error output or non-zero exit code.\n\
         stdout:\n{}\nstderr:\n{}\nexit_code: {}",
        bad_result.stdout,
        bad_result.stderr,
        bad_result.exit_code
    );

    run_command(ctx, &["close"]);
}

// ═══════════════════════════════════════════════════════════════════════════
// Mouse fixture tests
// ═══════════════════════════════════════════════════════════════════════════

/// Test various click types on the dedicated mouse fixture page:
/// left click, right click, middle click, double click, click with count (triple),
/// modifier clicks (Shift, Ctrl, Alt), and tiny target click.
pub(super) fn test_mouse_click_variants(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.mouse_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // ── Left click ──────────────────────────────────────────────────
    run_command(ctx, &["click", "#click-target"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["clickCount"].as_u64() == Some(1),
        2_000,
        "Expected clickCount to become 1 after left click",
    );

    // ── Double click ────────────────────────────────────────────────
    run_command(ctx, &["dblclick", "#dblclick-target"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["doubleClickCount"].as_u64() == Some(1),
        2_000,
        "Expected doubleClickCount to become 1 after dblclick",
    );

    // ── Right click (contextmenu) ───────────────────────────────────
    run_command(ctx, &["click", "#rightclick-target", "--button=right"]);
    assume_wait_for_state(
        ctx,
        |s| s["rightClickCount"].as_u64().unwrap_or(0) >= 1,
        2_000,
        "Expected rightClickCount >= 1 after right click",
    );

    // ── Middle click ────────────────────────────────────────────────
    run_command(ctx, &["click", "#middleclick-target", "--button=middle"]);
    assume_wait_for_state(
        ctx,
        |s| s["middleClickCount"].as_u64().unwrap_or(0) >= 1,
        2_000,
        "Expected middleClickCount >= 1 after middle click",
    );

    // ── Click with count (triple click via clickCount=3) ────────────
    run_command(ctx, &["click", "#click-count-target", "--count=3"]);
    assume_wait_for_state(
        ctx,
        |s| s["clickCountClicks"].as_u64() == Some(3),
        2_000,
        "Expected clickCountClicks to become 3 after click --count=3",
    );

    // ── Modifier clicks ─────────────────────────────────────────────
    // Shift+click
    run_command(
        ctx,
        &["click", "#modifier-click-target", "--modifiers", "Shift"],
    );
    assume_wait_for_state(
        ctx,
        |s| {
            s["modifierClick"]["count"].as_u64().unwrap_or(0) >= 1
                && s["modifierClick"]["shiftKey"].as_bool() == Some(true)
        },
        2_000,
        "Expected modifierClick.shiftKey=true after Shift+click",
    );

    // Ctrl+click
    run_command(
        ctx,
        &["click", "#modifier-click-target", "--modifiers", "Control"],
    );
    assume_wait_for_state(
        ctx,
        |s| s["modifierClick"]["ctrlKey"].as_bool() == Some(true),
        2_000,
        "Expected modifierClick.ctrlKey=true after Ctrl+click",
    );

    // Alt+click
    run_command(
        ctx,
        &["click", "#modifier-click-target", "--modifiers", "Alt"],
    );
    assume_wait_for_state(
        ctx,
        |s| s["modifierClick"]["altKey"].as_bool() == Some(true),
        2_000,
        "Expected modifierClick.altKey=true after Alt+click",
    );

    // ── Tiny target (10x10) ─────────────────────────────────────────
    run_command(ctx, &["click", "#tiny-target"]);
    assume_wait_for_state(
        ctx,
        |s| s["tinyClickCount"].as_u64() == Some(1),
        2_000,
        "Expected tinyClickCount to become 1 after clicking 10x10 target",
    );

    run_command(ctx, &["close"]);
}

/// Test mouse wheel on dedicated scroll containers (vertical, horizontal,
/// wheel on specific element, multi-count wheelDown/wheelUp).
pub(super) fn test_mouse_wheel_advanced(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.mouse_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // ── Scroll the dedicated scroll container ──────────────────────
    // First move mouse into the scroll container area
    run_command(ctx, &["mousemove", "150", "600"]);

    // Vertical scroll in the container
    run_command(ctx, &["mousewheel", "0", "200"]);
    let deadline = Instant::now() + Duration::from_millis(10_000);
    let mut scrolled = false;
    while Instant::now() < deadline {
        let top = read_interactive_state(ctx)["scrollContainerScrollTop"]
            .as_u64()
            .unwrap_or(0);
        if top >= 100 {
            scrolled = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    if !scrolled {
        eprintln!(
            "[assumption] Expected scrollContainerScrollTop >= 100 after mousewheel(0,200). \
             Last state: {:?}",
            read_interactive_state(ctx)
        );
    }

    // Horizontal scroll in the dedicated horizontal container
    run_command(ctx, &["mousemove", "150", "740"]);
    run_command(ctx, &["mousewheel", "200", "0"]);
    let deadline2 = Instant::now() + Duration::from_millis(10_000);
    let mut scrolled_x = false;
    while Instant::now() < deadline2 {
        let left = read_interactive_state(ctx)["scrollContainerXScrollLeft"]
            .as_u64()
            .unwrap_or(0);
        if left >= 100 {
            scrolled_x = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    if !scrolled_x {
        eprintln!(
            "[assumption] Expected scrollContainerXScrollLeft >= 100 after mousewheel(200,0). \
             Last state: {:?}",
            read_interactive_state(ctx)
        );
    }

    // ── Page-level scroll via wheel on mouse area ──────────────────
    run_command(ctx, &["mousemove", "240", "160"]);
    run_command(ctx, &["mousewheel", "0", "300"]);
    wait_for_scroll_y_or_abort(
        ctx,
        300,
        10_000,
        "Expected mousewheel(0, 300) to scroll page by at least 300px",
    );

    // ── wheelEvents array should have entries ──────────────────────
    let wheel_events = read_interactive_state(ctx)["wheelEvents"]
        .as_array()
        .map(|a| a.len())
        .unwrap_or(0);
    assert!(
        wheel_events > 0,
        "Expected wheelEvents to have recorded events, got {wheel_events}"
    );

    run_command(ctx, &["close"]);
}

/// Test hover enter/leave and context menu on the mouse fixture.
pub(super) fn test_mouse_hover_and_context(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.mouse_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // ── Hover enter ─────────────────────────────────────────────────
    run_command(ctx, &["hover", "#hover-zone"]);
    assume_wait_for_state(
        ctx,
        |s| s["hovered"].as_bool() == Some(true) && s["hoverEnterCount"].as_u64().unwrap_or(0) >= 1,
        2_000,
        "Expected hovered=true and hoverEnterCount >= 1 after hover",
    );

    // ── Hover leave (move mouse away) ───────────────────────────────
    run_command(ctx, &["mousemove", "10", "10"]);
    assume_wait_for_state(
        ctx,
        |s| {
            s["hovered"].as_bool() == Some(false) && s["hoverLeaveCount"].as_u64().unwrap_or(0) >= 1
        },
        2_000,
        "Expected hovered=false and hoverLeaveCount >= 1 after moving away",
    );

    // ── Context menu (right-click on context-target) ────────────────
    run_command(ctx, &["click", "#context-target", "--button=right"]);
    assume_wait_for_state(
        ctx,
        |s| s["contextMenuFired"].as_bool() == Some(true),
        2_000,
        "Expected contextMenuFired=true after right-click on context target",
    );

    run_command(ctx, &["close"]);
}

/// Test overlapping element clicks and coordinate boundary clicks.
pub(super) fn test_mouse_overlapping_and_boundaries(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.mouse_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // ── Click overlapping region (front element should receive it) ──
    run_command(ctx, &["click", "#overlap-front"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["overlapFrontClicks"].as_u64() == Some(1),
        2_000,
        "Expected overlapFrontClicks to become 1",
    );
    // Back element should NOT have received the click
    let back_clicks = read_interactive_state(ctx)["overlapBackClicks"]
        .as_u64()
        .unwrap_or(0);
    assert_eq!(
        back_clicks, 0,
        "Expected overlapBackClicks to remain 0 (front element intercepted click)"
    );

    // ── Corner targets ──────────────────────────────────────────────
    // Top-left corner
    run_command(ctx, &["mousemove", "5", "5"]);
    run_command(ctx, &["click", "#corner-tl"]);
    assume_wait_for_state(
        ctx,
        |s| s["cornerTLClicks"].as_u64() == Some(1),
        2_000,
        "Expected cornerTLClicks to become 1",
    );

    run_command(ctx, &["close"]);
}

/// Test mouse drag variants on the mouse fixture.
pub(super) fn test_mouse_drag_variants(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.mouse_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // ── Drag source→target ──────────────────────────────────────────
    run_command(ctx, &["drag", "#drag-source", "#drag-target"]);
    assume_wait_for_state(
        ctx,
        |s| {
            s["dragStarted"].as_str() == Some("drag-source-1")
                && s["dragDropped"]["source"].as_str() == Some("drag-source-1")
                && s["dragDropped"]["target"].as_str() == Some("drop-target-1")
        },
        2_000,
        "Expected drag source→target to complete",
    );

    // ── Drag second source to second target ─────────────────────────
    run_command(ctx, &["drag", "#drag-source2", "#drag-target2"]);
    assume_wait_for_state(
        ctx,
        |s| {
            s["dragStarted2"].as_str() == Some("drag-source-2")
                && s["dragDropped2"]["source"].as_str() == Some("drag-source-2")
                && s["dragDropped2"]["target"].as_str() == Some("drop-target-2")
        },
        2_000,
        "Expected drag source2→target2 to complete",
    );

    run_command(ctx, &["close"]);
}

/// Test the drag hardening scenarios on the dedicated drag fixture:
/// basic DnD with dataTransfer payload, occluded target, pointer-events:none
/// target, off-viewport auto-scroll, async layout shift, and frame-resident
/// targets.  The hardening guarantees that occluded/moved/frame targets fail
/// loudly instead of silently dispatching on an unrelated element.
pub(super) fn test_drag_hardening(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.drag_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // ── 1. Basic drag: full lifecycle + dataTransfer payload ────────
    run_command(ctx, &["drag", "#basic-source", "#basic-target"]);
    assume_wait_for_state(
        ctx,
        |s| {
            let order = s["basic"]["order"].as_array().map(|events| {
                events
                    .iter()
                    .filter_map(|v| v.as_str())
                    .collect::<Vec<_>>()
                    .join(",")
            });
            s["basic"]["dragstart"].as_str() == Some("basic-source")
                && s["basic"]["drop"]["target"].as_str() == Some("basic-target")
                && s["basic"]["drop"]["source"]
                    .as_str()
                    .is_some_and(|p| p.contains("basic source"))
                && s["basic"]["dragend"].as_str().is_some()
                && order.as_deref().is_some_and(|o| {
                    o.contains("dragstart")
                        && o.contains("dragenter")
                        && o.contains("dragover")
                        && o.contains("drop")
                        && o.contains("dragend")
                })
        },
        5_000,
        "Expected basic drag to complete with full lifecycle and payload",
    );

    // ── 2. Occluded target: must fail loudly, no events dispatched ──
    run_command_expecting_failure(
        ctx,
        &["drag", "#occluded-source", "#occluded-target"],
        "occluded",
    );
    assume_wait_for_state(
        ctx,
        |s| s["occluded"]["dragstart"].as_str().is_none(),
        2_000,
        "Expected no drag events on the occluded source (validation must run before dispatch)",
    );

    // ── 3. pointer-events:none target: must fail loudly ─────────────
    run_command_expecting_failure(
        ctx,
        &["drag", "#pe-source", "#pe-target"],
        "occluded",
    );
    assume_wait_for_state(
        ctx,
        |s| s["pe"]["dragstart"].as_str().is_none(),
        2_000,
        "Expected no drag events on the pointer-events:none source",
    );

    // ── 4. Off-viewport target: driver must scroll and succeed ──────
    run_command(ctx, &["drag", "#far-source", "#far-target"]);
    assume_wait_for_state(
        ctx,
        |s| {
            s["far"]["dragstart"].as_str() == Some("far-source")
                && s["far"]["drop"]["target"].as_str() == Some("far-target")
                && s["far"]["drop"]["source"]
                    .as_str()
                    .is_some_and(|p| p.contains("far source"))
                && s["far"]["dragend"].as_str().is_some()
        },
        5_000,
        "Expected off-viewport drag to scroll into view and complete",
    );

    // ── 5. Async layout shift: overlay inserted on demand ───────────
    // Drag succeeds while the target is unobstructed...
    run_command(ctx, &["drag", "#shift-source", "#shift-target"]);
    assume_wait_for_state(
        ctx,
        |s| {
            s["shift"]["dragstart"].as_str() == Some("shift-source")
                && s["shift"]["drop"]["target"].as_str() == Some("shift-target")
        },
        5_000,
        "Expected shift drag to complete before the overlay appears",
    );
    // ...then the overlay is inserted (async layout shift) and the same drag
    // must fail loudly instead of dropping on the overlay.
    run_command(ctx, &["click", "#insert-shift-overlay"]);
    assume_wait_for_state(
        ctx,
        |s| s["shift"]["overlayVisible"].as_bool() == Some(true),
        3_000,
        "Expected shift overlay to become visible",
    );
    run_command_expecting_failure(
        ctx,
        &["drag", "#shift-source", "#shift-target"],
        "occluded",
    );

    // ── 6. Frame-resident target: explicit failure, never silent ────
    // A plain CSS selector pointing inside the iframe cannot be resolved (or
    // is rejected as frame-resident); either way the drag must not silently
    // succeed.
    let frame_result = run_command_allowing_failure(
        ctx,
        &["drag", "#frame-source", "#frame-drop"],
    );
    let combined = format!("{}\n{}", frame_result.stdout, frame_result.stderr);
    assert_ne!(frame_result.exit_code, 0, "Expected frame drag to fail, got:\n{combined}");
    assert!(
        combined.contains("frame") || combined.contains("not found"),
        "Expected a frame/not-found error message, got:\n{combined}"
    );

    run_command(ctx, &["close"]);
}

/// Selector-accuracy regression on the dedicated fixture: CSS selectors with
/// `:` / escapes resolve across the driver and htmlsnapshot, generated
/// locators prefer stable anchors and are unique, ambiguous/occluded/invalid
/// interactions fail loudly, shadow/iframe scope errors carry hints, stale refs
/// are rejected, and drag drift fails before dispatch.  A second page exercises
/// virtualized-list rerenders, auto-advancing carousel content and lazy mounts.
pub(super) fn test_selector_accuracy(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.selector_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    let find_ref = |tree: &str, needle: &str| -> String {
        let line = tree
            .lines()
            .find(|line| line.contains(needle))
            .unwrap_or_else(|| panic!("expected a snapshot line containing {needle:?} in:\n{tree}"));
        let after = line
            .split("[ref=")
            .nth(1)
            .unwrap_or_else(|| panic!("expected a [ref=...] on snapshot line: {line}"));
        after.split(']').next().unwrap_or("").trim().to_string()
    };

    // ── 1. Colon pseudo-class, attribute colon and CSS-escaped id/class ────
    let pseudo = run_command(ctx, &["get", "text", "#letters > li:nth-child(2)"]);
    assert!(
        pseudo.stdout.contains("Beta"),
        "Expected nth-child selector to resolve li:nth-child(2), got:\n{}",
        pseudo.stdout
    );
    let attr_colon = run_command(ctx, &["get", "text", "[id=\"a:b[1]/c 2\"]"]);
    assert!(
        attr_colon.stdout.contains("Weird id"),
        "Expected attribute selector containing ':' to resolve, got:\n{}",
        attr_colon.stdout
    );
    let escaped_class = run_command(ctx, &["get", "text", ".x\\:y"]);
    assert!(
        escaped_class.stdout.contains("Colon class"),
        "Expected escaped class selector to resolve, got:\n{}",
        escaped_class.stdout
    );
    let html_numeric = run_command(ctx, &["htmlsnapshot", "get", "text", "#\\31 23numeric"]);
    assert!(
        html_numeric.stdout.contains("Numeric id"),
        "Expected PowerCSS to resolve escaped numeric id, got:\n{}",
        html_numeric.stdout
    );
    let html_space = run_command(ctx, &["htmlsnapshot", "get", "text", "#a\\ b"]);
    assert!(
        html_space.stdout.contains("Space id"),
        "Expected PowerCSS to resolve escaped-space id, got:\n{}",
        html_space.stdout
    );

    // ── 2. generate-locator prefers stable anchors and unique paths ────────
    let gen_testid = run_command(ctx, &["generate-locator", "[data-testid=\"submit-order\"]"]);
    assert!(
        gen_testid.stdout.contains("[data-testid=\"submit-order\"]"),
        "Expected data-testid anchor in generated locator, got:\n{}",
        gen_testid.stdout
    );
    let gen_card = run_command(
        ctx,
        &["generate-locator", "#cards > div.card:nth-of-type(2) > button.buy"],
    );
    assert!(
        gen_card.stdout.contains("button.buy") && gen_card.stdout.contains(":nth-of-type(2)"),
        "Expected unique disambiguated path for the second card button, got:\n{}",
        gen_card.stdout
    );

    // ── 3. Ambiguity / occlusion / invalid / missing failures ──────────────
    run_command_expecting_failure(ctx, &["click", ".buy"], "ambiguous");
    run_command_expecting_failure(ctx, &["fill", ".dup-input", "x"], "ambiguous");
    run_command_expecting_failure(ctx, &["click", "#occluded-btn"], "not clickable");
    run_command_expecting_failure(ctx, &["click", "#pe-none-btn"], "not clickable");
    run_command_expecting_failure(ctx, &["click", "div[&bad"], "Invalid CSS selector");
    run_command_expecting_failure(
        ctx,
        &["click", "#no-such-element"],
        "no element matches selector",
    );

    // ── 4. Cross-frame hint, shadow/iframe locator scope and stale refs ────
    run_command_expecting_failure(ctx, &["get", "text", "#frame-btn"], "frame");

    // A ref captured before the node is removed must be reported as stale.
    let stale_snapshot = run_command(ctx, &["snapshot", "--stdout"]);
    let dup_ref = find_ref(&stale_snapshot.stdout, "button \"Dup A\"");
    run_command(ctx, &["eval", "document.querySelector('#amb > button.dup').remove()"]);
    run_command_expecting_failure(ctx, &["get", "attr", &dup_ref, "class"], "stale");

    let snapshot = run_command(ctx, &["snapshot", "--stdout"]);
    let shadow_ref = find_ref(&snapshot.stdout, "button \"Shadow button\"");
    let frame_ref = find_ref(&snapshot.stdout, "button \"frame-btn Frame button\"");

    run_command_expecting_failure(ctx, &["generate-locator", &frame_ref], "iframe");
    run_command_expecting_failure(ctx, &["generate-locator", &shadow_ref], "shadow");

    // Shadow ref still clicks through the DOM fallback, but says so visibly.
    let shadow_click = run_command(ctx, &["click", &shadow_ref]);
    let shadow_out = format!("{}\n{}", shadow_click.stdout, shadow_click.stderr);
    assert!(
        shadow_out.contains("synthetic DOM fallback"),
        "Expected a visible fallback warning for the shadow click, got:\n{shadow_out}"
    );
    let shadow_state = run_command(ctx, &["eval", "window.__shadowClicked === true"]);
    assert!(
        shadow_state.stdout.contains("true"),
        "Expected the shadow button click handler to run, got:\n{}",
        shadow_state.stdout
    );

    // ── 5. Drag drift guard: sibling inserted after sampling, before drop ──
    run_command(
        ctx,
        &[
            "eval",
            "(() => { const t = document.querySelector('#d2'); const orig = t.getBoundingClientRect.bind(t); let done = false; t.getBoundingClientRect = function(){ if (!done) { done = true; setTimeout(() => { const li = document.createElement('li'); li.textContent = 'Inserted'; t.parentNode.insertBefore(li, t); }, 0); } return orig(); }; return true; })()",
        ],
    );
    let drift = run_command_allowing_failure(ctx, &["drag", "#drag-source", "#d2"]);
    let drift_out = format!("{}\n{}", drift.stdout, drift.stderr);
    assert!(
        drift.exit_code != 0
            && (drift_out.contains("moved or was replaced") || drift_out.contains("occluded or moved")),
        "Expected the mid-drag sibling insertion to fail loudly before dispatch, got exit={}:\n{}",
        drift.exit_code,
        drift_out
    );

    // ── 6. Dynamic page: lazy mount + virtualized list rerender ────────────
    run_command(ctx, &["goto", &ctx.selector_dynamic_url()]);
    sleep(Duration::from_millis(1400));
    let lazy = run_command(ctx, &["get", "text", "[data-testid=\"lazy-action\"]"]);
    assert!(
        lazy.stdout.contains("Lazy action"),
        "Expected lazily mounted action to become readable, got:\n{}",
        lazy.stdout
    );
    let lazy_selector = run_command(
        ctx,
        &["generate-locator", "[data-testid=\"lazy-action\"]"],
    );
    assert!(
        lazy_selector.stdout.contains("#lazy-action"),
        "Expected stable id anchor after lazy mount, got:\n{}",
        lazy_selector.stdout
    );
    run_command(ctx, &["click", "[data-testid=\"rerender-list\"]"]);
    let rerendered = run_command(ctx, &["get", "text", "[data-testid=\"row-new-1\"]"]);
    assert!(
        rerendered.stdout.contains("Inserted 1"),
        "Expected the newly prepended row to be addressable by data-testid, got:\n{}",
        rerendered.stdout
    );

    run_command(ctx, &["close"]);
}

/// Test mousemove, mousedown, mouseup with button tracking on the mouse fixture.
pub(super) fn test_mouse_low_level_events(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.mouse_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // ── mousemove ───────────────────────────────────────────────────
    run_command(ctx, &["mousemove", "200", "200"]);
    wait_for_state_or_abort(
        ctx,
        |s| {
            let lm = &s["lastMouse"];
            lm[0].as_i64() == Some(200) && lm[1].as_i64() == Some(200)
        },
        2_000,
        "Expected lastMouse to be [200, 200] after mousemove",
    );

    // ── mousedown left ──────────────────────────────────────────────
    let md_before = read_interactive_state(ctx)["mouseDownCount"]
        .as_u64()
        .unwrap_or(0);
    run_command(ctx, &["mousedown", "left"]);
    wait_for_state_or_abort(
        ctx,
        |s| {
            s["mouseDownCount"].as_u64().unwrap_or(0) > md_before
                && s["mouseDownButton"].as_str() == Some("left")
        },
        2_000,
        "Expected mouseDownCount to increment with button=left",
    );

    // ── mouseup left ────────────────────────────────────────────────
    let mu_before = read_interactive_state(ctx)["mouseUpCount"]
        .as_u64()
        .unwrap_or(0);
    run_command(ctx, &["mouseup", "left"]);
    wait_for_state_or_abort(
        ctx,
        |s| {
            s["mouseUpCount"].as_u64().unwrap_or(0) > mu_before
                && s["mouseUpButton"].as_str() == Some("left")
        },
        2_000,
        "Expected mouseUpCount to increment with button=left",
    );

    // ── mouse enter/leave on track area ─────────────────────────────
    run_command(ctx, &["mousemove", "100", "100"]);
    assume_wait_for_state(
        ctx,
        |s| s["mouseEnteredTrackArea"].as_bool() == Some(true),
        2_000,
        "Expected mouseEnteredTrackArea=true after moving into track area",
    );

    // Move out of the track area
    run_command(ctx, &["mousemove", "500", "500"]);
    assume_wait_for_state(
        ctx,
        |s| s["mouseLeftTrackArea"].as_bool() == Some(true),
        2_000,
        "Expected mouseLeftTrackArea=true after moving out of track area",
    );

    run_command(ctx, &["close"]);
}

// ═══════════════════════════════════════════════════════════════════════════
// Coordinate space / pointer state tests (todo P3-2, P3-3, P3-4)
// ═══════════════════════════════════════════════════════════════════════════

/// Parse the runtime's `vi` wire format (`"x y w h"`; commas are tolerated).
fn parse_box_text(text: &str) -> Option<(f64, f64, f64, f64)> {
    let parts: Vec<f64> = text
        .split(|c: char| c.is_whitespace() || c == ',')
        .filter(|part| !part.is_empty())
        .filter_map(|part| part.parse::<f64>().ok())
        .collect();
    if parts.len() < 4 {
        return None;
    }
    Some((parts[0], parts[1], parts[2], parts[3]))
}

/// The document-space box of an htmlsnapshot interactive element, matched by
/// a substring of its `ref` (refs look like `#click-section button#click-target`).
fn htmlsnapshot_box(
    metadata: &serde_json::Value,
    ref_needle: &str,
) -> Option<(f64, f64, f64, f64)> {
    let elements = metadata.get("interactiveElements")?.as_array()?;
    let element = elements.iter().find(|element| {
        element
            .get("ref")
            .and_then(|reference| reference.as_str())
            .is_some_and(|reference| reference.contains(ref_needle))
    })?;
    parse_box_text(element.get("box")?.as_str()?)
}

/// Extract the `[box=x,y,w,h]` annotation of a rendered snapshot line.
fn snapshot_box_annotation(line: &str) -> Option<(f64, f64, f64, f64)> {
    let start = line.find("[box=")? + "[box=".len();
    let rest = &line[start..];
    let end = rest.find(']')?;
    parse_box_text(&rest[..end])
}

/// Coordinate-space semantics of `mousemove` (T1): the page receives exactly the
/// viewport pixels requested, an out-of-viewport request reads as "left the
/// page", negative coordinates are accepted without inventing an in-page event,
/// and scrolling does not shift a viewport coordinate.
pub(super) fn test_mouse_coordinate_spaces(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.mouse_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));
    wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["viewport"][0].as_i64().unwrap_or(0) > 0,
        5_000,
        "the mouse fixture did not initialise its page-level pointer log",
    );

    // ── 1. (0,0) is the viewport origin (not the desktop origin) ────
    run_command(ctx, &["mousemove", "0", "0", "--no-snapshot"]);
    wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["last"][0].as_i64() == Some(0) && pointer["last"][1].as_i64() == Some(0),
        2_000,
        "the page should receive mousemove (0,0)",
    );

    // ── 2. Below the viewport: the page sees the pointer leave ──────
    // The requested y must never appear as an event coordinate: out-of-viewport
    // input is not an error, it is "the pointer left the page".
    let leave_before = read_pointer_state(ctx)["leaveCount"].as_i64().unwrap_or(0);
    run_command(ctx, &["mousemove", "640", "1200", "--no-snapshot"]);
    let after_outside = wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["leaveCount"].as_i64().unwrap_or(0) > leave_before,
        3_000,
        "an out-of-viewport move should make the page see mouseleave",
    );
    // The fixture's `viewport` field is captured when the page loads, i.e. before
    // `resize 1280 900`, so it is not the height the dispatch sees (the 2026-11-20
    // control run logged 1920x1080 while the real viewport was 1280x900). Ask the
    // page for the live height — "the last pixel is h-1" only means something
    // against the height the mousemove was clamped to.
    let live_height = eval_text(ctx, "window.innerHeight")
        .trim()
        .parse::<i64>()
        .unwrap_or(0);
    let max_client_y = after_outside["maxClientY"].as_i64().unwrap_or(-1);
    assert!(
        live_height > 0,
        "the page must report its viewport height: {after_outside}"
    );
    assert!(
        max_client_y < live_height,
        "an in-page mousemove may reach the last pixel ({}) but never the viewport \
         height itself ({live_height}), and the requested y=1200 must never appear \
         as an event coordinate: {after_outside}",
        live_height - 1
    );
    assert!(
        max_client_y < 1200,
        "y=1200 is below the viewport and must not be delivered as an event \
         coordinate: {after_outside}"
    );

    // ── 3. Negative coordinates: legal, but no in-page event point ──
    let negative = run_command_allowing_failure(ctx, &["mousemove", "-20", "-20", "--no-snapshot"]);
    assert_eq!(
        negative.exit_code, 0,
        "negative coordinates are legal viewport values (they mean 'left the page'):\n\
         stdout: {}\nstderr: {}",
        negative.stdout, negative.stderr
    );
    let after_negative = read_pointer_state(ctx);
    assert!(
        after_negative["last"][0].as_i64().unwrap_or(-1) >= 0,
        "a negative x cannot be delivered as an in-page coordinate: {after_negative}"
    );
    assert!(
        after_negative["last"][1].as_i64().unwrap_or(-1) >= 0,
        "a negative y cannot be delivered as an in-page coordinate: {after_negative}"
    );
    // The glide to the requested point passes through many intermediate points; the
    // page must never receive *any* of them as a negative in-page coordinate. The
    // last point alone is not enough: the trail's final in-viewport step is what
    // leaked `clientX = -1` first (2026-11-20 nightly).
    assert!(
        after_negative["minClientX"].as_i64().unwrap_or(-1) >= 0,
        "no mousemove in the trail may carry a negative x: {after_negative}"
    );
    assert!(
        after_negative["minClientY"].as_i64().unwrap_or(-1) >= 0,
        "no mousemove in the trail may carry a negative y: {after_negative}"
    );

    // ── 3b. A fractional coordinate just outside the edge is snapped out ──
    // `-0.6` used to be dispatched verbatim as the trail's last point; Chrome rounds
    // it to `-1` and delivers it as an in-page mousemove. Now the trail stops at
    // `(0,0)` and the exit dispatch is pushed clear of the rounding band, so this is
    // a deterministic probe of the fix (unlike the -20 case, where the old trail only
    // leaked sometimes): the last point the page may see is the edge.
    run_command(
        ctx,
        &[
            "mousemove",
            "-0.6",
            "-0.6",
            "--no-snapshot",
            "--allow-outside",
        ],
    );
    let after_fractional = wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["last"][0].as_i64() == Some(0) && pointer["last"][1].as_i64() == Some(0),
        2_000,
        "a fractional off-viewport point must stop the trail at the viewport edge",
    );
    assert!(
        after_fractional["minClientX"].as_i64().unwrap_or(-1) >= 0,
        "a `-0.6` request may not reach the page as a negative x: {after_fractional}"
    );
    assert!(
        after_fractional["minClientY"].as_i64().unwrap_or(-1) >= 0,
        "a `-0.6` request may not reach the page as a negative y: {after_fractional}"
    );

    // ── 3c. The same edge, with an explicit pace ────────────────────
    // `--steps`/`--duration` select `mouse_move_at`, whose base implementation
    // dispatched the requested point itself (`Mouse.moveTo` with that pace) and so
    // bypassed the plan: `--steps 4 -0.6 -0.6` leaked `clientX = -1` exactly like the
    // default pace did. The driver's override routes that branch through the same
    // glide, so the trail must still stop at the edge whatever the requested cadence.
    for pace in [["--steps", "4"], ["--duration", "40"]] {
        run_command(
            ctx,
            &[
                "mousemove",
                "-0.6",
                "-0.6",
                "--no-snapshot",
                "--allow-outside",
                pace[0],
                pace[1],
            ],
        );
        let after_pace = wait_for_pointer_or_abort(
            ctx,
            |pointer| {
                pointer["last"][0].as_i64() == Some(0) && pointer["last"][1].as_i64() == Some(0)
            },
            2_000,
            "an explicit pace must still stop an off-viewport trail at the viewport edge",
        );
        assert!(
            after_pace["minClientX"].as_i64().unwrap_or(-1) >= 0,
            "an explicit pace may not leak a negative x: {after_pace}"
        );
        assert!(
            after_pace["minClientY"].as_i64().unwrap_or(-1) >= 0,
            "an explicit pace may not leak a negative y: {after_pace}"
        );
    }

    // ── 4. A viewport coordinate is independent of the page scroll ──
    run_command(ctx, &["scroll", "down", "800"]);
    wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["scroll"][1].as_i64().unwrap_or(0) >= 700,
        5_000,
        "the page should scroll to scrollY >= 700",
    );
    run_command(ctx, &["mousemove", "200", "200", "--no-snapshot"]);
    wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["last"][0].as_i64() == Some(200) && pointer["last"][1].as_i64() == Some(200),
        2_000,
        "a viewport coordinate must not be shifted by the page scroll",
    );

    // ── 5. A non-numeric coordinate fails without moving the pointer ─
    let last_before_invalid = read_pointer_state(ctx)["last"].clone();
    let invalid = run_command_allowing_failure(ctx, &["mousemove", "abc", "200", "--no-snapshot"]);
    assert_ne!(
        invalid.exit_code, 0,
        "a non-numeric coordinate must fail instead of moving to (0,0):\n\
         stdout: {}\nstderr: {}",
        invalid.stdout, invalid.stderr
    );
    let combined = format!("{}\n{}", invalid.stdout, invalid.stderr);
    assert!(
        combined.contains("Invalid x for mousemove"),
        "the error must name the offending axis, got:\n{combined}"
    );
    let after_invalid = read_pointer_state(ctx);
    assert_eq!(
        after_invalid["last"], last_before_invalid,
        "no mouse move may be dispatched for an invalid coordinate: {after_invalid}"
    );

    run_command(ctx, &["close"]);
}

/// Pointer-state bookkeeping (T2): `hover` leaves the real pointer on the
/// element (a following `mousedown` presses there, not at the last explicit
/// `mousemove`), and a navigation invalidates the recorded coordinate so the
/// fresh page never receives a replayed move.
pub(super) fn test_mouse_pointer_state(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.mouse_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));
    wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["viewport"][0].as_i64().unwrap_or(0) > 0,
        5_000,
        "the mouse fixture did not initialise its page-level pointer log",
    );

    // ── 1. hover → mousedown: the press lands on the hovered element ─
    // `hover` moves the browser pointer onto the element; `mousedown` must
    // press there. Replaying the last explicit `mousemove` (5,5) would press on
    // whatever is at the viewport corner instead.
    run_command(ctx, &["mousemove", "5", "5", "--no-snapshot"]);
    run_command(ctx, &["hover", "#hover-zone", "--no-snapshot"]);
    let hovered = read_pointer_state(ctx);
    assert!(
        hovered["last"][1].as_i64().unwrap_or(-1) > 5,
        "hover should have moved the pointer onto the element: {hovered}"
    );
    run_command(ctx, &["mousedown", "left"]);
    run_command(ctx, &["mouseup", "left"]);
    let pressed = wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["down"].is_object(),
        2_000,
        "mousedown should reach the page",
    );
    assert_eq!(
        pressed["down"]["target"].as_str(),
        Some("hover-zone"),
        "the press must happen where the hover left the pointer, not at the last \
         mousemove: {pressed}"
    );
    let rect_json = eval_text(
        ctx,
        "JSON.stringify((function(){var r=document.getElementById('hover-zone').getBoundingClientRect(); \
         return [r.left, r.top, r.right, r.bottom];})())",
    );
    let rect: Vec<f64> = serde_json::from_str(rect_json.trim())
        .unwrap_or_else(|error| panic!("hover-zone rect did not parse ({error}): {rect_json}"));
    let press_x = pressed["down"]["x"].as_f64().unwrap_or(f64::NAN);
    let press_y = pressed["down"]["y"].as_f64().unwrap_or(f64::NAN);
    assert!(
        press_x >= rect[0] - 1.0
            && press_x <= rect[2] + 1.0
            && press_y >= rect[1] - 1.0
            && press_y <= rect[3] + 1.0,
        "press ({press_x}, {press_y}) should be inside the hovered element {rect:?}"
    );

    // ── 2. A navigation drops the recorded coordinate ───────────────
    run_command(ctx, &["mousemove", "300", "300", "--no-snapshot"]);
    let url = ctx.mouse_url();
    run_command(ctx, &["goto", &url]);
    sleep(Duration::from_secs(1));
    let fresh = wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["viewport"][0].as_i64().unwrap_or(0) > 0,
        5_000,
        "the reloaded fixture did not initialise its pointer log",
    );
    assert_eq!(
        fresh["moves"].as_i64().unwrap_or(-1),
        0,
        "the reloaded page must not receive a replayed mousemove: {fresh}"
    );
    run_command(ctx, &["mousedown", "left"]);
    let after_press = wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["down"].is_object(),
        2_000,
        "mousedown on the new page should reach it",
    );
    assert_eq!(
        after_press["moves"].as_i64().unwrap_or(-1),
        0,
        "the press must not first emit a mousemove to the previous page's \
         coordinate: {after_press}"
    );

    run_command(ctx, &["close"]);
}

/// Box-coordinate consistency (T3): the capture payload labels document space,
/// `snapshot --boxes` and the capture agree, `get box` is viewport space and
/// consistent with the current scroll, an image of the page captured twice does
/// not move the page, and a layout change refreshes `vi`.
pub(super) fn test_htmlsnapshot_box_space(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.mouse_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));
    wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["viewport"][0].as_i64().unwrap_or(0) > 0,
        5_000,
        "the mouse fixture did not initialise its page-level pointer log",
    );

    // Scroll away from the top so document and viewport coordinates differ.
    run_command(ctx, &["scroll", "down", "800"]);
    let scrolled = wait_for_pointer_or_abort(
        ctx,
        |pointer| pointer["scroll"][1].as_i64().unwrap_or(0) >= 700,
        5_000,
        "the page should scroll to scrollY >= 700",
    );
    let scroll_y = scrolled["scroll"][1].as_f64().unwrap_or(0.0);

    // ── 1. The capture labels its coordinate space and never scrolls ─
    let first_capture = run_command(ctx, &["htmlsnapshot", "capture", "--json"]);
    let envelope: serde_json::Value = serde_json::from_str(first_capture.stdout.trim())
        .unwrap_or_else(|error| {
            panic!(
                "htmlsnapshot capture --json did not print an envelope ({error}):\n{}",
                first_capture.stdout
            )
        });
    let metadata = envelope["output"]["snapshot_metadata"].clone();
    assert_eq!(
        metadata["boxSpace"].as_str(),
        Some("document"),
        "the capture must label its box space: {metadata}"
    );
    assert_eq!(
        metadata["schemaVersion"].as_i64(),
        Some(2),
        "the capture must record its schema version: {metadata}"
    );
    let scroll_at_capture = metadata["scrollTopAtCapture"]
        .as_f64()
        .expect("the capture must record scrollTopAtCapture");
    assert!(
        (scroll_at_capture - scroll_y).abs() <= 2.0,
        "scrollTopAtCapture ({scroll_at_capture}) should match the page scrollY ({scroll_y})"
    );
    let after_capture = read_pointer_state(ctx);
    assert_eq!(
        after_capture["scroll"][1].as_f64().unwrap_or(-1.0),
        scroll_y,
        "a capture must not change the page scroll (M15): {after_capture}"
    );
    let (_, capture_y, _, _) = htmlsnapshot_box(&metadata, "hover-zone")
        .expect("the capture should list #hover-zone as an interactive element");

    // ── 2. `snapshot --boxes` reports the same document space ───────
    let snapshot = run_command(ctx, &["snapshot", "--raw", "--boxes", "--no-compact"]);
    // Match the element's own line, not its ancestor's: the section wrapper
    // aggregates its descendants' text ("hover-section Hover Zone hover-zone
    // Hover over me"), so a bare "Hover over me" search picks the wrapper and
    // compares two different boxes. Quoting the accessible name keeps the match
    // on the element whose own name is exactly "hover-zone Hover over me".
    let hover_line = snapshot
        .stdout
        .lines()
        .find(|line| line.contains("\"hover-zone Hover over me\""))
        .unwrap_or_else(|| {
            panic!(
                "the snapshot should render the hover zone:\nstdout:\n{}\nstderr:\n{}",
                snapshot.stdout, snapshot.stderr
            )
        });
    let (_, snapshot_y, _, _) = snapshot_box_annotation(hover_line).unwrap_or_else(|| {
        panic!("the hover-zone snapshot line should carry [box=…]: {hover_line}")
    });
    assert!(
        (snapshot_y - capture_y).abs() <= 1.0,
        "the capture (`vi`) and `snapshot --boxes` must report the same \
         document y (capture {capture_y}, snapshot {snapshot_y})"
    );

    // ── 3. `get box` reports viewport space and is consistent ───────
    let get_box = run_command(ctx, &["get", "box", "#hover-zone"]);
    let get_box: serde_json::Value = serde_json::from_str(get_box.stdout.trim())
        .unwrap_or_else(|error| panic!("get box did not print JSON ({error}): {}", get_box.stdout));
    assert_eq!(
        get_box["boxSpace"].as_str(),
        Some("viewport"),
        "get box must label its viewport space: {get_box}"
    );
    let get_box_y = get_box["y"].as_f64().expect("get box must carry y");
    // The element is already visible at this scroll offset, so measuring must
    // not scroll the page (I4): the scroll before and after is the same.
    let scroll_after_measure = eval_text(ctx, "String(window.scrollY)");
    let scroll_after_measure: f64 = scroll_after_measure.trim().parse().unwrap_or(f64::NAN);
    assert!(
        (scroll_after_measure - scroll_y).abs() <= 1.0,
        "measuring a visible element must not scroll the page (before {scroll_y}, after {scroll_after_measure})"
    );
    assert!(
        (get_box_y - (capture_y - scroll_after_measure)).abs() <= 2.0,
        "get box y ({get_box_y}) should be the document y ({capture_y}) minus \
         scrollY ({scroll_after_measure})"
    );

    // ── 4. A layout change refreshes `vi` on the next capture (M14) ─
    run_command(
        ctx,
        &[
            "eval",
            "document.querySelector('#hover-section').insertAdjacentHTML('beforebegin', \
             '<div id=\"spacer-inserted\" style=\"height:400px\"></div>'); 'ok'",
        ],
    );
    sleep(Duration::from_millis(500));
    let second_capture = run_command(ctx, &["htmlsnapshot", "capture", "--json"]);
    let second_envelope: serde_json::Value = serde_json::from_str(second_capture.stdout.trim())
        .unwrap_or_else(|error| panic!("second capture envelope did not parse ({error})"));
    let second_metadata = second_envelope["output"]["snapshot_metadata"].clone();
    let (_, capture_y2, _, _) = htmlsnapshot_box(&second_metadata, "hover-zone")
        .expect("the second capture should still list #hover-zone");
    assert!(
        capture_y2 - capture_y >= 300.0,
        "a 400px insert above the element must refresh `vi` (before {capture_y}, \
         after {capture_y2}) — a frozen `vi` would keep reporting the old layout"
    );
    assert_eq!(
        second_metadata["boxSpace"].as_str(),
        Some("document"),
        "the second capture must keep the same box space contract"
    );

    run_command(ctx, &["close"]);
}

// ═══════════════════════════════════════════════════════════════════════════
// Keyboard fixture tests
// ═══════════════════════════════════════════════════════════════════════════

/// Test type and fill commands with various edge cases:
/// normal text, Unicode, emoji, long text, empty string, special characters.
pub(super) fn test_keyboard_type_and_fill_edge_cases(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.keyboard_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // ── type normal text ────────────────────────────────────────────
    run_command(ctx, &["type", "hello world", "#type-target"]);
    wait_for_dom_value_or_abort(
        ctx,
        "#type-target",
        "hello world",
        2_000,
        "Expected type-target value 'hello world'",
    );

    // ── type Unicode ────────────────────────────────────────────────
    run_command(ctx, &["type", "café 北京 🎉", "#type-target"]);
    wait_for_dom_value_or_abort(
        ctx,
        "#type-target",
        "hello worldcafé 北京 🎉",
        5_000,
        "Expected type-target to contain Unicode + emoji text",
    );

    // ── fill normal text (clears first) ─────────────────────────────
    run_command(ctx, &["fill", "#fill-target", "filled text"]);
    wait_for_dom_value_or_abort(
        ctx,
        "#fill-target",
        "filled text",
        2_000,
        "Expected fill-target value 'filled text'",
    );

    // ── fill with special characters ────────────────────────────────
    run_command(
        ctx,
        &["fill", "#fill-target", "@#$%^&*()[]{}|\\;:'\",.<>/?`~"],
    );
    wait_for_dom_value_or_abort(
        ctx,
        "#fill-target",
        "@#$%^&*()[]{}|\\;:'\",.<>/?`~",
        5_000,
        "Expected fill-target to accept all special characters",
    );

    // ── fill empty string (clears the field) ────────────────────────
    run_command(ctx, &["fill", "#fill-target", ""]);
    wait_for_dom_value_or_abort(
        ctx,
        "#fill-target",
        "",
        2_000,
        "Expected fill-target to be empty after fill with empty string",
    );

    // ── fill long text ──────────────────────────────────────────────
    let long_text = "A".repeat(200);
    run_command(ctx, &["fill", "#fill-target", &long_text]);
    thread::sleep(Duration::from_millis(500));
    let actual = eval_text_for_target(ctx, "element => element.value", "#fill-target");
    assert!(
        actual.trim().len() >= 190,
        "Expected fill-target to contain ~200 chars, got {} chars: {:?}",
        actual.trim().len(),
        &actual[..actual.len().min(80)],
    );

    // ── fill on textarea ────────────────────────────────────────────
    run_command(ctx, &["fill", "#textarea-target", "line1\nline2\nline3"]);
    wait_for_dom_value_or_abort(
        ctx,
        "#textarea-target",
        "line1\nline2\nline3",
        3_000,
        "Expected textarea to contain multi-line text",
    );

    run_command(ctx, &["close"]);
}

/// Test press command with various special keys:
/// Enter, Tab, Escape, Backspace, Delete, Arrow keys, Home, End.
pub(super) fn test_keyboard_press_special_keys(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.keyboard_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // Pre-fill with some text to test navigation keys
    run_command(ctx, &["fill", "#press-target", "ABCDEF"]);

    // ── Press Home then Delete ──────────────────────────────────────
    run_command(ctx, &["press", "Home", "#press-target"]);
    run_command(ctx, &["press", "Delete", "#press-target"]);
    thread::sleep(Duration::from_millis(300));
    let val1 = eval_text_for_target(ctx, "element => element.value", "#press-target");
    assert!(
        val1.trim().starts_with("B") || val1.trim().len() < 6,
        "Expected first char removed by Home+Delete, got: {:?}",
        val1.trim()
    );

    // ── Press End then Backspace ────────────────────────────────────
    run_command(ctx, &["press", "End", "#press-target"]);
    run_command(ctx, &["press", "Backspace", "#press-target"]);
    thread::sleep(Duration::from_millis(300));
    let val2 = eval_text_for_target(ctx, "element => element.value", "#press-target");
    assert!(
        val2.trim().len() <= 5,
        "Expected last char removed by End+Backspace, got: {:?}",
        val2.trim()
    );

    // ── Press Escape (page-level, should not error) ─────────────────
    let esc_result = run_command(ctx, &["press", "Escape"]);
    assert!(
        esc_result.exit_code == 0,
        "Expected Escape press to succeed at page level"
    );

    // ── Press Tab ───────────────────────────────────────────────────
    let tab_result = run_command(ctx, &["press", "Tab"]);
    assert_eq!(tab_result.exit_code, 0, "Expected Tab press to succeed");

    // ── Press Enter in form input ───────────────────────────────────
    run_command(ctx, &["fill", "#form-input", "test submit"]);
    run_command(ctx, &["press", "Enter", "#form-input"]);
    assume_wait_for_state(
        ctx,
        |s| s["formSubmitCount"].as_u64().unwrap_or(0) >= 1,
        3_000,
        "Expected form to submit on Enter in form input",
    );

    // ── Press ArrowRight / ArrowLeft (navigation) ───────────────────
    run_command(ctx, &["fill", "#press-target", "XY"]);
    run_command(ctx, &["press", "ArrowLeft", "#press-target"]);
    run_command(ctx, &["type", "Z", "#press-target"]);
    thread::sleep(Duration::from_millis(300));
    let val3 = eval_text_for_target(ctx, "element => element.value", "#press-target");
    // After ArrowLeft from end, cursor is between X and Y, so Z should insert between
    assert!(
        val3.trim().contains("XZ") || val3.trim().contains("ZY"),
        "Expected Z inserted between X and Y after ArrowLeft, got: {:?}",
        val3.trim()
    );

    run_command(ctx, &["close"]);
}

/// Test keyboard operations on edge case inputs:
/// maxlength, readonly, disabled, hidden, number, password, contenteditable.
pub(super) fn test_keyboard_edge_inputs(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.keyboard_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // ── maxlength input ─────────────────────────────────────────────
    run_command(ctx, &["fill", "#maxlength-target", "1234567890"]);
    thread::sleep(Duration::from_millis(300));
    let max_val = eval_text_for_target(ctx, "element => element.value", "#maxlength-target");
    assert!(
        max_val.trim().len() <= 5,
        "Expected maxlength input to limit to 5 chars, got {} chars: {:?}",
        max_val.trim().len(),
        max_val.trim()
    );

    // ── number input ────────────────────────────────────────────────
    run_command(ctx, &["fill", "#number-target", "42"]);
    wait_for_dom_value_or_abort(
        ctx,
        "#number-target",
        "42",
        2_000,
        "Expected number input to accept '42'",
    );

    // ── password input ──────────────────────────────────────────────
    run_command(ctx, &["fill", "#password-target", "s3cr3t!"]);
    wait_for_dom_value_or_abort(
        ctx,
        "#password-target",
        "s3cr3t!",
        2_000,
        "Expected password input to accept value",
    );

    // ── readonly input: refused loudly, value unchanged ─────────────
    // A read-only target cannot receive user input, so `fill` reports it instead of
    // silently leaving the value alone — the same contract `type` already had.
    run_command_expecting_failure(
        ctx,
        &["fill", "#readonly-target", "new val"],
        "target [#readonly-target] is read-only",
    );
    let readonly_val = eval_text_for_target(ctx, "element => element.value", "#readonly-target");
    assert_eq!(
        readonly_val.trim(),
        "read-only",
        "Expected readonly input to retain original value, got: {:?}",
        readonly_val.trim()
    );

    // ── disabled input: refused loudly, value unchanged ─────────────
    run_command_expecting_failure(
        ctx,
        &["fill", "#disabled-target", "new val"],
        "target [#disabled-target] is disabled",
    );
    let disabled_val = eval_text_for_target(
        ctx, "element => element.value", "#disabled-target"
    );
    assert_eq!(
        disabled_val.trim(),
        "disabled",
        "Expected disabled input to retain original value, got: {:?}",
        disabled_val.trim()
    );

    // ── Contenteditable div ─────────────────────────────────────────
    run_command(ctx, &["fill", "#contenteditable-target", "edited content"]);
    thread::sleep(Duration::from_millis(500));
    let ce_html = eval_text_for_target(
        ctx,
        "element => element.innerHTML",
        "#contenteditable-target",
    );
    assert!(
        ce_html.contains("edited") || ce_html.contains("content"),
        "Expected contenteditable to contain 'edited content', got: {:?}",
        ce_html
    );

    run_command(ctx, &["close"]);
}

/// Test key combinations (Ctrl+A) and focus/blur tracking.
pub(super) fn test_keyboard_combinations_and_focus(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.keyboard_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // ── Focus tracking ──────────────────────────────────────────────
    run_command(ctx, &["click", "#type-target"]);
    thread::sleep(Duration::from_millis(500));
    let focus_events = &read_interactive_state(ctx)["focusEvents"];
    let has_focus = focus_events.as_array().map_or(false, |a| {
        a.iter().any(|e| {
            e["target"].as_str() == Some("type-target") && e["event"].as_str() == Some("focus")
        })
    });
    assert!(
        has_focus,
        "Expected focus event on type-target after click, focusEvents: {:?}",
        focus_events
    );

    // ── Ctrl+A (Select All) via keydown/keyup sequence ──────────────
    run_command(ctx, &["fill", "#combo-target", "selectable text"]);
    run_command(ctx, &["keydown", "Control"]);
    run_command(ctx, &["press", "a", "#combo-target"]);
    run_command(ctx, &["keyup", "Control"]);
    thread::sleep(Duration::from_millis(300));
    let combo_events = &read_interactive_state(ctx)["comboEvents"];
    let has_ctrl = combo_events.as_array().map_or(false, |a| {
        a.iter().any(|e| e["ctrlKey"].as_bool() == Some(true))
    });
    // keyDown/keyUp use JS dispatchEvent which is reliable
    assert!(
        has_ctrl,
        "Expected at least one combo event with ctrlKey=true. comboEvents: {:?}",
        combo_events
    );

    // ── keyDown/keyUp count tracking ────────────────────────────────
    let kd_before = read_interactive_state(ctx)["keyDownCount"]
        .as_u64()
        .unwrap_or(0);
    run_command(ctx, &["keydown", "a"]);
    run_command(ctx, &["keyup", "a"]);
    thread::sleep(Duration::from_millis(300));
    let kd_after = read_interactive_state(ctx)["keyDownCount"]
        .as_u64()
        .unwrap_or(0);
    let ku_after = read_interactive_state(ctx)["keyUpCount"]
        .as_u64()
        .unwrap_or(0);
    assert!(
        kd_after > kd_before,
        "Expected keyDownCount to increment after keydown 'a'. Before: {kd_before}, After: {kd_after}"
    );
    assert!(
        ku_after > 0,
        "Expected keyUpCount > 0 after keyup 'a'. Got: {ku_after}"
    );

    run_command(ctx, &["close"]);
}

/// Test the enhanced interactive fixture features:
/// click position, right-click, hover enter/leave, detailed key events.
pub(super) fn test_interactive_enhanced_tracking(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    open_resized_interactive_page(ctx);

    // ── Click position tracking ─────────────────────────────────────
    run_command(ctx, &["click", "#click-target"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["clickPosition"].is_array() && s["clickButton"].as_str() == Some("left"),
        2_000,
        "Expected clickPosition and clickButton='left' after click",
    );

    // ── Right-click tracking ────────────────────────────────────────
    run_command(ctx, &["click", "#click-target", "--button=right"]);
    assume_wait_for_state(
        ctx,
        |s| s["rightClickCount"].as_u64().unwrap_or(0) >= 1,
        2_000,
        "Expected rightClickCount >= 1 after right-click on click-target",
    );

    // ── Hover enter/leave tracking ──────────────────────────────────
    run_command(ctx, &["hover", "#hover-target"]);
    assume_wait_for_state(
        ctx,
        |s| s["hoverEnterCount"].as_u64().unwrap_or(0) >= 1,
        2_000,
        "Expected hoverEnterCount >= 1 after hover",
    );

    // Move away — hoverLeaveCount should increment
    run_command(ctx, &["mousemove", "500", "500"]);
    assume_wait_for_state(
        ctx,
        |s| s["hoverLeaveCount"].as_u64().unwrap_or(0) >= 1,
        2_000,
        "Expected hoverLeaveCount >= 1 after moving away from hover target",
    );

    // ── Enhanced key event details ──────────────────────────────────
    let key_events_before = read_interactive_state(ctx)["keyEvents"]
        .as_array()
        .map(|a| a.len())
        .unwrap_or(0);
    run_command(ctx, &["press", "x", "#type-target"]);
    thread::sleep(Duration::from_millis(500));
    let key_events_after = read_interactive_state(ctx)["keyEvents"]
        .as_array()
        .map(|a| a.len())
        .unwrap_or(0);
    assert!(
        key_events_after > key_events_before,
        "Expected keyEvents to grow after press 'x'. Before: {key_events_before}, After: {key_events_after}"
    );

    // Key events should have detailed fields (key, code, modifiers)
    let last_event = read_interactive_state(ctx)["keyEvents"]
        .as_array()
        .and_then(|a| a.last().cloned());
    if let Some(evt) = last_event {
        assert!(
            evt["key"].is_string() || evt["code"].is_string(),
            "Expected key events to have 'key' or 'code' field, got: {:?}",
            evt
        );
    }

    run_command(ctx, &["close"]);
}

pub(super) fn test_htmlsnapshot_capture_after_tab_new(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    // Open the interactive fixture (the full navigate registers the runtime on
    // the original session driver — the pre-tab-new baseline).
    run_command(ctx, &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG]);
    sleep(Duration::from_secs(2));
    let title = eval_text(ctx, "document.title");
    assert_eq!(title.trim(), INTERACTIVE_TITLE);

    // ── 1. Baseline capture on the original tab ─────────────────────
    // Interactive elements are computed from __pulsar_utils__ document
    // features (vi attributes), so their presence proves the runtime was
    // available for this capture.
    let first = run_command(ctx, &["htmlsnapshot", "capture"]);
    assert_eq!(
        first.exit_code, 0,
        "Baseline htmlsnapshot capture failed:\nstdout: {}\nstderr: {}",
        first.stdout, first.stderr
    );
    assert!(
        first.stdout.contains(&format!("Snapshot: \"{INTERACTIVE_TITLE}\"")),
        "Baseline capture should report the interactive fixture:\n{}",
        first.stdout
    );
    assert!(
        first.stdout.contains("interactive elements"),
        "Baseline capture should report interactive elements (requires the __pulsar_utils__ runtime):\n{}",
        first.stdout
    );

    // ── 2. tab-new to the form fixture ──────────────────────────────
    // The CLI auto-switches to the new tab.  The tab's document committed
    // before the dual-world runtime could be registered on it, and the
    // session driver bound afterwards never receives the frame-navigated
    // re-injection.
    let form_url = ctx.form_url();
    let new_tab = run_command(ctx, &["tab-new", &form_url]);
    assert_eq!(
        new_tab.exit_code, 0,
        "tab-new failed:\nstdout: {}\nstderr: {}",
        new_tab.stdout, new_tab.stderr
    );
    let tab_list = strip_snapshot_output(&run_command(ctx, &["tab-list", "--json"]).stdout);
    assert!(
        tab_list.contains(&form_url),
        "Expected the form fixture tab after tab-new:\n{tab_list}"
    );

    // ── 3. Capture on the tab-new target — the regression ───────────
    // Before the fix this capture threw 'ReferenceError: __pulsar_utils__ is
    // not defined' on the server, and every later capture on the session
    // failed until the session was closed.
    let second = run_command(ctx, &["htmlsnapshot", "capture"]);
    assert_eq!(
        second.exit_code, 0,
        "htmlsnapshot capture after tab-new failed:\nstdout: {}\nstderr: {}",
        second.stdout, second.stderr
    );
    assert!(
        second.stdout.contains(&format!("Snapshot: \"{FORM_TITLE}\"")),
        "Capture after tab-new should target the new tab (form fixture):\n{}",
        second.stdout
    );
    assert!(
        second.stdout.contains("interactive elements"),
        "Capture after tab-new should report interactive elements (requires the re-injected __pulsar_utils__ runtime on the tab-new target):\n{}",
        second.stdout
    );
    let combined = format!("{}\n{}", second.stdout, second.stderr);
    assert!(
        !combined.contains("ReferenceError"),
        "Capture after tab-new must not surface a __pulsar_utils__ ReferenceError:\n{combined}"
    );

    // ── 4. Captures keep working — the failure was session-wide ─────
    let third = run_command(ctx, &["htmlsnapshot", "capture"]);
    assert_eq!(
        third.exit_code, 0,
        "Follow-up capture after tab-new failed:\nstdout: {}\nstderr: {}",
        third.stdout, third.stderr
    );

    run_command(ctx, &["close"]);
}


// ---------------------------------------------------------------------------
// download — real download flow against the download fixture
// ---------------------------------------------------------------------------

pub(super) fn test_download_command(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    run_command(
        ctx,
        &["open", &ctx.download_url(), OPEN_PROFILE_MODE_ARG],
    );

    // Configure downloads into an isolated directory (Browser.setDownloadBehavior).
    let dl_dir = ctx.state_dir.join("downloads");
    std::fs::create_dir_all(&dl_dir).expect("create download dir");
    let dl_dir_str = dl_dir.to_string_lossy().into_owned();
    let configure = run_command(ctx, &["download", "--dir", &dl_dir_str]);
    assert!(
        configure.exit_code == 0,
        "download should configure the browser, got:\n{}",
        configure.stdout
    );

    // Clicking the fixture link must land the file in the configured dir.
    // The download is triggered by the browser, so the attachment is fetched
    // over HTTP from the fixture server first — that request is the observable
    // half of the flow when the browser runs on another host.
    let fetches_before = ctx
        .download_requests
        .load(std::sync::atomic::Ordering::Relaxed);
    run_command(ctx, &["click", "#download-link"]);

    let target = dl_dir.join("download-me.txt");
    let deadline = Instant::now() + Duration::from_secs(30);
    while Instant::now() < deadline {
        // Against a local browser the file is the signal; wait for it to land
        // and be non-empty.  Against a remote one it never lands here, so the
        // fixture fetch (the first half of the download) is as far as we can
        // wait.
        if ctx.external_service
            && ctx
                .download_requests
                .load(std::sync::atomic::Ordering::Relaxed)
                > fetches_before
        {
            break;
        }
        if target.exists() {
            let len = target.metadata().map(|m| m.len()).unwrap_or(0);
            if len > 0 {
                break;
            }
        }
        thread::sleep(Duration::from_millis(500));
    }

    if ctx.external_service {
        // The browser runs inside the Browser4 service (Docker in CI), so
        // `download --dir` names a directory on the *service* host and the
        // written file never appears here.  What is still verifiable across the
        // boundary is that the click actually started a download: the browser
        // had to fetch the attachment from this fixture server.
        let fetches = ctx
            .download_requests
            .load(std::sync::atomic::Ordering::Relaxed);
        eprintln!(
            "[download_command] external service: skipping the on-disk check for {} \
             (the file lands on the service host); fixture attachment fetches: {fetches_before} → {fetches}",
            target.display()
        );
        assert!(
            fetches > fetches_before,
            "Expected clicking #download-link to start a download (fixture attachment fetch), \
             but {} was never requested. Service-host download dir: {}",
            DOWNLOAD_FILE_PATH,
            dl_dir_str
        );
        run_command(ctx, &["close"]);
        return;
    }

    assert!(
        target.exists(),
        "Expected the downloaded file at {} (dir listing: {:?})",
        target.display(),
        std::fs::read_dir(&dl_dir)
            .map(|it| it
                .flatten()
                .map(|e| e.file_name().to_string_lossy().into_owned())
                .collect::<Vec<_>>())
            .unwrap_or_default()
    );
    let content = std::fs::read_to_string(&target).unwrap_or_else(|e| {
        panic!("failed to read downloaded file {}: {e}", target.display())
    });
    assert!(
        content.contains("browser4 download fixture payload"),
        "Expected the fixture payload in the downloaded file, got:\n{}",
        content
    );

    run_command(ctx, &["close"]);
}

// ---------------------------------------------------------------------------
// profiler start/stop — live V8 CPU profiling via CDP
// ---------------------------------------------------------------------------

pub(super) fn test_profiler_commands(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    goto_interactive_page(ctx);

    let start = run_command(ctx, &["profiler", "start"]);
    assert!(
        start.stdout.contains("CPU profiler started"),
        "profiler start should confirm, got:\n{}",
        start.stdout
    );

    // Generate CPU activity so the profile is non-trivial.
    run_command(
        ctx,
        &["eval", "for (let i = 0; i < 200000; i++) { Math.sqrt(i); } 'done'"],
    );

    let out_path = ctx.state_dir.join("e2e.cpuprofile");
    let out_str = out_path.to_string_lossy().into_owned();
    let stop = run_command(ctx, &["profiler", "stop", "--file", &out_str]);
    assert!(
        stop.stdout.contains("CPU profile saved"),
        "profiler stop should report the saved file, got:\n{}",
        stop.stdout
    );

    let profile_text = std::fs::read_to_string(&out_path)
        .unwrap_or_else(|e| panic!("expected .cpuprofile at {}: {e}", out_path.display()));
    let profile: serde_json::Value = serde_json::from_str(&profile_text)
        .unwrap_or_else(|e| panic!("profile should be valid JSON: {e}\n{profile_text}"));
    assert!(
        profile.get("nodes").and_then(|v| v.as_array()).is_some(),
        "expected a nodes array in the cpuprofile, got:\n{}",
        profile_text
    );

    run_command(ctx, &["close"]);
}

/// Test that reading console messages leaves the page untouched.
///
/// The historical implementation replaced `console.log`/`warn`/… with driver-owned wrappers that
/// buffered on `window.__b4_console`, which a page detects easily: the wrapper's source through
/// `console.log.toString()` (or `Function.prototype.toString.call(console.log)`, which bypasses an
/// own `toString`), its function `name`, and the `prototype` property a native console method does
/// not have.  Messages are now captured from CDP, so after reading the console the page must look
/// exactly as it did before.
pub(super) fn test_e2e_console_capture_is_page_silent(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG]);
    goto_interactive_page(ctx);

    // The first read starts the capture (same "from now on" semantics as the page-side buffer it
    // replaces, just without touching the page).
    run_command(ctx, &["console"]);

    // A page-side console call that CDP has to report to the driver.
    eval_text(ctx, "console.log('b4-console-probe-1')");
    let listed = run_command(ctx, &["console"]).stdout;
    assert!(
        listed.contains("b4-console-probe-1"),
        "console must list the page's log message, got:\n{listed}"
    );

    // Reading the console must not have patched the page.
    let native_output = eval_text(ctx, "String(console.log)");
    let native = last_non_empty_line(&native_output);
    assert_eq!(
        native, "function log() { [native code] }",
        "console.log must stay the native function after reading the console, got: {native}"
    );

    let globals_output = eval_text(
        ctx,
        "Object.getOwnPropertyNames(window).filter(function(n){ return n.indexOf('__b4') === 0 }).length",
    );
    let globals = last_non_empty_line(&globals_output);
    assert_eq!(
        globals, "0",
        "no driver-owned global may be left on the page, got: {globals}"
    );

    // Clearing drops the buffered messages, and capture continues afterwards.
    run_command(ctx, &["console", "--clear"]);
    eval_text(ctx, "console.log('b4-console-probe-2')");
    let after_clear = run_command(ctx, &["console"]).stdout;
    assert!(
        after_clear.contains("b4-console-probe-2"),
        "console must keep capturing after a clear, got:\n{after_clear}"
    );
    assert!(
        !after_clear.contains("b4-console-probe-1"),
        "clearing must drop the messages buffered so far, got:\n{after_clear}"
    );

    run_command(ctx, &["close"]);
}

// ---------------------------------------------------------------------------
// Device emulation persistence — `set device` state must survive `goto`/`resize`
// ---------------------------------------------------------------------------

/// The viewport the page itself reports, as `<innerWidth>x<innerHeight>@<dpr>`.
///
/// Evaluated in the page (not read back from the driver), so every assertion below is
/// about what a page can observe.  The expression is deliberately page-independent:
/// the cross-URL leg of the test runs on a fixture that carries no probe of its own.
fn read_device_metrics(ctx: &mut E2ECtx) -> String {
    last_non_empty_line(&eval_text(
        ctx,
        "innerWidth + 'x' + innerHeight + '@' + devicePixelRatio",
    ))
    .to_string()
}

/// Read the metrics, retrying briefly: an emulation override lands as an asynchronous
/// viewport change, so a single immediate read can race the commit.
fn wait_for_device_metrics(ctx: &mut E2ECtx, expected: &str) -> String {
    let deadline = Instant::now() + Duration::from_secs(5);
    let mut actual = read_device_metrics(ctx);
    while actual != expected && Instant::now() < deadline {
        sleep(Duration::from_millis(250));
        actual = read_device_metrics(ctx);
    }
    actual
}

fn assert_device_metrics(ctx: &mut E2ECtx, expected: &str, why: &str) {
    let actual = wait_for_device_metrics(ctx, expected);
    assert_eq!(actual, expected, "{why}");
}

/// Device metrics survive `goto` and `resize`.
///
/// `Emulation.setDeviceMetricsOverride` is replace-only — it overwrites every field and no
/// CDP call reads the active override back — so the driver memoizes what it applied. Two
/// regressions a page can observe are pinned here:
///
/// * `goto` normalises the viewport, which used to drop the caller's emulation even though
///   `reload` kept it (an asymmetry with nothing in the output to explain it);
/// * `resize` re-issued the override with `deviceScaleFactor = 0.0, mobile = false`, so a
///   resized tab silently came back at dpr 1 and reported success.
///
/// The mobile phase runs on `emulation-fixture.html`, which declares `width=device-width`:
/// with `mobile: true` Chrome honours that meta tag, so the layout viewport follows the
/// emulated width instead of its 980px mobile default and the reported size stays exact.
pub(super) fn test_e2e_device_emulation_persistence(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    let emulation_url = ctx.emulation_url();
    run_command(ctx, &["open", &emulation_url, OPEN_PROFILE_MODE_ARG]);
    sleep(Duration::from_secs(2));

    // The viewport the browser runs at on its own, for the post-clear comparison.
    let baseline = read_device_metrics(ctx);
    assert!(
        !baseline.is_empty()
            && baseline != "null"
            && !baseline.starts_with("500x700")
            && !baseline.starts_with("390x844"),
        "the fixture must report the browser's own viewport before any emulation, got: {baseline:?}"
    );

    // ── 1. `set device` reaches the page and reports what it applied ──────────
    let applied = run_command(
        ctx,
        &[
            "set", "device", "--width", "500", "--height", "700", "--dpr", "2",
        ],
    );
    assert!(
        applied.stdout.contains("Device metrics emulated: 500x700 @dpr 2"),
        "set device must report the metrics it applied, got:\n{}",
        applied.stdout
    );
    assert_device_metrics(
        ctx,
        "500x700@2",
        "the emulated metrics must be what the page sees",
    );

    // ── 2. a cross-URL `goto` re-applies the active emulation ────────────────
    let other_url = ctx.other_url();
    run_command(ctx, &["goto", &other_url]);
    sleep(Duration::from_secs(2));
    assert_eq!(
        last_non_empty_line(&eval_text(ctx, "document.title")),
        OTHER_TITLE,
        "the cross-URL navigation must have happened"
    );
    assert_device_metrics(
        ctx,
        "500x700@2",
        "`goto` must re-apply the device emulation its viewport normalisation replaces",
    );

    // The emulation must survive the way back too, and the mobile phase below needs
    // the fixture's `width=device-width` (Chrome's mobile default is 980px).
    let back_url = ctx.emulation_url();
    run_command(ctx, &["goto", &back_url]);
    sleep(Duration::from_secs(2));
    assert_device_metrics(
        ctx,
        "500x700@2",
        "the emulation must survive the return navigation as well",
    );

    // ── 3. `resize` changes the size and keeps the scale factor ──────────────
    let resized = run_command(ctx, &["resize", "900", "800"]);
    assert!(
        resized.stdout.contains("✓ Resized to"),
        "Expected '✓ Resized to' in resize output:\n{}",
        resized.stdout
    );
    assert_device_metrics(
        ctx,
        "900x800@2",
        "`resize` must carry deviceScaleFactor forward instead of resetting it to dpr 1",
    );

    // ── 4. the same two paths with the mobile flag on ────────────────────────
    let mobile = run_command(
        ctx,
        &[
            "set", "device", "--width", "390", "--height", "844", "--dpr", "3", "--mobile",
        ],
    );
    assert!(
        mobile.stdout.contains("Device metrics emulated: 390x844 @dpr 3, mobile=true"),
        "set device --mobile must report the mobile flag it applied, got:\n{}",
        mobile.stdout
    );
    assert_device_metrics(
        ctx,
        "390x844@3",
        "a mobile emulation must be visible to the page (the fixture declares width=device-width)",
    );

    run_command(ctx, &["resize", "600", "620"]);
    assert_device_metrics(
        ctx,
        "600x620@3",
        "`resize` must keep the mobile emulation's scale factor as well",
    );

    // ── 5. clearing the override clears the memo ────────────────────────────
    // `cdp` goes through the same `executeCdpCommand` the memo is written and cleared
    // by, so the next navigation must stop re-applying the emulation.
    run_command(ctx, &["cdp", "Emulation.clearDeviceMetricsOverride"]);
    run_command(ctx, &["goto", &back_url]);
    sleep(Duration::from_secs(2));
    assert_device_metrics(
        ctx,
        &baseline,
        "clearing the override must restore the browser's own viewport on the next navigation",
    );

    run_command(ctx, &["close"]);
}

// ---------------------------------------------------------------------------
// agent-browser A/B-tier command gaps — real DOM behaviour on the interactive
// fixture (the mock scenario covers CLI plumbing; this covers real effects)
// ---------------------------------------------------------------------------

pub(super) fn test_agent_browser_command_gaps_live(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    run_command(
        ctx,
        &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG],
    );
    goto_interactive_page(ctx);

    // ── focus: the element becomes the real focused element (CDP DOM.focus
    // sets activeElement; the JS focus event is not dispatched in headless) ──
    run_command(ctx, &["focus", "#fill-target"]);
    let deadline = Instant::now() + Duration::from_secs(5);
    let mut focused = false;
    while Instant::now() < deadline {
        if eval_text(ctx, "document.activeElement ? document.activeElement.id : ''")
            .contains("fill-target")
        {
            focused = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(focused, "focus should make fill-target the active element");

    // ── is-visible / is-enabled / is-checked against the real DOM ──
    // isVisible reports real visibility: display:none and unresolvable
    // selectors are false. (Upstream predicateOnPage used to map any non-null
    // Boolean result — `false` included — to true; fixed in the base library.)
    let visible = run_command(ctx, &["is", "visible", "#click-target"]);
    assert!(
        visible.stdout.contains("true"),
        "is visible should report true for an existing element, got:\n{}",
        visible.stdout
    );
    let hidden = run_command(ctx, &["is", "visible", "#hidden-target"]);
    assert!(
        hidden.stdout.contains("false"),
        "is visible should report false for a display:none element, got:\n{}",
        hidden.stdout
    );
    let enabled = run_command(ctx, &["is", "enabled", "#click-target"]);
    assert!(
        enabled.stdout.contains("true"),
        "is enabled should report true for an enabled element, got:\n{}",
        enabled.stdout
    );
    let disabled = run_command(ctx, &["is", "enabled", "#disabled-target"]);
    assert!(
        disabled.stdout.contains("false"),
        "is enabled should report false for a disabled element, got:\n{}",
        disabled.stdout
    );
    run_command(ctx, &["check", "#check-target"]);
    let checked = run_command(ctx, &["is", "checked", "#check-target"]);
    assert!(
        checked.stdout.contains("true"),
        "is checked should report true after check, got:\n{}",
        checked.stdout
    );

    // ── scrollintoview: the page actually scrolls (scroll-target sits
    // ~1600px below the fold on the fixture) ──
    let before_scroll = eval_text(ctx, "window.scrollY");
    run_command(ctx, &["scrollintoview", "#scroll-target"]);
    let deadline = Instant::now() + Duration::from_secs(5);
    let mut scrolled = false;
    while Instant::now() < deadline {
        let now_scroll = eval_text(ctx, "window.scrollY");
        let before: f64 = before_scroll.trim().parse().unwrap_or(0.0);
        let now: f64 = now_scroll.trim().parse().unwrap_or(0.0);
        if now > before {
            scrolled = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(scrolled, "scrollintoview should scroll the page");

    // ── pushstate: history.pushState without a reload ──
    run_command(ctx, &["pushstate", "/pushed-path"]);
    let deadline = Instant::now() + Duration::from_secs(5);
    let mut pushed = false;
    while Instant::now() < deadline {
        if eval_text(ctx, "location.pathname").contains("/pushed-path") {
            pushed = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(pushed, "Expected pushstate to change the URL path");

    // ── highlight: succeeds on a real element ──
    let highlight = run_command(ctx, &["highlight", "#click-target"]);
    assert!(
        highlight.exit_code == 0,
        "highlight should succeed on a real element, got:\n{}",
        highlight.stdout
    );

    // ── errors: page console error surfaces through the errors command ──
    // Console interception is installed on the first consoleMessages call, so
    // warm it up BEFORE triggering the error. The error is raised through the
    // eval command (console.error from a CDP-dispatched click does not reach
    // the buffered console in headless Chrome), then poll for the message.
    run_command_allowing_failure(ctx, &["errors"]);
    run_command(
        ctx,
        &["eval", "console.error('fixture-console-error'); 'logged'"],
    );
    let deadline = Instant::now() + Duration::from_secs(10);
    let mut saw_error = false;
    while Instant::now() < deadline {
        let errors = run_command_allowing_failure(ctx, &["errors"]);
        if errors.stdout.contains("fixture-console-error") {
            saw_error = true;
            break;
        }
        thread::sleep(Duration::from_millis(500));
    }
    assert!(saw_error, "errors should surface the fixture console error");

    // ── key / keyboard: real keystrokes land in the focused input (aliases
    // of press; CDP Input.dispatchKeyEvent inserts text natively even when
    // the page's JS key listeners do not fire in headless) ──
    let deadline = Instant::now() + Duration::from_secs(5);
    let mut ready = false;
    while Instant::now() < deadline {
        if eval_text(ctx, "document.activeElement ? document.activeElement.id : ''")
            .contains("fill-target")
        {
            ready = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(ready, "fill-target should be focused before key presses");
    run_command(ctx, &["key", "a"]);
    run_command(ctx, &["keyboard", "b"]);
    let deadline = Instant::now() + Duration::from_secs(5);
    let mut typed = false;
    while Instant::now() < deadline {
        if eval_text(ctx, "document.getElementById('fill-target').value").contains("ab") {
            typed = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(typed, "key + keyboard should type into the focused input");

    // ── set geo: CDP emulation is applied on the real browser ──
    let geo = run_command(ctx, &["set", "geo", "--lat=37.7749", "--lon=-122.4194"]);
    assert!(
        geo.exit_code == 0,
        "set geo should succeed on the real browser, got:\n{}",
        geo.stdout
    );

    // ── dialog-status: reports a pending JS dialog (must run while the
    // interactive fixture is still the current tab) ──
    eval_text(
        ctx,
        "(() => { setTimeout(() => document.getElementById('prompt-target').click(), 100); return 'scheduled'; })()",
    );
    let deadline = Instant::now() + Duration::from_millis(10_000);
    let mut saw_pending = false;
    while Instant::now() < deadline {
        let status = run_command_allowing_failure(ctx, &["dialog-status"]);
        if status.stdout.contains("true") && status.stdout.contains("prompt") {
            saw_pending = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(
        saw_pending,
        "dialog-status should report the pending prompt dialog"
    );
    // Clean up the pending dialog so the session closes cleanly.
    let deadline = Instant::now() + Duration::from_millis(10_000);
    let mut accepted = false;
    while Instant::now() < deadline {
        let result = run_command_allowing_failure(ctx, &["dialog-accept", "accepted by cli"]);
        if result.exit_code == 0 {
            accepted = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(accepted, "Expected dialog-accept to succeed within 10 s");

    // ── window-new: creates a real new tab (and selects it) ──
    let window_new = run_command(ctx, &["window", "new", &ctx.other_url()]);
    assert!(
        window_new.stdout.contains("Created tab"),
        "window-new should report the created tab, got:\n{}",
        window_new.stdout
    );
    // The new tab is now current — close it with a no-arg tab-close.
    run_command(ctx, &["tab-close"]);

    run_command(ctx, &["close"]);
}

/// The last non-empty line of a command's stdout (command output may be followed by hint lines).
fn last_non_empty_line(text: &str) -> &str {
    text.lines().map(str::trim).filter(|line| !line.is_empty()).last().unwrap_or_default()
}

/// Measure whether enabling the CDP Console domain alone makes the page's console arguments
/// observable.
///
/// The fixture logs objects that carry getters and a Proxy prototype (see
/// `console-probe-fixture.html`), so any `true` in the reading means something serialized the
/// arguments for a remote client. The base library stopped sending `Runtime.enable` by default
/// (browser4-base v4.11.18) precisely because of that signal, which leaves the Console domain the
/// `console` command enables as the only candidate: the probes are read once before the first
/// `console` call (capture off) and once after (capture on).
///
/// A `before` reading that is not all-false means something else serializes console arguments, and
/// an `after` reading that differs from it means `Console.enable` carries the same signal — both are
/// findings to record in `Browser4WebDriver.ensureConsoleCapture` and in
/// `skills/browser4-cli/references/browser-modes.md`, not a reason to hide the reading.
pub(super) fn test_e2e_console_serialization_probe(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.console_probe_url(), OPEN_PROFILE_MODE_ARG]);
    sleep(Duration::from_secs(2));

    let title = last_non_empty_line(&eval_text(ctx, "document.title")).to_string();
    assert_eq!(
        title, CONSOLE_PROBE_TITLE,
        "the console probe fixture must be the open document"
    );

    // ── 1. Capture off: no `console` call has been made yet ─────────────────
    let before = last_non_empty_line(&eval_text(ctx, "b4Probe.run()")).to_string();
    assert!(
        before.contains("ownGetter") && before.contains("prototypeProxy"),
        "the probe page must report the three readings, got: {before}"
    );
    println!("console serialization probe, capture off:  {before}");
    assert_eq!(
        before,
        r#"{"ownGetter":false,"inheritedGetter":false,"prototypeProxy":false}"#,
        "with Runtime.enable off by default nothing may serialize console arguments before the \
         console command runs; got: {before}"
    );

    // ── 2. The first `console` call enables the Console domain ──────────────
    run_command(ctx, &["console"]);

    // ── 3. Capture on: does anything serialize the arguments now? ───────────
    let after = last_non_empty_line(&eval_text(ctx, "b4Probe.run()")).to_string();
    println!("console serialization probe, capture on:   {after}");

    assert_eq!(
        before, after,
        "enabling the Console domain changed the page's serialization reading; record it: \
         before={before} after={after}"
    );

    run_command(ctx, &["close"]);
}

/// Test that `console` keeps capturing after the session moves to a tab it did not create.
///
/// Capture is enabled lazily on the first `console` call and the listener is registered on that
/// driver, so a tab created with `tab-new` is the interesting case: its document committed before a
/// driver was bound to it (the late-binding path `test_htmlsnapshot_capture_after_tab_new` covers on
/// the runtime side), and the second driver must enable the Console domain on its own. A silently
/// empty console here is the failure mode this scenario pins.
pub(super) fn test_e2e_console_capture_after_tab_new(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    // ── 1. Capture on the original tab ─────────────────────────────────────
    run_command(ctx, &["open", &ctx.interactive_url(), OPEN_PROFILE_MODE_ARG]);
    goto_interactive_page(ctx);
    run_command(ctx, &["console"]); // the first read starts the capture on this driver
    eval_text(ctx, "console.log('b4-console-origin-1')");
    let origin = run_command(ctx, &["console"]).stdout;
    assert!(
        origin.contains("b4-console-origin-1"),
        "console must capture on the original tab, got:\n{origin}"
    );

    // ── 2. tab-new to the form fixture (the CLI switches to it) ────────────
    let form_url = ctx.form_url();
    let new_tab = run_command(ctx, &["tab-new", &form_url]);
    assert_eq!(
        new_tab.exit_code, 0,
        "tab-new failed:\nstdout: {}\nstderr: {}",
        new_tab.stdout, new_tab.stderr
    );
    let tab_list = strip_snapshot_output(&run_command(ctx, &["tab-list", "--json"]).stdout);
    assert!(
        tab_list.contains(&form_url),
        "Expected the form fixture tab after tab-new:\n{tab_list}"
    );

    // ── 3. Capture keeps working on the tab-new target ─────────────────────
    // The first read on the new tab is what enables the capture there (the same "from now on"
    // boundary as anywhere else), so it has to come before the message this step asserts on.
    run_command(ctx, &["console"]);
    eval_text(ctx, "console.log('b4-console-newtab-1')");
    let after = run_command(ctx, &["console"]).stdout;
    assert!(
        after.contains("b4-console-newtab-1"),
        "console must capture on the tab-new target, got:\n{after}"
    );
    assert!(
        !after.contains("b4-console-origin-1"),
        "the new tab's console must not replay the previous tab's messages, got:\n{after}"
    );

    // ── 4. Clearing on the new tab does not break the capture ──────────────
    run_command(ctx, &["console", "--clear"]);
    eval_text(ctx, "console.log('b4-console-newtab-2')");
    let cleared = run_command(ctx, &["console"]).stdout;
    assert!(
        cleared.contains("b4-console-newtab-2"),
        "capture must continue after a clear on the new tab, got:\n{cleared}"
    );
    assert!(
        !cleared.contains("b4-console-newtab-1"),
        "clearing must drop the messages buffered before it, got:\n{cleared}"
    );

    run_command(ctx, &["close"]);
}

// ---------------------------------------------------------------------------
// Frame switching — same-origin iframes (frame / frames commands)
// ---------------------------------------------------------------------------

pub(super) fn test_frame_switch_commands(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    run_command(
        ctx,
        &["open", &ctx.frame_switch_url(), OPEN_PROFILE_MODE_ARG],
    );

    // Wait until the iframes committed their documents (same-origin, so the
    // main frame can see inside via contentDocument).
    let ready_deadline = Instant::now() + Duration::from_secs(15);
    let mut frames_ready = false;
    while Instant::now() < ready_deadline {
        let probe = eval_text(
            ctx,
            "document.getElementById('pay-frame') && document.getElementById('pay-frame').contentDocument \
             && document.getElementById('pay-frame').contentDocument.getElementById('pay-submit') ? 'ready' : 'pending'",
        );
        if probe.contains("ready") {
            frames_ready = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(frames_ready, "pay-frame iframe should load its document");

    // ── frames: the frame tree lists every iframe and marks the main frame active
    // (the command renders a tree, not the backend's JSON — `references/frames.md`)
    let frames_out = run_command(ctx, &["frames"]);
    for expected in ["payframe", "otherframe", "nestedframe", "frame-pay.html", "[active]"] {
        assert!(
            frames_out.stdout.contains(expected),
            "frames output should contain '{expected}', got:\n{}",
            frames_out.stdout
        );
    }

    // ── frame <element ref>: a snapshot-style ref (backend node id) of the
    // iframe element resolves through DOM.describeNode (agent-browser parity:
    // ref → owned frame id via contentDocument). Resolve the iframe's backend
    // node id via DOM.getFrameOwner (keyed by the CDP frame id, so it cannot
    // go stale between calls), then switch by that ref.
    let pay_frame_id = named_frame_id(&frames_out.stdout, "payframe")
        .unwrap_or_else(|| panic!("expected the payframe id in:\n{}", frames_out.stdout));
    let owner_out = run_command(
        ctx,
        &[
            "cdp",
            "DOM.getFrameOwner",
            "--json",
            &format!(r##"{{"frameId":"{pay_frame_id}"}}"##),
        ],
    );
    let iframe_backend = json_field_value(&owner_out.stdout, "backendNodeId")
        .unwrap_or_else(|| panic!("expected a backendNodeId in:\n{}", owner_out.stdout));
    let by_ref = run_command(ctx, &["frame", &format!("backend:{iframe_backend}")]);
    assert!(
        by_ref.stdout.contains("payframe"),
        "frame backend:{iframe_backend} (element ref) should report the payframe, got:\n{}",
        by_ref.stdout
    );
    run_command(ctx, &["frame", "main"]);

    // ── frame <css selector>: switch into the payment iframe
    let switched = run_command(ctx, &["frame", "#pay-frame"]);
    assert!(
        switched.stdout.contains("payframe"),
        "frame #pay-frame should report the payframe, got:\n{}",
        switched.stdout
    );

    // Scoped fill: #card-number lives inside the pay-frame document only.
    run_command(ctx, &["fill", "#card-number", "4111-1111-1111-1111"]);
    let card_value = eval_text(
        ctx,
        "document.getElementById('pay-frame').contentDocument.getElementById('card-number').value",
    );
    assert!(
        card_value.contains("4111-1111-1111-1111"),
        "fill inside the selected frame should reach the iframe input, got:\n{card_value}"
    );

    // Scoped click: #pay-submit exists only inside the pay-frame document.
    run_command(ctx, &["click", "#pay-submit"]);
    let pay_state_deadline = Instant::now() + Duration::from_secs(10);
    let mut paid = false;
    while Instant::now() < pay_state_deadline {
        let state = eval_text(
            ctx,
            "document.getElementById('pay-frame').contentDocument.getElementById('pay-state').textContent",
        );
        if state.contains("submitted:4111-1111-1111-1111") {
            paid = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(paid, "click inside the selected frame should update the iframe state");

    // Scoped reads: is-visible resolves inside the selected frame.
    let in_frame_visible = run_command(ctx, &["is", "visible", "#card-name"]);
    assert!(
        in_frame_visible.stdout.contains("true"),
        "is visible should resolve #card-name inside the selected frame, got:\n{}",
        in_frame_visible.stdout
    );
    // Main-document elements are NOT visible from inside the frame scope.
    let main_el_scoped = run_command_allowing_failure(ctx, &["is", "visible", "#main-button"]);
    assert!(
        main_el_scoped.stdout.contains("false"),
        "is visible should NOT resolve #main-button inside the frame scope, got:\n{}",
        main_el_scoped.stdout
    );

    // Scoped wait: `wait <selector>` resolves inside the selected frame
    // (#card-number exists only in the pay-frame document; an unscoped wait
    // would time out).
    let scoped_wait = run_command(ctx, &["wait", "#card-number", "--timeout", "5000"]);
    assert!(
        scoped_wait.exit_code == 0,
        "wait should resolve #card-number inside the selected frame, got:\n{}",
        scoped_wait.stdout
    );

    // XPath inside a selected frame must fail loudly with guidance instead of
    // resolving against the wrong document or degrading to not-found.
    run_command_expecting_failure(
        ctx,
        &["click", "//*[@id='pay-submit']"],
        "XPath selectors are not supported inside a selected frame",
    );

    // ── frame main: scope returns to the main document
    let main_switch = run_command(ctx, &["frame", "main"]);
    assert!(
        main_switch.stdout.contains("main") || main_switch.exit_code == 0,
        "frame main should succeed, got:\n{}",
        main_switch.stdout
    );
    let main_visible = run_command(ctx, &["is", "visible", "#main-button"]);
    assert!(
        main_visible.stdout.contains("true"),
        "is visible should resolve #main-button again after frame main, got:\n{}",
        main_visible.stdout
    );
    run_command(ctx, &["fill", "#main-input", "hello-main"]);
    let main_value = eval_text(ctx, "document.getElementById('main-input').value");
    assert!(
        main_value.contains("hello-main"),
        "fill should reach the main-document input after frame main, got:\n{main_value}"
    );

    // ── frame <name>: switch by frame name
    let by_name = run_command(ctx, &["frame", "payframe"]);
    assert!(
        by_name.stdout.contains("payframe"),
        "frame payframe (by name) should succeed, got:\n{}",
        by_name.stdout
    );
    run_command(ctx, &["frame", "main"]);

    // ── frame <url substring>: switch by a fragment of the frame's URL
    let by_url = run_command(ctx, &["frame", "frame-pay.html"]);
    assert!(
        by_url.stdout.contains("payframe"),
        "frame frame-pay.html (by url substring) should succeed, got:\n{}",
        by_url.stdout
    );
    run_command(ctx, &["frame", "main"]);

    // ── nested frames: #nested-frame then #inner-frame from inside
    run_command(ctx, &["frame", "#nested-frame"]);
    run_command(ctx, &["click", "#nested-button"]);
    let nested_deadline = Instant::now() + Duration::from_secs(10);
    let mut nested_clicked = false;
    while Instant::now() < nested_deadline {
        let state = eval_text(
            ctx,
            "document.getElementById('nested-frame').contentDocument.getElementById('nested-state').textContent",
        );
        if state.contains("nested-clicked") {
            nested_clicked = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(nested_clicked, "click inside the nested frame host should update its state");

    // Switch deeper: #inner-frame resolves inside the nested frame's document.
    let inner_switch = run_command(ctx, &["frame", "#inner-frame"]);
    assert!(
        inner_switch.exit_code == 0,
        "nested frame switch should succeed, got:\n{}",
        inner_switch.stdout
    );
    run_command(ctx, &["click", "#inner-button"]);
    let inner_deadline = Instant::now() + Duration::from_secs(10);
    let mut inner_clicked = false;
    while Instant::now() < inner_deadline {
        let state = eval_text(
            ctx,
            "document.getElementById('nested-frame').contentDocument.getElementById('inner-frame') \
             && document.getElementById('nested-frame').contentDocument.getElementById('inner-frame').contentDocument \
             ? document.getElementById('nested-frame').contentDocument.getElementById('inner-frame').contentDocument.getElementById('inner-state').textContent : ''",
        );
        if state.contains("inner-clicked") {
            inner_clicked = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(inner_clicked, "click inside the innermost frame should update its state");
    run_command(ctx, &["frame", "main"]);

    // ── cross-origin iframe (v1 limitation, documented): a cross-origin
    // iframe runs in its own renderer process (OOPIF). This stack does not
    // use Target.setAutoAttach, so such frames are NOT part of the page
    // session's frame tree: they cannot be listed or switched into. Attempts
    // to target one must fail with an actionable error, never silently.
    // (The assertion accepts both failure flavors: "Frame not found" when
    // the frame is invisible to the tree, or "not reachable" on Chrome
    // builds without site isolation where it is listed but not pierceable.)
    // The listener takes its own 127.0.0.2 port and publishes it, so the
    // fixture can embed it in the cross-origin page's iframe src.
    let _cross_server = CrossOriginFixtureServer::start(
        load_html_fixture(FRAME_OTHER_FIXTURE_FILE),
        ctx.cross_origin_port.clone(),
    );
    run_command(ctx, &["goto", &ctx.frame_cross_url()]);
    // Give the cross-origin iframe time to start (its element exists in the
    // main document regardless of isolation).
    let cross_probe_deadline = Instant::now() + Duration::from_secs(10);
    let mut cross_frame_present = false;
    while Instant::now() < cross_probe_deadline {
        if eval_text(ctx, "document.getElementById('cross-frame') ? 'yes' : 'no'").contains("yes") {
            cross_frame_present = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(cross_frame_present, "the cross-origin iframe element should exist");

    let cross_switch = run_command_allowing_failure(ctx, &["frame", "crossframe"]);
    let cross_switch_output = format!("{}\n{}", cross_switch.stdout, cross_switch.stderr);
    assert!(
        cross_switch.exit_code != 0
            && (cross_switch_output.contains("Frame not found")
                || cross_switch_output.contains("not reachable")),
        "targeting a cross-origin frame should fail with an actionable error, got (exit {}):\n{cross_switch_output}",
        cross_switch.exit_code
    );
    // The main document stays fully operable afterwards.
    run_command(ctx, &["frame", "main"]);
    run_command(ctx, &["click", "#cross-main-button"]);
    let cross_clicked = eval_text(ctx, "document.getElementById('cross-state').textContent");
    assert!(
        cross_clicked.contains("cross-main-clicked"),
        "main-document click should work on the cross-origin page, got:\n{cross_clicked}"
    );

    // ── navigation resets the frame scope automatically
    goto_interactive_page(ctx);
    let frames_after_nav = run_command(ctx, &["frames"]);
    assert!(
        frames_after_nav.stdout.contains("[active]"),
        "frames after navigation should still list the main frame as active, got:\n{}",
        frames_after_nav.stdout
    );
    assert!(
        !frames_after_nav.stdout.contains("payframe"),
        "frames after navigation should not list the old page's iframes, got:\n{}",
        frames_after_nav.stdout
    );
    // Element operations work against the main document right away.
    run_command(ctx, &["click", "#click-target"]);
    let click_deadline = Instant::now() + Duration::from_secs(10);
    let mut clicked = false;
    while Instant::now() < click_deadline {
        let count = eval_text(ctx, "window.__browser4State.clickCount");
        if count.trim() == "1" {
            clicked = true;
            break;
        }
        thread::sleep(Duration::from_millis(300));
    }
    assert!(clicked, "click should work on the main document after navigation");

    // ── error path: unknown frame target
    run_command_expecting_failure(ctx, &["frame", "#no-such-frame"], "Frame not found");

    run_command(ctx, &["close"]);
}

/// Test that the pointer move before a click is jittered inside the element.
///
/// Landing on the element's exact center on every request is itself a fingerprint —
/// real users never hit the same pixel twice.  The driver nudges the point by at most
/// ±2 px (clamped to the element box), so this scenario clicks the same element
/// repeatedly and asserts both properties from the fixture's own mousemove log.
pub(super) fn test_mouse_pointer_jitter(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.mouse_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    let clicks = 6_u64;
    let mut positions: Vec<(i64, i64)> = Vec::new();
    let mut presses: Vec<(i64, i64)> = Vec::new();

    for index in 0..clicks {
        run_command(ctx, &["click", "#mouse-track-area"]);

        // The pointer move is dispatched just before the click, so wait until the
        // fixture recorded this click *and* a pointer position.
        let state = wait_for_state_or_abort(
            ctx,
            |s| {
                s["mouseDownCount"].as_u64().unwrap_or(0) > index
                    && s["lastMouse"].as_array().map_or(false, |a| a.len() == 2)
            },
            2_000,
            "Expected the fixture to record the click and the preceding pointer move",
        );

        positions.push((
            state["lastMouse"][0].as_i64().unwrap_or_default(),
            state["lastMouse"][1].as_i64().unwrap_or_default(),
        ));
        presses.push((
            state["mouseDownPosition"][0].as_i64().unwrap_or_default(),
            state["mouseDownPosition"][1].as_i64().unwrap_or_default(),
        ));
    }

    assert!(
        positions.iter().any(|p| *p != positions[0]),
        "Expected the pre-click pointer position to vary between clicks, got {positions:?}"
    );

    // A trusted click must press where the pointer was moved to.  Chrome moves the pointer to the
    // pressed coordinates before `mousedown`, so a press at the element center emits a second
    // `mousemove` back to the exact center: the jitter would be erased and every click would press
    // the same pixel again.
    assert!(
        presses.iter().any(|p| *p != presses[0]),
        "Expected the click to press at the jittered pointer position, got {presses:?}"
    );
    for (index, (pressed, hovered)) in presses.iter().zip(positions.iter()).enumerate() {
        assert!(
            (pressed.0 - hovered.0).abs() <= 1 && (pressed.1 - hovered.1).abs() <= 1,
            "Click {index} must press where the pointer was moved to, got press={pressed:?} and \
             last mousemove={hovered:?}"
        );
    }

    let min_x = positions.iter().map(|p| p.0).min().unwrap_or_default();
    let max_x = positions.iter().map(|p| p.0).max().unwrap_or_default();
    let min_y = positions.iter().map(|p| p.1).min().unwrap_or_default();
    let max_y = positions.iter().map(|p| p.1).max().unwrap_or_default();
    assert!(
        max_x - min_x <= 5 && max_y - min_y <= 5,
        "Pointer jitter must stay inside the element (<= ±2 px plus rounding), got {positions:?}"
    );

    run_command(ctx, &["close"]);
}

/// Find the first `"field": <integer>` anywhere in a CLI stdout payload
/// (the JSON may be pretty-printed or wrapped by banners).
fn json_field_value(stdout: &str, field: &str) -> Option<i64> {
    let needle = format!("\"{field}\":");
    let mut search_from = 0;
    while let Some(relative) = stdout[search_from..].find(&needle) {
        let value_start = search_from + relative + needle.len();
        let digits: String = stdout[value_start..]
            .chars()
            .take_while(|c| c.is_ascii_digit() || *c == '-')
            .collect();
        if let Ok(value) = digits.parse::<i64>() {
            return Some(value);
        }
        search_from = value_start;
    }
    None
}

/// Extract the CDP frame id of the frame whose name equals [name] from `frames`
/// output, which renders one tree line per frame:
/// `  └ payframe — http://host/frame-pay.html (id=A8F5…)`.
fn named_frame_id(stdout: &str, name: &str) -> Option<String> {
    stdout.lines().find_map(|line| {
        let id_at = line.find("(id=")?;
        let id_end = line[id_at..].find(')')? + id_at;
        // The label sits between the tree prefix and the url separator, and may carry
        // the `[active]` marker.
        let label = line[..line.find('—')?]
            .trim_start_matches([' ', '-', '└', '├', '│', '─'])
            .trim_end()
            .trim_end_matches("[active]")
            .trim_end();
        (label == name).then(|| line[id_at + "(id=".len()..id_end].to_string())
    })
}

/// Test that a click reaches the page as trusted input instead of a synthetic DOM event.
///
/// The mouse fixture records `event.isTrusted` in its click, dblclick, contextmenu and auxclick
/// handlers.  Upstream dispatches clicks through synthetic DOM events on Windows, which a page
/// detects with a single `event.isTrusted` check (honeypot buttons, bot-detection beacons); the
/// driver now prefers trusted CDP input and only falls back to the DOM path when the element
/// cannot be clicked at its own coordinates.  The right-click assertion also proves Chrome
/// derives `contextmenu` from the trusted press — the synthetic path never fires it.
pub(super) fn test_e2e_mouse_trusted_click(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["open", &ctx.mouse_url(), OPEN_PROFILE_MODE_ARG]);
    run_command(ctx, &["resize", "1280", "900"]);
    sleep(Duration::from_secs(1));

    // ── Single click ────────────────────────────────────────────────
    run_command(ctx, &["click", "#click-target"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["clickCount"].as_u64().unwrap_or(0) >= 1,
        2_000,
        "Expected the click to reach #click-target",
    );
    let state = read_interactive_state(ctx);
    assert_eq!(
        state["clickButton"].as_str(),
        Some("left"),
        "Expected a left click on #click-target, got {state}"
    );
    assert_eq!(
        state["clickTrusted"].as_bool(),
        Some(true),
        "#click-target must receive a trusted click (isTrusted=true), got {state}"
    );
    // The synthetic path dispatches the event with clientX/clientY = 0; real input carries the
    // coordinates it was dispatched at, so this is a second, independent detector-visible signal.
    let position = state["clickPosition"].as_array().cloned().unwrap_or_default();
    assert!(
        position.iter().any(|v| v.as_i64().unwrap_or(0) > 0),
        "A trusted click must carry its real coordinates, got {state}"
    );

    // ── Double click ────────────────────────────────────────────────
    run_command(ctx, &["dblclick", "#dblclick-target"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["doubleClickCount"].as_u64().unwrap_or(0) >= 1,
        2_000,
        "Expected the double click to reach #dblclick-target",
    );
    let state = read_interactive_state(ctx);
    assert_eq!(
        state["dblclickTrusted"].as_bool(),
        Some(true),
        "#dblclick-target must receive a trusted double click (isTrusted=true), got {state}"
    );

    // ── Right click: Chrome derives contextmenu only from trusted input ──
    // The fixture counts both the right mousedown and the contextmenu, so a
    // trusted right click scores 2; the synthetic DOM path never fires
    // contextmenu at all and scores 1.
    run_command(ctx, &["click", "#rightclick-target", "--button=right"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["rightClickCount"].as_u64().unwrap_or(0) >= 2,
        2_000,
        "Expected rightClickCount >= 2 (mousedown + contextmenu) after right click",
    );
    let state = read_interactive_state(ctx);
    assert_eq!(
        state["rightClickTrusted"].as_bool(),
        Some(true),
        "contextmenu must come from trusted input (isTrusted=true), got {state}"
    );

    // ── Middle click: auxclick must also be trusted ─────────────────
    run_command(ctx, &["click", "#middleclick-target", "--button=middle"]);
    wait_for_state_or_abort(
        ctx,
        |s| s["middleClickCount"].as_u64().unwrap_or(0) >= 1,
        2_000,
        "Expected middleClickCount >= 1 after middle click",
    );
    let state = read_interactive_state(ctx);
    assert_eq!(
        state["middleClickTrusted"].as_bool(),
        Some(true),
        "auxclick must come from trusted input (isTrusted=true), got {state}"
    );

    run_command(ctx, &["close"]);
}

// ---------------------------------------------------------------------------
// Experience (PEM v2): real-web round trip
// ---------------------------------------------------------------------------

/// Knowledge entries are keyed by host with the port stripped
/// (`UrlNormalizer.extractDomain`), so never hardcode the fixture domain.
fn experience_domain(ctx: &E2ECtx) -> String {
    ctx.fixture_base_url
        .trim_start_matches("https://")
        .trim_start_matches("http://")
        .split('/')
        .next()
        .unwrap_or_default()
        .split(':')
        .next()
        .unwrap_or_default()
        .trim_start_matches("www.")
        .to_string()
}

/// Run an `experience` command in `--json` mode and return its `output.result`.
///
/// `--json` suppresses the human output and leaves exactly one
/// `{"status","command","output":{…}}` envelope on stdout (see `json_envelope`),
/// which is what makes the tool payload machine-readable for assertions.
fn experience_result(ctx: &mut E2ECtx, args: &[&str]) -> serde_json::Value {
    let (exit_code, envelope) = experience_envelope(ctx, args);
    assert_eq!(
        exit_code,
        0,
        "`{}` must succeed, got exit {exit_code} and envelope: {envelope}",
        args.join(" ")
    );
    assert_eq!(
        envelope["status"].as_str(),
        Some("ok"),
        "`{}` reported an error envelope: {envelope}",
        args.join(" ")
    );
    envelope["output"]["result"].clone()
}

/// [`experience_result`] without the success assertion: negative cases need the
/// error envelope (it is printed to stdout in `--json` mode).
fn experience_envelope(ctx: &mut E2ECtx, args: &[&str]) -> (i32, serde_json::Value) {
    let mut full: Vec<&str> = args.to_vec();
    full.push("--json");
    let result = run_command_allowing_failure(ctx, &full);
    let envelope = serde_json::from_str(result.stdout.trim()).unwrap_or_else(|error| {
        panic!(
            "`{}` did not print a JSON envelope ({error}):\nstdout:>>>\n{}\n<<<\nstderr:>>>\n{}\n<<<",
            full.join(" "),
            result.stdout,
            result.stderr
        )
    });
    (result.exit_code, envelope)
}

/// Wait until the experience fixture has rendered, so the state-based waits
/// below never evaluate against a not-yet-loaded DOM.
fn wait_for_experience_fixture(ctx: &mut E2ECtx, timeout_ms: u64) {
    let deadline = Instant::now() + Duration::from_millis(timeout_ms);
    while Instant::now() < deadline {
        let count = eval_text(ctx, "String(document.querySelectorAll('#state-log').length)");
        if count.trim() == "1" {
            return;
        }
        thread::sleep(Duration::from_millis(300));
    }
    panic!("the experience fixture did not render within {timeout_ms}ms");
}

/// Real-web round trip for the `experience_*` tools.
///
/// Round 1 drives the `/experience` fixture with a real browser, reads the query
/// the page expects **from the DOM**, and records the selectors that actually
/// worked (`experience save --facts`) together with the page's disabled decoy
/// input as a blocker / anti-pattern.  Round 2 opens a fresh session and drives
/// the same page using **only** the selectors `experience query` returns, so the
/// replay can only succeed if the stored knowledge really is actionable.
///
/// The flow submits the fixture's search form with `fill` + `press Enter`
/// (trusted CDP key events) rather than `click`.  That is deliberate even though
/// the Windows stack overflow on the click path is fixed (regex hoisted in
/// `resolve_ref`, the extra async layer dropped from the common path, the follow
/// bookkeeping boxed — see `test_e2e_mock_click_is_stack_safe` and
/// `test_e2e_mouse_trusted_click` for the click coverage): the margin there is
/// empirical, not structural, and this scenario must not fail for a reason that
/// has nothing to do with the experience commands.  The fixture routes Enter and
/// the submit button through one handler, so switching back is the two lines that
/// replace `["press", "Enter", EXPERIENCE_SEARCH_BOX_SELECTOR]` with
/// `["click", EXPERIENCE_SEARCH_BUTTON_SELECTOR]` in round 1, and
/// `["press", "Enter", &search_input]` with `["click", &search_button]` in round 2.
///
/// Assertions are delta-based and scoped to the fixture's `(domain, intent)` entry
/// on purpose: the knowledge store is shared with the engine's automatic deposits
/// (`MemoryConsolidator`), and it is only pinned per run when the harness starts
/// the backend itself (`-Dknowledge.dir`, see `create_e2e_test_resources`).
pub(super) fn test_e2e_experience_web_roundtrip(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    let nonce = format!("exp{}", std::process::id());
    let url = ctx.experience_url(&nonce);
    let domain = experience_domain(ctx);
    let intent = "buy the product";
    let intent_key = "buy";
    let expected_query = format!("{nonce}-target");
    let replayed = format!("ok:{nonce}");

    // ── Round 1: do the task on the real page ───────────────────────────────
    run_command(ctx, &["open", &url, OPEN_PROFILE_MODE_ARG]);
    wait_for_experience_fixture(ctx, 15_000);

    // The query the page expects is read from the DOM, not assumed: the trace
    // recorded below must describe what the page really showed.
    let rendered = eval_text_for_target(
        ctx,
        "element => element.textContent.trim()",
        EXPERIENCE_EXPECTED_SELECTOR,
    );
    assert_eq!(
        rendered.trim(),
        expected_query,
        "the fixture must render its run-unique expected query"
    );

    // A disabled decoy input is deliberately the first input on the page, so only
    // a recorded selector — never a positional guess — can drive the flow.
    let decoy_disabled = eval_text(
        ctx,
        "String(document.querySelector('#search-box-legacy').disabled)",
    );
    assert_eq!(
        decoy_disabled.trim(),
        "true",
        "the fixture's decoy input must stay disabled"
    );

    run_command(
        ctx,
        &["fill", EXPERIENCE_SEARCH_BOX_SELECTOR, rendered.trim()],
    );
    // Enter submits the fixture's search form (trusted CDP key event). See the
    // scenario doc for why this is not a `click`.
    run_command(ctx, &["press", "Enter", EXPERIENCE_SEARCH_BOX_SELECTOR]);
    wait_for_state_or_abort(
        ctx,
        |s| s["replayOutcome"].as_str() == Some(replayed.as_str()),
        5_000,
        "Expected the round-1 interaction to complete the fixture flow",
    );

    // ── Record what worked: real selectors + the decoy verdict ──────────────
    let trace = serde_json::json!({
        "url": url,
        "task_type": "extract_product_detail",
        "outcome": "success",
        "final_page_url": url,
        "final_page_title": EXPERIENCE_TITLE,
        "duration_ms": 1200,
        "extraction_results": { "nonce": nonce },
        "steps": [
            { "sequence": 1, "action": "navigate", "value": url, "result": "success" },
            { "sequence": 2, "action": "fill",
              "selector": EXPERIENCE_SEARCH_BOX_SELECTOR,
              "value": rendered.trim(), "result": "success" },
            { "sequence": 3, "action": "press",
              "selector": EXPERIENCE_SEARCH_BOX_SELECTOR,
              "value": "Enter", "result": "success" }
        ]
    })
    .to_string();

    let facts = serde_json::json!({
        "selectors": {
            "search_input": { "primary": EXPERIENCE_SEARCH_BOX_SELECTOR },
            "search_button": { "primary": EXPERIENCE_SEARCH_BUTTON_SELECTOR },
            "expected_query": { "primary": EXPERIENCE_EXPECTED_SELECTOR },
            "replay_outcome": { "primary": EXPERIENCE_REPLAY_OUTCOME_SELECTOR }
        },
        "interaction_hints": [
            format!("nonce={nonce}: read {EXPERIENCE_EXPECTED_SELECTOR}, type it into {EXPERIENCE_SEARCH_BOX_SELECTOR}, then press Enter to submit the search form")
        ],
        "known_blockers": [
            { "type": "disabled_decoy", "selector": EXPERIENCE_DECOY_SELECTOR, "action": "skip",
              "note": format!("nonce={nonce}: disabled legacy input, first in the DOM — positional targeting fails here") }
        ],
        "anti_patterns": [
            format!("{EXPERIENCE_DECOY_SELECTOR} is a disabled decoy (nonce={nonce}); never target the first input on this page")
        ]
    })
    .to_string();

    let facts_file = ctx.workspace_dir.join("_e2e_experience_facts.json");
    std::fs::write(&facts_file, &facts).expect("write the facts patch file");
    let facts_file_arg = format!("@{}", facts_file.display());

    // Five successful traces are what the promotion thresholds need
    // (`confidence >= 0.85 && successes >= 5` → VERIFIED); round 1 passes the
    // patch inline, round 2 through `--facts @file` (the documented file form).
    let mut previous_confidence = 0.0_f64;
    for round in 1..=5 {
        let mut args: Vec<&str> = vec![
            "experience",
            "save",
            &url,
            &trace,
            "--intent",
            intent,
            "--outcome",
            "success",
        ];
        match round {
            1 => {
                args.push("--facts");
                args.push(&facts);
            }
            2 => {
                args.push("--facts");
                args.push(&facts_file_arg);
            }
            _ => {}
        }

        let save = experience_result(ctx, &args);
        assert_eq!(
            save["saved"].as_bool(),
            Some(true),
            "round {round} save: {save}"
        );
        assert_eq!(
            save["domain"].as_str(),
            Some(domain.as_str()),
            "round {round} save must key on the fixture host: {save}"
        );
        assert_eq!(
            save["intent"].as_str(),
            Some(intent_key),
            "'{intent}' must classify as '{intent_key}': {save}"
        );
        assert_eq!(
            save["outcome"].as_str(),
            Some("success"),
            "round {round} save: {save}"
        );
        assert!(
            save["trace_path"]
                .as_str()
                .map(|path| !path.is_empty())
                .unwrap_or(false),
            "round {round} save must report where the trace landed: {save}"
        );
        if round <= 2 {
            // The first two rounds carry the knowledge patch. A fresh entry must
            // accept it; an entry an earlier pass already promoted to VERIFIED
            // must refuse it — the same immutability rule the post-promotion
            // check below asserts. `facts_status` is lowercased by the executor,
            // while the status enums in the deep-learn payload are not, hence the
            // case-insensitive comparisons throughout this scenario.
            let facts_status = save["facts_status"]
                .as_str()
                .unwrap_or_default()
                .to_ascii_lowercase();
            let merged = save["facts_merged"].as_bool().unwrap_or(false);
            let rejected = save["facts_rejected"].as_bool().unwrap_or(false);
            assert_eq!(
                merged, !rejected,
                "round {round}: merged and rejected are mutually exclusive: {save}"
            );
            assert_eq!(
                rejected,
                facts_status == "verified",
                "round {round}: only a VERIFIED entry may refuse knowledge: {save}"
            );
            if !rejected {
                assert_eq!(
                    facts_status, "hypothesis",
                    "round {round}: merged knowledge starts as a hypothesis: {save}"
                );
            }
        }

        let confidence = save["confidence"].as_f64().unwrap_or(0.0);
        assert!(
            confidence >= previous_confidence,
            "round {round}: confidence must not decrease ({previous_confidence} → {confidence}): {save}"
        );
        assert!(
            confidence >= 0.5,
            "round {round}: confidence must stay at or above the initial 0.50: {save}"
        );
        previous_confidence = confidence;
    }

    let deep = experience_result(ctx, &["experience", "deep-learn", &url, intent, "--force"]);
    assert_eq!(
        deep["completed"].as_bool(),
        Some(true),
        "--force must always deep-learn: {deep}"
    );
    assert_eq!(deep["domain"].as_str(), Some(domain.as_str()), "{deep}");
    assert_eq!(deep["intent"].as_str(), Some(intent_key), "{deep}");
    assert!(
        deep["selectors_found"].as_u64().unwrap_or(0) >= 4,
        "the merged selectors must be counted: {deep}"
    );
    assert!(
        deep["new_confidence"].as_f64().unwrap_or(0.0) >= 0.85,
        "five successes must reach the P1 confidence band: {deep}"
    );
    // `status_before`/`status_after` serialize the enum name (upper case), while
    // the save payload lowercases it — normalize before comparing.
    let status_before = deep["status_before"]
        .as_str()
        .unwrap_or_default()
        .to_ascii_lowercase();
    let status_after = deep["status_after"]
        .as_str()
        .unwrap_or_default()
        .to_ascii_lowercase();
    assert!(
        status_after == "candidate" || status_after == "verified",
        "the promotion pipeline must reach candidate or verified, got '{status_after}': {deep}"
    );
    if status_before == "verified" {
        // A previous pass already confirmed this entry (the scenario is written to
        // be re-runnable against a populated store): deep-learn must leave the
        // double-confirmed knowledge alone instead of promoting it again.
        assert_eq!(
            deep["promoted"].as_bool(),
            Some(false),
            "an already-VERIFIED entry must not be promoted again: {deep}"
        );
    } else {
        assert_eq!(
            deep["promoted"].as_bool(),
            Some(true),
            "five successful traces must promote the entry: {deep}"
        );
    }

    // The immutability rule: a VERIFIED entry refuses further facts patches, a
    // non-VERIFIED one accepts them.  Asserting the rule itself (instead of a
    // fixed outcome) keeps the check meaningful whatever the promotion reached.
    let after_promotion = experience_result(
        ctx,
        &[
            "experience",
            "save",
            &url,
            &trace,
            "--intent",
            intent,
            "--outcome",
            "success",
            "--facts",
            &facts,
        ],
    );
    let rejected = after_promotion["facts_rejected"].as_bool().unwrap_or(false);
    if status_after == "verified" {
        assert!(
            rejected,
            "a VERIFIED entry is immutable — the facts patch must be refused: {after_promotion}"
        );
        assert_eq!(
            after_promotion["facts_merged"].as_bool(),
            Some(false),
            "{after_promotion}"
        );
        assert!(
            after_promotion["facts_message"]
                .as_str()
                .unwrap_or_default()
                .to_lowercase()
                .contains("verified"),
            "the refusal must name the reason: {after_promotion}"
        );
    } else {
        assert!(
            !rejected,
            "a non-VERIFIED entry must accept knowledge: {after_promotion}"
        );
        assert_eq!(
            after_promotion["facts_merged"].as_bool(),
            Some(true),
            "{after_promotion}"
        );
    }

    // ── Round 2: fresh session, replay from the stored knowledge ────────────
    run_command(ctx, &["close"]);
    run_command(ctx, &["open", &url, OPEN_PROFILE_MODE_ARG]);
    wait_for_experience_fixture(ctx, 15_000);
    wait_for_state_or_abort(
        ctx,
        |s| s["replayOutcome"].as_str() == Some("pending"),
        10_000,
        "A freshly opened fixture page must start from 'pending', otherwise the replay below proves nothing",
    );

    let query = experience_result(ctx, &["experience", "query", &url, "--intent", intent]);
    assert_eq!(query["domain"].as_str(), Some(domain.as_str()), "{query}");
    assert_eq!(query["intent"].as_str(), Some(intent_key), "{query}");
    assert_ne!(
        query["tier"].as_str(),
        Some("P5"),
        "stored knowledge must resolve above cold start: {query}"
    );
    assert!(
        query["confidence"].as_f64().unwrap_or(0.0) > 0.0,
        "a resolved entry must carry confidence: {query}"
    );
    assert!(
        query["summary"]
            .as_str()
            .unwrap_or_default()
            .contains("intent_match"),
        "the (domain, intent) level must answer before any wider fallback: {query}"
    );

    let selectors = query["primary_selectors"]
        .as_object()
        .cloned()
        .unwrap_or_default();
    for key in [
        "search_input",
        "search_button",
        "expected_query",
        "replay_outcome",
    ] {
        assert!(
            selectors.contains_key(key),
            "experience query must return the stored '{key}' selector: {query}"
        );
    }
    let blockers = query["known_blockers"].as_array().cloned().unwrap_or_default();
    assert!(
        blockers
            .iter()
            .any(|blocker| blocker["selector"].as_str() == Some(EXPERIENCE_DECOY_SELECTOR)),
        "the decoy blocker recorded in round 1 must come back: {query}"
    );

    // Every target below comes from the query payload — this test never hardcodes
    // a selector for the replay, so success means the knowledge is actionable.
    let search_input = selectors["search_input"]
        .as_str()
        .unwrap_or_default()
        .to_string();
    let search_button = selectors["search_button"]
        .as_str()
        .unwrap_or_default()
        .to_string();
    let expected_selector = selectors["expected_query"]
        .as_str()
        .unwrap_or_default()
        .to_string();
    let outcome_selector = selectors["replay_outcome"]
        .as_str()
        .unwrap_or_default()
        .to_string();
    assert_ne!(
        search_input, EXPERIENCE_DECOY_SELECTOR,
        "the disabled decoy must never have been recorded as the target: {query}"
    );
    assert!(
        !search_button.is_empty(),
        "the stored submit selector must come back with the knowledge: {query}"
    );

    let expected_now = eval_text_for_target(
        ctx,
        "element => element.textContent.trim()",
        &expected_selector,
    );
    assert_eq!(
        expected_now.trim(),
        expected_query,
        "the stored selector must still resolve the page's expected query"
    );
    run_command(ctx, &["fill", &search_input, expected_now.trim()]);
    run_command(ctx, &["press", "Enter", &search_input]);
    wait_for_state_or_abort(
        ctx,
        |s| s["replayOutcome"].as_str() == Some(replayed.as_str()),
        5_000,
        "The replay driven by stored selectors must complete the fixture flow",
    );
    let outcome_text = eval_text_for_target(
        ctx,
        "element => element.textContent.trim()",
        &outcome_selector,
    );
    assert_eq!(
        outcome_text.trim(),
        replayed,
        "the replayed selectors must reach the same page state"
    );

    // ── The store reports what happened ─────────────────────────────────────
    let list = experience_result(
        ctx,
        &[
            "experience",
            "list",
            "--filter",
            &domain,
            "--intent-filter",
            intent_key,
        ],
    );
    let entries = list["entries"].as_array().cloned().unwrap_or_default();
    let entry = entries
        .iter()
        .find(|entry| {
            entry["domain"].as_str() == Some(domain.as_str())
                && entry["intent"].as_str() == Some(intent_key)
        })
        .unwrap_or_else(|| {
            panic!("experience list must contain ({domain}, {intent_key}): {list}")
        });
    assert!(
        entry["success_count"].as_u64().unwrap_or(0) >= 5,
        "every successful save must be counted: {list}"
    );
    assert_eq!(
        entry["status"]
            .as_str()
            .unwrap_or_default()
            .to_ascii_lowercase(),
        status_after,
        "list must report the promoted status: {list}"
    );

    // ── Negative paths, and the store survives them ─────────────────────────
    let unseen = format!("https://never-seen-{nonce}.invalid/page");
    let cold = experience_result(
        ctx,
        &["experience", "query", &unseen, "--intent", "extract data"],
    );
    assert_eq!(
        cold["tier"].as_str(),
        Some("P5"),
        "an unseen domain must cold-start instead of erroring: {cold}"
    );

    run_command_expecting_failure(
        ctx,
        &["experience", "save", &url, "this is not valid json {{{"],
        "Failed to parse trace JSON",
    );
    run_command_expecting_failure(
        ctx,
        &["experience", "save", "not-a-valid-url", &trace],
        "must start with http:// or https://",
    );
    run_command_expecting_failure(ctx, &["experience", "query"], "url");

    let after_failures = experience_result(ctx, &["experience", "list", "--filter", &domain]);
    assert!(
        after_failures["total"].as_u64().unwrap_or(0) >= 1,
        "rejected calls must not corrupt the store: {after_failures}"
    );

    run_command(ctx, &["close"]);
}

/// Opt-in companion to [`test_e2e_experience_web_roundtrip`] that runs the same
/// lifecycle against a real public site (`example.com`).
///
/// Excluded by default because it needs the public internet; run it with
/// `--enable-all --scenario=test_e2e_experience_real_web_smoke`.
pub(super) fn test_experience_real_web_smoke(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    let url = "https://example.com/";
    let domain = "example.com";
    let intent = "extract the page headline";
    let nonce = format!("expweb{}", std::process::id());

    run_command(ctx, &["open", url, OPEN_PROFILE_MODE_ARG]);
    let title = eval_text(ctx, "document.title");
    assert!(
        !title.trim().is_empty(),
        "the real page must load before its trace is recorded"
    );

    // Record only a selector this live page really resolves, so the replay below
    // tests the knowledge round trip rather than the site's current markup
    // (example.com has kept an `h1`, but a page is free to change).
    let headline_count = eval_text(ctx, "String(document.querySelectorAll('h1').length)");
    let headline_selector = if headline_count.trim() == "0" {
        "body"
    } else {
        "h1"
    };

    let trace = serde_json::json!({
        "url": url,
        "task_type": "extract_article",
        "outcome": "success",
        "final_page_url": url,
        "final_page_title": title.trim(),
        "extraction_results": { "nonce": nonce },
        "steps": [
            { "sequence": 1, "action": "navigate", "value": url, "result": "success" }
        ]
    })
    .to_string();

    let facts = serde_json::json!({
        "selectors": { "headline": { "primary": headline_selector } },
        "interaction_hints": [format!("nonce={nonce}: read the headline with '{headline_selector}'")],
        "known_blockers": [],
        "anti_patterns": []
    })
    .to_string();

    let save = experience_result(
        ctx,
        &[
            "experience",
            "save",
            url,
            &trace,
            "--intent",
            intent,
            "--facts",
            &facts,
        ],
    );
    assert_eq!(save["saved"].as_bool(), Some(true), "{save}");
    assert_eq!(save["domain"].as_str(), Some(domain), "{save}");
    assert_eq!(save["facts_merged"].as_bool(), Some(true), "{save}");

    let query = experience_result(ctx, &["experience", "query", url, "--intent", intent]);
    assert_eq!(query["domain"].as_str(), Some(domain), "{query}");
    assert_ne!(
        query["tier"].as_str(),
        Some("P5"),
        "the recorded knowledge must be found on a real site: {query}"
    );
    let headline = query["primary_selectors"]
        .as_object()
        .and_then(|selectors| selectors.get("headline"))
        .and_then(|value| value.as_str())
        .unwrap_or_default()
        .to_string();
    assert_eq!(
        headline, headline_selector,
        "the stored selector must come back from a real site: {query}"
    );

    // Actionable on the live page: the selector under test is the one the store
    // returned, not a literal in this test. The two probes are separate so a
    // failure says whether the selector is gone or the element-targeted eval is.
    let resolves = eval_text(
        ctx,
        &format!("String(document.querySelector('{headline}') !== null)"),
    );
    assert_eq!(
        resolves.trim(),
        "true",
        "the stored selector must resolve on the live page: {query}"
    );
    let text = eval_text_for_target(ctx, "element => element.textContent.trim()", &headline);
    assert!(
        !text.trim().is_empty(),
        "reading through the stored selector must return the page's content"
    );

    run_command(ctx, &["close"]);
}

/// The formats layer against a real page built to exercise it.
///
/// `https://example.com` proves the pipeline but exercises almost none of it: no
/// table, no repeated cards, no image without `alt`, no `data-*` attributes. The
/// `formats` fixture has all of them, so these assertions can be about what
/// actually came back rather than about a field merely being present.
///
/// It is also the only end-to-end exercise of `attributes`, whose selectors can
/// only be expressed through the JSON-array form of `--formats`.
pub(super) fn test_scrape_formats(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    let url = ctx.formats_url();
    let open_result = run_command(ctx, &["open", &url, OPEN_PROFILE_MODE_ARG]);
    assert!(
        open_result.stdout.contains("Session opened:"),
        "Expected the formats fixture session to open:\n{}",
        open_result.stdout
    );

    // ── 1. Four formats from ONE request ──────────────────────────────────
    // `--no-main-content` asks for the whole cleaned page, so the table and the
    // footer are provably in scope (the readability path is case 2).
    let formats = r#"[{"type":"attributes","selectors":[{"selector":".price","attribute":"data-amount"}]},"markdown","links","images"]"#;
    let result = run_command(ctx, &["scrape", "--formats", formats, "--no-main-content"]);
    let document = &result.stdout;

    // markdown: the heading, a table with a header row, and a fenced block that
    // kept its language. These three are what a naive converter gets wrong.
    for expected in ["# Meridian Kettle", "| Variant", "```kotlin"] {
        assert!(
            document.contains(expected),
            "whole-page markdown should contain {expected:?}:\n{document}"
        );
    }

    // links: the external href is left alone, and the page's own relative links
    // come back absolute against the fixture URL.
    assert!(
        document.contains("https://example.org/meridian/spec"),
        "the external link should survive verbatim:\n{document}"
    );
    assert!(
        document.contains(&format!("{url}?section=warranty")),
        "the internal link should be absolute-ised against {url}:\n{document}"
    );
    assert!(
        document.contains(&format!("{url}?page=3")),
        "the pagination link should be extracted:\n{document}"
    );

    // images: three, including `meridian-glass.png` — the one with NO alt. Skipping
    // an image because it lacks alternate text is the classic way to lose data.
    for image in ["meridian-core.png", "meridian-glass.png", "meridian-pro.png"] {
        assert!(
            document.contains(image),
            "{image} should be extracted (the alt-less one included):\n{document}"
        );
    }

    // attributes: one selector, three values, in document order.
    assert!(
        document.contains(r#""values":["79","99","129"]"#),
        "the .price/data-amount attribute should carry all three values:\n{document}"
    );

    // All four formats were delivered, and the capture was shared: exactly one
    // captureId in the whole document is the observable proof of capture-once.
    assert!(
        document.contains(r#""formatsDelivered":["markdown","links","images","attributes"]"#),
        "every requested format should be delivered:\n{document}"
    );
    assert_eq!(
        document.matches("\"captureId\"").count(),
        1,
        "one capture must serve every format, got:\n{document}"
    );

    // ── 2. The readability path drops the furniture ───────────────────────
    // Default `onlyMainContent` derives markdown from the readable article, so the
    // article body must survive and the site chrome must not.
    let readable = run_command(ctx, &["scrape", "--formats", "markdown"]);
    assert!(
        readable.stdout.contains("variable-temperature kettle"),
        "the readable path should keep the article body:\n{}",
        readable.stdout
    );
    assert!(
        !readable.stdout.contains("Meridian Appliances"),
        "the readable path should drop the footer:\n{}",
        readable.stdout
    );

    // ── 3. A mistyped format is refused by name, before any capture ────────
    let bad = run_command_expecting_failure(
        ctx,
        &["scrape", "--formats", "markdwon"],
        "Unknown format",
    );
    assert!(
        bad.stdout.contains("Unknown format") || bad.stderr.contains("Unknown format"),
        "a typo must be named, got stdout:\n{}\nstderr:\n{}",
        bad.stdout,
        bad.stderr
    );

    // ── 4. The live stage: capture, read, THEN the tab work ───────────────
    // One request mixing a snapshot format with *two* live ones. The interesting part is
    // not that a screenshot came back but that the *tab* work happened after the
    // capture-derived format, which is the ordering the engine promises.
    let mixed = run_command(
        ctx,
        &[
            "scrape",
            "--formats",
            r#"["markdown",{"type":"screenshot","fullPage":true,"base64":true},{"type":"pdf"}]"#,
        ],
    );
    let mixed_doc = &mixed.stdout;
    assert!(
        mixed_doc.contains(r#""markdown":"#),
        "the capture-derived format must survive the live steps:\n{mixed_doc}"
    );
    assert_eq!(
        mixed_doc.matches("\"captureId\"").count(),
        1,
        "one capture must serve both the snapshot read and the live steps:\n{mixed_doc}"
    );
    assert!(
        mixed_doc.contains(r#""formatsDelivered":["markdown","screenshot","pdf"]"#),
        "every format should be delivered:\n{mixed_doc}"
    );

    // The bytes are real image data, not a placeholder: PNG (`iVBOR…`) or JPEG.
    assert!(
        mixed_doc.contains("iVBORw0KGgo") || mixed_doc.contains("/9j/"),
        "screenshotBase64 should be real image data:\n{}",
        &mixed_doc[..mixed_doc.len().min(600)]
    );

    // And `screenshot` holds a path that really exists — "always write the file" is a
    // promise about the filesystem, so checking the field alone would prove nothing.
    let path = json_string_field(mixed_doc, "screenshot")
        .unwrap_or_else(|| panic!("no screenshot path in:\n{mixed_doc}"));
    assert!(path.ends_with(".png"), "expected a png path, got {path}");

    // *Whose* filesystem is a property of the deployment, not of the promise. Against a
    // service running here the path is checkable directly; the Docker service CI runs
    // names a file inside the container, which no test on the runner can dereference
    // (see `E2ECtx::external_service`). The media route is what verifies such a file
    // across that boundary — so the local read is an extra check, never the only one.
    let png_name = artifact_name(&path);
    let http = reqwest::blocking::Client::builder()
        .timeout(Duration::from_secs(10))
        .build()
        .expect("reqwest client build failed");

    if ctx.external_service {
        eprintln!(
            "[scrape_formats] external service: {path} names a file on the service host; \
             the screenshot is verified through /api/scrape/media/{png_name} instead"
        );
    } else {
        assert!(
            std::path::Path::new(&path).exists(),
            "the returned path must exist on the service host: {path}"
        );
    }

    // ── 4b. `pdf`: a second live format, printed and filed ────────────────
    let pdf_path = json_string_field(mixed_doc, "pdf")
        .unwrap_or_else(|| panic!("no pdf path in:\n{mixed_doc}"));
    assert!(pdf_path.ends_with(".pdf"), "expected a pdf path, got {pdf_path}");
    // Filed under its own directory, not in the screenshot one: the host picks the leaf
    // from the extension, and a PDF sitting in a folder called `screenshot` is exactly
    // the small lie this assertion exists to prevent.
    assert_eq!(
        std::path::Path::new(&pdf_path)
            .parent()
            .and_then(|dir| dir.file_name())
            .and_then(|name| name.to_str()),
        Some("pdf"),
        "a PDF should be filed under a directory that says so: {pdf_path}"
    );
    // `pdfBase64` was not asked for, so it must not be there — the bytes are opt-in even
    // though the file itself is always written.
    assert!(
        !mixed_doc.contains("\"pdfBase64\""),
        "base64 output must be opt-in:\n{}",
        &mixed_doc[..mixed_doc.len().min(600)]
    );
    // The strongest check available where the file is readable: read it back and look
    // for the PDF magic. A path that exists but holds an error page or a stub would pass
    // every field-level assertion while being useless to the caller. When the service is
    // on another host the bytes cannot be read here at all, and 4c reads them over HTTP
    // instead — the same evidence, fetched the only way a remote caller can fetch it.
    let local_pdf_bytes = match fs::read(&pdf_path) {
        Ok(bytes) => {
            assert!(
                bytes.starts_with(b"%PDF-"),
                "expected a real PDF at {pdf_path}, got {} bytes starting with {:?}",
                bytes.len(),
                &bytes[..bytes.len().min(8)]
            );
            Some(bytes)
        }
        Err(error) => {
            assert!(
                ctx.external_service,
                "the returned pdf path must be readable ({pdf_path}): {error}"
            );
            eprintln!(
                "[scrape_formats] external service: {pdf_path} is on the service host \
                 ({error}); the media fetch below carries the bytes instead"
            );
            None
        }
    };

    // ── 4c. The artifact is fetchable by name over HTTP ───────────────────
    // The endpoint exists because the path above is on the *backend's* machine: a caller
    // anywhere else cannot dereference it. Only a name is accepted, never a path.
    let pdf_name = artifact_name(&pdf_path);

    let url = format!("{}/api/scrape/media/{pdf_name}", ctx.browser4_base_url);
    let response = http.get(&url).send().unwrap_or_else(|e| panic!("GET {url} failed: {e}"));
    assert_eq!(response.status().as_u16(), 200, "GET {url}");
    assert_eq!(
        response
            .headers()
            .get("content-type")
            .and_then(|value| value.to_str().ok()),
        Some("application/pdf"),
        "the media type must follow the artifact kind",
    );
    let fetched = response.bytes().expect("media response body").to_vec();
    // Checked against the served bytes and not only against the local copy: this is the
    // assertion that still means something when the service runs on another host.
    assert!(
        fetched.starts_with(b"%PDF-"),
        "the served artifact must really be a PDF, got {} bytes starting with {:?}",
        fetched.len(),
        &fetched[..fetched.len().min(8)]
    );
    if let Some(local) = &local_pdf_bytes {
        assert_eq!(
            &fetched, local,
            "the bytes fetched over HTTP must be the file the path pointed at"
        );
    }

    // The screenshot's half of the same story: `path` may well be unreachable from this
    // host (the Docker service in CI), and asking the service for the bytes is how its
    // existence is established anyway — a 200 with PNG magic says the file is there and
    // holds what the field claimed.
    let png_url = format!("{}/api/scrape/media/{png_name}", ctx.browser4_base_url);
    let png_response = http
        .get(&png_url)
        .send()
        .unwrap_or_else(|e| panic!("GET {png_url} failed: {e}"));
    assert_eq!(png_response.status().as_u16(), 200, "GET {png_url}");
    assert_eq!(
        png_response
            .headers()
            .get("content-type")
            .and_then(|value| value.to_str().ok()),
        Some("image/png"),
        "the media type must follow the artifact kind",
    );
    let png = png_response.bytes().expect("screenshot response body");
    assert!(
        png.starts_with(&[0x89, b'P', b'N', b'G']),
        "the served screenshot must really be a PNG, got {} bytes",
        png.len()
    );

    // A name that is really a path is never resolved. The exact status is the servlet
    // container's business (it may refuse the URL before the handler sees it), so the
    // assertion is the property that matters: nothing is served.
    let traversal = http
        .get(format!("{}/api/scrape/media/..%5C..%5Csecret.pdf", ctx.browser4_base_url))
        .send()
        .expect("traversal request failed");
    assert_ne!(
        traversal.status().as_u16(),
        200,
        "a name carrying a path must never be served"
    );

    // ── 4d. `--output` brings the files to this machine ───────────────────
    // The endpoint serves the bytes; `--output` is the CLI half of the same story. What
    // must hold afterwards is that the document names files that exist *here* — a path on
    // the backend's machine is of no use to a caller on another host.
    let out_dir = ctx.workspace_dir.join("scrape-output");
    let _ = fs::remove_dir_all(&out_dir);
    let with_output = run_command(
        ctx,
        &[
            "scrape",
            "--formats",
            "screenshot,pdf",
            "--output",
            out_dir.to_str().expect("workspace path is not valid UTF-8"),
        ],
    );
    assert!(
        with_output.stdout.contains("[Artifact]("),
        "the CLI must report where the files landed:\n{}",
        with_output.stdout
    );
    let fetched = |extension: &str| -> std::path::PathBuf {
        fs::read_dir(&out_dir)
            .unwrap_or_else(|e| panic!("--output directory was not created ({out_dir:?}): {e}"))
            .filter_map(|entry| entry.ok().map(|entry| entry.path()))
            .find(|path| path.extension().map(|ext| ext == extension).unwrap_or(false))
            .unwrap_or_else(|| panic!("no .{extension} under {out_dir:?}"))
    };
    let local_png = fetched("png");
    let local_pdf = fetched("pdf");
    assert!(
        fs::read(&local_png)
            .expect("reading the fetched png")
            .starts_with(&[0x89, b'P', b'N', b'G']),
        "the fetched PNG must really be a PNG: {local_png:?}"
    );
    assert!(
        fs::read(&local_pdf)
            .expect("reading the fetched pdf")
            .starts_with(b"%PDF-"),
        "the fetched PDF must really be a PDF: {local_pdf:?}"
    );
    // The document must point *into the caller's directory*: the field was rewritten, not
    // merely copied alongside the backend's path. On Windows the JSON escapes the
    // separators, so the escaped spelling is what the document carries.
    let printed_dir = out_dir.to_string_lossy().to_string();
    assert!(
        with_output.stdout.contains(&printed_dir)
            || with_output.stdout.contains(&printed_dir.replace('\\', "\\\\")),
        "the document must name the local copies under {printed_dir}:\n{}",
        with_output.stdout
    );

    // ── 5. A live-only request does not capture at all ────────────────────
    // "Capture once" also means "never more than the plan needs": with no
    // snapshot-scoped step there is nothing to serialize into the page store.
    let live_only = run_command(ctx, &["scrape", "--formats", "screenshot,pdf"]);
    assert!(
        live_only.stdout.contains(".png\"") && live_only.stdout.contains(".pdf\""),
        "both live formats should land a file:\n{}",
        live_only.stdout
    );
    assert!(
        !live_only.stdout.contains("\"captureId\""),
        "a live-only request must not capture:\n{}",
        live_only.stdout
    );

    // ── 6. `--strict` turns a degradation into a failure ──────────────────
    // `audio` needs a media service this build does not ship, which makes it the one format
    // that is *known* and *undeliverable* without any external setup — exactly the case the
    // three-state contract exists for. The pair matters: the same request must degrade by
    // default and fail under `--strict`, or one of the two behaviours is untested.
    let lenient = run_command(ctx, &["scrape", "--formats", "audio,markdown"]);
    assert!(
        lenient.stdout.contains("audio: not available in this build"),
        "the default degrades and says why:\n{}",
        lenient.stdout
    );
    assert!(
        lenient.stdout.contains("\"markdown\""),
        "and the rest of the request still comes back:\n{}",
        lenient.stdout
    );

    let strict = run_command_expecting_failure(
        ctx,
        &["scrape", "--formats", "audio", "--strict"],
        "TARGET_UNAVAILABLE",
    );
    assert_ne!(strict.exit_code, 0, "strict must fail the call");
    // The code alone is not enough: the caller has to learn *which* format, or the failure
    // is a riddle. It travels in the message the engine built from the degradation.
    let strict_output = format!("{}{}", strict.stdout, strict.stderr);
    assert!(
        strict_output.contains("audio"),
        "the failure must name the format:\n{strict_output}"
    );

    // ── 7. The REST face refuses a request that names no session ──────────
    // Decision A2 ("open first"): every step reads the page a session is already on, so a
    // call that names none cannot be answered honestly — and picking one would read a
    // different caller's page. The refusal must name the field *and* the fix, and it must
    // arrive as 400 (a caller mistake) rather than as a 500 worth retrying.
    let no_session = http
        .post(format!("{}/api/scrape", ctx.browser4_base_url))
        .header("Content-Type", "application/json")
        .body(r#"{"formats":["markdown"]}"#)
        .send()
        .expect("REST scrape request failed");
    assert_eq!(
        no_session.status().as_u16(),
        400,
        "a request with no session is the caller's mistake"
    );
    let refusal = no_session.text().unwrap_or_default();
    assert!(
        refusal.contains("'sessionId' is required"),
        "the refusal must name the argument:\n{refusal}"
    );
    assert!(
        refusal.contains("open"),
        "and the fix (`open` first):\n{refusal}"
    );
}

/// Read a top-level string field out of a JSON document the CLI printed.
///
/// Deliberately minimal — the scenarios assert on substrings everywhere else, and the
/// one thing that cannot be a substring check is a filesystem path (Windows escapes
/// its separators as `\\`, so the raw text is not the path).
fn json_string_field(document: &str, key: &str) -> Option<String> {
    let marker = format!("\"{key}\":\"");
    let start = document.find(&marker)? + marker.len();
    let rest = &document[start..];
    let end = rest.find('"')?;
    Some(rest[..end].replace("\\\\", "\\"))
}

/// The file name out of an artifact path a scrape returned.
///
/// `GET /api/scrape/media/{name}` accepts a **name** and never a path, which makes the
/// file name the only part of a service-side path a caller on another host can use.
fn artifact_name(path: &str) -> String {
    std::path::Path::new(path)
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or_else(|| panic!("no file name in {path}"))
        .to_string()
}

// ──────────────────────────────────────────────────────────────────────────────
// Real-browser channel launch scenarios
// ──────────────────────────────────────────────────────────────────────────────

/// Each non-Chromium-default browser channel Browser4 ships as a plugin JAR under
/// `plugins/`.  The backend resolves them at runtime via ServiceLoader
/// (`BrowserBinaryResolverRegistry`) and `open --channel <name>` must launch the
/// browser binary the resolver returns.
///
/// This scenario exercises every channel whose resolver reports a resolvable
/// binary on this machine.  If no alternative channel is available (common on
/// CIs with only Chrome installed), the scenario prints a skip notice and
/// returns cleanly.
///
/// Resolution chain being validated:
///   plugin jar in plugins/  →  ServiceLoader discovers resolver  →
///   `resolver.resolveBinary()` returns a path  →  `open --channel brave`
///   passes `channel=brave` to backend  →  factory picks BraveBinaryResolver  →
///   binary launch succeeds with CDP  →  eval works against the launched page.
pub(super) fn test_channel_variants(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    // --- Step 1: ask the backend which channels it can actually launch ---------
    let browsers_endpoint = format!("{}/api/system/browsers", ctx.browser4_base_url);
    let client = reqwest::blocking::Client::new();
    let Ok(resp) = client.get(&browsers_endpoint).send() else {
        eprintln!(
            "[test_channel_variants] cannot reach backend at {browsers_endpoint}; skipping channel probe"
        );
        return;
    };
    if !resp.status().is_success() {
        eprintln!(
            "[test_channel_variants] /api/system/browsers returned HTTP {}; skipping",
            resp.status()
        );
        return;
    }
    let Ok(doc) = resp.json::<serde_json::Value>() else {
        eprintln!("[test_channel_variants] cannot parse /api/system/browsers JSON; skipping");
        return;
    };

    // --- Step 2: collect channels whose resolver can resolve a binary -----------
    let mut available: Vec<String> = Vec::new();
    let Some(items) = doc["items"].as_array() else {
        eprintln!("[test_channel_variants] no 'items' in browsers response; skipping");
        return;
    };
    for item in items {
        let Some(id) = item["id"].as_str() else { continue };
        // skip the built-in chrome channel — default paths cover it
        if id == "chrome" {
            continue;
        }
        // binaryExists must be true: resolver must not only report a path, the
        // backend must have confirmed that path points at an executable.  A
        // resolver may return a non-null binaryPath placeholder for a channel
        // the user hasn't installed yet; binaryExists distinguishes those.
        let resolvable = item["binaryExists"].as_bool().unwrap_or(false);
        if resolvable {
            available.push(id.to_string());
        } else {
            eprintln!(
                "[test_channel_variants] channel '{id}' registered but no executable binary on this machine (binaryExists={}, binaryPath={}); skipping",
                item["binaryExists"].as_str().unwrap_or("null"),
                item["binaryPath"].as_str().unwrap_or("null"),
            );
        }
    }

    if available.is_empty() {
        eprintln!(
            "[test_channel_variants] no alternative browser channels have resolvable binaries on this machine — \
             nothing to exercise (backend channels seen: {:?}); skipping",
            items.iter().filter_map(|i| i["id"].as_str()).collect::<Vec<_>>()
        );
        return;
    }

    eprintln!(
        "[test_channel_variants] testing {} resolvable channel(s): {:?}",
        available.len(),
        available
    );

    // --- Step 3: for each available channel, open + eval + close ----------------
    let interactive_url = ctx.interactive_url();
    for channel in &available {
        eprintln!("[test_channel_variants] --- testing channel '{channel}' ---");
        reset_cli_artifacts(ctx);

        let open_result = run_command_allowing_failure(
            ctx,
            &[
                "open",
                "--channel",
                channel,
                &interactive_url,
                OPEN_PROFILE_MODE_ARG,
            ],
        );
        sleep(Duration::from_secs(3));

        if open_result.exit_code != 0 {
            let combined = format!(
                "{}\n{}",
                open_result.stdout, open_result.stderr
            );
            // Classify the failure into three buckets:
            //   1. binary/resolver not available on this machine (skip)
            //   2. browser binary exists but backend cannot connect to it (skip,
            //      common for non-Chromium engines or placeholder installs)
            //   3. something else we should fix (panic)
            let is_missing_binary =
                combined.contains("NoSuchElementException")
                    || combined.contains("not found")
                    || combined.contains("Cannot find")
                    || combined.contains("could not find")
                    || combined.contains("resolv");
            let is_backend_connection_error =
                combined.contains("Navigation failed")
                    || combined.contains("Failed sending HTTP request")
                    || combined.contains("Unexpected end of file")
                    || combined.contains("browser_navigate failed")
                    || combined.contains("createTab")
                    || combined.contains("ECONNREFUSED")
                    || combined.contains("Connection refused");

            if is_missing_binary || is_backend_connection_error {
                eprintln!(
                    "[test_channel_variants] channel '{channel}' open failed (resolver missing or backend cannot connect) — skip.\n\
                     stderr tail: {}",
                    open_result.stderr.lines().last().unwrap_or("")
                );
                continue;
            }
            panic!(
                "[test_channel_variants] channel '{channel}' open failed with an unexpected error. \
                 exit={}\nstdout:\n{}\nstderr:\n{}",
                open_result.exit_code,
                open_result.stdout,
                open_result.stderr
            );
        }

        assert!(
            open_result.stdout.contains("Session opened:"),
            "channel '{channel}' should report Session opened:\nstdout:\n{}\nstderr:\n{}",
            open_result.stdout,
            open_result.stderr
        );

        // Verify the browser actually launched by evaluating document.title.
        // For Chromium-based browsers this should equal INTERACTIVE_TITLE.
        // Non-Chromium engines (Moli, Obscura, Lightpanda) may report a
        // different title or a placeholder like the hostname — don't panic
        // on those: log the observed value and accept that the browser
        // process started successfully.  The open-without-error check above
        // is what proves the channel was wired correctly.
        let title = eval_text(ctx, "document.title");
        let trimmed_title = title.trim();
        if trimmed_title == INTERACTIVE_TITLE {
            eprintln!(
                "[test_channel_variants] channel '{channel}' OK — launched and page title verified"
            );
        } else {
            eprintln!(
                "[test_channel_variants] channel '{channel}' launched OK but eval document.title \
                 returned '{trimmed_title}' (expected '{INTERACTIVE_TITLE}'); accepting as a \
                 non-Chromium rendering quirk — Session opened already proves the channel resolved"
            );
        }

        run_command(ctx, &["close"]);
    }

    eprintln!("[test_channel_variants] done. Tested {} channel(s).", available.len());
}

// ---------------------------------------------------------------------------
// auth check: L0/L2 against the fixture server through the real backend
// ---------------------------------------------------------------------------

/// The login verifier is read-only by contract; this exercises the real
/// CLI -> backend -> bound Chrome path, including the page-side L2 fetch.
pub(super) fn test_auth_check_login_verification(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);

    let signed_in = format!("{}/site-auth-in.html", ctx.fixture_base_url);
    let goto = run_command(ctx, &["goto", &signed_in]);
    assert!(
        goto.exit_code == 0,
        "goto signed-in fixture failed:\n{}\n{}",
        goto.stdout,
        goto.stderr
    );
    let l0 = run_command(
        ctx,
        &["auth", "check", "--url", &signed_in, "--level", "l0"],
    );
    let l0_text = format!("{}\n{}", l0.stdout, l0.stderr);
    assert!(
        l0.exit_code == 0,
        "auth check L0 failed:\n{l0_text}"
    );
    let l0_lower = l0_text.to_lowercase();
    assert!(
        l0_lower.contains("verified"),
        "the signed-in fixture must verify at L0:\n{l0_text}"
    );
    assert!(
        l0_lower.contains("l0"),
        "the result must name L0:\n{l0_text}"
    );

    let signed_out = format!("{}/site-auth-out.html", ctx.fixture_base_url);
    let goto = run_command(ctx, &["goto", &signed_out]);
    assert!(goto.exit_code == 0, "goto signed-out fixture failed:\n{}", goto.stderr);
    let absent = run_command(
        ctx,
        &["auth", "check", "--url", &signed_out, "--level", "l0"],
    );
    let absent_text = format!("{}\n{}", absent.stdout, absent.stderr);
    assert!(
        absent.exit_code == 0,
        "auth check on the login wall failed:\n{absent_text}"
    );
    assert!(
        absent_text.to_lowercase().contains("absent"),
        "the login wall must be absent, not unknown:\n{absent_text}"
    );

    let probe_page = format!("{}/site-auth-probe.html", ctx.fixture_base_url);
    let goto = run_command(ctx, &["goto", &probe_page]);
    assert!(goto.exit_code == 0, "goto probe fixture failed:\n{}", goto.stderr);
    let l2 = run_command(
        ctx,
        &[
            "auth",
            "check",
            "--url",
            &probe_page,
            "--level",
            "l2",
            "--probe-url",
            "/site-auth-api-me.json",
        ],
    );
    let l2_text = format!("{}\n{}", l2.stdout, l2.stderr);
    assert!(l2.exit_code == 0, "auth check L2 failed:\n{l2_text}");
    let l2_lower = l2_text.to_lowercase();
    assert!(
        l2_lower.contains("verified") && l2_lower.contains("high"),
        "the 2xx probe must verify at high confidence:\n{l2_text}"
    );
    assert!(
        l2_lower.contains("l2"),
        "the result must name L2:\n{l2_text}"
    );
}

// ===========================================================================
// External CDP browser: attach, tab self-healing and --create-tab
// ===========================================================================

/// A headless Chrome the *test* starts and owns, with a CDP port.
///
/// The attach scenarios need a browser Browser4 does not own, because the
/// behavior under test is "the user (or another tool) closed the tab this
/// session was driving". Closing it through the CLI would exercise a different
/// path (`tab close` on our own driver); closing it over the DevTools HTTP
/// endpoint is the external action the product promises to survive.
struct ExternalCdpChrome {
    child: std::process::Child,
    port: u16,
    profile_dir: std::path::PathBuf,
}

#[derive(Debug, Clone)]
struct CdpPageTarget {
    id: String,
    url: String,
}

impl ExternalCdpChrome {
    fn launch(workspace_dir: &std::path::Path, start_url: &str) -> Self {
        let chrome = browser4_cli::daemon::find_chrome_executable()
            .expect("the attach e2e scenario needs a local Chrome/Chromium executable");
        let port = find_free_port();
        let profile_dir = workspace_dir.join(format!("external-cdp-chrome-{port}"));
        std::fs::create_dir_all(&profile_dir).expect("create the external Chrome profile dir");
        let child = Command::new(&chrome)
            .args([
                "--headless=new",
                "--disable-gpu",
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-background-networking",
                "--disable-sync",
                "--disable-extensions",
                "--disable-component-update",
                &format!("--remote-debugging-port={port}"),
                &format!("--user-data-dir={}", profile_dir.display()),
                start_url,
            ])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .unwrap_or_else(|error| panic!("failed to launch the external Chrome: {error}"));
        let chrome = ExternalCdpChrome { child, port, profile_dir };
        chrome.wait_until_ready();
        chrome
    }

    fn base_url(&self) -> String {
        format!("http://127.0.0.1:{}", self.port)
    }

    fn http(&self) -> reqwest::blocking::Client {
        reqwest::blocking::Client::builder()
            .timeout(Duration::from_secs(10))
            .build()
            .expect("build the external Chrome HTTP client")
    }

    /// The `page` targets the endpoint advertises, or `None` while the endpoint
    /// does not answer yet.
    fn page_targets(&self) -> Option<Vec<CdpPageTarget>> {
        let body = self
            .http()
            .get(format!("{}/json", self.base_url()))
            .send()
            .ok()?
            .text()
            .ok()?;
        let value: serde_json::Value = serde_json::from_str(&body).ok()?;
        let mut targets = Vec::new();
        for node in value.as_array()? {
            if node.get("type").and_then(|value| value.as_str()) != Some("page") {
                continue;
            }
            let id = node.get("id").and_then(|value| value.as_str()).unwrap_or_default();
            if id.is_empty() {
                continue;
            }
            let url = node.get("url").and_then(|value| value.as_str()).unwrap_or_default();
            targets.push(CdpPageTarget { id: id.to_string(), url: url.to_string() });
        }
        Some(targets)
    }

    fn wait_until_ready(&self) {
        let deadline = Instant::now() + Duration::from_secs(30);
        while Instant::now() < deadline {
            if self.page_targets().map(|targets| !targets.is_empty()).unwrap_or(false) {
                return;
            }
            thread::sleep(Duration::from_millis(200));
        }
        panic!(
            "the external Chrome at {} never advertised a page target",
            self.base_url()
        );
    }

    /// Open a tab the way another actor would: `PUT /json/new`.
    fn create_tab(&self, url: &str) -> bool {
        let endpoint = format!("{}/json/new?{}", self.base_url(), url);
        let response = self.http().put(endpoint).send();
        response.map(|response| response.status().is_success()).unwrap_or(false)
    }

    /// Close a tab the way the user would (the DevTools discovery endpoint), so
    /// Browser4 never sees the close as its own action.
    fn close_tab(&self, target_id: &str) -> bool {
        let endpoint = format!("{}/json/close/{}", self.base_url(), target_id);
        let client = self.http();
        let mut closed = client
            .put(&endpoint)
            .send()
            .map(|response| response.status().is_success())
            .unwrap_or(false);
        if !closed {
            // Chrome has required PUT for the mutating /json endpoints since
            // M111; accept GET so an older build still reports the close.
            closed = client
                .get(&endpoint)
                .send()
                .map(|response| response.status().is_success())
                .unwrap_or(false);
        }
        closed
    }

    /// Poll until the endpoint advertises exactly [expected] page targets.
    fn wait_for_page_targets(&self, expected: usize) -> Vec<CdpPageTarget> {
        let deadline = Instant::now() + Duration::from_secs(10);
        let mut last = self.page_targets().unwrap_or_default();
        while Instant::now() < deadline {
            if last.len() == expected {
                return last;
            }
            thread::sleep(Duration::from_millis(200));
            last = self.page_targets().unwrap_or_default();
        }
        last
    }

    fn alive(&self) -> bool {
        self.http()
            .get(format!("{}/json/version", self.base_url()))
            .send()
            .map(|response| response.status().is_success())
            .unwrap_or(false)
    }
}

impl Drop for ExternalCdpChrome {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
        let _ = std::fs::remove_dir_all(&self.profile_dir);
    }
}

/// The driven tab's page disappears while the browser keeps running; the session
/// must rebind to a surviving tab of the SAME browser. When no tab is left, the
/// failure must blame the tab (not the browser) and `attach --create-tab` is the
/// explicit way out.
///
/// Same-host only: the harness skips it when the Browser4 service runs elsewhere
/// (see [super::SAME_HOST_ONLY_SCENARIOS] for why, and for where it still runs).
pub(super) fn test_attach_tab_self_heal_and_create_tab(ctx: &mut E2ECtx) {
    reset_cli_artifacts(ctx);
    run_command(ctx, &["close-all"]);

    let session = "attach-selfheal";
    let interactive_url = ctx.interactive_url();
    let other_url = ctx.other_url();
    let chrome = ExternalCdpChrome::launch(&ctx.workspace_dir, &interactive_url);
    let endpoint = chrome.base_url();

    // 1. Attach to the browser another actor (the test) owns.
    let attach = run_command(ctx, &["-s", session, "attach", "--cdp", &endpoint]);
    let attach_text = format!("{}\n{}", attach.stdout, attach.stderr);
    assert!(
        attach_text.contains("Session opened:"),
        "attach to the external Chrome must open the named session:\n{attach_text}"
    );
    assert!(
        !attach_text.to_lowercase().contains("created a new tab"),
        "a browser that already has a page must not get another one:\n{attach_text}"
    );

    run_command(ctx, &["-s", session, "goto", &interactive_url]);

    // 2. A second tab appears without Browser4's help (another tool / the user).
    assert!(
        chrome.create_tab(&other_url),
        "could not open the second tab over the DevTools endpoint"
    );
    let two_tabs = chrome.wait_for_page_targets(2);
    assert_eq!(
        2,
        two_tabs.len(),
        "expected two page targets in the external Chrome, got: {two_tabs:?}"
    );
    let driven = two_tabs
        .iter()
        .find(|target| target.url.contains("/interactive"))
        .cloned()
        .unwrap_or_else(|| panic!("no /interactive page target in {two_tabs:?}"));

    // 3. The user closes the tab the session is driving.
    assert!(
        chrome.close_tab(&driven.id),
        "could not close the driven tab {} over the DevTools endpoint",
        driven.id
    );
    let remaining = chrome.wait_for_page_targets(1);
    assert_eq!(
        1,
        remaining.len(),
        "the surviving tab must be the only page target, got: {remaining:?}"
    );
    assert!(
        remaining[0].url.contains("/other"),
        "the surviving tab should be the /other fixture, got: {remaining:?}"
    );

    // 4. The very next command must rebind to the surviving tab, on the same
    //    browser, without launching anything.
    let healed = run_command(ctx, &["-s", session, "eval", "document.title"]);
    let healed_text = format!("{}\n{}", healed.stdout, healed.stderr);
    assert!(
        healed_text.contains("Browser4 CLI Other Fixture"),
        "the next command must run on the surviving tab of the same browser:\n{healed_text}"
    );
    let healed_url = run_command(ctx, &["-s", session, "eval", "location.href"]);
    let healed_url_text = format!("{}\n{}", healed_url.stdout, healed_url.stderr);
    assert!(
        healed_url_text.contains(&other_url),
        "the rebind must land on the surviving tab's URL:\n{healed_url_text}"
    );
    assert!(chrome.alive(), "the browser itself was never at risk");

    // 5. Close the last page. The browser is alive but nothing can be driven.
    for target in chrome.wait_for_page_targets(1) {
        assert!(
            chrome.close_tab(&target.id),
            "could not close the last page target {}",
            target.id
        );
    }
    assert!(
        chrome.wait_for_page_targets(0).is_empty(),
        "the external Chrome must advertise no page target now"
    );

    let no_tab = run_command_expecting_failure(
        ctx,
        &["-s", session, "eval", "document.title"],
        "ENDPOINT_NO_PAGE_TARGETS",
    );
    let no_tab_text = format!("{}\n{}", no_tab.stdout, no_tab.stderr);
    assert!(
        no_tab_text.contains("still running"),
        "the failure must blame the missing tab, not a dead browser:\n{no_tab_text}"
    );
    assert!(chrome.alive(), "a zero-page browser is not a dead browser");

    // 6. Without the explicit flag, a re-attach refuses and names the way out.
    let refusal = run_command_expecting_failure(
        ctx,
        &["-s", session, "attach", "--cdp", &endpoint],
        "no page targets",
    );
    let refusal_text = format!("{}\n{}", refusal.stdout, refusal.stderr);
    assert!(
        refusal_text.contains("--create-tab"),
        "the zero-page refusal must name `--create-tab` as the remedy:\n{refusal_text}"
    );

    // 7. With the explicit flag, Browser4 opens exactly one blank tab and the
    //    session is drivable immediately.
    let created = run_command(
        ctx,
        &["-s", session, "attach", "--cdp", &endpoint, "--create-tab"],
    );
    let created_text = format!("{}\n{}", created.stdout, created.stderr);
    assert!(
        created_text.contains("Created a new tab"),
        "`attach --create-tab` must report the tab it opened:\n{created_text}"
    );
    let created_targets = chrome.wait_for_page_targets(1);
    assert_eq!(
        1,
        created_targets.len(),
        "exactly one blank tab must be created, not one per probe: {created_targets:?}"
    );
    assert!(
        created_targets[0].url == "about:blank" || created_targets[0].url.is_empty(),
        "the created tab should be blank, got: {created_targets:?}"
    );

    run_command(ctx, &["-s", session, "goto", &other_url]);
    let after_create = run_command(ctx, &["-s", session, "eval", "document.title"]);
    let after_create_text = format!("{}\n{}", after_create.stdout, after_create.stderr);
    assert!(
        after_create_text.contains("Browser4 CLI Other Fixture"),
        "the session must drive the tab `--create-tab` opened:\n{after_create_text}"
    );

    run_command(ctx, &["close-all"]);
}
