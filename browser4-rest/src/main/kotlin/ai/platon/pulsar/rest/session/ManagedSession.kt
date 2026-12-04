package ai.platon.pulsar.rest.session

import ai.platon.pulsar.agentic.AgenticSession
import ai.platon.pulsar.agentic.PerceptiveAgent
import ai.platon.pulsar.agentic.tools.ToolErrorCode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Container for session-related objects.
 *
 * The driverMutex ensures that WebDriver operations are executed serially, not in parallel.
 * This is critical because WebDriver methods must not be called concurrently.
 *
 * @property sessionId The REST-level session id, which is distinct with [AgenticSession.uuid]
 * @property agenticSession The managed [AgenticSession]
 * @property capabilities The capabilities used to create the [AgenticSession]
 */
data class ManagedSession(
    val sessionId: String,
    val agenticSession: AgenticSession,
    /**
     * The capabilities used to create the [AgenticSession].
     *
     * Mutable because session reuse through `computeIfAbsent` can carry a
     * new caller-requested [PROFILE_MODE_CAPABILITY] override that must be
     * observable via `getSession` — the normalized map from
     * `PulsarSessionManager.normalizeCapabilities` is always the source of
     * truth when it differs from what the session was first created with.
     */
    var capabilities: Map<String, String?>?,
    var url: String? = null,
    var status: SessionStatus = SessionStatus.ACTIVE,
    /** Explicit session kind — drives ownership and lifecycle decisions. */
    val kind: SessionKind = SessionKind.BROWSER4_LAUNCHED,
    val createdAt: Long = System.currentTimeMillis(),
    var lastAccessedAt: Long = System.currentTimeMillis(),
    /** The browser channel the user REQUESTED when attaching (e.g. "msedge"). */
    var attachChannel: String? = null,
    /** Identity of the browser that ACTUALLY connected (extension relay / CDP). */
    var browserIdentity: BrowserIdentity? = null,
    /**
     * What the CDP attach actually observed: the verified endpoint, the page
     * targets that were there, and whether the endpoint already belonged to
     * another session. Recorded so the attach response (and `list`) can report
     * which browser the session drives instead of leaving the caller to guess
     * from the port it asked for.
     */
    var attachEvidence: AttachEvidence? = null,
) {
    val mutex: Mutex = Mutex()

    /**
     * When [PulsarSessionManager.checkHealthy] last produced a verdict for this session
     * (epoch ms; 0 = never checked), and that verdict.
     *
     * Tool dispatch resolves a session's health immediately before the CDP liveness gate, and
     * both used to probe the browser and the driver. `PulsarWebDriver.healthy()` is a CDP
     * `Target.getTargets` round trip, so repeating the probe here doubled the health cost of
     * every command. The gate trusts a verdict this fresh instead.
     */
    @Volatile
    var healthCheckedAtMs: Long = 0

    /** The last [checkHealthy] verdict; only meaningful with [healthCheckedAtMs]. */
    @Volatile
    var lastHealthOk: Boolean = false

    val driver get() = agenticSession.getOrCreateBoundDriver()
    val agent: PerceptiveAgent get() = agenticSession.companionAgent

    /** Convenience: does this session own its browser lifecycle? */
    val ownsBrowser: Boolean get() = kind.ownsBrowser

    suspend inline fun <R> withLock(block: ManagedSession.() -> R): R {
        return mutex.withLock(null) {
            this.block()
        }
    }
}

/**
 * What a CDP attach observed at the endpoint it bound.
 *
 * `attach --cdp chrome` resolves a channel name to the first endpoint that
 * answers, which can be a browser another session opened (or a leftover from an
 * earlier run) rather than the one the caller just created. The backend cannot
 * change that choice — the client owns channel resolution — but it can state
 * exactly what it verified, so the client never has to present a wrong-browser
 * bind as if it were the intended one.
 *
 * @property endpoint the normalized endpoint that was probed and bound
 * @property port the CDP port that was probed and bound
 * @property verifiedBrowser the `Browser` product `/json/version` reported
 * @property pageTargetCount how many `page` targets the endpoint advertised
 * @property pageTargetUrls their addresses, in discovery order
 * @property ownedBySessionId the live session that already drove this port, when
 *   there is one — the observed conflict, not a guess
 * @property reboundFromPort the port this session was bound to before this
 *   attach, when the attach moved it
 * @property createdTab true when Browser4 created the first page tab because the
 *   endpoint advertised none and the caller passed `--create-tab`. The page
 *   counts above stay the OBSERVED pre-attach values, so a caller can tell "the
 *   browser had nothing to drive and we opened one blank tab" apart from "the
 *   browser already had a page".
 */
data class AttachEvidence(
    val endpoint: String,
    val port: Int,
    val verifiedBrowser: String? = null,
    val pageTargetCount: Int = 0,
    val pageTargetUrls: List<String> = emptyList(),
    val ownedBySessionId: String? = null,
    val reboundFromPort: Int? = null,
    val createdTab: Boolean = false,
)

/**
 * Why a tool call against a CDP-attached session cannot proceed, and which
 * stable [ToolErrorCode] says so.
 *
 * The two ways an attached session becomes undrivable look alike in prose and
 * are nothing alike in fact: the browser process is gone (only re-attaching to
 * a new endpoint helps), or the browser is fine and only the tab/driver link
 * died (Browser4 rebinds to another live tab, and reports this only when none
 * could be bound — the browser was never at risk).
 * Reporting both as "the browser was closed or crashed" sent users hunting for a
 * crash that never happened (attach-remote-debug#4), so the code travels beside
 * the message and a client never has to infer the condition from wording.
 *
 * @property message the user-facing explanation and recovery
 * @property code [ToolErrorCode.ENDPOINT_UNREACHABLE] when the browser itself is
 *   gone, [ToolErrorCode.ENDPOINT_NO_PAGE_TARGETS] when it is alive but no page
 *   tab could be bound
 */
data class AttachLivenessFailure(
    val message: String,
    val code: ToolErrorCode,
)

/**
 * Identity of the real browser behind an attached session.
 *
 * For extension-attached sessions this is derived from the WebSocket handshake
 * User-Agent (Chrome vs Edge vs other Chromium brands — the Origin header
 * cannot distinguish them because the extension id is identical across
 * browsers).  For CDP-attached sessions it comes from `/json/version`'s
 * `Browser` product string.  Note a User-Agent can be spoofed; this metadata
 * guards against *accidental* wrong-browser attachment, not malicious
 * impersonation.
 *
 * @param family Normalized family: `edge` (Edg/EdgA/EdgiOS), `chrome`
 *   (Chrome/Chromium), `chromium-other` (Brave/Opera/Vivaldi & co — UA carries
 *   Chrome but no Chromium marker), or `unknown`.
 * @param name Human-readable browser name when derivable (e.g. "Microsoft Edge").
 * @param version Browser version when derivable (e.g. "138.0.0.0"), else null.
 * @param rawUa The raw User-Agent / Browser string observed at connect time.
 */
data class BrowserIdentity(
    val family: String,
    val name: String? = null,
    val version: String? = null,
    val rawUa: String? = null,
) {
    companion object {
        /**
         * Parse a browser User-Agent / product string into a [BrowserIdentity].
         *
         * Edge (Chromium) UAs contain Chrome AND Safari tokens plus an `Edg/`
         * token, so Edge-family markers must be checked FIRST — otherwise every
         * Edge would be classified as Chrome.  Android Edge is `EdgA/`, iOS
         * Edge is `EdgiOS/`; the legacy EdgeHTML UA used a plain `Edge/`.
         * Brave UAs carry a distinct `Brave/` token so they get their own
         * family.  The remaining Chromium forks (Opera/Vivaldi) carry
         * `Chrome/` without an Edge or Brave marker and are conservatively
         * bucketed as `chromium-other`.
         */
        fun parse(raw: String?): BrowserIdentity {
            val ua = raw?.trim().orEmpty()
            if (ua.isEmpty()) return BrowserIdentity("unknown", rawUa = null)
            return when {
                // Edge (Chromium) UA: "... Chrome/138 ... Edg/138"; Android = EdgA/, iOS = EdgiOS/.
                Regex("""Edg(?:A|iOS)?/""", RegexOption.IGNORE_CASE).containsMatchIn(ua) -> {
                    BrowserIdentity(
                        "edge", "Microsoft Edge",
                        extractVersion(ua, Regex("""Edg(?:A|iOS)?/([\d.]+)""", RegexOption.IGNORE_CASE)),
                        ua
                    )
                }
                Regex("""Brave/""", RegexOption.IGNORE_CASE).containsMatchIn(ua) -> {
                    BrowserIdentity("brave", "Brave", extractVersion(ua, Regex("""Chrome/([\d.]+)""")), ua)
                }
                Regex("""OPR/|Opera/""", RegexOption.IGNORE_CASE).containsMatchIn(ua) -> {
                    BrowserIdentity("chromium-other", "Opera", extractVersion(ua, Regex("""(?:OPR|Chrome)/([\d.]+)""")), ua)
                }
                Regex("""Vivaldi/""", RegexOption.IGNORE_CASE).containsMatchIn(ua) -> {
                    BrowserIdentity("chromium-other", "Vivaldi", extractVersion(ua, Regex("""Chrome/([\d.]+)""")), ua)
                }
                Regex("""Chrome/|Chromium/""").containsMatchIn(ua) -> {
                    BrowserIdentity("chrome", "Google Chrome", extractVersion(ua, Regex("""Chrome/([\d.]+)""")), ua)
                }
                else -> BrowserIdentity("unknown", rawUa = ua)
            }
        }

        private fun extractVersion(ua: String, pattern: Regex): String? =
            pattern.find(ua)?.groupValues?.getOrNull(1)
    }
}
