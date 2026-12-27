package com.redisense.rediscan.core.imaging

import android.graphics.PointF
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuadTest {
    @Test
    fun fullFrameUsesZeroToSizeMinusOne() {
        val pts = Quad.fullFrameArray(4000, 3000)
        assertArrayEquals(
            floatArrayOf(0f, 0f, 3999f, 0f, 3999f, 2999f, 0f, 2999f),
            pts,
            0.001f,
        )
    }

    @Test
    fun singleAxisForwardTiltRecoversUnsquashedAspect() {
        // Top & bottom are horizontal/parallel; left & right converge vertically (forward desk tilt).
        // Naive height is foreshortened (~1200 px) relative to an A4-like page (~2100x2970).
        val quad = Quad(PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f))
        val size = quad.computeOutputSize(
            tlX = 750f, tlY = 900f,
            trX = 2250f, trY = 900f,
            brX = 2500f, brY = 2100f,
            blX = 500f, blY = 2100f,
            imageWidth = 3000,
            imageHeight = 4000,
        )
        // Width is anchored at 2000; recovered height must be taller than naive ~1225 px.
        assertEquals(2000, size.width)
        assertTrue("Expected recovered height > 1350, got ${size.height}", size.height > 1350)
    }

    @Test
    fun sidewaysTiltPreservesFullVerticalResolution() {
        // Top & bottom converge horizontally (sideways tilt); left & right are vertical/parallel.
        // naiveW (~1200) is foreshortened while naiveH (2400) is sharp — output must keep >= naiveH.
        val quad = Quad(PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f))
        val size = quad.computeOutputSize(
            tlX = 900f, tlY = 600f,
            trX = 2100f, trY = 850f,
            brX = 2100f, brY = 2750f,
            blX = 900f, blY = 3000f,
            imageWidth = 3000,
            imageHeight = 4000,
        )
        assertTrue("Expected height >= 2400, got ${size.height}", size.height >= 2400)
        assertTrue("Expected width > 1225, got ${size.width}", size.width > 1225)
    }

    @Test
    fun computeOutputSize_handlesNaNAndCapsHugeDimensions() {
        val quad = Quad(PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f), PointF(0f, 0f))
        val nanSize = quad.computeOutputSize(
            Float.NaN, 0f, 100f, 0f, 100f, 100f, 0f, 100f,
            imageWidth = 1000, imageHeight = 1500,
        )
        assertEquals(1000, nanSize.width)
        assertEquals(1500, nanSize.height)

        val hugeSize = quad.computeOutputSize(
            0f, 0f, 50_000f, 0f, 50_000f, 60_000f, 0f, 60_000f,
            imageWidth = 1000, imageHeight = 1500,
        )
        assertEquals(8192, hugeSize.width)
        assertEquals(8192, hugeSize.height)
    }
}
