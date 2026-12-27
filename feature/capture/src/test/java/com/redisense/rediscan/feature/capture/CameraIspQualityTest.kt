package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraIspQualityTest {
    @Test
    fun choosePreferredIspModePicksHighestPriorityAvailable() {
        assertEquals(2, choosePreferredIspMode(true, intArrayOf(0, 1, 2, 4), 2, 1))
        assertEquals(1, choosePreferredIspMode(true, intArrayOf(0, 1), 2, 1))
        assertNull(choosePreferredIspMode(true, intArrayOf(0), 2, 1))
        assertNull(choosePreferredIspMode(false, intArrayOf(0, 1, 2), 2, 1))
        assertNull(choosePreferredIspMode(true, null, 2, 1))
    }

    @Test
    fun computeStillDecodeTargetFitsWithinLongEdge() {
        assertEquals(768 to 1024, computeStillDecodeTarget(3060, 4080))
        assertEquals(1024 to 768, computeStillDecodeTarget(4080, 3060))
        assertEquals(768 to 1024, computeStillDecodeTarget(3060, 4080, 1024))
        assertEquals(1024 to 768, computeStillDecodeTarget(4080, 3060, 1024))
        assertEquals(720 to 960, computeStillDecodeTarget(720, 960, 1024))
    }

    @Test
    fun exposureCompensationStepsConvertTargetEvSafely() {
        // 1/10 EV step (Samsung): +0.7 EV -> +7 steps
        assertEquals(7, computeExposureCompensationSteps(0.7, 1, 10, -20, 20))
        // 1/3 EV step: +0.7 EV -> +2 steps
        assertEquals(2, computeExposureCompensationSteps(0.7, 1, 3, -6, 6))
        // Clamps to maxStep and handles invalid step
        assertEquals(4, computeExposureCompensationSteps(2.0, 1, 3, -4, 4))
        assertEquals(0, computeExposureCompensationSteps(0.7, 0, 10, -20, 20))
    }

    @Test
    fun autoFlashTargetEvAdaptsToWhitePaperCoverage() {
        // Full-frame white paper (~75-80% bright band) -> +0.8 EV
        assertEquals(0.8, computeAutoFlashTargetEv(0.76f, 165), 0.05)
        // Medium page on dark desk (~45% bright band) -> ~+0.4 EV
        assertEquals(0.4, computeAutoFlashTargetEv(0.45f, 195), 0.05)
        // Small receipt/card on dark desk (<=20% bright band) -> 0.0 EV
        assertEquals(0.0, computeAutoFlashTargetEv(0.18f, 220), 0.001)
        // Very dark scene (p90 < 85) -> 0.0 EV
        assertEquals(0.0, computeAutoFlashTargetEv(0.80f, 60), 0.001)
        // Missing preview sample -> +0.7 EV default
        assertEquals(0.7, computeAutoFlashTargetEv(null, null), 0.001)
    }
}
