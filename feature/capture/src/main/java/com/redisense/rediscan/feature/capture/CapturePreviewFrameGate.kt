package com.redisense.rediscan.feature.capture

/** Keeps controlled HDR metering frames out of the live viewport until ordinary preview resumes. */
internal class CapturePreviewFrameGate {
    private val lock = Any()
    private var generation = 0L
    private var suppressed = false
    private var firstRestoredResultTimestampNs: Long? = null
    private var earliestDisplayTimestampNs: Long? = null
    private var restoreStartedAtMs: Long? = null
    private var sawRestoredResult = false

    val isSuppressed: Boolean get() = synchronized(lock) { suppressed }

    fun controlledExposureStarted(): Long = synchronized(lock) {
        generation += 1
        suppressed = true
        firstRestoredResultTimestampNs = null
        earliestDisplayTimestampNs = null
        restoreStartedAtMs = null
        sawRestoredResult = false
        generation
    }

    /** Hold rendering until AE settles, with a bounded fallback for incomplete device metadata. */
    fun previewRestored(controlGeneration: Long, sensorTimestampNs: Long?, aeState: Int?, nowMs: Long) = synchronized(lock) {
        if (controlGeneration != generation || !suppressed) return@synchronized
        if (!sawRestoredResult) {
            firstRestoredResultTimestampNs = sensorTimestampNs?.takeIf { it > 0L }
            restoreStartedAtMs = nowMs
            sawRestoredResult = true
        }
        if (previewRestoreReady(aeState)) {
            earliestDisplayTimestampNs = sensorTimestampNs?.takeIf { it > 0L }
            suppressed = false
        } else if (restoreStartedAtMs?.let { previewRestoreFallbackExpired(it, nowMs) } == true) {
            earliestDisplayTimestampNs = firstRestoredResultTimestampNs
            suppressed = false
        }
    }

    fun shouldDisplay(sensorTimestampNs: Long, nowMs: Long): Boolean = synchronized(lock) {
        if (suppressed && sawRestoredResult &&
            restoreStartedAtMs?.let { previewRestoreFallbackExpired(it, nowMs) } == true
        ) {
            earliestDisplayTimestampNs = firstRestoredResultTimestampNs
            suppressed = false
        }
        if (suppressed) return@synchronized false
        val floor = earliestDisplayTimestampNs ?: return@synchronized true
        sensorTimestampNs > 0L && sensorTimestampNs >= floor
    }
}

internal const val PREVIEW_RESTORE_FALLBACK_MS = 800L

internal fun previewRestoreReady(aeState: Int?): Boolean = when (aeState) {
    null, AE_STATE_INACTIVE, AE_STATE_CONVERGED, AE_STATE_LOCKED, AE_STATE_FLASH_REQUIRED -> true
    else -> false
}

internal fun previewRestoreFallbackExpired(startedAtMs: Long, nowMs: Long): Boolean =
    nowMs >= startedAtMs && nowMs - startedAtMs >= PREVIEW_RESTORE_FALLBACK_MS

private const val AE_STATE_INACTIVE = 0
private const val AE_STATE_CONVERGED = 2
private const val AE_STATE_LOCKED = 3
private const val AE_STATE_FLASH_REQUIRED = 4
