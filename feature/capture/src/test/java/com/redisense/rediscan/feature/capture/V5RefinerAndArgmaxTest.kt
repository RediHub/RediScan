package com.redisense.rediscan.feature.capture

import android.graphics.PointF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class V5RefinerAndArgmaxTest {
    @Test
    fun localSoftArgmax_top2MaskGatePrefersMainPagePeakWhenCloseInLogit() {
        val cw = 64
        val ch = 64
        val plane = cw * ch
        val heatmap = FloatArray(plane) { -10f }
        // Peak 1 at (10, 10): slightly higher logit (5.0), sits on other_page (p_other = 1.0)
        heatmap[10 * cw + 10] = 5.0f
        // Peak 2 at (40, 40): slightly lower logit (4.2, within margin 1.5), sits on main_page (p_main = 1.0)
        heatmap[40 * cw + 40] = 4.2f

        val maskProbs = FloatArray(3 * plane)
        // Default background everywhere
        for (i in 0 until plane) maskProbs[i] = 1f
        // Mark 5x5 around (10,10) as other_page (class 1)
        for (y in 8..12) for (x in 8..12) {
            val i = y * cw + x
            maskProbs[i] = 0f
            maskProbs[plane + i] = 1f
        }
        // Mark 5x5 around (40,40) as main_page (class 2)
        for (y in 38..42) for (x in 38..42) {
            val i = y * cw + x
            maskProbs[i] = 0f
            maskProbs[2 * plane + i] = 1f
        }

        // With mask gating -> jumps to main_page peak (40, 40)
        val gated = localSoftArgmax(
            heatmap, 0, cw, ch, inW = 64, inH = 64, radius = 4,
            maskProbs = maskProbs, maskW = cw, maskH = ch,
        )
        assertTrue("Expected gated peak near x=40, got ${gated[0]}", kotlin.math.abs(gated[0] - 40f) < 1f)
        assertTrue("Expected gated peak near y=40, got ${gated[1]}", kotlin.math.abs(gated[1] - 40f) < 1f)

        // When Peak 2 is far below logit margin (2.0 vs 5.0) -> stays at global peak (10, 10)
        heatmap[40 * cw + 40] = 2.0f
        val stayGlobal = localSoftArgmax(
            heatmap, 0, cw, ch, inW = 64, inH = 64, radius = 4,
            maskProbs = maskProbs, maskW = cw, maskH = ch,
        )
        assertTrue("Expected global peak near x=10, got ${stayGlobal[0]}", kotlin.math.abs(stayGlobal[0] - 10f) < 1f)
    }

    @Test
    fun localSoftArgmax_doesNotFlipFrontCornerOnOtherPageToBackSheetCorner() {
        val cw = 64
        val ch = 64
        val plane = cw * ch
        val heatmap = FloatArray(plane) { -10f }
        // Peak 1 at (30, 30): true front-sheet TL corner sitting on top of a larger back sheet
        heatmap[30 * cw + 30] = 5.0f
        // Peak 2 at (10, 10): false back-sheet TL corner sticking out over background (within margin 1.5)
        heatmap[10 * cw + 10] = 4.5f

        val maskProbs = FloatArray(3 * plane)
        // Default background everywhere
        for (i in 0 until plane) maskProbs[i] = 1f
        // Around (30, 30): 3 quadrants other_page, 1 quadrant (x >= 30, y >= 30) main_page
        for (y in 28..32) for (x in 28..32) {
            val i = y * cw + x
            maskProbs[i] = 0f
            if (x >= 30 && y >= 30) {
                maskProbs[2 * plane + i] = 1f
            } else {
                maskProbs[plane + i] = 1f
            }
        }
        // Around (10, 10): 3 quadrants background, 1 quadrant (x >= 10, y >= 10) other_page
        for (y in 10..12) for (x in 10..12) {
            val i = y * cw + x
            maskProbs[i] = 0f
            maskProbs[plane + i] = 1f
        }

        val res = localSoftArgmax(
            heatmap, 0, cw, ch, inW = 64, inH = 64, radius = 4,
            maskProbs = maskProbs, maskW = cw, maskH = ch,
        )
        assertTrue("Expected peak to stay near x=30, got ${res[0]}", kotlin.math.abs(res[0] - 30f) < 1f)
        assertTrue("Expected peak to stay near y=30, got ${res[1]}", kotlin.math.abs(res[1] - 30f) < 1f)
    }

    @Test
    fun localSoftArgmax_otherPagePeakSwapsWithinExtendedMargin() {
        val cw = 64
        val ch = 64
        val plane = cw * ch
        val heatmap = FloatArray(plane) { -10f }
        // Peak 1 at (10, 10): sits on other_page (p1MaxOther >= 0.50, p1MaxMain < 0.15)
        heatmap[10 * cw + 10] = 5.0f
        // Peak 2 at (40, 40): delta = 1.71 (> 1.5 generic margin, <= 2.5 other_page margin)
        heatmap[40 * cw + 40] = 3.29f

        val maskProbs = FloatArray(3 * plane)
        for (i in 0 until plane) maskProbs[i] = 1f
        // Peak 1 patch: solid other_page
        for (y in 8..12) for (x in 8..12) {
            val i = y * cw + x
            maskProbs[i] = 0f
            maskProbs[plane + i] = 1f
        }
        // Peak 2 patch: solid main_page
        for (y in 38..42) for (x in 38..42) {
            val i = y * cw + x
            maskProbs[i] = 0f
            maskProbs[2 * plane + i] = 1f
        }

        val res = localSoftArgmax(
            heatmap, 0, cw, ch, inW = 64, inH = 64, radius = 4,
            maskProbs = maskProbs, maskW = cw, maskH = ch,
        )
        assertTrue("Expected swap to main_page peak near x=40, got ${res[0]}", kotlin.math.abs(res[0] - 40f) < 1f)
        assertTrue("Expected swap to main_page peak near y=40, got ${res[1]}", kotlin.math.abs(res[1] - 40f) < 1f)
    }

    @Test
    fun localSoftArgmax_backgroundOccludedPeakDoesNotSwapBeyondGenericMargin() {
        val cw = 64
        val ch = 64
        val plane = cw * ch
        val heatmap = FloatArray(plane) { -10f }
        // Peak 1 at (10, 10): sits on background (e.g. thumb occlusion; p1MaxOther < 0.50)
        heatmap[10 * cw + 10] = 5.0f
        // Peak 2 at (40, 40): delta = 1.71 (> 1.5 generic margin)
        heatmap[40 * cw + 40] = 3.29f

        val maskProbs = FloatArray(3 * plane)
        for (i in 0 until plane) maskProbs[i] = 1f
        // Peak 2 patch: solid main_page
        for (y in 38..42) for (x in 38..42) {
            val i = y * cw + x
            maskProbs[i] = 0f
            maskProbs[2 * plane + i] = 1f
        }

        val res = localSoftArgmax(
            heatmap, 0, cw, ch, inW = 64, inH = 64, radius = 4,
            maskProbs = maskProbs, maskW = cw, maskH = ch,
        )
        assertTrue("Expected background-occluded peak to stay near x=10, got ${res[0]}", kotlin.math.abs(res[0] - 10f) < 1f)
        assertTrue("Expected background-occluded peak to stay near y=10, got ${res[1]}", kotlin.math.abs(res[1] - 10f) < 1f)
    }

    @Test
    fun outwardOtherPageTrim_snapsDetachedDotCornerOntoMainPageIntersection() {
        val w = 120
        val h = 160
        val plane = w * h
        val probs = FloatArray(3 * plane)
        // Background everywhere by default
        for (i in 0 until plane) probs[i] = 1f
        // Overlapping back sheet (other_page) extending to TL=(12, 16)
        for (y in 16..140) for (x in 12..100) {
            val i = y * w + x
            probs[i] = 0f
            probs[plane + i] = 1f
        }
        // True front sheet (main_page): x in [32, 100], y in [24, 140]
        for (y in 24..140) for (x in 32..100) {
            val i = y * w + x
            probs[plane + i] = 0f
            probs[2 * plane + i] = 1f
        }
        // Tiny detached 3x3 main_page dot leaked at back sheet TL tip (12..14, 16..18)
        for (y in 16..18) for (x in 12..14) {
            val i = y * w + x
            probs[plane + i] = 0f
            probs[2 * plane + i] = 1f
        }

        val qx = floatArrayOf(12f, 100f, 100f, 32f)
        val qy = floatArrayOf(16f, 24f, 140f, 140f)
        val changed = repairOutwardOtherPageWedgeCorners(qx, qy, probs, w, h)
        assertTrue("Expected TL corner to be trimmed inward", changed)
        assertEquals(32f, qx[0], 3f)
        assertEquals(24f, qy[0], 3f)
        // Other 3 corners stay untouched
        assertEquals(100f, qx[1], 1e-4f)
        assertEquals(24f, qy[1], 1e-4f)
        assertEquals(100f, qx[2], 1e-4f)
        assertEquals(140f, qy[2], 1e-4f)
        assertEquals(32f, qx[3], 1e-4f)
        assertEquals(140f, qy[3], 1e-4f)
    }

    @Test
    fun outwardOtherPageTrim_leavesCleanMainPageQuadUntouched() {
        val w = 120
        val h = 160
        val plane = w * h
        val probs = FloatArray(3 * plane)
        for (i in 0 until plane) probs[i] = 1f
        // Clean main_page matching the quad exactly
        for (y in 24..140) for (x in 20..100) {
            val i = y * w + x
            probs[i] = 0f
            probs[2 * plane + i] = 1f
        }
        val qx = floatArrayOf(20f, 100f, 100f, 20f)
        val qy = floatArrayOf(24f, 24f, 140f, 140f)
        val changed = repairOutwardOtherPageWedgeCorners(qx, qy, probs, w, h)
        assertTrue("Expected clean main_page quad to remain untouched", !changed)
        assertEquals(20f, qx[0], 1e-4f)
        assertEquals(24f, qy[0], 1e-4f)
    }

    @Test
    fun outwardOtherPageTrim_leavesInferredFoldedCornerOverOtherPageUntouched() {
        val w = 120
        val h = 160
        val plane = w * h
        val probs = FloatArray(3 * plane)
        for (i in 0 until plane) probs[i] = 1f
        // Back sheet (other_page) behind the folded sheet
        for (y in 16..145) for (x in 12..106) {
            val i = y * w + x
            probs[i] = 0f
            probs[plane + i] = 1f
        }
        // Main sheet with a diagonal corner fold cutting off TL=(20, 24):
        // missing triangle where (x - 20) + (y - 24) < 28
        for (y in 24..140) for (x in 20..100) {
            if ((x - 20) + (y - 24) < 28) continue
            val i = y * w + x
            probs[plane + i] = 0f
            probs[2 * plane + i] = 1f
        }
        val qx = floatArrayOf(20f, 100f, 100f, 20f)
        val qy = floatArrayOf(24f, 24f, 140f, 140f)
        val changed = repairOutwardOtherPageWedgeCorners(qx, qy, probs, w, h)
        assertTrue("Expected folded corner with straight edges intersecting at inferred TL to remain untouched", !changed)
        assertEquals(20f, qx[0], 1e-4f)
        assertEquals(24f, qy[0], 1e-4f)
    }
}
