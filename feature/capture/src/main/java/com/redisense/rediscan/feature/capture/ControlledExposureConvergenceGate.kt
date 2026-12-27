package com.redisense.rediscan.feature.capture

import kotlin.math.abs
import kotlin.math.max

/** Camera result values needed to decide whether a controlled preview has settled. */
internal data class ControlledExposureSample(
    val frameNumber: Long,
    val exposureNs: Long?,
    val sensitivity: Int?,
    val frameDurationNs: Long?,
    val compensation: Int?,
    val aeLocked: Boolean?,
    val awbLocked: Boolean?,
    val afScanning: Boolean,
    val aeConverged: Boolean = true,
)

/** Requires three distinct, consecutive frames that echo the requested controls and remain stable. */
internal class ControlledExposureConvergenceGate(private val control: FrameExposureControl) {
    private var lastFrameNumber = Long.MIN_VALUE
    private var stableFrames = 0
    private var stableExposure: Long? = null
    private var stableSensitivity: Int? = null
    private var stableFrameDuration: Long? = null

    fun observe(sample: ControlledExposureSample): Boolean {
        if (sample.frameNumber <= lastFrameNumber) return false
        lastFrameNumber = sample.frameNumber

        if (sample.afScanning || (!manualExposure && !sample.aeConverged) || !controlsMatch(sample) ||
            (manualExposure && (sample.exposureNs == null || sample.sensitivity == null)) ||
            sample.exposureNs?.let { it <= 0L } == true || sample.sensitivity?.let { it <= 0 } == true ||
            sample.frameDurationNs?.let { it <= 0L } == true
        ) {
            reset()
            return false
        }

        val stable = near(sample.exposureNs, stableExposure) &&
            near(sample.sensitivity?.toLong(), stableSensitivity?.toLong()) &&
            near(sample.frameDurationNs, stableFrameDuration)
        if (stable) {
            stableFrames++
        } else {
            stableFrames = 1
            stableExposure = sample.exposureNs
            stableSensitivity = sample.sensitivity
            stableFrameDuration = sample.frameDurationNs
        }
        return stableFrames >= REQUIRED_STABLE_FRAMES
    }

    private fun controlsMatch(sample: ControlledExposureSample): Boolean {
        control.manualExposureNs?.let { requested ->
            val actual = sample.exposureNs ?: return false
            val actualDuration = sample.frameDurationNs ?: return false
            if (!withinTolerance(actual, requested, MANUAL_CONTROL_FRACTION, MIN_EXPOSURE_TOLERANCE_NS) ||
                actualDuration < actual ||
                !meetsFrameDurationFloor(actualDuration, control.frameDurationNs ?: return false)
            ) return false
        }
        control.sensitivity?.let { requested ->
            val actual = sample.sensitivity ?: return false
            if (!withinTolerance(actual.toLong(), requested.toLong(), MANUAL_CONTROL_FRACTION, MIN_ISO_TOLERANCE)) return false
        }
        if (control.compensation != 0 && sample.compensation != control.compensation) return false
        if (control.lockAe && sample.aeLocked != true) return false
        if (control.lockAwb && sample.awbLocked != true) return false
        return true
    }

    private fun near(actual: Long?, previous: Long?): Boolean {
        if (actual == null || previous == null) return actual == previous
        return abs(actual.toDouble() - previous.toDouble()) <= max(actual, previous) * STABILITY_FRACTION
    }

    private fun withinTolerance(actual: Long, requested: Long, fraction: Double, minimumTolerance: Long): Boolean =
        abs(actual.toDouble() - requested.toDouble()) <= max(abs(actual), abs(requested)) * fraction ||
            abs(actual - requested) <= minimumTolerance

    private fun meetsFrameDurationFloor(actual: Long, requested: Long): Boolean {
        val tolerance = max(MIN_EXPOSURE_TOLERANCE_NS, (requested * MANUAL_CONTROL_FRACTION).toLong())
        return actual >= requested - tolerance
    }

    private val manualExposure: Boolean get() = control.manualExposureNs != null

    private fun reset() {
        stableFrames = 0
        stableExposure = null
        stableSensitivity = null
        stableFrameDuration = null
    }

    private companion object {
        const val REQUIRED_STABLE_FRAMES = 3
        const val STABILITY_FRACTION = 0.01
        const val MANUAL_CONTROL_FRACTION = 0.02
        const val MIN_EXPOSURE_TOLERANCE_NS = 1_000L
        const val MIN_ISO_TOLERANCE = 1L
    }
}
