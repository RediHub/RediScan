package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureMeteringReadinessPolicyTest {
    private fun sample(
        frame: Long = 10L,
        ae: Int? = 2,
        exposure: Long? = 10_000_000L,
        iso: Int? = 100,
        af: Int? = 2,
        flash: Int? = 2,
    ) = ExposureSample(frame, 1_000L, ae, exposure, iso, flash, af)

    private fun canSkip(sample: ExposureSample? = sample(), sensorTime: Long? = 1_000L, now: Long = 1_100L,
        ready: Boolean = true) = canSkipAutoPrecapture(sample, sensorTime, now, ready)

    @Test fun freshConvergedFlashReadySampleCanSkipPrecapture() {
        assertTrue(canSkip())
    }

    @Test fun ageBoundaryIsInclusiveAndOlderOrFutureSamplesAreRejected() {
        assertTrue(canSkip(sensorTime = 850L, now = 1_000L))
        assertFalse(canSkip(sensorTime = 849L, now = 1_000L))
        assertFalse(canSkip(sensorTime = 1_001L, now = 1_000L))
        assertFalse(canSkip(now = -1L))
    }

    @Test fun missingReadinessOrSensorTimestampRejectsSample() {
        assertFalse(canSkip(ready = false))
        assertFalse(canSkip(sample = null))
        assertFalse(canSkip(sensorTime = null))
    }

    @Test fun frameAndRequiredExposureMetadataMustBeValid() {
        assertFalse(canSkip(sample = sample(frame = -1L)))
        assertFalse(canSkip(sample = sample(exposure = null)))
        assertFalse(canSkip(sample = sample(exposure = 0L)))
        assertFalse(canSkip(sample = sample(exposure = -1L)))
        assertFalse(canSkip(sample = sample(iso = null)))
        assertFalse(canSkip(sample = sample(iso = 0)))
        assertFalse(canSkip(sample = sample(iso = -1)))
    }

    @Test fun onlyAeConvergedIsAccepted() {
        for (ae in listOf(1, 3, 4, 5)) assertFalse("AE state $ae", canSkip(sample = sample(ae = ae)))
        assertFalse(canSkip(sample = sample(ae = null)))
    }

    @Test fun onlyInactiveOrFocusedAfStatesAreAccepted() {
        for (af in listOf(1, 3, 5, 6)) assertFalse("AF state $af", canSkip(sample = sample(af = af)))
        assertFalse(canSkip(sample = sample(af = null)))
        assertTrue(canSkip(sample = sample(af = 0)))
        assertTrue(canSkip(sample = sample(af = 4)))
    }

    @Test fun onlyUnavailableOrReadyFlashStatesAreAccepted() {
        for (flash in listOf(1, 3, 4)) assertFalse("Flash state $flash", canSkip(sample = sample(flash = flash)))
        assertFalse(canSkip(sample = sample(flash = null)))
        assertTrue(canSkip(sample = sample(flash = 0)))
    }
}
