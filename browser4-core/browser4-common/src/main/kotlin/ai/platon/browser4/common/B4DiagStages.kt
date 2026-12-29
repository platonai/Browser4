package ai.platon.browser4.common

import java.util.concurrent.ConcurrentHashMap

/**
 * Per-page stage timestamps for the L2 / D-tier latency breakdown.
 *
 * Only active when `browser4.diagnosis=true`: [mark] and [summary] are no-ops otherwise, so the
 * production path keeps its original behaviour and cost. Marks are keyed by page id and recorded
 * across the fetch pipeline (fetcher, emulator, load component); [summary] turns them into one
 * fixed-format log line per page:
 *
 * ```
 * [B4-DIAG] stage=page url=... totalMs=... poolWaitMs=... preFetchMs=... navigateMs=... settleMs=...
 *           fixedWaitMs=... captureMs=... visitMs=... postProcessMs=... persistMs=...
 * ```
 *
 * A value of -1 means one of the two marks for that span was never recorded (e.g. an early failure
 * or a capture path that does not call `interact`).
 */
object B4DiagStages {
    const val REQUEST_START = "requestStart"
    const val DRIVER_ACQUIRED = "driverAcquired"
    const val WILL_FETCH_START = "willFetchStart"
    const val WILL_FETCH_END = "willFetchEnd"
    const val NAVIGATE_START = "navigateStart"
    const val NAVIGATE_END = "navigateEnd"
    const val SETTLE_END = "settleEnd"
    const val FIXED_WAIT_END = "fixedWaitEnd"
    // Capture sub-steps, in execution order inside interact(). captureMs is the whole span;
    // these split it so a page whose capture cost explodes with document volume (moli on large
    // documents) can be attributed to one step instead of the whole block.
    const val CAPTURE_READY = "captureReady"
    const val CAPTURE_STEADY_END = "captureSteadyEnd"
    const val CAPTURE_LENGTH_END = "captureLengthEnd"
    const val CAPTURE_FEATURES_END = "captureFeaturesEnd"
    const val VISIT_END = "visitEnd"
    const val FETCH_DONE = "fetchDone"
    const val POST_PROCESS_END = "postProcessEnd"
    const val PERSIST_END = "persistEnd"

    private val marks = ConcurrentHashMap<Long, ConcurrentHashMap<String, Long>>()

    /** True when stage timing is enabled (`-Dbrowser4.diagnosis=true`). */
    fun isEnabled(): Boolean = B4Diagnosis.isDiagnosis()

    /** Record a timestamp for [taskId] under [mark]; no-op unless diagnosis mode is on. */
    fun mark(taskId: Long, mark: String) {
        if (!B4Diagnosis.isDiagnosis()) return
        marks.computeIfAbsent(taskId) { ConcurrentHashMap() }[mark] = System.nanoTime()
    }

    /**
     * Build the fixed-format stage line for [taskId] and drop its marks. Returns a line with
     * `note=no-marks` when nothing was recorded, so callers can log unconditionally in diagnosis mode.
     */
    fun summary(taskId: Long, url: String): String {
        val m = marks.remove(taskId)
            ?: return "[B4-DIAG] stage=page url=$url totalMs=-1 note=no-marks"
        fun span(from: String, to: String): Long {
            val a = m[from] ?: return -1L
            val b = m[to] ?: return -1L
            return (b - a) / 1_000_000L
        }
        val total = span(REQUEST_START, PERSIST_END).let {
            if (it >= 0) it else span(REQUEST_START, POST_PROCESS_END)
        }
        return "[B4-DIAG] stage=page url=$url totalMs=$total" +
                " poolWaitMs=${span(REQUEST_START, DRIVER_ACQUIRED)}" +
                " preFetchMs=${span(WILL_FETCH_START, WILL_FETCH_END)}" +
                " navigateMs=${span(NAVIGATE_START, NAVIGATE_END)}" +
                " settleMs=${span(NAVIGATE_END, SETTLE_END)}" +
                " fixedWaitMs=${span(SETTLE_END, FIXED_WAIT_END)}" +
                " captureMs=${span(FIXED_WAIT_END, VISIT_END)}" +
                " runtimeMs=${span(FIXED_WAIT_END, CAPTURE_READY)}" +
                " steadyMs=${span(CAPTURE_READY, CAPTURE_STEADY_END)}" +
                " lenMs=${span(CAPTURE_STEADY_END, CAPTURE_LENGTH_END)}" +
                " featuresMs=${span(CAPTURE_LENGTH_END, CAPTURE_FEATURES_END)}" +
                " visitMs=${span(WILL_FETCH_END, VISIT_END)}" +
                " postProcessMs=${span(FETCH_DONE, POST_PROCESS_END)}" +
                " persistMs=${span(POST_PROCESS_END, PERSIST_END)}"
    }
}
