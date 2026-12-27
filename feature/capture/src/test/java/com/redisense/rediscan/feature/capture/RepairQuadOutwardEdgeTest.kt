package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepairQuadOutwardEdgeTest {
    private val maskW = 480
    private val maskH = 640
    private val srcW = 960
    private val srcH = 1280

    private fun buildMaskProbs(
        rectLeft: Int,
        rectTop: Int,
        rectRight: Int,
        rectBottom: Int,
    ): FloatArray {
        val plane = maskW * maskH
        val probs = FloatArray(3 * plane)
        for (y in 0 until maskH) {
            val rowOff = y * maskW
            for (x in 0 until maskW) {
                val idx = rowOff + x
                val inside = x in rectLeft..rectRight && y in rectTop..rectBottom
                if (inside) {
                    probs[idx] = 0.02f
                    probs[plane + idx] = 0.02f
                    probs[2 * plane + idx] = 0.96f
                } else {
                    probs[idx] = 0.96f
                    probs[plane + idx] = 0.02f
                    probs[2 * plane + idx] = 0.02f
                }
            }
        }
        return probs
    }

    @Test
    fun outwardGatedRepairExpandsRetractedRightEdge() {
        // True main_page mask covers [60..400] x [80..560] in 480x640 mask coords
        val probs = buildMaskProbs(60, 80, 400, 560)
        // Input quad has right edge retracted inward by 20 mask px (x_mask=380)
        val qx = floatArrayOf(60f, 380f, 380f, 60f)
        val qy = floatArrayOf(80f, 80f, 560f, 560f)
        val repaired = repairOutwardAlignedEdges(qx, qy, probs, maskW, maskH)
        assertTrue("Expected outward repair to fire", repaired)
        assertEquals(400f, qx[1], 2f)
        assertEquals(400f, qx[2], 2f)
        assertEquals(60f, qx[0], 1f)
    }

    @Test
    fun cleanAlignedEdgesLeaveQuadUnchanged() {
        val probs = buildMaskProbs(60, 80, 400, 560)
        val qx = floatArrayOf(60f, 400f, 400f, 60f)
        val qy = floatArrayOf(80f, 80f, 560f, 560f)
        val repaired = repairOutwardAlignedEdges(qx, qy, probs, maskW, maskH)
        assertFalse("Expected clean aligned edges to be a no-op", repaired)
        assertEquals(60f, qx[0], 0.01f)
        assertEquals(400f, qx[1], 0.01f)
        assertEquals(400f, qx[2], 0.01f)
        assertEquals(60f, qx[3], 0.01f)
    }
}
