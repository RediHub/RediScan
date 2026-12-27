package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class EdgeSnapHelperTest {
    @Test
    fun findsStrongPaperEdgeGradientPeakAlongNormal() {
        val w = 240
        val h = 320
        // Dark desk (luma 40) outside, white paper (luma 230) for y >= 80
        val luma = FloatArray(w * h) { idx ->
            val y = idx / w
            if (y >= 80) 230f else 40f
        }
        // Top edge placed at y = 62 (normal points down/inward or up/outward depending on direction)
        // Edge from (40, 62) -> (200, 62): dx = 160, dy = 0 => normal = (0, +1), so paper edge at y = 80 is +18 px
        val candidates = computeEdgeNormalSnapCandidates(
            luma = luma,
            width = w,
            height = h,
            ax = 40f,
            ay = 62f,
            bx = 200f,
            by = 62f,
        )
        assertTrue("Expected at least one snap candidate", candidates.isNotEmpty())
        assertTrue(
            "Expected candidate near +18 px, got ${candidates.toList()}",
            candidates.any { abs(it - 18f) <= 1.5f },
        )
    }

    @Test
    fun snapTargetLocksInsideThresholdAndReleasesPastThreshold() {
        val candidates = floatArrayOf(-30f, 18f, 45f)
        val locked = findEdgeSnapTarget(rawOffsetPx = 14f, candidatesPx = candidates, snapThresholdPx = 10f)
        assertNotNull(locked)
        assertEquals(18f, locked!!, 0.01f)

        val released = findEdgeSnapTarget(rawOffsetPx = 30f, candidatesPx = candidates, snapThresholdPx = 10f)
        assertNull(released)
    }
}
