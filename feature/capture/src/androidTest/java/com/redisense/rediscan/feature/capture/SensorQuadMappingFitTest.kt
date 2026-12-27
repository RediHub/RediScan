package com.redisense.rediscan.feature.capture

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Prevent a fit-inside viewport from cropping the document overlay on phones/foldables. */
@RunWith(AndroidJUnit4::class)
class SensorQuadMappingFitTest {
    @Test
    fun entireSensorFrameFitsForEveryRotationAndViewportShape() {
        for ((viewWidth, viewHeight) in listOf(360 to 700, 700 to 360, 2256 to 1700, 480 to 640)) {
            for (rotation in listOf(0, 90, 180, 270)) {
                val matrix = sensorToViewMatrix(640, 480, rotation, viewWidth, viewHeight, cover = false)
                val corners = floatArrayOf(0f, 0f, 640f, 0f, 640f, 480f, 0f, 480f)
                matrix.mapPoints(corners)
                val xs = corners.filterIndexed { index, _ -> index % 2 == 0 }
                val ys = corners.filterIndexed { index, _ -> index % 2 == 1 }
                assertTrue(xs.all { it >= -0.01f && it <= viewWidth + 0.01f })
                assertTrue(ys.all { it >= -0.01f && it <= viewHeight + 0.01f })
                // Fit uses the largest possible uncropped image and centers any letterboxing.
                assertTrue(abs(xs.max() - xs.min() - viewWidth) < 0.01f ||
                    abs(ys.max() - ys.min() - viewHeight) < 0.01f)
                val center = floatArrayOf(320f, 240f)
                matrix.mapPoints(center)
                assertEquals(viewWidth / 2f, center[0], 0.01f)
                assertEquals(viewHeight / 2f, center[1], 0.01f)
            }
        }
    }
}
