package com.redisense.rediscan.feature.capture

/**
 * Bypass AUTO extensions only for an explicitly built 50MP vendor-capture comparison.
 * The caller supplies a mode already gated by Samsung manufacturer, API, build opt-in,
 * and camera availability. This does not change the selected logical/physical camera,
 * still-stream configuration, or the ordinary 12/24MP extension fallback policy.
 */
internal fun usePlain50Preview(
    experimentalMode: CaptureResolution?,
    diagnosticEnabled: Boolean,
): Boolean = diagnosticEnabled && experimentalMode != null && experimentalMode.vendorOnly &&
    experimentalMode.width > 0 && experimentalMode.height > 0 &&
    experimentalMode.label == "50M" && experimentalMode.pixelCount <= MAX_JPEG_FREE_CAPTURE_PIXELS

internal const val PLAIN_50_PREVIEW_NOTICE = "50M diagnostic: plain CameraX preview; AUTO extensions bypassed"
