# Browser behavior modules — replaceable stealth and interaction humanization

Browser4 splits the two "look like a human" layers out of the driver:

| Layer | Contract | Default implementation |
|---|---|---|
| **Browser stealth** — what the browser *is* (launch flags, user agent, fingerprint, document-start patches, CDP emulation) | `BrowserStealthProvider` | `browser4-behavior-default` (`DefaultBrowserStealthProvider`) |
| **Interaction humanization** — how input *behaves in time and space* (button hold, pointer trajectory, click jitter, typing pace, drag pacing) | `InteractionHumanizer` | `browser4-behavior-default` (`DefaultInteractionHumanizer`) |

The current behavior is the **default (community) implementation** and is unchanged. A
professional or custom edition is a separate module that implements the same SPI and replaces
the default module on the classpath.

## Module layout

```
browser4-core/
  browser4-behavior-api/        # SPI only: contracts, types, registry, no implementation
    ai.platon.browser4.behavior.BrowserBehavior            # provider registry / selection
    ai.platon.browser4.behavior.BrowserBehaviorEdition     # "default" | "professional" | "custom"
    ai.platon.browser4.behavior.stealth.BrowserStealthProvider
    ai.platon.browser4.behavior.humanization.InteractionHumanizer
  browser4-behavior-default/    # the current behavior, moved here verbatim
    DefaultBrowserStealthProvider + Browser4UserAgent + Browser4Extensions
    DefaultInteractionHumanizer
    META-INF/services/...                                  # ServiceLoader registration
  browser4-behavior-ghostcursor/ # alternative humanizer: ghost-cursor trajectory model
    GhostCursorInteractionHumanizer (id `ghostcursor`, priority 0)
    GhostCursorTrajectory + GhostCursorMath + GhostCursorIdlePlanner
    META-INF/services/...                                  # ServiceLoader registration
  browser4-browser/             # driver: API (compile) + both behaviors (runtime)
  browser4-protocol/            # launch funnel: calls the stealth provider
```

`browser4-browser` compiles against the API only. The default implementation is a **runtime**
dependency, so no production class references it by name — replacing it is a classpath change,
not a code change.

The page-world stealth payload lives in `browser4-behavior-default` as
`src/main/resources/js/browser4-stealth.js` and is delivered by
`DefaultBrowserStealthProvider.documentStartScripts()`. It is **not** a classpath shadow of the
base library's `js/stealth.js`: the base resource stays untouched on the classpath and its
registration is always suppressed by `baselinePageWorldScriptsEnabled = false`. A professional
or custom edition replaces the provider and contributes its own page-world layer through
`documentStartScripts` — no classpath shadowing is involved anywhere.

## Where the seams are

| Hook | Called from | What a provider can do |
|---|---|---|
| `applyLaunchOptions(context)` | `DefaultBrowserFactory.launch()` — the single funnel every session, pooled and legacy launch goes through | mutate `ChromeOptions` before Chrome starts: user agent, `--disable-extensions`, fingerprint flags, proxy consistency, arbitrary launch arguments. The context carries the resolved `browser.channel`, so a provider can leave a fingerprint browser alone |
| `baselinePageWorldScriptsEnabled(context)` | `Browser4WebDriver` constructor, before the tab's first document | allow or suppress the base library's `js/stealth.js` registration. The driver turns the answer into a `BrowserProtocol` decorator. The default edition returns `false` because it owns the page-world payload through `documentStartScripts` |
| `documentStartScripts(context)` | `Browser4WebDriver.ensureStealthApplied()`, before the first navigation | return scripts registered with `Page.addScriptToEvaluateOnNewDocument`; they run before any page script. The default edition returns its guarded `js/browser4-stealth.js` payload when stealth applies |
| `onDriverReady(driver)` | same hook, once per driver with the tab attached | CDP emulation a page script cannot provide: `Emulation.setUserAgentOverride`, `setLocaleOverride`, `setTimezoneOverride`, `setDeviceMetricsOverride`, permission/WebRTC policy, … |
| `pointerMove`, `clickPoint`, `pressHoldMillis`, `multiClickGapMillis`, `keyPressDelayMillis`, `typeCharDelayMillis`, `dragPlan` | the click/type/press/drag overrides in `Browser4WebDriver` | pacing and pointer geometry. The driver still decides *which* CDP call to use and keeps the trusted-input verification, dialog handling, frame checks and DOM fallbacks |
| `idleMove(request)` | `Browser4WebDriver.wanderOnce()`, from the driver-scoped idle coroutine that starts on the first input when `browser.behavior.humanization.idle.enabled=true` | where the pointer drifts after an idle period, and how long it rests there. Returning `null` (the SPI default) means "this provider has no idle behaviour", and the driver stops the coroutine instead of polling forever |

Deliberately **not** in the SPI (they are correctness, not styling): trusted CDP input and its
fallbacks, dialog handling, frame resolution, focus emulation, and the base library's
`--disable-blink-features=AutomationControlled` launch flag.

## Selection

Providers are discovered with `java.util.ServiceLoader`. The registry resolves in this order:

1. the id configured in `browser.behavior.stealth.provider` /
   `browser.behavior.humanization.provider` (case-insensitive);
2. otherwise the installed provider with the highest `priority` (ties broken by `id`, so the
   choice is stable across JVM runs);
3. otherwise a neutral, fully functional fallback — the base library's defaults for stealth,
   upstream timing for interactions — and a warning.

```properties
# application.properties or -D JVM option; empty = highest priority
browser.behavior.stealth.provider=
browser.behavior.humanization.provider=
```

The active implementation is announced once at first use:

```
Browser behavior: stealth=default [default], humanization=default [default]
```

An unknown id is not fatal: the highest-priority provider is used and one warning names the
configured and the effective id. `BrowserBehavior.installedStealthProviders()` /
`installedHumanizers()` expose the discovered providers for diagnostics.

## Building a professional / custom edition

1. Create a module that depends on `browser4-behavior-api`.
2. Implement `BrowserStealthProvider` and/or `InteractionHumanizer`.
   - `id` is public API (it is what deployments pin in configuration).
   - `edition` is informational — use `BrowserBehaviorEdition.PROFESSIONAL` / `CUSTOM`.
   - `priority` must be > 0 if the module is installed *next to* the default one.
   - `applyLaunchOptions` must never override a decision the caller/configuration already made.
   - A humanizer must keep interactions semantically identical: stay inside the element box,
     return `steps >= 1` and non-negative delays, and return exactly 4 drag delays for a center
     drop and 6 for a positioned one.
3. Register the implementation:

   ```
   src/main/resources/META-INF/services/ai.platon.browser4.behavior.stealth.BrowserStealthProvider
   src/main/resources/META-INF/services/ai.platon.browser4.behavior.humanization.InteractionHumanizer
   ```

   (one FQCN per line; both SPI types are independent, so an edition may replace only one).
4. For the page-world layer, return scripts from `documentStartScripts()` — the driver registers
   them directly on the tab protocol with `Page.addScriptToEvaluateOnNewDocument`. No classpath
   shadowing is needed (or supported by the bundle audit, which rejects duplicate `js/*.js`
   providers).
5. In the product build, **exclude `browser4-behavior-default`** so only one policy module is on
   the classpath. The registry warns when it sees an edition provider next to the community one.

A skeleton:

```kotlin
class ProHumanizer : InteractionHumanizer {
    override val id = "pro"
    override val edition = BrowserBehaviorEdition.PROFESSIONAL
    override val priority = 100

    override fun pointerMove(request: PointerMoveRequest, delays: DelaySource) =
        PointerMovePlan(steps = bezierSteps(request), delayMillis = delays.delayMillis("move"))

    // ... the remaining decisions
}
```

## Shipping the edition as an external jar

An edition does not have to be a compile-time dependency of the product: drop its jar into the
host's `plugins/` directory and `PluginClasspathEnhancer` (called from every product `main()`
before Spring starts) wraps the classpath in a `URLClassLoader`, installs it as the
thread-context loader and registers it with
`BrowserBehavior.registerProviderClassLoader(...)`.

That registration is what makes the SPI file inside the jar reachable: the registry asks its own
defining loader **and** the thread-context loader **and** every registered loader, then merges
the results by provider id (a wrapping loader also sees its parent's modules, so the same
implementation is found twice). `PluginClasspathEnhancer.close()` unregisters the loader, so the
providers it contributed disappear with the jars.

- A jar **without** `META-INF/browser4-plugin.json` is loaded as-is; a jar **with** one is
  subject to `PluginLoadPolicy` (`defaultEnabled: false` = opt-in) and `PluginCompatibility`
  (`sdkVersion` major check).
- Version alignment matters: the jar must be built against a `browser4-behavior-api` that is the
  same major as the host's and not newer (an edition that calls `PointerMovePlan.waypoints` or
  `InteractionHumanizer.idleMove` fails with `NoSuchMethodError` on an older host). The manifest
  `sdkVersion` is checked for exactly this reason.
- Tests: `BehaviorPluginDiscoveryTest` (loader registration / TCCL / dedupe) in
  `browser4-browser`, and `PluginBehaviorDiscoveryTest` (`plugins/` → `enhance` → discovery →
  `close`) in `browser4-boot`.

## Behavior contract of the default edition

The default module is the historical behavior, moved — not retuned:

- **Launch:** headless launches get the reduced `--user-agent` (no `HeadlessChrome` token);
  `browser.extensions.inherit=false` adds `--disable-extensions`. Headed launches and an explicit
  user agent are left alone. The master switch `browser.stealth.enabled=false` and a
  fingerprint-browser channel (`browser.channel=ego-lite` / `open --channel ego-lite`) suppress
  the user-agent rewrite; the extension policy still applies.
- **Page world:** the conditional payload in `browser4-behavior-default`'s
  `js/browser4-stealth.js` — the vendored puppeteer-extra-plugin-stealth bundle runs only when
  `navigator.webdriver === true` (a CDP-driven browser), never on a launch that reports `false`.
  The provider returns it from `documentStartScripts()` unless `browser.stealth.enabled=false`
  or the session runs on a fingerprint-browser channel; the base library's `js/stealth.js`
  baseline is always suppressed (`baselinePageWorldScriptsEnabled = false`).
- **Pointer:** ~20 px per step, 3–30 steps, 8–16 ms per step; click points nudged up to ±2 px,
  clamped inside the element box.
- **Pacing:** `click` bucket for button hold and multi-click gaps, `press` bucket for key presses,
  `type` bucket per character and doubled for a surrogate pair.
- **Drag:** press/release points jittered ±2 px (center drops only), 120–300 ms between events,
  4 delays for a center drop and 6 for a positioned one.

Human-like input (the whole humanization contract below) is deliberately **not** gated by
`browser.stealth.enabled`: it is the automation style, not a stealth patch, and a fingerprint
browser still needs it.

The defaults are pinned by unit tests in each module:

```bash
mvn test -pl browser4-core/browser4-behavior-api
mvn test -pl browser4-core/browser4-behavior-default
mvn test -pl browser4-plugins/browser4-behavior-ghostcursor
mvn test -pl browser4-core/browser4-browser -Dtest='Browser4WebDriverTest'
# real browser (Chrome required): trusted pointer trail, press hold, idle drift
mvn test -pl browser4-core/browser4-browser -Dtest=GhostCursorPointerE2ETest -D"surefire.excludedGroups="
```

`PageWorldStealthPayloadTest` (in `browser4-behavior-default`) pins the provider payload: it
reads `/js/browser4-stealth.js` back from the classpath and fails if the guard, the vendored
bundle or the provenance disappears.

## The `ghostcursor` provider

`browser4-behavior-ghostcursor` is a second `InteractionHumanizer`, ported from
[Xetera/ghost-cursor](https://github.com/Xetera/ghost-cursor). It is shaped like an edition
(`edition = CUSTOM`, ServiceLoader-registered), but it ships **next to** the default module with
`priority = 0`. Selection is by `priority` then `id`, so `default` still wins; installing the
module changes nothing until a deployment pins it:

```properties
browser.behavior.humanization.provider=ghostcursor
```

`browser4-browser` carries it as a `runtime` dependency, so pinning it is a configuration change,
not a build change.

### What it changes

| Seam | Default edition | `ghostcursor` |
|---|---|---|
| `pointerMove` | `<20` px per step, 3–30 steps, uniform 8–16 ms per step | cubic Bézier with random normal-line anchors (spread 2–200 px), Fitts-law step count (`2·log2(distance/width+1)`), arc-length timing warped by smoothstep (`f²(3-2f)`), ~1.8 px/ms; above 500 px the path first overshoots to a random point on a 120 px disc around the target, then converges with spread shrunk to 10 px. Emitted as `PointerMovePlan.waypoints`, one `Input.dispatchMouseEvent` per point |
| `clickPoint` | ±2 px around the box centre, clamped inside the box | uniform random point anywhere in the box, inset 1 px from the edges. The 1 px inset is a deliberate deviation: ghost-cursor's raw `[x, x+width]` range can land on the 1-px border, which hits a different element than the box interior |
| `idleMove` | not implemented (`null`) | a uniform random point in the viewport plus a 0–2000 ms rest, gated by `browser.behavior.humanization.idle.enabled` (see below) |
| `pressHoldMillis`, `multiClickGapMillis`, `keyPressDelayMillis`, `typeCharDelayMillis` | `click` / `press` / `type` buckets | the same buckets. This is a deliberate deviation: ghost-cursor presses for 0 ms, which produces `mousedown`/`mouseup` in the same millisecond and is a strong automation signal |
| `dragPlan` | ±2 px jitter on center drops, 4 / 6 delays | identical, reusing the module's own random source |

### Idle pointer wander

The driver, not the humanizer, owns the coroutine — the humanizer only answers "where to". It is
**off by default** because a pointer that moves without a command is observable behaviour, and it
only runs when the active humanizer returns a plan from `idleMove`:

```properties
# off by default; also requires a humanizer that implements idleMove (ghostcursor does)
browser.behavior.humanization.idle.enabled=false
# no input for this long before the first wander; re-checked every 500 ms
browser.behavior.humanization.idle.threshold.ms=3000
```

The clock is reset by every input entry point (`click`, `type`, `press`, `wheel`, `drag`,
`mouseMove`), the wander uses the same trajectory as a real move, and a closed page or a failed
RPC stops the loop quietly — a cosmetic drift must never surface as an interaction error.

### Trajectory representation

`PointerMovePlan` keeps `steps`/`delayMillis` for the uniform case and gains
`waypoints: List<MoveWaypoint> = emptyList()`. When the list is non-empty the driver dispatches
one `moveTo` per waypoint with the per-point delay, which is what makes variable speed and
overshoot expressible at all. An empty list is the old behaviour, so existing providers are
unaffected. `PointerMoveRequest.targetWidth` carries the element width for Fitts; `0.0` means
"unknown" and the planner substitutes 100 px.

## Migration note

The two launch-time stealth policies moved with their implementation:

| Before | After |
|---|---|
| `ai.platon.pulsar.chrome.Browser4UserAgent` | `ai.platon.browser4.behavior.defaults.stealth.Browser4UserAgent` |
| `ai.platon.pulsar.chrome.Browser4Extensions` | `ai.platon.browser4.behavior.defaults.stealth.Browser4Extensions` |

They are implementation details of the default edition now; product code goes through
`BrowserBehavior.stealth(...)` instead. Code that called them directly must depend on
`browser4-behavior-default` explicitly (it is a *runtime* dependency of `browser4-browser`, so
it is not on a consumer's compile classpath).
