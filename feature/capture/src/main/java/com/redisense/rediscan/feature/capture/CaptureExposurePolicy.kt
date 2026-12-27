package com.redisense.rediscan.feature.capture

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Camera2 state values are kept here so timing policy can be tested without Android callbacks. */
internal data class ExposureSample(
    val frame: Long, val elapsedMs: Long, val ae: Int?, val exposureNs: Long?, val sensitivity: Int?,
    val flash: Int? = null, val af: Int? = null,
)

/** Requires fresh, stable metering after lighting changes and after an Auto precapture trigger. */
internal class CaptureExposureGate(private val torch: Boolean, private val autoFlash: Boolean, startedAtMs: Long) {
    private var boundaryFrame = -1L
    private var phaseStartedAtMs = startedAtMs
    private var triggerPending = false
    private var previous: ExposureSample? = null
    private var stableFrames = 0
    private var observedPhase = false
    private var sawPrecapture = false

    fun expectPrecapture() {
        triggerPending = true
        previous = null
        stableFrames = 0
    }

    fun precaptureSubmitted(frame: Long, elapsedMs: Long) {
        triggerPending = false
        boundaryFrame = frame
        phaseStartedAtMs = elapsedMs
        observedPhase = true
        sawPrecapture = false
        previous = null
        stableFrames = 0
    }

    fun observe(sample: ExposureSample): Boolean {
        if (triggerPending || sample.frame <= boundaryFrame || sample.frame <= (previous?.frame ?: -1L)) return false
        if (!observedPhase) {
            phaseStartedAtMs = sample.elapsedMs
            observedPhase = true
        }
        if (sample.ae == 5 && boundaryFrame >= 0) sawPrecapture = true
        val old = previous
        previous = sample
        val aeReady = sample.ae == 2 || sample.ae == 3 || (autoFlash && sample.ae == 4)
        val lightReady = !torch || sample.flash == null || sample.flash == 3 // FIRED during continuous torch.
        val focusReady = sample.af != 1 && sample.af != 3
        val flashCharged = !autoFlash || sample.flash != 1
        val stable = aeReady && lightReady && focusReady && flashCharged && old != null &&
            closeEnough(old.exposureNs, sample.exposureNs) && closeEnough(old.sensitivity?.toLong(), sample.sensitivity?.toLong())
        stableFrames = if (stable) stableFrames + 1 else 0
        // Sensor results from before torch illumination or the precapture pulse cannot open the gate.
        val minimumMs = if (torch || (boundaryFrame >= 0 && !sawPrecapture)) 500L else 200L
        return stableFrames >= 3 && sample.elapsedMs - phaseStartedAtMs >= minimumMs
    }

    private fun closeEnough(before: Long?, after: Long?): Boolean =
        before == null || after == null || (before > 0 && after > 0 && abs(after.toDouble() / before - 1.0) <= 0.05)
}

internal data class CaptureFlashPlan(
    val torch: Boolean,
    val autoFlash: Boolean,
    val alwaysFlash: Boolean = false,
) {
    val aeMode: Int get() = when {
        alwaysFlash -> 3 // CONTROL_AE_MODE_ON_ALWAYS_FLASH
        autoFlash -> 2   // CONTROL_AE_MODE_ON_AUTO_FLASH
        else -> 1        // CONTROL_AE_MODE_ON
    }
    val flashMode: Int get() = if (torch) 2 else 0 // TORCH / OFF
}

internal fun captureFlashPlan(mode: FlashMode, hasFlash: Boolean, availableAeModes: IntArray): CaptureFlashPlan {
    val wantFlash = mode == FlashMode.CAPTURE && hasFlash
    val hasAlways = 3 in availableAeModes
    val hasAuto = 2 in availableAeModes
    require(!wantFlash || hasAlways || hasAuto) {
        "This camera does not support Auto/Always flash metering. Choose Torch or Off."
    }
    return CaptureFlashPlan(
        torch = mode == FlashMode.ON && hasFlash,
        autoFlash = wantFlash,
        alwaysFlash = wantFlash && hasAlways,
    )
}

/**
 * Maps ambient scene exposure load (exposureMs * ISO) to a Camera2 flash strength level in [1, maxLevel].
 * Bright scenes use minimum strength (gentle visual capture feedback without overexposing white paper);
 * dim/dark scenes ramp smoothly up to [maxLevel].
 */
internal fun computeAdaptiveFlashStrength(
    exposureNs: Long?,
    sensitivity: Int?,
    maxLevel: Int,
    defaultLevel: Int = maxLevel,
): Int {
    if (maxLevel <= 1) return 1
    if (exposureNs == null || exposureNs <= 0L || sensitivity == null || sensitivity <= 0) {
        return defaultLevel.coerceIn(1, maxLevel)
    }
    val evLoad = (exposureNs.toDouble() / 1_000_000.0) * sensitivity.toDouble()
    val minLoad = 800.0   // Bright daylight / strong desk lamp -> level 1
    val maxLoad = 60_000.0 // Dark room (ISO 2000 x 30ms) -> maxLevel
    val clamped = evLoad.coerceIn(minLoad, maxLoad)
    val t = ((ln(clamped) - ln(minLoad)) / (ln(maxLoad) - ln(minLoad))).coerceIn(0.0, 1.0)
    val curved = t.pow(1.3)
    return (1 + (curved * (maxLevel - 1)).roundToInt()).coerceIn(1, maxLevel)
}

/** Converts a target EV offset (e.g. +0.7 EV for white paper under flash) to a clamped AE compensation step. */
internal fun computeExposureCompensationSteps(
    targetEv: Double,
    stepNumerator: Int,
    stepDenominator: Int,
    minStep: Int,
    maxStep: Int,
): Int {
    if (stepNumerator <= 0 || stepDenominator <= 0 || minStep > maxStep) return 0
    val stepEv = stepNumerator.toDouble() / stepDenominator.toDouble()
    if (stepEv <= 0.0) return 0
    return (targetEv / stepEv).roundToInt().coerceIn(minStep, maxStep)
}

/**
 * Computes adaptive white-paper flash EV compensation in [0.0, 0.85] EV from the live preview's
 * highlight-band coverage ([brightBandFraction] = fraction of pixels with Y >= max(100, 0.78 * p90)).
 * Full-frame white paper gets +0.7..+0.8 EV to counter 18%-gray AE pull-down; small cards on dark
 * desks get 0.0 EV so they never clip.
 */
internal fun computeAutoFlashTargetEv(
    brightBandFraction: Float?,
    p90Luma: Int?,
): Double {
    if (brightBandFraction == null || p90Luma == null) return 0.7
    if (p90Luma < 85) return 0.0
    val t = ((brightBandFraction - 0.20f) / (0.78f - 0.20f)).coerceIn(0f, 1f)
    return ((t * 0.85) * 10.0).roundToInt() / 10.0
}
