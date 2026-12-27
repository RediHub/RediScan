package com.redisense.rediscan.feature.capture

import java.util.concurrent.CancellationException

/**
 * Try only JPEG-free candidates, leaving the existing JPEG implementation to
 * the caller when this returns null. [rejected] must be scoped to the current
 * sensor and exact resolution: rejection at 50M is not a rejection at 12M.
 *
 * Only explicit capability failures are cached for this scope. Buffer loss, device
 * errors, timeouts, and unknown failures must be tried again on a later shutter press.
 * Cancellation is never a
 * capability rejection and never triggers another camera capture. Individual
 * capture implementations own their resource cleanup and bounded timeouts.
 */
internal suspend fun <T> attemptPixelFormats(
    formats: List<CapturePixelFormat>,
    rejected: MutableMap<CapturePixelFormat, String>,
    onRejected: (String) -> Unit,
    capture: suspend (CapturePixelFormat) -> T,
): Pair<T, CapturePixelFormat>? {
    for (format in formats) {
        if (format == CapturePixelFormat.JPEG) continue
        val cachedReason = rejected[format]
        if (cachedReason != null) {
            onRejected(cachedReason)
            continue
        }
        try {
            return capture(format) to format
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val capability = e is CaptureCapabilityFailure
            val status = if (capability) "rejected" else "failed (retryable)"
            val reason = "$format $status: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}"
            if (capability) rejected[format] = reason
            onRejected(reason)
        }
    }
    return null
}
