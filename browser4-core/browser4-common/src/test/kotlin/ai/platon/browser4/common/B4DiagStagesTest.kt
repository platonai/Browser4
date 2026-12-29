package ai.platon.browser4.common

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class B4DiagStagesTest {

    @AfterEach
    fun clearProperties() {
        System.clearProperty(B4Diagnosis.DIAGNOSIS)
    }

    @Test
    @DisplayName("marks are ignored unless the master diagnosis flag is on")
    fun marksAreIgnoredWithoutDiagnosis() {
        B4DiagStages.mark(101L, B4DiagStages.REQUEST_START)
        B4DiagStages.mark(101L, B4DiagStages.PERSIST_END)
        assertFalse(B4DiagStages.isEnabled())
        val line = B4DiagStages.summary(101L, "http://example.com")
        assertTrue(line.contains("note=no-marks"), line)
    }

    @Test
    @DisplayName("summary reports every stage span and drops the marks")
    fun summaryContainsStageSpansWhenEnabled() {
        System.setProperty(B4Diagnosis.DIAGNOSIS, "true")
        val id = 202L
        val order = listOf(
            B4DiagStages.REQUEST_START, B4DiagStages.DRIVER_ACQUIRED,
            B4DiagStages.WILL_FETCH_START, B4DiagStages.WILL_FETCH_END,
            B4DiagStages.NAVIGATE_START, B4DiagStages.NAVIGATE_END,
            B4DiagStages.SETTLE_END, B4DiagStages.FIXED_WAIT_END,
            B4DiagStages.CAPTURE_READY, B4DiagStages.CAPTURE_STEADY_END,
            B4DiagStages.CAPTURE_LENGTH_END, B4DiagStages.CAPTURE_FEATURES_END,
            B4DiagStages.VISIT_END,
            B4DiagStages.FETCH_DONE, B4DiagStages.POST_PROCESS_END, B4DiagStages.PERSIST_END
        )
        order.forEach {
            B4DiagStages.mark(id, it)
            Thread.sleep(2)
        }
        val line = B4DiagStages.summary(id, "http://example.com/p")
        assertTrue(line.startsWith("[B4-DIAG] stage=page url=http://example.com/p"), line)
        listOf(
            "totalMs", "poolWaitMs", "preFetchMs", "navigateMs", "settleMs",
            "fixedWaitMs", "captureMs", "runtimeMs", "steadyMs", "lenMs",
            "featuresMs", "visitMs", "postProcessMs", "persistMs"
        ).forEach { field ->
            assertTrue(line.contains("$field="), "missing $field in $line")
        }
        assertFalse(line.contains("-1"), line)
        assertTrue(B4DiagStages.summary(id, "x").contains("note=no-marks"))

    }
}
