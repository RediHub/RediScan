package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepairQuadOtherPageTrimTest {
    private val maskW = 120
    private val maskH = 160

    private fun buildMaskWithPeekingOtherPage(): FloatArray {
        val plane = maskW * maskH
        val probs = FloatArray(3 * plane)
        for (y in 0 until maskH) {
            val rowOff = y * maskW
            for (x in 0 until maskW) {
                val idx = rowOff + x
                val inMain = x in 20..100 && y in 40..140
                val inOther = x in 20..75 && y in 12..39
                when {
                    inMain -> {
                        probs[idx] = 0.02f
                        probs[plane + idx] = 0.02f
                        probs[2 * plane + idx] = 0.96f
                    }
                    inOther -> {
                        probs[idx] = 0.02f
                        probs[plane + idx] = 0.96f
                        probs[2 * plane + idx] = 0.02f
                    }
                    else -> {
                        probs[idx] = 0.96f
                        probs[plane + idx] = 0.02f
                        probs[2 * plane + idx] = 0.02f
                    }
                }
            }
        }
        return probs
    }

    @Test
    fun runawayTopLeftCornerOverPeekingOtherPageIsTrimmedOntoMainPage() {
        val probs = buildMaskWithPeekingOtherPage()
        // TL shoots up onto peeking other_page at (20, 12) instead of main_page corner (20, 40)
        val qx = floatArrayOf(20f, 100f, 100f, 20f)
        val qy = floatArrayOf(12f, 40f, 140f, 140f)
        val trimmed = repairOtherPageOvershootCorners(qx, qy, probs, maskW, maskH)
        assertTrue("Expected runaway TL corner over other_page to be trimmed", trimmed)
        assertEquals(20f, qx[0], 2f)
        assertEquals(40f, qy[0], 2f)
        assertEquals(100f, qx[1], 1f)
        assertEquals(40f, qy[1], 1f)
    }

    @Test
    fun cleanQuadOnMainPageWithAdjacentOtherPageIsNoOp() {
        val probs = buildMaskWithPeekingOtherPage()
        val qx = floatArrayOf(20f, 100f, 100f, 20f)
        val qy = floatArrayOf(40f, 40f, 140f, 140f)
        val trimmed = repairOtherPageOvershootCorners(qx, qy, probs, maskW, maskH)
        assertFalse("Expected clean quad on main_page to be a no-op", trimmed)
        assertEquals(20f, qx[0], 0.01f)
        assertEquals(40f, qy[0], 0.01f)
        assertEquals(100f, qx[1], 0.01f)
        assertEquals(40f, qy[1], 0.01f)
    }
}
