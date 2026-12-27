package com.redisense.rediscan.feature.capture

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

/** Read-only capability queries. Never opens a camera, saves an image, or changes a setting. */
@RunWith(AndroidJUnit4::class)
class CameraCapabilityDiagnosticTest {
    @Test fun reportPublicMainSensorAndExtensionJpegCapabilities() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val manager = instrumentation.targetContext.getSystemService(CameraManager::class.java)
        val report = buildString {
            for (id in manager.cameraIdList) {
                val logical = manager.getCameraCharacteristics(id)
                if (logical.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
                appendLine("Public rear camera $id")
                val ids = if (Build.VERSION.SDK_INT >= 28) listOf(id) + logical.physicalCameraIds else listOf(id)
                for (sensorId in ids) {
                    val c = manager.getCameraCharacteristics(sensorId)
                    val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    val jpeg = (map?.getOutputSizes(ImageFormat.JPEG).orEmpty().toList() +
                        map?.getHighResolutionOutputSizes(ImageFormat.JPEG).orEmpty().toList()).distinct()
                    appendLine("  Sensor $sensorId focal=${c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList()} JPEG=${jpeg.sortedByDescending { it.width.toLong() * it.height }.take(5)}")
                    if (Build.VERSION.SDK_INT >= 31) {
                        appendLine("  Sensor $sensorId MAX_RES JPEG=${c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)?.getOutputSizes(ImageFormat.JPEG)?.toList()}")
                    }
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    try {
                        val extensions = manager.getCameraExtensionCharacteristics(id)
                        appendLine("  Extensions=${extensions.supportedExtensions}")
                        for (extension in extensions.supportedExtensions) {
                            val sizes = extensions.getExtensionSupportedSizes(extension, ImageFormat.JPEG)
                            appendLine("  Extension $extension JPEG=${sizes.sortedByDescending { it.width.toLong() * it.height }.take(5)}")
                        }
                    } catch (e: Exception) {
                        appendLine("  Extension query unavailable: ${e.javaClass.simpleName}: ${e.message}")
                    }
                }
            }
        }
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n$report\n") })
    }
}
