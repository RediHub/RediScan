package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class SensorImageMappingPolicyTest {
    @Test
    fun fitsWideCenterCroppedPreviewInsideFourByThreeStillWithoutStretching() {
        val left = sensorPointToFittedImage(0f, 0f, 1920, 1080, 0, 4000, 3000)
        val center = sensorPointToFittedImage(960f, 540f, 1920, 1080, 0, 4000, 3000)
        val right = sensorPointToFittedImage(1920f, 1080f, 1920, 1080, 0, 4000, 3000)

        assertEquals(0f, left.x, 0.01f)
        assertEquals(375f, left.y, 0.01f)
        assertEquals(2000f, center.x, 0.01f)
        assertEquals(1500f, center.y, 0.01f)
        assertEquals(4000f, right.x, 0.01f)
        assertEquals(2625f, right.y, 0.01f)
    }

    @Test
    fun fitsFourByThreePreviewInsideWidescreenStill() {
        val top = sensorPointToFittedImage(0f, 0f, 1600, 1200, 0, 3840, 2160)
        val center = sensorPointToFittedImage(800f, 600f, 1600, 1200, 0, 3840, 2160)
        assertEquals(480f, top.x, 0.01f)
        assertEquals(0f, top.y, 0.01f)
        assertEquals(1920f, center.x, 0.01f)
        assertEquals(1080f, center.y, 0.01f)
    }

    @Test
    fun aspectFitKeepsRotatedCenterAndClockwiseCornerMapping() {
        val center = sensorPointToFittedImage(960f, 540f, 1920, 1080, 90, 3000, 4000)
        val topLeft = sensorPointToFittedImage(0f, 0f, 1920, 1080, 90, 3000, 4000)
        val bottomLeft = sensorPointToFittedImage(0f, 1080f, 1920, 1080, 90, 3000, 4000)

        assertEquals(1500f, center.x, 0.01f)
        assertEquals(2000f, center.y, 0.01f)
        // A clockwise rotation maps the analysis top-left toward the rotated top-right edge.
        assertEquals(2625f, topLeft.x, 0.01f)
        assertEquals(0f, topLeft.y, 0.01f)
        assertEquals(375f, bottomLeft.x, 0.01f)
        assertEquals(0f, bottomLeft.y, 0.01f)
    }
}
