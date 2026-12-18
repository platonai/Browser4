package ai.platon.pulsar.skeleton.workflow.protocol.http

import ai.platon.pulsar.persist.ProtocolStatus
import ai.platon.pulsar.persist.metadata.ProtocolStatusCodes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("ProtocolStatusTranslator")
class ProtocolStatusTranslatorTest {

    @Test
    @DisplayName("200 maps to success and 404 maps to a failed 404")
    fun basicStatuses() {
        val ok = ProtocolStatusTranslator.translateHttpCode(200)
        assertTrue(ok.isSuccess)

        val notFound = ProtocolStatusTranslator.translateHttpCode(404)
        assertTrue(notFound.isFailed)
        assertEquals(ProtocolStatusCodes.SC_NOT_FOUND, notFound.minorCode)
        assertEquals("404", notFound.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
    }

    @Test
    @DisplayName("5xx keep their own HTTP code and reason instead of EXCEPTION")
    fun serverErrorsKeepOwnCode() {
        listOf(
            500 to "Internal Server Error",
            502 to "Bad Gateway",
            503 to "Service Unavailable",
            504 to "Gateway Timeout",
        ).forEach { (code, text) ->
            val status = ProtocolStatusTranslator.translateHttpCode(code, text)
            assertTrue(status.isFailed)
            assertEquals(code, status.minorCode)
            assertEquals("HTTP $code $text", status.reason)
            assertEquals(code.toString(), status.getArgOrElse(ProtocolStatus.ARG_HTTP_CODE, ""))
        }

        val noText = ProtocolStatusTranslator.translateHttpCode(503)
        assertTrue(noText.isFailed)
        assertEquals(503, noText.minorCode)
        assertEquals("HTTP 503", noText.reason)
    }

    @Test
    @DisplayName("201/202 resolve to success; 204/206 keep their own failed code")
    fun other2xxStatuses() {
        listOf(201, 202, 203, 205).forEach { code ->
            assertTrue(ProtocolStatusTranslator.translateHttpCode(code).isSuccess, "expected success for $code")
        }
        listOf(204 to "No Content", 206 to "Partial Content").forEach { (code, text) ->
            val status = ProtocolStatusTranslator.translateHttpCode(code, text)
            assertTrue(status.isFailed, "expected failed for $code")
            assertEquals(code, status.minorCode)
            assertEquals("HTTP $code $text", status.reason)
        }
    }

    @Test
    @DisplayName("unspecified client errors still collapse to EXCEPTION")
    fun otherStatusesUnchanged() {
        val forbidden = ProtocolStatusTranslator.translateHttpCode(403)
        assertTrue(forbidden.isFailed)
        assertEquals(ProtocolStatusCodes.EXCEPTION, forbidden.minorCode)
        assertFalse(forbidden.isSuccess)
    }
}
