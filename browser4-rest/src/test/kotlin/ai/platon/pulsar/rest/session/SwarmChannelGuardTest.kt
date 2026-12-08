package ai.platon.pulsar.rest.session

import ai.platon.pulsar.rest.session.PulsarSessionManager.Companion.swarmChannelRefusal
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A swarm session may name any channel the backend can resolve.
 *
 * `ChannelAwareBrowserFetcher` builds channel-scoped browser components for pages whose config
 * names another engine, so the request no longer has to match the server's `browser.channel`
 * (issue #664 / I1). Only an unknown name is refused here — with the supported aliases, so a typo
 * is fixable without reading the registry.
 */
@DisplayName("swarm channel validation")
class SwarmChannelGuardTest {

    @Test
    fun noChannelCapabilityIsNeverRefused() {
        assertNull(swarmChannelRefusal(null))
        assertNull(swarmChannelRefusal("   "))
    }

    @Test
    fun aKnownChannelIsAcceptedRegardlessOfTheServerConfiguration() {
        // The old rule compared the request with the server's browser.channel; per-session
        // channel plumbing removed that constraint.
        assertNull(swarmChannelRefusal("chrome"))
        assertNull(swarmChannelRefusal(" Chrome "))
        assertNull(swarmChannelRefusal("google-chrome"))
    }

    @Test
    fun anUnknownChannelIsRefusedWithTheSupportedAliases() {
        val refusal = swarmChannelRefusal("no-such-engine")
        assertNotNull(refusal, "an unresolvable channel must be refused")
        assertTrue(refusal.contains("no-such-engine"), "the message must name the request: $refusal")
        assertTrue(refusal.contains("'chrome'"), "the message must list the known aliases: $refusal")
        assertTrue(refusal.contains("issues/664"), "the message must link the tracking issue: $refusal")
    }
}
