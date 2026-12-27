package com.redisense.rediscan.feature.capture

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.os.Build

/** HAL correction only. No guessed calibration, vendor-library copy, or second software warp. */
internal class CameraLensCorrection private constructor(val mode: Int?) {
    fun applyTo(builder: CaptureRequest.Builder) {
        if (Build.VERSION.SDK_INT >= 28) mode?.let { builder.set(CaptureRequest.DISTORTION_CORRECTION_MODE, it) }
    }

    fun describe(result: CaptureResult): String {
        if (Build.VERSION.SDK_INT < 28) return "Lens correction: public control unavailable"
        val applied = result.get(CaptureResult.DISTORTION_CORRECTION_MODE)
        if (mode == null && applied == null) return "Lens correction: no usable public control; HAL correction unknown"
        return "Lens correction: requested ${name(mode)}; reported ${name(applied)}"
    }

    companion object {
        fun forCamera(characteristics: CameraCharacteristics): CameraLensCorrection {
            val mode = if (Build.VERSION.SDK_INT >= 28) chooseLensCorrection(Build.VERSION.SDK_INT,
                characteristics.availableCaptureRequestKeys?.contains(CaptureRequest.DISTORTION_CORRECTION_MODE) == true,
                characteristics.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)) else null
            return CameraLensCorrection(mode)
        }

        private fun name(mode: Int?): String = when (mode) {
            0 -> "OFF"
            1 -> "FAST"
            2 -> "HIGH_QUALITY"
            null -> "HAL default/unknown"
            else -> "unknown ($mode)"
        }
    }
}
