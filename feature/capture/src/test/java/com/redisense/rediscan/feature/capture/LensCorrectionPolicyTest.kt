package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LensCorrectionPolicyTest {
    @Test fun fastAvoidsAddingCaptureLatency() = assertEquals(1, chooseLensCorrection(37, true, intArrayOf(0, 1, 2)))
    @Test fun highQualityUsedWhenOnlyCorrectionAvailable() = assertEquals(2, chooseLensCorrection(28, true, intArrayOf(0, 2)))
    @Test fun offOnlyLeftToHal() = assertNull(chooseLensCorrection(37, true, intArrayOf(0)))
    @Test fun missingModesLeftToHal() = assertNull(chooseLensCorrection(37, true, null))
    @Test fun missingKeyNeverRequested() = assertNull(chooseLensCorrection(37, false, intArrayOf(1, 2)))
    @Test fun olderApiNeverRequested() = assertNull(chooseLensCorrection(27, true, intArrayOf(1, 2)))
}
