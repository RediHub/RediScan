package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapturePreviewFrameGateTest {
    @Test fun controlledExposureFramesStayOutOfPreviewUntilNormalRequestRestores() {
        val gate = CapturePreviewFrameGate()

        assertFalse(gate.isSuppressed)
        val generation = gate.controlledExposureStarted()
        assertTrue(gate.isSuppressed)
        assertFalse(gate.shouldDisplay(101L, nowMs = 50L))

        gate.previewRestored(generation, 200L, aeState = 2, nowMs = 100L)
        assertFalse(gate.isSuppressed)
        assertTrue(gate.shouldDisplay(200L, nowMs = 100L))
    }

    @Test fun queuedMeteringImageArrivingAfterRestoreIsStillRejectedByTimestampFloor() {
        val gate = CapturePreviewFrameGate()
        val generation = gate.controlledExposureStarted()

        gate.previewRestored(generation, 5_000L, aeState = 2, nowMs = 100L)

        assertFalse(gate.shouldDisplay(4_999L, nowMs = 100L))
        assertTrue(gate.shouldDisplay(5_000L, nowMs = 100L))
        assertTrue(gate.shouldDisplay(5_001L, nowMs = 100L))
    }

    @Test fun staleRestoreCannotReleaseFramesFromNewerControlledInterval() {
        val gate = CapturePreviewFrameGate()
        val first = gate.controlledExposureStarted()
        gate.previewRestored(first, 100L, aeState = 2, nowMs = 50L)
        val second = gate.controlledExposureStarted()

        gate.previewRestored(first, 200L, aeState = 2, nowMs = 150L)

        assertTrue(gate.isSuppressed)
        assertFalse(gate.shouldDisplay(200L, nowMs = 150L))
        gate.previewRestored(second, 300L, aeState = 2, nowMs = 200L)
        assertFalse(gate.shouldDisplay(299L, nowMs = 200L))
        assertTrue(gate.shouldDisplay(300L, nowMs = 200L))
    }

    @Test fun floorStaysAtFirstSettledRestoreTimestampAfterAeSettles() {
        val gate = CapturePreviewFrameGate()
        val generation = gate.controlledExposureStarted()
        gate.previewRestored(generation, 100L, aeState = 1, nowMs = 100L)
        assertTrue(gate.isSuppressed)

        gate.previewRestored(generation, 200L, aeState = 2, nowMs = 150L)
        assertFalse(gate.isSuppressed)
        // Later ordinary results must not advance the timestamp floor.
        gate.previewRestored(generation, 300L, aeState = 1, nowMs = 200L)

        assertFalse(gate.shouldDisplay(199L, nowMs = 201L))
        assertTrue(gate.shouldDisplay(200L, nowMs = 201L))
    }

    @Test fun unsettledAeUsesBoundedFallbackAfterFirstRestoredResult() {
        val gate = CapturePreviewFrameGate()
        val generation = gate.controlledExposureStarted()
        gate.previewRestored(generation, 1_000L, aeState = 1, nowMs = 500L)

        assertFalse(gate.shouldDisplay(1_000L, nowMs = 1_299L))
        assertTrue(gate.shouldDisplay(1_000L, nowMs = 1_300L))
        assertFalse(gate.shouldDisplay(999L, nowMs = 1_300L))
    }

    @Test fun longControlledExposureDoesNotConsumeRestoreFallbackWindow() {
        val gate = CapturePreviewFrameGate()
        val generation = gate.controlledExposureStarted()

        assertFalse(gate.shouldDisplay(1_000L, nowMs = 2_000L))
        gate.previewRestored(generation, 2_500L, aeState = 1, nowMs = 2_000L)

        assertFalse(gate.shouldDisplay(2_500L, nowMs = 2_799L))
        assertTrue(gate.shouldDisplay(2_500L, nowMs = 2_800L))
    }

    @Test fun previewRestoreAcceptsSettledAeAndFallsBackForUnknownStates() {
        assertTrue(previewRestoreReady(null))
        assertTrue(previewRestoreReady(0)) // INACTIVE
        assertTrue(previewRestoreReady(2)) // CONVERGED
        assertTrue(previewRestoreReady(3)) // LOCKED
        assertTrue(previewRestoreReady(4)) // FLASH_REQUIRED
        assertFalse(previewRestoreReady(1)) // SEARCHING
        assertFalse(previewRestoreReady(5)) // PRECAPTURE
        assertFalse(previewRestoreFallbackExpired(100L, 899L))
        assertTrue(previewRestoreFallbackExpired(100L, 900L))
    }
}
