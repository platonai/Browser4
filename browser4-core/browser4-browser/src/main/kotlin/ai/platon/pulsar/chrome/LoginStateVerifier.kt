package ai.platon.pulsar.chrome

import java.net.URI
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Login-state verdict for one host.
 *
 * `VERIFIED` means "the evidence is consistent with an authenticated session", not a
 * security guarantee; `ABSENT` means the evidence says "not logged in here" at the stated
 * confidence; `UNKNOWN` means the check could not decide and must never be folded into the
 * other two.
 */
enum class LoginVerdict { VERIFIED, ABSENT, UNKNOWN }

/** Strength of the evidence behind a [LoginVerdict]. */
enum class LoginConfidence { HIGH, MEDIUM, LOW }

/**
 * Verification level. L0 reads the already-open page, L1 reads the cookie jar; L2 (an
 * active same-origin GET) is not part of this phase.
 */
enum class LoginLevel(val rank: Int) {
    L0(0),
    L1(1),
    L2(2),
}

/**
 * One cookie's metadata, without its value.
 *
 * The value is deliberately absent from this type: the verifier never needs it, and a
 * result/日志/JSON containing it would turn a read-only probe into a credential leak.
 */
data class LoginCookieFact(
    val name: String,
    val domain: String,
    val expiresAtEpochSeconds: Long?,
    val httpOnly: Boolean,
    val secure: Boolean,
    val sameSite: String?,
)

/** One piece of evidence behind a verdict. [fields] never contains a cookie value. */
data class LoginEvidence(
    val kind: String,
    val fields: Map<String, Any?> = emptyMap(),
)

/** Input for one `auth check` probe. */
data class LoginCheckRequest(
    val url: String,
    /** `auto` (default), `l0`, `l1` or `l2`; `l2` requires [probeUrl]. */
    val level: String? = null,
    /** Bypass the short-lived result cache. */
    val refresh: Boolean = false,
    /** Same-origin, read-only GET used by L2; omit to keep L2 off. */
    val probeUrl: String? = null,
    /** Run every available level and combine instead of short-circuiting at the first verdict. */
    val full: Boolean = false,
)

/**
 * The stable JSON contract of `auth check`.
 *
 * `level` is the highest level executed; `levels_run` records the short-circuit so an
 * auditor can see that e.g. L1 was skipped after a decisive L0.
 */
data class LoginCheckResult(
    val url: String,
    val host: String,
    val verdict: LoginVerdict,
    val confidence: LoginConfidence,
    val level: LoginLevel?,
    val levelsRun: List<LoginLevel>,
    val evidence: List<LoginEvidence>,
    val checkedAtEpochMillis: Long,
    val ttlSeconds: Long,
    val notes: String? = null,
    val cached: Boolean = false,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "url" to url,
        "host" to host,
        "verdict" to verdict.name.lowercase(Locale.ROOT),
        "confidence" to confidence.name.lowercase(Locale.ROOT),
        "level" to level?.name,
        "levels_run" to levelsRun.map { it.name },
        "evidence" to evidence.map { item ->
            linkedMapOf<String, Any?>("kind" to item.kind).apply { putAll(item.fields) }
        },
        "checked_at" to Instant.ofEpochMilli(checkedAtEpochMillis).toString(),
        "ttl_seconds" to ttlSeconds,
        "cached" to cached,
        "notes" to notes,
    )

    companion object {
        /** The honest answer when the session has no bound browser to inspect. */
        fun noBrowser(url: String, host: String, now: Long): LoginCheckResult = LoginCheckResult(
            url = url,
            host = host,
            verdict = LoginVerdict.UNKNOWN,
            confidence = LoginConfidence.LOW,
            level = null,
            levelsRun = emptyList(),
            evidence = emptyList(),
            checkedAtEpochMillis = now,
            ttlSeconds = 0,
            notes = "no-browser-bound: select a channel (or probe an existing session with -s) first",
        )
    }
}

/**
 * The driver actions the verifier needs, isolated so the classification can be tested
 * without a browser (and so the controller cannot accidentally take a lazy-launch path).
 */
interface LoginProbeSource {
    suspend fun currentUrl(): String?
    suspend fun evaluate(expression: String): Any?
    suspend fun cookieFacts(): List<LoginCookieFact>

    /** Evaluate an async expression and wait for its promise (used by L2). */
    suspend fun evaluateAwaitingPromise(expression: String): Any?
}

/** Adapts the already-bound [Browser4WebDriver] to [LoginProbeSource]. */
class Browser4LoginProbe(private val driver: Browser4WebDriver) : LoginProbeSource {
    override suspend fun currentUrl(): String? = driver.currentUrl()
    override suspend fun evaluate(expression: String): Any? = driver.evaluate(expression)
    override suspend fun cookieFacts(): List<LoginCookieFact> = driver.cookieFacts()
    override suspend fun evaluateAwaitingPromise(expression: String): Any? =
        driver.evaluateAwaitingPromise(expression)
}

/**
 * Policy for the opt-in L2 active probe.
 *
 * L2 stays opt-in through the explicit `probeUrl`; [enabled] is the server-side kill switch,
 * [timeoutMs] bounds the page-side fetch, and [minIntervalMs] is the per-host cool-down so a
 * task loop cannot hammer one site with login probes.
 */
data class LoginProbePolicy(
    val enabled: Boolean = true,
    val timeoutMs: Long = PROBE_TIMEOUT_MS,
    val minIntervalMs: Long = 30_000L,
)

/**
 * Per-host cool-down for L2.
 *
 * A probe is a real request from the user's logged-in session, so it is rate-limited by host,
 * not by task: two tasks checking the same site share the cool-down. [minIntervalMs] 0 disables
 * the limit.
 */
class LoginProbeRateLimiter {
    private val lastProbeAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun tryAcquire(host: String, now: Long, minIntervalMs: Long): Boolean {
        if (minIntervalMs <= 0) return true
        var allowed = false
        lastProbeAt.compute(host) { _, previous ->
            if (previous == null || now - previous >= minIntervalMs) {
                allowed = true
                now
            } else {
                previous
            }
        }
        return allowed
    }

    fun reset() = lastProbeAt.clear()
}

/**
 * Read-only login-state verification: L0 (already-open page) then L1 (cookie metadata).
 *
 * The verifier never navigates, reloads, clicks, submits a form or reads a cookie value.
 * It stops at the first decisive level; a missing page/browser or an unreadable cookie jar
 * is `UNKNOWN`, never `ABSENT`.
 */
class LoginStateVerifier(
    private val source: LoginProbeSource,
    private val clock: () -> Long = System::currentTimeMillis,
    private val probePolicy: LoginProbePolicy = LoginProbePolicy(),
    private val probeRateLimiter: LoginProbeRateLimiter = LoginProbeRateLimiter(),
) {

    suspend fun check(request: LoginCheckRequest): LoginCheckResult {
        val target = parseTarget(request.url)
        val probeUrl = resolveProbeUrl(target, request.probeUrl)
        val maxLevel = parseMaxLevel(request.level, probeUrl != null)
        val levelsRun = mutableListOf<LoginLevel>()
        var pageOnTarget = false
        var l0: LoginVerification? = null
        var l1: LoginVerification? = null
        var l2: LoginVerification? = null

        val pageUrl = runCatching { source.currentUrl() }.getOrNull()
        if (pageUrl != null && sameSite(pageUrl, target.host)) {
            pageOnTarget = true
            if (maxLevel.rank >= LoginLevel.L0.rank) {
                levelsRun += LoginLevel.L0
                val raw = runCatching { source.evaluate(LOGIN_DOM_SIGNAL_JS) }.getOrNull()?.toString()
                val signals = parseDomSignals(raw)
                l0 = if (signals != null) {
                    classifyDomSignals(signals, pageUrl)
                } else {
                    LoginVerification(
                        LoginVerdict.UNKNOWN,
                        LoginConfidence.LOW,
                        LoginLevel.L0,
                        emptyList(),
                        "dom-signal-unavailable: the page was on the host but the read-only scan failed",
                        15,
                    )
                }
                if (!request.full && l0.verdict != LoginVerdict.UNKNOWN) {
                    return result(target, l0, levelsRun)
                }
            }
        } else if (maxLevel.rank >= LoginLevel.L0.rank) {
            l0 = LoginVerification(
                LoginVerdict.UNKNOWN,
                LoginConfidence.LOW,
                LoginLevel.L0,
                emptyList(),
                "no-page-on-host: L0 needs an already-open page on the target host",
                15,
            )
        }

        if (maxLevel.rank >= LoginLevel.L1.rank) {
            levelsRun += LoginLevel.L1
            l1 = try {
                classifyCookieJar(source.cookieFacts(), target.host, clock() / 1000)
            } catch (e: Throwable) {
                LoginVerification(
                    LoginVerdict.UNKNOWN,
                    LoginConfidence.LOW,
                    LoginLevel.L1,
                    emptyList(),
                    "cookie-read-failed: ${e.message?.take(160) ?: e.javaClass.simpleName}",
                    15,
                )
            }
            if (!request.full && l1.verdict != LoginVerdict.UNKNOWN) {
                return result(target, l1, levelsRun)
            }
        }

        if (maxLevel.rank >= LoginLevel.L2.rank && probeUrl != null) {
            levelsRun += LoginLevel.L2
            l2 = probe(target, probeUrl, pageOnTarget)
            if (!request.full && l2.verdict != LoginVerdict.UNKNOWN) {
                return result(target, l2, levelsRun)
            }
        }

        if (request.full) {
            // Active evidence outranks a page/cookie observation; L0 outranks L1 because it is
            // page-specific. A lower-level unknown never overrides a higher-level verdict.
            val chosen = listOfNotNull(l2, l0, l1).firstOrNull { it.verdict != LoginVerdict.UNKNOWN }
            if (chosen != null) {
                return result(target, chosen, levelsRun)
            }
            val notes = listOfNotNull(l0?.notes, l1?.notes, l2?.notes)
                .joinToString("; ")
                .ifBlank { "all available levels returned unknown" }
            return result(
                target,
                LoginVerification(
                    LoginVerdict.UNKNOWN,
                    LoginConfidence.LOW,
                    levelsRun.lastOrNull() ?: LoginLevel.L0,
                    emptyList(),
                    notes,
                    15,
                ),
                levelsRun,
            )
        }

        val fallback = l2 ?: l1 ?: l0
        if (fallback != null) {
            return result(target, fallback, levelsRun)
        }
        return result(
            target,
            LoginVerification(
                LoginVerdict.UNKNOWN,
                LoginConfidence.LOW,
                LoginLevel.L0,
                emptyList(),
                "no-page-on-host: L0 needs an already-open page on the target host",
                15,
            ),
            levelsRun,
        )
    }

    /**
     * L2: one same-origin, read-only `GET` from the already-open page.
     *
     * The probe URL is opt-in and validated against the target origin before it runs; the
     * page is never navigated, and a CSP/network failure stays `unknown`.
     */
    private suspend fun probe(
        target: TargetUrl,
        probeUrl: URI,
        pageOnTarget: Boolean,
    ): LoginVerification {
        if (!pageOnTarget) {
            return LoginVerification(
                LoginVerdict.UNKNOWN,
                LoginConfidence.LOW,
                LoginLevel.L2,
                emptyList(),
                "no-page-on-host: L2 needs an already-open page on the target host",
                15,
            )
        }
        val pageUrl = runCatching { source.currentUrl() }.getOrNull()
        if (pageUrl == null || !sameOrigin(pageUrl, target.url)) {
            return LoginVerification(
                LoginVerdict.UNKNOWN,
                LoginConfidence.LOW,
                LoginLevel.L2,
                emptyList(),
                "probe-page-not-same-origin: open a page on the target origin before an active probe",
                15,
            )
        }
        if (!probePolicy.enabled) {
            return LoginVerification(
                LoginVerdict.UNKNOWN,
                LoginConfidence.LOW,
                LoginLevel.L2,
                emptyList(),
                "probe-disabled: active login probes are disabled by browser.login.probe.enabled=false",
                0,
            )
        }
        if (!probeRateLimiter.tryAcquire(target.host, clock(), probePolicy.minIntervalMs)) {
            return LoginVerification(
                LoginVerdict.UNKNOWN,
                LoginConfidence.LOW,
                LoginLevel.L2,
                emptyList(),
                "probe-rate-limited: another probe for ${target.host} ran less than " +
                    "${probePolicy.minIntervalMs / 1000}s ago",
                0,
            )
        }
        val raw = try {
            val timeoutMs = probePolicy.timeoutMs.coerceIn(250L, 30_000L)
            source.evaluateAwaitingPromise(buildProbeJs(probeUrl.toASCIIString(), timeoutMs))
                ?.toString()
        } catch (e: Throwable) {
            return LoginVerification(
                LoginVerdict.UNKNOWN,
                LoginConfidence.MEDIUM,
                LoginLevel.L2,
                emptyList(),
                "probe-failed: ${e.message?.take(160) ?: e.javaClass.simpleName}",
                15,
            )
        }
        val signal = parseProbeSignal(raw)
            ?: return LoginVerification(
                LoginVerdict.UNKNOWN,
                LoginConfidence.LOW,
                LoginLevel.L2,
                emptyList(),
                "probe-unreadable: the page returned an unexpected result",
                15,
            )
        return classifyProbeSignal(signal, probeUrl.path)
    }

    private fun classifyCookieJar(
        facts: List<LoginCookieFact>,
        host: String,
        nowSeconds: Long,
    ): LoginVerification {
        val relevant = facts.filter { it.matchesHost(host) && !it.isExpired(nowSeconds) }
        return if (relevant.isEmpty()) {
            LoginVerification(
                LoginVerdict.ABSENT,
                LoginConfidence.MEDIUM,
                LoginLevel.L1,
                listOf(LoginEvidence("cookie", mapOf("count" to 0))),
                "no unexpired cookie for $host; a token in localStorage/IndexedDB would not appear here",
                60,
            )
        } else {
            LoginVerification(
                LoginVerdict.UNKNOWN,
                LoginConfidence.MEDIUM,
                LoginLevel.L1,
                listOf(
                    LoginEvidence(
                        "cookie",
                        linkedMapOf(
                            "count" to relevant.size,
                            "http_only" to relevant.count { it.httpOnly },
                            "secure" to relevant.count { it.secure },
                        ),
                    ),
                ),
                "cookie presence does not prove a valid session",
                60,
            )
        }
    }

    private fun result(
        target: TargetUrl,
        verification: LoginVerification,
        levelsRun: List<LoginLevel>,
    ): LoginCheckResult = LoginCheckResult(
        url = target.url,
        host = target.host,
        verdict = verification.verdict,
        confidence = verification.confidence,
        level = verification.level,
        levelsRun = levelsRun,
        evidence = verification.evidence,
        checkedAtEpochMillis = clock(),
        ttlSeconds = verification.ttlSeconds,
        notes = verification.notes,
    )

    companion object {
        /** Host of an absolute http(s) URL; throws [IllegalArgumentException] otherwise. */
        fun hostOf(url: String): String = parseTarget(url).host
    }
}

/** Internal verdict before it is enriched with host/url/time. */
internal data class LoginVerification(
    val verdict: LoginVerdict,
    val confidence: LoginConfidence,
    val level: LoginLevel,
    val evidence: List<LoginEvidence>,
    val notes: String?,
    val ttlSeconds: Long,
)

internal data class TargetUrl(val url: String, val host: String)

internal fun parseTarget(url: String): TargetUrl {
    val uri = runCatching { URI(url.trim()) }
        .getOrElse { throw IllegalArgumentException("auth check needs an absolute http(s) URL: $url") }
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    require(scheme == "http" || scheme == "https") {
        "auth check needs an http(s) URL, got: $url"
    }
    val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')
    require(!host.isNullOrBlank()) { "auth check could not read a host from: $url" }
    return TargetUrl(uri.toString(), host)
}

internal fun parseMaxLevel(level: String?, hasProbe: Boolean): LoginLevel =
    when (level?.trim()?.lowercase(Locale.ROOT)) {
        null, "", "auto" -> if (hasProbe) LoginLevel.L2 else LoginLevel.L1
        "l0" -> LoginLevel.L0
        "l1" -> LoginLevel.L1
        "l2" -> {
            require(hasProbe) { "auth check --level l2 requires --probe-url" }
            LoginLevel.L2
        }
        else -> throw IllegalArgumentException(
            "invalid --level for auth check: $level (expected auto, l0, l1 or l2)",
        )
    }

/**
 * Resolve and validate the optional L2 probe URL.
 *
 * The probe must be same-origin with `--url`: using the browser's cookies against an
 * arbitrary origin would turn this read-only check into a credential-bearing SSRF helper.
 */
internal fun resolveProbeUrl(target: TargetUrl, raw: String?): URI? {
    if (raw.isNullOrBlank()) return null
    val base = runCatching { URI(target.url) }
        .getOrElse { throw IllegalArgumentException("auth check needs an absolute URL: ${target.url}") }
    val resolved = runCatching { base.resolve(raw.trim()) }
        .getOrElse { throw IllegalArgumentException("invalid --probe-url: $raw") }
    require(
        resolved.scheme.equals("http", ignoreCase = true) ||
            resolved.scheme.equals("https", ignoreCase = true),
    ) { "--probe-url must be http(s): $raw" }
    require(resolved.userInfo == null) { "--probe-url must not contain user info: $raw" }
    require(!resolved.host.isNullOrBlank()) { "--probe-url has no host: $raw" }
    require(sameOrigin(resolved.toString(), target.url)) {
        "auth check --probe-url must be same-origin with --url (${target.url}); got ${resolved.toASCIIString()}"
    }
    return resolved
}

/** Scheme + host + effective port equality, the fetch origin rule. */
internal fun sameOrigin(a: String, b: String): Boolean {
    val ua = runCatching { URI(a) }.getOrNull() ?: return false
    val ub = runCatching { URI(b) }.getOrNull() ?: return false
    val scheme = ua.scheme?.lowercase(Locale.ROOT) ?: return false
    if (scheme != ub.scheme?.lowercase(Locale.ROOT)) return false
    if (!ua.host.equals(ub.host, ignoreCase = true)) return false
    return effectivePort(ua) == effectivePort(ub)
}

private fun effectivePort(uri: URI): Int = if (uri.port > 0) {
    uri.port
} else {
    when (uri.scheme?.lowercase(Locale.ROOT)) {
        "https" -> 443
        else -> 80
    }
}

/** The L2 probe result, as returned by the page-side fetch. */
internal data class ProbeSignal(
    val ok: Boolean,
    val status: Int,
    val type: String,
    val redirected: Boolean,
)

internal fun parseProbeSignal(raw: String?): ProbeSignal? {
    val parts = raw?.trim()?.split('|') ?: return null
    if (parts.size != 4) return null
    val status = parts[1].toIntOrNull() ?: return null
    return ProbeSignal(ok = parts[0] == "1", status = status, type = parts[2], redirected = parts[3] == "1")
}

internal fun classifyProbeSignal(signal: ProbeSignal, probePath: String?): LoginVerification {
    val path = probePath?.take(120).orEmpty()
    val evidence = LoginEvidence(
        "fetch",
        linkedMapOf(
            "probe" to path,
            "status" to signal.status,
            "type" to signal.type,
            "redirected" to signal.redirected,
        ),
    )
    return when {
        signal.ok && signal.status in 200..299 -> LoginVerification(
            LoginVerdict.VERIFIED,
            LoginConfidence.HIGH,
            LoginLevel.L2,
            listOf(evidence),
            "the probe endpoint answered 2xx; it is evidence for this endpoint, not every page",
            300,
        )
        signal.status == 401 || signal.status == 403 -> LoginVerification(
            LoginVerdict.ABSENT,
            LoginConfidence.HIGH,
            LoginLevel.L2,
            listOf(evidence),
            "the probe endpoint rejected the session",
            300,
        )
        signal.type == "opaqueredirect" -> LoginVerification(
            LoginVerdict.ABSENT,
            LoginConfidence.MEDIUM,
            LoginLevel.L2,
            listOf(evidence),
            "the probe redirected (manual mode, usually to a login page)",
            300,
        )
        signal.status == 0 -> LoginVerification(
            LoginVerdict.UNKNOWN,
            LoginConfidence.MEDIUM,
            LoginLevel.L2,
            listOf(evidence),
            "probe-aborted-or-blocked: timeout, CSP or network failure",
            15,
        )
        else -> LoginVerification(
            LoginVerdict.UNKNOWN,
            LoginConfidence.MEDIUM,
            LoginLevel.L2,
            listOf(evidence),
            "probe-http-${signal.status}: not a definitive answer",
            15,
        )
    }
}

/**
 * The page-side L2 fetch. It returns four pipe-separated fields and never a cookie:
 * `ok|status|type|redirected`. `redirect: manual` keeps a 3xx form reading the login page's
 * content as if it were a successful probe.
 */
internal fun buildProbeJs(url: String, timeoutMs: Long): String = """
(async () => {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), $timeoutMs);
  try {
    const response = await fetch(${jsString(url)}, {
      method: 'GET',
      credentials: 'include',
      redirect: 'manual',
      cache: 'no-store',
      signal: controller.signal,
    });
    return (response.ok ? 1 : 0) + '|' + response.status + '|' + response.type + '|' +
      (response.redirected ? 1 : 0);
  } finally {
    clearTimeout(timer);
  }
})()
""".trimIndent()

internal fun jsString(value: String): String = buildString {
    append('"')
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(ch)
        }
    }
    append('"')
}

private const val PROBE_TIMEOUT_MS = 3_000L

/** Whether two hosts belong to the same site for "is this page on the target?" purposes. */
internal fun sameSite(pageUrl: String, targetHost: String): Boolean {
    val pageHost = runCatching { URI(pageUrl).host?.lowercase(Locale.ROOT)?.trimEnd('.') }.getOrNull()
        ?: return false
    if (pageHost == targetHost) return true
    return pageHost.endsWith(".$targetHost") || targetHost.endsWith(".$pageHost")
}

/** Cookie domain matching; the browser already enforces public-suffix rules. */
internal fun cookieDomainMatches(host: String, domain: String): Boolean {
    val h = host.lowercase(Locale.ROOT).trimEnd('.')
    val d = domain.lowercase(Locale.ROOT).trimStart('.').trimEnd('.')
    if (h.isEmpty() || d.isEmpty()) return false
    // An IP address has no domain suffix: only an exact match is meaningful.
    if (h.contains(':') || h.matches(IPV4)) return h == d
    return h == d || h.endsWith(".$d")
}

private fun LoginCookieFact.matchesHost(host: String): Boolean = cookieDomainMatches(host, domain)

private fun LoginCookieFact.isExpired(nowSeconds: Long): Boolean =
    expiresAtEpochSeconds?.let { it > 0 && it <= nowSeconds } ?: false

private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

internal data class LoginDomSignals(
    val passwordForm: Boolean,
    val strongLogout: Boolean,
    val accountAffordance: Boolean,
    val loginButton: Boolean,
)

/**
 * Parse the `pipe-delimited` flags returned by [LOGIN_DOM_SIGNAL_JS].
 *
 * A malformed answer is `null` (unknown), not a default "logged out".
 */
internal fun parseDomSignals(raw: String?): LoginDomSignals? {
    val parts = raw?.trim()?.split('|') ?: return null
    if (parts.size != 4) return null
    return LoginDomSignals(
        passwordForm = parts[0] == "1",
        strongLogout = parts[1] == "1",
        accountAffordance = parts[2] == "1",
        loginButton = parts[3] == "1",
    )
}

/**
 * Classify the passive page signals.
 *
 * Only a password form (or a login-wall URL) is a negative signal; a lone "Sign in" nav
 * link is not. Only a logout/sign-out affordance is a positive signal; an account/avatar
 * link is logged as weak evidence but does not produce `verified`.
 */
internal fun classifyDomSignals(signals: LoginDomSignals, pageUrl: String): LoginVerification {
    val loginWall = signals.passwordForm || urlLooksLikeLoginWall(pageUrl)
    val pagePath = runCatching { URI(pageUrl).path }.getOrNull()?.take(120)
    val evidence = mutableListOf<LoginEvidence>()
    if (loginWall) {
        evidence += LoginEvidence(
            "dom",
            linkedMapOf(
                "signal" to "login-wall",
                "password_form" to signals.passwordForm,
                "page" to pagePath,
            ),
        )
    }
    if (signals.strongLogout) {
        evidence += LoginEvidence("dom", linkedMapOf("signal" to "logout-link", "page" to pagePath))
    }
    return when {
        loginWall && signals.strongLogout -> LoginVerification(
            LoginVerdict.UNKNOWN,
            LoginConfidence.LOW,
            LoginLevel.L0,
            evidence,
            "contradictory-page-signals: login form and logout affordance on the same page",
            15,
        )
        loginWall -> LoginVerification(
            LoginVerdict.ABSENT,
            LoginConfidence.MEDIUM,
            LoginLevel.L0,
            evidence,
            "login wall observed on the open page",
            30,
        )
        signals.strongLogout -> LoginVerification(
            LoginVerdict.VERIFIED,
            LoginConfidence.MEDIUM,
            LoginLevel.L0,
            evidence,
            "logout affordance observed; the session may still have expired server-side",
            30,
        )
        signals.accountAffordance -> LoginVerification(
            LoginVerdict.UNKNOWN,
            LoginConfidence.LOW,
            LoginLevel.L0,
            evidence + LoginEvidence("dom", mapOf("signal" to "account-affordance-only")),
            "account/avatar affordance alone is not proof of a login",
            15,
        )
        else -> LoginVerification(
            LoginVerdict.UNKNOWN,
            LoginConfidence.LOW,
            LoginLevel.L0,
            evidence,
            "no login-wall or logout signal on the open page",
            15,
        )
    }
}

/** True when the page URL itself names a login/sign-in/SSO entry point. */
internal fun urlLooksLikeLoginWall(url: String): Boolean = runCatching {
    val uri = URI(url)
    val host = uri.host?.lowercase(Locale.ROOT) ?: return@runCatching false
    if (host in LOGIN_HOSTS) return@runCatching true
    LOGIN_PATH.containsMatchIn(uri.path.orEmpty())
}.getOrDefault(false)

private val LOGIN_HOSTS = setOf(
    "accounts.google.com",
    "login.microsoftonline.com",
    "login.live.com",
)

private val LOGIN_PATH = Regex("""(?i)(^|/)(login|log-in|signin|sign-in|sign_in|sso)(/|$)""")

/**
 * The read-only page scan.
 *
 * Visibility is computed from the layout box + computed style so a hidden template or a
 * closed modal cannot produce a login wall. Only booleans/signals leave the page; no text,
 * cookie or DOM snapshot is returned.
 */
internal const val LOGIN_DOM_SIGNAL_JS = """
(() => {
  const visible = (el) => {
    if (!el) return false;
    const style = getComputedStyle(el);
    if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') return false;
    const rect = el.getBoundingClientRect();
    return rect.width > 0 && rect.height > 0;
  };
  const label = (el) => ((el.innerText || el.textContent || '') + ' ' + (el.getAttribute('aria-label') || ''))
    .trim().toLowerCase();
  const password = [...document.querySelectorAll('input[type=password]')].some(visible);
  const loginRe = /^(sign in|log in|login|log-in|登录|登陆)$/;
  const logoutRe = /^(log out|logout|sign out|signout|退出|退出登录|注销)$/;
  let logout = false, account = false, loginButton = false;
  for (const el of document.querySelectorAll('a,button,[role=button]')) {
    if (!visible(el)) continue;
    const text = label(el);
    if (logoutRe.test(text)) logout = true;
    if (loginRe.test(text)) loginButton = true;
    if (/(account|profile|my account|个人中心|账户)/.test(text)) account = true;
  }
  return [password ? 1 : 0, logout ? 1 : 0, account ? 1 : 0, loginButton ? 1 : 0].join('|');
})()
"""

/**
 * Short-lived result cache for `auth check`.
 *
 * A cached result is a measurement, not a claim about the current page; callers that need
 * a fresh answer pass `refresh=true`. Expired entries are removed on read.
 */
class LoginCheckCache(private val clock: () -> Long = System::currentTimeMillis) {
    private val entries = ConcurrentHashMap<String, LoginCheckResult>()

    fun get(key: String): LoginCheckResult? {
        val entry = entries[key] ?: return null
        val expiresAt = entry.checkedAtEpochMillis + entry.ttlSeconds * 1000
        if (expiresAt <= clock()) {
            entries.remove(key, entry)
            return null
        }
        return entry.copy(cached = true)
    }

    fun put(key: String, result: LoginCheckResult) {
        if (result.ttlSeconds > 0) {
            entries[key] = result
        }
    }

    fun clear() {
        entries.clear()
    }
}
