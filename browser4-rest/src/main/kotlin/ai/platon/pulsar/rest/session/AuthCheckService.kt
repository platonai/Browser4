package ai.platon.pulsar.rest.session

import ai.platon.pulsar.chrome.Browser4LoginProbe
import ai.platon.pulsar.chrome.Browser4WebDriver
import ai.platon.pulsar.chrome.LoginCheckCache
import ai.platon.pulsar.chrome.LoginCheckRequest
import ai.platon.pulsar.chrome.LoginCheckResult
import ai.platon.pulsar.chrome.LoginProbePolicy
import ai.platon.pulsar.chrome.LoginProbeRateLimiter
import ai.platon.pulsar.chrome.LoginStateVerifier

/**
 * Session-scoped entry point for `auth check`.
 *
 * The service deliberately reads `agenticSession.boundDriver` — the accessor that never
 * launches a browser — instead of `ManagedSession.driver` / `getOrCreateBoundDriver()`.
 * A task can therefore call `auth check` before `b4.selectChannel` (or before the first
 * page tool) and get an honest `unknown / no-browser-bound` instead of starting Chrome.
 */
class AuthCheckService(
    private val sessions: (String) -> ManagedSession?,
    private val cache: LoginCheckCache = LoginCheckCache(),
) {

    /** Shared across requests, so the per-host cool-down is not reset by each check. */
    private val probeRateLimiter = LoginProbeRateLimiter()

    suspend fun check(sessionId: String, request: LoginCheckRequest): LoginCheckResult {
        val session = sessions(sessionId)
            ?: throw IllegalArgumentException("Session not found: $sessionId")
        val host = LoginStateVerifier.hostOf(request.url)
        val driver = session.agenticSession.boundDriver as? Browser4WebDriver
            ?: return LoginCheckResult.noBrowser(request.url, host, System.currentTimeMillis())

        val key = cacheKey(sessionId, driver.id.toString(), request)
        if (!request.refresh) {
            cache.get(key)?.let { return it }
        }
        val config = session.agenticSession.sessionConfig
        val policy = LoginProbePolicy(
            enabled = config.getBoolean("browser.login.probe.enabled", true),
            timeoutMs = config.getLong("browser.login.probe.timeoutMs", 3_000L)
                .coerceIn(250L, 30_000L),
            minIntervalMs = (config.getLong("browser.login.probe.minIntervalSeconds", 30L) * 1000L)
                .coerceIn(0L, 3_600_000L),
        )
        val result = LoginStateVerifier(
            Browser4LoginProbe(driver),
            probePolicy = policy,
            probeRateLimiter = probeRateLimiter,
        ).check(request)
        cache.put(key, result)
        return result
    }

    companion object {
        /**
         * Cache identity includes the target URL, not just its host: `/account` (logged in) and
         * `/login` (logged out) are different pages, and sharing one result would report a
         * verified page for the login wall (found by the CLI e2e).
         */
        internal fun cacheKey(sessionId: String, driverId: String, request: LoginCheckRequest): String =
            "$sessionId|$driverId|${request.url}|${request.level ?: "auto"}|" +
                "${request.probeUrl.orEmpty()}|${request.full}"
    }
}
