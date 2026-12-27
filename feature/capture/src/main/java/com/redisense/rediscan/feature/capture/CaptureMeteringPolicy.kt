package com.redisense.rediscan.feature.capture

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class CaptureMeteringPolicy {
    DRAIN_BEFORE_STILL,
    CONTINUOUS_50M_DIAGNOSTIC,
    CONTINUOUS_FLASH;

    val diagnosticNotice: String? get() = when (this) {
        DRAIN_BEFORE_STILL -> null
        CONTINUOUS_FLASH -> "Flash metering remains active through the still"
        CONTINUOUS_50M_DIAGNOSTIC -> "50M diagnostic: continuous vendor metering"
    }
}

/**
 * A one-factor acquisition comparison, not a device-specific fix. Only an explicitly
 * built Samsung 50MP vendor route skips v9's stop/drain step. Public streams and all
 * other sizes retain their existing sequence. The session still closes in finally.
 */
internal fun captureMeteringPolicy(
    resolution: CaptureResolution,
    samsungVendorStream: Boolean,
    diagnosticEnabled: Boolean,
): CaptureMeteringPolicy = if (diagnosticEnabled && samsungVendorStream &&
    resolution.width > 0 && resolution.height > 0 && resolution.label == "50M" &&
    resolution.pixelCount <= MAX_JPEG_FREE_CAPTURE_PIXELS
) CaptureMeteringPolicy.CONTINUOUS_50M_DIAGNOSTIC else CaptureMeteringPolicy.DRAIN_BEFORE_STILL

internal suspend fun prepareMeteringForStill(
    policy: CaptureMeteringPolicy,
    drain: CaptureMeteringDrain,
    stopRepeating: () -> Unit,
) {
    currentCoroutineContext().ensureActive()
    if (policy == CaptureMeteringPolicy.DRAIN_BEFORE_STILL) drain.stopAndAwait(stopRepeating)
    // Camera2 capture() prioritizes the still over further repeating requests.
    // This candidate leaves the same low-resolution metering request running;
    // it does not add a second still, extra output target, or a high-resolution repeat.
    currentCoroutineContext().ensureActive()
}

/** Keep illumination and flash metering alive while the still is prioritized over repeating requests. */
internal fun meteringWithFlash(policy: CaptureMeteringPolicy, flashActive: Boolean): CaptureMeteringPolicy =
    if (flashActive) CaptureMeteringPolicy.CONTINUOUS_FLASH else policy
