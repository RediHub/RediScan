package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CameraRotationPolicyTest {
    @Test fun everySensorAndDisplayRightAngleCombinationUsesRearCameraConvention() {
        val rightAngles = listOf(0, 90, 180, 270)
        for (sensor in rightAngles) {
            for (display in rightAngles) {
                assertEquals(
                    "sensor=$sensor display=$display",
                    Math.floorMod(sensor - display, 360),
                    rearCameraRotationDegrees(sensor, display),
                )
            }
        }
    }

    @Test fun subtractionWrapsAcrossZeroInBothDirections() {
        assertEquals(90, rearCameraRotationDegrees(0, 270))
        assertEquals(270, rearCameraRotationDegrees(270, 0))
        assertEquals(180, rearCameraRotationDegrees(90, 270))
    }

    @Test fun rejectsNonRightAngleSensorOrientation() {
        for (invalid in listOf(-90, 45, 135, 360)) {
            assertThrows(IllegalArgumentException::class.java) {
                rearCameraRotationDegrees(invalid, 0)
            }
        }
    }

    @Test fun rejectsNonRightAngleDisplayRotation() {
        for (invalid in listOf(-90, 45, 135, 360)) {
            assertThrows(IllegalArgumentException::class.java) {
                rearCameraRotationDegrees(90, invalid)
            }
        }
    }
}
