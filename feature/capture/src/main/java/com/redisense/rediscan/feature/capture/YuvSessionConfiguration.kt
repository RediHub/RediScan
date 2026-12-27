package com.redisense.rediscan.feature.capture

import android.annotation.SuppressLint
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import java.util.concurrent.Executor

internal const val PIXEL_METERING_WIDTH = 640
internal const val PIXEL_METERING_HEIGHT = 480
internal const val PIXEL_METERING_MAX_IMAGES = 3
internal const val PIXEL_PICTURE_MAX_IMAGES = 2

/** Keep the compatibility query and real acquisition's complete stream combination identical. */
@SuppressLint("NewApi") // Both callers require API 33+.
internal fun pixelSessionConfiguration(
    metering: ImageReader, picture: ImageReader, format: CapturePixelFormat,
    executor: Executor, callback: CameraCaptureSession.StateCallback, physicalCameraId: String? = null,
): SessionConfiguration {
    val outputs = listOf(metering, picture).map { reader ->
        OutputConfiguration(reader.surface).apply {
            // Pin both metering and picture to the same declared W member for high-resolution capture.
            physicalCameraId?.let { setPhysicalCameraId(it) }
            if (reader === picture && format.samsungStreamUseCase != 0L) {
                setStreamUseCase(format.samsungStreamUseCase)
            }
        }
    }
    return SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor, callback)
}
