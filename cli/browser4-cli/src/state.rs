//! Persistent state management for the Browser4 CLI.
//!
//! CLI session state is stored under `~/.browser4` by default. The unnamed
//! session uses `cli-state.json`, while named sessions use `sessions/<name>.json`.
//!
//! The Browser4 runtime bundle (JRE, JARs, launchers) lives separately in a
//! platform-conventional data directory (`~/.local/share/browser4/` on Linux,
//! `~/Library/Application Support/browser4/` on macOS, `%APPDATA%/browser4/`
//! on Windows).  See [`resolve_runtime_data_dir`].

use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, OnceLock};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct MousePosition {
    pub x: f64,
    pub y: f64,
}

// ---------------------------------------------------------------------------
// Session kind taxonomy
// ---------------------------------------------------------------------------

/// Explicit taxonomy of how a Browser4 session relates to its browser.
///
/// Previously this was implicit — derived from `is_attached` and `attach_type`
/// flags.  Making it explicit lets lifecycle decisions (close vs detach,
/// health-check recreation) be driven by the kind rather than by scattered
/// boolean checks.
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub enum SessionKind {
    /// Browser4 launched and owns the browser process lifecycle.  Created by `open`.
    Browser4Launched,
    /// Attached to an externally-managed browser via CDP.  Created by `attach --cdp`.
    CdpAttached,
    /// Attached via the Browser4 Chrome Extension WebSocket relay.  Created by `attach --extension`.
    ExtensionAttached,
    /// Shared swarm session for parallel scraping.  Created by `swarm create`.
    Swarm,
}

impl SessionKind {
    /// Derive the legacy `is_attached` flag from this kind.
    pub fn is_attached(self) -> bool {
        matches!(
            self,
            SessionKind::CdpAttached | SessionKind::ExtensionAttached
        )
    }

    /// Derive the legacy `attach_type` string from this kind.
    pub fn attach_type_str(self) -> Option<&'static str> {
        match self {
            SessionKind::CdpAttached => Some("cdp"),
            SessionKind::ExtensionAttached => Some("extension"),
            _ => None,
        }
    }

    /// Infer the kind from legacy `is_attached` and `attach_type` fields.
    /// Used when migrating old state files that lack the `kind` field.
    pub fn from_legacy(is_attached: bool, attach_type: Option<&str>) -> Self {
        if is_attached {
            match attach_type {
                Some("cdp") => SessionKind::CdpAttached,
                Some("extension") => SessionKind::ExtensionAttached,
                _ => SessionKind::CdpAttached, // best guess for old attached sessions
            }
        } else {
            SessionKind::Browser4Launched
        }
    }
}

impl Default for SessionKind {
    fn default() -> Self {
        SessionKind::Browser4Launched
    }
}

// ---------------------------------------------------------------------------
// CliState
// ---------------------------------------------------------------------------

/// Persistent CLI state stored on disk.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CliState {
    /// Active session ID returned by the server on `open`.
    #[serde(rename = "sessionId", skip_serializing_if = "Option::is_none")]
    pub session_id: Option<String>,
    /// Base URL of the Browser4 REST server.
    #[serde(rename = "baseUrl")]
    pub base_url: String,
    /// Reserved selector slot for future CLI workflows.
    #[serde(rename = "activeSelector", skip_serializing_if = "Option::is_none")]
    pub active_selector: Option<String>,
    /// Named session label for the `-s=<name>` flag.
    #[serde(rename = "sessionName", skip_serializing_if = "Option::is_none")]
    pub session_name: Option<String>,
    /// Last known mouse position used to restore pointer state across CLI invocations.
    #[serde(rename = "lastMousePosition", skip_serializing_if = "Option::is_none")]
    pub last_mouse_position: Option<MousePosition>,
    /// Explicit session kind — drives ownership and lifecycle decisions.
    /// Replaces the implicit `is_attached` / `attach_type` derivation.
    /// Defaults to `Browser4Launched` for old state files that lack this field.
    #[serde(rename = "sessionKind", default)]
    pub kind: SessionKind,
    /// Whether this session was created via `attach` (external browser) rather
    /// than `open` (Browser4-launched).  Attached sessions leave the browser
    /// running after `close`.
    /// DEPRECATED: prefer `kind`; kept for backward compat with old state files.
    #[serde(rename = "isAttached", default, skip_serializing_if = "is_false")]
    pub is_attached: bool,
    /// How this session connects to the browser: `"cdp"` for direct CDP
    /// connections, `"extension"` for Browser4 Chrome Extension relay.
    /// `None` (absent) for Browser4-launched sessions.
    /// DEPRECATED: prefer `kind`; kept for backward compat with old state files.
    #[serde(rename = "attachType", skip_serializing_if = "Option::is_none")]
    pub attach_type: Option<String>,
    /// Resolved CDP HTTP endpoint URL for CDP-attached sessions, e.g.
    /// `"http://localhost:9222"`.
    #[serde(rename = "cdpEndpoint", skip_serializing_if = "Option::is_none")]
    pub cdp_endpoint: Option<String>,
    /// Browser channel name for extension-attached or channel-based CDP
    /// sessions, e.g. `"chrome"`, `"msedge"`, `"chrome-canary"`.
    #[serde(rename = "browserChannel", skip_serializing_if = "Option::is_none")]
    pub browser_channel: Option<String>,
    /// ISO-8601 timestamp when this session was first created (local recording).
    /// Used as fallback for display when the backend is unreachable.
    #[serde(rename = "createdAt", skip_serializing_if = "Option::is_none")]
    pub created_at: Option<String>,
    /// ISO-8601 timestamp when this session was last accessed (local recording).
    /// Used as fallback for display when the backend is unreachable.
    #[serde(rename = "lastAccessedAt", skip_serializing_if = "Option::is_none")]
    pub last_accessed_at: Option<String>,
    /// Display mode fixed when the session was created: `"headed"` or
    /// `"headless"`. The browser's display mode cannot change afterwards, so a
    /// later `open --headed/--headless` only reconnects and the flag is
    /// ignored — persisting the creation-time value lets the CLI tell the user
    /// which mode the active session actually uses and suppress the reconnect
    /// warning when the requested mode already matches. `None` for sessions
    /// recorded by older CLI versions and for attached sessions.
    #[serde(rename = "displayMode", default, skip_serializing_if = "Option::is_none")]
    pub display_mode: Option<String>,
    /// Whether `stop` marked this record stale (see [`mark_all_sessions_stale`]).
    ///
    /// `stop` shuts the backend down, which drops every session it knew about;
    /// the records are kept so `list` can show the documented Stale/Refresh rows
    /// instead of the sessions vanishing.  The marker records that the session
    /// outlived its server: the next write clears it, because a write means the
    /// session was just validated against a (new) backend.
    #[serde(rename = "stale", default, skip_serializing_if = "is_false")]
    pub stale: bool,
}

fn is_false(b: &bool) -> bool {
    !*b
}

/// Truncate `s` so the result (including the ellipsis) is at most `max_chars`
/// characters wide, always cutting on a UTF-8 char boundary. Returns the
/// string unchanged when it already fits.
fn truncate_display(s: &str, max_chars: usize) -> String {
    if s.chars().count() <= max_chars {
        return s.to_string();
    }
    if max_chars <= 1 {
        return "…".to_string();
    }
    let kept: String = s.chars().take(max_chars - 1).collect();
    format!("{}…", kept)
}

impl Default for CliState {
    fn default() -> Self {
        Self {
            session_id: None,
            // The documented production port.  This used to be 8182 — the
            // legacy `browser4-resources` value — which meant a fresh install
            // with no `config.json` started its backend on a port that neither
            // the docs, the Docker image, the bundle's own
            // `application-bundle.properties` (18182) nor `extract_port()`'s
            // fallback agreed with.  Dev checkouts are unaffected: they
            // allocate their own port from `DEV_SERVER_PORT_START` (8282).
            base_url: "http://localhost:18182".to_string(),
            active_selector: None,
            session_name: None,
            last_mouse_position: None,
            kind: SessionKind::default(),
            is_attached: false,
            attach_type: None,
            cdp_endpoint: None,
            browser_channel: None,
            created_at: None,
            last_accessed_at: None,
            display_mode: None,
            stale: false,
        }
    }
}

/// Subdirectory of `~/.browser4` holding one state namespace per development
/// checkout (see [`resolve_default_state_dir`]).
pub const WORKSPACES_DIR_NAME: &str = "workspaces";

/// Resolve the default state directory, honouring `BROWSER4_CLI_STATE_DIR`.
///
/// In development mode — the CLI was invoked from a Browser4 repository
/// checkout — every checkout gets its own state namespace
/// (`~/.browser4/workspaces/<checkout>-<hash>/`).  Two workspaces therefore
/// keep separate server URLs, sessions, managed-process registries and AOT
/// caches and can run their own backends side by side instead of overwriting
/// each other's state.  Installed (production) runs keep the flat
/// `~/.browser4` layout.
pub fn resolve_default_state_dir() -> PathBuf {
    if let Some(override_dir) = user_state_dir_override() {
        return override_dir;
    }
    if let Some(workspace_dir) = dev_workspace_state_dir() {
        return workspace_dir;
    }
    default_home_state_dir()
}

/// The user-global state directory, ignoring the per-checkout development
/// namespace.
///
/// Used by the few lookups that must stay shared across every checkout — today
/// the legacy `~/.browser4/lib` runtime migration, which predates per-checkout
/// namespaces.
pub fn resolve_global_state_dir() -> PathBuf {
    user_state_dir_override().unwrap_or_else(default_home_state_dir)
}

/// Per-checkout state directory used in development mode, or `None` when the
/// CLI is not running from a repository checkout (or the caller overrode the
/// state dir with `BROWSER4_CLI_STATE_DIR`).
fn dev_workspace_state_dir() -> Option<PathBuf> {
    let root = crate::daemon::dev_workspace_root()?;
    Some(
        default_home_state_dir()
            .join(WORKSPACES_DIR_NAME)
            .join(crate::daemon::workspace_state_slug(&root)),
    )
}

/// `Some(path)` when `BROWSER4_CLI_STATE_DIR` is set to an accepted value
/// (non-empty and not starting with '-').
fn user_state_dir_override() -> Option<PathBuf> {
    if let Ok(override_dir) = std::env::var("BROWSER4_CLI_STATE_DIR") {
        let trimmed = override_dir.trim().to_string();
        if !trimmed.is_empty() {
            // Reject values that look like CLI flags (e.g. "--help", "-v").
            // These are almost certainly misconfigurations and would create
            // confusing directory names on disk.
            if trimmed.starts_with('-') {
                eprintln!(
                    "browser4-cli: ignoring BROWSER4_CLI_STATE_DIR=\"{}\" — \
                    directory names that start with '-' are not allowed. \
                    Using default state directory (~/.browser4) instead.",
                    trimmed
                );
                return None;
            }
            return Some(
                PathBuf::from(&trimmed)
                    .canonicalize()
                    .unwrap_or_else(|_| PathBuf::from(&trimmed)),
            );
        }
    }
    None
}

/// The implicit default state directory (`~/.browser4`).
fn default_home_state_dir() -> PathBuf {
    dirs::home_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join(".browser4")
}

/// True when `state_dir` resolves to the implicit default (`~/.browser4`, or the
/// per-checkout development namespace under it) with no accepted
/// `BROWSER4_CLI_STATE_DIR` override. Handles both `None` (caller asked for
/// the default) and `Some(p)` equal to the default (e.g. `SessionRegistry`
/// pins the dir at startup) — including the development namespace, which used
/// to fall through to "explicit, so never relocate" and made a sandboxed
/// command fail with a raw `PermissionDenied` instead of relocating.
fn is_implicit_default_dir(state_dir: Option<&Path>) -> bool {
    if user_state_dir_override().is_some() {
        return false;
    }
    match state_dir {
        None => true,
        Some(p) => {
            p == default_home_state_dir() || dev_workspace_state_dir().is_some_and(|d| d == p)
        }
    }
}

/// Name of the workspace fallback directory used when the default state
/// directory (`~/.browser4`) is not usable.
///
/// The name is kept from the pre-anchor layout: a directory of that name left
/// by an older CLI is still read, and is migrated on the first relocated write.
const FALLBACK_STATE_DIR_NAME: &str = ".browser4-cli-state";

/// Scratch directory an agent sandbox pins its workspace into.  The Java side
/// injects `BROWSER4_CLI_STATE_DIR=<workspace>/.b4scratch/cli-state`
/// (`CliStateEnv.DIR_IN_WORKSPACE`); anchoring on the same marker makes an
/// un-injected CLI invocation land in the same directory as an injected one.
const WORKSPACE_SCRATCH_DIR: &str = ".b4scratch";

/// Subdirectory of [`WORKSPACE_SCRATCH_DIR`] holding CLI session state.
const WORKSPACE_CLI_STATE_DIR: &str = "cli-state";

/// Marker that makes a directory the root of a checkout.
const CHECKOUT_MARKER: &str = ".git";

/// File left in a migrated legacy fallback directory, holding the path the state
/// moved to.  A later invocation started in that directory follows it instead of
/// creating a second, divergent state directory.
const STATE_DIR_POINTER_FILE: &str = "STATE_DIR_POINTER";

/// Once-per-process guard so the fallback warning prints at most once within
/// a single command invocation.
static FALLBACK_WARNING_PRINTED: AtomicBool = AtomicBool::new(false);

/// Why a directory was chosen as the fallback state directory.
///
/// Named because "my session disappeared" is otherwise indistinguishable from
/// "the state went to a directory derived from a different working directory".
/// `status` prints the anchor.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FallbackAnchor {
    /// Not a fallback: the state lives in its primary directory (or in an
    /// operator-pinned `BROWSER4_CLI_STATE_DIR`).
    None,
    /// `./.browser4-cli-state` in the current working directory — no workspace
    /// marker was found, so the layout is the historic one and stays
    /// CWD-relative.
    Cwd,
    /// A `.browser4-cli-state` directory in a parent of the working directory.
    AncestorDir,
    /// `<workspace>/.b4scratch/cli-state`, anchored at the agent workspace.
    Scratch,
    /// `<checkout>/.b4scratch/cli-state`, anchored at the checkout root.
    Checkout,
    /// A path recorded in a legacy directory's `STATE_DIR_POINTER` file.
    Pointer,
}

impl FallbackAnchor {
    /// Stable identifier for `--json` output.
    pub fn as_str(self) -> &'static str {
        match self {
            Self::None => "primary",
            Self::Cwd => "cwd",
            Self::AncestorDir => "ancestor",
            Self::Scratch => "b4scratch",
            Self::Checkout => "checkout",
            Self::Pointer => "pointer",
        }
    }

    /// Human-readable explanation, used in the warning and in `status`.
    pub fn describe(self) -> &'static str {
        match self {
            Self::None => "primary directory",
            Self::Cwd => "in the current directory",
            Self::AncestorDir => "found in a parent directory",
            Self::Scratch => "anchored at the agent workspace's .b4scratch",
            Self::Checkout => "anchored at the checkout root",
            Self::Pointer => "following a STATE_DIR_POINTER left by an earlier invocation",
        }
    }

    /// Whether the state lives outside its primary directory.
    pub fn is_fallback(self) -> bool {
        self != Self::None
    }
}

/// A resolved fallback location: where the state goes, why, and where an older
/// CLI version would have put it.
#[derive(Debug, Clone)]
struct FallbackResolution {
    /// Directory to read and write the state in.
    dir: PathBuf,
    /// Why [`Self::dir`] was chosen.
    anchor: FallbackAnchor,
    /// A `./.browser4-cli-state` directory on the same walk that is *not*
    /// [`Self::dir`]: the place a pre-anchor CLI wrote to, so it must be read
    /// (until migrated) or the session looks lost.
    legacy: Option<PathBuf>,
}

fn current_dir_or_dot() -> PathBuf {
    std::env::current_dir().unwrap_or_else(|_| PathBuf::from("."))
}

/// Resolve the fallback state directory from `cwd` upwards.
///
/// The historic fallback was `./.browser4-cli-state`, i.e. relative to the
/// working directory: `attach` run in `browser4-tests/` and the following `eval`
/// run in the checkout root wrote and read *different* directories, and the
/// session looked lost.  Resolution is therefore anchored at the workspace
/// instead of at the CWD:
///
/// 1. a `STATE_DIR_POINTER` file in a parent `.browser4-cli-state` wins — that is
///    the explicit, migration-written pointer;
/// 2. otherwise the nearest `.b4scratch` directory anchors the state at the agent
///    workspace (the same directory the Java side injects);
/// 3. otherwise the nearest checkout root (`.git`) anchors it at
///    `<checkout>/.b4scratch/cli-state`;
/// 4. otherwise a `.browser4-cli-state` in a parent is reused (a user's own tree
///    gets continuity too);
/// 5. otherwise `./.browser4-cli-state`, exactly as before.
///
/// Steps 2–4 keep an existing legacy directory (step 4, or a pre-existing
/// `.browser4-cli-state` next to the anchor) as [`FallbackResolution::legacy`] so
/// reads still find the session and the first relocated write migrates it.
fn resolve_fallback_dir_in(cwd: &Path) -> FallbackResolution {
    let mut pointer: Option<PathBuf> = None;
    let mut legacy: Option<PathBuf> = None;
    let mut scratch: Option<PathBuf> = None;
    let mut checkout: Option<PathBuf> = None;

    for dir in cwd.ancestors() {
        if legacy.is_none() {
            let candidate = dir.join(FALLBACK_STATE_DIR_NAME);
            if candidate.is_dir() {
                match read_state_dir_pointer(&candidate) {
                    Some(target) => pointer = Some(target),
                    None => legacy = Some(candidate),
                }
            }
        }
        if scratch.is_none() && dir.join(WORKSPACE_SCRATCH_DIR).is_dir() {
            scratch = Some(dir.join(WORKSPACE_SCRATCH_DIR).join(WORKSPACE_CLI_STATE_DIR));
        }
        if checkout.is_none() && dir.join(CHECKOUT_MARKER).exists() {
            checkout = Some(dir.join(WORKSPACE_SCRATCH_DIR).join(WORKSPACE_CLI_STATE_DIR));
        }
    }

    if let Some(dir) = pointer {
        return FallbackResolution {
            dir,
            anchor: FallbackAnchor::Pointer,
            legacy: None,
        };
    }

    let anchored = |dir: PathBuf, anchor: FallbackAnchor| FallbackResolution {
        legacy: legacy.clone().filter(|l| *l != dir),
        dir,
        anchor,
    };

    if let Some(dir) = scratch {
        return anchored(dir, FallbackAnchor::Scratch);
    }
    if let Some(dir) = checkout {
        return anchored(dir, FallbackAnchor::Checkout);
    }
    if let Some(dir) = legacy {
        let anchor = match dir.parent() {
            Some(parent) if parent == cwd => FallbackAnchor::Cwd,
            _ => FallbackAnchor::AncestorDir,
        };
        return FallbackResolution {
            dir,
            anchor,
            legacy: None,
        };
    }

    FallbackResolution {
        dir: cwd.join(FALLBACK_STATE_DIR_NAME),
        anchor: FallbackAnchor::Cwd,
        legacy: None,
    }
}

/// Read the [`STATE_DIR_POINTER_FILE`] of a legacy fallback directory.
///
/// A relative path is resolved against the directory holding the pointer.
/// Anything unreadable or empty is ignored: a broken pointer must not stop the
/// CLI from resolving a state directory.
fn read_state_dir_pointer(dir: &Path) -> Option<PathBuf> {
    let raw = fs::read_to_string(dir.join(STATE_DIR_POINTER_FILE)).ok()?;
    let text = raw.trim();
    if text.is_empty() {
        return None;
    }
    let path = PathBuf::from(text);
    Some(if path.is_absolute() {
        path
    } else {
        dir.join(path)
    })
}

/// Fallback state directory for the current working directory.
fn fallback_state_dir() -> PathBuf {
    resolve_fallback_dir_in(&current_dir_or_dot()).dir
}

/// The legacy fallback directory the current working directory would have used
/// before the anchor existed, when it is not the resolved one.
fn fallback_legacy_dir() -> Option<PathBuf> {
    resolve_fallback_dir_in(&current_dir_or_dot()).legacy
}

/// Move the state files an older CLI left in `legacy` into `target`.
///
/// Best-effort and non-destructive: a file that already exists in `target` wins,
/// a file that cannot be moved stays where it is (reads still consult the legacy
/// directory), and `STATE_DIR_POINTER` is written only once something moved, so
/// the next invocation started in `legacy` resolves to `target` instead of
/// creating a second state directory.
///
/// Returns the number of files moved.
fn migrate_legacy_fallback(legacy: &Path, target: &Path) -> usize {
    if legacy == target || !legacy.is_dir() {
        return 0;
    }

    let mut moved = 0;
    for entry in fs::read_dir(legacy).into_iter().flatten().flatten() {
        let name = entry.file_name();
        if name == STATE_DIR_POINTER_FILE {
            continue;
        }
        let from = entry.path();
        let to = target.join(&name);
        if to.exists() {
            continue;
        }
        if entry.file_type().map(|t| t.is_dir()).unwrap_or(false) {
            moved += migrate_dir_contents(&from, &to);
        } else if move_file(&from, &to).is_ok() {
            moved += 1;
        }
    }

    if moved > 0 {
        let pointer = target.display().to_string();
        let _ = atomic_write(
            &legacy.join(STATE_DIR_POINTER_FILE),
            pointer.as_bytes(),
        );
    }
    moved
}

/// Move every file directly under `from` into `to`, skipping names that already
/// exist there.
fn migrate_dir_contents(from: &Path, to: &Path) -> usize {
    let mut moved = 0;
    for entry in fs::read_dir(from).into_iter().flatten().flatten() {
        let dest = to.join(entry.file_name());
        if dest.exists() {
            continue;
        }
        if move_file(&entry.path(), &dest).is_ok() {
            moved += 1;
        }
    }
    moved
}

/// Move one file, falling back to copy-then-delete across volumes.
fn move_file(from: &Path, to: &Path) -> std::io::Result<()> {
    if let Some(parent) = to.parent() {
        fs::create_dir_all(parent)?;
    }
    match fs::rename(from, to) {
        Ok(()) => Ok(()),
        Err(_) => {
            fs::copy(from, to)?;
            fs::remove_file(from)
        }
    }
}

/// Resolve the directory for Browser4 runtime data (JRE, JARs, launchers).
///
/// Uses a platform-conventional location separate from CLI session state:
/// - Linux:   `$XDG_DATA_HOME/browser4/`  (typically `~/.local/share/browser4/`)
/// - macOS:   `~/Library/Application Support/browser4/`
/// - Windows: `%APPDATA%/browser4/`
///
/// Honours `BROWSER4_RUNTIME_DIR` as an override.  When set and non-empty,
/// that path is used directly.
pub fn resolve_runtime_data_dir() -> PathBuf {
    if let Ok(override_dir) = std::env::var("BROWSER4_RUNTIME_DIR") {
        let trimmed = override_dir.trim().to_string();
        if !trimmed.is_empty() {
            return PathBuf::from(&trimmed)
                .canonicalize()
                .unwrap_or(PathBuf::from(trimmed));
        }
    }
    dirs::data_dir()
        .unwrap_or_else(|| dirs::home_dir().unwrap_or_else(|| PathBuf::from(".")))
        .join("browser4")
}

/// Resolve the directory for Browser4 download cache.
///
/// Uses the platform cache directory:
/// - Linux:   `$XDG_CACHE_HOME/browser4/`  (typically `~/.cache/browser4/`)
/// - macOS:   `~/Library/Caches/browser4/`
/// - Windows: `%LOCALAPPDATA%/browser4/`
///
/// Honours `BROWSER4_RUNTIME_DIR` as an override — when set, the cache lives
/// under `{BROWSER4_RUNTIME_DIR}/cache/` so everything stays together.
pub fn resolve_runtime_cache_dir() -> PathBuf {
    if let Ok(override_dir) = std::env::var("BROWSER4_RUNTIME_DIR") {
        let trimmed = override_dir.trim().to_string();
        if !trimmed.is_empty() {
            let base = PathBuf::from(&trimmed)
                .canonicalize()
                .unwrap_or(PathBuf::from(trimmed));
            return base.join("cache");
        }
    }
    dirs::cache_dir()
        .unwrap_or_else(|| {
            dirs::data_dir()
                .unwrap_or_else(|| dirs::home_dir().unwrap_or_else(|| PathBuf::from(".")))
        })
        .join("browser4")
}

fn state_file(state_dir: &Path, session_name: Option<&str>) -> PathBuf {
    match session_name {
        Some(name) => state_dir.join("sessions").join(format!("{}.json", name)),
        None => state_dir.join("cli-state.json"),
    }
}

/// Whether the primary state directory exists and is accessible on disk.
///
/// The workspace-relative fallback (`./.browser4-cli-state`) is only a
/// substitute for an unusable primary (`~/.browser4` that could never be
/// created, e.g. under a file sandbox). When the primary directory exists,
/// a missing state file means "no persisted state" — reading the fallback in
/// that case would resurrect a stale session from months ago (or from a
/// different working directory, since the fallback is CWD-relative).
fn primary_state_dir_usable(dir: &Path) -> bool {
    match fs::metadata(dir) {
        Ok(m) if m.is_dir() => {
            // Metadata succeeds even for a read-denied directory on Unix, so
            // additionally verify entries can be listed — a permission-denied
            // primary is a real reason to consult the fallback.
            fs::read_dir(dir).is_ok()
        }
        _ => false,
    }
}

/// Whether reading state has to consult the workspace-relative fallback.
///
/// Read and write must agree, because the fallback is where
/// [`write_state`] *moved* the state file. The write path relocates on
/// `PermissionDenied`, which is what a **readable but not writable** primary
/// produces. That is exactly the shape of `~/.browser4` under the Windows
/// Low-integrity agent sandbox (`windows-low-il`, the default coding backend):
/// a Low token may read Medium objects and may not write them. This predicate
/// used to be "the primary is unlistable", so a sandboxed `attach` wrote its
/// session to `./.browser4-cli-state`, the next command read the empty primary
/// and answered "Session required" — a success report followed by a failure
/// the caller could only explain by retrying (2026-11-20 run).
///
/// A primary that is merely *missing the state file* still stays out of the
/// fallback: after `close` that is the normal state, and reading the fallback
/// there would resurrect a stale session forever (the regression pinned by
/// `test_read_state_does_not_resurrect_fallback_when_primary_exists`).
fn should_consult_fallback(implicit_default: bool, usable: bool, writable: bool) -> bool {
    implicit_default && (!usable || !writable)
}

/// The fallback directory [`read_state`] must consult, if any.
///
/// `None` for an operator-pinned state dir (`BROWSER4_CLI_STATE_DIR`, or a
/// caller that passed an explicit path): those never relocate, and
/// [`write_state`] will not relocate either, so both sides keep the flat
/// layout. Otherwise the fallback is selected by [`should_consult_fallback`].
fn fallback_for(state_dir: Option<&Path>, dir: &Path) -> Option<PathBuf> {
    if !is_implicit_default_dir(state_dir) {
        return None;
    }
    let usable = primary_state_dir_usable(dir);
    let writable = usable && primary_state_dir_writable(dir);
    should_consult_fallback(true, usable, writable).then(fallback_state_dir)
}

/// The legacy fallback directory [`read_state`] must consult, if any.
///
/// This is the `./.browser4-cli-state` a pre-anchor CLI version used, and it is
/// read *after* the anchored directory (see [`read_state_with_locations`]): the
/// first relocated write migrates it, but a session created by an older CLI has
/// to stay readable until that write happens.  Gated exactly like
/// [`fallback_for`], so it can never resurrect state while the primary directory
/// is healthy.
fn legacy_fallback_for(state_dir: Option<&Path>, dir: &Path) -> Option<PathBuf> {
    if !is_implicit_default_dir(state_dir) {
        return None;
    }
    let usable = primary_state_dir_usable(dir);
    let writable = usable && primary_state_dir_writable(dir);
    if !should_consult_fallback(true, usable, writable) {
        return None;
    }
    fallback_legacy_dir()
}

/// Per-process cache for [`primary_state_dir_writable`]: one probe file per
/// directory per invocation, however many `read_state` calls happen.
static STATE_DIR_WRITABLE: OnceLock<Mutex<HashMap<PathBuf, bool>>> = OnceLock::new();

/// Whether a state file can actually be written into `dir`.
///
/// Probed with a real create+remove instead of inspecting mode bits: on
/// Windows the answer lives in the ACL and in the mandatory integrity label
/// (a Medium directory refuses a Low-integrity writer while it stays readable),
/// so only an attempted write tells the truth. A missing directory is *not*
/// treated as writable — [`primary_state_dir_usable`] already routes it to the
/// fallback, and creating it from a read path would be a surprise.
fn primary_state_dir_writable(dir: &Path) -> bool {
    let cache = STATE_DIR_WRITABLE.get_or_init(|| Mutex::new(HashMap::new()));
    if let Ok(guard) = cache.lock() {
        if let Some(known) = guard.get(dir) {
            return *known;
        }
    }
    let writable = probe_state_dir_writable(dir);
    if let Ok(mut guard) = cache.lock() {
        guard.insert(dir.to_path_buf(), writable);
    }
    writable
}

fn probe_state_dir_writable(dir: &Path) -> bool {
    if !primary_state_dir_usable(dir) {
        return false;
    }
    let probe = dir.join(format!(".browser4-write-probe-{}", std::process::id()));
    match fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&probe)
    {
        Ok(_) => {
            let _ = fs::remove_file(&probe);
            true
        }
        Err(_) => false,
    }
}

/// Once-per-process guard for the "state file exists but cannot be read" warning.
static UNREADABLE_STATE_WARNED: AtomicBool = AtomicBool::new(false);

/// Read one state file, keeping "there is no file" apart from "it cannot be read".
///
/// `None` means the file does not exist (the normal state after `close`);
/// `Some((path, Err(_)))` means it exists but the read failed (ACL, lock, a
/// directory in its place). Collapsing the two used to turn a permissions
/// problem into "no session" — and then into `Session required`.
fn read_state_file(
    dir: &Path,
    session_name: Option<&str>,
) -> Option<(PathBuf, std::io::Result<CliState>)> {
    let path = state_file(dir, session_name);
    match fs::read_to_string(&path) {
        Ok(raw) => Some((path, Ok(parse_state(&raw)))),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => None,
        Err(e) => Some((path, Err(e))),
    }
}

/// Read the persisted CLI state from disk, falling back to defaults.
/// Auto-migrates old state files that lack the `kind` field by inferring it
/// from the legacy `is_attached` / `attach_type` fields.
///
/// When the state dir is not usable or not writable — a primary that could
/// never be created, or the readable-but-not-writable `~/.browser4` of an
/// agent sandbox — the workspace-relative fallback is read too, so a session
/// written there survives across invocations.
///
/// A state file that exists but cannot be read is reported on stderr: the
/// command still continues with the default state, but the failure that
/// follows (`Session required`) is no longer the first hint the operator gets.
pub fn read_state(state_dir: Option<&Path>, session_name: Option<&str>) -> CliState {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);

    match read_state_file(&dir, session_name) {
        Some((_, Ok(state))) => return state,
        Some((path, Err(e))) => {
            if UNREADABLE_STATE_WARNED
                .compare_exchange(false, true, Ordering::Relaxed, Ordering::Relaxed)
                .is_ok()
            {
                // A stable English reason, like the write warning: the raw OS
                // text is localized and would produce a mixed-language message.
                eprintln!(
                    "browser4-cli: warning: cannot read CLI state {} ({}); \
                     treating the session as missing — fix its permissions or set \
                     BROWSER4_CLI_STATE_DIR to a readable location",
                    path.display(),
                    e.kind(),
                );
            }
        }
        None => {}
    }

    // Read where the write path would have written: a stale fallback must not be
    // resurrected when the primary merely lacks the file (normal after `close`),
    // but it must be read when `write_state` had to relocate there. A primary
    // that has the file decides on its own, so the writability probe is skipped
    // on the common path.
    let fallback = if state_file(&dir, session_name).is_file() {
        None
    } else {
        fallback_for(state_dir, &dir)
    };
    // Then the pre-anchor location: sessions created by an older CLI (or by a
    // command run from another directory) stay readable until the first
    // relocated write migrates them into the anchored directory.
    let legacy = if fallback.is_some() {
        legacy_fallback_for(state_dir, &dir)
    } else {
        None
    };

    read_state_with_locations(&dir, fallback.as_deref(), legacy.as_deref(), session_name)
}

/// The directory a command resolves its state to, and why.
///
/// `status` prints this. "My session disappeared" is usually "the state went to
/// a directory this command does not derive" — the operator should see the
/// directory and the anchor instead of discovering it through the next
/// `Session required`.
pub fn effective_state_dir() -> (PathBuf, FallbackAnchor) {
    effective_state_dir_in(&resolve_default_state_dir())
}

/// [`effective_state_dir`] over an explicit primary directory (unit-testable).
fn effective_state_dir_in(primary: &Path) -> (PathBuf, FallbackAnchor) {
    if !is_implicit_default_dir(None) {
        return (primary.to_path_buf(), FallbackAnchor::None);
    }
    let usable = primary_state_dir_usable(primary);
    let writable = usable && primary_state_dir_writable(primary);
    if !should_consult_fallback(true, usable, writable) {
        return (primary.to_path_buf(), FallbackAnchor::None);
    }
    let resolved = resolve_fallback_dir_in(&current_dir_or_dot());
    (resolved.dir, resolved.anchor)
}

/// Core read logic over an explicit primary directory (split out so the
/// fallback-gating behaviour is unit-testable without touching HOME/CWD).
fn read_state_with_fallback(
    primary: &Path,
    fallback: Option<&Path>,
    session_name: Option<&str>,
) -> CliState {
    read_state_with_locations(primary, fallback, None, session_name)
}

/// Read order: primary, the anchored fallback, then the legacy fallback.
///
/// The legacy directory is last on purpose — the anchored location is where
/// writes go now, and it may hold a newer session than the pre-anchor copy the
/// migration has not moved yet.
fn read_state_with_locations(
    primary: &Path,
    fallback: Option<&Path>,
    legacy: Option<&Path>,
    session_name: Option<&str>,
) -> CliState {
    let try_read = |d: &Path| -> Option<CliState> {
        let path = state_file(d, session_name);
        fs::read_to_string(&path).ok().map(|raw| parse_state(&raw))
    };

    if let Some(state) = try_read(primary) {
        return state;
    }

    for candidate in [fallback, legacy].into_iter().flatten() {
        if let Some(state) = try_read(candidate) {
            return state;
        }
    }

    CliState::default()
}

/// True when a state file for [session_name] already exists on disk.
///
/// Development mode uses this to tell "this checkout never recorded a server,
/// so it needs its own development port" from "a server URL was persisted
/// (either by a previous run of this workspace or by `--server`), so honour
/// it".  Mirrors [`read_state`] exactly — including *where* it reads — so a
/// stale fallback cannot pick the port of a healthy install.
pub fn has_persisted_state(session_name: Option<&str>) -> bool {
    let primary = resolve_default_state_dir();
    if state_file(&primary, session_name).is_file() {
        return true;
    }
    let Some(fallback) = fallback_for(None, &primary) else {
        return false;
    };
    if state_file(&fallback, session_name).is_file() {
        return true;
    }
    legacy_fallback_for(None, &primary).is_some_and(|dir| state_file(&dir, session_name).is_file())
}

/// Every named session recorded on disk, newest `last_accessed_at` first.
///
/// `attach --cdp <endpoint>` uses this to answer "is this browser already
/// attached under a name?" before creating a second session for the same
/// browser.  The 2026-12-03 run ended up with 8 sessions over 2 CDP ports plus
/// one extension session; every refused unnamed attach made the agent invent
/// another name (`ego`, `ego2`, …), and the names no longer said which tab they
/// drove.  Only sessions with a persisted `session_id` are returned.
///
/// Reads every location [`read_state`] would read (primary, anchored fallback,
/// legacy fallback), so a session created before a relocation is still found.
pub fn named_sessions(state_dir: Option<&Path>) -> Vec<(String, CliState)> {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);

    let mut dirs = vec![dir.clone()];
    if let Some(fallback) = fallback_for(state_dir, &dir) {
        dirs.push(fallback);
    }
    if let Some(legacy) = legacy_fallback_for(state_dir, &dir) {
        dirs.push(legacy);
    }

    let mut names: Vec<String> = Vec::new();
    for d in dirs {
        let Ok(entries) = fs::read_dir(d.join("sessions")) else {
            continue;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            if path.extension().and_then(|s| s.to_str()) != Some("json") {
                continue;
            }
            if let Some(name) = path.file_stem().and_then(|s| s.to_str()) {
                names.push(name.to_string());
            }
        }
    }
    names.sort();
    names.dedup();

    let mut sessions: Vec<(String, CliState)> = names
        .into_iter()
        .filter_map(|name| {
            let state = read_state(state_dir, Some(&name));
            if state.session_id.is_some() {
                Some((name, state))
            } else {
                None
            }
        })
        .collect();
    // Newest first: two names can point at the same browser (the old flow allowed
    // it), and the most recently used one is the better reuse candidate.
    sessions.sort_by(|a, b| b.1.last_accessed_at.cmp(&a.1.last_accessed_at));
    sessions
}

/// Parse and migrate a raw state JSON string.
fn parse_state(raw: &str) -> CliState {
    let mut state: CliState = serde_json::from_str::<CliState>(raw).unwrap_or_default();
    migrate_legacy_kind(&mut state);
    state
}

/// If the state was loaded from an old file that lacks the `kind` field,
/// infer it from the legacy `is_attached` / `attach_type` fields so that
/// all subsequent code can rely on `kind` being accurate.
fn migrate_legacy_kind(state: &mut CliState) {
    // Only migrate if kind is the default AND the legacy fields indicate
    // something different.
    if state.kind == SessionKind::Browser4Launched && state.is_attached {
        state.kind = SessionKind::from_legacy(state.is_attached, state.attach_type.as_deref());
    }
}

/// Write the CLI state to disk, creating the directory if necessary.
/// Syncs the legacy `is_attached` / `attach_type` fields from `kind` so
/// old CLI versions can still read the state file.
///
/// When the implicit default directory (`~/.browser4`) is not writable (e.g.
/// under a file sandbox), the write relocates to the workspace-anchored
/// fallback directory (see [`resolve_fallback_dir_in`]), migrates any state a
/// pre-anchor CLI left in `./.browser4-cli-state`, and prints a one-time warning
/// naming the directory and the anchor.
///
/// The write is **verified by reading it back** before it reports success. A
/// state directory that accepts the write but cannot be read back (a writable
/// but deny-read file, another process rewriting it, a redirected `HOME`) used
/// to surface one command later as `Session required`, which the caller could
/// only explain by retrying; here it fails at the command that lost the state
/// and names the file.
pub fn write_state(
    state: &CliState,
    state_dir: Option<&Path>,
    session_name: Option<&str>,
) -> std::io::Result<()> {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);

    let written = match write_state_to_dir(state, &dir, session_name) {
        Ok(()) => dir,
        Err(e)
            if e.kind() == std::io::ErrorKind::PermissionDenied
                && is_implicit_default_dir(state_dir) =>
        {
            let resolved = resolve_fallback_dir_in(&current_dir_or_dot());
            let fallback = resolved.dir.clone();
            let legacy = resolved.legacy.clone();
            let migrated = legacy
                .as_deref()
                .map(|l| migrate_legacy_fallback(l, &fallback))
                .unwrap_or(0);

            if FALLBACK_WARNING_PRINTED
                .compare_exchange(false, true, Ordering::Relaxed, Ordering::Relaxed)
                .is_ok()
            {
                // This branch only matches PermissionDenied, so use a stable
                // English reason instead of the raw OS error string — on a
                // localized OS (e.g. Chinese Windows) the OS text would
                // otherwise produce a mixed-language message.
                eprintln!(
                    "browser4-cli: warning: cannot write CLI state to {} (permission denied)",
                    dir.display(),
                );
                if let (true, Some(legacy)) = (migrated > 0, legacy.as_deref()) {
                    eprintln!(
                        "browser4-cli: note: moved {} CLI state file(s) from {} to {} \
                        (left a STATE_DIR_POINTER behind)",
                        migrated,
                        legacy.display(),
                        fallback.display(),
                    );
                }
                eprintln!(
                    "browser4-cli: warning: using {} instead ({}) — set BROWSER4_CLI_STATE_DIR \
                    to a writable location to silence this warning",
                    fallback.display(),
                    resolved.anchor.describe(),
                );
            }
            write_state_to_dir(state, &fallback, session_name)?;
            fallback
        }
        Err(e) => return Err(e),
    };

    verify_state_round_trip(&written, state, session_name)
}

/// Re-read the state file that was just written and check it kept this
/// command's session.
///
/// Read back through the same gate as [`read_state`] (so a write that landed in
/// the fallback is verified where the next invocation will look), which is what
/// makes "written" and "readable by the next command" the same fact.
fn verify_state_round_trip(
    dir: &Path,
    state: &CliState,
    session_name: Option<&str>,
) -> std::io::Result<()> {
    let persisted = read_state_with_fallback(dir, None, session_name);
    if persisted.session_id == state.session_id {
        return Ok(());
    }

    let path = state_file(dir, session_name);
    Err(std::io::Error::new(
        std::io::ErrorKind::Other,
        format!(
            "the CLI state file {} did not keep this command's session \
             (wrote {:?}, read back {:?}) — the state directory is not usable by this \
             identity; set BROWSER4_CLI_STATE_DIR to a writable location",
            path.display(),
            state.session_id,
            persisted.session_id,
        ),
    ))
}

/// Core write logic — operates on an explicit directory so the fallback
/// path in [`write_state`] can reuse it without duplicating logic.
fn write_state_to_dir(
    state: &CliState,
    dir: &Path,
    session_name: Option<&str>,
) -> std::io::Result<()> {
    let path = state_file(dir, session_name);
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }

    // Sync legacy fields from kind for backward compat.
    let mut state = state.clone();
    state.is_attached = state.kind.is_attached();
    state.attach_type = state.kind.attach_type_str().map(|s| s.to_string());
    // Writing a record means the session was just created, opened or refreshed
    // against the backend, so a staleness marker left by an earlier `stop` (see
    // `mark_all_sessions_stale`) no longer describes it.
    state.stale = false;

    let json = serde_json::to_string_pretty(&state).expect("state serialization should not fail");
    atomic_write(&path, json.as_bytes())
}

/// Write bytes to `path` atomically: write to a unique temp file in the same
/// directory, then rename over the target.
///
/// Readers never observe a partially written state file, and a crash cannot
/// corrupt the previous state.  The temp file is unique per process so
/// concurrent CLI invocations do not stomp on each other's temp files (the
/// last rename wins, but the file itself stays intact).
fn atomic_write(path: &Path, contents: &[u8]) -> std::io::Result<()> {
    // Unique per call, not just per process: two threads of one process (or two
    // writers that only *think* they are alone) must not share a temp file —
    // the second rename then fails with NotFound on the file the first moved.
    static TMP_SEQ: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp_path = PathBuf::from(format!(
        "{}.{}.{}.tmp",
        path.display(),
        std::process::id(),
        seq
    ));
    if let Err(e) = fs::write(&tmp_path, contents) {
        let _ = fs::remove_file(&tmp_path);
        return Err(e);
    }
    if let Err(e) = fs::rename(&tmp_path, path) {
        let _ = fs::remove_file(&tmp_path);
        return Err(e);
    }
    Ok(())
}

/// Clear all persisted CLI state (called on `close`).
///
/// Also removes the corresponding file in the fallback directory (see
/// [`resolve_fallback_dir_in`]) and in the legacy `./.browser4-cli-state` when
/// the implicit default dir is in use, so a stale fallback copy cannot be
/// resurrected on the next read.
pub fn clear_state(state_dir: Option<&Path>, session_name: Option<&str>) {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);
    let _ = fs::remove_file(state_file(&dir, session_name));

    if is_implicit_default_dir(state_dir) {
        let _ = fs::remove_file(state_file(&fallback_state_dir(), session_name));
        if let Some(legacy) = fallback_legacy_dir() {
            let _ = fs::remove_file(state_file(&legacy, session_name));
        }
    }
}

/// A session name whose `close` discarded the browser profile that went with
/// it.
///
/// `close` deletes the name's state record, so on the next `open -s <name>` the
/// CLI cannot tell "a name that was never used" from "a name whose profile was
/// just thrown away" — and that difference decides whether the user gets a
/// restored profile or a brand-new one (133022#1).  The note is written by
/// `close` and consumed by `open`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ClosedSessionNote {
    /// Session id whose profile directory was discarded.
    pub session_id: String,
    /// RFC 3339 timestamp of the close, for humans.
    pub closed_at: String,
}

/// File holding the [`ClosedSessionNote`] map.
///
/// It sits in the state-dir root (next to `cli-state.json`), never under
/// `sessions/`, so neither `list` nor `close-all` can mistake it for a session
/// record.
fn closed_sessions_file(dir: &Path) -> PathBuf {
    dir.join("closed-sessions.json")
}

/// Read the note map, treating an unreadable or corrupt file as empty.
fn read_closed_sessions(dir: &Path) -> std::collections::BTreeMap<String, ClosedSessionNote> {
    fs::read_to_string(closed_sessions_file(dir))
        .ok()
        .and_then(|raw| serde_json::from_str(&raw).ok())
        .unwrap_or_default()
}

/// Record that `close` discarded the profile of the session called [name].
///
/// Best-effort: a failure only costs the `open` warning, so it never fails the
/// close itself.
pub fn remember_closed_session_in(dir: &Path, name: &str, session_id: &str) {
    let mut notes = read_closed_sessions(dir);
    notes.insert(
        name.to_string(),
        ClosedSessionNote {
            session_id: session_id.to_string(),
            closed_at: chrono::Utc::now().to_rfc3339(),
        },
    );
    let Ok(json) = serde_json::to_string_pretty(&notes) else {
        return;
    };
    if fs::create_dir_all(dir).is_ok() {
        let _ = atomic_write(&closed_sessions_file(dir), json.as_bytes());
    }
}

/// Take (and clear) the note for [name], if `close` discarded its profile.
pub fn take_closed_session_note_in(dir: &Path, name: &str) -> Option<ClosedSessionNote> {
    let mut notes = read_closed_sessions(dir);
    let note = notes.remove(name)?;
    if let Ok(json) = serde_json::to_string_pretty(&notes) {
        if fs::create_dir_all(dir).is_ok() {
            let _ = atomic_write(&closed_sessions_file(dir), json.as_bytes());
        }
    }
    Some(note)
}

/// The interactive session `agent run -i` used most recently, so a later process
/// can pick it up with `--continue`.
///
/// The conversation itself lives on the backend, keyed by the session id and kept
/// for `browser4.agent.session.contextTtlMinutes` (12 h by default); all this
/// record holds is *which* id that was. Without it every `-i` started a fresh
/// `interactive-<hash>`, so closing the terminal also closed the conversation
/// even though the backend still had it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct InteractiveSessionNote {
    /// Session id the last `agent run -i` submitted its tasks under.
    pub session_id: String,
    /// RFC 3339 timestamp of the last use — for humans, and for the age warning
    /// that says the backend may already have dropped the conversation.
    pub recorded_at: String,
}

/// File holding the [`InteractiveSessionNote`], next to `cli-state.json` so no
/// session-directory reader mistakes it for a session record.
fn interactive_session_file(dir: &Path) -> PathBuf {
    dir.join("agent-interactive-session.json")
}

/// Record the session this interactive process is using.
///
/// The user can always return with `-s <id>` (the banner prints it); this is the
/// one-flag shortcut, and it follows `/new` because a fresh generation is what
/// the next `--continue` should resume.
pub fn remember_interactive_session(session_id: &str) {
    let (dir, _) = effective_state_dir();
    remember_interactive_session_in(&dir, session_id);
}

/// The same, for a caller that already knows the state directory (tests).
pub fn remember_interactive_session_in(dir: &Path, session_id: &str) {
    let note = InteractiveSessionNote {
        session_id: session_id.to_string(),
        recorded_at: chrono::Utc::now().to_rfc3339(),
    };
    let Ok(json) = serde_json::to_string_pretty(&note) else {
        return;
    };
    if fs::create_dir_all(dir).is_ok() {
        let _ = atomic_write(&interactive_session_file(dir), json.as_bytes());
    }
}

/// The recorded interactive session, if one was ever started.
pub fn read_interactive_session() -> Option<InteractiveSessionNote> {
    let (dir, _) = effective_state_dir();
    read_interactive_session_in(&dir)
}

/// The same, for a caller that already knows the state directory (tests).
pub fn read_interactive_session_in(dir: &Path) -> Option<InteractiveSessionNote> {
    fs::read_to_string(interactive_session_file(dir))
        .ok()
        .and_then(|raw| serde_json::from_str(&raw).ok())
}

/// Clear the default CLI state plus all named session state files.
pub fn clear_all_state(state_dir: Option<&Path>) {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);

    // Belt-and-suspenders: wipe any fallback copies written by older versions
    // (or while the primary dir was temporarily unwritable). Without this, a
    // stale fallback cli-state.json is re-counted by `close-all` forever.
    let (fallback, legacy) = if is_implicit_default_dir(state_dir) {
        (Some(fallback_state_dir()), fallback_legacy_dir())
    } else {
        (None, None)
    };

    clear_all_state_in_dirs(&dir, fallback.as_deref(), legacy.as_deref());
}

/// Core clear logic with explicit primary/fallback directories (split out so
/// the fallback cleanup is unit-testable without touching HOME/CWD).
fn clear_all_state_in_dirs(primary: &Path, fallback: Option<&Path>, legacy: Option<&Path>) {
    clear_state(Some(primary), None);
    clear_session_files_in_dir(primary);

    for dir in [fallback, legacy].into_iter().flatten() {
        let _ = fs::remove_file(state_file(dir, None));
        clear_session_files_in_dir(dir);
    }
}

/// Remove every `*.json` file directly under `{dir}/sessions` (best-effort).
fn clear_session_files_in_dir(dir: &Path) {
    let sessions_dir = dir.join("sessions");
    if !sessions_dir.exists() {
        return;
    }

    if let Ok(entries) = fs::read_dir(sessions_dir) {
        for entry in entries.flatten() {
            let path = entry.path();
            if path.extension().map_or(false, |ext| ext == "json") {
                let _ = fs::remove_file(path);
            }
        }
    }
}

/// Mark the default record and every named session record as stale instead of
/// deleting them (the `stop` path).
///
/// `stop` shuts the backend down, so every session it knew about is gone — but
/// the *records* must survive.  `clear_all_state` used to run here as well, so
/// `sessions/*.json` vanished and the next `list` printed
/// "No active browser sessions." — sessions the user named disappeared instead
/// of showing the documented `Stale` / `Refresh` row (the same row `close-all`
/// counts), and it looked as though the sessions and their stored profile state
/// had been destroyed.
///
/// Deletion stays reserved for `close`, `close-all` and `kill-all`, which go
/// through [`clear_all_state`].
///
/// Each surviving record keeps every field it had (the session id included, so
/// a later `goto -s <name>` can revive it) and gains `"stale": true`.  Files
/// that do not parse as JSON objects are left untouched rather than
/// overwritten, so this can never destroy state written by another version.
///
/// Returns the number of records marked.
pub fn mark_all_sessions_stale(state_dir: Option<&Path>) -> usize {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);

    // Mirror `clear_all_state`: legacy fallback copies in the CWD-relative
    // directory are marked too when the implicit default dir is in use.
    if is_implicit_default_dir(state_dir) {
        mark_sessions_stale_in_dir(&dir) + mark_sessions_stale_in_dir(&fallback_state_dir())
    } else {
        mark_sessions_stale_in_dir(&dir)
    }
}

/// Mark the default record (`cli-state.json`) plus every `{dir}/sessions/*.json`
/// file stale.  Best-effort: an unreadable directory marks nothing.
fn mark_sessions_stale_in_dir(dir: &Path) -> usize {
    let mut marked = 0;

    if mark_state_file_stale(&state_file(dir, None)) {
        marked += 1;
    }

    let sessions_dir = dir.join("sessions");
    if let Ok(entries) = fs::read_dir(sessions_dir) {
        for entry in entries.flatten() {
            let path = entry.path();
            if path.extension().map_or(false, |ext| ext == "json")
                && mark_state_file_stale(&path)
            {
                marked += 1;
            }
        }
    }

    marked
}

/// Set `"stale": true` in one persisted state file, preserving every other
/// field as written (including fields this CLI version does not know about).
///
/// Returns `false` when the file does not exist or is not a JSON object.
fn mark_state_file_stale(path: &Path) -> bool {
    let Ok(raw) = fs::read_to_string(path) else {
        return false;
    };
    let Ok(mut value) = serde_json::from_str::<serde_json::Value>(&raw) else {
        return false;
    };
    let Some(object) = value.as_object_mut() else {
        return false;
    };
    if object.get("stale").and_then(|v| v.as_bool()) == Some(true) {
        return true;
    }
    object.insert("stale".to_string(), serde_json::Value::Bool(true));

    let Ok(json) = serde_json::to_string_pretty(&value) else {
        return false;
    };
    atomic_write(path, json.as_bytes()).is_ok()
}

// ---------------------------------------------------------------------------
// Loop state persistence
// ---------------------------------------------------------------------------

/// Persistent state for a running or paused `loop` command.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LoopState {
    /// The task tokens (the command to execute each iteration).
    #[serde(rename = "taskTokens")]
    pub task_tokens: Vec<String>,
    /// Execution mode: "plain", "shell", or "subcommand".
    pub mode: String,
    /// Seconds between iterations.
    #[serde(rename = "intervalSecs")]
    pub interval_secs: u64,
    /// Maximum number of iterations (null = infinite).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub count: Option<u64>,
    /// Maximum total duration in seconds (null = no limit).
    #[serde(rename = "timeoutSecs", skip_serializing_if = "Option::is_none")]
    pub timeout_secs: Option<u64>,
    /// Iterations completed so far.
    #[serde(rename = "iterationsCompleted")]
    pub iterations_completed: u64,
    /// ISO-8601 timestamp when the loop was first started.
    #[serde(rename = "startedAt")]
    pub started_at: String,
    /// ISO-8601 timestamp of the last update.
    #[serde(rename = "updatedAt")]
    pub updated_at: String,
    /// Loop status: "running" or "stopped".
    pub status: String,
    /// PID of the worker process that owns this loop, when one is known.
    ///
    /// Recorded at every persist so a control command can tell "a worker is
    /// still running this loop" from "only the state file is left".  Without it
    /// `--resume` spawned a second worker for a loop whose paused worker was
    /// still resident, and both then ran every iteration (issue 122234#1).
    #[serde(rename = "workerPid", default, skip_serializing_if = "Option::is_none")]
    pub worker_pid: Option<u32>,
}

fn loop_state_file(state_dir: &Path, name: Option<&str>) -> PathBuf {
    match name {
        Some(n) if !n.is_empty() => {
            // Defense-in-depth: sanitize the name so path traversal via --name
            // is impossible even if the CLI-layer validation is bypassed.
            let safe: String = n
                .chars()
                .filter(|c| c.is_ascii_alphanumeric() || *c == '.' || *c == '-' || *c == '_')
                .take(64)
                .collect();
            state_dir.join("loops").join(format!("{}.json", safe))
        }
        _ => state_dir.join("loop-state.json"),
    }
}

/// Path of the stop sentinel for [name].
///
/// Derived from the state file name (so the same name sanitizing applies):
/// `loops/x.json` gets `loops/x.stop`.
fn loop_stop_file(state_dir: &Path, name: Option<&str>) -> PathBuf {
    loop_state_file(state_dir, name).with_extension("stop")
}

/// Request a stop for [name] by creating its sentinel, returning the path.
///
/// The sentinel is deliberately separate from the progress file: the previous
/// stop signal *was* the state file's `status`, and deleting that file is what
/// let a worker which woke up mid-sleep recreate itself as "running" and revive
/// the loop after `--stop-all` had already reported success (issue 122234#3).
/// Only a control command — or the worker that honoured it — removes it.
pub fn request_loop_stop(
    state_dir: Option<&Path>,
    name: Option<&str>,
    requested_by: &str,
) -> std::io::Result<PathBuf> {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);
    let path = loop_stop_file(&dir, name);
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    let body = serde_json::json!({
        "requestedAt": chrono::Utc::now().to_rfc3339(),
        "requestedBy": requested_by,
        "workerPid": read_loop_state(state_dir, name).and_then(|ls| ls.worker_pid),
    })
    .to_string();
    atomic_write(&path, body.as_bytes())?;
    Ok(path)
}

/// True when a stop has been requested for [name] and not yet cleared.
pub fn loop_stop_requested(state_dir: Option<&Path>, name: Option<&str>) -> bool {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);
    if loop_stop_file(&dir, name).exists() {
        return true;
    }
    is_implicit_default_dir(state_dir) && loop_stop_file(&fallback_state_dir(), name).exists()
}

/// Clear the stop sentinel for [name] (the worker exied, or `--resume` un-stopped it).
pub fn clear_loop_stop_request(state_dir: Option<&Path>, name: Option<&str>) {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);
    let _ = fs::remove_file(loop_stop_file(&dir, name));
    if is_implicit_default_dir(state_dir) {
        let _ = fs::remove_file(loop_stop_file(&fallback_state_dir(), name));
    }
}

/// True when a process with [pid] is currently running.
///
/// Used to tell a live loop worker from a stale state file, so `--resume` can
/// never start a second worker for the same loop.
pub fn is_process_alive(pid: u32) -> bool {
    // PID 0 is never a user process and must never look alive: on Unix
    // `kill(0, sig)` targets the caller's *process group*, so the signal-0
    // probe reports success and a state file carrying `"workerPid": 0` (a
    // truncated or hand-edited file) would pin the loop as owned forever —
    // `--resume` would then refuse to start a replacement worker.
    if pid == 0 {
        return false;
    }
    #[cfg(unix)]
    {
        // Signal 0 performs error checking but sends no signal: 0 while the
        // process exists, -1 with ESRCH once it is gone.
        extern "C" {
            fn kill(pid: i32, sig: i32) -> i32;
        }
        unsafe { kill(pid as i32, 0) == 0 }
    }
    #[cfg(windows)]
    {
        const PROCESS_QUERY_LIMITED_INFORMATION: u32 = 0x1000;
        extern "system" {
            fn OpenProcess(dwDesiredAccess: u32, bInheritHandle: i32, dwProcessId: u32) -> isize;
            fn CloseHandle(hObject: isize) -> i32;
        }
        unsafe {
            let handle = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
            if handle == 0 {
                return false;
            }
            CloseHandle(handle);
            true
        }
    }
}

/// The PID of the live worker that owns [name], when the state records one.
///
/// The current process counts too: a loop re-executed by its own worker (or a
/// control command run inside the worker) must not be mistaken for "no worker".
pub fn live_loop_worker_pid(state_dir: Option<&Path>, name: Option<&str>) -> Option<u32> {
    let pid = read_loop_state(state_dir, name)?.worker_pid?;
    is_process_alive(pid).then_some(pid)
}

/// Read the persisted loop state, if any.
/// When the implicit default dir is used, also checks the fallback directory.
pub fn read_loop_state(state_dir: Option<&Path>, name: Option<&str>) -> Option<LoopState> {    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);
    let path = loop_state_file(&dir, name);
    match fs::read_to_string(&path) {
        Ok(raw) => serde_json::from_str::<LoopState>(&raw).ok(),
        Err(_) if is_implicit_default_dir(state_dir) => {
            let fallback_path = loop_state_file(&fallback_state_dir(), name);
            fs::read_to_string(&fallback_path)
                .ok()
                .and_then(|raw| serde_json::from_str::<LoopState>(&raw).ok())
        }
        Err(_) => None,
    }
}

/// Write the loop state to disk, with fallback on PermissionDenied.
pub fn write_loop_state(
    state: &LoopState,
    state_dir: Option<&Path>,
    name: Option<&str>,
) -> std::io::Result<()> {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);

    match write_loop_state_to_dir(state, &dir, name) {
        Ok(()) => Ok(()),
        Err(e)
            if e.kind() == std::io::ErrorKind::PermissionDenied
                && is_implicit_default_dir(state_dir) =>
        {
            let fallback = fallback_state_dir();
            write_loop_state_to_dir(state, &fallback, name)
        }
        Err(e) => Err(e),
    }
}

fn write_loop_state_to_dir(
    state: &LoopState,
    dir: &Path,
    name: Option<&str>,
) -> std::io::Result<()> {
    fs::create_dir_all(dir)?;
    let path = loop_state_file(dir, name);
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    let json =
        serde_json::to_string_pretty(state).expect("loop state serialization should not fail");
    atomic_write(&path, json.as_bytes())
}

/// Return the full path to the loop state file (for display).
/// When the implicit default dir is used and the primary path does not exist
/// but the fallback path does, the fallback path is returned so `loop --status`
/// shows where the state was actually written.
pub fn loop_state_path(state_dir: Option<&Path>, name: Option<&str>) -> PathBuf {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);
    let path = loop_state_file(&dir, name);
    if !path.exists() && is_implicit_default_dir(state_dir) {
        let fallback_path = loop_state_file(&fallback_state_dir(), name);
        if fallback_path.exists() {
            return fallback_path;
        }
    }
    path
}

/// Clear the persisted loop state.
pub fn clear_loop_state(state_dir: Option<&Path>, name: Option<&str>) {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);
    let _ = fs::remove_file(loop_state_file(&dir, name));
}

/// Update the status field of a specific loop's persisted state.
/// Returns the previous status if the loop existed.
pub fn set_loop_status(
    state_dir: Option<&Path>,
    name: Option<&str>,
    new_status: &str,
) -> Option<String> {
    read_loop_state(state_dir, name).map(|mut ls| {
        let prev = ls.status.clone();
        ls.status = new_status.to_string();
        ls.updated_at = chrono::Utc::now().to_rfc3339();
        let _ = write_loop_state(&ls, state_dir, name);
        prev
    })
}

/// Apply a status to all persisted loops whose current status matches
/// `from_status_filter`. Returns the count of updated loops.
pub fn set_all_loop_statuses_filtered(
    state_dir: Option<&Path>,
    from_status_filter: Option<&str>,
    new_status: &str,
) -> usize {
    let mut updated = 0usize;
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);

    // Default loop
    if let Some(mut ls) = read_loop_state(state_dir, None) {
        let match_filter = from_status_filter.map_or(true, |f| ls.status == f);
        if match_filter && ls.status != new_status {
            ls.status = new_status.to_string();
            ls.updated_at = chrono::Utc::now().to_rfc3339();
            let _ = write_loop_state(&ls, state_dir, None);
            updated += 1;
        }
    }

    // Named loops in loops/ subdirectory
    let loops_dir = dir.join("loops");
    if let Ok(dir_entries) = fs::read_dir(&loops_dir) {
        for entry in dir_entries.flatten() {
            let path = entry.path();
            if path.extension().map_or(false, |ext| ext == "json") {
                let name = path
                    .file_stem()
                    .and_then(|s| s.to_str())
                    .unwrap_or("")
                    .to_string();
                if let Some(mut ls) = read_loop_state(state_dir, Some(&name)) {
                    let match_filter = from_status_filter.map_or(true, |f| ls.status == f);
                    if match_filter && ls.status != new_status {
                        ls.status = new_status.to_string();
                        ls.updated_at = chrono::Utc::now().to_rfc3339();
                        let _ = write_loop_state(&ls, state_dir, Some(&name));
                        updated += 1;
                    }
                }
            }
        }
    }
    updated
}

/// Set the status of all loops (regardless of current status).
#[allow(dead_code)]
pub fn set_all_loop_statuses(state_dir: Option<&Path>, new_status: &str) -> usize {
    set_all_loop_statuses_filtered(state_dir, None, new_status)
}

/// Clear all persisted loop states (for stop-all).
pub fn clear_all_loop_states(state_dir: Option<&Path>) -> usize {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);
    let mut cleared = 0usize;

    // Default loop
    let default_path = loop_state_file(&dir, None);
    if default_path.exists() {
        let _ = fs::remove_file(&default_path);
        cleared += 1;
    }

    // Named loops
    let loops_dir = dir.join("loops");
    if let Ok(dir_entries) = fs::read_dir(&loops_dir) {
        for entry in dir_entries.flatten() {
            let path = entry.path();
            if path.extension().map_or(false, |ext| ext == "json") {
                let _ = fs::remove_file(&path);
                cleared += 1;
            }
        }
    }
    cleared
}

/// Entry in a loop listing.
#[derive(Debug, Clone, Serialize)]
pub struct LoopListEntry {
    pub name: String,
    pub task: String,
    pub mode: String,
    pub status: String,
    #[serde(rename = "iterationsCompleted")]
    pub iterations_completed: u64,
    #[serde(rename = "updatedAt")]
    pub updated_at: String,
    #[serde(rename = "intervalSecs")]
    pub interval_secs: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub count: Option<u64>,
    #[serde(rename = "timeoutSecs", skip_serializing_if = "Option::is_none")]
    pub timeout_secs: Option<u64>,
}

/// List all persisted loops. Returns entries sorted by name (default first).
/// When the implicit default dir is used, the fallback directory is also
/// scanned so loops written there (e.g. when ~/.browser4 is unwritable) still
/// appear, matching `read_loop_state`'s fallback behavior.
pub fn list_loop_states(state_dir: Option<&Path>) -> Vec<LoopListEntry> {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);
    let mut entries: Vec<LoopListEntry> = Vec::new();

    collect_loop_entries(&dir, &mut entries);

    if is_implicit_default_dir(state_dir) {
        let fallback = fallback_state_dir();
        if fallback != dir {
            collect_loop_entries(&fallback, &mut entries);
        }
    }

    // Sort: default first, then alphabetical. Sorting is stable, so for a
    // duplicate name the entry collected from the primary dir is kept first
    // and `dedup_by` drops the fallback duplicate.
    entries.sort_by(|a, b| {
        if a.name == "default" {
            std::cmp::Ordering::Less
        } else if b.name == "default" {
            std::cmp::Ordering::Greater
        } else {
            a.name.cmp(&b.name)
        }
    });
    entries.dedup_by(|a, b| a.name == b.name);

    entries
}

/// Collect persisted loop entries from a single state directory.
fn collect_loop_entries(dir: &Path, entries: &mut Vec<LoopListEntry>) {
    // Default loop
    let default_path = loop_state_file(dir, None);
    if let Ok(raw) = fs::read_to_string(&default_path) {
        if let Ok(ls) = serde_json::from_str::<LoopState>(&raw) {
            entries.push(LoopListEntry {
                name: "default".to_string(),
                task: ls.task_tokens.join(" "),
                mode: ls.mode,
                status: ls.status,
                iterations_completed: ls.iterations_completed,
                updated_at: ls.updated_at,
                interval_secs: ls.interval_secs,
                count: ls.count,
                timeout_secs: ls.timeout_secs,
            });
        }
    }

    // Named loops in loops/ subdirectory
    let loops_dir = dir.join("loops");
    if let Ok(dir_entries) = fs::read_dir(&loops_dir) {
        for entry in dir_entries.flatten() {
            let path = entry.path();
            if path.extension().map_or(false, |ext| ext == "json") {
                let name = path
                    .file_stem()
                    .and_then(|s| s.to_str())
                    .unwrap_or("")
                    .to_string();
                if let Ok(raw) = fs::read_to_string(&path) {
                    if let Ok(ls) = serde_json::from_str::<LoopState>(&raw) {
                        entries.push(LoopListEntry {
                            name,
                            task: ls.task_tokens.join(" "),
                            mode: ls.mode,
                            status: ls.status,
                            iterations_completed: ls.iterations_completed,
                            updated_at: ls.updated_at,
                            interval_secs: ls.interval_secs,
                            count: ls.count,
                            timeout_secs: ls.timeout_secs,
                        });
                    }
                }
            }
        }
    }
}

/// Entry in the loop completion history.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LoopHistoryEntry {
    /// Loop name ("default" or the user-provided name).
    pub name: String,
    /// The task tokens that were executed.
    #[serde(rename = "taskTokens")]
    pub task_tokens: Vec<String>,
    /// Execution mode: "plain", "shell", or "subcommand".
    pub mode: String,
    /// Iterations completed before exit.
    #[serde(rename = "iterationsCompleted")]
    pub iterations_completed: u64,
    /// Why the loop ended: "count-reached", "timeout", "stopped", "interrupted".
    #[serde(rename = "exitReason")]
    pub exit_reason: String,
    /// ISO-8601 timestamp when the loop completed.
    #[serde(rename = "completedAt")]
    pub completed_at: String,
}

/// Maximum number of history entries to retain (prevents unbounded growth).
pub const MAX_HISTORY_ENTRIES: usize = 200;

/// Path to the loop history JSONL file.
fn loop_history_path(state_dir: &Path) -> PathBuf {
    state_dir.join("loop-history.jsonl")
}

/// Append a completion event to the loop history log.
/// Keeps at most `MAX_HISTORY_ENTRIES` entries (trims oldest).
pub fn write_loop_history(
    entry: &LoopHistoryEntry,
    state_dir: Option<&Path>,
) -> std::io::Result<()> {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);

    match write_loop_history_to_dir(entry, &dir) {
        Ok(()) => Ok(()),
        Err(e)
            if e.kind() == std::io::ErrorKind::PermissionDenied
                && is_implicit_default_dir(state_dir) =>
        {
            write_loop_history_to_dir(entry, &fallback_state_dir())
        }
        Err(e) => Err(e),
    }
}

fn write_loop_history_to_dir(entry: &LoopHistoryEntry, dir: &Path) -> std::io::Result<()> {
    fs::create_dir_all(dir)?;
    let path = loop_history_path(dir);

    // Read existing entries
    let mut entries: Vec<LoopHistoryEntry> = if path.exists() {
        let raw = fs::read_to_string(&path).unwrap_or_default();
        raw.lines()
            .filter(|l| !l.trim().is_empty())
            .filter_map(|l| serde_json::from_str::<LoopHistoryEntry>(l).ok())
            .collect()
    } else {
        Vec::new()
    };

    entries.push(entry.clone());

    // Trim oldest entries if exceeding max
    if entries.len() > MAX_HISTORY_ENTRIES {
        let excess = entries.len() - MAX_HISTORY_ENTRIES;
        entries.drain(0..excess);
    }

    // Write back as JSONL
    let content: String = entries
        .iter()
        .map(|e| serde_json::to_string(e).expect("LoopHistoryEntry serialization should not fail"))
        .collect::<Vec<_>>()
        .join("\n");
    fs::write(path, content)
}

/// Read the loop completion history. Returns entries in chronological order
/// (oldest first).  When the implicit default dir is used, also checks the
/// fallback directory.
pub fn read_loop_history(state_dir: Option<&Path>) -> Vec<LoopHistoryEntry> {
    let dir = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);
    let path = loop_history_path(&dir);
    let entries = parse_loop_history_file(&path);
    if entries.is_empty() && is_implicit_default_dir(state_dir) {
        parse_loop_history_file(&loop_history_path(&fallback_state_dir()))
    } else {
        entries
    }
}

fn parse_loop_history_file(path: &Path) -> Vec<LoopHistoryEntry> {
    match fs::read_to_string(path) {
        Ok(raw) => raw
            .lines()
            .filter(|l| !l.trim().is_empty())
            .filter_map(|l| serde_json::from_str::<LoopHistoryEntry>(l).ok())
            .collect(),
        Err(_) => Vec::new(),
    }
}

// ---------------------------------------------------------------------------
// Async task tracking (crawl, agent, swarm)
// ---------------------------------------------------------------------------

/// Represents a single async task tracked by the CLI.
#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct AsyncTaskEntry {
    /// Task ID returned by the server.
    #[serde(rename = "taskId")]
    pub task_id: String,
    /// Command type: "agent", "crawl", or "swarm".
    #[serde(rename = "command")]
    pub command: String,
    /// URL or task description submitted.
    #[serde(rename = "description")]
    pub description: String,
    /// ISO-8601 timestamp when the task was submitted.
    #[serde(rename = "submittedAt")]
    pub submitted_at: String,
    /// Last known status (empty until first poll).
    #[serde(
        rename = "lastStatus",
        skip_serializing_if = "String::is_empty",
        default
    )]
    pub last_status: String,
    /// ISO-8601 timestamp when the task was first observed as completed (None until done).
    #[serde(
        rename = "completedAt",
        skip_serializing_if = "Option::is_none",
        default
    )]
    pub completed_at: Option<String>,
    /// Batch id shared by every task of one submission (None for legacy entries).
    #[serde(rename = "batchId", skip_serializing_if = "Option::is_none", default)]
    pub batch_id: Option<String>,
    /// ISO-8601 timestamp the backend started the task (None while it is queued).
    #[serde(rename = "startedAt", skip_serializing_if = "Option::is_none", default)]
    pub started_at: Option<String>,
    /// Task duration in milliseconds, as reported by the backend.
    #[serde(rename = "durationMs", skip_serializing_if = "Option::is_none", default)]
    pub duration_ms: Option<i64>,
}

/// Parse an ISO-8601 timestamp (with or without offset) into UTC.
pub fn parse_timestamp(value: &str) -> Option<chrono::DateTime<chrono::Utc>> {
    let trimmed = value.trim();
    if trimmed.is_empty() {
        return None;
    }
    chrono::DateTime::parse_from_rfc3339(trimmed)
        .map(|dt| dt.with_timezone(&chrono::Utc))
        .ok()
        .or_else(|| {
            // Timestamps persisted by older versions may lack a timezone.
            chrono::NaiveDateTime::parse_from_str(trimmed, "%Y-%m-%dT%H:%M:%S%.f")
                .ok()
                .map(|naive| naive.and_utc())
        })
}

/// Wall-clock duration of a task in milliseconds.
///
/// Prefers the duration reported by the backend; otherwise derives it from the
/// recorded start (`startedAt`, falling back to `submittedAt`) and completion
/// timestamps. Returns `None` while the task has not finished.
pub fn task_duration_ms(entry: &AsyncTaskEntry) -> Option<i64> {
    if let Some(ms) = entry.duration_ms {
        return Some(ms.max(0));
    }
    let finished = entry.completed_at.as_deref().and_then(parse_timestamp)?;
    let started = entry
        .started_at
        .as_deref()
        .and_then(parse_timestamp)
        .or_else(|| parse_timestamp(&entry.submitted_at))?;
    Some((finished - started).num_milliseconds().max(0))
}

/// Human-readable duration: `850ms`, `12.3s`, `4m05s`, `1h02m`.
pub fn format_duration_ms(ms: i64) -> String {
    let ms = ms.max(0);
    if ms < 1_000 {
        return format!("{}ms", ms);
    }
    let secs = ms as f64 / 1000.0;
    if secs < 60.0 {
        return format!("{:.1}s", secs);
    }
    let total_secs = (ms / 1000) as i64;
    let minutes = total_secs / 60;
    let rem_secs = total_secs % 60;
    if minutes < 60 {
        return format!("{}m{:02}s", minutes, rem_secs);
    }
    let hours = minutes / 60;
    format!("{}h{:02}m", hours, minutes % 60)
}

/// Wall-clock time from submission to completion in milliseconds — the
/// time-to-result the DURATION column does not show.
///
/// DURATION is the backend's `startedAt → completedAt` window, and the backend
/// can stamp `startedAt` so late (microseconds before completion) that a task
/// which waited a minute in the queue reports single-digit milliseconds.  This
/// value is derived from `submittedAt`, which the CLI records when it submits
/// the task, so it stays meaningful even when `startedAt` is absent or wrong.
/// `None` while the task has not finished (no completion timestamp yet).
pub fn task_elapsed_ms(entry: &AsyncTaskEntry) -> Option<i64> {
    let finished = entry.completed_at.as_deref().and_then(parse_timestamp)?;
    let submitted = parse_timestamp(&entry.submitted_at)?;
    Some((finished - submitted).num_milliseconds().max(0))
}

/// Persisted list of tracked async tasks.
#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct AsyncTaskList {
    #[serde(rename = "tasks")]
    pub tasks: Vec<AsyncTaskEntry>,
}

/// A task removed from the store, with when it was removed.
///
/// Without it a deletion could be undone by the merge: the other copy of the
/// store (see [`AsyncTasksStore`]) still contains the task, and "keep every task
/// only one copy knows about" would put it straight back.
#[derive(Debug, Clone, Serialize, Deserialize)]
struct TaskTombstone {
    #[serde(rename = "taskId")]
    task_id: String,
    #[serde(rename = "deletedAt")]
    deleted_at: String,
}

/// How long a tombstone is kept: long enough to outlive a read-only spell of the
/// configured state dir, short enough that the list stays bounded.
const ASYNC_TASK_TOMBSTONE_TTL_HOURS: i64 = 30 * 24;

/// On-disk shape of the tracked-task store.
///
/// Kept separate from [`AsyncTaskList`] so callers (and their tests) never deal
/// with tombstones; a file written by an older CLI has only `tasks` and still
/// parses.
#[derive(Debug, Default, Serialize, Deserialize)]
struct AsyncTaskFile {
    #[serde(rename = "tasks", default)]
    tasks: Vec<AsyncTaskEntry>,
    #[serde(rename = "tombstones", default, skip_serializing_if = "Vec::is_empty")]
    tombstones: Vec<TaskTombstone>,
}

impl AsyncTaskFile {
    fn list(&self) -> AsyncTaskList {
        AsyncTaskList {
            tasks: self.tasks.clone(),
        }
    }

    /// Drop every task whose id has a tombstone.
    fn apply_tombstones(&mut self) {
        if self.tombstones.is_empty() {
            return;
        }
        let deleted: HashSet<&str> = self.tombstones.iter().map(|t| t.task_id.as_str()).collect();
        self.tasks.retain(|t| !deleted.contains(t.task_id.as_str()));
    }

    /// Record that `task_id` was removed; an existing tombstone only moves its
    /// timestamp forward.
    fn record_tombstone(&mut self, task_id: &str) {
        let now = chrono::Utc::now().to_rfc3339();
        match self.tombstones.iter_mut().find(|t| t.task_id == task_id) {
            Some(existing) => existing.deleted_at = now,
            None => self.tombstones.push(TaskTombstone {
                task_id: task_id.to_string(),
                deleted_at: now,
            }),
        }
    }

    /// Forget tombstones older than [`ASYNC_TASK_TOMBSTONE_TTL_HOURS`].
    fn prune_tombstones(&mut self) {
        let cutoff = chrono::Utc::now() - chrono::Duration::hours(ASYNC_TASK_TOMBSTONE_TTL_HOURS);
        self.tombstones.retain(|tombstone| {
            // An unparseable timestamp is kept: dropping it would resurrect the
            // task it protects.
            parse_timestamp(&tombstone.deleted_at).map_or(true, |at| at > cutoff)
        });
    }
}

/// File name for async task persistence.
const ASYNC_TASKS_FILE: &str = "async-tasks.json";

fn async_tasks_path(state_dir: Option<&std::path::Path>) -> std::path::PathBuf {
    let base = state_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(resolve_default_state_dir);
    base.join(ASYNC_TASKS_FILE)
}

/// Load the persisted async task list.
///
/// With the implicit default dir the store can live in two places (see
/// [`AsyncTasksStore`]); both copies are read and merged by task id, so a store
/// that was relocated while the default dir was read-only is still visible and
/// a store that moved back does not hide the tasks written in the meantime.
pub fn read_async_tasks(state_dir: Option<&std::path::Path>) -> AsyncTaskList {
    let primary = read_async_tasks_at(&async_tasks_path(state_dir)).ok();
    if !is_implicit_default_dir(state_dir) {
        return primary.map(AsyncTaskFile::into_list).unwrap_or_default();
    }
    let fallback = read_async_tasks_at(&fallback_state_dir().join(ASYNC_TASKS_FILE)).ok();
    match (primary, fallback) {
        (Some(primary), Some(fallback)) => merge_task_files(&primary, &fallback).into_list(),
        (Some(primary), None) => primary.into_list(),
        (None, Some(fallback)) => fallback.into_list(),
        (None, None) => AsyncTaskList::default(),
    }
}

fn read_async_tasks_at(path: &Path) -> std::io::Result<AsyncTaskFile> {
    let content = std::fs::read_to_string(path)?;
    Ok(serde_json::from_str(&content).unwrap_or_default())
}

impl AsyncTaskFile {
    /// The task list with its own tombstones applied.
    fn into_list(mut self) -> AsyncTaskList {
        self.apply_tombstones();
        AsyncTaskList { tasks: self.tasks }
    }
}

/// Merge two on-disk copies: union of tasks, union of tombstones, then drop every
/// task either copy has tombstoned.
fn merge_task_files(preferred: &AsyncTaskFile, other: &AsyncTaskFile) -> AsyncTaskFile {
    let mut tasks = merge_async_tasks(&preferred.list(), &other.list()).tasks;

    let mut deleted_at_by_id: HashMap<&str, &str> = HashMap::new();
    for tombstone in preferred.tombstones.iter().chain(other.tombstones.iter()) {
        deleted_at_by_id
            .entry(tombstone.task_id.as_str())
            .and_modify(|at| {
                if tombstone.deleted_at.as_str() > *at {
                    *at = tombstone.deleted_at.as_str();
                }
            })
            .or_insert(tombstone.deleted_at.as_str());
    }
    let mut tombstones: Vec<TaskTombstone> = deleted_at_by_id
        .into_iter()
        .map(|(task_id, deleted_at)| TaskTombstone {
            task_id: task_id.to_string(),
            deleted_at: deleted_at.to_string(),
        })
        .collect();
    tombstones.sort_by(|a, b| a.task_id.cmp(&b.task_id));

    let deleted: HashSet<&str> = tombstones.iter().map(|t| t.task_id.as_str()).collect();
    tasks.retain(|t| !deleted.contains(t.task_id.as_str()));

    let mut merged = AsyncTaskFile { tasks, tombstones };
    merged.prune_tombstones();
    merged
}

/// Union two copies of the store by task id.
///
/// `preferred` is the copy of the directory this cycle writes to; on a conflict
/// its record wins unless the other copy has advanced the task further (see
/// [`merge_task_entries`]).  An entry that only exists in `other` is kept: a
/// store relocated while the default dir was read-only must not lose what was
/// written before the move, and a default dir that became writable again must
/// absorb the relocated copy instead of ignoring it.
fn merge_async_tasks(preferred: &AsyncTaskList, other: &AsyncTaskList) -> AsyncTaskList {
    if other.tasks.is_empty() {
        return preferred.clone();
    }
    if preferred.tasks.is_empty() {
        return other.clone();
    }

    let mut by_id: HashMap<String, AsyncTaskEntry> = other
        .tasks
        .iter()
        .map(|t| (t.task_id.clone(), t.clone()))
        .collect();
    for entry in &preferred.tasks {
        let merged = match by_id.get(&entry.task_id) {
            Some(existing) => merge_task_entries(entry, existing),
            None => entry.clone(),
        };
        by_id.insert(entry.task_id.clone(), merged);
    }

    let mut tasks: Vec<AsyncTaskEntry> = by_id.into_values().collect();
    // Deterministic, chronological order: the two copies were written at
    // different times, so file order cannot be trusted after a merge.
    tasks.sort_by(|a, b| {
        a.submitted_at
            .cmp(&b.submitted_at)
            .then_with(|| a.task_id.cmp(&b.task_id))
    });
    AsyncTaskList { tasks }
}

/// Pick the fresher of two records of the same task.
///
/// The lifecycle label only moves forward (queued → processing → terminal), so
/// the higher rank wins regardless of which copy it came from; a terminal copy
/// donates its completion timestamp.  Every other field comes from `preferred`.
fn merge_task_entries(
    preferred: &AsyncTaskEntry,
    other: &AsyncTaskEntry,
) -> AsyncTaskEntry {
    let (winner, loser) = if async_status_rank(&other.last_status)
        > async_status_rank(&preferred.last_status)
    {
        (other, preferred)
    } else {
        (preferred, other)
    };
    let mut merged = winner.clone();
    if merged.completed_at.is_none() {
        merged.completed_at = loser.completed_at.clone();
    }
    if merged.started_at.is_none() {
        merged.started_at = loser.started_at.clone();
    }
    if merged.duration_ms.is_none() {
        merged.duration_ms = loser.duration_ms;
    }
    if merged.batch_id.is_none() {
        merged.batch_id = loser.batch_id.clone();
    }
    merged
}

fn write_task_file(file: &AsyncTaskFile, path: &Path) -> std::io::Result<()> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let content = serde_json::to_string_pretty(file)?;
    atomic_write(path, content.as_bytes())
}

/// Lock file serialising read-modify-write access to `async-tasks.json`.
const ASYNC_TASKS_LOCK_FILE: &str = "async-tasks.lock";

/// How long a writer waits for the lock before giving up.
const ASYNC_TASKS_LOCK_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(10);

/// Age after which an abandoned lock file is reclaimed.  A holder only keeps it
/// for a read + write of a small JSON file, so anything this old was left by a
/// process that died (Ctrl-C, crash) and must not wedge every later command.
const ASYNC_TASKS_LOCK_STALE_AGE: std::time::Duration = std::time::Duration::from_secs(30);

/// Cross-process guard for the tracked-task store.
///
/// `async-tasks.json` is mutated by read-modify-write from several CLI
/// processes at once: `swarm submit` appends one entry per URL while a caller
/// polls `swarm list`, which rewrites the whole file after refreshing statuses.
/// Without mutual exclusion the poll replaced the newer file with its stale
/// snapshot, so submitted tasks were silently forgotten — a 160-seed batch
/// tracked 157 tasks, all of them "completed", and nothing anywhere reported an
/// error (issue #679).
struct AsyncTasksGuard {
    path: PathBuf,
}

impl AsyncTasksGuard {
    /// Take the lock in `dir`, or report that the directory cannot hold the store.
    ///
    /// `Ok(None)` means the directory refuses file creation outright — a
    /// read-only or protected state dir — which is not contention. Waiting ten
    /// seconds for a lock that can never be created there is what turned an
    /// unwritable home directory into a stall on every tracked task; the caller
    /// relocates to the fallback directory instead of writing there.
    fn acquire_in(dir: &Path) -> std::io::Result<Option<Self>> {
        let path = dir.join(ASYNC_TASKS_LOCK_FILE);
        if fs::create_dir_all(dir).is_err() {
            return Ok(None);
        }
        let deadline = std::time::Instant::now() + ASYNC_TASKS_LOCK_TIMEOUT;
        // Whether this directory accepts *any* new file.  Probed only when
        // `create_new` fails in a way that could also mean "not writable", and
        // remembered for the rest of this call.
        let mut accepts_files: Option<bool> = None;
        loop {
            // `create_new` is atomic on every supported platform (O_EXCL on
            // Unix, CREATE_NEW on Windows), so exactly one contender wins.
            let last_error = match fs::OpenOptions::new().write(true).create_new(true).open(&path) {
                Ok(mut file) => {
                    use std::io::Write;
                    let _ = write!(file, "{}", std::process::id());
                    return Ok(Some(Self { path }));
                }
                Err(e) => e,
            };
            // `AlreadyExists` is the normal "someone else holds it" answer.  On
            // Windows a lock file its holder has just removed lingers briefly in
            // a delete-pending state, and opening that name reports
            // `PermissionDenied`; both mean "try again in a moment".
            let ambiguous = matches!(
                last_error.kind(),
                std::io::ErrorKind::PermissionDenied | std::io::ErrorKind::NotFound
            );
            if last_error.kind() != std::io::ErrorKind::AlreadyExists && !ambiguous {
                return Err(last_error);
            }
            if ambiguous {
                let writable = *accepts_files.get_or_insert_with(|| dir_accepts_files(dir));
                if !writable {
                    return Ok(None);
                }
            }
            let stale = fs::metadata(&path)
                .and_then(|m| m.modified())
                .ok()
                .and_then(|t| t.elapsed().ok())
                .is_some_and(|age| age >= ASYNC_TASKS_LOCK_STALE_AGE);
            if stale {
                let _ = fs::remove_file(&path);
                continue;
            }
            if std::time::Instant::now() >= deadline {
                return Err(std::io::Error::new(
                    std::io::ErrorKind::TimedOut,
                    format!(
                        "Timed out waiting for the tracked-task lock {} ({})",
                        path.display(),
                        last_error
                    ),
                ));
            }
            std::thread::sleep(std::time::Duration::from_millis(5));
        }
    }
}

/// Whether `dir` accepts a brand-new file with a unique name.
///
/// Distinguishes "the lock name is busy" (Windows delete-pending) from "this
/// directory is not writable at all", which must not be retried.
fn dir_accepts_files(dir: &Path) -> bool {
    let probe = dir.join(format!(
        "{}.{}.probe",
        ASYNC_TASKS_LOCK_FILE,
        std::process::id()
    ));
    match fs::OpenOptions::new().write(true).create_new(true).open(&probe) {
        Ok(_) => {
            let _ = fs::remove_file(&probe);
            true
        }
        Err(_) => false,
    }
}

impl Drop for AsyncTasksGuard {
    fn drop(&mut self) {
        // Only remove the lock we still own.  If this holder stalled long enough
        // to be reclaimed as stale, another process owns the file by now and
        // deleting it would let a third writer in alongside that one.
        let ours = fs::read_to_string(&self.path)
            .map(|content| content.trim() == std::process::id().to_string())
            .unwrap_or(false);
        if ours {
            let _ = fs::remove_file(&self.path);
        }
    }
}

/// The directory a read-modify-write cycle actually operates in.
///
/// The store has two possible homes: the configured state dir and the fallback
/// dir used when the configured one is not writable. The lock has to live in the
/// same directory as the file it guards, and the read has to look at both, or a
/// relocated store reads as empty and gets overwritten with just the new entry.
struct AsyncTasksStore {
    dir: PathBuf,
    _guard: AsyncTasksGuard,
}

impl AsyncTasksStore {
    fn acquire(state_dir: Option<&Path>) -> std::io::Result<Self> {
        let primary_dir = async_tasks_path(state_dir)
            .parent()
            .map(Path::to_path_buf)
            .unwrap_or_else(resolve_default_state_dir);
        if let Some(guard) = AsyncTasksGuard::acquire_in(&primary_dir)? {
            return Ok(Self {
                dir: primary_dir,
                _guard: guard,
            });
        }
        if !is_implicit_default_dir(state_dir) {
            return Err(std::io::Error::new(
                std::io::ErrorKind::PermissionDenied,
                format!(
                    "Cannot write the tracked-task store in {}",
                    primary_dir.display()
                ),
            ));
        }
        Self::relocated(&primary_dir, &fallback_state_dir())
    }

    /// Open the store in `fallback_dir`, which is what `primary_dir`'s refusal
    /// means when the configured dir is only the implicit default.
    ///
    /// Split out from [`Self::acquire`] so the mechanics of a relocation — the
    /// lock, the read and the write all happening in the directory that can
    /// actually hold them — are testable without an unwritable home directory.
    fn relocated(primary_dir: &Path, fallback_dir: &Path) -> std::io::Result<Self> {
        let guard = AsyncTasksGuard::acquire_in(fallback_dir)?.ok_or_else(|| {
            std::io::Error::new(
                std::io::ErrorKind::PermissionDenied,
                format!(
                    "Cannot write the tracked-task store in {} or {}",
                    primary_dir.display(),
                    fallback_dir.display()
                ),
            )
        })?;
        Ok(Self {
            dir: fallback_dir.to_path_buf(),
            _guard: guard,
        })
    }

    /// The file this cycle writes: always inside the locked directory.
    fn file(&self) -> PathBuf {
        self.dir.join(ASYNC_TASKS_FILE)
    }

    /// Read the union of both copies, with this cycle's directory preferred.
    ///
    /// A read failure is an error (not an empty list): writing the result back
    /// would erase every tracked task.
    fn read(&self, state_dir: Option<&Path>) -> std::io::Result<AsyncTaskFile> {
        let local = match read_async_tasks_at(&self.file()) {
            Ok(file) => Some(file),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => None,
            Err(e) => return Err(e),
        };
        let canonical = async_tasks_path(state_dir);
        let other = if canonical == self.file() {
            None
        } else {
            match read_async_tasks_at(&canonical) {
                Ok(file) => Some(file),
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => None,
                Err(e) => {
                    // The other copy exists but cannot be read.  With nothing of
                    // our own, writing would replace it with an empty list.
                    if local.is_none() {
                        return Err(e);
                    }
                    None
                }
            }
        };
        Ok(match (local, other) {
            (Some(local), Some(other)) => merge_task_files(&local, &other),
            (Some(file), None) | (None, Some(file)) => {
                let mut file = file;
                file.apply_tombstones();
                file
            }
            (None, None) => AsyncTaskFile::default(),
        })
    }

    /// Write the whole union to this cycle's directory, then keep the other copy
    /// in sync.
    ///
    /// The second write is best effort: when this cycle relocated because the
    /// configured dir is not writable, that write is expected to fail.  When it
    /// succeeds it is what lets a deletion stick instead of being resurrected by
    /// a later merge of a stale copy; the tombstones written alongside are the
    /// second line of defence for when it cannot.
    fn write(&self, file: &AsyncTaskFile, state_dir: Option<&Path>) -> std::io::Result<()> {
        write_task_file(file, &self.file())?;
        let canonical = async_tasks_path(state_dir);
        if canonical != self.file() {
            let _ = write_task_file(file, &canonical);
        }
        Ok(())
    }
}

/// Mutate the tracked-task store under the cross-process lock.
///
/// Every read-modify-write caller must go through this: reading the file,
/// changing it and writing it back outside the lock is what let one CLI process
/// overwrite another's freshly appended tasks.
pub fn update_async_tasks<F>(state_dir: Option<&Path>, mutate: F) -> std::io::Result<()>
where
    F: FnOnce(&mut AsyncTaskList),
{
    let store = AsyncTasksStore::acquire(state_dir)?;
    let mut file = store.read(state_dir)?;
    let before: Vec<String> = file.tasks.iter().map(|t| t.task_id.clone()).collect();
    let mut list = AsyncTaskList {
        tasks: std::mem::take(&mut file.tasks),
    };
    mutate(&mut list);
    file.tasks = list.tasks;
    // Remember what the caller removed, so the other copy of the store cannot
    // bring it back when the two copies are merged.
    let live: HashSet<String> = file.tasks.iter().map(|t| t.task_id.clone()).collect();
    let gone: Vec<String> = before.into_iter().filter(|id| !live.contains(id)).collect();
    for id in gone {
        file.record_tombstone(&id);
    }
    file.prune_tombstones();
    store.write(&file, state_dir)
}

/// Rank a lifecycle label so a stale snapshot cannot move a task backwards.
fn async_status_rank(status: &str) -> u8 {
    if status.is_empty() {
        0
    } else if is_terminal_async_status(status) {
        3
    } else if status == "processing" {
        2
    } else {
        1
    }
}

/// Persist status refreshes from `snapshot` without replacing the file.
///
/// `snapshot` was read before a long round of per-task status queries, so it
/// predates anything another process appended while those queries ran.  The
/// file on disk therefore stays authoritative for membership; only the fields
/// these refresh loops observe are copied across, keyed by task id, and a status
/// never moves backwards (a slow poll must not downgrade `completed` back to
/// `processing`).
///
/// `prune` decides which entries the caller wants removed (expired history,
/// tasks the backend no longer knows, an explicit `--clear`); it is evaluated
/// against the on-disk entries, so an entry appended after the snapshot is
/// never dropped by a predicate that has not seen it.
///
/// Returns the number of entries removed.
pub fn persist_async_task_refresh_with<F>(
    snapshot: &AsyncTaskList,
    prune: F,
    state_dir: Option<&Path>,
) -> std::io::Result<usize>
where
    F: Fn(&AsyncTaskEntry) -> bool,
{
    let store = AsyncTasksStore::acquire(state_dir)?;
    let mut file = store.read(state_dir)?;
    let before_ids: Vec<String> = file.tasks.iter().map(|t| t.task_id.clone()).collect();
    let refreshed: HashMap<&str, &AsyncTaskEntry> = snapshot
        .tasks
        .iter()
        .map(|t| (t.task_id.as_str(), t))
        .collect();

    for entry in file.tasks.iter_mut() {
        let Some(fresh) = refreshed.get(entry.task_id.as_str()) else {
            continue;
        };
        if async_status_rank(&fresh.last_status) >= async_status_rank(&entry.last_status) {
            entry.last_status = fresh.last_status.clone();
        }
        // Keep the first completion timestamp, like the refresh loops do.
        if entry.completed_at.is_none() {
            entry.completed_at = fresh.completed_at.clone();
        }
        if fresh.started_at.is_some() {
            entry.started_at = fresh.started_at.clone();
        }
        if fresh.duration_ms.is_some() {
            entry.duration_ms = fresh.duration_ms;
        }
        if fresh.batch_id.is_some() {
            entry.batch_id = fresh.batch_id.clone();
        }
    }

    let before = file.tasks.len();
    file.tasks.retain(|t| !prune(t));
    let removed = before - file.tasks.len();
    if removed > 0 {
        // A pruned entry must stay pruned after the two copies are merged.
        let live: HashSet<String> = file.tasks.iter().map(|t| t.task_id.clone()).collect();
        let gone: Vec<String> = before_ids.into_iter().filter(|id| !live.contains(id)).collect();
        for id in gone {
            file.record_tombstone(&id);
        }
    }
    file.prune_tombstones();
    store.write(&file, state_dir)?;
    Ok(removed)
}

/// Persist status refreshes only (no pruning); see [`persist_async_task_refresh_with`].
pub fn persist_async_task_refresh(
    snapshot: &AsyncTaskList,
    state_dir: Option<&Path>,
) -> std::io::Result<()> {
    persist_async_task_refresh_with(snapshot, |_| false, state_dir).map(|_| ())
}

/// One task to register in the local task registry.
#[derive(Debug, Clone)]
pub struct AsyncTaskRegistration {
    pub task_id: String,
    pub command: String,
    pub description: String,
    pub batch_id: Option<String>,
}

/// Add a task to the tracked list and persist.
pub fn track_async_task(
    task_id: &str,
    command: &str,
    description: &str,
    state_dir: Option<&std::path::Path>,
) -> std::io::Result<()> {
    track_async_task_in_batch(task_id, command, description, None, state_dir)
}

/// Register a whole submission batch in one read-modify-write pass.
///
/// [`track_async_task_in_batch`] takes the cross-process lock, parses the registry and rewrites the
/// file, so calling it once per URL costs O(already-tracked tasks) per URL. On a 160-URL swarm wave
/// that paced submissions at ~326 ms each (`createdTime` inter-arrival p50) and capped the batch at
/// ~12 pages in flight whatever shape the session declared; registering the batch once removes the
/// pacing. Every task of the batch shares one `submittedAt` stamp because it is one pass.
pub fn track_async_tasks_in_batch(
    registrations: impl IntoIterator<Item = AsyncTaskRegistration>,
    state_dir: Option<&std::path::Path>,
) -> std::io::Result<()> {
    let submitted_at = chrono::Utc::now().to_rfc3339();
    let entries: Vec<AsyncTaskEntry> = registrations
        .into_iter()
        .map(|r| AsyncTaskEntry {
            task_id: r.task_id,
            command: r.command,
            description: r.description,
            submitted_at: submitted_at.clone(),
            batch_id: r.batch_id,
            ..Default::default()
        })
        .collect();
    if entries.is_empty() {
        return Ok(());
    }
    update_async_tasks(state_dir, |list| list.tasks.extend(entries))
}

/// Add a task to the tracked list, tagging it with the batch it belongs to.
pub fn track_async_task_in_batch(
    task_id: &str,
    command: &str,
    description: &str,
    batch_id: Option<&str>,
    state_dir: Option<&std::path::Path>,
) -> std::io::Result<()> {
    track_async_tasks_in_batch(
        [AsyncTaskRegistration {
            task_id: task_id.to_string(),
            command: command.to_string(),
            description: description.to_string(),
            batch_id: batch_id.map(|s| s.to_string()),
        }],
        state_dir,
    )
}

/// Remove completed/failed/cancelled tasks from the tracked list.
#[allow(dead_code)]
pub fn prune_async_tasks(state_dir: Option<&std::path::Path>) -> std::io::Result<usize> {
    let mut removed = 0;
    update_async_tasks(state_dir, |list| {
        let before = list.tasks.len();
        list.tasks.retain(|entry| {
            let s = entry.last_status.as_str();
            if s.is_empty() {
                return true; // keep — not yet polled
            }
            // Standard lifecycle labels from friendly_agent_status / friendly_crawl_status,
            // including the shared envelope's `cancelled` terminal state.
            !is_terminal_async_status(s)
        });
        removed = before - list.tasks.len();
    })?;
    Ok(removed)
}

/// Whether a local task label means the task can no longer change state.
///
/// Every lifecycle consumer (`prune`, `completed_at`, `agent list --clear`) shares
/// this predicate: `cancelled` is terminal in the shared task envelope
/// (`TaskEnvelopes.TERMINAL_STATUSES`), so treating it as in-flight kept cancelled
/// work in the list forever.
pub fn is_terminal_async_status(status: &str) -> bool {
    status == "completed" || status == "cancelled" || status.starts_with("failed")
}

/// Update the last_status field for a tracked async task.
/// When `completed_at` is provided, it also sets the completion timestamp.
pub fn update_async_task_status(
    task_id: &str,
    status: &str,
    state_dir: Option<&std::path::Path>,
) -> std::io::Result<()> {
    update_async_tasks(state_dir, |list| {
        if let Some(entry) = list.tasks.iter_mut().find(|t| t.task_id == task_id) {
            entry.last_status = status.to_string();
            // Set completed_at when transitioning to a terminal state, but only
            // if it hasn't been set yet (keep the first completion timestamp).
            if is_terminal_async_status(status) && entry.completed_at.is_none() {
                entry.completed_at = Some(chrono::Utc::now().to_rfc3339());
            }
        }
    })
}

/// Format a list of tracked async tasks for CLI display.
///
/// Tasks are sorted by `submitted_at` descending (latest first).
/// When `limit` is Some, only that many entries are shown (after offset),
/// and a hint is appended if more entries exist.
pub fn format_async_task_list(
    list: &AsyncTaskList,
    limit: Option<usize>,
    offset: Option<usize>,
) -> String {
    format_async_task_list_opts(list, limit, offset, true)
}

/// Variant of [format_async_task_list] that controls whether the first line
/// carries its own task count. When a status-distribution summary (which
/// already states the total) is printed above the table, pass
/// `include_count = false` so the count is not rendered twice; the header
/// then shows pagination only.
pub fn format_async_task_list_opts(
    list: &AsyncTaskList,
    limit: Option<usize>,
    offset: Option<usize>,
    include_count: bool,
) -> String {
    if list.tasks.is_empty() {
        return "No tracked async tasks.".to_string();
    }

    let total = list.tasks.len();

    // Sort by submitted_at descending (latest first)
    let mut sorted: Vec<&AsyncTaskEntry> = list.tasks.iter().collect();
    sorted.sort_by(|a, b| b.submitted_at.cmp(&a.submitted_at));

    let offset = offset.unwrap_or(0);
    let limit = limit.unwrap_or(usize::MAX);
    let page: Vec<&&AsyncTaskEntry> = sorted.iter().skip(offset).take(limit).collect();

    let mut out = Vec::new();
    let showing = (offset + page.len()).min(total);
    let from = if total > 0 { offset + 1 } else { 0 };
    let paginated = limit < total || offset > 0;
    if include_count {
        out.push(format!(
            "{} tracked task(s) (showing {}-{}):\n",
            total, from, showing
        ));
    } else {
        // The count lives in the "Status: N total, …" summary printed above;
        // this header carries pagination only to avoid double-counting.
        let header = if paginated {
            format!("Showing {}-{} of {} tracked task(s):\n", from, showing, total)
        } else {
            "Tracked tasks:\n".to_string()
        };
        out.push(header);
    }

    // Column widths (capped for readability)
    let id_w = page
        .iter()
        .map(|t| t.task_id.chars().count())
        .max()
        .unwrap_or(8)
        .max(8)
        .min(36);
    let cmd_w = page
        .iter()
        .map(|t| t.command.len())
        .max()
        .unwrap_or(7)
        .max(7);
    let desc_w = page
        .iter()
        .map(|t| t.description.chars().count())
        .max()
        .unwrap_or(11)
        .min(40);
    let desc_w = desc_w.max(11);
    let status_w = page
        .iter()
        .map(|t| {
            if t.last_status.is_empty() {
                6 // "queued"
            } else {
                t.last_status.len()
            }
        })
        .max()
        .unwrap_or(6)
        .max(6);
    let time_w = 19; // "2026-07-22 15:04:05"
    let dur_w = page
        .iter()
        .map(|t| task_duration_ms(t).map(format_duration_ms).map(|s| s.len()).unwrap_or(1))
        .max()
        .unwrap_or(8)
        .max(8);
    let elapsed_w = page
        .iter()
        .map(|t| task_elapsed_ms(t).map(format_duration_ms).map(|s| s.len()).unwrap_or(1))
        .max()
        .unwrap_or(7)
        .max(7);

    out.push(format!(
        "  {:<id_w$}  {:<cmd_w$}  {:<desc_w$}  {:<time_w$}  {:<time_w$}  {:<dur_w$}  {:<elapsed_w$}  {:<status_w$}",
        "TASK ID", "COMMAND", "DESCRIPTION", "STARTED", "FINISHED", "DURATION", "ELAPSED", "STATUS",
        id_w = id_w,
        cmd_w = cmd_w,
        desc_w = desc_w,
        time_w = time_w,
        dur_w = dur_w,
        elapsed_w = elapsed_w,
        status_w = status_w,
    ));
    out.push(format!(
        "  {:-<id_w$}  {:-<cmd_w$}  {:-<desc_w$}  {:-<time_w$}  {:-<time_w$}  {:-<dur_w$}  {:-<elapsed_w$}  {:-<status_w$}",
        "", "", "", "", "", "", "", "",
        id_w = id_w,
        cmd_w = cmd_w,
        desc_w = desc_w,
        time_w = time_w,
        dur_w = dur_w,
        elapsed_w = elapsed_w,
        status_w = status_w,
    ));

    for entry in &page {
        // Collapse whitespace and replace newlines so the description stays on
        // one line and doesn't break table formatting.  Agent task descriptions
        // can contain embedded \n from multi-line user input.
        let mut desc = entry
            .description
            .split_whitespace()
            .collect::<Vec<_>>()
            .join(" ");
        if desc.chars().count() > desc_w {
            desc = truncate_display(&desc, desc_w);
        };
        let status = if entry.last_status.is_empty() {
            // Share summarize_async_tasks' lifecycle vocabulary — an
            // unpolled task is "queued", never a fifth label ("pending").
            "queued".to_string()
        } else {
            entry.last_status.clone()
        };
        // STARTED shows when the backend actually began the task; a task that is
        // still queued has no start time yet, so its submission time is shown
        // instead (that is the useful number while waiting).
        let started = format_timestamp_display(entry.started_at.as_deref().unwrap_or(&entry.submitted_at));
        let finished = entry
            .completed_at
            .as_ref()
            .map(|s| format_timestamp_display(s))
            .unwrap_or_else(|| "-".to_string());
        let duration = task_duration_ms(entry)
            .map(format_duration_ms)
            .unwrap_or_else(|| "-".to_string());
        // ELAPSED is submission → completion: the time-to-result the backend's
        // DURATION window misses while it stamps `startedAt` at completion.
        let elapsed = task_elapsed_ms(entry)
            .map(format_duration_ms)
            .unwrap_or_else(|| "-".to_string());
        // Rust's width specifier pads but never truncates, so an id longer than
        // id_w would print in full and shift every following column out of the
        // header grid. Cap the cell (ellipsis) — standard 36-char UUIDs fit.
        let id_cell = if entry.task_id.chars().count() > id_w {
            truncate_display(&entry.task_id, id_w)
        } else {
            entry.task_id.clone()
        };
        out.push(format!(
            "  {:<id_w$}  {:<cmd_w$}  {:<desc_w$}  {:<time_w$}  {:<time_w$}  {:<dur_w$}  {:<elapsed_w$}  {:<status_w$}",
            id_cell,
            entry.command,
            desc,
            started,
            finished,
            duration,
            elapsed,
            status,
            id_w = id_w,
            cmd_w = cmd_w,
            desc_w = desc_w,
            time_w = time_w,
            dur_w = dur_w,
            elapsed_w = elapsed_w,
            status_w = status_w,
        ));
    }

    if paginated {
        let remaining = total.saturating_sub(showing);
        if remaining > 0 {
            out.push(format!(
                "\n  ... {} more task(s). Use --offset {} to see the next page.",
                remaining, showing
            ));
        }
    } else if total > 20 {
        out.push("\n  Hint: Use --limit N to paginate large lists.".to_string());
    }

    out.join("\n")
}

/// Summarize the status distribution of a list of async tasks.
///
/// Uses the standard lifecycle labels (queued, processing, completed, failed)
/// that are now shared across agent, crawl, and swarm.
pub fn summarize_async_tasks(tasks: &[AsyncTaskEntry]) -> String {
    let total = tasks.len();
    if total == 0 {
        return String::new();
    }

    let mut queued = 0usize;
    let mut processing = 0usize;
    let mut completed = 0usize;
    let mut failed = 0usize;
    let mut other = 0usize;

    for t in tasks {
        match t.last_status.as_str() {
            "" => queued += 1, // empty = not yet checked
            "queued" => queued += 1,
            "processing" => processing += 1,
            "completed" => completed += 1,
            s if s.starts_with("failed") => failed += 1,
            _ => other += 1,
        }
    }

    let mut parts = Vec::new();
    parts.push(format!("{} total", total));
    if completed > 0 {
        parts.push(format!("{} completed", completed));
    }
    if failed > 0 {
        parts.push(format!("{} failed", failed));
    }
    if processing > 0 {
        parts.push(format!("{} processing", processing));
    }
    if queued > 0 {
        parts.push(format!("{} queued", queued));
    }
    if other > 0 {
        parts.push(format!("{} other", other));
    }
    format!("Status: {}", parts.join(", "))
}

/// Format an ISO-8601 timestamp for display as local time "YYYY-MM-DD HH:MM:SS".
///
/// Timestamps are stored in UTC. They are converted to the system's local
/// timezone for display.
pub fn format_timestamp_display(iso: &str) -> String {
    chrono::DateTime::parse_from_rfc3339(iso)
        .or_else(|_| chrono::DateTime::parse_from_rfc3339(&format!("{}Z", iso)))
        .map(|dt| {
            dt.with_timezone(&chrono::Local)
                .format("%Y-%m-%d %H:%M:%S")
                .to_string()
        })
        .unwrap_or_else(|_| iso.chars().take(19).collect())
}

/// Convert epoch milliseconds to local display format "YYYY-MM-DD HH:MM:SS".
///
/// Returns `"-"` if the value is 0 or invalid.
pub fn epoch_millis_to_display(millis: i64) -> String {
    if millis <= 0 {
        return "-".to_string();
    }
    let secs = millis / 1000;
    let nanos = ((millis % 1000) * 1_000_000) as u32;
    chrono::DateTime::from_timestamp(secs, nanos)
        .map(|dt| {
            dt.with_timezone(&chrono::Local)
                .format("%Y-%m-%d %H:%M:%S")
                .to_string()
        })
        .unwrap_or_else(|| "-".to_string())
}

/// Convert a CLI element ref into the selector format expected by Browser4.
///
/// Supported forms:
/// - `e15`       → `backend:15`
/// - `backend:15` → `backend:15` (pass-through)
/// - CSS/XPath selectors are passed through unchanged
///
/// The pattern is compiled once (see [`ref_pattern`]): this function is the
/// deepest frame of every ref-bearing tool call, and recompiling the regex on
/// each call was the stack cost that pushed `click` over the 1 MB main-thread
/// stack reserve of a Windows debug build
/// (`docs-dev/cli-e2e-test-coverage-analysis.md`, "click aborts the CLI on Windows").
pub fn resolve_ref(raw_ref: &str) -> String {
    let trimmed = raw_ref.trim();
    if let Some(caps) = ref_pattern().captures(trimmed) {
        return format!("backend:{}", &caps[1]);
    }
    trimmed.to_string()
}

/// The `e<digits>` element-ref pattern, compiled once for the process.
fn ref_pattern() -> &'static regex::Regex {
    static REF_PATTERN: OnceLock<regex::Regex> = OnceLock::new();
    REF_PATTERN.get_or_init(|| {
        regex::Regex::new(r"(?i)^e(\d+)$").expect("the element-ref pattern is a valid regex")
    })
}

// ---------------------------------------------------------------------------
// Table formatting utility
// ---------------------------------------------------------------------------

/// A table renderer that auto-sizes columns from header and row content.
///
/// # Example
///
/// ```ignore
/// let table = Table::new(&["Name", "Status", "URL"])
///     .min_widths(&[4, 6, 3])
///     .max_widths(&[30, 8, 80])
///     .truncate(true)
///     .add_rows(&rows);
/// println!("{}", table.render());
/// ```
pub struct Table {
    headers: Vec<String>,
    rows: Vec<Vec<String>>,
    min_widths: Vec<usize>,
    /// Per-column maximum widths; a value of `0` means no cap.
    max_widths: Vec<usize>,
    truncate: bool,
}

impl Table {
    /// Create a new table with the given headers.
    /// Column widths will be at least as wide as each header.
    pub fn new(headers: &[&str]) -> Self {
        let n = headers.len();
        Self {
            headers: headers.iter().map(|h| h.to_string()).collect(),
            rows: Vec::new(),
            min_widths: vec![0; n],
            max_widths: vec![0; n],
            truncate: false,
        }
    }

    /// Set minimum column widths.
    ///
    /// If the slice is shorter than the number of columns, remaining columns
    /// keep their current minimum (0, meaning header length is the floor).
    pub fn min_widths(mut self, widths: &[usize]) -> Self {
        for (i, &w) in widths.iter().enumerate() {
            if i < self.min_widths.len() {
                self.min_widths[i] = w;
            }
        }
        self
    }

    /// Set maximum column widths.
    ///
    /// A value of `0` means no cap. If the slice is shorter than the number
    /// of columns, remaining columns keep their current maximum.
    pub fn max_widths(mut self, widths: &[usize]) -> Self {
        for (i, &w) in widths.iter().enumerate() {
            if i < self.max_widths.len() {
                self.max_widths[i] = w;
            }
        }
        self
    }

    /// Enable or disable truncation of cell values that exceed their
    /// computed column width (default: `false`).
    ///
    /// When enabled, overflowing cell values are cut to `width - 1` chars
    /// and a `…` (U+2026) suffix is appended.
    pub fn truncate(mut self, truncate: bool) -> Self {
        self.truncate = truncate;
        self
    }

    /// Add a single data row. The row must have the same number of cells as
    /// there are headers; extra cells are ignored, missing cells are empty.
    pub fn add_row(mut self, row: &[String]) -> Self {
        let mut cells = row.to_vec();
        cells.resize(self.headers.len(), String::new());
        cells.truncate(self.headers.len());
        self.rows.push(cells);
        self
    }

    /// Add multiple data rows at once.
    pub fn add_rows(mut self, rows: &[Vec<String>]) -> Self {
        for row in rows {
            self = self.add_row(row);
        }
        self
    }

    /// Compute final column widths from headers and data, respecting
    /// min/max caps. Returns one width per column.
    fn compute_widths(&self) -> Vec<usize> {
        let n = self.headers.len();
        let mut widths: Vec<usize> = self.headers.iter().map(|h| h.chars().count()).collect();

        for row in &self.rows {
            for (i, cell) in row.iter().enumerate() {
                if i < n {
                    widths[i] = widths[i].max(cell.chars().count());
                }
            }
        }

        for i in 0..n {
            // Apply minimum
            let min_w = if i < self.min_widths.len() {
                self.min_widths[i]
            } else {
                0
            };
            widths[i] = widths[i].max(min_w);

            // Apply maximum (0 = no cap)
            let max_w = if i < self.max_widths.len() {
                self.max_widths[i]
            } else {
                0
            };
            if max_w > 0 {
                widths[i] = widths[i].min(max_w);
            }
        }

        widths
    }

    /// Render the table to a `String`.
    pub fn render(&self) -> String {
        let widths = self.compute_widths();
        let n = widths.len();
        if n == 0 {
            return String::new();
        }

        let (col_sep, dash_junction): (&str, &str) = (" | ", "-+-");

        let mut out = String::new();

        // Header row
        for (i, h) in self.headers.iter().enumerate() {
            if i > 0 {
                out.push_str(col_sep);
            }
            out.push_str(&format!("{:<width$}", h, width = widths[i]));
        }
        out.push('\n');

        // Separator row
        for i in 0..n {
            if i > 0 {
                out.push_str(dash_junction);
            }
            let dash: String = std::iter::repeat('-').take(widths[i]).collect();
            out.push_str(&dash);
        }
        out.push('\n');

        // Data rows
        for row in &self.rows {
            for (i, cell) in row.iter().enumerate() {
                if i >= n {
                    break;
                }
                if i > 0 {
                    out.push_str(col_sep);
                }
                let display = if self.truncate && cell.chars().count() > widths[i] && widths[i] > 1 {
                    truncate_display(cell, widths[i])
                } else {
                    cell.clone()
                };
                out.push_str(&format!("{:<width$}", display, width = widths[i]));
            }
            out.push('\n');
        }

        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use tempfile::TempDir;

    fn test_temp_dir() -> TempDir {
        let root = std::env::temp_dir()
            .join("browser4")
            .join("browser4-cli")
            .join("state-tests");
        fs::create_dir_all(&root).unwrap();
        tempfile::Builder::new()
            .prefix("state-")
            .tempdir_in(&root)
            .unwrap()
    }

    #[test]
    fn closed_session_notes_are_consumed_once() {
        // 133022#1: `close` leaves a note so the next `open -s <name>` can warn
        // that it starts a fresh profile; the note is taken once.
        let tmp = test_temp_dir();
        let dir = tmp.path();

        assert_eq!(take_closed_session_note_in(dir, "research"), None);

        remember_closed_session_in(dir, "research", "743ea2cf-1");
        let note = take_closed_session_note_in(dir, "research").expect("note is stored");
        assert_eq!(note.session_id, "743ea2cf-1");
        assert!(!note.closed_at.is_empty());

        // Consumed: the warning is not repeated on every later open.
        assert_eq!(take_closed_session_note_in(dir, "research"), None);
        // Another name is unaffected.
        remember_closed_session_in(dir, "other", "abc");
        assert_eq!(take_closed_session_note_in(dir, "research"), None);
        assert!(take_closed_session_note_in(dir, "other").is_some());
        // The note file never lands under `sessions/`, so `list` cannot mistake
        // it for a session record.
        assert!(dir.join("closed-sessions.json").is_file());
        assert!(!dir.join("sessions").join("closed-sessions.json").exists());
    }

    #[test]
    fn the_interactive_session_is_recorded_for_continue() {
        // `agent run -i --continue` resumes whatever the last interactive process
        // recorded — the conversation itself is the backend's, keyed by this id.
        let tmp = test_temp_dir();
        let dir = tmp.path();
        assert_eq!(read_interactive_session_in(dir), None);

        remember_interactive_session_in(dir, "interactive-abc123");
        let note = read_interactive_session_in(dir).expect("record is stored");
        assert_eq!(note.session_id, "interactive-abc123");
        assert!(
            chrono::DateTime::parse_from_rfc3339(&note.recorded_at).is_ok(),
            "the record carries a timestamp the age warning can read: {}",
            note.recorded_at
        );

        // The newest use wins: `/new` records its successor generation.
        remember_interactive_session_in(dir, "interactive-abc123-1");
        assert_eq!(
            read_interactive_session_in(dir).map(|note| note.session_id),
            Some("interactive-abc123-1".to_string())
        );
        // It sits next to `cli-state.json`, never under `sessions/`.
        assert!(dir.join("agent-interactive-session.json").is_file());
        assert!(!dir.join("sessions").join("agent-interactive-session.json").exists());
    }

    #[test]
    fn test_resolve_ref_e_notation() {
        assert_eq!(resolve_ref("e15"), "backend:15");
        assert_eq!(resolve_ref("E42"), "backend:42");
        assert_eq!(resolve_ref("  e7  "), "backend:7");
    }

    #[test]
    fn test_truncate_display_ascii() {
        assert_eq!(truncate_display("hello", 10), "hello");
        assert_eq!(truncate_display("hello world", 8), "hello w…");
    }

    #[test]
    fn test_truncate_display_cjk() {
        // CJK chars are 3 bytes each; byte-slicing these would panic.
        let s = "AI: 请用中文介绍李群的数学定义与几何意义";
        let out = truncate_display(s, 10);
        assert_eq!(out.chars().count(), 10);
        assert!(out.ends_with('…'));
        // No truncation needed
        assert_eq!(truncate_display("中文", 10), "中文");
    }

    #[test]
    fn test_truncate_display_edge() {
        assert_eq!(truncate_display("abcdef", 1), "…");
        assert_eq!(truncate_display("", 5), "");
    }

    #[test]
    fn test_format_async_task_list_cjk_no_panic() {
        let list = AsyncTaskList {
            tasks: vec![AsyncTaskEntry {
                task_id: "779c38e7-8a1a-4d41-9e0e-47e18f958834".to_string(),
                command: "agent".to_string(),
                description: "简述: 请用中文介绍李群的数学定义与几何意义，并给出两个应用实例，以及它们在物理学中的重要性".to_string(),
                submitted_at: "2026-10-04T15:00:00Z".to_string(),
                last_status: "completed".to_string(),
                completed_at: Some("2026-10-04T15:01:00Z".to_string()),
                batch_id: None,
                started_at: None,
                duration_ms: None,
            }],
        };
        let rendered = format_async_task_list(&list, None, None);
        assert!(rendered.contains('…'));
        assert!(rendered.contains("agent"));
    }

    #[test]
    fn test_resolve_ref_passthrough() {
        assert_eq!(resolve_ref("backend:15"), "backend:15");
        assert_eq!(resolve_ref(".my-class"), ".my-class");
        assert_eq!(resolve_ref("#some-id"), "#some-id");
    }

    #[test]
    fn test_resolve_ref_near_misses_are_passthrough() {
        // Only the exact `e<digits>` shape is a ref; anything else must reach the
        // backend untouched (a rewrite here would silently retarget the call).
        assert_eq!(resolve_ref("e"), "e");
        assert_eq!(resolve_ref("e5x"), "e5x");
        assert_eq!(resolve_ref("5e"), "5e");
        assert_eq!(resolve_ref("element"), "element");
        assert_eq!(resolve_ref("backend:e5"), "backend:e5");
        assert_eq!(resolve_ref("//div[@id='e5']"), "//div[@id='e5']");
    }

    #[test]
    fn test_resolve_ref_pattern_is_shared_and_stable() {
        // The pattern is compiled once (OnceLock); repeated calls must agree and
        // must not rebuild it — the per-call `Regex::new` used to be the deepest
        // stack consumer on the click path (Windows debug builds overflowed).
        let first = ref_pattern() as *const regex::Regex;
        assert_eq!(resolve_ref("e1"), "backend:1");
        assert_eq!(resolve_ref("e999999"), "backend:999999");
        assert_eq!(ref_pattern() as *const regex::Regex, first);
    }

    #[test]
    fn test_read_write_state() {
        let tmp = test_temp_dir();
        let state = CliState {
            session_id: Some("abc123".to_string()),
            base_url: "http://localhost:8182".to_string(),
            active_selector: None,
            session_name: None,
            last_mouse_position: Some(MousePosition { x: 120.0, y: 240.0 }),
            is_attached: false,
            ..Default::default()
        };
        write_state(&state, Some(tmp.path()), None).unwrap();
        let read = read_state(Some(tmp.path()), None);
        assert_eq!(read.session_id.as_deref(), Some("abc123"));
        assert_eq!(read.base_url, "http://localhost:8182");
        assert_eq!(
            read.last_mouse_position,
            Some(MousePosition { x: 120.0, y: 240.0 })
        );
    }

    #[test]
    fn test_read_state_missing_file() {
        let tmp = test_temp_dir();
        let state = read_state(Some(tmp.path()), None);
        // A missing state file yields the default endpoint.  Compare against
        // the default rather than a second hardcoded literal so the two can
        // never drift apart (see
        // test_default_base_url_uses_the_documented_production_port).
        assert_eq!(state.base_url, CliState::default().base_url);
        assert!(state.session_id.is_none());
    }

    #[test]
    fn test_effective_state_dir_reports_the_fallback() {
        // `is_implicit_default_dir` is false under an explicit override, so the
        // fallback is never in play and the assertions below do not apply.
        if std::env::var("BROWSER4_CLI_STATE_DIR").is_ok() {
            return;
        }

        let tmp = test_temp_dir();
        let (dir, anchor) = effective_state_dir_in(tmp.path());
        assert_eq!(dir, tmp.path());
        assert!(!anchor.is_fallback(), "a writable primary is not the fallback");
        assert_eq!(anchor, FallbackAnchor::None);

        let missing = tmp.path().join("does-not-exist");
        let (dir, anchor) = effective_state_dir_in(&missing);
        // The anchor is derived from the working directory (which a test cannot
        // change safely), so compare against the same resolution instead of a
        // hardcoded path.
        assert_eq!(dir, fallback_state_dir());
        assert!(anchor.is_fallback(), "an unusable primary resolves to the fallback");
    }

    /// Build `root/<rel...>` under a temp dir and return `root`.
    fn make_dirs(root: &Path, rel: &[&str]) {
        let mut dir = root.to_path_buf();
        for part in rel {
            dir = dir.join(part);
        }
        fs::create_dir_all(dir).unwrap();
    }

    #[test]
    fn test_fallback_anchor_keeps_a_checkout_stable_across_working_directories() {
        // The bug this fixes: `attach` in one directory and `eval` in another
        // used to resolve to two different `./.browser4-cli-state` directories,
        // and the second command answered "Session required" for a session the
        // first one had just reported as opened.
        let tmp = test_temp_dir();
        let root = tmp.path();
        fs::create_dir_all(root.join(CHECKOUT_MARKER)).unwrap();
        make_dirs(root, &["browser4-coding", "src"]);

        let at_root = resolve_fallback_dir_in(root);
        let in_subdir = resolve_fallback_dir_in(&root.join("browser4-coding").join("src"));

        assert_eq!(at_root.anchor, FallbackAnchor::Checkout);
        assert_eq!(in_subdir.anchor, FallbackAnchor::Checkout);
        assert_eq!(at_root.dir, in_subdir.dir);
        assert_eq!(
            in_subdir.dir,
            root.join(WORKSPACE_SCRATCH_DIR).join(WORKSPACE_CLI_STATE_DIR)
        );
        assert_eq!(in_subdir.dir, at_root.dir, "one workspace, one state dir");
    }

    #[test]
    fn test_fallback_anchor_prefers_the_agent_scratch_dir() {
        // The agent sandbox creates `<workspace>/.b4scratch`; anchoring on it
        // makes an un-injected CLI land in exactly the directory the Java side
        // injects (`.b4scratch/cli-state`), instead of a sibling copy.
        let tmp = test_temp_dir();
        let root = tmp.path();
        fs::create_dir_all(root.join(CHECKOUT_MARKER)).unwrap();
        make_dirs(root, &["workspace", WORKSPACE_SCRATCH_DIR, "tmp"]);
        make_dirs(root, &["workspace", "src"]);

        let resolved = resolve_fallback_dir_in(&root.join("workspace").join("src"));
        assert_eq!(resolved.anchor, FallbackAnchor::Scratch);
        assert_eq!(
            resolved.dir,
            root.join("workspace")
                .join(WORKSPACE_SCRATCH_DIR)
                .join(WORKSPACE_CLI_STATE_DIR)
        );
    }

    #[test]
    fn test_fallback_follows_a_pointer_file() {
        // The migrated-from directory keeps a pointer so a process started
        // there does not create a second state directory.
        let tmp = test_temp_dir();
        let root = tmp.path();
        let legacy = root.join(FALLBACK_STATE_DIR_NAME);
        fs::create_dir_all(&legacy).unwrap();
        let target = root.join("elsewhere").join("cli-state");
        fs::write(
            legacy.join(STATE_DIR_POINTER_FILE),
            target.display().to_string(),
        )
        .unwrap();

        let resolved = resolve_fallback_dir_in(root);
        assert_eq!(resolved.anchor, FallbackAnchor::Pointer);
        assert_eq!(resolved.dir, target);
        assert!(resolved.legacy.is_none(), "a followed pointer needs no migration");
    }

    #[test]
    fn test_fallback_reuses_a_parent_legacy_dir_outside_a_checkout() {
        let tmp = test_temp_dir();
        let root = tmp.path();
        let legacy = root.join(FALLBACK_STATE_DIR_NAME);
        fs::create_dir_all(&legacy).unwrap();
        make_dirs(root, &["sub", "deeper"]);

        let resolved = resolve_fallback_dir_in(&root.join("sub").join("deeper"));
        assert_eq!(resolved.anchor, FallbackAnchor::AncestorDir);
        assert_eq!(resolved.dir, legacy);
    }

    #[test]
    fn test_fallback_stays_cwd_relative_outside_any_workspace() {
        let tmp = test_temp_dir();
        let root = tmp.path();
        let resolved = resolve_fallback_dir_in(root);
        assert_eq!(resolved.anchor, FallbackAnchor::Cwd);
        assert_eq!(resolved.dir, root.join(FALLBACK_STATE_DIR_NAME));
        assert!(resolved.legacy.is_none());
    }

    #[test]
    fn test_fallback_reports_the_legacy_dir_of_a_checkout_for_migration() {
        // A checkout that ran a pre-anchor CLI has `./.browser4-cli-state`; the
        // anchor wins, and the legacy directory is kept as the migration source.
        let tmp = test_temp_dir();
        let root = tmp.path();
        let legacy = root.join(FALLBACK_STATE_DIR_NAME);
        fs::create_dir_all(&legacy).unwrap();
        fs::create_dir_all(root.join(CHECKOUT_MARKER)).unwrap();

        let resolved = resolve_fallback_dir_in(root);
        assert_eq!(resolved.anchor, FallbackAnchor::Checkout);
        assert_eq!(resolved.legacy.as_deref(), Some(legacy.as_path()));
    }

    #[test]
    fn test_migration_moves_legacy_state_and_leaves_a_pointer() {
        let tmp = test_temp_dir();
        let root = tmp.path();
        let legacy = root.join(FALLBACK_STATE_DIR_NAME);
        let target = root.join(WORKSPACE_SCRATCH_DIR).join(WORKSPACE_CLI_STATE_DIR);
        let state = CliState {
            session_id: Some("legacy-session".to_string()),
            ..Default::default()
        };
        write_state(&state, Some(&legacy), None).unwrap();
        write_state(&state, Some(&legacy), Some("named")).unwrap();

        let moved = migrate_legacy_fallback(&legacy, &target);
        assert_eq!(moved, 2, "cli-state.json and sessions/named.json");
        assert!(!state_file(&legacy, None).exists());
        assert!(!state_file(&legacy, Some("named")).exists());
        assert_eq!(
            read_state(Some(&target), None).session_id.as_deref(),
            Some("legacy-session")
        );
        // The pointer resolves the legacy directory to where the state went.
        assert_eq!(read_state_dir_pointer(&legacy), Some(target.clone()));
        let resolved = resolve_fallback_dir_in(root);
        assert_eq!(resolved.anchor, FallbackAnchor::Pointer);
        assert_eq!(resolved.dir, target);
    }

    #[test]
    fn test_migration_never_overwrites_an_anchored_file() {
        let tmp = test_temp_dir();
        let root = tmp.path();
        let legacy = root.join(FALLBACK_STATE_DIR_NAME);
        let target = root.join(WORKSPACE_SCRATCH_DIR).join(WORKSPACE_CLI_STATE_DIR);
        let old = CliState {
            session_id: Some("legacy-session".to_string()),
            ..Default::default()
        };
        let current = CliState {
            session_id: Some("current-session".to_string()),
            ..Default::default()
        };
        write_state(&old, Some(&legacy), None).unwrap();
        write_state(&current, Some(&target), None).unwrap();

        assert_eq!(migrate_legacy_fallback(&legacy, &target), 0);
        // The anchored state survives, and no pointer is written for a migration
        // that moved nothing (a later run stays on the legacy directory).
        assert_eq!(
            read_state(Some(&target), None).session_id.as_deref(),
            Some("current-session")
        );
        assert!(!legacy.join(STATE_DIR_POINTER_FILE).exists());
    }

    #[test]
    fn test_read_state_consults_the_legacy_dir_until_migrated() {
        // A session created by a pre-anchor CLI must stay usable even though the
        // anchored directory (where writes go now) is still empty.
        let tmp = test_temp_dir();
        let primary = tmp.path().join("unusable-primary");
        let anchored = tmp.path().join(WORKSPACE_SCRATCH_DIR).join(WORKSPACE_CLI_STATE_DIR);
        let legacy = tmp.path().join(FALLBACK_STATE_DIR_NAME);
        let state = CliState {
            session_id: Some("legacy-session".to_string()),
            ..Default::default()
        };
        write_state(&state, Some(&legacy), None).unwrap();

        let read = read_state_with_locations(&primary, Some(&anchored), Some(&legacy), None);
        assert_eq!(read.session_id.as_deref(), Some("legacy-session"));

        // The anchored directory wins once it holds a session of its own: it is
        // where this CLI writes, so it cannot be older than the legacy copy.
        let anchored_state = CliState {
            session_id: Some("anchored-session".to_string()),
            ..Default::default()
        };
        write_state(&anchored_state, Some(&anchored), None).unwrap();
        let read = read_state_with_locations(&primary, Some(&anchored), Some(&legacy), None);
        assert_eq!(read.session_id.as_deref(), Some("anchored-session"));
    }

    #[test]
    fn test_read_state_file_separates_missing_from_unreadable() {
        let tmp = test_temp_dir();
        // No file at all is "no state", not an error.
        assert!(read_state_file(tmp.path(), None).is_none());

        // A state path that exists but cannot be read must not look like "no
        // session": that used to surface one command later as Session required.
        fs::create_dir_all(state_file(tmp.path(), None)).unwrap();
        match read_state_file(tmp.path(), None) {
            Some((path, Err(_))) => assert_eq!(path, state_file(tmp.path(), None)),
            other => panic!("an unreadable state path must be reported, got {other:?}"),
        }

        // The production path still answers with the default state (and warns
        // once) instead of panicking or pretending the session exists.
        assert!(read_state(Some(tmp.path()), None).session_id.is_none());
    }

    #[test]
    fn test_write_state_round_trips_the_session_it_was_given() {
        // `write_state` now reads its own file back: a writable-but-unreadable
        // state dir must fail at the command that lost the state, not one
        // command later as "Session required".
        let tmp = test_temp_dir();
        let state = CliState {
            session_id: Some("round-trip".to_string()),
            ..Default::default()
        };
        write_state(&state, Some(tmp.path()), None).unwrap();
        assert_eq!(
            read_state(Some(tmp.path()), None).session_id.as_deref(),
            Some("round-trip")
        );
    }

    #[test]
    fn test_verify_state_round_trip_rejects_a_file_holding_another_session() {
        let tmp = test_temp_dir();
        let stored = CliState {
            session_id: Some("stored".to_string()),
            ..Default::default()
        };
        write_state(&stored, Some(tmp.path()), None).unwrap();

        let claimed = CliState {
            session_id: Some("claimed".to_string()),
            ..Default::default()
        };
        let error = verify_state_round_trip(tmp.path(), &claimed, None).unwrap_err();
        let message = error.to_string();
        assert!(
            message.contains("did not keep this command's session"),
            "unexpected message: {message}"
        );
        assert!(
            message.contains("BROWSER4_CLI_STATE_DIR"),
            "the failure has to name the fix: {message}"
        );
    }

    #[test]
    fn test_clear_state() {
        let tmp = test_temp_dir();
        let state = CliState::default();
        write_state(&state, Some(tmp.path()), None).unwrap();
        assert!(state_file(tmp.path(), None).exists());
        clear_state(Some(tmp.path()), None);
        assert!(!state_file(tmp.path(), None).exists());
    }

    #[test]
    fn test_named_sessions_lists_the_sessions_bound_to_each_endpoint() {
        // `attach --cdp <endpoint>` asks this before creating a session: an
        // unnamed attach must re-use the name already bound to that browser
        // instead of adding a second one (the 2026-12-03 run grew 8 sessions
        // over 2 CDP ports + 1 extension that way).
        let tmp = test_temp_dir();
        let ego = CliState {
            session_id: Some("s-ego".to_string()),
            cdp_endpoint: Some("http://localhost:9222".to_string()),
            last_accessed_at: Some("2026-12-03T09:00:00Z".to_string()),
            ..Default::default()
        };
        let social = CliState {
            session_id: Some("s-social".to_string()),
            cdp_endpoint: Some("http://localhost:9222".to_string()),
            last_accessed_at: Some("2026-12-03T08:00:00Z".to_string()),
            ..Default::default()
        };
        let stale = CliState {
            // No session id: a closed/never-created record must not become a
            // reuse candidate (there is nothing to re-attach).
            cdp_endpoint: Some("http://localhost:9222".to_string()),
            ..Default::default()
        };
        write_state(&ego, Some(tmp.path()), Some("ego")).unwrap();
        write_state(&social, Some(tmp.path()), Some("social")).unwrap();
        write_state(&stale, Some(tmp.path()), Some("closed")).unwrap();
        write_state(&CliState::default(), Some(tmp.path()), None).unwrap();

        let names: Vec<String> = named_sessions(Some(tmp.path()))
            .into_iter()
            .map(|(name, _)| name)
            .collect();
        assert_eq!(names, vec!["ego".to_string(), "social".to_string()], "newest first");
    }

    /// A fresh install with no `config.json` launches its backend on this
    /// port, so the docs, the Docker image, the bundle's own
    /// `application-bundle.properties` and `daemon::extract_port()`'s fallback
    /// all depend on it staying at the documented production value.
    #[test]
    fn test_default_base_url_uses_the_documented_production_port() {
        assert_eq!(
            CliState::default().base_url,
            "http://localhost:18182",
            "default backend port must stay 18182 (AGENTS.md, \
             docs/metadata-files.md, application-bundle.properties, Dockerfile)"
        );
    }

    #[test]
    fn test_primary_state_dir_usable() {
        let tmp = test_temp_dir();
        // An existing readable directory is usable.
        assert!(primary_state_dir_usable(tmp.path()));
        // A nonexistent directory is not.
        let missing = tmp.path().join("does-not-exist");
        assert!(!primary_state_dir_usable(&missing));
        // A regular file is not a usable state dir.
        let file_path = tmp.path().join("a-file");
        fs::write(&file_path, b"x").unwrap();
        assert!(!primary_state_dir_usable(&file_path));
    }

    #[test]
    fn test_should_consult_fallback_matches_the_write_path() {
        // A primary that could never be created (file sandbox): the historical
        // case the fallback was written for.
        assert!(should_consult_fallback(true, false, false));
        // Readable but not writable — the Windows Low-integrity sandbox shape
        // (`windows-low-il`). `attach` relocated its state file there, so the
        // next command must read it instead of the empty primary.
        assert!(should_consult_fallback(true, true, false));
        // Healthy primary: a missing file means "no state", and a stale
        // CWD-relative fallback must stay unread or `close-all` can never
        // report 0 (regression pinned below).
        assert!(!should_consult_fallback(true, true, true));
        // An operator-pinned state dir never relocates on either side.
        assert!(!should_consult_fallback(false, true, false));
        assert!(!should_consult_fallback(false, false, false));
    }

    #[test]
    fn test_primary_state_dir_writable_probes_and_cleans_up() {
        let tmp = test_temp_dir();
        assert!(primary_state_dir_writable(tmp.path()));
        assert_eq!(
            fs::read_dir(tmp.path()).unwrap().filter_map(Result::ok).count(),
            0,
            "the writability probe must remove its probe file"
        );

        // A missing directory is not "writable": `primary_state_dir_usable`
        // routes it to the fallback, and a read must not create it.
        let missing = tmp.path().join("does-not-exist");
        assert!(!primary_state_dir_writable(&missing));
        assert!(!missing.exists());

        // Nor is a regular file masquerading as the state dir.
        let file_path = tmp.path().join("a-file");
        fs::write(&file_path, b"x").unwrap();
        assert!(!primary_state_dir_writable(&file_path));
    }

    #[test]
    fn test_read_state_does_not_resurrect_fallback_when_primary_exists() {
        // Regression: a stale CWD-relative fallback cli-state.json was read
        // whenever the primary dir merely lacked the file, producing a phantom
        // default session that `close-all` counted forever.
        let primary = test_temp_dir();
        let fallback = test_temp_dir();
        let stale = CliState {
            session_id: Some("phantom-session".to_string()),
            ..Default::default()
        };
        write_state(&stale, Some(fallback.path()), None).unwrap();

        // Primary dir exists, no state file, no fallback consulted → default.
        let read = read_state_with_fallback(primary.path(), None, None);
        assert!(read.session_id.is_none());

        // Explicitly passing the fallback simulates the sandbox case (primary
        // genuinely unusable) — then the stale state is expected to surface.
        let read = read_state_with_fallback(primary.path(), Some(fallback.path()), None);
        assert_eq!(read.session_id.as_deref(), Some("phantom-session"));
    }

    #[test]
    fn test_read_state_uses_fallback_when_primary_missing() {
        let primary = test_temp_dir();
        let missing_primary = primary.path().join("never-created");
        let fallback = test_temp_dir();
        let state = CliState {
            session_id: Some("fallback-session".to_string()),
            ..Default::default()
        };
        write_state(&state, Some(fallback.path()), None).unwrap();

        let read = read_state_with_fallback(&missing_primary, Some(fallback.path()), None);
        assert_eq!(read.session_id.as_deref(), Some("fallback-session"));
    }

    #[test]
    fn test_clear_all_state_removes_fallback_files() {
        let primary = test_temp_dir();
        let fallback = test_temp_dir();
        let stale = CliState {
            session_id: Some("phantom-session".to_string()),
            ..Default::default()
        };
        write_state(&stale, Some(primary.path()), None).unwrap();
        write_state(&stale, Some(fallback.path()), None).unwrap();
        // A named session file in each dir must also be swept.
        write_state(
            &stale,
            Some(primary.path()),
            Some("named-primary"),
        )
        .unwrap();
        write_state(
            &stale,
            Some(fallback.path()),
            Some("named-fallback"),
        )
        .unwrap();

        clear_all_state_in_dirs(primary.path(), Some(fallback.path()), None);

        assert!(!state_file(primary.path(), None).exists());
        assert!(!state_file(fallback.path(), None).exists());
        assert!(!state_file(primary.path(), Some("named-primary")).exists());
        assert!(!state_file(fallback.path(), Some("named-fallback")).exists());
        // Nothing left behind — a subsequent read yields no session.
        let read = read_state_with_fallback(primary.path(), None, None);
        assert!(read.session_id.is_none());
    }

    #[test]
    fn test_named_session_state() {
        let tmp = test_temp_dir();
        let state_auth = CliState {
            session_id: Some("auth123".to_string()),
            base_url: "http://localhost:8182".to_string(),
            active_selector: None,
            session_name: Some("auth".to_string()),
            last_mouse_position: Some(MousePosition { x: 10.0, y: 20.0 }),
            is_attached: false,
            ..Default::default()
        };
        let state_public = CliState {
            session_id: Some("public456".to_string()),
            base_url: "http://localhost:8182".to_string(),
            active_selector: None,
            session_name: Some("public".to_string()),
            last_mouse_position: Some(MousePosition { x: 30.0, y: 40.0 }),
            is_attached: false,
            ..Default::default()
        };

        write_state(&state_auth, Some(tmp.path()), Some("auth")).unwrap();
        write_state(&state_public, Some(tmp.path()), Some("public")).unwrap();

        let read_auth = read_state(Some(tmp.path()), Some("auth"));
        let read_public = read_state(Some(tmp.path()), Some("public"));
        let read_default = read_state(Some(tmp.path()), None);

        assert_eq!(read_auth.session_id.as_deref(), Some("auth123"));
        assert_eq!(read_public.session_id.as_deref(), Some("public456"));
        assert!(read_default.session_id.is_none());
        assert_eq!(
            read_auth.last_mouse_position,
            Some(MousePosition { x: 10.0, y: 20.0 })
        );
        assert_eq!(
            read_public.last_mouse_position,
            Some(MousePosition { x: 30.0, y: 40.0 })
        );

        // Verify files exist
        assert!(state_file(tmp.path(), Some("auth")).exists());
        assert!(state_file(tmp.path(), Some("public")).exists());
        assert!(!state_file(tmp.path(), None).exists());
    }

    #[test]
    fn test_clear_all_state_removes_default_and_named_sessions() {
        let tmp = test_temp_dir();
        let default_state = CliState {
            session_id: Some("default123".to_string()),
            ..CliState::default()
        };
        let named_state = CliState {
            session_id: Some("named123".to_string()),
            session_name: Some("named".to_string()),
            ..CliState::default()
        };

        write_state(&default_state, Some(tmp.path()), None).unwrap();
        write_state(&named_state, Some(tmp.path()), Some("named")).unwrap();
        fs::write(tmp.path().join("sessions").join("notes.txt"), "keep").unwrap();

        clear_all_state(Some(tmp.path()));

        assert!(!state_file(tmp.path(), None).exists());
        assert!(!state_file(tmp.path(), Some("named")).exists());
        assert!(tmp.path().join("sessions").join("notes.txt").exists());
    }

    /// `stop` must keep the session records (so `list` can show the documented
    /// Stale/Refresh rows) while `clear_all_state` — the close/close-all/kill-all
    /// path — still deletes them.
    #[test]
    fn test_mark_all_sessions_stale_keeps_default_and_named_records() {
        let tmp = test_temp_dir();
        let default_state = CliState {
            session_id: Some("default123".to_string()),
            ..CliState::default()
        };
        let named_state = CliState {
            session_id: Some("named123".to_string()),
            session_name: Some("named".to_string()),
            display_mode: Some("headless".to_string()),
            ..CliState::default()
        };

        write_state(&default_state, Some(tmp.path()), None).unwrap();
        write_state(&named_state, Some(tmp.path()), Some("named")).unwrap();
        fs::write(tmp.path().join("sessions").join("notes.txt"), "keep").unwrap();

        let marked = mark_all_sessions_stale(Some(tmp.path()));
        assert_eq!(marked, 2, "the default and the named record must be marked");

        // Both records survive, with every field intact.
        let default_read = read_state(Some(tmp.path()), None);
        let named_read = read_state(Some(tmp.path()), Some("named"));
        assert_eq!(default_read.session_id.as_deref(), Some("default123"));
        assert_eq!(named_read.session_id.as_deref(), Some("named123"));
        assert_eq!(named_read.display_mode.as_deref(), Some("headless"));
        assert!(default_read.stale);
        assert!(named_read.stale);
        assert!(tmp.path().join("sessions").join("notes.txt").exists());

        // Marking is idempotent and reports the same count.
        assert_eq!(mark_all_sessions_stale(Some(tmp.path())), 2);
        assert!(read_state(Some(tmp.path()), Some("named")).stale);

        // Any later write clears the marker: the session was just revalidated.
        write_state(&named_read, Some(tmp.path()), Some("named")).unwrap();
        assert!(!read_state(Some(tmp.path()), Some("named")).stale);

        // The delete path (close / close-all / kill-all) still removes them.
        mark_all_sessions_stale(Some(tmp.path()));
        clear_all_state(Some(tmp.path()));
        assert!(!state_file(tmp.path(), None).exists());
        assert!(!state_file(tmp.path(), Some("named")).exists());
    }

    /// Marking must never lose data: unknown fields written by another CLI
    /// version stay, and a file that is not a JSON object is left alone.
    #[test]
    fn test_mark_state_file_stale_preserves_unknown_fields() {
        let tmp = test_temp_dir();
        let sessions = tmp.path().join("sessions");
        fs::create_dir_all(&sessions).unwrap();

        let future = sessions.join("future.json");
        // A record written by a newer CLI version: a complete, readable state
        // object plus a field this version does not know about.
        fs::write(
            &future,
            r#"{"sessionId":"s1","baseUrl":"http://localhost:18182","unknownFieldFromNewerCli":{"a":1}}"#,
        )
        .unwrap();
        assert!(mark_state_file_stale(&future));
        let raw = fs::read_to_string(&future).unwrap();
        assert!(raw.contains("unknownFieldFromNewerCli"), "raw:\n{raw}");
        assert!(raw.contains("\"stale\": true"), "raw:\n{raw}");
        assert_eq!(
            read_state(Some(tmp.path()), Some("future")).session_id.as_deref(),
            Some("s1")
        );

        // Not JSON / not an object / missing: nothing is rewritten.
        let broken = sessions.join("broken.json");
        fs::write(&broken, "not json").unwrap();
        assert!(!mark_state_file_stale(&broken));
        assert_eq!(fs::read_to_string(&broken).unwrap(), "not json");
        assert!(!mark_state_file_stale(&sessions.join("missing.json")));
    }

    // -------------------------------------------------------------------
    // Async task tracking tests (crawl, agent, swarm)
    // -------------------------------------------------------------------

    #[test]
    fn test_read_async_tasks_empty_when_no_file() {
        let tmp = test_temp_dir();
        let list = read_async_tasks(Some(tmp.path()));
        assert!(list.tasks.is_empty());
    }

    #[test]
    fn test_track_async_task_adds_entry() {
        let tmp = test_temp_dir();
        track_async_task(
            "crawl-job-1",
            "crawl",
            "https://example.com",
            Some(tmp.path()),
        )
        .unwrap();

        let list = read_async_tasks(Some(tmp.path()));
        assert_eq!(list.tasks.len(), 1);
        assert_eq!(list.tasks[0].task_id, "crawl-job-1");
        assert_eq!(list.tasks[0].command, "crawl");
        assert_eq!(list.tasks[0].description, "https://example.com");
        assert!(!list.tasks[0].submitted_at.is_empty());
        assert!(list.tasks[0].last_status.is_empty());
    }

    #[test]
    fn test_track_multiple_async_tasks() {
        let tmp = test_temp_dir();
        track_async_task("task-1", "crawl", "https://a.com", Some(tmp.path())).unwrap();
        track_async_task("task-2", "crawl", "https://b.com", Some(tmp.path())).unwrap();

        let list = read_async_tasks(Some(tmp.path()));
        assert_eq!(list.tasks.len(), 2);
        assert_eq!(list.tasks[0].task_id, "task-1");
        assert_eq!(list.tasks[1].task_id, "task-2");
    }

    #[test]
    fn test_update_async_task_status() {
        let tmp = test_temp_dir();
        track_async_task("task-1", "crawl", "https://a.com", Some(tmp.path())).unwrap();

        update_async_task_status("task-1", "OK (3 pages)", Some(tmp.path())).unwrap();

        let list = read_async_tasks(Some(tmp.path()));
        assert_eq!(list.tasks[0].last_status, "OK (3 pages)");
    }

    #[test]
    fn test_update_async_task_status_non_existent_is_no_op() {
        let tmp = test_temp_dir();
        // Should not panic or create entries for missing task IDs
        let result = update_async_task_status("nonexistent", "done", Some(tmp.path()));
        assert!(result.is_ok());
        let list = read_async_tasks(Some(tmp.path()));
        assert!(list.tasks.is_empty());
    }

    #[test]
    fn test_prune_async_tasks_removes_completed() {
        let tmp = test_temp_dir();
        track_async_task("t1", "crawl", "url1", Some(tmp.path())).unwrap();
        track_async_task("t2", "crawl", "url2", Some(tmp.path())).unwrap();
        track_async_task("t3", "crawl", "url3", Some(tmp.path())).unwrap();

        // Mark t1 and t3 as completed
        update_async_task_status("t1", "completed", Some(tmp.path())).unwrap();
        update_async_task_status("t3", "completed", Some(tmp.path())).unwrap();

        let removed = prune_async_tasks(Some(tmp.path())).unwrap();
        assert_eq!(removed, 2, "should remove t1 and t3");

        let list = read_async_tasks(Some(tmp.path()));
        assert_eq!(list.tasks.len(), 1);
        assert_eq!(list.tasks[0].task_id, "t2");
    }

    #[test]
    fn test_prune_async_tasks_removes_error_tasks() {
        let tmp = test_temp_dir();
        track_async_task("t1", "crawl", "url1", Some(tmp.path())).unwrap();
        track_async_task("t2", "crawl", "url2", Some(tmp.path())).unwrap();

        update_async_task_status("t1", "failed (timeout)", Some(tmp.path())).unwrap();

        let removed = prune_async_tasks(Some(tmp.path())).unwrap();
        assert_eq!(removed, 1);

        let list = read_async_tasks(Some(tmp.path()));
        assert_eq!(list.tasks.len(), 1);
        assert_eq!(list.tasks[0].task_id, "t2");
    }

    #[test]
    fn test_prune_async_tasks_no_change_when_all_pending() {
        let tmp = test_temp_dir();
        track_async_task("t1", "crawl", "url1", Some(tmp.path())).unwrap();
        track_async_task("t2", "swarm", "url2", Some(tmp.path())).unwrap();

        let removed = prune_async_tasks(Some(tmp.path())).unwrap();
        assert_eq!(removed, 0);

        let list = read_async_tasks(Some(tmp.path()));
        assert_eq!(list.tasks.len(), 2);
    }

    #[test]
    fn test_prune_async_tasks_empty_list_returns_zero() {
        let tmp = test_temp_dir();
        let removed = prune_async_tasks(Some(tmp.path())).unwrap();
        assert_eq!(removed, 0);
    }

    #[test]
    fn test_format_async_task_list_empty() {
        let list = AsyncTaskList { tasks: vec![] };
        let output = format_async_task_list(&list, None, None);
        assert!(output.contains("No tracked async tasks"));
    }

    #[test]
    fn test_format_async_task_list_with_entries() {
        let list = AsyncTaskList {
            tasks: vec![AsyncTaskEntry {
                task_id: "crawl-job-1".to_string(),
                command: "crawl".to_string(),
                description: "https://example.com".to_string(),
                submitted_at: "2026-01-01T00:00:00+00:00".to_string(),
                last_status: "running".to_string(),
                completed_at: None,
                ..Default::default()
            }],
        };
        let output = format_async_task_list(&list, None, None);
        assert!(output.contains("1 tracked task(s) (showing 1-1)"));
        assert!(output.contains("crawl-job-1"));
        assert!(output.contains("https://example.com"));
        assert!(output.contains("STARTED"));
        assert!(output.contains("FINISHED"));
    }

    #[test]
    fn test_format_async_task_list_sorts_by_started_desc() {
        // Latest submission should come first
        let list = AsyncTaskList {
            tasks: vec![
                AsyncTaskEntry {
                    task_id: "old".to_string(),
                    command: "swarm-submit".to_string(),
                    description: "older".to_string(),
                    submitted_at: "2026-01-01T00:00:00+00:00".to_string(),
                    last_status: "completed".to_string(),
                    completed_at: Some("2026-01-01T00:01:00+00:00".to_string()),
                ..Default::default()
                },
                AsyncTaskEntry {
                    task_id: "new".to_string(),
                    command: "swarm-query".to_string(),
                    description: "newer".to_string(),
                    submitted_at: "2026-07-22T15:00:00+00:00".to_string(),
                    last_status: "pending".to_string(),
                    completed_at: None,
                ..Default::default()
                },
            ],
        };
        let output = format_async_task_list(&list, None, None);
        // "new" must appear before "old" in the output
        let new_pos = output.find("new").unwrap();
        let old_pos = output.find("old").unwrap();
        assert!(
            new_pos < old_pos,
            "latest task should appear first, but 'new' at {new_pos} is after 'old' at {old_pos}"
        );
    }

    /// Helper: format a UTC RFC 3339 timestamp as it would appear in local time display.
    fn local_display(utc_rfc3339: &str) -> String {
        chrono::DateTime::parse_from_rfc3339(utc_rfc3339)
            .map(|dt| {
                dt.with_timezone(&chrono::Local)
                    .format("%Y-%m-%d %H:%M:%S")
                    .to_string()
            })
            .unwrap_or_else(|_| utc_rfc3339.chars().take(19).collect())
    }

    #[test]
    fn test_format_async_task_list_shows_finish_time_when_completed() {
        let list = AsyncTaskList {
            tasks: vec![AsyncTaskEntry {
                task_id: "done-1".to_string(),
                command: "swarm-submit".to_string(),
                description: "https://a.com".to_string(),
                submitted_at: "2026-07-22T14:00:00+00:00".to_string(),
                last_status: "completed".to_string(),
                completed_at: Some("2026-07-22T14:05:30+00:00".to_string()),
                ..Default::default()
            }],
        };
        let output = format_async_task_list(&list, None, None);
        // Started column — should show local time
        let expected_started = local_display("2026-07-22T14:00:00+00:00");
        assert!(
            output.contains(&expected_started),
            "expected started time '{}' in output:\n{}",
            expected_started,
            output
        );
        // Finished column — should show the timestamp, not "-"
        let expected_finished = local_display("2026-07-22T14:05:30+00:00");
        assert!(
            output.contains(&expected_finished),
            "expected finished time '{}' in output:\n{}",
            expected_finished,
            output
        );
    }

    #[test]
    fn test_format_async_task_list_shows_dash_for_unfinished() {
        let list = AsyncTaskList {
            tasks: vec![AsyncTaskEntry {
                task_id: "pending-1".to_string(),
                command: "swarm-query".to_string(),
                description: "https://b.com".to_string(),
                submitted_at: "2026-07-22T16:00:00+00:00".to_string(),
                last_status: "queued".to_string(),
                completed_at: None,
                ..Default::default()
            }],
        };
        let output = format_async_task_list(&list, None, None);
        // Started should show local time
        let expected_started = local_display("2026-07-22T16:00:00+00:00");
        assert!(
            output.contains(&expected_started),
            "expected started time '{}' in output:\n{}",
            expected_started,
            output
        );
        // Finished should show "-" for unfinished tasks
        let needle = &expected_started;
        let after_started = &output[output.find(needle).unwrap() + needle.len()..];
        assert!(
            after_started.trim().starts_with("-") || after_started.contains("  -  "),
            "unfinished task should show '-' in FINISHED column"
        );
    }

    #[test]
    fn test_format_async_task_list_limit() {
        let mut tasks = Vec::new();
        for i in 0..5 {
            tasks.push(AsyncTaskEntry {
                task_id: format!("task-{}", i),
                command: "swarm-submit".to_string(),
                description: format!("url-{}", i),
                submitted_at: format!("2026-07-22T1{}:00:00+00:00", i),
                last_status: "pending".to_string(),
                completed_at: None,
                ..Default::default()
            });
        }
        let list = AsyncTaskList { tasks };
        let output = format_async_task_list(&list, Some(3), None);
        // Should show range hint
        assert!(output.contains("showing 1-3"));
        // Should show a "more" hint
        assert!(output.contains("more task(s)"));
        assert!(output.contains("--offset 3"));
        // Should contain only 3 entries (not all 5)
        assert!(output.contains("task-4")); // latest first: 4, 3, 2
        assert!(output.contains("task-3"));
        assert!(output.contains("task-2"));
        assert!(!output.contains("task-1"));
        assert!(!output.contains("task-0"));
    }

    #[test]
    fn test_format_async_task_list_offset() {
        let mut tasks = Vec::new();
        for i in 0..5 {
            tasks.push(AsyncTaskEntry {
                task_id: format!("task-{}", i),
                command: "swarm-submit".to_string(),
                description: format!("url-{}", i),
                submitted_at: format!("2026-07-22T1{}:00:00+00:00", i),
                last_status: "pending".to_string(),
                completed_at: None,
                ..Default::default()
            });
        }
        let list = AsyncTaskList { tasks };
        let output = format_async_task_list(&list, Some(2), Some(2));
        // Sorted desc: task-4, task-3, task-2, task-1, task-0
        // Offset 2 skips task-4 and task-3
        // Limit 2 shows task-2 and task-1
        assert!(output.contains("showing 3-4"));
        assert!(output.contains("task-2"));
        assert!(output.contains("task-1"));
        assert!(!output.contains("task-4"));
        assert!(!output.contains("task-3"));
        assert!(!output.contains("task-0"));
        assert!(output.contains("more task(s)"));
        assert!(output.contains("--offset 4"));
    }

    #[test]
    fn test_format_async_task_list_no_pagination_hint_when_all_shown() {
        let list = AsyncTaskList {
            tasks: vec![AsyncTaskEntry {
                task_id: "only".to_string(),
                command: "swarm-submit".to_string(),
                description: "url".to_string(),
                submitted_at: "2026-07-22T12:00:00+00:00".to_string(),
                last_status: "completed".to_string(),
                completed_at: None,
                ..Default::default()
            }],
        };
        let output = format_async_task_list(&list, Some(10), None);
        // Only 1 task, limit 10 — all shown, no "more" hint
        assert!(output.contains("showing 1-1"));
        assert!(!output.contains("more task"));
    }

    #[test]
    fn test_format_async_task_list_suggests_limit_for_large_lists() {
        let mut tasks = Vec::new();
        for i in 0..25 {
            tasks.push(AsyncTaskEntry {
                task_id: format!("task-{:02}", i),
                command: "swarm-submit".to_string(),
                description: format!("url-{}", i),
                submitted_at: format!("2026-07-22T{:02}:00:00+00:00", i),
                last_status: "pending".to_string(),
                completed_at: None,
                ..Default::default()
            });
        }
        let list = AsyncTaskList { tasks };
        let output = format_async_task_list(&list, None, None);
        assert!(output.contains("showing 1-25"));
        assert!(output.contains("Hint: Use --limit N to paginate"));
    }

    fn make_listed_task(id: &str, submitted: &str, status: &str) -> AsyncTaskEntry {
        AsyncTaskEntry {
            task_id: id.to_string(),
            command: "agent".to_string(),
            description: format!("desc-{}", id),
            submitted_at: submitted.to_string(),
            last_status: status.to_string(),
            completed_at: None,
            ..Default::default()
        }
    }

    #[test]
    fn test_format_async_task_list_opts_omits_count_in_header() {
        let list = AsyncTaskList {
            tasks: vec![make_listed_task("a", "2026-07-22T12:00:00+00:00", "completed")],
        };
        // A Status summary printed by the caller already states the total, so the
        // table header must not carry a second count.
        let output = format_async_task_list_opts(&list, None, None, false);
        assert!(output.contains("Tracked tasks:"), "output:\n{}", output);
        assert!(!output.contains("tracked task(s) (showing"));
    }

    #[test]
    fn test_format_async_task_list_opts_shows_pagination_without_total_count() {
        let mut tasks = Vec::new();
        for i in 0..5 {
            tasks.push(make_listed_task(
                &format!("t{}", i),
                &format!("2026-07-22T1{}:00:00+00:00", i),
                "queued",
            ));
        }
        let list = AsyncTaskList { tasks };
        let output = format_async_task_list_opts(&list, Some(3), None, false);
        assert!(output.contains("Showing 1-3 of 5 tracked task(s)"), "output:\n{}", output);
        assert!(!output.contains("tracked task(s) (showing"));
        assert!(output.contains("more task(s)"));
    }

    #[test]
    fn test_format_async_task_list_opts_empty_list_message() {
        let list = AsyncTaskList { tasks: vec![] };
        let output = format_async_task_list_opts(&list, None, None, false);
        assert_eq!(output, "No tracked async tasks.");
    }

    #[test]
    fn test_format_async_task_list_renders_empty_status_as_queued() {
        let list = AsyncTaskList {
            tasks: vec![make_listed_task("fresh", "2026-07-22T12:00:00+00:00", "")],
        };
        let output = format_async_task_list(&list, None, None);
        assert!(output.contains("queued"), "unpolled task must show 'queued':\n{}", output);
        assert!(!output.contains("pending"));
    }

    /// Regression: a full-width UUID id must not push the data columns to the
    /// right of the header grid; and an over-long id must be capped, not printed
    /// in full (Rust's width spec pads but never truncates).
    #[test]
    fn test_format_async_task_list_id_column_aligns_with_header() {
        let uuid36 = "01234567-89ab-cdef-0123-456789abcdef";
        assert_eq!(uuid36.chars().count(), 36);
        let oversized = "x".repeat(60);

        for id in [uuid36.to_string(), oversized.clone()] {
            let list = AsyncTaskList {
                tasks: vec![make_listed_task(&id, "2026-07-22T12:00:00+00:00", "queued")],
            };
            let output = format_async_task_list(&list, None, None);
            let lines: Vec<&str> = output.lines().collect();
            let header = lines.iter().find(|l| l.contains("TASK ID")).unwrap_or_else(|| {
                panic!("missing header:\n{output}")
            });
            let data = lines
                .iter()
                .find(|l| l.contains("  agent"))
                .unwrap_or_else(|| panic!("missing data row:\n{output}"));
            // The COMMAND column must begin at the same CHARACTER column in the
            // header and in the (long-id) data row. Compare char columns, not
            // byte offsets: the truncation ellipsis is a multi-byte char yet is
            // one terminal column wide.
            let char_col = |line: &str, needle: &str| -> usize {
                let byte = line.find(needle).unwrap_or_else(|| panic!("{needle:?} in {line:?}"));
                line[..byte].chars().count()
            };
            let header_cmd = char_col(header, "COMMAND");
            let data_cmd = char_col(data, "agent");
            assert_eq!(
                header_cmd, data_cmd,
                "COMMAND column shifted for id len {}:\n{output}",
                id.chars().count()
            );
        }
    }

    #[test]
    fn test_cdp_attach_kind_survives_state_roundtrip() {
        // Regression: `attach --cdp` persisted sessionKind=browser4Launched
        // because the handler never set kind and write_state_to_dir derives the
        // legacy flags from kind, clobbering them back.
        let dir = test_temp_dir();
        let state = CliState {
            kind: SessionKind::CdpAttached,
            cdp_endpoint: Some("http://localhost:9222".to_string()),
            ..Default::default()
        };
        write_state(&state, Some(dir.path()), Some("good")).unwrap();

        let raw = fs::read_to_string(state_file(dir.path(), Some("good"))).unwrap();
        assert!(raw.contains("cdpAttached"), "raw state:\n{}", raw);

        let loaded = read_state(Some(dir.path()), Some("good"));
        assert_eq!(loaded.kind, SessionKind::CdpAttached);
        assert!(loaded.is_attached);
        assert_eq!(loaded.attach_type.as_deref(), Some("cdp"));
        assert_eq!(loaded.cdp_endpoint.as_deref(), Some("http://localhost:9222"));
    }

    #[test]
    fn test_format_timestamp_display_handles_missing_tz() {
        // Should handle ISO-8601 with just "Z" suffix, converting to local time
        let output = format_async_task_list(
            &AsyncTaskList {
                tasks: vec![AsyncTaskEntry {
                    task_id: "t1".to_string(),
                    command: "swarm-submit".to_string(),
                    description: "url".to_string(),
                    submitted_at: "2026-07-22T12:00:00Z".to_string(),
                    last_status: "pending".to_string(),
                    completed_at: None,
                ..Default::default()
                }],
            },
            None,
            None,
        );
        let expected = local_display("2026-07-22T12:00:00Z");
        assert!(
            output.contains(&expected),
            "expected local time '{}' in output:\n{}",
            expected,
            output
        );
    }

    // -----------------------------------------------------------------------
    // summarize_async_tasks tests
    // -----------------------------------------------------------------------

    fn entry(command: &str, status: &str) -> AsyncTaskEntry {
        AsyncTaskEntry {
            task_id: format!("id-{}", command),
            command: command.to_string(),
            description: "test".to_string(),
            submitted_at: "2026-07-22T00:00:00+00:00".to_string(),
            last_status: status.to_string(),
            completed_at: None,
            ..Default::default()
        }
    }

    // -----------------------------------------------------------------------
    // Task duration and batch tracking
    // -----------------------------------------------------------------------

    #[test]
    fn task_duration_prefers_backend_reported_value() {
        let mut e = entry("swarm-submit", "completed");
        e.submitted_at = "2026-07-22T00:00:00Z".to_string();
        e.started_at = Some("2026-07-22T00:00:10Z".to_string());
        e.completed_at = Some("2026-07-22T00:00:40Z".to_string());
        e.duration_ms = Some(5_000);

        assert_eq!(task_duration_ms(&e), Some(5_000));
    }

    #[test]
    fn task_duration_derives_from_start_and_finish() {
        let mut e = entry("swarm-submit", "completed");
        e.submitted_at = "2026-07-22T00:00:00Z".to_string();
        e.started_at = Some("2026-07-22T00:00:10Z".to_string());
        e.completed_at = Some("2026-07-22T00:00:40Z".to_string());

        // started -> finished, not submitted -> finished: a task that waited in
        // the queue must not count queue time as its own duration.
        assert_eq!(task_duration_ms(&e), Some(30_000));
    }

    #[test]
    fn task_duration_falls_back_to_submission_time() {
        let mut e = entry("swarm-submit", "failed (request timeout)");
        e.submitted_at = "2026-07-22T00:00:00Z".to_string();
        e.started_at = None;
        e.completed_at = Some("2026-07-22T00:02:00Z".to_string());

        assert_eq!(task_duration_ms(&e), Some(120_000));
    }

    #[test]
    fn task_duration_is_none_while_running() {
        let mut e = entry("swarm-submit", "queued");
        e.started_at = Some("2026-07-22T00:00:10Z".to_string());
        e.completed_at = None;

        assert_eq!(task_duration_ms(&e), None);
    }

    #[test]
    fn format_duration_is_readable_across_scales() {
        assert_eq!(format_duration_ms(0), "0ms");
        assert_eq!(format_duration_ms(850), "850ms");
        assert_eq!(format_duration_ms(12_340), "12.3s");
        assert_eq!(format_duration_ms(65_000), "1m05s");
        assert_eq!(format_duration_ms(3_725_000), "1h02m");
        // Negative input (clock skew) must not produce nonsense.
        assert_eq!(format_duration_ms(-5), "0ms");
    }

    /// The backend can stamp `startedAt` microseconds before completion while
    /// the task waited in the queue, so DURATION reads ~0ms although the result
    /// took a minute.  ELAPSED (submitted → completed) stays truthful.
    #[test]
    fn task_elapsed_ms_uses_submission_time_not_the_backend_start() {
        let mut waited = entry("swarm-submit", "completed");
        waited.submitted_at = "2026-07-22T00:00:00Z".to_string();
        waited.started_at = Some("2026-07-22T00:00:59.999Z".to_string());
        waited.completed_at = Some("2026-07-22T00:01:00Z".to_string());
        waited.duration_ms = Some(1);
        assert_eq!(task_duration_ms(&waited), Some(1));
        assert_eq!(task_elapsed_ms(&waited), Some(60_000));

        // Unfinished tasks have no time-to-result yet.
        let mut running = entry("swarm-submit", "processing");
        running.submitted_at = "2026-07-22T00:00:00Z".to_string();
        assert_eq!(task_elapsed_ms(&running), None);

        // Without a parseable submission timestamp there is nothing to derive.
        let mut unparsable = entry("swarm-submit", "completed");
        unparsable.submitted_at = String::new();
        unparsable.completed_at = Some("2026-07-22T00:01:00Z".to_string());
        assert_eq!(task_elapsed_ms(&unparsable), None);
    }

    // -----------------------------------------------------------------------
    // Tracked-task store: concurrent writers (issue #679)
    // -----------------------------------------------------------------------

    /// A `swarm list` poll reads the file, spends seconds refreshing each task
    /// and writes its snapshot back.  When that write ignored the lock it
    /// replaced tasks `swarm submit` appended in the meantime — a 160-seed batch
    /// tracked 157, all of them "completed", with no error anywhere.
    #[test]
    fn a_slow_status_refresh_cannot_drop_concurrently_appended_tasks() {
        let tmp = test_temp_dir();
        let dir = tmp.path();

        track_async_task_in_batch("first", "swarm-submit", "https://a.com", Some("b"), Some(dir))
            .unwrap();
        // The poll's snapshot: one task, refreshed to completed.
        let mut snapshot = read_async_tasks(Some(dir));
        snapshot.tasks[0].last_status = "completed".to_string();
        snapshot.tasks[0].completed_at = Some("2026-12-23T01:00:00Z".to_string());

        // The submit loop appends while the poll is still querying.
        track_async_task_in_batch("second", "swarm-submit", "https://b.com", Some("b"), Some(dir))
            .unwrap();

        persist_async_task_refresh(&snapshot, Some(dir)).unwrap();

        let list = read_async_tasks(Some(dir));
        let ids: Vec<&str> = list.tasks.iter().map(|t| t.task_id.as_str()).collect();
        assert_eq!(
            ids,
            vec!["first", "second"],
            "a task appended during the refresh must survive the snapshot write"
        );
        assert_eq!(list.tasks[0].last_status, "completed");
    }

    fn batch_registration(task_id: &str, url: &str) -> AsyncTaskRegistration {
        AsyncTaskRegistration {
            task_id: task_id.to_string(),
            command: "swarm-submit".to_string(),
            description: url.to_string(),
            batch_id: Some("batch".to_string()),
        }
    }

    /// The submit loop registers a whole batch in one pass. A pass per URL was what paced a
    /// 160-URL wave at ~326 ms per submission, so "one write stamps the whole batch" is the
    /// property under test, not just that the entries land in the list.
    #[test]
    fn a_batch_is_registered_in_one_write_pass() {
        let tmp = test_temp_dir();
        let dir = tmp.path();

        track_async_task_in_batch(
            "existing",
            "swarm-submit",
            "https://a.com",
            Some("old"),
            Some(dir),
        )
        .unwrap();
        track_async_tasks_in_batch(
            [
                batch_registration("t1", "https://b.com"),
                batch_registration("t2", "https://c.com"),
                batch_registration("t3", "https://d.com"),
            ],
            Some(dir),
        )
        .unwrap();
        // An empty batch must not touch the registry at all.
        track_async_tasks_in_batch(Vec::<AsyncTaskRegistration>::new(), Some(dir)).unwrap();

        let list = read_async_tasks(Some(dir));
        let ids: Vec<&str> = list.tasks.iter().map(|t| t.task_id.as_str()).collect();
        assert_eq!(ids, vec!["existing", "t1", "t2", "t3"]);

        let stamps: std::collections::HashSet<&str> = list
            .tasks
            .iter()
            .filter(|t| t.batch_id.as_deref() == Some("batch"))
            .map(|t| t.submitted_at.as_str())
            .collect();
        assert_eq!(
            stamps.len(),
            1,
            "one registry write stamps the whole batch with a single submittedAt"
        );
        assert_eq!(list.tasks[0].batch_id.as_deref(), Some("old"));
    }

    /// Two writers never overwrite each other's tasks, whatever the
    /// interleaving of their read-modify-write cycles.
    #[test]
    fn concurrent_trackers_keep_every_task() {
        let tmp = test_temp_dir();
        let dir = tmp.path().to_path_buf();
        let handles: Vec<_> = (0..8)
            .map(|i| {
                let dir = dir.clone();
                std::thread::spawn(move || {
                    for j in 0..10 {
                        let id = format!("{}-{}", i, j);
                        track_async_task_in_batch(
                            &id,
                            "swarm-submit",
                            "https://x.com",
                            None,
                            Some(&dir),
                        )
                        .unwrap();
                    }
                })
            })
            .collect();
        for handle in handles {
            handle.join().unwrap();
        }
        assert_eq!(read_async_tasks(Some(&dir)).tasks.len(), 80);
    }

    /// A poll that finished late must not move a completed task backwards.
    #[test]
    fn a_stale_refresh_cannot_downgrade_a_terminal_status() {
        let tmp = test_temp_dir();
        let dir = tmp.path();
        track_async_task_in_batch("t", "swarm-submit", "https://a.com", None, Some(dir)).unwrap();
        update_async_task_status("t", "completed", Some(dir)).unwrap();

        let mut stale = read_async_tasks(Some(dir));
        stale.tasks[0].last_status = "processing".to_string();
        persist_async_task_refresh(&stale, Some(dir)).unwrap();

        assert_eq!(read_async_tasks(Some(dir)).tasks[0].last_status, "completed");
    }

    /// Pruning is evaluated against the on-disk entries, so an entry appended
    /// after the snapshot is neither resurrected nor dropped unseen.
    #[test]
    fn refreshing_with_a_prune_predicate_removes_only_matching_entries() {
        let tmp = test_temp_dir();
        let dir = tmp.path();
        track_async_task_in_batch("keep", "swarm-submit", "https://a.com", None, Some(dir)).unwrap();
        let snapshot = read_async_tasks(Some(dir));
        track_async_task_in_batch("late", "swarm-submit", "https://b.com", None, Some(dir)).unwrap();

        let removed =
            persist_async_task_refresh_with(&snapshot, |t| t.task_id == "keep", Some(dir)).unwrap();
        assert_eq!(removed, 1);
        let ids: Vec<String> = read_async_tasks(Some(dir))
            .tasks
            .iter()
            .map(|t| t.task_id.clone())
            .collect();
        assert_eq!(ids, vec!["late".to_string()]);
    }

    /// A state directory that cannot hold a file must fail at once, not wait out
    /// the lock timeout: the old code treated the permission error as lock
    /// contention, so every tracked task stalled for ten seconds.
    #[test]
    fn an_unwritable_store_dir_fails_fast_instead_of_waiting_for_the_lock() {
        let tmp = test_temp_dir();
        // A regular file where the state directory should be: creating the lock
        // inside it can never succeed.
        let not_a_dir = tmp.path().join("state");
        fs::write(&not_a_dir, "not a directory").unwrap();

        let started = std::time::Instant::now();
        let result = update_async_tasks(Some(&not_a_dir), |_| {});
        let elapsed = started.elapsed();

        assert!(result.is_err(), "an unwritable store dir must report an error");
        assert!(
            elapsed < std::time::Duration::from_secs(2),
            "must not wait for the {ASYNC_TASKS_LOCK_TIMEOUT:?} lock timeout, waited {elapsed:?}"
        );
    }

    /// A relocated store keeps the lock, the read and the write in the same
    /// directory: a task recorded while the configured dir refuses files lands
    /// in the fallback dir, and the task an earlier relocated write left there
    /// survives instead of being replaced by a one-entry file.
    #[test]
    fn a_relocated_store_locks_reads_and_writes_in_one_directory() {
        let tmp = test_temp_dir();
        // A regular file where the configured state dir should be: it can never
        // hold the lock file — the same refusal a read-only home directory gives.
        let primary = tmp.path().join("state");
        fs::write(&primary, "not a directory").unwrap();
        let fallback = tmp.path().join("relocated");
        fs::create_dir_all(&fallback).unwrap();
        write_task_file(
            &AsyncTaskFile {
                tasks: vec![make_listed_task("earlier", "2026-12-23T01:00:00Z", "completed")],
                tombstones: Vec::new(),
            },
            &fallback.join(ASYNC_TASKS_FILE),
        )
        .unwrap();

        let started = std::time::Instant::now();
        let store = AsyncTasksStore::relocated(&primary, &fallback).unwrap();
        assert_eq!(
            store.dir, fallback,
            "the store must operate in the writable directory"
        );

        let mut file = store.read(Some(&primary)).unwrap();
        file.tasks.push(make_listed_task(
            "later",
            "2026-12-23T01:00:01Z",
            "queued",
        ));
        store.write(&file, Some(&primary)).unwrap();
        assert!(
            started.elapsed() < std::time::Duration::from_secs(2),
            "the relocation must not wait for the {ASYNC_TASKS_LOCK_TIMEOUT:?} lock timeout"
        );
        drop(store);

        let ids: Vec<String> = read_async_tasks_at(&fallback.join(ASYNC_TASKS_FILE))
            .unwrap()
            .tasks
            .iter()
            .map(|t| t.task_id.clone())
            .collect();
        assert_eq!(
            ids,
            vec!["earlier".to_string(), "later".to_string()],
            "the relocated file must keep the task it already held"
        );
        assert!(
            !fallback.join(ASYNC_TASKS_LOCK_FILE).exists(),
            "the lock must live in, and be released from, the writable directory"
        );
    }

    /// The two homes of the store are read as one: an entry that only exists in
    /// one copy must survive, or a store relocated while the default dir was
    /// read-only would look empty.
    #[test]
    fn merging_two_copies_keeps_every_task_in_chronological_order() {
        let primary = AsyncTaskList {
            tasks: vec![
                make_listed_task("b", "2026-12-23T01:00:01Z", "processing"),
                make_listed_task("a", "2026-12-23T01:00:00Z", "completed"),
            ],
        };
        let relocated = AsyncTaskList {
            tasks: vec![make_listed_task("c", "2026-12-23T01:00:02Z", "queued")],
        };

        let merged = merge_async_tasks(&primary, &relocated);
        let ids: Vec<&str> = merged.tasks.iter().map(|t| t.task_id.as_str()).collect();
        assert_eq!(ids, vec!["a", "b", "c"], "union, ordered by submission time");
    }

    /// The further-along lifecycle label wins even when it lives in the copy the
    /// caller did not prefer, and the terminal copy donates its timestamp.
    #[test]
    fn merging_two_copies_never_downgrades_a_task() {
        let mut completed = make_listed_task("t", "2026-12-23T01:00:00Z", "completed");
        completed.completed_at = Some("2026-12-23T01:00:09Z".to_string());
        let stale = AsyncTaskList {
            tasks: vec![make_listed_task("t", "2026-12-23T01:00:00Z", "processing")],
        };
        let fresh = AsyncTaskList {
            tasks: vec![completed],
        };

        let merged = merge_async_tasks(&stale, &fresh);
        assert_eq!(merged.tasks.len(), 1);
        assert_eq!(merged.tasks[0].last_status, "completed");
        assert_eq!(
            merged.tasks[0].completed_at.as_deref(),
            Some("2026-12-23T01:00:09Z")
        );
    }

    /// On a tie the copy in the directory being written wins.
    #[test]
    fn merging_two_copies_prefers_the_written_copy_on_a_tie() {
        let mut preferred = make_listed_task("t", "2026-12-23T01:00:00Z", "processing");
        preferred.description = "preferred".to_string();
        let mut other = make_listed_task("t", "2026-12-23T01:00:00Z", "processing");
        other.description = "other".to_string();

        let merged = merge_async_tasks(
            &AsyncTaskList {
                tasks: vec![preferred],
            },
            &AsyncTaskList { tasks: vec![other] },
        );
        assert_eq!(merged.tasks[0].description, "preferred");
    }

    /// A deletion must beat a copy written before it: otherwise the union of the
    /// two copies puts the task straight back.
    #[test]
    fn a_tombstone_removes_the_task_from_the_copy_that_still_has_it() {
        let mut after_deletion = AsyncTaskFile {
            tasks: vec![make_listed_task("kept", "2026-12-23T01:00:00Z", "completed")],
            tombstones: Vec::new(),
        };
        after_deletion.record_tombstone("gone");
        let stale = AsyncTaskFile {
            tasks: vec![
                make_listed_task("kept", "2026-12-23T01:00:00Z", "completed"),
                make_listed_task("gone", "2026-12-23T01:00:01Z", "completed"),
            ],
            tombstones: Vec::new(),
        };

        let merged = merge_task_files(&after_deletion, &stale);
        let ids: Vec<&str> = merged.tasks.iter().map(|t| t.task_id.as_str()).collect();
        assert_eq!(ids, vec!["kept"], "the tombstoned task must stay deleted");
        assert_eq!(
            merged.tombstones.len(),
            1,
            "the tombstone must be carried over"
        );
    }

    /// Deleting through the public API must leave the tombstone in the file, so a
    /// copy of the store written before the deletion cannot undo it.
    #[test]
    fn a_deletion_leaves_a_tombstone_on_disk() {
        let tmp = test_temp_dir();
        let dir = tmp.path();
        track_async_task_in_batch("gone", "swarm-submit", "https://a.com", None, Some(dir))
            .unwrap();
        track_async_task_in_batch("kept", "swarm-submit", "https://b.com", None, Some(dir))
            .unwrap();

        update_async_tasks(Some(dir), |list| list.tasks.retain(|t| t.task_id != "gone")).unwrap();

        let file = read_async_tasks_at(&async_tasks_path(Some(dir))).unwrap();
        let ids: Vec<&str> = file.tasks.iter().map(|t| t.task_id.as_str()).collect();
        assert_eq!(ids, vec!["kept"]);
        assert_eq!(file.tombstones.len(), 1);
        assert_eq!(file.tombstones[0].task_id, "gone");

        let stale = AsyncTaskFile {
            tasks: vec![
                make_listed_task("gone", "2026-12-23T01:00:01Z", "completed"),
                make_listed_task("kept", "2026-12-23T01:00:00Z", "completed"),
            ],
            tombstones: Vec::new(),
        };
        let merged = merge_task_files(&file, &stale);
        assert!(
            merged.tasks.iter().all(|t| t.task_id != "gone"),
            "a stale copy must not resurrect the deleted task"
        );
    }

    /// Store files written by an older CLI have no `tombstones` key.
    #[test]
    fn a_store_file_without_tombstones_still_parses() {
        let tmp = test_temp_dir();
        let path = tmp.path().join(ASYNC_TASKS_FILE);
        let legacy = serde_json::json!({
            "tasks": vec![make_listed_task("a", "2026-12-23T01:00:00Z", "completed")],
        });
        fs::write(&path, serde_json::to_string(&legacy).unwrap()).unwrap();

        let file = read_async_tasks_at(&path).unwrap();
        assert_eq!(file.tasks.len(), 1);
        assert!(file.tombstones.is_empty());
    }

    /// Tombstones expire so the store stays bounded.
    #[test]
    fn tombstones_older_than_the_ttl_are_dropped() {
        let now = chrono::Utc::now();
        let mut file = AsyncTaskFile {
            tasks: Vec::new(),
            tombstones: vec![
                TaskTombstone {
                    task_id: "old".to_string(),
                    deleted_at: (now - chrono::Duration::days(31)).to_rfc3339(),
                },
                TaskTombstone {
                    task_id: "new".to_string(),
                    deleted_at: (now - chrono::Duration::days(1)).to_rfc3339(),
                },
            ],
        };

        file.prune_tombstones();
        let ids: Vec<&str> = file.tombstones.iter().map(|t| t.task_id.as_str()).collect();
        assert_eq!(ids, vec!["new"]);
    }

    /// The lock must never outlive the update it guards.
    #[test]
    fn the_tracking_lock_is_released_after_each_update() {
        let tmp = test_temp_dir();
        let dir = tmp.path();
        track_async_task_in_batch("a", "swarm-submit", "https://a.com", None, Some(dir)).unwrap();
        assert!(
            !dir.join(ASYNC_TASKS_LOCK_FILE).exists(),
            "the lock file must be gone once the update finished"
        );
    }

    /// `swarm list` / `crawl list` must show time-to-result without `--json`.
    #[test]
    fn format_async_task_list_renders_elapsed_column() {
        let list = AsyncTaskList {
            tasks: vec![AsyncTaskEntry {
                task_id: "waited".to_string(),
                command: "swarm-submit".to_string(),
                description: "https://a.com".to_string(),
                submitted_at: "2026-07-22T14:00:00Z".to_string(),
                last_status: "completed".to_string(),
                started_at: Some("2026-07-22T14:05:30Z".to_string()),
                completed_at: Some("2026-07-22T14:05:30.010Z".to_string()),
                duration_ms: Some(10),
                ..Default::default()
            }],
        };
        let output = format_async_task_list(&list, None, None);
        let header = output
            .lines()
            .find(|l| l.contains("TASK ID"))
            .unwrap_or_else(|| panic!("missing header:\n{output}"));
        assert!(header.contains("ELAPSED"), "header:\n{header}");
        let row = output
            .lines()
            .find(|l| l.contains("waited"))
            .unwrap_or_else(|| panic!("missing row:\n{output}"));
        assert!(row.contains("10ms"), "DURATION cell missing: {row}");
        assert!(
            row.contains("5m30s"),
            "ELAPSED cell (submitted -> completed) missing: {row}"
        );
    }

    #[test]
    fn legacy_tracker_json_without_batch_fields_still_loads() {
        // A tracker file written by an older CLI must keep working.
        let legacy = r#"{"tasks":[{"taskId":"t1","command":"swarm-submit","description":"u",
            "submittedAt":"2026-07-22T00:00:00Z","lastStatus":"completed",
            "completedAt":"2026-07-22T00:01:00Z"}]}"#;

        let list: AsyncTaskList = serde_json::from_str(legacy).expect("legacy JSON must deserialize");
        assert_eq!(list.tasks.len(), 1);
        assert_eq!(list.tasks[0].task_id, "t1");
        assert_eq!(list.tasks[0].batch_id, None);
        assert_eq!(list.tasks[0].started_at, None);
        assert_eq!(list.tasks[0].duration_ms, None);
        // Duration still derivable from submission -> completion.
        assert_eq!(task_duration_ms(&list.tasks[0]), Some(60_000));
    }

    #[test]
    fn tracker_json_round_trips_batch_fields() {
        let list = AsyncTaskList {
            tasks: vec![AsyncTaskEntry {
                task_id: "t1".to_string(),
                command: "swarm-submit".to_string(),
                description: "https://example.com".to_string(),
                submitted_at: "2026-07-22T00:00:00Z".to_string(),
                last_status: "completed".to_string(),
                completed_at: Some("2026-07-22T00:00:30Z".to_string()),
                batch_id: Some("batch-42".to_string()),
                started_at: Some("2026-07-22T00:00:10Z".to_string()),
                duration_ms: Some(20_000),
            }],
        };

        let json = serde_json::to_string(&list).unwrap();
        assert!(json.contains("\"batchId\":\"batch-42\""));
        let restored: AsyncTaskList = serde_json::from_str(&json).unwrap();
        assert_eq!(restored.tasks[0].batch_id.as_deref(), Some("batch-42"));
        assert_eq!(task_duration_ms(&restored.tasks[0]), Some(20_000));
    }

    #[test]
    fn test_summarize_empty_returns_empty_string() {
        let result = summarize_async_tasks(&[]);
        assert_eq!(result, "");
    }

    #[test]
    fn test_summarize_all_queued() {
        let tasks = vec![entry("swarm-submit", ""), entry("swarm-query", "queued")];
        let result = summarize_async_tasks(&tasks);
        assert!(result.contains("2 total"));
        assert!(result.contains("2 queued"));
    }

    #[test]
    fn test_summarize_all_completed() {
        let tasks = vec![
            entry("agent", "completed"),
            entry("crawl", "completed"),
            entry("swarm", "completed"),
        ];
        let result = summarize_async_tasks(&tasks);
        assert!(result.contains("3 total"));
        assert!(result.contains("3 completed"));
        assert!(!result.contains("queued"));
        assert!(!result.contains("processing"));
    }

    #[test]
    fn test_summarize_mixed_distribution() {
        let tasks = vec![
            entry("swarm-submit", "completed"),
            entry("swarm-submit", "completed"),
            entry("swarm-query", "completed"),
            entry("swarm-query", "completed"),
            entry("swarm-query", "failed (timeout)"),
            entry("swarm-query", "failed (timeout)"),
            entry("swarm-submit", "processing"),
            entry("swarm-submit", "processing"),
            entry("swarm-submit", "processing"),
            entry("swarm-query", "queued"),
        ];
        let result = summarize_async_tasks(&tasks);
        assert!(result.contains("10 total"));
        assert!(result.contains("4 completed"));
        assert!(result.contains("2 failed"));
        assert!(result.contains("3 processing"));
        assert!(result.contains("1 queued"));
    }

    #[test]
    fn test_summarize_unknown_labels_grouped_as_other() {
        let tasks = vec![entry("crawl", "CREATED"), entry("crawl", "OK")];
        let result = summarize_async_tasks(&tasks);
        assert!(result.contains("2 total"));
        assert!(result.contains("2 other"));
    }

    #[test]
    fn test_summarize_failed_prefix_variations() {
        let tasks = vec![
            entry("agent", "failed (timeout)"),
            entry("agent", "failed (error)"),
            entry("agent", "failed (not found)"),
        ];
        let result = summarize_async_tasks(&tasks);
        assert!(result.contains("3 total"));
        assert!(result.contains("3 failed"));
    }

    fn loop_state_sample(tokens: Vec<String>) -> LoopState {
        LoopState {
            task_tokens: tokens,
            mode: "subcommand".to_string(),
            interval_secs: 10,
            count: Some(2),
            timeout_secs: None,
            iterations_completed: 1,
            started_at: "2026-01-01T00:00:00Z".to_string(),
            updated_at: "2026-01-01T00:00:10Z".to_string(),
            status: "running".to_string(),
            worker_pid: Some(std::process::id()),
        }
    }

    #[test]
    fn test_list_loop_states_default_and_named() {
        let tmp = test_temp_dir();
        write_loop_state(
            &loop_state_sample(vec!["eval".to_string(), "1+1".to_string()]),
            Some(tmp.path()),
            None,
        )
        .unwrap();
        write_loop_state(
            &loop_state_sample(vec!["goto".to_string(), "https://example.com".to_string()]),
            Some(tmp.path()),
            Some("watch"),
        )
        .unwrap();

        let entries = list_loop_states(Some(tmp.path()));
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0].name, "default");
        assert_eq!(entries[0].task, "eval 1+1");
        assert_eq!(entries[1].name, "watch");
        assert_eq!(entries[1].task, "goto https://example.com");
    }

    // -------------------------------------------------------------------
    // Loop worker ownership and the stop sentinel (issues 122234#1/#3)
    // -------------------------------------------------------------------

    #[test]
    fn worker_pid_round_trips_and_survives_older_state_files() {
        let tmp = test_temp_dir();
        let mut state = loop_state_sample(vec!["eval".to_string()]);
        state.worker_pid = Some(4242);
        write_loop_state(&state, Some(tmp.path()), Some("owned")).unwrap();
        assert_eq!(
            read_loop_state(Some(tmp.path()), Some("owned"))
                .expect("state")
                .worker_pid,
            Some(4242)
        );

        // A state file written before the field existed still parses.
        let legacy = tmp.path().join("loops").join("legacy.json");
        std::fs::create_dir_all(legacy.parent().unwrap()).unwrap();
        std::fs::write(
            &legacy,
            r#"{"taskTokens":["eval","1+1"],"mode":"subcommand","intervalSecs":10,
                "iterationsCompleted":1,"startedAt":"2026-01-01T00:00:00Z",
                "updatedAt":"2026-01-01T00:00:10Z","status":"running"}"#,
        )
        .unwrap();
        let parsed = read_loop_state(Some(tmp.path()), Some("legacy")).expect("legacy state");
        assert_eq!(parsed.worker_pid, None);
        assert_eq!(parsed.status, "running");
    }

    #[test]
    fn live_loop_worker_pid_distinguishes_a_live_pid_from_a_stale_one() {
        let tmp = test_temp_dir();
        // The test process itself is alive.
        let mut state = loop_state_sample(vec!["eval".to_string()]);
        state.worker_pid = Some(std::process::id());
        write_loop_state(&state, Some(tmp.path()), Some("live")).unwrap();
        assert_eq!(
            live_loop_worker_pid(Some(tmp.path()), Some("live")),
            Some(std::process::id())
        );

        // A PID that cannot exist (0 is never a user process) is not live, so
        // `--resume` may spawn a worker for that loop.
        let mut stale = loop_state_sample(vec!["eval".to_string()]);
        stale.worker_pid = Some(0);
        write_loop_state(&stale, Some(tmp.path()), Some("stale")).unwrap();
        assert_eq!(live_loop_worker_pid(Some(tmp.path()), Some("stale")), None);
        assert!(!is_process_alive(0));
        assert!(is_process_alive(std::process::id()));
    }

    #[test]
    fn stop_sentinel_is_independent_of_the_state_file() {
        let tmp = test_temp_dir();
        write_loop_state(
            &loop_state_sample(vec!["eval".to_string()]),
            Some(tmp.path()),
            Some("guarded"),
        )
        .unwrap();
        assert!(!loop_stop_requested(Some(tmp.path()), Some("guarded")));

        let sentinel = request_loop_stop(Some(tmp.path()), Some("guarded"), "stop").unwrap();
        assert!(sentinel.ends_with("guarded.stop"), "{}", sentinel.display());
        assert!(loop_stop_requested(Some(tmp.path()), Some("guarded")));
        // The stop signal must survive the progress file being cleared, which is
        // what let a mid-sleep worker revive a stopped loop before.
        clear_loop_state(Some(tmp.path()), Some("guarded"));
        assert!(loop_stop_requested(Some(tmp.path()), Some("guarded")));

        clear_loop_stop_request(Some(tmp.path()), Some("guarded"));
        assert!(!loop_stop_requested(Some(tmp.path()), Some("guarded")));

        // The default loop gets its own sentinel next to loop-state.json.
        request_loop_stop(Some(tmp.path()), None, "stop-all").unwrap();
        assert!(loop_stop_requested(Some(tmp.path()), None));
        assert!(tmp.path().join("loop-state.stop").exists());
        clear_loop_stop_request(Some(tmp.path()), None);
        assert!(!loop_stop_requested(Some(tmp.path()), None));
    }

    #[test]
    fn test_loop_state_path_points_at_existing_named_file() {        let tmp = test_temp_dir();
        write_loop_state(
            &loop_state_sample(vec!["eval".to_string()]),
            Some(tmp.path()),
            Some("monitor"),
        )
        .unwrap();
        let path = loop_state_path(Some(tmp.path()), Some("monitor"));
        assert!(path.exists());
        assert!(path.ends_with("monitor.json"));
    }

    #[test]
    fn test_loop_state_path_default_when_missing() {
        let tmp = test_temp_dir();
        // No state written: path still resolves to the primary location.
        let path = loop_state_path(Some(tmp.path()), None);
        assert!(!path.exists());
        assert!(path.ends_with("loop-state.json"));
    }
}
