package ai.platon.browser4.common

/**
 * Diagnostic switches for pipeline / performance experiments.
 *
 * Every switch defaults to `false` and is only effective when the master switch
 * `browser4.diagnosis=true` is also set. Turning on a single switch by itself does nothing, so a
 * stray `-Dbrowser4.diag.*` property can never change production behaviour.
 *
 * Usage: `-Dbrowser4.diagnosis=true -Dbrowser4.diag.skipPostFetch=true`.
 */
object B4Diagnosis {
    /** Master switch; all diagnostic switches below stay off unless this is `true`. */
    const val DIAGNOSIS = "browser4.diagnosis"

    /** Skip parsing/persist/DOM-feature/X-SQL post-fetch stages in a load (benchmark only). */
    const val SKIP_POST_FETCH = "browser4.diag.skipPostFetch"

    /** Skip the pre-navigation RPA `waitForPreviousPage` humanization delay (benchmark only). */
    const val SKIP_RPA_WAIT = "browser4.diag.skipRpaWait"

    /** True when the master diagnosis switch is on. */
    fun isDiagnosis(): Boolean = System.getProperty(DIAGNOSIS) == "true"

    /** True when both the master diagnosis switch and [switch] are `true`; [switch] defaults to false. */
    fun isSwitchEnabled(switch: String): Boolean =
        isDiagnosis() && System.getProperty(switch) == "true"

    /** True when post-fetch stages (parse/persist/DOM features/X-SQL) should be skipped. */
    fun skipPostFetch(): Boolean = isSwitchEnabled(SKIP_POST_FETCH)

    /** True when the pre-navigation RPA wait should be skipped. */
    fun skipRpaWait(): Boolean = isSwitchEnabled(SKIP_RPA_WAIT)
}
