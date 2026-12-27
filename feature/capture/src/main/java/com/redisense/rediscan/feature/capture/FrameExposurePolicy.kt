package com.redisense.rediscan.feature.capture

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal data class CaptureFrameMetadata(
    val timestampNs: Long,
    val exposureNs: Long?,
    val sensitivity: Int?,
    val frameDurationNs: Long?,
    val physicalCameraId: String? = null,
    val focalLength: Float? = null,
)

internal data class FrameExposureCapabilities(
    val manualSensor: Boolean,
    val aeLock: Boolean,
    val awbLock: Boolean,
    val minExposureNs: Long,
    val maxExposureNs: Long,
    val minSensitivity: Int,
    val maxSensitivity: Int,
    val maxFrameDurationNs: Long,
    val compensationMin: Int,
    val compensationMax: Int,
    val compensationStep: Double,
)

internal data class FrameExposureControl(
    val manualExposureNs: Long? = null,
    val sensitivity: Int? = null,
    val frameDurationNs: Long? = null,
    val compensation: Int = 0,
    val lockAe: Boolean = false,
    val lockAwb: Boolean = false,
)

internal enum class FrameExposureMethod { MANUAL, COMPENSATION, SAME_EXPOSURE }

internal data class FrameExposurePlan(
    val method: FrameExposureMethod,
    val extras: List<FrameExposureControl>,
    val reason: String? = null,
    /** Index of the first extra whose measured result must confirm a real HDR bracket. */
    val hdrExtraStartIndex: Int? = null,
)

/** Plan controls for extra stills; [frameCount] includes the already-captured base frame. */
internal fun planFrameExposures(
    hdr: Boolean,
    frameCount: Int,
    base: CaptureFrameMetadata,
    capabilities: FrameExposureCapabilities,
    fusion: Boolean = !hdr,
): FrameExposurePlan {
    val maximumFrames = if (hdr && fusion) MAX_FUSION_HDR_FRAMES else MAX_SINGLE_MODE_FRAMES
    val extraCount = frameCount.coerceIn(1, maximumFrames) - 1
    if (extraCount == 0) return FrameExposurePlan(FrameExposureMethod.SAME_EXPOSURE, emptyList())
    if (!hdr && !fusion) return FrameExposurePlan(FrameExposureMethod.SAME_EXPOSURE, emptyList())

    val baseline = manualBaseline(base, capabilities)
    val sameExposure = baseline ?: sameExposureControl(capabilities)
    val repeatedCount = when {
        !fusion -> 0
        hdr -> minOf(1, extraCount)
        else -> extraCount
    }
    val extras = MutableList(repeatedCount) { sameExposure }
    val fusionReason = if (fusion && baseline == null) sameExposureReason(capabilities, "Manual exposure is unavailable.") else null
    val baseMethod = if (baseline != null) FrameExposureMethod.MANUAL else FrameExposureMethod.SAME_EXPOSURE

    if (!hdr) return FrameExposurePlan(baseMethod, extras + List(extraCount - repeatedCount) { sameExposure }, fusionReason)

    val hdrExtraCount = extraCount - repeatedCount
    if (hdrExtraCount == 0) return FrameExposurePlan(baseMethod, extras, fusionReason)
    val stops = if (hdrExtraCount == 1) listOf(-1.0) else listOf(-1.0, 1.0)
    val manualBracket = manualBracket(base, capabilities, stops)
    if (manualBracket != null) {
        return FrameExposurePlan(
            FrameExposureMethod.MANUAL,
            extras + manualBracket,
            fusionReason,
            hdrExtraStartIndex = repeatedCount,
        )
    }

    val compensated = compensationBracket(capabilities, stops)
    if (compensated != null) {
        return FrameExposurePlan(
            FrameExposureMethod.COMPENSATION,
            extras + compensated,
            listOfNotNull(fusionReason, "Manual exposure cannot provide the requested bracket; using AE compensation.").joinToString(" "),
            hdrExtraStartIndex = repeatedCount,
        )
    }

    val fallback = if (fusion) List(hdrExtraCount) { sameExposure } else List(extraCount) { sameExposureControl(capabilities) }
    return FrameExposurePlan(
        FrameExposureMethod.SAME_EXPOSURE,
        if (fusion) extras + fallback else fallback,
        listOfNotNull(
            fusionReason,
            sameExposureReason(capabilities, "Manual exposure and AE compensation cannot provide a half-stop bracket."),
        ).joinToString(" "),
    )
}

/** Reject frames that do not belong to the same lens/exposure stack. */
internal fun compatibleFusionFrame(
    base: CaptureFrameMetadata,
    candidate: CaptureFrameMetadata,
    hdr: Boolean,
): Boolean {
    if (base.timestampNs <= 0L || candidate.timestampNs <= 0L || base.timestampNs == candidate.timestampNs) return false
    if (base.physicalCameraId != null && candidate.physicalCameraId != null &&
        base.physicalCameraId != candidate.physicalCameraId
    ) return false

    val baseFocal = base.focalLength?.takeIf { it.isFinite() && it > 0f }
    val candidateFocal = candidate.focalLength?.takeIf { it.isFinite() && it > 0f }
    if (baseFocal != null && candidateFocal != null &&
        abs(candidateFocal - baseFocal) / baseFocal > MAX_FOCAL_CHANGE
    ) return false

    val baseEffective = effectiveExposure(base) ?: return true
    val candidateEffective = effectiveExposure(candidate) ?: return true
    val ratio = candidateEffective / baseEffective
    return if (hdr) {
        ratio in MIN_HDR_EXPOSURE_RATIO..MAX_HDR_EXPOSURE_RATIO
    } else {
        ratio in MIN_FUSION_EXPOSURE_RATIO..MAX_FUSION_EXPOSURE_RATIO
    }
}

/** Confirms the sensor actually delivered an HDR bracket with at least half a stop of separation. */
internal fun confirmedHdrBracket(base: CaptureFrameMetadata, candidate: CaptureFrameMetadata): Boolean {
    val baseEffective = effectiveExposure(base) ?: return false
    val candidateEffective = effectiveExposure(candidate) ?: return false
    if (!baseEffective.isFinite() || !candidateEffective.isFinite()) return false
    if (!compatibleFusionFrame(base, candidate, hdr = true)) return false

    val ratio = candidateEffective / baseEffective
    if (!ratio.isFinite() || ratio !in MIN_HDR_EXPOSURE_RATIO..MAX_HDR_EXPOSURE_RATIO) return false
    return ratio <= MIN_HALF_STOP_RATIO + HDR_BRACKET_EPSILON ||
        ratio >= MAX_HALF_STOP_RATIO - HDR_BRACKET_EPSILON
}

private fun manualBaseline(
    base: CaptureFrameMetadata,
    capabilities: FrameExposureCapabilities,
): FrameExposureControl? {
    val exposure = base.exposureNs ?: return null
    val sensitivity = base.sensitivity ?: return null
    if (!validManualBase(base, capabilities)) return null
    val frameDuration = maxOf(exposure, base.frameDurationNs ?: exposure)
    if (frameDuration > capabilities.maxFrameDurationNs) return null
    return FrameExposureControl(
        manualExposureNs = exposure,
        sensitivity = sensitivity,
        frameDurationNs = frameDuration,
        lockAwb = capabilities.awbLock,
    )
}

private fun manualBracket(
    base: CaptureFrameMetadata,
    capabilities: FrameExposureCapabilities,
    stops: List<Double>,
): List<FrameExposureControl>? {
    val baseExposure = base.exposureNs ?: return null
    val sensitivity = base.sensitivity ?: return null
    if (!validManualBase(base, capabilities)) return null

    return stops.map { stop ->
        val targetDouble = baseExposure.toDouble() * 2.0.pow(stop)
        if (!targetDouble.isFinite() || targetDouble < 1.0 || targetDouble > Long.MAX_VALUE.toDouble()) return null
        val targetExposure = targetDouble.roundToLong()
        if (targetExposure !in capabilities.minExposureNs..capabilities.maxExposureNs ||
            targetExposure > capabilities.maxFrameDurationNs
        ) return null

        val frameDuration = maxOf(targetExposure, base.frameDurationNs ?: targetExposure)
        if (frameDuration > capabilities.maxFrameDurationNs) return null

        // Rounding at very short shutter times must not erase the intended bracket.
        val actualStops = ln(targetExposure.toDouble() / baseExposure.toDouble()) / LN_TWO
        if (abs(actualStops) + EXPOSURE_EPSILON < MIN_BRACKET_STOPS) return null

        FrameExposureControl(
            manualExposureNs = targetExposure,
            sensitivity = sensitivity,
            frameDurationNs = frameDuration,
            lockAwb = capabilities.awbLock,
        )
    }
}

private fun validManualBase(base: CaptureFrameMetadata, capabilities: FrameExposureCapabilities): Boolean {
    if (!capabilities.manualSensor ||
        capabilities.minExposureNs <= 0L || capabilities.maxExposureNs < capabilities.minExposureNs ||
        capabilities.minSensitivity <= 0 || capabilities.maxSensitivity < capabilities.minSensitivity ||
        capabilities.maxFrameDurationNs <= 0L
    ) return false
    val exposure = base.exposureNs ?: return false
    val sensitivity = base.sensitivity ?: return false
    if (exposure !in capabilities.minExposureNs..capabilities.maxExposureNs ||
        exposure > capabilities.maxFrameDurationNs ||
        sensitivity !in capabilities.minSensitivity..capabilities.maxSensitivity
    ) return false
    val frameDuration = base.frameDurationNs
    return frameDuration == null || (frameDuration > 0L && frameDuration <= capabilities.maxFrameDurationNs)
}

private fun compensationBracket(
    capabilities: FrameExposureCapabilities,
    stops: List<Double>,
): List<FrameExposureControl>? {
    val step = capabilities.compensationStep
    if (!step.isFinite() || step <= 0.0 || capabilities.compensationMax < capabilities.compensationMin) return null
    val minMagnitudeDouble = kotlin.math.ceil(MIN_BRACKET_STOPS / step)
    if (!minMagnitudeDouble.isFinite() || minMagnitudeDouble > Int.MAX_VALUE) return null
    val minMagnitudeIndex = minMagnitudeDouble.toInt().coerceAtLeast(1)

    return stops.map { stop ->
        val requestedIndex = (stop / step).roundToInt()
        val index = if (stop < 0.0) {
            val lastDarkIndex = minOf(capabilities.compensationMax, -minMagnitudeIndex)
            if (capabilities.compensationMin > lastDarkIndex) return null
            requestedIndex.coerceIn(capabilities.compensationMin, lastDarkIndex)
        } else {
            val firstBrightIndex = maxOf(capabilities.compensationMin, minMagnitudeIndex)
            if (firstBrightIndex > capabilities.compensationMax) return null
            requestedIndex.coerceIn(firstBrightIndex, capabilities.compensationMax)
        }
        val actualStops = index * step
        if (!actualStops.isFinite()) return null
        val correctlyBracketed = if (stop < 0.0) actualStops <= -MIN_BRACKET_STOPS else actualStops >= MIN_BRACKET_STOPS
        if (!correctlyBracketed) return null
        FrameExposureControl(compensation = index, lockAwb = capabilities.awbLock)
    }
}

private fun sameExposureControl(capabilities: FrameExposureCapabilities) = FrameExposureControl(
    lockAe = capabilities.aeLock,
    lockAwb = capabilities.awbLock,
)

private fun sameExposureReason(capabilities: FrameExposureCapabilities, reason: String): String = when {
    !capabilities.aeLock && !capabilities.awbLock -> "$reason AE/AWB locks are unavailable; exposure may vary."
    !capabilities.aeLock -> "$reason AE lock is unavailable; exposure may vary."
    !capabilities.awbLock -> "$reason AWB lock is unavailable; color may vary."
    else -> "$reason Using supported AE/AWB locks."
}

private fun effectiveExposure(metadata: CaptureFrameMetadata): Double? {
    val exposure = metadata.exposureNs?.takeIf { it > 0L } ?: return null
    val sensitivity = metadata.sensitivity?.takeIf { it > 0 } ?: return null
    return exposure.toDouble() * sensitivity
}

private const val MAX_SINGLE_MODE_FRAMES = 3
private const val MAX_FUSION_HDR_FRAMES = 4
private const val MIN_BRACKET_STOPS = 0.5
private const val EXPOSURE_EPSILON = 1e-9
private const val LN_TWO = 0.6931471805599453
private const val MAX_FOCAL_CHANGE = 0.05f
private const val MIN_FUSION_EXPOSURE_RATIO = 0.75
private const val MAX_FUSION_EXPOSURE_RATIO = 1.25
private const val MIN_HDR_EXPOSURE_RATIO = 0.25
private const val MAX_HDR_EXPOSURE_RATIO = 4.0
private const val MIN_HALF_STOP_RATIO = 0.7071067811865476
private const val MAX_HALF_STOP_RATIO = 1.4142135623730951
private const val HDR_BRACKET_EPSILON = 1e-6
