# Browser integration layer — pluggable binary resolvers

Browser4 routes every browser launch (Chrome / Ego Lite / Edge / Brave / Lightpanda / …)
through a single entry point, the **browser integration layer**. The factory and the
underlying launcher never hard-code a branch per browser — they delegate to a registry of
`BrowserBinaryResolver` implementations.

## Why this layer exists

Before the resolver SPI, adding a new Chromium-derived browser meant:

1. add a `when (browserType)` branch in the launch factory,
2. add platform-specific install-dir search logic,
3. decide whether Browser4's own stealth layer (stealth.js + UA rewrite) should apply,
4. remember to harden the profile (WebRTC policy, …) if needed.

Steps 2–4 are **browser-specific concerns** that leak across modules. The integration layer
pulls them into one place.

## Core interface

```kotlin
interface BrowserBinaryResolver {
    val id: String                          // stable id, e.g. "chrome", "ego-lite"
    val channelAliases: Set<String>         // lowercase aliases that route to this resolver
    val stealthInjectable: Boolean          // false for fingerprint browsers

    fun resolveBinary(config: ImmutableConfig?): Path?
    // null → "let the launcher search with its default logic"

    fun postLaunchHook(userDataDir: Path) {} // profile hardening hook, optional
}
```

Four extension points per browser — and that is the entire SPI.

## Three-tier registration

`BrowserBinaryResolverRegistry` picks a resolver in three stages, so most new browsers need
**no Kotlin code and no recompilation**:

| Tier | Source | Use case |
|---|---|---|
| **Config-driven** | `browser.channels` + `browser.channel.<name>.*` properties | Any Chromium-derived browser whose launch needs are covered by the built-in knobs (aliases / binary lookup / stealth flag / profile JSON write) |
| **ServiceLoader jar** | Separate `browser4-browser-*` module with `META-INF/services/ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolver` | Custom binary search logic, non-Chromium CDP launchers, or profile hardening that the config DSL cannot express. One jar per browser — add one dependency, enable the browser |
| **Code fallback** | `DefaultChromiumBinaryResolver` hard-coded in core | Chrome only. Kept as the last-resort default channel |

Resolution order: Config → ServiceLoader → fallback. Same `id` drops the lower-priority entry.

### Registering a new browser via config (no code)

Typical use: Microsoft Edge, Vivaldi, any custom Chromium build.

```properties
browser.channels += edge

browser.channel.edge.aliases = edge, msedge, microsoft-edge
browser.channel.edge.stealth.injectable = true
browser.channel.edge.binary.path =
browser.channel.edge.binary.install-dirs = \
    ${ProgramFiles}\Microsoft\Edge\Application\msedge.exe, \
    ${ProgramFiles(x86)}\Microsoft\Edge\Application\msedge.exe, \
    ${LOCALAPPDATA}\Microsoft\Edge\Application\msedge.exe
browser.channel.edge.post-launch.action = none
```

All string values support `${xxx}` placeholder expansion (config → system property → env,
with `${name:-default}` fallback).

Post-launch actions exposed by the config DSL:

| Action | Effect |
|---|---|
| `none` | nothing |
| `webrtc_policy` | writes `webrtc.ip_handling_policy = disable_non_proxied_udp` (override with `browser.channel.<name>.post-launch.webrtc.policy`) |
| `write_json_key` | writes an arbitrary dotted JSON key into `userDataDir/Default/Preferences` via `json-path` + `json-value` |

### Registering a new browser via ServiceLoader jar

Use this when the config DSL is insufficient — for example, Ego Lite is a fingerprint browser
that ships its own anti-detection and rejects `stealth.js` injection (`stealthInjectable =
false`), and needs a platform-specific install-dir search order plus a WebRTC policy hardened
at launch time.

Each browser gets its own `browser4-browser-<id>` submodule. The jar must carry:

```
browser4-browser-egolite/
├── pom.xml                          # parent: browser4-core; dep: browser4-protocol
└── src/
    ├── main/kotlin/.../EgoLiteBinaryResolver.kt
    └── main/resources/META-INF/services/
        └── ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolver   # 类全名一行
```

A minimal resolver:

```kotlin
class EgoLiteBinaryResolver : BrowserBinaryResolver {
    override val id = "ego-lite"
    override val channelAliases = setOf("ego-lite", "egolite", "ego lite", "ego")
    override val stealthInjectable = false   // fingerprint browser — do not inject stealth.js

    override fun resolveBinary(config: ImmutableConfig?): Path? { /* custom search */ }
    override fun postLaunchHook(userDataDir: Path) { /* write WebRTC policy */ }
}
```

Add one line to `browser4-core/pom.xml` (module) and one dependency in `browser4-apps/browser4-bundle/pom.xml` — no source change in core, no recompilation of existing modules. The registry picks it up via `ServiceLoader.load(BrowserBinaryResolver::class.java)` on next startup.

## Unified launch factory

`DefaultBrowserFactory.launch()` is the single entry point. Its body is short and deliberately
browser-agnostic:

```
session config
  └─ read browser.channel
       └─ Registry.select(channel)          // routes to correct resolver
            ├─ BrowserBehavior.stealth(...) // conditional: resolver.stealthInjectable
            ├─ resolver.postLaunchHook()    // profile hardening
            └─ ChromeLauncher.launch(
                 resolver.resolveBinary())  // unified launcher
```

The factory does **not** hard-code `if (browser == EGO_LITE)`. It asks the resolver "should I
inject stealth?", "where is the binary?", and "do you need to touch the profile before I
launch?", and that is all.

## Currently registered browsers

| Channel | Source | stealthInjectable | Notes |
|---|---|---|---|
| `chrome` | built-in code (DefaultChromiumBinaryResolver) | ✅ | default channel; binary resolved by the external library |
| `ego-lite` | `browser4-browser-egolite` jar (ServiceLoader) | ❌ | fingerprint browser; WebRTC policy hardened in `postLaunchHook` |
| `cloakbrowser` | `browser4-browser-cloakbrowser` jar (ServiceLoader) | ❌ | stealth Chromium with source-level fingerprint patches; binary is user-supplied (`cloakbrowser.path` → `CLOAKBROWSER_BINARY_PATH` → newest `~/.cloakbrowser/chromium-*`), never downloaded or redistributed |
| `lightpanda` | `browser4-browser-lightpanda` jar (ServiceLoader) | ✅ | Rust browser (non-Chromium kernel) |
| `moli` | `browser4-browser-moli` jar (ServiceLoader) | ✅ | Rust browser (non-Chromium kernel) |
| `obscura` | `browser4-browser-obscura` jar (ServiceLoader) | ❌ | anti-detection built-in; disables stealth.js injection |
| `blood` | `browser4-browser-blood` jar (ServiceLoader) | ✅ | non-Chromium engine with no built-in stealth; compatibility bridge and limits in [browser-blood.md](../skills/browser4-cli/references/browser-blood.md) |
| `brave` | `browser4-browser-brave` jar (ServiceLoader) + config optional | ✅ | Chromium fork; install-dirs declared in `application.properties` |
| `edge`, `vivaldi`, … | config template (commented) | ✅ | drop-in: uncomment the config block, no rebuild |

### Blood's CDP compatibility bridge

The `browser4-browser-blood` plugin answers only exact `Security.enable` locally under
`ai.platon.pulsar.browser.compat.patch.blood` (Blood rejects it with `-32601`) and registers
a `CdpBrowserConnector` for Blood's supported browser-level WebSocket. Supported attach
forms, unsupported-URL behavior, and HTTP-port-only limits are documented in
[browser-blood.md](../skills/browser4-cli/references/browser-blood.md). No core or
base-library code is changed and Chrome remains the default browser.

## Design intent

The layer exists to keep two concerns separate:

- **"what are we launching?"** — browser-specific details (binary path, stealth policy,
  profile hardening) → live in resolvers, selected by channel alias.
- **"how do we launch it?"** — CDP attach, ChromeDriver bootstrap, session management → live
  in the unified factory / launcher.

Other modules query the registry for channel properties (`Registry.stealthAppliesTo(channel)`,
`Registry.isFingerprintBrowserChannel(channel)`) instead of string-matching browser names, so
new channels keep the rest of the codebase zero-touch.
