package ai.platon.pulsar.rest.session

import ai.platon.pulsar.chrome.Browser4LoginProbe
import ai.platon.pulsar.chrome.Browser4WebDriver
import ai.platon.pulsar.chrome.LoginCheckCache
import ai.platon.pulsar.chrome.LoginCheckRequest
import ai.platon.pulsar.chrome.LoginCheckResult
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

    suspend fun check(sessionId: String, request: LoginCheckRequest): LoginCheckResult {
        val session = sessions(sessionId)
            ?: throw IllegalArgumentException("Session not found: $sessionId")
        val host = LoginStateVerifier.hostOf(request.url)
        val driver = session.agenticSession.boundDriver as? Browser4WebDriver
            ?: return LoginCheckResult.noBrowser(request.url, host, System.currentTimeMillis())

        val key = "$sessionId|${driver.id}|$host|${request.level ?: "auto"}|" +
            "${request.probeUrl.orEmpty()}|${request.full}"
        if (!request.refresh) {
            cache.get(key)?.let { return it }
        }
        val result = LoginStateVerifier(Browser4LoginProbe(driver)).check(request)
        cache.put(key, result)
        return result
    }
}
