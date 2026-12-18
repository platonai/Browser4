package ai.platon.pulsar.protocol.browser.emulator.impl

import ai.platon.pulsar.browser.privacy.BlockedChallengeException
import ai.platon.pulsar.browser.privacy.BlockedResponseArgs
import ai.platon.pulsar.browser.privacy.RateLimitedException
import ai.platon.pulsar.chrome.network.MainDocumentResponse
import ai.platon.pulsar.persist.ProtocolStatus
import ai.platon.pulsar.persist.ProtocolStatus.Companion.ARG_HTTP_CODE
import ai.platon.pulsar.persist.ProtocolStatus.Companion.ARG_REASON
import ai.platon.pulsar.persist.RetryScope
import ai.platon.pulsar.persist.metadata.ProtocolStatusCodes
import ai.platon.pulsar.protocol.browser.emulator.util.BlockedClassification
import ai.platon.pulsar.protocol.browser.emulator.util.BlockedKind
import ai.platon.pulsar.protocol.browser.emulator.util.BlockedResponseClassifier
import ai.platon.pulsar.protocol.browser.emulator.util.BlockedResponsePolicy
import ai.platon.pulsar.skeleton.workflow.protocol.http.ProtocolStatusTranslator

/** Arg key carrying the parsed Retry-After delay in milliseconds for a rate-limited retry. */
internal const val ARG_RETRY_AFTER = BlockedResponseArgs.RETRY_AFTER

/**
 * Resolve the final [ProtocolStatus] of a fetch from the Browser4 main-document
 * response tracker, falling back to the legacy `mainResponseStatus` path for
 * drivers without a tracker.
 *
 * Precedence:
 * 1. A Browser4-level status (`retry`/`cancel`/timeout, minor code >=
 *    [ProtocolStatusCodes.INCOMPATIBLE_CODE_START]) always wins.
 * 2. A tracked main-document HTTP response is translated to a protocol status
 *    (`404` -> failed 404, `5xx` -> failed 5xx with its own code/reason, ...).
 *    HTTP 403 / 429 are classified by [BlockedResponseClassifier]:
 *    - 429 -> `retry(PRIVACY, RateLimitedException)` (with the parsed `Retry-After`
 *      stored in `ARG_RETRY_AFTER` so the caller can schedule the delay);
 *    - 403 with a high-confidence anti-bot fingerprint -> `retry(PRIVACY, BlockedChallengeException)`;
 *    - 403 access denied / unrecognized -> `failed` (own code 403 + reason); the
 *      unknown policy can be switched to `retry` via [BlockedResponsePolicy.unknown403Policy].
 * 3. A tracked navigation whose main-document request failed (`loadingFailed`)
 *    retries with [RetryScope.PRIVACY] (the task runner enforces `maxRetries`).
 * 4. A tracked navigation with no observed main-document response retries with
 *    [RetryScope.PRIVACY] for http(s) targets; non-http targets (`about:blank`,
 *    local files, `chrome://`) keep success since they have no network response.
 * 5. Capture mode adopts the tracked snapshot only when it has an HTTP response and
 *    describes the current document ([currentUrl] matches the snapshot url ignoring
 *    query/fragment); otherwise, and for non-Browser4 drivers or unmarked snapshots,
 *    the legacy fallback applies: [ProtocolStatusTranslator] when the legacy
 *    `httpCode >= 0`, otherwise the Browser4-level status.
 *
 * @param trackedResponse snapshot from [ai.platon.pulsar.chrome.Browser4WebDriver.mainDocumentResponse],
 *   or null for non-Browser4 drivers / no tracker.
 * @param capture whether this is a capture (no navigation was issued).
 * @param interactStatus status produced by the interaction/settle phase.
 * @param legacyHttpCode the base library's `mainResponseStatus` (`-1` when unknown).
 * @param currentUrl the current document URL for capture mode (used for same-document matching).
 * @param pageSource the document source when available (used for 403/429 classification).
 * @param blockedPolicy the 403/429 classification policy.
 */
internal fun resolveFinalProtocolStatus(
    trackedResponse: MainDocumentResponse?,
    capture: Boolean,
    interactStatus: ProtocolStatus,
    legacyHttpCode: Int,
    currentUrl: String? = null,
    pageSource: String? = null,
    blockedPolicy: BlockedResponsePolicy = BlockedResponsePolicy.DEFAULT,
): ProtocolStatus {
    if (interactStatus.minorCode >= ProtocolStatusCodes.INCOMPATIBLE_CODE_START) {
        return interactStatus
    }

    if (trackedResponse != null && trackedResponseApplies(trackedResponse, capture, currentUrl)) {
        return resolveTrackedMainDocumentStatus(trackedResponse, pageSource, blockedPolicy)
    }

    return legacyFallback(interactStatus, legacyHttpCode)
}

/**
 * Whether a tracked snapshot applies to this fetch: always when a navigation was
 * marked and this is not capture mode; in capture mode only when the snapshot has
 * an HTTP response and describes the current document.
 */
internal fun trackedResponseApplies(
    response: MainDocumentResponse,
    capture: Boolean,
    currentUrl: String?,
): Boolean {
    if (!response.hasNavigation) return false
    if (!capture) return true
    return captureDocumentMatches(response, currentUrl)
}

private fun captureDocumentMatches(response: MainDocumentResponse, currentUrl: String?): Boolean {
    if (!response.hasResponse) return false
    if (currentUrl.isNullOrBlank()) return false
    val responseUrl = response.url.ifEmpty { response.requestedUrl }
    if (!isHttpUrl(responseUrl) || !isHttpUrl(currentUrl)) return false
    return UrlDocumentMatcher.referToSamePageIgnoringQuery(responseUrl, currentUrl)
}

private fun legacyFallback(interactStatus: ProtocolStatus, legacyHttpCode: Int): ProtocolStatus {
    return if (legacyHttpCode < 0) {
        interactStatus
    } else {
        ProtocolStatusTranslator.translateHttpCode(legacyHttpCode)
    }
}

private fun resolveTrackedMainDocumentStatus(
    response: MainDocumentResponse,
    pageSource: String?,
    blockedPolicy: BlockedResponsePolicy,
): ProtocolStatus {
    if (response.hasResponse) {
        val classification = BlockedResponseClassifier.classify(
            response.status,
            response.headers,
            pageSource,
            blockedPolicy,
        )
        if (classification != null) {
            return resolveBlockedResponse(classification, response, blockedPolicy)
        }
        return ProtocolStatusTranslator.translateHttpCode(response.status, response.statusText)
    }

    val url = response.url.ifEmpty { response.requestedUrl }
    if (response.failed) {
        val error = response.errorText ?: "main document request failed"
        return ProtocolStatus.retry(RetryScope.PRIVACY, "navigation failed: $error | url=$url")
    }

    if (!isHttpUrl(url)) {
        return ProtocolStatus.STATUS_SUCCESS
    }

    return ProtocolStatus.retry(RetryScope.PRIVACY, "no main document response observed | url=$url")
}

private fun resolveBlockedResponse(
    classification: BlockedClassification,
    response: MainDocumentResponse,
    policy: BlockedResponsePolicy,
): ProtocolStatus {
    val url = response.url.ifEmpty { response.requestedUrl }
    return when (classification.kind) {
        BlockedKind.RATE_LIMITED -> rateLimitedRetry(classification, url)

        BlockedKind.CHALLENGE -> challengeRetry(classification, url)

        BlockedKind.ACCESS_DENIED -> failedHttp(response.status, response.statusText, classification, url)

        BlockedKind.UNKNOWN -> if (policy.unknown403ShouldRetry) {
            challengeRetry(classification.copy(rule = "unknown-403"), url)
        } else {
            failedHttp(response.status, response.statusText, classification, url)
        }
    }
}

private fun rateLimitedRetry(classification: BlockedClassification, url: String): ProtocolStatus {
    val exception = RateLimitedException(
        retryAfterMillis = classification.retryAfterMillis,
        rule = classification.rule,
        message = "${classification.message} | url=$url",
        httpCode = classification.httpCode,
    )
    val status = ProtocolStatus.retry(RetryScope.PRIVACY, exception)
    status.args[ARG_HTTP_CODE] = classification.httpCode.toString()
    classification.retryAfterMillis?.let { status.args[ARG_RETRY_AFTER] = it.toString() }
    copyBlockedArgs(status, classification)
    return status
}

private fun challengeRetry(classification: BlockedClassification, url: String): ProtocolStatus {
    val exception = BlockedChallengeException(
        rule = classification.rule,
        message = "${classification.message} | url=$url",
        httpCode = classification.httpCode,
    )
    val status = ProtocolStatus.retry(RetryScope.PRIVACY, exception)
    status.args[ARG_HTTP_CODE] = classification.httpCode.toString()
    copyBlockedArgs(status, classification)
    return status
}

private fun copyBlockedArgs(status: ProtocolStatus, classification: BlockedClassification) {
    status.args[BlockedResponseArgs.KIND] = classification.kind.name.lowercase()
    status.args[BlockedResponseArgs.RULE] = classification.rule
    status.args[BlockedResponseArgs.MESSAGE] = classification.message
}

private fun failedHttp(
    httpCode: Int,
    statusText: String,
    classification: BlockedClassification,
    url: String,
): ProtocolStatus {
    val base = if (statusText.isBlank()) "HTTP $httpCode" else "HTTP $httpCode $statusText"
    val reason = "$base [${classification.kind.name.lowercase()}: ${classification.rule}] | url=$url"
    return ProtocolStatus.failed(httpCode, ARG_HTTP_CODE, httpCode, ARG_REASON, reason)
}

private fun isHttpUrl(url: String): Boolean =
    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
