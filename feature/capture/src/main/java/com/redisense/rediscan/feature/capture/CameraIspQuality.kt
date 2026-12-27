package com.redisense.rediscan.feature.capture

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.os.Build
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

internal fun choosePreferredIspMode(
    requestKeyAvailable: Boolean,
    availableModes: IntArray?,
    vararg preferred: Int,
): Int? {
    if (!requestKeyAvailable || availableModes == null) return null
    return preferred.firstOrNull { it in availableModes }
}

/**
 * Public Camera2 ISP quality + OIS request policy.
 * Applies OIS continuously (preview + still) so the lens settles before shutter,
 * and requests HIGH_QUALITY ISP modes on still frames only so live preview stays fast.
 */
internal class CameraIspQuality private constructor(
    val opticalStabilizationMode: Int?,
    val disableVideoStabilization: Boolean,
    val noiseReductionMode: Int?,
    val edgeMode: Int?,
    val colorCorrectionMode: Int?,
    val aberrationMode: Int?,
    val shadingMode: Int?,
    val hotPixelMode: Int?,
) {
    fun applyTo(builder: CaptureRequest.Builder, still: Boolean) {
        if (opticalStabilizationMode != null) {
            if (disableVideoStabilization) {
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            }
            builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, opticalStabilizationMode)
        }
        if (!still) return
        noiseReductionMode?.let { builder.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
        edgeMode?.let { builder.set(CaptureRequest.EDGE_MODE, it) }
        colorCorrectionMode?.let { builder.set(CaptureRequest.COLOR_CORRECTION_MODE, it) }
        aberrationMode?.let { builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, it) }
        shadingMode?.let { builder.set(CaptureRequest.SHADING_MODE, it) }
        hotPixelMode?.let { builder.set(CaptureRequest.HOT_PIXEL_MODE, it) }
    }

    fun describe(result: CaptureResult): String {
        val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
        val expMs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { String.format("%.1fms", it / 1_000_000.0) }
        val nr = modeName(result.get(CaptureResult.NOISE_REDUCTION_MODE))
        val edge = modeName(result.get(CaptureResult.EDGE_MODE))
        val ois = when (result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)) {
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON -> "ON"
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF -> "OFF"
            else -> "unknown"
        }
        val summary = "ISP: ISO=${iso ?: "?"} exp=${expMs ?: "?"} NR=$nr edge=$edge OIS=$ois"
        Log.i(TAG_ISP, summary)
        return summary
    }

    companion object {
        private const val TAG_ISP = "CameraIspQuality"
        private const val TAG_EXT = "CameraExtensionsProbe"
        private val probedCameras = ConcurrentHashMap.newKeySet<String>()
        private val extensionsSummaryCache = ConcurrentHashMap<String, String>()

        /** Returns the cached Camera2 Extensions summary without any Binder IPC. */
        fun cachedExtensionsSummary(cameraId: String): String? = extensionsSummaryCache[cameraId]

        /** Runs the one-shot probe and caches the concise summary (call off Dispatchers.Main). */
        fun probeAndDescribeExtensions(manager: CameraManager, cameraId: String): String? {
            logExtensionsProbe(manager, cameraId)
            return describeExtensionsSummary(manager, cameraId)
        }

        fun forCamera(characteristics: CameraCharacteristics): CameraIspQuality {
            val keys = characteristics.availableCaptureRequestKeys.orEmpty().toSet()
            val ois = choosePreferredIspMode(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE in keys,
                characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION),
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON,
            )
            val disableVideoStab = ois != null &&
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE in keys &&
                (characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                    ?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF) == true)
            val nr = choosePreferredIspMode(
                CaptureRequest.NOISE_REDUCTION_MODE in keys,
                characteristics.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES),
                CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY,
                CaptureRequest.NOISE_REDUCTION_MODE_FAST,
            )
            val edge = choosePreferredIspMode(
                CaptureRequest.EDGE_MODE in keys,
                characteristics.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES),
                CaptureRequest.EDGE_MODE_HIGH_QUALITY,
                CaptureRequest.EDGE_MODE_FAST,
            )
            val colorCorrection = if (CaptureRequest.COLOR_CORRECTION_MODE in keys) {
                CaptureRequest.COLOR_CORRECTION_MODE_HIGH_QUALITY
            } else null
            val aberration = choosePreferredIspMode(
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE in keys,
                characteristics.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES),
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY,
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST,
            )
            val shading = choosePreferredIspMode(
                CaptureRequest.SHADING_MODE in keys,
                characteristics.get(CameraCharacteristics.SHADING_AVAILABLE_MODES),
                CaptureRequest.SHADING_MODE_HIGH_QUALITY,
                CaptureRequest.SHADING_MODE_FAST,
            )
            val hotPixel = choosePreferredIspMode(
                CaptureRequest.HOT_PIXEL_MODE in keys,
                characteristics.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES),
                CaptureRequest.HOT_PIXEL_MODE_HIGH_QUALITY,
                CaptureRequest.HOT_PIXEL_MODE_FAST,
            )
            val quality = CameraIspQuality(ois, disableVideoStab, nr, edge, colorCorrection, aberration, shading, hotPixel)
            Log.i(
                TAG_ISP,
                "Configured ISP policy: OIS=${ois != null} NR=${modeName(nr)} edge=${modeName(edge)} " +
                    "cc=${modeName(colorCorrection)} aberr=${modeName(aberration)} shading=${modeName(shading)} hotPx=${modeName(hotPixel)}",
            )
            return quality
        }

        /** Returns a concise summary of public Android 12+ Camera2 Extensions for Settings diagnostics. */
        fun describeExtensionsSummary(manager: CameraManager, cameraId: String): String? {
            if (Build.VERSION.SDK_INT < 31) return null
            extensionsSummaryCache[cameraId]?.let { return it }
            return runCatching {
                val extChars = manager.getCameraExtensionCharacteristics(cameraId)
                val supported = extChars.supportedExtensions
                if (supported.isEmpty()) return@runCatching "Camera2 Extensions: none advertised."
                val parts = supported.map { ext ->
                    val topJpeg = runCatching {
                        extChars.getExtensionSupportedSizes(ext, ImageFormat.JPEG)
                            .maxByOrNull { it.width.toLong() * it.height.toLong() }
                            ?.let { "${it.width}×${it.height}" }
                    }.getOrNull()
                    if (topJpeg != null) "${extensionName(ext)} ($topJpeg)" else extensionName(ext)
                }
                "Camera2 Extensions: ${parts.joinToString(", ")}."
            }.getOrNull()?.also { extensionsSummaryCache[cameraId] = it }
        }

        /** One-shot read-only probe of public Android 12+ Camera2 Extensions on this logical camera. */
        fun logExtensionsProbe(manager: CameraManager, cameraId: String) {
            if (Build.VERSION.SDK_INT < 31) return
            if (!probedCameras.add(cameraId)) return
            runCatching {
                val extChars = manager.getCameraExtensionCharacteristics(cameraId)
                val supported = extChars.supportedExtensions
                if (supported.isEmpty()) {
                    Log.i(TAG_EXT, "camera=$cameraId supportedExtensions=[] (none)")
                    return
                }
                Log.i(TAG_EXT, "camera=$cameraId supportedExtensions=${supported.map { extensionName(it) }}")
                for (ext in supported) {
                    val jpegSizes = runCatching {
                        extChars.getExtensionSupportedSizes(ext, ImageFormat.JPEG)
                            .sortedByDescending { it.width.toLong() * it.height.toLong() }
                            .take(4)
                            .joinToString(",") { "${it.width}x${it.height}" }
                    }.getOrElse { "err" }
                    val yuvSizes = runCatching {
                        extChars.getExtensionSupportedSizes(ext, ImageFormat.YUV_420_888)
                            .sortedByDescending { it.width.toLong() * it.height.toLong() }
                            .take(4)
                            .joinToString(",") { "${it.width}x${it.height}" }
                    }.getOrElse { "err" }
                    val postview = if (Build.VERSION.SDK_INT >= 34) {
                        runCatching { extChars.isPostviewAvailable(ext) }.getOrNull()
                    } else null
                    Log.i(
                        TAG_EXT,
                        "camera=$cameraId ext=${extensionName(ext)} jpeg=[$jpegSizes] yuv=[$yuvSizes] postview=$postview",
                    )
                }
            }.onFailure { e ->
                Log.w(TAG_EXT, "camera=$cameraId extension probe failed: ${e.message}")
            }
        }

        private fun extensionName(ext: Int): String = when (ext) {
            CameraExtensionCharacteristics.EXTENSION_AUTOMATIC -> "AUTOMATIC"
            CameraExtensionCharacteristics.EXTENSION_BEAUTY -> "BEAUTY"
            CameraExtensionCharacteristics.EXTENSION_BOKEH -> "BOKEH"
            CameraExtensionCharacteristics.EXTENSION_HDR -> "HDR"
            CameraExtensionCharacteristics.EXTENSION_NIGHT -> "NIGHT"
            else -> "EXT_$ext"
        }

        private fun modeName(mode: Int?): String = when (mode) {
            0 -> "OFF"
            1 -> "FAST"
            2 -> "HIGH_QUALITY"
            3 -> "MINIMAL"
            4 -> "ZSL"
            null -> "unset"
            else -> "mode($mode)"
        }
    }
}
