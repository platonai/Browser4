package ai.platon.pulsar.rest.session

import ai.platon.pulsar.rest.session.PulsarSessionManager.Companion.clampSwarmConcurrency
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * `swarm` must not ask a pool engine for more concurrent page loads than it can sustain.
 *
 * The rule comes from issue #664 / I4: a single engine process can choke when it is asked for
 * several concurrent tabs (moli 1.1.28 answered heavy pages with an empty 200), while one page per
 * process succeeds. An engine in that situation declares `maxConcurrentPagesPerContext = 1`: the
 * ceiling belongs to a **process**, and each browser context is its own process, so a swarm session
 * keeps its contexts and only the tabs are lowered (`4 × 8 → 4 × 1`).
 *
 * moli 1.1.32 no longer declares it (see the plan doc §16), but the arithmetic must stay correct
 * for any engine that does, and for the engine-wide `maxConcurrentPages` fallback. These tests pin
 * that arithmetic, not the plumbing: [clampSwarmConcurrency] takes the ceilings as parameters, so
 * no resolver, backend or browser is involved.
 */
@DisplayName("swarm concurrency vs the pool engine's ceiling")
class SwarmConcurrencyClampTest {

    @Test
    fun aPerProcessCeilingKeepsTheRequestedContexts() {
        val capabilities = caps("maxOpenTabs" to "8", "maxBrowserContexts" to "4")

        val note = clampSwarmConcurrency(capabilities, null, 1)

        assertNotNull(note)
        assertEquals("1", capabilities["maxOpenTabs"], "each process serves one page at a time")
        assertEquals("4", capabilities["maxBrowserContexts"], "contexts are separate processes and must be kept")
        // Both spellings are written: PulsarSettings.parse reads `maxBrowsers`.
        assertEquals("4", capabilities["maxBrowsers"])
        assert(note.contains("maxOpenTabs 8 -> 1")) { "the note must show the reduction: $note" }
        assert(note.contains("each context is a separate process")) { note }
    }

    @Test
    fun aBareCreateOnAPerProcessEngineKeepsTheDefaultContexts() {
        val capabilities = caps()

        val note = clampSwarmConcurrency(capabilities, null, 1)

        assertNotNull(note, "a bare swarm create must not keep 8 tabs on a 1-page-per-process engine")
        assertEquals("1", capabilities["maxOpenTabs"])
        assertEquals("2", capabilities["maxBrowserContexts"], "the documented default contexts stay")
        assert(note.contains("(default) -> 1")) { note }
    }

    @Test
    fun aPerProcessRequestAlreadyWithinTheCeilingIsLeftAlone() {
        val capabilities = caps("maxOpenTabs" to "1", "maxBrowserContexts" to "4")

        assertNull(clampSwarmConcurrency(capabilities, null, 1))
    }

    @Test
    fun anEngineDeclaringOnePageClampsTabsAndContextsToOne() {
        val capabilities = caps("maxOpenTabs" to "6", "maxBrowserContexts" to "2")

        val note = clampSwarmConcurrency(capabilities, 1)

        assertNotNull(note)
        assertEquals("1", capabilities["maxOpenTabs"])
        assertEquals("1", capabilities["maxBrowserContexts"])
        // Both spellings are written: PulsarSettings.parse reads `maxBrowsers`.
        assertEquals("1", capabilities["maxBrowsers"])
        assert(note.contains("maxOpenTabs 6 -> 1")) { "the note must show the reduction: $note" }
    }

    @Test
    fun noRequestedConcurrencyStillGetsClampedToTheCeiling() {
        val capabilities = caps()

        val note = clampSwarmConcurrency(capabilities, 1)

        assertNotNull(note, "a bare swarm create must not keep the 8x2 default on a 1-page engine")
        assertEquals("1", capabilities["maxOpenTabs"])
        assertEquals("1", capabilities["maxBrowsers"])
        assert(note.contains("(default) -> 1")) { note }
    }

    @Test
    fun anEngineWithoutACeilingIsNeverTouched() {
        val capabilities = caps("maxOpenTabs" to "6", "maxBrowserContexts" to "2")

        assertNull(clampSwarmConcurrency(capabilities, null))

        assertEquals("6", capabilities["maxOpenTabs"])
        assertEquals("2", capabilities["maxBrowserContexts"])
        assertNull(capabilities["maxBrowsers"], "an unclamped session must not gain a capability")
    }

    @Test
    fun aHigherCeilingKeepsParallelismWithinTheCeiling() {
        val capabilities = caps("maxOpenTabs" to "8", "maxBrowserContexts" to "2")

        assertNotNull(clampSwarmConcurrency(capabilities, 4))

        val tabs = capabilities["maxOpenTabs"]!!.toInt()
        val contexts = capabilities["maxBrowsers"]!!.toInt()
        assertEquals(4, tabs)
        assertEquals(1, contexts)
        assertEquals(4, tabs * contexts, "pages in flight must not exceed the engine ceiling")
    }

    @Test
    fun aRequestAlreadyWithinTheCeilingIsLeftAlone() {
        val capabilities = caps("maxOpenTabs" to "1", "maxBrowserContexts" to "1")

        assertNull(clampSwarmConcurrency(capabilities, 1))
    }

    @Test
    fun theMaxBrowsersSpellingIsHonouredAsTheRequestedContextCount() {
        val capabilities = caps("maxOpenTabs" to "3", "maxBrowsers" to "5")

        assertNotNull(clampSwarmConcurrency(capabilities, 2))

        assertEquals("2", capabilities["maxOpenTabs"])
        assertEquals("1", capabilities["maxBrowsers"], "2 pages in flight means one context")
    }

    @Test
    fun malformedValuesAreTreatedAsAbsent() {
        val capabilities = caps("maxOpenTabs" to "abc", "maxBrowserContexts" to "0")

        assertNotNull(clampSwarmConcurrency(capabilities, 1))

        assertEquals("1", capabilities["maxOpenTabs"])
        assertEquals("1", capabilities["maxBrowserContexts"])
    }

    @Test
    fun theNoteNamesTheEngineCeiling() {
        val note = clampSwarmConcurrency(caps("maxOpenTabs" to "5"), 2)

        assertNotNull(note)
        assert(note.contains("caps concurrent page loads at 2")) { note }
    }

    private fun caps(vararg pairs: Pair<String, String?>) = linkedMapOf(*pairs)
}
