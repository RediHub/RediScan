package com.redisense.rediscan.feature.capture

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build

/** Select a member of the existing public logical camera; never open a hidden camera ID. */
internal fun mainWidePhysicalCameraId(manager: CameraManager, logical: CameraCharacteristics): String? {
    if (Build.VERSION.SDK_INT < 28) return null
    val members = logical.physicalCameraIds
    if (members.size < 2) return null
    val focal = logical.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()?.toDouble() ?: return null
    val candidates = members.mapNotNull { id ->
        runCatching {
            val physical = manager.getCameraCharacteristics(id)
            val sensor = physical.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return@runCatching null
            val length = physical.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                ?: return@runCatching null
            SensorCandidate(id, sensor.width.toDouble() * sensor.height, length.toDouble())
        }.getOrNull()
    }
    return selectMainSensor(candidates, focal)
}

/** High-resolution modes belong to W; lower modes retain the logical camera's lens switching. */
internal fun wideLensForResolution(resolution: CaptureResolution?, physicalId: String?): String? =
    physicalId?.takeIf { resolution != null && resolution.pixelCount > 13_000_000L }

/** Marketing 50MP outputs can slightly exceed 50 million pixels; retain the existing 51MP allocation ceiling. */
internal fun isCompatibilityTestSize(size: CaptureResolution): Boolean =
    size.pixelCount in 2_000_000L..MAX_JPEG_FREE_CAPTURE_PIXELS &&
        size.label.removeSuffix("M").toIntOrNull() in 2..50
