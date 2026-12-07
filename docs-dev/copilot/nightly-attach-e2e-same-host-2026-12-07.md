# Nightly red for two nights: the attach e2e needs the backend on the test host

- **Runs:** `47609052621` (2026-12-06) and `47481270057` (2026-12-05), both at `2ac6f66`, both `Nightly Build`
- **Verdict:** the JVM side was green (`MAVEN_TESTS_FAILED=0`); the CLI e2e stage failed on exactly one
  scenario, `test_e2e_attach_tab_self_heal_and_create_tab`, and therefore so did `Enforce Nightly Gate`
  (`260 passed; 1 failed; allowed <= 0`).

## Symptom

```
Error: [ENDPOINT_UNREACHABLE] attach_browser failed: CDP endpoint http://127.0.0.1:39199 is not
reachable: nothing is listening on that address (connection refused).
```

The command was `-s attach-selfheal attach --cdp http://127.0.0.1:39199` (retried 5× by the scenario
retry helper, hence the 21.8 s spent). The port was alive: the scenario had just launched its own
headless Chrome on that port and confirmed its `/json` answered **from the test process**.

## Root cause: the endpoint is loopback *on the wrong host*

`nightly.yml` runs the Browser4 backend in Docker (`BROWSER4_E2E_SERVICE_URL=http://localhost:18182`,
`BROWSER4_E2E_FIXTURE_HOST=host.docker.internal`). The scenario launches a Chrome **on the runner** and
hands `http://127.0.0.1:<port>` to the backend, where `127.0.0.1` is the container's own loopback —
nothing listens there. The refusal is the container's, not the runner's.

That direction cannot be tunnelled away either:

1. **Chrome binds its DevTools discovery endpoint on loopback only.** Measured on Chrome 158.0.8127.91
   (local probe, `--headless=new --remote-debugging-port=39221 --remote-debugging-address=0.0.0.0`):
   `netstat` still shows `TCP 127.0.0.1:39221 … LISTENING`, and a request to the machine's LAN IP is
   refused. The flag is ignored.
2. **A hostname `Host` header is rejected.** `GET /json/version` with `Host: host.docker.internal:<port>`
   returns **HTTP 500** (Chrome's DNS-rebinding protection — only IP-shaped hosts are accepted, which is
   also why Chrome echoes the `Host` into `webSocketDebuggerUrl`). So `host.docker.internal` can never be
   the attach URL, even if the bind were widened.
3. **The driver binds by port on the backend's loopback.**
   `PulsarSessionManager.createAttachedSession` probes the endpoint, then builds
   `PulsarBrowser(port = port, settings = BrowserSettings())` — the endpoint's *host* is dropped. A
   container could reach the runner's Chrome over the gateway IP and still drive nothing: its driver would
   connect to its own `127.0.0.1:<port>`. (The WebSocket attach path does carry the full URL —
   `PulsarBrowser(browserWebSocketUrl = …)` — the HTTP path does not. Cross-host HTTP attach is therefore
   a pre-existing product gap, not just a harness gap; it is out of scope for a CI repair and is recorded
   here rather than quietly "fixed" by the test.)

Both earlier green runs (`47328950998`, `47218785508`) predate `355c7e4381`, which added the scenario — so
this is not flakiness: the scenario has never been runnable in the Dockerized nightly.

## Fix

The requirement is now declared in the scenario registry (`cli/browser4-cli/tests/e2e/scenarios/mod.rs`,
`SAME_HOST_ONLY_SCENARIOS` with its reason) and honoured by the runner
(`skip_before_setup` in `tests/e2e/mod.rs`) **before any setup runs**:

- progress line: `… test_e2e_attach_tab_self_heal_and_create_tab => SKIPPED`
- summary block: `⚠️ 1 of N scenario(s) did NOT run (skipped, not passed): <reason>`
- `test result: ok. <passed> passed; 0 failed; 1 skipped; …` — the skipped scenario is **not** counted as
  passed, and `test-report.json` records `"result": "skip"` plus `skip_reason`
- a GitHub Actions `::notice::` annotation names the skip
- `scenarios::validate_same_host_only_scenarios()` runs first in `main()`: a renamed scenario fails the
  suite loudly instead of silently losing its skip

The skip triggers on `service_on_same_host`, inferred from `BROWSER4_E2E_FIXTURE_HOST` (loopback spellings
mean the service is local; the harness only overrides that knob when the service runs elsewhere).

Coverage is unchanged where it can exist: `release-cli.yml` starts its own backend on the runner, and any
local `cargo test --test e2e -- --scenario=test_e2e_attach_tab_self_heal_and_create_tab` still exercises
attach / rebind / refusal / `--create-tab` end to end.

## Verification performed

- `BROWSER4_E2E_SERVICE_URL=http://127.0.0.1:18182 BROWSER4_E2E_FIXTURE_HOST=host.docker.internal` (the
  nightly's exact shape, no Docker needed): the scenario reports `SKIPPED`, exit code `0`, and no backend
  is started.
- Same-host run (local backend auto-started by the harness): scenario still passes — see the run log
  referenced in the change notes.
- `cargo test --test e2e --no-run` compiles.

## Follow-up, now implemented: cross-host attach actually drives the remote browser

Point 3 above was a product gap, not just a harness gap, so it was fixed rather than documented as
"must be local":

- `createAttachedSession` now decides the transport from the endpoint's host
  (`PulsarSessionManager.attachEndpointHost`). **Loopback** keeps the old HTTP path byte for byte
  (`PulsarBrowser(port = port)` → `ChromeImpl(port)` → `localhost`). **Anything else** is driven over the
  browser-level WebSocket that `/json/version` advertises (`webSocketDebuggerUrl`, now captured by
  `verifyCdpEndpoint`), because that socket carries its own host and is reachable through the public
  `PulsarBrowser(browserWebSocketUrl = …)` constructor. The base library's host-aware `ChromeImpl` is
  `internal`, so this was the only route that needed no dependency change.
- A remote endpoint that advertises **no** socket is refused with `ENDPOINT_NOT_CDP` and a message naming
  `webSocketDebuggerUrl` and the explicit `--cdp ws://…` remedy — it is never silently driven through the
  server's own loopback (which is what used to happen).
- The idempotent re-attach check now compares **host and port** (both paths), so re-attaching the same
  port on a different host replaces the stale driver instead of keeping one bound to the wrong machine.
- `normalizeCdpEndpoint` treats a bare port (`"9222"`) as loopback; it used to read as a *host* named
  `9222` and produce `http://9222:9222`.
- A remote Chrome answers **HTTP 500** to a `Host` header that is a name (its DNS-rebinding protection),
  so `describeAttachFailure` now explains that shape and says to attach by IP, instead of reporting
  "not reachable".

Tests: `PulsarSessionManagerTest` gained `remoteEndpointIsDrivenOverTheAdvertisedBrowserSocket`,
`remoteEndpointWithoutABrowserSocketIsRefused` and `reAttachToAnotherHostReplacesTheStaleDriver` (all
against a CDP stub bound to `0.0.0.0` and the machine's non-loopback address);
`CdpEndpointVerificationTest` gained the endpoint-host / `sameCdpHost` / IP-literal unit tests, the
`webSocketDebuggerUrl` capture test and both 500-message tests.

Verified end to end on one machine by putting a TCP relay (`0.0.0.0:<port>` → `127.0.0.1:<chrome-port>`)
in front of a real headless Chrome and running `attach --cdp http://<non-loopback-ip>:<relay-port>`:
the session attached, `goto` and `eval` ran on that browser, and `close` left the browser running.

Constraint worth knowing: attach the browser by **IP address**, not by hostname — see
`skills/browser4-cli/references/attach.md` §7.
