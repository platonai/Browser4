package ai.platon.pulsar.protocol.browser

/**
 * A bounded, tri-state answer to "is this browser's CDP link still usable?".
 *
 * The base library answers that question with `Browser.isConnected` / `Browser.healthy()`, and both
 * are real CDP round trips (a 2 s `Browser.getVersion`) that report a *timeout* exactly like a
 * *lost socket* — `false`. Callers that poll them (the non-Chromium engine watcher, readiness
 * loops, the session health gate) therefore cannot tell "the engine is busy" from "the engine is
 * gone", and the ones that act on `false` either reap a live engine mid-work or keep a dead one
 * holding its exclusive profile lock (Browser4base #29).
 *
 * This is the single generic extension point for that distinction: a [ai.platon.pulsar.chrome.ChromeService]
 * may also implement this interface to answer with the transport state it already knows, so the
 * caller can treat [Result.UNRESPONSIVE] as "slow, not dead" without guessing. No implementation
 * is required — a caller that finds no probe keeps its previous boolean behaviour, so a standard
 * Chromium transport is unaffected.
 */
interface CdpLivenessProbe {

    /**
     * What one bounded probe observed.
     */
    enum class Result {
        /** The socket answered inside the timeout. */
        ALIVE,

        /** The socket is still open but did not answer in time: the engine is busy, not dead. */
        UNRESPONSIVE,

        /** The socket is gone: nothing can be driven over it any more. */
        CLOSED,
    }

    /**
     * Probe the CDP link, waiting at most [timeoutMillis] for an answer.
     *
     * Implementations must never block longer than the timeout plus their own connect cost and
     * must not report [Result.CLOSED] merely because the engine was slow to answer.
     */
    fun probe(timeoutMillis: Long): Result
}
