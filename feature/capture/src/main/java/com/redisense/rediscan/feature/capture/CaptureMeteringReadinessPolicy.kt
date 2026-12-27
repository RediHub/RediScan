package com.redisense.rediscan.feature.capture

/** Pure guard for reusing a recent, completed auto-exposure result before capture. */
internal fun canSkipAutoPrecapture(
    sample: ExposureSample?,
    sensorElapsedMs: Long?,
    nowMs: Long,
    meteringReady: Boolean,
): Boolean {
    if (!meteringReady || sample == null || nowMs < 0L) return false
    if (sample.frame < 0L || sample.ae != AE_STATE_CONVERGED) return false
    if (sample.exposureNs?.let { it > 0L } != true || sample.sensitivity?.let { it > 0 } != true) return false
    if (sample.af?.let { it in ACCEPTED_AF_STATES } != true ||
        sample.flash?.let { it in ACCEPTED_FLASH_STATES } != true) return false
    val sensorTime = sensorElapsedMs ?: return false
    if (sensorTime < 0L) return false
    val ageMs = nowMs - sensorTime
    return ageMs in 0L..MAX_SENSOR_SAMPLE_AGE_MS
}

// Camera2 CONTROL_AE_STATE / CONTROL_AF_STATE / FLASH_STATE values, kept here
// as integers so this policy remains JVM-pure and Android-free.
private const val AE_STATE_CONVERGED = 2
private const val MAX_SENSOR_SAMPLE_AGE_MS = 150L
private val ACCEPTED_AF_STATES = setOf(0, 2, 4) // INACTIVE, PASSIVE_FOCUSED, FOCUSED_LOCKED
private val ACCEPTED_FLASH_STATES = setOf(0, 2) // UNAVAILABLE, READY
