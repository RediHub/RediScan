package com.redisense.rediscan.feature.capture

/** Public Camera2 values: FAST=1, HIGH_QUALITY=2. Never request an unadvertised mode. */
internal fun chooseLensCorrection(api: Int, requestKeyAvailable: Boolean, modes: IntArray?): Int? {
    if (api < 28 || !requestKeyAvailable || modes == null) return null
    // FAST avoids adding a capture-rate penalty. Some cameras only advertise HQ.
    return when {
        1 in modes -> 1
        2 in modes -> 2
        else -> null
    }
}
