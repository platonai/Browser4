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
    ) : LoginProbeSource {
        var cookieReads = 0

        override suspend fun currentUrl(): String? = pageUrl

        override suspend fun evaluate(expression: String): Any? = dom

        override suspend fun cookieFacts(): List<LoginCookieFact> {
            cookieReads++
            cookieFailure?.let { throw it }
            return cookies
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
    ): LoginCheckResult = runBlocking {
        LoginStateVerifier(source).check(LoginCheckRequest(url, level))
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
    @DisplayName("L2 is rejected until the active probe ships")
    fun l2IsRejected() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                LoginStateVerifier(FakeSource()).check(
                    LoginCheckRequest("https://x.com/home", "l2"),
                )
            }
        }
        assertTrue(error.message.orEmpty().contains("L2"))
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
