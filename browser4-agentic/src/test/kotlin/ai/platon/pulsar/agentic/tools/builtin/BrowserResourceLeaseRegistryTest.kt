package ai.platon.pulsar.agentic.tools.builtin

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Run-level browser-resource leases.
 *
 * The bug this guards: two browsing tasks could select the same named session / CDP endpoint and
 * both drive it — one navigates while the other reads, and both report the browser as broken. A
 * lease makes the second selection fail with `RESOURCE_BUSY` before it runs anything, and a
 * crashed run's lease is reclaimed instead of blocking the resource forever.
 */
@DisplayName("browser resource leases are run-scoped and reclaimed when stale")
class BrowserResourceLeaseRegistryTest {

    private var now = 1_000_000L
    private lateinit var registry: BrowserResourceLeaseRegistry

    @BeforeEach
    fun setUp() {
        now = 1_000_000L
        registry = BrowserResourceLeaseRegistry(clock = { now }, staleAfterMs = 60_000L)
    }

    @AfterEach
    fun tearDown() {
        BrowserResourceLeases.resetForTests()
    }

    private fun acquire(owner: String, vararg resources: String) =
        registry.acquire(owner, resources.toList())

    @Test
    @DisplayName("a second run is refused while the first holds the resource")
    fun secondOwnerIsRefused() {
        val first = acquire("run-a", "slot:work", "cdp:127.0.0.1:9222")
        assertTrue(first is BrowserResourceLeaseRegistry.AcquireResult.Acquired, "$first")
        assertEquals(2, registry.size)

        val second = acquire("run-b", "slot:work", "cdp:127.0.0.1:9222")
        assertTrue(second is BrowserResourceLeaseRegistry.AcquireResult.Busy, "$second")
        second as BrowserResourceLeaseRegistry.AcquireResult.Busy
        assertEquals("slot:work", second.resource)
        assertEquals("run-a", second.ownerRunId)
        assertEquals("run-a", registry.holder("slot:work")?.ownerRunId)
        assertFalse(
            registry.holder("cdp:127.0.0.1:9222")?.ownerRunId == "run-b",
            "a refused acquisition must not grab any resource"
        )
    }

    @Test
    @DisplayName("re-selecting the same resource by the same run is idempotent")
    fun sameOwnerReselectIsIdempotent() {
        assertTrue(acquire("run-a", "slot:work") is BrowserResourceLeaseRegistry.AcquireResult.Acquired)
        val again = acquire("run-a", "slot:work")
        assertTrue(again is BrowserResourceLeaseRegistry.AcquireResult.Acquired, "$again")
        assertEquals(1, registry.size)
        assertEquals("run-a", registry.holder("slot:work")?.ownerRunId)
    }

    @Test
    @DisplayName("a lease with no heartbeat is reclaimed after the stale window")
    fun staleLeaseIsReclaimed() {
        assertTrue(acquire("run-crashed", "slot:work") is BrowserResourceLeaseRegistry.AcquireResult.Acquired)

        // Not stale yet: the second run is still refused.
        now += 30_000L
        assertTrue(acquire("run-b", "slot:work") is BrowserResourceLeaseRegistry.AcquireResult.Busy)

        // Past the stale window (the dead run never heartbeats): reclaimed, not leaked.
        now += 31_000L
        val after = acquire("run-b", "slot:work")
        assertTrue(after is BrowserResourceLeaseRegistry.AcquireResult.Acquired, "$after")
        after as BrowserResourceLeaseRegistry.AcquireResult.Acquired
        assertEquals(listOf("slot:work"), after.reclaimed)
        assertEquals("run-b", registry.holder("slot:work")?.ownerRunId)
    }

    @Test
    @DisplayName("a heartbeat keeps a live run's lease past the stale window")
    fun heartbeatKeepsLiveLease() {
        assertTrue(acquire("run-live", "slot:work") is BrowserResourceLeaseRegistry.AcquireResult.Acquired)
        now += 50_000L
        registry.touch("run-live")
        now += 50_000L // 100s since acquisition, but only 50s since the heartbeat
        assertTrue(
            acquire("run-b", "slot:work") is BrowserResourceLeaseRegistry.AcquireResult.Busy,
            "a live run must keep the resource it is driving"
        )
    }

    @Test
    @DisplayName("release only frees the owner's own leases")
    fun releaseIsOwnerScoped() {
        assertTrue(acquire("run-a", "slot:work") is BrowserResourceLeaseRegistry.AcquireResult.Acquired)
        assertTrue(acquire("run-b", "slot:other") is BrowserResourceLeaseRegistry.AcquireResult.Acquired)

        assertEquals(listOf("slot:work"), registry.release("run-a"))
        assertNull(registry.holder("slot:work"))
        assertEquals("run-b", registry.holder("slot:other")?.ownerRunId)

        // Releasing someone else's resource does nothing.
        registry.release("run-a", listOf("slot:other"))
        assertNotNull(registry.holder("slot:other"))
    }

    @Test
    @DisplayName("re-selection releases the resources the run no longer uses")
    fun releaseExceptKeepsOnlyTheNewSelection() {
        assertTrue(
            acquire("run-a", "slot:work", "cdp:127.0.0.1:9222") is
                BrowserResourceLeaseRegistry.AcquireResult.Acquired
        )
        registry.releaseExcept("run-a", listOf("slot:work"))
        assertNotNull(registry.holder("slot:work"))
        assertNull(registry.holder("cdp:127.0.0.1:9222"))
    }

    @Test
    @DisplayName("a selection's resources are slot + transport, normalized so the same browser matches")
    fun channelResourceKeysDescribeWhatIsBound() {
        assertEquals(
            listOf("slot:work", "cdp:127.0.0.1:9222"),
            channelResourceKeys("-s work attach --cdp http://localhost:9222/")
        )
        assertEquals(
            listOf("slot:default", "cdp:127.0.0.1:9222"),
            channelResourceKeys("attach --cdp 9222")
        )
        assertEquals(
            listOf("slot:default", "cdp:channel:chrome"),
            channelResourceKeys("attach --cdp chrome")
        )
        assertEquals(
            listOf("slot:default", "extension:msedge"),
            channelResourceKeys("attach --extension msedge")
        )
        assertEquals(
            listOf("slot:default", "extension:default"),
            channelResourceKeys("attach --extension")
        )
        assertEquals(
            listOf("slot:default", "server:http://remote:18182"),
            channelResourceKeys("attach --endpoint http://Remote:18182/")
        )
        // open / reuse bind only the slot: the slot is their exclusive resource.
        assertEquals(listOf("slot:default"), channelResourceKeys("open --headless https://example.com"))
        assertEquals(listOf("slot:work"), channelResourceKeys("-s work reuse"))
        // The quotes PowerShell/Git Bash put around a value do not change the identity.
        assertEquals(
            listOf("slot:work", "cdp:127.0.0.1:9222"),
            channelResourceKeys("-s \"work\" attach --cdp \"http://127.0.0.1:9222\"")
        )
    }

    @Test
    @DisplayName("the busy refusal names the owner, the resource and the typed code")
    fun busyRefusalIsActionable() {
        val text = resourceBusyRefusal(
            BrowserResourceLeaseRegistry.AcquireResult.Busy(
                resource = "slot:work",
                ownerRunId = "task-42",
                heldForMs = 12_500L,
            )
        )
        assertTrue(text.contains("RESOURCE_BUSY"), text)
        assertTrue(text.contains("slot:work"), text)
        assertTrue(text.contains("task-42"), text)
        assertTrue(text.contains("12s"), text)
        assertTrue(text.contains("gate stays closed"), text)
        assertTrue(text.contains("do not swap to a different browser"), text)
    }
}
