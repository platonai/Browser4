package ai.platon.pulsar.rest.session

import ai.platon.pulsar.rest.session.PulsarSessionManager.Companion.swarmChannelRefusal
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A swarm session cannot pick the browser engine itself: the swarm scrape path runs on the
 * shared browser components, whose engine is fixed by the server configuration. The backend
 * must refuse a conflicting `channel` capability instead of silently driving Chrome for a
 * session that asked for moli (issue #664 / I1).
 *
 * These tests pin the decision, not the plumbing: [swarmChannelRefusal] is pure, so every
 * case below is decided without a browser or a backend.
 */
@DisplayName("swarm channel vs the pool's engine")
class SwarmChannelGuardTest {

    @Test
    fun noChannelCapabilityIsNeverRefused() {
        // The CLI's `swarm create` sends no channel today; that must keep working unchanged.
        assertNull(swarmChannelRefusal(null, null))
        assertNull(swarmChannelRefusal(null, "moli"))
        assertNull(swarmChannelRefusal("   ", "moli"))
    }

    @Test
    fun thePoolsOwnChannelIsAccepted() {
        assertNull(swarmChannelRefusal("moli", "moli"))
        assertNull(swarmChannelRefusal("Moli", " moli "))
        // nothing configured server-side = the default Chrome
        assertNull(swarmChannelRefusal("chrome", null))
        assertNull(swarmChannelRefusal("Chrome", "  "))
    }

    @Test
    fun aliasesOfTheSameEngineAreAccepted() {
        // `google-chrome` and `chrome` resolve to the same built-in resolver.
        assertNull(swarmChannelRefusal("google-chrome", "chrome"))
    }

    @Test
    fun aDifferentEngineIsRefusedWithTheWorkaroundInTheMessage() {
        val refusal = swarmChannelRefusal("moli", "chrome")
        assertNotNull(refusal, "a moli request on a Chrome pool must be refused")
        assert(refusal.contains("moli")) { "the message must name the requested engine: $refusal" }
        assert(refusal.contains("browser.channel=chrome")) { "the message must name the pool's engine: $refusal" }
        assert(refusal.contains("BROWSER4_SERVER_OPTS")) { "the message must carry the workaround: $refusal" }
        assert(refusal.contains("issues/664")) { "the message must link the tracking issue: $refusal" }
    }

    @Test
    fun aMoliRequestOnAnUnconfiguredPoolIsRefused() {
        // No `browser.channel` server-side means the pool drives Chrome, so moli cannot be honoured.
        val refusal = swarmChannelRefusal("moli", null)
        assertNotNull(refusal)
        assert(refusal.contains("browser.channel=chrome")) { "default pool is Chrome: $refusal" }
    }

    @Test
    fun anUnknownRequestedChannelIsRefusedRatherThanDrivingThePoolEngine() {
        val refusal = swarmChannelRefusal("no-such-engine", "chrome")
        assertNotNull(refusal)
        assert(refusal.contains("no-such-engine")) { refusal }
    }
}
