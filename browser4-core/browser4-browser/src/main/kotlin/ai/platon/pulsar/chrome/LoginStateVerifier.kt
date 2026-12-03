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
    ;

    companion object {
        /** Highest level for an `auto` request: L0 then L1, no network. */
        val AUTO_MAX: LoginLevel = L1
    }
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
    /** `auto` (default), `l0` or `l1`; `l2` is rejected until the active probe ships. */
    val level: String? = null,
    /** Bypass the short-lived result cache. */
    val refresh: Boolean = false,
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
}

/** Adapts the already-bound [Browser4WebDriver] to [LoginProbeSource]. */
class Browser4LoginProbe(private val driver: Browser4WebDriver) : LoginProbeSource {
    override suspend fun currentUrl(): String? = driver.currentUrl()
    override suspend fun evaluate(expression: String): Any? = driver.evaluate(expression)
    override suspend fun cookieFacts(): List<LoginCookieFact> = driver.cookieFacts()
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
) {

    suspend fun check(request: LoginCheckRequest): LoginCheckResult {
        val target = parseTarget(request.url)
        val maxLevel = parseMaxLevel(request.level)
        val levelsRun = mutableListOf<LoginLevel>()
        var pageOnHost = false

        if (maxLevel.rank >= LoginLevel.L0.rank) {
            val pageUrl = runCatching { source.currentUrl() }.getOrNull()
            if (pageUrl != null && sameSite(pageUrl, target.host)) {
                pageOnHost = true
                val raw = runCatching { source.evaluate(LOGIN_DOM_SIGNAL_JS) }.getOrNull()?.toString()
                val signals = parseDomSignals(raw)
                if (signals != null) {
                    levelsRun += LoginLevel.L0
                    val verdict = classifyDomSignals(signals, pageUrl)
                    if (verdict.verdict != LoginVerdict.UNKNOWN) {
                        return result(target, verdict, levelsRun)
                    }
                }
            }
        }

        if (maxLevel.rank >= LoginLevel.L1.rank) {
            levelsRun += LoginLevel.L1
            val facts = try {
                source.cookieFacts()
            } catch (e: Throwable) {
                return result(
                    target,
                    LoginVerification(
                        verdict = LoginVerdict.UNKNOWN,
                        confidence = LoginConfidence.LOW,
                        level = LoginLevel.L1,
                        evidence = emptyList(),
                        notes = "cookie-read-failed: ${e.message?.take(160) ?: e.javaClass.simpleName}",
                        ttlSeconds = 15,
                    ),
                    levelsRun,
                )
            }
            val nowSeconds = clock() / 1000
            val relevant = facts.filter { it.matchesHost(target.host) && !it.isExpired(nowSeconds) }
            val verdict = if (relevant.isEmpty()) {
                LoginVerification(
                    verdict = LoginVerdict.ABSENT,
                    confidence = LoginConfidence.MEDIUM,
                    level = LoginLevel.L1,
                    evidence = listOf(LoginEvidence("cookie", mapOf("count" to 0))),
                    notes = "no unexpired cookie for $target.host; a token in localStorage/IndexedDB " +
                        "would not appear here",
                    ttlSeconds = 60,
                )
            } else {
                LoginVerification(
                    verdict = LoginVerdict.UNKNOWN,
                    confidence = LoginConfidence.MEDIUM,
                    level = LoginLevel.L1,
                    evidence = listOf(
                        LoginEvidence(
                            "cookie",
                            linkedMapOf(
                                "count" to relevant.size,
                                "http_only" to relevant.count { it.httpOnly },
                                "secure" to relevant.count { it.secure },
                            ),
                        ),
                    ),
                    notes = "cookie presence does not prove a valid session",
                    ttlSeconds = 60,
                )
            }
            return result(target, verdict, levelsRun)
        }

        return result(
            target,
            LoginVerification(
                verdict = LoginVerdict.UNKNOWN,
                confidence = LoginConfidence.LOW,
                level = LoginLevel.L0,
                evidence = emptyList(),
                notes = if (pageOnHost) {
                    "dom-signal-unavailable: the page was on the host but the read-only scan failed"
                } else {
                    "no-page-on-host: L0 needs an already-open page on the target host"
                },
                ttlSeconds = 15,
            ),
            levelsRun,
        )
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

internal fun parseMaxLevel(level: String?): LoginLevel = when (level?.trim()?.lowercase(Locale.ROOT)) {
    null, "", "auto" -> LoginLevel.AUTO_MAX
    "l0" -> LoginLevel.L0
    "l1" -> LoginLevel.L1
    "l2" -> throw IllegalArgumentException("auth check L2 (active probe) is not available yet; use l0, l1 or auto")
    else -> throw IllegalArgumentException("invalid --level for auth check: $level (expected auto, l0 or l1)")
}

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
