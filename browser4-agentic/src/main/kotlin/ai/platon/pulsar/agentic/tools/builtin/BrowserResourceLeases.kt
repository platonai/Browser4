package ai.platon.pulsar.agentic.tools.builtin

import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * How long a lease may go without a heartbeat before another run may take it.
 *
 * A heartbeat is written whenever the owning run's channel gate is consulted (every `b4.run` /
 * `b4.selectChannel`), so a *live* run refreshes its leases continuously. The value only bounds
 * how long a **crashed** run (one that never reached `clearChannelSelection`) can block a
 * resource: the task runner releases leases deterministically at task end, and this is the
 * fallback for the paths that bypassed it (JVM killed, coroutine cancelled without the finally,
 * a backend that died mid-task). Half an hour is longer than any observed live gap between two
 * tool calls of one task and short enough that a resource is not lost for a working day.
 */
internal const val CHANNEL_LEASE_STALE_AFTER_MS = 30 * 60_000L

/**
 * Run-level leases over the browser resources a channel selection binds.
 *
 * Why this exists: the channel gate is per run, but the *resources* it selects — the unnamed
 * session slot, a named `-s <name>` session, a CDP endpoint — are process-wide. Two browsing
 * tasks could both `selectChannel("-s work attach --cdp …")` and then drive the same tab: one
 * navigates while the other reads, and both blame the browser for the corruption. The lease
 * makes the second selection fail with `RESOURCE_BUSY` **before** it runs a command, and names
 * the run that holds the resource so the model can wait instead of picking a different browser
 * (which the channel policy forbids for an authorization reason only).
 *
 * Semantics:
 * - the owner is the agent run id (the same id the gate is keyed by);
 * - acquiring is idempotent for the same owner (a re-selection refreshes the heartbeat);
 * - a resource held by a *stale* run (no heartbeat for [CHANNEL_LEASE_STALE_AFTER_MS]) is
 *   reclaimed, and the reclamation is reported to the caller for logging;
 * - acquisition is all-or-nothing: a conflict leaves the registry untouched (no half-bound
 *   run holding one resource of a two-resource command);
 * - nothing here touches the browser: a lease describes intent to use a resource, not the
 *   resource itself.
 */
internal class BrowserResourceLeaseRegistry(
    private val clock: () -> Long = System::currentTimeMillis,
    private val staleAfterMs: Long = CHANNEL_LEASE_STALE_AFTER_MS,
) {
    private val logger = LoggerFactory.getLogger(BrowserResourceLeaseRegistry::class.java)

    /** One held resource. [lastSeenAtMs] is mutated in place by [touch]. */
    internal data class Lease(
        val resource: String,
        val ownerRunId: String,
        val acquiredAtMs: Long,
        @Volatile var lastSeenAtMs: Long,
    )

    internal sealed class AcquireResult {
        /** Every requested resource is now held by [ownerRunId]. */
        internal data class Acquired(
            val resources: List<String>,
            val reclaimed: List<String> = emptyList(),
        ) : AcquireResult()

        /** [resource] is held by a live [ownerRunId] and the acquisition was refused. */
        internal data class Busy(
            val resource: String,
            val ownerRunId: String,
            val heldForMs: Long,
        ) : AcquireResult()
    }

    private val mutex = Any()
    private val leases = ConcurrentHashMap<String, Lease>()

    /** How many resources currently have a lease (diagnostics/tests). */
    val size: Int get() = leases.size

    /**
     * Try to lease every resource in [resources] for [ownerRunId].
     *
     * All-or-nothing: on [AcquireResult.Busy] nothing was acquired and any stale lease that was
     * already reclaimed stays reclaimed (it belonged to a dead run by definition).
     */
    fun acquire(ownerRunId: String, resources: Collection<String>): AcquireResult {
        require(ownerRunId.isNotBlank()) { "a lease needs an owner run id" }
        val wanted = resources.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (wanted.isEmpty()) return AcquireResult.Acquired(emptyList())

        synchronized(mutex) {
            val now = clock()
            val reclaimed = mutableListOf<String>()
            // Phase 1: decide. Never mutate on a conflict, so a two-resource selection can
            // never end up holding one of them.
            for (resource in wanted) {
                val holder = leases[resource] ?: continue
                if (holder.ownerRunId == ownerRunId) continue
                if (now - holder.lastSeenAtMs > staleAfterMs) {
                    reclaimed += resource
                    continue
                }
                return AcquireResult.Busy(
                    resource = resource,
                    ownerRunId = holder.ownerRunId,
                    heldForMs = (now - holder.acquiredAtMs).coerceAtLeast(0),
                )
            }
            // Phase 2: commit.
            reclaimed.forEach { resource ->
                val staleOwner = leases.remove(resource)?.ownerRunId ?: "?"
                logger.warn(
                    "Reclaimed the stale browser resource lease '{}' (owner run {} sent no heartbeat for {}s)",
                    resource, staleOwner, staleAfterMs / 1000
                )
            }
            for (resource in wanted) {
                leases.compute(resource) { _, existing ->
                    if (existing != null && existing.ownerRunId == ownerRunId) {
                        existing.lastSeenAtMs = now
                        existing
                    } else {
                        Lease(resource, ownerRunId, acquiredAtMs = now, lastSeenAtMs = now)
                    }
                }
            }
            if (reclaimed.isNotEmpty()) {
                logger.warn("Reclaimed {} stale browser lease(s) for run {}", reclaimed.size, ownerRunId)
            }
            return AcquireResult.Acquired(wanted, reclaimed)
        }
    }

    /** Refresh every lease [ownerRunId] holds; called on each tool call of a live run. */
    fun touch(ownerRunId: String) {
        if (ownerRunId.isBlank()) return
        val now = clock()
        leases.values.forEach { lease ->
            if (lease.ownerRunId == ownerRunId) lease.lastSeenAtMs = now
        }
    }

    /** Release every lease [ownerRunId] holds, returning the resources that were released. */
    fun release(ownerRunId: String): List<String> {
        if (ownerRunId.isBlank()) return emptyList()
        synchronized(mutex) {
            val released = leases.entries
                .filter { it.value.ownerRunId == ownerRunId }
                .map { it.key }
            released.forEach { leases.remove(it) }
            return released
        }
    }

    /** Release only [resources] still held by [ownerRunId] (a re-selection moved elsewhere). */
    fun release(ownerRunId: String, resources: Collection<String>) {
        if (ownerRunId.isBlank()) return
        synchronized(mutex) {
            resources.forEach { resource ->
                val holder = leases[resource] ?: return@forEach
                if (holder.ownerRunId == ownerRunId) leases.remove(resource, holder)
            }
        }
    }

    /** Release everything [ownerRunId] holds except [keep]. */
    fun releaseExcept(ownerRunId: String, keep: Collection<String>) {
        if (ownerRunId.isBlank()) return
        synchronized(mutex) {
            val keepSet = keep.toSet()
            leases.entries
                .filter { it.value.ownerRunId == ownerRunId && it.key !in keepSet }
                .map { it.key }
                .forEach { leases.remove(it) }
        }
    }

    /** The live lease on [resource], or null. Diagnostics/tests. */
    fun holder(resource: String): Lease? = leases[resource]

    /** Drop every lease; tests only. */
    internal fun resetForTests() {
        synchronized(mutex) { leases.clear() }
    }
}

/**
 * The process-wide lease registry.
 *
 * Process-wide (not per executor/agent) on purpose: the resources it protects — backend session
 * slots and attached endpoints — are process-wide, and two agents in one backend must not drive
 * the same browser. It is bounded by the number of live sessions a task can bind, and leases are
 * released at task end.
 *
 * Known gap, deliberately not papered over: two *different* backends (two JVMs, or a local one
 * and a remote one) cannot coordinate through this registry. The backend that owns the session is
 * the only place the conflict is visible, so a cross-process lease file is the next step if that
 * case ever shows up; a silent "best effort" here would just move the corruption.
 */
internal val BrowserResourceLeases = BrowserResourceLeaseRegistry()

/**
 * The browser resources a channel-selection command binds.
 *
 * - `slot:<name>` — the CLI session slot the command drives (`-s <name>`, else `default`). Two
 *   runs on one slot navigate each other's tab, whatever transport they used.
 * - `attach --cdp <target>` — `cdp:<host:port>` (or `cdp:channel:<name>` for a channel name, which
 *   cannot be resolved to a port without probing the machine).
 * - `attach --extension [channel]` — `extension:<channel|default>`.
 * - `attach --endpoint <url>` — `server:<url>`: the same remote server is one resource even
 *   though its browsers live elsewhere.
 *
 * `reuse` and `open` add nothing beyond the slot: the slot is what they exclusively bind.
 */
internal fun channelResourceKeys(command: String): List<String> {
    val words = shellTokens(command).map { it.trim('"', '\'') }
    var index = 0
    var session: String? = null
    while (index < words.size && words[index].startsWith("-")) {
        val flag = words[index]
        if (flag == "-s" || flag == "--session") {
            session = words.getOrNull(index + 1)
        }
        index += if (flag in B4_GLOBAL_FLAGS_WITH_VALUE) 2 else 1
    }
    val commandName = words.getOrNull(index)?.lowercase() ?: return emptyList()
    val rest = words.drop(index + 1)
    val slot = session?.trim()?.takeIf { it.isNotEmpty() } ?: "default"
    val keys = mutableListOf("slot:$slot")

    fun valueOf(flag: String): String? {
        val flagIndex = rest.indexOf(flag)
        return if (flagIndex >= 0) rest.getOrNull(flagIndex + 1)?.takeIf { !it.startsWith("-") } else null
    }

    when (commandName) {
        "attach" -> {
            valueOf("--cdp")?.let { keys += "cdp:" + normalizeCdpLeaseTarget(it) }
            if ("--extension" in rest) {
                val channel = valueOf("--extension")?.trim()?.lowercase()
                keys += "extension:" + (channel?.takeIf { it.isNotEmpty() } ?: "default")
            }
            valueOf("--endpoint")?.let { keys += "server:" + it.trim().trimEnd('/').lowercase() }
        }
        // `open` / `reuse` bind only the slot; the slot key above already covers them.
        "open", "reuse" -> Unit
    }
    return keys.distinct()
}

/**
 * Normalize a `--cdp` value for lease identity.
 *
 * The same browser must produce the same key for `9222`, `127.0.0.1:9222` and
 * `http://localhost:9222/`, or the lease would guard three different strings and protect
 * nothing. A channel name (`chrome`, `ego-lite`) has no resolvable endpoint before attach, so it
 * stays a channel key — documented limitation rather than a guess.
 */
internal fun normalizeCdpLeaseTarget(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return "default"
    val lower = trimmed.lowercase()
    lower.toIntOrNull()?.let { return "127.0.0.1:$it" }
    val isEndpoint = "://" in lower || ":" in lower
    if (!isEndpoint) return "channel:$lower"
    val withoutScheme = lower.substringAfter("://", lower).trimEnd('/')
    val hostPort = withoutScheme.substringBefore('/')
    return hostPort
        .replace("localhost:", "127.0.0.1:")
        .replace("[::1]:", "127.0.0.1:")
}

/**
 * The `RESOURCE_BUSY` refusal returned when another live run holds a resource the selection
 * needs.
 *
 * The typed `[channel-failure code=…]` line is the same protocol a failed CLI selection uses, so
 * the model reads one shape for "technical failure / authorization failure / busy resource".
 * The gate stays closed: a lease conflict is not a selection.
 */
internal fun resourceBusyRefusal(
    busy: BrowserResourceLeaseRegistry.AcquireResult.Busy,
): String = buildString {
    append("Error: the browser resource '")
    append(busy.resource)
    append("' is already in use by another task run ('")
    append(busy.ownerRunId)
    append("', held for ")
    append(busy.heldForMs / 1000)
    append("s).\n[channel-failure code=RESOURCE_BUSY] two tasks must not drive the same browser ")
    append("slot or endpoint — one would navigate while the other reads. Wait for that task to ")
    append("finish (or close its session), then select this channel again; do not swap to a ")
    append("different browser to get around a busy resource. The gate stays closed until this ")
    append("call succeeds.")
}
