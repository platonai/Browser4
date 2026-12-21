# browser4-cli: `install`, `upgrade`, and `uninstall` User Guide

## Overview

The `install`, `upgrade`, and `uninstall` commands manage the **Browser4
runtime bundle** — a self-contained distribution that includes all dependency
JARs, a minimal `jlink`-built JRE, and platform-specific launcher scripts. The
runtime bundle is required to start the Browser4 backend server; the CLI
downloads and installs it automatically on first use, but you can also manage
it explicitly.

---

## `install` — Install the runtime bundle

```bash
browser4-cli install [--tag <version>] [--force]
```

### What it does

1. Detects your platform (OS + architecture).
2. Downloads the matching runtime bundle archive (~200 MB) from the first
   reachable download mirror.
3. Extracts the archive into a versioned directory under the runtime data
   directory.
4. Writes a `current.tag` marker so the CLI knows which version is active.
5. Checks that Google Chrome / Chromium is available (auto-installs Chrome on
   Debian/Ubuntu, RHEL/Fedora, or Windows when possible).

### Options

| Option | Description |
|---|---|
| `--tag <version>` | Install a specific release version (e.g. `--tag v4.11.0` or `--tag 4.11.0`). The `v` prefix is optional and normalised automatically. Defaults to the **latest** release. |
| `--force` | Re-download and re-install even if the requested version is already present in the local cache. Without `--force`, an already-installed version is reused. |

### Examples

```bash
# Install the latest release
browser4-cli install

# Install a specific version
browser4-cli install --tag v4.11.0

# Re-install a specific version (force re-download)
browser4-cli install --tag 4.11.0 --force
```

### Output

```
Browser4 runtime installed successfully.
- Tag: v4.11.0
- Asset: browser4-bundle-runtime-linux-x64.tar.gz
- Install dir: /home/user/.local/share/browser4/runtime/v4.11.0
- Lib dir: /home/user/.local/share/browser4/runtime/v4.11.0/lib
- Java: /home/user/.local/share/browser4/runtime/v4.11.0/runtime/bin/java
- Source: https://github.com/platonai/Browser4/releases/download/v4.11.0/browser4-bundle-runtime-linux-x64.tar.gz
```

If the version is already installed (without `--force`):

```
Browser4 runtime already installed.
- Tag: v4.11.0
- Asset: browser4-bundle-runtime-linux-x64.tar.gz
...
```

---

## `upgrade` — Upgrade to a newer version

```bash
browser4-cli upgrade [<tag>] [--force]
```

### What it does

`upgrade` is a convenience wrapper around `install`.  It downloads and installs
the requested version (or the latest), then prints a reminder to restart the
server so the new runtime takes effect.

When the requested version is **already** installed, `upgrade` skips the
download and reports that Browser4 is already at that version — unless
`--force` is passed.

### Options

| Option | Description |
|---|---|
| `<tag>` | Positional argument for the target version.  Accepts the same forms as `--tag` on `install` (e.g. `v4.11.0` or `4.11.0`).  Defaults to the **latest** release. |
| `--force` | Force re-download even if the requested version is already installed. |

### Examples

```bash
# Upgrade to the latest release
browser4-cli upgrade

# Upgrade to a specific version
browser4-cli upgrade v4.11.0

# Force re-download of the latest (even if already on latest)
browser4-cli upgrade --force
```

### Output

```
Upgrading Browser4 runtime...
Browser4 upgraded successfully to v4.11.0.
- Install dir: /home/user/.local/share/browser4/runtime/v4.11.0
- Lib dir: /home/user/.local/share/browser4/runtime/v4.11.0/lib
- Java: /home/user/.local/share/browser4/runtime/v4.11.0/runtime/bin/java
Restart the server to use the new version: browser4-cli stop && browser4-cli open <url>
```

If already at the requested version (without `--force`):

```
Browser4 is already at the latest version (v4.11.0).
```

---

## `uninstall` — Remove runtime bundles and CLI state

```bash
browser4-cli uninstall [--yes|-y]
```

### What it does

1. **Removes npm packages** — If `browser4-cli` was installed globally via
   npm (`npm uninstall -g browser4-cli`), the command runs that
   package-manager uninstall first.
2. **Removes all runtime data** — Deletes the entire runtime data directory
   (`{runtime-data-dir}/`), including all versioned runtime bundles, the
   `current.tag` marker, and the mirror configuration.
3. **Removes the download cache** — Deletes `{runtime-cache-dir}/downloads/`,
   freeing disk space used by cached runtime archives.
4. **Removes CLI state** — Deletes `{cli-state-dir}/`, which holds the
   mirror-preference cache and other persistent CLI state.

### Options

| Option | Description |
|---|---|
| `--yes`, `-y` | Skip the confirmation prompt. |

### Before-you-delete prompt

Without `--yes`, the command prints a summary of everything that will be
removed and asks for confirmation:

```
The following will be removed:
  - Runtime data: /home/user/.local/share/browser4/
  - Download cache: /home/user/.local/cache/browser4/downloads/
  - CLI state: /home/user/.local/state/browser4/
Proceed? [y/N]
```

### Examples

```bash
# Interactive uninstall (asks for confirmation)
browser4-cli uninstall

# Non-interactive uninstall (skip confirmation)
browser4-cli uninstall --yes
```

### What uninstall does NOT remove

- **Standalone binaries** installed via `install-browser4-cli.sh` or
  `install-browser4-cli.ps1` — delete those manually (see
  [Standalone CLI Installer](cli-standalone-install.md#uninstall)).
- **Chrome/Chromium** — the auto-installed Chrome browser is left intact.
- **Shell PATH entries** — if you added the install directory to PATH via an
  rc file or Windows registry, remove that entry manually.

### Reinstalling after uninstall

After uninstalling, you can start fresh:

```bash
# Reinstall the CLI (if removed via npm uninstall)
npm install -g browser4-cli

# Or use the standalone script
curl -fsSL https://browser4.oss-cn-beijing.aliyuncs.com/scripts/install-browser4-cli.sh | bash

# Then reinstall the runtime
browser4-cli install
```

---

## Auto-install on first use

When you run any command that requires the Browser4 backend (e.g. `open`,
`goto`), the CLI automatically checks whether a runtime bundle is installed.
If none is found and the current directory is not a Browser4 repository
checkout, it runs the equivalent of `browser4-cli install` automatically.

```
$ browser4-cli open https://example.com
Browser4 server not running. Starting...
Downloading Browser4 runtime bundle from https://github.com/platonai/...
Downloaded 213456789 bytes for Browser4 runtime bundle.
Starting server from Browser4 runtime at .../v4.11.0 using .../bin/java on port 18182...
```

You can skip the local-repo auto-build detection by setting
`BROWSER4_CLI_FORCE_REMOTE_BUNDLE=1`.

### Dev mode: the backend must match the checkout

When the current directory **is** a Browser4 repository checkout (dev mode), the
CLI builds the runtime bundle from those sources instead of downloading one, so
the backend under test is the checked-out code. An already assembled bundle is
reused **without rebuilding** while it matches the checkout; the two deviations
are handled differently, because only one of them is unambiguous:

- **Different project version** — the bundle was built from another release, so
  it is definitively not the checked-out code. The CLI refuses to start the
  server, prints why, and exits non-zero.
- **Sources newer than the bundle jars** — a heuristic, not proof: Maven skips a
  repackage whose result would be byte-identical, so a tree that was checked out
  or re-saved without a content change looks the same as one that really changed.
  The CLI therefore **rebuilds from source and then starts** (a no-op repackage
  in the harmless case, the checked-out code in the real one) instead of blocking
  startup on a signal it cannot verify.

The version-skew refusal looks like this:

```
✖  Refusing to start the Browser4 server: the existing local Browser4 runtime
   bundle was built from 4.13.13-SNAPSHOT sources, but the checked-out sources
   are 4.13.14-SNAPSHOT.
✖  Nothing was started — dev mode does not serve a backend that predates the
   checked-out sources.
✖  Bundle: <root>/browser4-apps/browser4-bundle/target/runtime-bundle/_work/...
✖  Bundled backend version: 4.13.13-SNAPSHOT (jars built 2026-08-25 09:12:03 +08:00);
   checked-out version: 4.13.14-SNAPSHOT.
✖  Rebuild it from source, then re-run this command:
✖    powershell -ExecutionPolicy Bypass -File <root>\browser4-apps\browser4-bundle\build-runtime-bundle.ps1
✖  (or set BROWSER4_CLI_FORCE_REBUILD_BUNDLE=1 to rebuild on the next start)
✖  To start against the stale bundle anyway — its OLD behaviour only — set:
✖    BROWSER4_CLI_ALLOW_STALE_BUNDLE=1
```

The two levers mean opposite things and are both documented:

| Variable | Meaning |
|---|---|
| `BROWSER4_CLI_FORCE_REBUILD_BUNDLE=1` | **Rebuild now:** Maven `install` + the platform build script run before the server starts (slow), so the backend matches the checkout |
| `BROWSER4_CLI_ALLOW_STALE_BUNDLE=1` | **Run the old build anyway:** the documented opt-out from the refusal, for deliberately testing an older backend. The CLI still warns loudly, and `status` / `doctor` keep reporting the skew |

Both build paths pass `-Dmaven.jar.forceCreation=true`: the jar plugin otherwise
skips a repackage when it believes nothing changed, which is how a module jar can
end up older than the sources it was compiled from.

`browser4-cli status` and `browser4-cli doctor` report the same provenance in
text and in `--json` (`local_bundle`: `path`, `bundled_version`,
`checked_out_version`, `built_at`, `staleness`, `allow_stale`), so a test run's
backend provenance can be checked after the fact.

---

## AOT cache (first-run training)

On JDK 24+ the CLI trains a **JVM AOT cache** for each runtime bundle and reuses
it on later starts. Training is a stripped Spring Boot boot that records loaded
and linked classes (JEP 483) plus hot method profiles (JEP 515) and writes
`app.aot`; it starts in the background right after `install` / `upgrade` commits
the bundle, and on the first launch of a bundle that has no cache yet.

- **Nothing blocks on it.** The backend the command needs starts immediately
  (without acceleration); training runs detached, at below-normal priority. The
  cache is attached by the **next** backend start — an already running backend
  does not become faster retroactively.
- **Cost (measured):** ~197 s and ~90 MB for the reference bundle. The file lives
  under the CLI state dir as `aot-cache/<key>/app.aot`, with `training.log` next
  to it (`~/.browser4/…` for installed builds, the per-checkout state dir in
  development mode).
- **Benefit (measured, warm disk):** Spring `Started … in N seconds` 2.00 s → 1.12 s;
  CLI readiness 3.59 s → 2.25 s (median). See
  [AOT cache startup benchmark](../docs-dev/copilot/aot-cache-startup-benchmark-2026-11-15.md).
- **What "ready" costs:** readiness asks `/actuator/health` first, then the cheap
  `GET /mcp/ready`, which answers from the wired tool registry instead of building the
  tool catalog (that first build cost ~1.3 s on a cold JVM). Backends that predate the
  endpoint fall back to `GET /mcp/tools`, so an older bundle still gates correctly.
- **Invalidation:** the key is runtime tag + jar list + JVM flags. An upgrade —
  or a development-mode rebuild that changes the jar list/sizes — trains again;
  only the 3 newest key directories are kept.
- **Opt out / override:** `BROWSER4_CLI_DISABLE_AOT_CACHE=1` disables both
  training and loading (CI does this). An explicit `-XX:AOTCache=…` in
  `BROWSER4_SERVER_OPTS` is respected: no training, no injected cache. Below
  JDK 24 the cache is skipped and the backend starts normally.
- **Failure is harmless:** training errors only land in `training.log`; a killed
  run is detected and retrained on the next start. `browser4-cli status` prints
  an `AOT cache: …` line.

---

## Plugin warm restart

Runtime plugins live in the server's `plugins/` directory and are wired into
the Spring context during startup, so installing or removing a plugin JAR
(via `POST /api/plugins/install` or by copying a JAR into `plugins/`)
normally requires a server restart to take effect.

A development bundle already ships the first-party plugins the checkout builds
(`browser4-swarm`, `browser4-images`, `browser4-markdown`, `browser4-media`,
`browser4-seo`); `browser4-{captcha,pptx,profile-import,summary-demo}` are
installed on demand, and `build-runtime-bundle.ps1` prints each one with its
exact `plugin install` command. Because `plugins/` sits inside the bundle's
build-output tree, the build snapshots the JARs it finds there before resetting
the tree and carries them over afterwards — an installed plugin survives a
rebuild, and every restored or dropped JAR is reported (and recorded in
`runtime-bundle.json` as `preservedPlugins`).

The CLI automates the restart: it fingerprints the `plugins/` directory when it
launches the server, and on every later command it re-checks the
fingerprint. When the plugin set has changed, the local server is stopped
and relaunched automatically before the command runs — a "warm restart"
that takes seconds thanks to the trained JVM AOT cache.

Notes:

- Only servers started by this CLI are restarted; servers launched
  externally are never touched.
- Set `BROWSER4_CLI_DISABLE_PLUGIN_WARM_RESTART=1` to opt out and fall back
  to manual restarts.

---

## Download mirrors

The CLI selects the best download mirror using a combination of locale-aware
default ordering and real-world speed tests.

### China mainland locale auto-detection

When no custom mirror configuration is present and no `--source` override is
given, the CLI checks whether the current system is likely in **China
mainland** using only local system properties (no network calls):

- **Locale environment variables** — `LC_ALL`, `LANG`, `LC_CTYPE`, or
  `LC_MESSAGES` containing `zh_CN`, `zh-CN`, or `Chinese (Simplified)_China`.
- **`TZ` timezone variable** — set to `Asia/Shanghai`, `Asia/Chongqing`,
  `Asia/Urumqi`, or `Asia/Harbin`.
- **`/etc/timezone`** — same timezone patterns (Debian/Ubuntu).

If a China mainland locale is detected, the built-in mirror list is
**reordered** with Aliyun OSS first:

| Priority | Name | Base URL |
|---|---|---|
| 1 | `aliyun-oss` | `https://browser4.oss-cn-beijing.aliyuncs.com/releases` |
| 2 | `github` | `https://github.com/platonai/Browser4/releases` |

Otherwise the default GitHub-first ordering applies:

| Priority | Name | Base URL |
|---|---|---|
| 1 | `github` | `https://github.com/platonai/Browser4/releases` |
| 2 | `aliyun-oss` | `https://browser4.oss-cn-beijing.aliyuncs.com/releases` |

Note: `Asia/Hong_Kong` and `Asia/Macau` are intentionally **excluded** from
detection — these regions have different internet infrastructure and GitHub
is not blocked there.

### Mirror speed test

After the initial ordering (either locale-based or default), the CLI runs a
concurrent speed test against all mirrors:

1. Downloads the first ~10 MB of the runtime asset from each mirror.
2. Measures throughput (bytes/second) for each successful probe.
3. Selects the **fastest** mirror and caches the preference for 24 hours in
   `{runtime-cache-dir}/mirror-preference.json`.
4. On subsequent runs within the TTL, the cached preference is reused,
   skipping the speed test entirely.

If speed tests are undesirable (e.g., in CI or metered connections), disable
them with `BROWSER4_CLI_DISABLE_MIRROR_SPEED_TEST=1`. In that case the CLI
falls back to a fast TCP reachability check (5-second connect to
`<host>:443`) and picks the first reachable mirror.

### TCP reachability fallback

Before attempting a download, each mirror is probed with a fast TCP connect
to its host on port 443 (5 s timeout, overridable via
`BROWSER4_CLI_MIRROR_CHECK_TIMEOUT_SECS`). If no mirror is reachable, the CLI
falls back to the first mirror and attempts the download anyway — so you get
a clear HTTP error rather than a confusing "no mirrors" message.

### Custom mirror configuration

Create a JSON file at `{runtime-data-dir}/mirrors.json` (or set
`BROWSER4_MIRRORS_CONFIG` to a custom path):

```json
{
  "mirrors": [
    {
      "name": "corporate-cdn",
      "base_url": "https://artifacts.internal.example.com/releases"
    },
    {
      "name": "aliyun-oss",
      "base_url": "https://browser4.oss-cn-beijing.aliyuncs.com/releases"
    },
    {
      "name": "github",
      "base_url": "https://github.com/platonai/Browser4/releases"
    }
  ]
}
```

- Mirrors are tried **in array order**.
- When a custom config is present, locale auto-detection is **not** applied —
  the array order is used as-is.
- Mirror names appear in log messages and error output to help you identify
  which source was used.
- Each `DownloadMirror` entry accepts an optional `supports_latest_resolution`
  field (defaults to `true`). Set to `false` if the mirror does not support
  latest-release resolution.
- The optional `latest_path` field (defaults to `latest/download`) controls
  the URL segment for latest-release downloads. Set to `download/latest` for
  mirrors that use the OSS-style path layout instead of GitHub Releases.

### Legacy single-source override

Setting `BROWSER4_RELEASES_BASE_URL` completely bypasses the mirror system:

```bash
BROWSER4_RELEASES_BASE_URL=https://custom.example.com/releases browser4-cli install
```

This is equivalent to having a single-entry mirror list with name `custom`.

---

## Runtime data directory layout

```
{runtime-data-dir}/                     Platform-conventional data directory
├── runtime/                            Versioned installs
│   ├── current.tag                     Plain-text file: "v4.11.0"
│   ├── v4.10.0/
│   │   ├── lib/                        Dependency JARs
│   │   │   ├── Browser4Bundle.jar
│   │   │   └── ...
│   │   ├── runtime/                    Bundled JRE (jlink)
│   │   │   └── bin/java
│   │   ├── bin/                        Launcher scripts
│   │   └── browser4-installation.json  Install metadata
│   └── v4.11.0/
│       └── ...
└── downloads/                          Download cache (keeps 3 newest)
    ├── v4.10.0/
    │   └── browser4-bundle-runtime-linux-x64.tar.gz
    │   └── browser4-bundle-runtime-linux-x64.tar.gz.sha256
    └── v4.11.0/
        └── ...
```

### Platform-specific paths

| Platform | Runtime data dir |
|---|---|
| Linux | `$XDG_DATA_HOME/browser4/` (~ `~/.local/share/browser4/`) |
| macOS | `~/Library/Application Support/browser4/` |
| Windows | `%APPDATA%/browser4/` |

Override with `BROWSER4_RUNTIME_DIR`.

### Download cache

Repeated installs of the same version skip the network entirely — the
previously-downloaded archive is restored from the local download cache and its
SHA-256 checksum is verified before extraction.  The cache keeps the **3
newest** versioned entries; older ones are evicted automatically.

Use `--force` to bypass the cache and fetch a fresh download.

---

## Supported platforms

| OS | Architecture | Asset name |
|---|---|---|
| Windows | x86_64 | `browser4-bundle-runtime-windows-x64.zip` |
| Linux | x86_64 | `browser4-bundle-runtime-linux-x64.tar.gz` |
| macOS | x86_64 | `browser4-bundle-runtime-darwin-x64.tar.gz` |
| macOS | ARM64 (Apple Silicon) | `browser4-bundle-runtime-darwin-arm64.tar.gz` |

If your platform is not listed, the CLI prints an error with instructions to
install Java 25+ and use the standalone `Browser4.jar` release asset instead.

---

## Proxy support

The CLI automatically detects HTTP/HTTPS proxies from (in order):

1. `BROWSER4_CLI_PROXY` — explicit CLI override (set by `--proxy <url>`)
2. `https_proxy` / `HTTPS_PROXY` / `http_proxy` / `HTTP_PROXY` / `all_proxy` / `ALL_PROXY`
3. Windows system proxy (WinHTTP / Internet Options)

On Windows, if the native TLS stack (`reqwest`) fails, the download falls back
to PowerShell's `Invoke-WebRequest` which uses the WinINET proxy stack.

---

## Environment variable reference

| Variable | Purpose |
|---|---|
| `BROWSER4_RUNTIME_DIR` | Override the runtime data directory |
| `BROWSER4_CLI_STATE_DIR` | Override the CLI session state directory |
| `BROWSER4_CLI_INVOKE_DIR` | Directory the CLI searches upward from to find the Browser4 checkout (which selects the per-checkout state namespace); defaults to the CLI's working directory. The agent's `b4.run` tool forwards it to its child CLI, whose own working directory is a task workspace outside the checkout |
| `BROWSER4_CLI_BIN` | Absolute path of the `browser4-cli` binary the backend runs for `b4.run`; set by the launcher to the binary that started the server, so the agent never executes an older copy from the runtime bundle |
| `BROWSER4_RELEASES_BASE_URL` | Single-source download URL (bypasses mirrors and locale detection) |
| `BROWSER4_MIRRORS_CONFIG` | Path to custom `mirrors.json` |
| `BROWSER4_CLI_MIRROR_CHECK_TIMEOUT_SECS` | Mirror TCP reachability timeout in seconds (default: `5`) |
| `BROWSER4_CLI_MIRROR_SPEED_TEST_TIMEOUT_SECS` | Per-mirror speed-test download timeout in seconds (default: `30`) |
| `BROWSER4_CLI_MIRROR_PREFERENCE_TTL_SECS` | Cached mirror preference TTL in seconds (default: `86400` = 24 h) |
| `BROWSER4_CLI_DISABLE_MIRROR_SPEED_TEST` | Set to `1` to skip speed tests; use TCP reachability only |
| `BROWSER4_CLI_PROXY` | Explicit download proxy URL |
| `BROWSER4_CLI_FORCE_REMOTE_BUNDLE` | Skip local repo build; always download (`1`/`true`/`yes`/`on`) |
| `BROWSER4_CLI_DISABLE_PLUGIN_WARM_RESTART` | Set to `1` to stop the CLI from auto-restarting the local server when its `plugins/` directory changes; plugins then require a manual restart (`1`/`true`/`yes`/`on`) |
| `BROWSER4_CLI_FORCE_REBUILD_BUNDLE` | Dev mode: rebuild the runtime bundle from the checked-out sources before starting (`1`/`true`/`yes`/`on`) |
| `BROWSER4_CLI_ALLOW_STALE_BUNDLE` | Dev mode: start against a bundle that does not match the checkout instead of refusing (`1`/`true`/`yes`/`on`) |
| `BROWSER4_SWEEP_ALL_WORKSPACES` | Set to `1` to make the CLI e2e harness's pre/post process sweep machine-wide (every Browser4 backend and browser on the host) instead of scoped to this checkout (`1`/`true`/`yes`/`on`) |
| `BROWSER4_CLI_HTTP_TIMEOUT_SECS` | HTTP request timeout in seconds (default: `30`) |
| `BROWSER4_CLI_NAVIGATION_TIMEOUT_SECS` | Navigation request timeout in seconds (default: `120`) |

---

## Related commands

| Command | Purpose |
|---|---|
| `browser4-cli uninstall` | Remove all installed runtimes, download cache, and CLI state (see [above](#uninstall--remove-runtime-bundles-and-cli-state)) |
| `browser4-cli status` | Show the active runtime version and server health |
| `browser4-cli stop` | Gracefully stop the Browser4 server |
| `browser4-cli kill-all` | Forcefully stop the server and all spawned browsers |

## See also

- [Standalone CLI Installer Scripts](cli-standalone-install.md) — How to
  bootstrap the `browser4-cli` binary itself (without npm).
- [CLI README](../cli/README.md) — Full command reference for the CLI.
