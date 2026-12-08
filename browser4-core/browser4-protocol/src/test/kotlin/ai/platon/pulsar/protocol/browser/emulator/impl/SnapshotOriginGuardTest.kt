package ai.platon.pulsar.protocol.browser.emulator.impl

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

@Tag("Unit")
@Tag("Fast")
@DisplayName("Snapshot origin guard")
class SnapshotOriginGuardTest {

    @Test
    @DisplayName("A main-document request verifies a redirected commit")
    fun mainDocumentRequestVerifiesRedirect() {
        assertTrue(
            isSnapshotOriginVerified(
                taskUrl = "http://iana.org",
                committedUrl = "https://www.iana.org/",
                mainRequestReceived = true,
                mainFrameReceived = false,
            )
        )
    }

    @Test
    @DisplayName("A main-frame commit alone verifies a redirected commit")
    fun mainFrameCommitVerifiesRedirect() {
        // moli reports Page.frameNavigated but not Network.requestWillBeSent, so the
        // frame record is the only proof such an engine can give.
        assertTrue(
            isSnapshotOriginVerified(
                taskUrl = "http://iana.org",
                committedUrl = "https://www.iana.org/",
                mainRequestReceived = false,
                mainFrameReceived = true,
            )
        )
    }

    @Test
    @DisplayName("No commit record refuses a document on another host")
    fun noCommitRecordRefusesForeignDocument() {
        assertFalse(
            isSnapshotOriginVerified(
                taskUrl = "https://example.com/",
                committedUrl = "https://www.iana.org/",
                mainRequestReceived = false,
                mainFrameReceived = false,
            )
        )
    }

    @Test
    @DisplayName("No commit record still accepts the same page under a variant query")
    fun noCommitRecordAcceptsVariantQuery() {
        assertTrue(
            isSnapshotOriginVerified(
                taskUrl = "https://example.com/item?psc=1",
                committedUrl = "https://example.com/item?th=1",
                mainRequestReceived = false,
                mainFrameReceived = false,
            )
        )
    }
}
