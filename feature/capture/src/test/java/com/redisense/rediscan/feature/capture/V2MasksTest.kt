package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertTrue
import org.junit.Test

class V2MasksTest {
    @Test
    fun smoothMaskAlphaProducesGradualAntiAliasedEdgeAndPreservesInterior() {
        val w = 64
        val h = 64
        val soft = FloatArray(w * h)
        for (y in 16 until 48) {
            for (x in 16 until 48) {
                soft[y * w + x] = 1f
            }
        }
        val alpha = V2Masks.smoothMaskAlpha(soft, w, h)
        val centerAlpha = alpha[32 * w + 32].toInt() and 0xFF
        val outsideAlpha = alpha[2 * w + 2].toInt() and 0xFF
        assertTrue("Interior center should remain opaque (255), got $centerAlpha", centerAlpha == 255)
        assertTrue("Far background should remain 0, got $outsideAlpha", outsideAlpha == 0)

        var intermediateCount = 0
        for (x in 12..20) {
            val a = alpha[32 * w + x].toInt() and 0xFF
            if (a in 1..254) intermediateCount++
        }
        assertTrue(
            "Expected smooth intermediate alpha ramp across boundary, got $intermediateCount steps",
            intermediateCount >= 2,
        )
    }
}
