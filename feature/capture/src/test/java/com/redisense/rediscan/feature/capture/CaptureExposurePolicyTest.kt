package com.redisense.rediscan.feature.capture

import org.junit.Assert.*
import org.junit.Test

class CaptureExposurePolicyTest {
    private fun sample(frame: Long, time: Long, ae: Int? = 2, flash: Int? = 3,
        exposure: Long? = 10_000_000, iso: Int? = 100, af: Int? = 2) =
        ExposureSample(frame, time, ae, exposure, iso, flash, af)

    @Test fun torchWaitsFromFirstIlluminatedResultRatherThanCameraOpenTime() {
        val gate = CaptureExposureGate(torch = true, autoFlash = false, startedAtMs = 0)
        assertFalse(gate.observe(sample(1, 3000)))
        assertFalse(gate.observe(sample(2, 3100)))
        assertFalse(gate.observe(sample(3, 3200)))
        assertFalse(gate.observe(sample(4, 3300)))
        assertTrue(gate.observe(sample(5, 3500)))
    }

    @Test fun changingExposureResetsConvergenceDespiteAeReportingConverged() {
        val gate = CaptureExposureGate(true, false, 0)
        assertFalse(gate.observe(sample(1, 0)))
        assertFalse(gate.observe(sample(2, 200)))
        assertFalse(gate.observe(sample(3, 400, exposure = 5_000_000)))
        assertFalse(gate.observe(sample(4, 600, exposure = 5_000_000)))
        assertFalse(gate.observe(sample(5, 800, exposure = 5_000_000)))
        assertTrue(gate.observe(sample(6, 1000, exposure = 5_000_000)))
    }

    @Test fun torchDoesNotAcceptFlashRequiredOrAnUnlitReadyFlash() {
        val gate = CaptureExposureGate(true, false, 0)
        (1L..8L).forEach { assertFalse(gate.observe(sample(it, it * 200, ae = 4))) }
        (9L..16L).forEach { assertFalse(gate.observe(sample(it, it * 200, flash = 2))) }
    }

    @Test fun missingAeNeverAuthorizesAnIlluminatedStill() {
        val gate = CaptureExposureGate(true, false, 0)
        (1L..30L).forEach { assertFalse(gate.observe(sample(it, it * 200, ae = null))) }
    }

    @Test fun afScanningBlocksTheGateUntilFreshFocusedResults() {
        val gate = CaptureExposureGate(true, false, 0)
        (1L..8L).forEach { assertFalse(gate.observe(sample(it, it * 200, af = 1))) }
        assertFalse(gate.observe(sample(9, 1800)))
        assertFalse(gate.observe(sample(10, 2000)))
        assertTrue(gate.observe(sample(11, 2200)))
    }

    @Test fun autoWarmupAcceptsFlashRequiredButTriggerInvalidatesOldResults() {
        val gate = CaptureExposureGate(false, true, 0)
        (1L..3L).forEach { assertFalse(gate.observe(sample(it, it * 100, ae = 4))) }
        assertTrue(gate.observe(sample(4, 400, ae = 4)))
        gate.expectPrecapture()
        assertFalse(gate.observe(sample(5, 500, ae = 4)))
        gate.precaptureSubmitted(10, 600)
        assertFalse(gate.observe(sample(9, 800)))
        assertFalse(gate.observe(sample(10, 800)))
        assertFalse(gate.observe(sample(11, 650, ae = 5)))
        assertFalse(gate.observe(sample(12, 700)))
        assertFalse(gate.observe(sample(13, 750)))
        assertTrue(gate.observe(sample(14, 850)))
    }

    @Test fun autoWithoutAnObservablePrecaptureTransitionStillWaitsForFreshStableMetering() {
        val gate = CaptureExposureGate(false, true, 0)
        gate.expectPrecapture()
        gate.precaptureSubmitted(20, 1000)
        assertFalse(gate.observe(sample(21, 1100)))
        assertFalse(gate.observe(sample(22, 1200)))
        assertFalse(gate.observe(sample(23, 1300)))
        assertFalse(gate.observe(sample(24, 1400)))
        assertTrue(gate.observe(sample(25, 1500)))
    }

    @Test fun flashChargingAndDuplicateOrOutOfOrderFramesCannotOpenAutoGate() {
        val gate = CaptureExposureGate(false, true, 0)
        gate.precaptureSubmitted(10, 0)
        assertFalse(gate.observe(sample(11, 10, ae = 5)))
        (12L..18L).forEach { assertFalse(gate.observe(sample(it, it * 100, flash = 1))) }
        assertFalse(gate.observe(sample(19, 2000)))
        assertFalse(gate.observe(sample(19, 2200)))
        assertFalse(gate.observe(sample(18, 2400)))
        assertFalse(gate.observe(sample(20, 2600)))
        assertTrue(gate.observe(sample(21, 2800)))
    }

    @Test fun missingOptionalExposureFieldsStillRequireStableReportedAe() {
        val gate = CaptureExposureGate(true, false, 0)
        (1L..3L).forEach { assertFalse(gate.observe(sample(it, it * 200, exposure = null, iso = null, flash = null, af = null))) }
        assertTrue(gate.observe(sample(4, 800, exposure = null, iso = null, flash = null, af = null)))
    }

    @Test fun autoUsesAlwaysFlashWhenAvailableAndTorchUsesContinuousLight() {
        val always = captureFlashPlan(FlashMode.CAPTURE, true, intArrayOf(1, 2, 3))
        assertTrue(always.autoFlash)
        assertTrue(always.alwaysFlash)
        assertFalse(always.torch)
        assertEquals(3, always.aeMode)
        assertEquals(0, always.flashMode)
        val fallbackAuto = captureFlashPlan(FlashMode.CAPTURE, true, intArrayOf(1, 2))
        assertTrue(fallbackAuto.autoFlash)
        assertFalse(fallbackAuto.alwaysFlash)
        assertEquals(2, fallbackAuto.aeMode)
        val torch = captureFlashPlan(FlashMode.ON, true, intArrayOf(1))
        assertEquals(1, torch.aeMode)
        assertEquals(2, torch.flashMode)
        assertFalse(torch.autoFlash)
        assertFalse(torch.alwaysFlash)
    }

    @Test fun camerasWithoutFlashDoNotWaitForFlashAndMissingFlashModesFail() {
        assertEquals(CaptureFlashPlan(false, false, false), captureFlashPlan(FlashMode.CAPTURE, false, intArrayOf(1)))
        assertEquals(CaptureFlashPlan(false, false, false), captureFlashPlan(FlashMode.ON, false, intArrayOf(1)))
        assertThrows(IllegalArgumentException::class.java) { captureFlashPlan(FlashMode.CAPTURE, true, intArrayOf(1)) }
    }

    @Test fun adaptiveFlashStrengthScalesSmoothlyWithAmbientExposureLoad() {
        // Bright daylight (ISO 50 x 8ms = 400) -> minimum level 1
        assertEquals(1, computeAdaptiveFlashStrength(8_000_000L, 50, maxLevel = 5))
        // Normal indoor desk (ISO 300 x 20ms = 6000) -> gentle low-mid level 2 of 5
        assertEquals(2, computeAdaptiveFlashStrength(20_000_000L, 300, maxLevel = 5))
        // Dim indoor (ISO 800 x 25ms = 20000) -> high level 4 of 5
        assertEquals(4, computeAdaptiveFlashStrength(25_000_000L, 800, maxLevel = 5))
        // Dark room (ISO 2000 x 33ms = 66000) -> max level 5 of 5
        assertEquals(5, computeAdaptiveFlashStrength(33_000_000L, 2000, maxLevel = 5))
        // Missing metadata falls back to defaultLevel; maxLevel=1 stays 1
        assertEquals(3, computeAdaptiveFlashStrength(null, null, maxLevel = 5, defaultLevel = 3))
        assertEquals(1, computeAdaptiveFlashStrength(33_000_000L, 2000, maxLevel = 1))
    }

    @Test fun flashMeteringNeverStopsRepeatingBeforeTheShutter() {
        assertEquals(CaptureMeteringPolicy.CONTINUOUS_FLASH, meteringWithFlash(CaptureMeteringPolicy.DRAIN_BEFORE_STILL, true))
        assertEquals(CaptureMeteringPolicy.CONTINUOUS_FLASH, meteringWithFlash(CaptureMeteringPolicy.CONTINUOUS_50M_DIAGNOSTIC, true))
        assertEquals(CaptureMeteringPolicy.DRAIN_BEFORE_STILL, meteringWithFlash(CaptureMeteringPolicy.DRAIN_BEFORE_STILL, false))
    }
}
