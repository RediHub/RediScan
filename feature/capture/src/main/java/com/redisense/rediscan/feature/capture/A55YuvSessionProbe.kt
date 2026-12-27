package com.redisense.rediscan.feature.capture

/**
 * SM-A556E produces 8160x6120 YUV with Samsung picture option 2 on
 * stock Camera's hidden high-resolution device. RediScan is denied that device.
 * This identifies a format/size/option to QUERY on the selected public rear camera,
 * not evidence that the public camera can capture it. No camera ID is substituted.
 */
internal fun a55YuvSessionProbeResolutions(
    enabled: Boolean,
    model: String,
    selectedCameraIsPublic: Boolean,
    vendorJpegSizes: List<CaptureResolution>,
): List<CaptureResolution> {
    if (!enabled || model != "SM-A556E" || !selectedCameraIsPublic) return emptyList()
    return vendorJpegSizes.filter { it.width == 8160 && it.height == 6120 && it.vendorOnly }
        .distinctBy { it.width to it.height }
}

/** A negative or unavailable query must never fall through to session creation. */
internal fun configurePixelSession(
    format: CapturePixelFormat,
    querySupported: () -> Boolean,
    configure: () -> Unit,
) {
    if (format == CapturePixelFormat.SAMSUNG_YUV_SESSION_PROBE) {
        val supported = try {
            querySupported()
        } catch (e: UnsupportedOperationException) {
            throw CaptureCapabilityFailure("A55 public-camera YUV session query is unavailable; no YUV request submitted", e)
        } catch (e: IllegalArgumentException) {
            throw CaptureCapabilityFailure("A55 public-camera YUV session query rejected the configuration; no YUV request submitted", e)
        }
        if (!supported) throw CaptureCapabilityFailure(
            "A55 public camera reports the exact 50MP YUV session unsupported; no YUV request submitted")
    }
    configure()
}
