# Commands that deliberately have NO real-world scenario.
#
# Keys are command names; a trailing '*' matches a whole family.  Every entry
# needs a reason — the coverage guard refuses to excuse a command silently, and
# `coverage.ps1` fails when a key matches no command at all (typo guard) or
# warns when a scenario starts covering one.
#
# The guard itself lives in coverage.ps1; the plan behind these decisions is
# docs-dev/copilot/real-world-scenario-cli-coverage-plan.md (§0, §8, §9).
@{
    # 23 hidden commands that form the agent-facing coding toolbox.  Review
    # decision (2026-08, §8 item 9): they stay an internal agent surface, are
    # documented only in the generated help, and are NOT required to appear in a
    # real-world scenario.  Functional coverage lives in the CLI e2e
    # "coding tool family" mock scenario.
    'code-*' = 'agent-internal coding toolbox (hidden); no real-world scenario required'

    # `star` needs a real, already-signed-in browser and waits for a HUMAN click
    # — a scenario cannot perform it.  This is the same decision the command
    # carries in cli/browser4-cli/src/commands.rs (E2eCoverage::Excluded); its
    # detection half is covered by Rust unit tests plus the
    # browser4-tests/.../static/b4/star-fixture.html fixture (BROWSER4_STAR_URL).
    'star' = 'opens a real signed-in browser and waits for a human click; detection covered by unit tests + b4/star-fixture.html'

    # `auth-check` needs the same thing `star` does — a real account that is
    # actually logged in.  L0/L1 are read-only, but a scenario cannot guarantee
    # the login state it is supposed to observe, so the verdict would be noise.
    'auth-check' = 'reads the login state of an already-bound browser; a scenario cannot guarantee a signed-in account'

    # `relocate-data` copies the whole data root with robocopy and can restart the
    # backend / rewrite machine-level env vars.  Destructive and host-specific.
    'relocate-data' = 'destructive data-root migration (robocopy, restarts the backend, may rewrite env vars); machine-specific'

    # The agent console endpoints were removed in the main refactor; both commands
    # are kept for back-compat and have nothing to exercise end to end.
    'agent-supervise' = 'agent console endpoints removed; command kept for back-compat'
    'agent-trace' = 'trace endpoints removed; command kept for back-compat'

    # `agent-channels` is a read-only aggregate over the tasks the CLI already
    # tracked: it needs several live agent runs (LLM credits + browser) and only
    # reports what those runs recorded, so there is no deterministic assertion.
    'agent-channels' = 'read-only aggregate over tracked agent runs; needs several live agent tasks (LLM credits + browser)'

    # `llm-status` reports the host's configured LLM keys and provider selection:
    # the payload depends on which API keys this machine has, so a scenario cannot
    # assert a deterministic result.  Rendering is covered by the Rust unit tests
    # `render_llm_status_*` in cli/browser4-cli/src/main.rs.
    'llm-status' = 'reports host-configured LLM keys/provider selection; output is machine-dependent and covered by Rust unit tests'

    # `llm-use` writes `llm.provider` into the real config file and restarts the
    # local backend — it mutates the user's provider choice, so it is not
    # scenario-safe.  The request/response handling is covered by Rust unit tests.
    'llm-use' = 'writes llm.provider to the real config file and restarts the local backend; mutates the host configuration'
}
