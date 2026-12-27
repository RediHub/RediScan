package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlledExposureConvergenceGateTest {
    @Test fun matchingManualControlsNeedThreeStableDistinctFrames() {
        val gate = ControlledExposureConvergenceGate(
            FrameExposureControl(manualExposureNs = 8_000_000L, sensitivity = 200, frameDurationNs = 16_000_000L),
        )
        assertFalse(gate.observe(sample(10)))
        assertFalse(gate.observe(sample(11)))
        assertTrue(gate.observe(sample(12)))
        assertFalse(gate.observe(sample(12)))
    }

    @Test fun mismatchedControlsAndAfScanResetConvergence() {
        val gate = ControlledExposureConvergenceGate(
            FrameExposureControl(compensation = -2, lockAe = true, lockAwb = true),
        )
        assertFalse(gate.observe(sample(1, compensation = -2, aeLocked = true, awbLocked = true)))
        assertFalse(gate.observe(sample(2, compensation = -1, aeLocked = true, awbLocked = true)))
        assertFalse(gate.observe(sample(3, compensation = -2, aeLocked = true, awbLocked = true, afScanning = true)))
        assertFalse(gate.observe(sample(4, compensation = -2, aeLocked = true, awbLocked = true)))
        assertFalse(gate.observe(sample(5, compensation = -2, aeLocked = true, awbLocked = true)))
        assertTrue(gate.observe(sample(6, compensation = -2, aeLocked = true, awbLocked = true)))
    }

    @Test fun unstableExposureRestartsTheThreeFrameWindow() {
        val gate = ControlledExposureConvergenceGate(FrameExposureControl())
        assertFalse(gate.observe(sample(1)))
        assertFalse(gate.observe(sample(2, exposureNs = 12_000_000L)))
        assertFalse(gate.observe(sample(3, exposureNs = 12_050_000L)))
        assertTrue(gate.observe(sample(4, exposureNs = 12_100_000L)))
    }

    @Test fun sensorLineQuantizationAndLongerReadoutFrameDurationAreAccepted() {
        val gate = ControlledExposureConvergenceGate(
            FrameExposureControl(manualExposureNs = 8_000_000L, sensitivity = 200, frameDurationNs = 16_000_000L),
        )
        assertFalse(gate.observe(sample(1, exposureNs = 8_150_000L, sensitivity = 204, frameDurationNs = 16_200_000L, aeConverged = false)))
        assertFalse(gate.observe(sample(2, exposureNs = 8_160_000L, sensitivity = 202, frameDurationNs = 16_250_000L, aeConverged = false)))
        assertTrue(gate.observe(sample(3, exposureNs = 8_155_000L, sensitivity = 203, frameDurationNs = 16_300_000L, aeConverged = false)))
    }

    @Test fun meaningfulManualExposureOrIsoDriftIsRejected() {
        val exposureGate = ControlledExposureConvergenceGate(
            FrameExposureControl(manualExposureNs = 8_000_000L, sensitivity = 200, frameDurationNs = 16_000_000L),
        )
        assertFalse(exposureGate.observe(sample(1, exposureNs = 8_200_000L)))

        val isoGate = ControlledExposureConvergenceGate(
            FrameExposureControl(manualExposureNs = 8_000_000L, sensitivity = 200, frameDurationNs = 16_000_000L),
        )
        assertFalse(isoGate.observe(sample(1, sensitivity = 205)))
    }

    @Test fun aeSearchingResetsNonManualControlConvergence() {
        val gate = ControlledExposureConvergenceGate(FrameExposureControl(compensation = -2))
        assertFalse(gate.observe(sample(1, compensation = -2)))
        assertFalse(gate.observe(sample(2, compensation = -2, aeConverged = false)))
        assertFalse(gate.observe(sample(3, compensation = -2)))
        assertFalse(gate.observe(sample(4, compensation = -2)))
        assertTrue(gate.observe(sample(5, compensation = -2)))
    }

    @Test fun nonManualControlsCanConvergeWhenLegacyResultsOmitExposureMetadata() {
        val gate = ControlledExposureConvergenceGate(
            FrameExposureControl(compensation = -2, lockAe = true, lockAwb = true),
        )
        assertFalse(gate.observe(sample(1, exposureNs = null, sensitivity = null, frameDurationNs = null,
            compensation = -2, aeLocked = true, awbLocked = true)))
        assertFalse(gate.observe(sample(2, exposureNs = null, sensitivity = null, frameDurationNs = null,
            compensation = -2, aeLocked = true, awbLocked = true)))
        assertTrue(gate.observe(sample(3, exposureNs = null, sensitivity = null, frameDurationNs = null,
            compensation = -2, aeLocked = true, awbLocked = true)))
    }

    @Test fun manualControlsStillRequireMeasuredExposureAndIso() {
        val gate = ControlledExposureConvergenceGate(
            FrameExposureControl(manualExposureNs = 8_000_000L, sensitivity = 200, frameDurationNs = 16_000_000L),
        )
        assertFalse(gate.observe(sample(1, exposureNs = null, sensitivity = null, frameDurationNs = null)))
        assertFalse(gate.observe(sample(2, exposureNs = null, sensitivity = null, frameDurationNs = null)))
        assertFalse(gate.observe(sample(3, exposureNs = null, sensitivity = null, frameDurationNs = null)))
    }

    @Test fun aeSearchingAndNonpositiveMetadataStillRejectUnknownExposureResults() {
        val gate = ControlledExposureConvergenceGate(FrameExposureControl(compensation = -2))
        assertFalse(gate.observe(sample(1, exposureNs = null, sensitivity = null, frameDurationNs = null,
            compensation = -2, aeConverged = false)))
        assertFalse(gate.observe(sample(2, exposureNs = 0L, sensitivity = null, frameDurationNs = null,
            compensation = -2)))
        assertFalse(gate.observe(sample(3, exposureNs = null, sensitivity = 0, frameDurationNs = null,
            compensation = -2)))
    }

    private fun sample(
        frame: Long,
        exposureNs: Long? = 8_000_000L,
        compensation: Int? = 0,
        aeLocked: Boolean? = false,
        awbLocked: Boolean? = false,
        afScanning: Boolean = false,
        sensitivity: Int? = 200,
        frameDurationNs: Long? = 16_000_000L,
        aeConverged: Boolean = true,
    ) = ControlledExposureSample(
        frameNumber = frame,
        exposureNs = exposureNs,
        sensitivity = sensitivity,
        frameDurationNs = frameDurationNs,
        compensation = compensation,
        aeLocked = aeLocked,
        awbLocked = awbLocked,
        afScanning = afScanning,
        aeConverged = aeConverged,
    )
}
