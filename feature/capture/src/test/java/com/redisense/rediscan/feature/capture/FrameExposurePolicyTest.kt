package com.redisense.rediscan.feature.capture

import org.junit.Assert.*
import org.junit.Test

class FrameExposurePolicyTest {
    private val base = CaptureFrameMetadata(
        timestampNs = 10L,
        exposureNs = 10_000_000L,
        sensitivity = 100,
        frameDurationNs = 20_000_000L,
        physicalCameraId = "wide",
        focalLength = 4f,
    )
    private val manualCaps = FrameExposureCapabilities(
        manualSensor = true,
        aeLock = true,
        awbLock = true,
        minExposureNs = 1_000_000L,
        maxExposureNs = 40_000_000L,
        minSensitivity = 50,
        maxSensitivity = 800,
        maxFrameDurationNs = 50_000_000L,
        compensationMin = -4,
        compensationMax = 4,
        compensationStep = 0.5,
    )

    @Test fun hdrPrefersManualSameIsoWithDarkThenBrightBrackets() {
        val plan = planFrameExposures(hdr = true, frameCount = 3, base, manualCaps)

        assertEquals(FrameExposureMethod.MANUAL, plan.method)
        assertEquals(listOf(5_000_000L, 20_000_000L), plan.extras.map { it.manualExposureNs })
        assertEquals(listOf(100, 100), plan.extras.map { it.sensitivity })
        assertEquals(listOf(20_000_000L, 20_000_000L), plan.extras.map { it.frameDurationNs })
        assertTrue(plan.extras.all { it.lockAwb && !it.lockAe })
        assertNull(plan.reason)
    }

    @Test fun twoTotalHdrFramesAddOnlyTheFirstDarkFrame() {
        val plan = planFrameExposures(hdr = true, frameCount = 2, base, manualCaps)

        assertEquals(FrameExposureMethod.MANUAL, plan.method)
        assertEquals(1, plan.extras.size)
        assertEquals(5_000_000L, plan.extras.single().manualExposureNs)
    }

    @Test fun fusionAndHdrRepeatBaselineBeforeAddingConfirmedBracketFrames() {
        val plan = planFrameExposures(hdr = true, frameCount = 4, base, manualCaps, fusion = true)

        assertEquals(FrameExposureMethod.MANUAL, plan.method)
        assertEquals(1, plan.hdrExtraStartIndex)
        assertEquals(listOf(10_000_000L, 5_000_000L, 20_000_000L), plan.extras.map { it.manualExposureNs })
        assertTrue(compatibleFusionFrame(base, base.copy(timestampNs = 11L), hdr = false))
        assertFalse(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = 10_000_000L)))
        assertTrue(confirmedHdrBracket(base, base.copy(timestampNs = 12L, exposureNs = 5_000_000L)))
    }

    @Test fun fusionHdrWithTwoTotalFramesUsesOnlyBaselineRepeatAndClaimsNoBracket() {
        val plan = planFrameExposures(hdr = true, frameCount = 2, base, manualCaps, fusion = true)

        assertEquals(1, plan.extras.size)
        assertEquals(10_000_000L, plan.extras.single().manualExposureNs)
        assertNull(plan.hdrExtraStartIndex)
    }

    @Test fun fusionHdrUsesThreeFrameCapWhenBracketCannotBeProvided() {
        val noBracket = manualCaps.copy(
            manualSensor = false,
            aeLock = true,
            compensationMin = 0,
            compensationMax = 0,
        )
        val plan = planFrameExposures(hdr = true, frameCount = 4, base, noBracket, fusion = true)

        assertEquals(3, plan.extras.size)
        assertNull(plan.hdrExtraStartIndex)
        assertTrue(plan.extras.all { it.compensation == 0 && it.lockAe })
    }

    @Test fun manualHdrFallsBackWhenAnyRequestedTargetExceedsExposureRange() {
        val limited = manualCaps.copy(maxExposureNs = 15_000_000L)
        val plan = planFrameExposures(hdr = true, frameCount = 3, base, limited)

        assertEquals(FrameExposureMethod.COMPENSATION, plan.method)
        assertEquals(listOf(-2, 2), plan.extras.map { it.compensation })
        assertTrue(plan.extras.all { it.manualExposureNs == null })
        assertNotNull(plan.reason)
    }

    @Test fun compensationClampsToAvailableRangeOnlyWhenHalfStopStillExists() {
        val caps = manualCaps.copy(manualSensor = false, compensationMin = -1, compensationMax = 1)
        val plan = planFrameExposures(hdr = true, frameCount = 3, base, caps)

        assertEquals(FrameExposureMethod.COMPENSATION, plan.method)
        assertEquals(listOf(-1, 1), plan.extras.map { it.compensation })
    }

    @Test fun coarseCompensationStepChoosesTheSmallestRealBracket() {
        val caps = manualCaps.copy(manualSensor = false, compensationMin = -1, compensationMax = 1, compensationStep = 3.0)
        val plan = planFrameExposures(hdr = true, frameCount = 3, base, caps)

        assertEquals(FrameExposureMethod.COMPENSATION, plan.method)
        assertEquals(listOf(-1, 1), plan.extras.map { it.compensation })
    }

    @Test fun subHalfStopCompensationFallsBackToLockedSameExposure() {
        val caps = manualCaps.copy(
            manualSensor = false,
            aeLock = true,
            awbLock = false,
            compensationMin = -1,
            compensationMax = 1,
            compensationStep = 0.25,
        )
        val plan = planFrameExposures(hdr = true, frameCount = 3, base, caps)

        assertEquals(FrameExposureMethod.SAME_EXPOSURE, plan.method)
        assertEquals(2, plan.extras.size)
        assertTrue(plan.extras.all { it.compensation == 0 && it.lockAe && !it.lockAwb })
        assertTrue(plan.reason.orEmpty().contains("AWB lock is unavailable"))
    }

    @Test fun invalidCompensationCapabilitiesNeverInventAnHdrBracket() {
        val caps = manualCaps.copy(
            manualSensor = false,
            aeLock = false,
            awbLock = true,
            compensationMin = 2,
            compensationMax = -2,
            compensationStep = Double.NaN,
        )
        val plan = planFrameExposures(
            hdr = true,
            frameCount = 3,
            base.copy(exposureNs = null, sensitivity = null),
            caps,
        )

        assertEquals(FrameExposureMethod.SAME_EXPOSURE, plan.method)
        assertTrue(plan.extras.all { it.manualExposureNs == null && it.compensation == 0 && it.lockAwb })
        assertTrue(plan.reason.orEmpty().contains("exposure may vary"))
    }

    @Test fun manualFusionRepeatsBaseExposureAndSensitivity() {
        val plan = planFrameExposures(hdr = false, frameCount = 3, base, manualCaps)

        assertEquals(FrameExposureMethod.MANUAL, plan.method)
        assertEquals(2, plan.extras.size)
        assertTrue(plan.extras.all {
            it.manualExposureNs == base.exposureNs &&
                it.sensitivity == base.sensitivity &&
                it.frameDurationNs == base.frameDurationNs &&
                it.lockAwb
        })
    }

    @Test fun fusionUsesOnlySupportedLocksWhenManualBaselineIsUnavailable() {
        val caps = manualCaps.copy(manualSensor = false, aeLock = false, awbLock = true)
        val plan = planFrameExposures(hdr = false, frameCount = 2, base, caps)

        assertEquals(FrameExposureMethod.SAME_EXPOSURE, plan.method)
        assertEquals(FrameExposureControl(lockAwb = true), plan.extras.single())
        assertTrue(plan.reason.orEmpty().contains("AE lock is unavailable"))
    }

    @Test fun frameCountIncludesBaseAndPlansNoMoreThanTwoExtras() {
        assertTrue(planFrameExposures(hdr = true, frameCount = 1, base, manualCaps).extras.isEmpty())
        assertTrue(planFrameExposures(hdr = false, frameCount = Int.MIN_VALUE, base, manualCaps).extras.isEmpty())
        assertEquals(2, planFrameExposures(hdr = false, frameCount = 100, base, manualCaps).extras.size)
    }

    @Test fun manualPlanRejectsInvalidMetadataRangesAndFrameDuration() {
        val missing = planFrameExposures(hdr = true, frameCount = 2, base.copy(exposureNs = null), manualCaps)
        assertEquals(FrameExposureMethod.COMPENSATION, missing.method)

        val outOfRangeIso = planFrameExposures(hdr = false, frameCount = 2, base.copy(sensitivity = 900), manualCaps)
        assertEquals(FrameExposureMethod.SAME_EXPOSURE, outOfRangeIso.method)

        val durationTooLong = planFrameExposures(
            hdr = true,
            frameCount = 3,
            base.copy(frameDurationNs = 60_000_000L),
            manualCaps,
        )
        assertEquals(FrameExposureMethod.COMPENSATION, durationTooLong.method)
    }

    @Test fun fusionCompatibilityRejectsLensChangeAndFocalLengthChangeOverFivePercent() {
        assertFalse(compatibleFusionFrame(base, base.copy(timestampNs = 11L, physicalCameraId = "ultra-wide"), hdr = false))
        assertFalse(compatibleFusionFrame(base, base.copy(timestampNs = 11L, focalLength = 4.21f), hdr = false))
        assertTrue(compatibleFusionFrame(base, base.copy(timestampNs = 11L, focalLength = 4.19f), hdr = false))
        assertTrue(compatibleFusionFrame(base.copy(physicalCameraId = null), base.copy(timestampNs = 11L, physicalCameraId = "wide"), hdr = false))
    }

    @Test fun fusionRequiresExposureWithinTwentyFivePercentWhenMetadataExists() {
        assertTrue(compatibleFusionFrame(base, base.copy(timestampNs = 11L, exposureNs = 12_500_000L), hdr = false))
        assertTrue(compatibleFusionFrame(base, base.copy(timestampNs = 11L, exposureNs = 7_500_000L), hdr = false))
        assertFalse(compatibleFusionFrame(base, base.copy(timestampNs = 11L, exposureNs = 12_500_001L), hdr = false))
        assertFalse(compatibleFusionFrame(base, base.copy(timestampNs = 11L, exposureNs = 7_499_999L), hdr = false))
    }

    @Test fun hdrCompatibilityAllowsQuarterToFourTimesEffectiveExposure() {
        assertTrue(compatibleFusionFrame(base, base.copy(timestampNs = 11L, exposureNs = 2_500_000L), hdr = true))
        assertTrue(compatibleFusionFrame(base, base.copy(timestampNs = 11L, exposureNs = 40_000_000L), hdr = true))
        assertFalse(compatibleFusionFrame(base, base.copy(timestampNs = 11L, exposureNs = 2_499_999L), hdr = true))
        assertFalse(compatibleFusionFrame(base, base.copy(timestampNs = 11L, exposureNs = 40_000_001L), hdr = true))
    }

    @Test fun missingExposureMetadataAllowsBestEffortAndDoesNotComparePartialValues() {
        assertTrue(compatibleFusionFrame(base, base.copy(timestampNs = 11L, exposureNs = null), hdr = false))
        assertTrue(compatibleFusionFrame(base, base.copy(timestampNs = 11L, sensitivity = null), hdr = true))
    }

    @Test fun confirmedHdrBracketRequiresMeasuredHalfStopSeparation() {
        assertTrue(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = 14_142_136L)))
        assertTrue(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = 7_071_068L)))
        assertTrue(confirmedHdrBracket(base, base.copy(timestampNs = 11L, sensitivity = 200)))
        assertFalse(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = 14_142_000L)))
        assertFalse(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = 7_072_000L)))
        assertFalse(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = base.exposureNs)))
    }

    @Test fun confirmedHdrBracketRequiresPositiveKnownExposureAndSensitivity() {
        assertFalse(confirmedHdrBracket(base.copy(exposureNs = null), base.copy(timestampNs = 11L, exposureNs = 20_000_000L)))
        assertFalse(confirmedHdrBracket(base.copy(sensitivity = null), base.copy(timestampNs = 11L, exposureNs = 20_000_000L)))
        assertFalse(confirmedHdrBracket(base.copy(exposureNs = 0L), base.copy(timestampNs = 11L, exposureNs = 20_000_000L)))
        assertFalse(confirmedHdrBracket(base.copy(sensitivity = -1), base.copy(timestampNs = 11L, exposureNs = 20_000_000L)))
        assertFalse(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = -1L)))
        assertFalse(confirmedHdrBracket(base, base.copy(timestampNs = 11L, sensitivity = 0)))
    }

    @Test fun confirmedHdrBracketRetainsCompatibilityAndRatioBounds() {
        assertTrue(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = 2_500_000L)))
        assertTrue(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = 40_000_000L)))
        assertFalse(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = 2_499_999L)))
        assertFalse(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = 40_000_001L)))
        assertFalse(confirmedHdrBracket(base, base.copy(timestampNs = 11L, exposureNs = 20_000_000L, physicalCameraId = "ultra-wide")))
        assertFalse(confirmedHdrBracket(base, base.copy(exposureNs = 20_000_000L)))
    }

    @Test fun compatibilityRejectsNonpositiveAndDuplicateTimestamps() {
        assertFalse(compatibleFusionFrame(base, base.copy(timestampNs = 0L), hdr = false))
        assertFalse(compatibleFusionFrame(base, base.copy(timestampNs = -1L), hdr = true))
        assertFalse(compatibleFusionFrame(base, base, hdr = false))
        assertFalse(compatibleFusionFrame(base.copy(timestampNs = 0L), base.copy(timestampNs = 11L), hdr = false))
    }
}
