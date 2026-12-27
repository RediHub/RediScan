package com.redisense.rediscan.feature.capture

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.os.Build

internal data class CameraResolutionInventory(
    val pixels: CapturePixelCapabilities,
    val jpegSizes: List<CaptureResolution>,
    val vendorJpegModes: List<CaptureResolution>,
    val detectedSizes: List<CaptureResolution>,
    val testRoutes: List<YuvCaptureRoute>,
)

/** Read only the selected public camera, keeping capture limits separate from the test table. */
internal fun cameraResolutionInventory(characteristics: CameraCharacteristics, selectedCameraIsPublic: Boolean, widePhysicalId: String? = null): CameraResolutionInventory {
    val streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    fun publicSizes(format: Int): List<CaptureResolution> = runCatching {
        (streamMap?.getOutputSizes(format).orEmpty().toList() +
            streamMap?.getHighResolutionOutputSizes(format).orEmpty().toList())
            .distinct().map { CaptureResolution(it.width, it.height) }
    }.getOrDefault(emptyList())
    val samsung = Build.MANUFACTURER.equals("samsung", true)
    val samsungPixelsEnabled = BuildConfig.EXPERIMENTAL_SAMSUNG_STREAMS &&
        BuildConfig.EXPERIMENTAL_PIXEL_CAPTURE && Build.VERSION.SDK_INT >= 33 && samsung
    fun vendorEntries(name: String): IntArray = if (samsung && Build.VERSION.SDK_INT >= 28) runCatching {
        characteristics.get(CameraCharacteristics.Key("samsung.android.scaler.$name", IntArray::class.java))
            ?: intArrayOf()
    }.getOrDefault(intArrayOf()) else intArrayOf()
    val pictureEntries = vendorEntries("availablePictureStreamConfigurations")
    val highresEntries = listOf("availableHighresYuvStreamConfigurations", "availableMidHighresYuvStreamConfigurations",
        "availableFusionHighresStreamConfigurations").map(::vendorEntries)
    val highresYuv = if (samsungPixelsEnabled) highresEntries.flatMap(::samsungHighresYuvResolutions) else emptyList()
    val vendorJpegModes = samsungVendorResolutions(pictureEntries)
    val pixels = CapturePixelCapabilities(
        publicYuvSizes = publicSizes(ImageFormat.YUV_420_888),
        publicHeicSizes = if (Build.VERSION.SDK_INT >= 29) publicSizes(ImageFormat.HEIC) else emptyList(),
        // Samsung Camera configures both first-picture YUV (option 2) and
        // secondary high/mid-resolution YUV (option 0x202). Try only sizes
        // independently declared as YUV on the selected logical camera.
        samsungPictureYuvSizes = if (samsungPixelsEnabled) samsungVendorYuvResolutions(pictureEntries) + highresYuv else emptyList(),
        samsungHighresYuvSizes = highresYuv,
        samsungSessionProbeSizes = a55YuvSessionProbeResolutions(
            enabled = samsungPixelsEnabled && BuildConfig.DIAGNOSTIC_A55_YUV_SESSION_PROBE,
            model = Build.MODEL,
            selectedCameraIsPublic = selectedCameraIsPublic,
            vendorJpegSizes = vendorJpegModes,
        ),
    )
    val pictureYuv = if (samsungPixelsEnabled) samsungOutputDimensions(pictureEntries, 35) else emptyList()
    val allHighresYuv = if (samsungPixelsEnabled) highresEntries.flatMap(::samsungDefaultYuvDimensions) else emptyList()
    val jpegSizes = publicSizes(ImageFormat.JPEG)
    val detectedSizes = (jpegSizes + pixels.publicYuvSizes + pixels.publicHeicSizes + publicSizes(ImageFormat.RAW_SENSOR) +
        samsungOutputDimensions(pictureEntries, 33) + pictureYuv + allHighresYuv)
        .filter { it.width > 0 && it.height > 0 }.distinctBy { it.width to it.height }
        .sortedByDescending { it.pixelCount }
    val routes = buildList {
        pixels.publicYuvSizes.forEach { add(YuvCaptureRoute(it, CapturePixelFormat.YUV)) }
        (pictureYuv + allHighresYuv).forEach { add(YuvCaptureRoute(it, CapturePixelFormat.SAMSUNG_YUV_PICTURE)) }
        allHighresYuv.forEach { add(YuvCaptureRoute(it, CapturePixelFormat.SAMSUNG_YUV_HIGHRES)) }
        pixels.samsungSessionProbeSizes.forEach { add(YuvCaptureRoute(it, CapturePixelFormat.SAMSUNG_YUV_SESSION_PROBE)) }
    }.filter { it.resolution.pixelCount <= MAX_JPEG_FREE_CAPTURE_PIXELS }
        .map { it.copy(physicalCameraId = wideLensForResolution(it.resolution, widePhysicalId)) }.distinct()
    return CameraResolutionInventory(pixels, jpegSizes, vendorJpegModes, detectedSizes, routes)
}

/** Full table inventory, including sizes intentionally excluded from scanner capture modes. */
internal fun samsungOutputDimensions(entries: IntArray, format: Int): List<CaptureResolution> {
    if (entries.size % 4 != 0) return emptyList()
    return entries.toList().chunked(4).mapNotNull {
        if (it[0] == format && it[3] == 0 && it[1] > 0 && it[2] > 0)
            CaptureResolution(it[1], it[2], true) else null
    }.distinctBy { it.width to it.height }
}

internal fun samsungDefaultYuvDimensions(entries: IntArray): List<CaptureResolution> {
    if (entries.size % 5 != 0) return emptyList()
    return entries.toList().chunked(5).mapNotNull {
        if (it[3] == 0 && it[4] == 35 && it[1] > 0 && it[2] > 0)
            CaptureResolution(it[1], it[2], true) else null
    }.distinctBy { it.width to it.height }
}
