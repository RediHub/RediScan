package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveBurstPolicyTest {
    @Test
    fun `bright and steady reduces to 1 frame`() {
        val decision = chooseAdaptiveFusionFrameCount(
            maxFrameCount = 3,
            requestedHdr = false,
            requestedFusion = true,
            sensitivityIso = 100,
            exposureNs = 10_000_000L,
            sceneStable = true,
        )
        assertEquals(1, decision.frameCount)
        assertTrue(decision.note?.contains("1 frame") == true)
    }

    @Test
    fun `bright but unsteady reduces to 2 frames`() {
        val decision = chooseAdaptiveFusionFrameCount(
            maxFrameCount = 3,
            requestedHdr = false,
            requestedFusion = true,
            sensitivityIso = 100,
            exposureNs = 10_000_000L,
            sceneStable = false,
        )
        assertEquals(2, decision.frameCount)
        assertTrue(decision.note?.contains("2 frames") == true)
    }

    @Test
    fun `good indoor lighting reduces to 2 frames even when steady`() {
        val decision = chooseAdaptiveFusionFrameCount(
            maxFrameCount = 3,
            requestedHdr = false,
            requestedFusion = true,
            sensitivityIso = 250,
            exposureNs = 25_000_000L,
            sceneStable = true,
        )
        assertEquals(2, decision.frameCount)
        assertTrue(decision.note?.contains("2 frames") == true)
    }

    @Test
    fun `low light keeps full 3-frame burst`() {
        val decision = chooseAdaptiveFusionFrameCount(
            maxFrameCount = 3,
            requestedHdr = false,
            requestedFusion = true,
            sensitivityIso = 800,
            exposureNs = 50_000_000L,
            sceneStable = true,
        )
        assertEquals(3, decision.frameCount)
        assertNull(decision.note)
    }

    @Test
    fun `missing or invalid metadata falls back to full burst`() {
        val missingIso = chooseAdaptiveFusionFrameCount(
            maxFrameCount = 3,
            requestedHdr = false,
            requestedFusion = true,
            sensitivityIso = null,
            exposureNs = 10_000_000L,
            sceneStable = true,
        )
        assertEquals(3, missingIso.frameCount)
        assertNull(missingIso.note)

        val zeroExp = chooseAdaptiveFusionFrameCount(
            maxFrameCount = 3,
            requestedHdr = false,
            requestedFusion = true,
            sensitivityIso = 100,
            exposureNs = 0L,
            sceneStable = true,
        )
        assertEquals(3, zeroExp.frameCount)
        assertNull(zeroExp.note)
    }

    @Test
    fun `hdr or disabled fusion never reduces frame count`() {
        val hdr = chooseAdaptiveFusionFrameCount(
            maxFrameCount = 3,
            requestedHdr = true,
            requestedFusion = true,
            sensitivityIso = 100,
            exposureNs = 10_000_000L,
            sceneStable = true,
        )
        assertEquals(3, hdr.frameCount)
        assertNull(hdr.note)

        val noFusion = chooseAdaptiveFusionFrameCount(
            maxFrameCount = 3,
            requestedHdr = false,
            requestedFusion = false,
            sensitivityIso = 100,
            exposureNs = 10_000_000L,
            sceneStable = true,
        )
        assertEquals(3, noFusion.frameCount)
        assertNull(noFusion.note)
    }
}
