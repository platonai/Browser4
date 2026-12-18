package ai.platon.pulsar.skeleton.workflow.protocol.http

import ai.platon.pulsar.browser.privacy.BlockedChallengeException
import ai.platon.pulsar.browser.privacy.BlockedResponseArgs
import ai.platon.pulsar.browser.privacy.RateLimitedException
import ai.platon.pulsar.persist.ProtocolStatus
import ai.platon.pulsar.persist.ProtocolStatus.Companion.ARG_HTTP_CODE
import ai.platon.pulsar.persist.ProtocolStatus.Companion.ARG_REASON
import ai.platon.pulsar.persist.RetryScope
import ai.platon.pulsar.persist.metadata.ProtocolStatusCodes
import ai.platon.pulsar.persist.metadata.ProtocolStatusCodes.REQUEST_TIMEOUT
import org.apache.hc.core5.http.HttpStatus

object ProtocolStatusTranslator {

    /**
     * Arg key marking a successful main-document fetch whose HTTP status was 206
     * (partial content): the document is usable but may be truncated.
     */
    const val ARG_PARTIAL_CONTENT: String = "partialContent"

    fun translateHttpCode(httpCode: Int, statusText: String = ""): ProtocolStatus {
        return when (httpCode) {
            200 -> ProtocolStatus.STATUS_SUCCESS
            in 201..299 -> {
                when (httpCode) {
                    // 204 (no content) has no document to record: a browser does not even
                    // commit the navigation, so the page still shows the previous document.
                    // It keeps its own HTTP code and fails instead of being taken as a
                    // complete page.
                    204 -> {
                        val reason = if (statusText.isBlank()) "HTTP $httpCode" else "HTTP $httpCode $statusText"
                        ProtocolStatus.failed(httpCode, ARG_HTTP_CODE, httpCode, ARG_REASON, reason)
                    }
                    // 206 (partial content) is accepted as success: the document is usable
                    // in most scraping scenarios, but it may be truncated, so the status is
                    // marked with [ARG_PARTIAL_CONTENT] for callers that care.
                    206 -> ProtocolStatus(ProtocolStatus.STATUS_SUCCESS.majorCode, httpCode).also {
                        it.args[ARG_HTTP_CODE] = httpCode.toString()
                        it.args[ARG_PARTIAL_CONTENT] = "true"
                        if (statusText.isNotBlank()) {
                            it.args[ARG_REASON] = "HTTP $httpCode $statusText"
                        }
                    }
                    else -> ProtocolStatus.STATUS_SUCCESS
                }
            }
            304 -> ProtocolStatus.STATUS_NOTMODIFIED
            in 300..399 -> {
                // handle redirect
                // some broken servers, such as MS IIS, use lowercase header name...
                val code = when (httpCode) {
                    HttpStatus.SC_MULTIPLE_CHOICES -> ProtocolStatusCodes.MOVED_PERMANENTLY
                    HttpStatus.SC_MOVED_PERMANENTLY, HttpStatus.SC_USE_PROXY -> ProtocolStatusCodes.MOVED_PERMANENTLY
                    HttpStatus.SC_MOVED_TEMPORARILY, HttpStatus.SC_SEE_OTHER, HttpStatus.SC_TEMPORARY_REDIRECT -> ProtocolStatusCodes.MOVED_TEMPORARILY
                    else -> ProtocolStatusCodes.MOVED_PERMANENTLY
                }
                // handle redirection in the higher layer.
                // page.getMetadata().set(ARG_REDIRECT_TO_URL, url.toString());
                ProtocolStatus.failed(code, ARG_HTTP_CODE, httpCode)
            }
            HttpStatus.SC_BAD_REQUEST -> {
                ProtocolStatus.failed(ProtocolStatusCodes.GONE, ARG_HTTP_CODE, httpCode)
            }
            HttpStatus.SC_UNAUTHORIZED -> { // requires authorization, but no valid auth provided.
                ProtocolStatus.failed(ProtocolStatusCodes.UNAUTHORIZED, ARG_HTTP_CODE, httpCode)
            }
            HttpStatus.SC_NOT_FOUND -> { // GONE
                ProtocolStatus.failed(ProtocolStatusCodes.SC_NOT_FOUND, ARG_HTTP_CODE, httpCode)
            }
            HttpStatus.SC_REQUEST_TIMEOUT -> { // TIMEOUT
                ProtocolStatus.failed(REQUEST_TIMEOUT, ARG_HTTP_CODE, httpCode)
            }
            HttpStatus.SC_GONE -> { // permanently GONE
                ProtocolStatus.failed(ProtocolStatusCodes.GONE, ARG_HTTP_CODE, httpCode)
            }
            in 500..599 -> {
                // Server errors keep their own HTTP code (500/502/503/504/...) instead of
                // being collapsed into EXCEPTION(1462), so callers can tell them apart.
                val reason = if (statusText.isBlank()) "HTTP $httpCode" else "HTTP $httpCode $statusText"
                ProtocolStatus.failed(httpCode, ARG_HTTP_CODE, httpCode, ARG_REASON, reason)
            }
            else -> {
                ProtocolStatus.failed(ProtocolStatusCodes.EXCEPTION, ARG_HTTP_CODE, httpCode)
            }
        }
    }

    /**
     * Build a concise human-readable retry reason from the blocked-response args carried
     * by [status], so a caller watching an in-progress retry can tell anti-bot challenges
     * and rate limiting apart. Falls back to the raw `reason` string.
     */
    fun describeRetryReason(status: ProtocolStatus): String {
        val rawReason = status.reason?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val kind = status.getArgOrElse(BlockedResponseArgs.KIND, "").takeIf { it.isNotBlank() }
        val rule = status.getArgOrElse(BlockedResponseArgs.RULE, "").takeIf { it.isNotBlank() }
        val detail = status.getArgOrElse(BlockedResponseArgs.MESSAGE, "").takeIf { it.isNotBlank() }
        if (detail == null && kind == null && rule == null) {
            return rawReason ?: "transient failure"
        }

        val retryAfter = status.getArgOrElse(BlockedResponseArgs.RETRY_AFTER, "")
        return buildString {
            append(detail ?: "HTTP ${status.getArgOrElse(ARG_HTTP_CODE, "blocked")}")
            if (kind != null || rule != null) {
                append(" [").append(kind ?: "blocked")
                if (rule != null) append(": ").append(rule)
                append("]")
            }
            if (retryAfter.isNotBlank() && detail?.contains("retryAfter") != true) {
                append(", retryAfter=").append(retryAfter).append("ms")
            }
        }
    }

    /**
     * Translate the last retry status into a terminal failed status when the retry
     * budget is exhausted, preserving the cause instead of dropping it into a bare
     * `SC_REQUEST_TIMEOUT`.
     *
     * - Blocked / rate-limited retries become `failed(httpCode)` (`403`/`429`) with a
     *   reason that keeps the matched rule, classification message, retry delay and
     *   attempt count; the structured args (`blockedKind`, `blockedRule`, `retryAfter`,
     *   `httpCode`) are copied onto the result.
     * - Other retries keep `SC_REQUEST_TIMEOUT` but carry the last reason in the new
     *   diagnostic message (and preserve `httpCode` if present).
     */
    fun translateExhaustedRetry(status: ProtocolStatus, attempts: Int): ProtocolStatus {
        val rawReason = status.reason?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val rateLimited = status.isRetry(RetryScope.PRIVACY, RateLimitedException::class.java)
        val challenge = status.isRetry(RetryScope.PRIVACY, BlockedChallengeException::class.java)
        if (!rateLimited && !challenge) {
            val message = buildString {
                append("retry budget exhausted")
                if (attempts > 0) append(" after ").append(attempts).append(" attempts")
                if (rawReason != null) append(": ").append(rawReason)
            }
            val args = mutableListOf<Any>(ARG_REASON, message)
            val httpCode = status.getArgOrElse(ARG_HTTP_CODE, "")
            if (httpCode.isNotBlank()) {
                args.add(ARG_HTTP_CODE)
                args.add(httpCode)
            }
            return ProtocolStatus.failed(ProtocolStatusCodes.SC_REQUEST_TIMEOUT, *args.toTypedArray())
        }

        val httpCode = status.getArgOrElse(ARG_HTTP_CODE, "").toIntOrNull() ?: if (rateLimited) 429 else 403
        val kind = status.getArgOrElse(BlockedResponseArgs.KIND, "").ifBlank {
            if (rateLimited) "rate_limited" else "challenge"
        }
        val rule = status.getArgOrElse(BlockedResponseArgs.RULE, "").takeIf { it.isNotBlank() }
        val detail = status.getArgOrElse(BlockedResponseArgs.MESSAGE, "").takeIf { it.isNotBlank() }
        val retryAfter = status.getArgOrElse(BlockedResponseArgs.RETRY_AFTER, "").takeIf { it.isNotBlank() }
        val message = buildString {
            append(detail ?: "HTTP $httpCode blocked")
            append(" [").append(kind)
            if (rule != null) append(": ").append(rule)
            append("]")
            if (retryAfter != null && detail?.contains("retryAfter") != true) {
                append(", retryAfter=").append(retryAfter).append("ms")
            }
            if (attempts > 0) append(" after ").append(attempts).append(" attempts")
            append(" (retry budget exhausted)")
        }
        val result = ProtocolStatus.failed(httpCode, ARG_HTTP_CODE, httpCode, ARG_REASON, message)
        result.args[BlockedResponseArgs.KIND] = kind
        rule?.let { result.args[BlockedResponseArgs.RULE] = it }
        if (detail != null) {
            result.args[BlockedResponseArgs.MESSAGE] = detail
        }
        retryAfter?.let { result.args[BlockedResponseArgs.RETRY_AFTER] = it }
        return result
    }
}
