package com.redisense.rediscan.feature.capture

/** Capture route, independent of the format used to store the processed scan. */
internal enum class CapturePixelFormat(val samsungStreamUseCase: Long = 0L) {
    YUV,
    SAMSUNG_YUV_PICTURE(2L shl 16),
    SAMSUNG_YUV_HIGHRES(0x202L shl 16),
    SAMSUNG_YUV_SESSION_PROBE(2L shl 16),
    HEIC,
    JPEG;

    val isYuv: Boolean get() = this == YUV || this == SAMSUNG_YUV_PICTURE ||
        this == SAMSUNG_YUV_HIGHRES || this == SAMSUNG_YUV_SESSION_PROBE
}

/**
 * Exact sensor-oriented sizes from the selected rear logical camera's public
 * SCALER_STREAM_CONFIGURATION_MAP. Include both ordinary and high-resolution
 * output sizes for each format, but never infer these public lists from JPEG sizes,
 * Samsung vendor metadata, another logical camera, or the maximum-resolution
 * pixel-mode map. That last map needs a separately configured capture session.
 *
 * A format/size being advertised is necessary, not sufficient: the actual stream
 * combination can still fail, so the existing JPEG path remains the last attempt.
 */
internal data class CapturePixelCapabilities(
    val publicYuvSizes: List<CaptureResolution> = emptyList(),
    val publicHeicSizes: List<CaptureResolution> = emptyList(),
    // Independent YUV declarations from this same logical camera. These are
    // experimental candidates, not public support or successful-capture evidence.
    val samsungPictureYuvSizes: List<CaptureResolution> = emptyList(),
    val samsungHighresYuvSizes: List<CaptureResolution> = emptyList(),
    // Diagnostic candidates only. JPEG dimensions do not authorize YUV capture:
    // the selected public device must positively confirm the exact YUV session first.
    val samsungSessionProbeSizes: List<CaptureResolution> = emptyList(),
)

/**
 * Plan the opt-in JPEG-free experiment without silently lowering resolution.
 * [enabled] combines the build opt-in and the user's runtime opt-in. The
 * experiment uses an API 33+ logical-camera session;
 * older Android versions and JPEG saves retain the proven JPEG capture path.
 *
 * YUV avoids an intermediate lossy encoding for processed HEIC pages. A camera
 * HEIC stream is the second choice when its exact dimensions are advertised.
 * [CaptureResolution.vendorOnly] on the selected JPEG mode does not establish
 * support for either format. Samsung routes require independent, exact-size YUV
 * metadata and the separate Samsung build opt-in. Never apply a vendor flag to HEIC.
 * The separate A55 diagnostic may query an exact JPEG-sized YUV session, but cannot
 * configure it or submit requests until that device reports the combination supported.
 */
internal fun planCapturePixels(
    selected: CaptureResolution,
    capabilities: CapturePixelCapabilities,
    api: Int,
    enabled: Boolean,
    cameraAvailable: Boolean,
    processedHeicSave: Boolean,
    samsungEnabled: Boolean = false,
): List<CapturePixelFormat> {
    if (!enabled || api < 33 || !cameraAvailable || !processedHeicSave ||
        selected.width <= 0 || selected.height <= 0 ||
        selected.pixelCount > MAX_JPEG_FREE_CAPTURE_PIXELS
    ) return listOf(CapturePixelFormat.JPEG)

    fun List<CaptureResolution>.advertisesSelectedSize(): Boolean = any {
        !it.vendorOnly && it.width == selected.width && it.height == selected.height
    }

    return buildList {
        if (capabilities.publicYuvSizes.advertisesSelectedSize()) add(CapturePixelFormat.YUV)
        if (samsungEnabled && selected.label in listOf("24M", "50M")) {
            fun List<CaptureResolution>.matchesSelected(): Boolean = any {
                it.width == selected.width && it.height == selected.height
            }
            if (capabilities.samsungPictureYuvSizes.matchesSelected()) add(CapturePixelFormat.SAMSUNG_YUV_PICTURE)
            else if (!capabilities.publicYuvSizes.advertisesSelectedSize() &&
                capabilities.samsungSessionProbeSizes.matchesSelected()) add(CapturePixelFormat.SAMSUNG_YUV_SESSION_PROBE)
            if (capabilities.samsungHighresYuvSizes.matchesSelected()) add(CapturePixelFormat.SAMSUNG_YUV_HIGHRES)
        }
        if (capabilities.publicHeicSizes.advertisesSelectedSize()) add(CapturePixelFormat.HEIC)
        add(CapturePixelFormat.JPEG)
    }
}

// Bound intermediate pixel allocations to the already supported 24/50M range.
internal const val MAX_JPEG_FREE_CAPTURE_PIXELS = 51_000_000L

/** Vendor records use [format, width, height, input/output]. Only 35 is YUV_420_888. */
internal fun samsungVendorYuvResolutions(entries: IntArray): List<CaptureResolution> {
    if (entries.size % 4 != 0) return emptyList()
    return entries.toList().chunked(4).mapNotNull { entry ->
        if (entry[0] != 35 || entry[3] != 0 || entry[1] <= 0 || entry[2] <= 0) return@mapNotNull null
        CaptureResolution(entry[1], entry[2], vendorOnly = true).takeIf {
            it.pixelCount <= MAX_JPEG_FREE_CAPTURE_PIXELS && it.label in listOf("24M", "50M") &&
                kotlin.math.abs(it.width.toDouble() / it.height - 4.0 / 3.0) < 0.02
        }
    }.distinctBy { it.width to it.height }
}

/**
 * Samsung Camera's SecStreamConfig parser reads five fields:
 * [stream ID, width, height, sensor pixel mode, format]. This is NOT the
 * four-field picture-output map. Only default pixel mode and explicit YUV
 * are eligible for our regular session; RAW (including format 0), maximum-
 * resolution, and private Samsung pixel modes need separate implementations.
 */
internal fun samsungHighresYuvResolutions(entries: IntArray): List<CaptureResolution> {
    if (entries.size % 5 != 0) return emptyList()
    return entries.toList().chunked(5).mapNotNull { entry ->
        if (entry[3] != 0 || entry[4] != 35 || entry[1] <= 0 || entry[2] <= 0) return@mapNotNull null
        CaptureResolution(entry[1], entry[2], vendorOnly = true).takeIf {
            it.pixelCount <= MAX_JPEG_FREE_CAPTURE_PIXELS && it.label in listOf("24M", "50M") &&
                kotlin.math.abs(it.width.toDouble() / it.height - 4.0 / 3.0) < 0.02
        }
    }.distinctBy { it.width to it.height }
}
