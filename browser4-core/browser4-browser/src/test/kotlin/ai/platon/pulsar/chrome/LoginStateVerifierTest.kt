package ai.platon.pulsar.chrome

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * L0/L1 login verification, without a browser.
 *
 * The point of these tests is honesty: a cookie or a page signal is evidence, not proof,
 * and every unreadable/ambiguous input must stay `unknown`.
 */
@DisplayName("login state verifier (L0/L1)")
class LoginStateVerifierTest {

    private class FakeSource(
        var pageUrl: String? = "https://x.com/home",
        var dom: String? = "0|0|0|0",
        var cookies: List<LoginCookieFact> = emptyList(),
        var cookieFailure: Throwable? = null,
        var probeAnswer: Any? = "1|200|basic|0",
        var probeFailure: Throwable? = null,
    ) : LoginProbeSource {
        var cookieReads = 0
        var probeReads = 0
        var lastProbeExpression: String? = null

        override suspend fun currentUrl(): String? = pageUrl

        override suspend fun evaluate(expression: String): Any? = dom

        override suspend fun cookieFacts(): List<LoginCookieFact> {
            cookieReads++
            cookieFailure?.let { throw it }
            return cookies
        }

        override suspend fun evaluateAwaitingPromise(expression: String): Any? {
            probeReads++
            lastProbeExpression = expression
            probeFailure?.let { throw it }
            return probeAnswer
        }
    }

    private fun cookie(
        domain: String = "x.com",
        expires: Long? = null,
        httpOnly: Boolean = true,
    ) = LoginCookieFact(
        name = "sid",
        domain = domain,
        expiresAtEpochSeconds = expires,
        httpOnly = httpOnly,
        secure = true,
        sameSite = "Lax",
    )

    private fun check(
        source: FakeSource,
        url: String = "https://x.com/home",
        level: String? = null,
        probeUrl: String? = null,
        full: Boolean = false,
    ): LoginCheckResult = runBlocking {
        LoginStateVerifier(source).check(LoginCheckRequest(url, level, probeUrl = probeUrl, full = full))
    }

    @Test
    @DisplayName("a logout affordance is verified, but only at medium confidence")
    fun logoutAffordanceIsVerifiedAtMedium() {
        val result = check(FakeSource(dom = "0|1|0|0"))

        assertEquals(LoginVerdict.VERIFIED, result.verdict)
        assertEquals(LoginConfidence.MEDIUM, result.confidence)
        assertEquals(LoginLevel.L0, result.level)
        assertEquals(listOf(LoginLevel.L0), result.levelsRun)
        assertTrue(result.evidence.any { it.fields["signal"] == "logout-link" })
    }

    @Test
    @DisplayName("a visible password form is absent at medium confidence")
    fun loginWallIsAbsentAtMedium() {
        val result = check(FakeSource(dom = "1|0|0|1"))

        assertEquals(LoginVerdict.ABSENT, result.verdict)
        assertEquals(LoginConfidence.MEDIUM, result.confidence)
        assertEquals(LoginLevel.L0, result.level)
        assertTrue(result.evidence.any { it.fields["signal"] == "login-wall" })
    }

    @Test
    @DisplayName("a login-wall path is a negative signal even without a password form")
    fun loginWallPathIsAbsent() {
        val result = check(
            FakeSource(pageUrl = "https://x.com/login?next=%2Fhome", dom = "0|0|0|0"),
        )

        assertEquals(LoginVerdict.ABSENT, result.verdict)
        assertEquals(LoginLevel.L0, result.level)
    }

    @Test
    @DisplayName("an ambiguous page falls through to the cookie jar")
    fun ambiguousPageFallsThroughToTheCookieJar() {
        val source = FakeSource(dom = "0|0|0|0", cookies = emptyList())
        val result = check(source)

        assertEquals(LoginVerdict.ABSENT, result.verdict)
        assertEquals(LoginLevel.L1, result.level)
        assertEquals(listOf(LoginLevel.L0, LoginLevel.L1), result.levelsRun)
        assertEquals(1, source.cookieReads)
    }

    @Test
    @DisplayName("cookies present are unknown, never verified")
    fun cookiesPresentAreUnknownNotVerified() {
        val result = check(FakeSource(dom = "0|0|0|0", cookies = listOf(cookie())))

        assertEquals(LoginVerdict.UNKNOWN, result.verdict)
        assertEquals(LoginConfidence.MEDIUM, result.confidence)
        assertEquals(LoginLevel.L1, result.level)
        val cookieEvidence = result.evidence.single { it.kind == "cookie" }
        assertEquals(1, cookieEvidence.fields["count"])
    }

    @Test
    @DisplayName("expired and foreign cookies do not count as a login")
    fun expiredAndForeignCookiesAreIgnored() {
        val result = check(
            FakeSource(
                dom = "0|0|0|0",
                cookies = listOf(
                    cookie(expires = 1_000),
                    cookie(domain = "other.example"),
                ),
            ),
        )

        assertEquals(LoginVerdict.ABSENT, result.verdict)
        assertEquals(LoginLevel.L1, result.level)
    }

    @Test
    @DisplayName("a page on another site does not feed L0; the cookie jar still answers")
    fun pageOnAnotherSiteSkipsL0() {
        val source = FakeSource(
            pageUrl = "https://other.example/home",
            dom = "1|0|0|1",
            cookies = emptyList(),
        )
        val result = check(source)

        assertEquals(LoginVerdict.ABSENT, result.verdict)
        assertEquals(LoginLevel.L1, result.level)
        assertEquals(listOf(LoginLevel.L1), result.levelsRun)
    }

    @Test
    @DisplayName("a cookie-read failure is unknown, never absent")
    fun cookieReadFailureIsUnknownNotAbsent() {
        val result = check(
            FakeSource(dom = "0|0|0|0", cookieFailure = IllegalStateException("relay dropped")),
        )

        assertEquals(LoginVerdict.UNKNOWN, result.verdict)
        assertEquals(LoginConfidence.LOW, result.confidence)
        assertEquals(LoginLevel.L1, result.level)
        assertTrue(result.notes.orEmpty().contains("cookie-read-failed"))
    }

    @Test
    @DisplayName("level l0 never reads cookies")
    fun l0OnlyDoesNotReadCookies() {
        val source = FakeSource(dom = "0|0|0|0", cookies = listOf(cookie()))
        val result = check(source, level = "l0")

        assertEquals(LoginVerdict.UNKNOWN, result.verdict)
        assertEquals(LoginLevel.L0, result.level)
        assertEquals(0, source.cookieReads)
    }

    @Test
    @DisplayName("L2 requires an explicit probe URL")
    fun l2RequiresAProbeUrl() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                LoginStateVerifier(FakeSource()).check(
                    LoginCheckRequest("https://x.com/home", "l2"),
                )
            }
        }
        assertTrue(error.message.orEmpty().contains("--probe-url"))
    }

    @Test
    @DisplayName("a 2xx probe is verified at high confidence")
    fun probe2xxIsVerifiedHigh() {
        val result = check(
            FakeSource(cookies = listOf(cookie()), probeAnswer = "1|200|basic|0"),
            probeUrl = "/api/me",
        )

        assertEquals(LoginVerdict.VERIFIED, result.verdict)
        assertEquals(LoginConfidence.HIGH, result.confidence)
        assertEquals(LoginLevel.L2, result.level)
        assertEquals(listOf(LoginLevel.L0, LoginLevel.L1, LoginLevel.L2), result.levelsRun)
        assertTrue(result.evidence.any { it.kind == "fetch" && it.fields["status"] == 200 })
    }

    @Test
    @DisplayName("the per-host probe cool-down returns unknown, not absent")
    fun probeRateLimitReturnsUnknown() = runBlocking {
        val source = FakeSource(cookies = listOf(cookie()), probeAnswer = "1|200|basic|0")
        var now = 1_000L
        val verifier = LoginStateVerifier(
            source,
            clock = { now },
            probePolicy = LoginProbePolicy(minIntervalMs = 60_000L),
            probeRateLimiter = LoginProbeRateLimiter(),
        )
        val request = LoginCheckRequest("https://x.com/home", "l2", probeUrl = "/api/me")

        assertEquals(LoginVerdict.VERIFIED, verifier.check(request).verdict)
        assertEquals(1, source.probeReads)

        now += 1_000L
        val limited = verifier.check(request)
        assertEquals(LoginVerdict.UNKNOWN, limited.verdict)
        assertTrue(limited.notes.orEmpty().contains("probe-rate-limited"), limited.notes)
        assertEquals(1, source.probeReads, "a rate-limited probe must not reach the page")

        now += 60_000L
        assertEquals(LoginVerdict.VERIFIED, verifier.check(request).verdict)
        assertEquals(2, source.probeReads)
    }

    @Test
    @DisplayName("disabling active probes returns unknown without a page request")
    fun disabledProbeReturnsUnknown() = runBlocking {
        val source = FakeSource(cookies = listOf(cookie()))
        val verifier = LoginStateVerifier(
            source,
            probePolicy = LoginProbePolicy(enabled = false),
        )

        val result = verifier.check(
            LoginCheckRequest("https://x.com/home", "l2", probeUrl = "/api/me"),
        )

        assertEquals(LoginVerdict.UNKNOWN, result.verdict)
        assertTrue(result.notes.orEmpty().contains("probe-disabled"), result.notes)
        assertEquals(0, source.probeReads)
    }

    @Test
    @DisplayName("the probe timeout comes from the policy")
    fun probeTimeoutComesFromThePolicy() = runBlocking {
        val source = FakeSource(cookies = listOf(cookie()))
        val verifier = LoginStateVerifier(
            source,
            probePolicy = LoginProbePolicy(timeoutMs = 1_500L),
        )

        verifier.check(LoginCheckRequest("https://x.com/home", "l2", probeUrl = "/api/me"))

        assertTrue(
            source.lastProbeExpression.orEmpty().contains("1500"),
            source.lastProbeExpression,
        )
    }

    @Test
    @DisplayName("a 401 probe is absent at high confidence")
    fun probe401IsAbsentHigh() {
        val result = check(
            FakeSource(cookies = listOf(cookie()), probeAnswer = "0|401|basic|0"),
            probeUrl = "/api/me",
        )

        assertEquals(LoginVerdict.ABSENT, result.verdict)
        assertEquals(LoginConfidence.HIGH, result.confidence)
        assertEquals(LoginLevel.L2, result.level)
    }

    @Test
    @DisplayName("a manual redirect probe is absent at medium confidence")
    fun probeRedirectIsAbsentMedium() {
        val result = check(
            FakeSource(cookies = listOf(cookie()), probeAnswer = "0|0|opaqueredirect|0"),
            probeUrl = "/api/me",
        )

        assertEquals(LoginVerdict.ABSENT, result.verdict)
        assertEquals(LoginConfidence.MEDIUM, result.confidence)
        assertEquals(LoginLevel.L2, result.level)
    }

    @Test
    @DisplayName("a failed or blocked probe is unknown, not absent")
    fun probeFailureIsUnknown() {
        val result = check(
            FakeSource(
                cookies = listOf(cookie()),
                probeFailure = IllegalStateException("blocked by CSP"),
            ),
            probeUrl = "/api/me",
        )

        assertEquals(LoginVerdict.UNKNOWN, result.verdict)
        assertEquals(LoginConfidence.MEDIUM, result.confidence)
        assertEquals(LoginLevel.L2, result.level)
        assertTrue(result.notes.orEmpty().contains("probe-failed"))
    }

    @Test
    @DisplayName("L2 needs a page on the target host")
    fun probeNeedsAPageOnTheTargetHost() {
        val result = check(
            FakeSource(
                pageUrl = "https://other.example/home",
                cookies = listOf(cookie()),
            ),
            probeUrl = "/api/me",
        )

        assertEquals(LoginVerdict.UNKNOWN, result.verdict)
        assertEquals(LoginLevel.L2, result.level)
        assertTrue(result.notes.orEmpty().contains("no-page-on-host"))
    }

    @Test
    @DisplayName("a cross-origin probe URL is rejected")
    fun crossOriginProbeIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                LoginStateVerifier(FakeSource()).check(
                    LoginCheckRequest(
                        "https://x.com/home",
                        "l2",
                        probeUrl = "https://evil.example/api",
                    ),
                )
            }
        }
    }

    @Test
    @DisplayName("probe URLs resolve against the target and must keep scheme/host/port")
    fun probeUrlResolutionKeepsTheOrigin() {
        val target = parseTarget("https://x.com/home")
        assertEquals("https://x.com/api/me", resolveProbeUrl(target, "/api/me")!!.toString())

        assertThrows(IllegalArgumentException::class.java) {
            resolveProbeUrl(target, "https://evil.example/api")
        }
        assertThrows(IllegalArgumentException::class.java) {
            resolveProbeUrl(target, "http://x.com/api")
        }
        assertThrows(IllegalArgumentException::class.java) {
            resolveProbeUrl(target, "https://x.com:8443/api")
        }
    }

    @Test
    @DisplayName("same-origin uses the effective default ports")
    fun sameOriginUsesEffectivePorts() {
        assertTrue(sameOrigin("https://x.com:443/a", "https://x.com/b"))
        assertTrue(sameOrigin("http://x.com:80/a", "http://x.com/b"))
        assertFalse(sameOrigin("http://x.com/a", "https://x.com/a"))
        assertFalse(sameOrigin("https://x.com:8443/a", "https://x.com/a"))
    }

    @Test
    @DisplayName("the probe script escapes the URL instead of concatenating it raw")
    fun probeScriptEscapesTheUrl() {
        assertEquals("\"a\\\"b\"", jsString("a\"b"))
        val script = buildProbeJs("https://x.com/api?a=\"b\"", 3000)
        assertTrue(script.contains("await fetch"), script)
        assertTrue(script.contains("\\\"b\\\""), script)
        assertTrue(script.contains("redirect: 'manual'"), script)
    }

    @Test
    @DisplayName("--full runs every level and L2 outranks the page/cookie evidence")
    fun fullRunsEveryLevelAndL2Wins() {
        val result = check(
            FakeSource(dom = "1|0|0|1", probeAnswer = "1|200|basic|0"),
            probeUrl = "/api/me",
            full = true,
        )

        assertEquals(LoginVerdict.VERIFIED, result.verdict)
        assertEquals(LoginConfidence.HIGH, result.confidence)
        assertEquals(LoginLevel.L2, result.level)
        assertEquals(listOf(LoginLevel.L0, LoginLevel.L1, LoginLevel.L2), result.levelsRun)
    }

    @Test
    @DisplayName("a non-http URL is rejected instead of being guessed")
    fun nonHttpUrlIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                LoginStateVerifier(FakeSource()).check(LoginCheckRequest("x.com/home"))
            }
        }
    }

    @Test
    @DisplayName("the result map is lowercase and carries no cookie value")
    fun resultMapIsStableAndValueFree() {
        val result = check(FakeSource(dom = "0|0|0|0", cookies = listOf(cookie())))
        val map = result.toMap()

        assertEquals("unknown", map["verdict"])
        assertEquals("medium", map["confidence"])
        assertEquals("L1", map["level"])
        assertFalse(map.toString().contains("value", ignoreCase = true))
    }

    @Test
    @DisplayName("cookie domain matching is suffix-aware and IP-safe")
    fun cookieDomainMatchingIsSuffixAware() {
        assertTrue(cookieDomainMatches("x.com", ".x.com"))
        assertTrue(cookieDomainMatches("www.x.com", "x.com"))
        assertFalse(cookieDomainMatches("notx.com", "x.com"))
        assertFalse(cookieDomainMatches("x.com.evil", "x.com"))
        assertFalse(cookieDomainMatches("10.0.0.2", "0.0.2"))
        assertTrue(cookieDomainMatches("10.0.0.2", "10.0.0.2"))
    }

    @Test
    @DisplayName("the cache returns a cached copy and expires on its TTL")
    fun cacheHonoursTtl() {
        var now = 0L
        val cache = LoginCheckCache { now }
        val result = LoginCheckResult(
            url = "https://x.com/home",
            host = "x.com",
            verdict = LoginVerdict.UNKNOWN,
            confidence = LoginConfidence.MEDIUM,
            level = LoginLevel.L1,
            levelsRun = listOf(LoginLevel.L1),
            evidence = emptyList(),
            checkedAtEpochMillis = now,
            ttlSeconds = 30,
        )
        cache.put("k", result)

        val hit = cache.get("k")
        assertNotNull(hit)
        assertTrue(hit!!.cached)

        now = 30_001
        assertNull(cache.get("k"))
    }
}
