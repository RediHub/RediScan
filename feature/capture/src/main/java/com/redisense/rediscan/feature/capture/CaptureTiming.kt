package com.redisense.rediscan.feature.capture

/** Elapsed-realtime timings; exposure start is absent when the sensor uses a different clock. */
internal data class CaptureTiming(
    val submittedAtMs: Long,
    val exposureStartedAtMs: Long?,
    val bufferReadyAtMs: Long,
    val precaptureTriggered: Boolean,
)

internal fun captureTiming(
    submittedAtMs: Long,
    bufferReadyAtMs: Long,
    sensorTimestampNs: Long?,
    realtimeSensorClock: Boolean,
    precaptureTriggered: Boolean,
): CaptureTiming {
    val exposureMs = sensorTimestampNs?.takeIf { realtimeSensorClock && it > 0L }
        ?.div(1_000_000L)?.takeIf { it in submittedAtMs..bufferReadyAtMs }
    return CaptureTiming(submittedAtMs, exposureMs, bufferReadyAtMs, precaptureTriggered)
}
