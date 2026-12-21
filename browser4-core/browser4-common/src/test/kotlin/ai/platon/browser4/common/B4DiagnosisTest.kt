package ai.platon.browser4.common

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class B4DiagnosisTest {

    private val properties = listOf(B4Diagnosis.DIAGNOSIS, B4Diagnosis.SKIP_POST_FETCH, B4Diagnosis.SKIP_RPA_WAIT)

    @AfterEach
    fun clearProperties() {
        properties.forEach { System.clearProperty(it) }
    }

    @Test
    @DisplayName("diagnostic switches are off by default")
    fun switchesAreOffByDefault() {
        assertFalse(B4Diagnosis.skipPostFetch())
        assertFalse(B4Diagnosis.skipRpaWait())
    }

    @Test
    @DisplayName("a switch alone does not turn on without the master diagnosis flag")
    fun switchAloneIsIgnored() {
        System.setProperty(B4Diagnosis.SKIP_POST_FETCH, "true")
        System.setProperty(B4Diagnosis.SKIP_RPA_WAIT, "true")
        assertFalse(B4Diagnosis.skipPostFetch())
        assertFalse(B4Diagnosis.skipRpaWait())
    }

    @Test
    @DisplayName("the master diagnosis flag alone does not turn on any switch")
    fun masterFlagAloneDoesNotEnableSwitches() {
        System.setProperty(B4Diagnosis.DIAGNOSIS, "true")
        assertFalse(B4Diagnosis.skipPostFetch())
        assertFalse(B4Diagnosis.skipRpaWait())
    }

    @Test
    @DisplayName("a switch turns on only together with the master diagnosis flag")
    fun switchWithMasterFlagTurnsOn() {
        System.setProperty(B4Diagnosis.DIAGNOSIS, "true")
        System.setProperty(B4Diagnosis.SKIP_POST_FETCH, "true")
        assertTrue(B4Diagnosis.skipPostFetch())
        assertFalse(B4Diagnosis.skipRpaWait())

        System.setProperty(B4Diagnosis.SKIP_RPA_WAIT, "true")
        assertTrue(B4Diagnosis.skipRpaWait())
    }
}
