package com.redisense.rediscan.feature.capture

internal const val LIVE_ANALYSIS_MIN_INTERVAL_NS = 66_000_000L
internal const val LIVE_ANALYSIS_MAX_COOLDOWN_NS = 20_000_000L
internal const val LIVE_ANALYSIS_SLOW_THRESHOLD_NS = 120_000_000L
internal const val LIVE_ANALYSIS_SLOW_MAX_COOLDOWN_NS = 180_000_000L
internal const val LIVE_DETECTION_MAX_AGE_MS = 1_500L

/**
 * Analyzer-thread-only admission control. Bounds live GPU analysis to ~15 Hz max with a short
 * 20 ms GPU breather so the UI compositor and camera preview stay smooth while mid-range GPUs
 * sustain ~6.5-10 FPS and flagships reach ~12-15 FPS.
 * Skipped frames must be closed immediately rather than queued or delayed.
 */
internal class LiveAnalysisScheduler {
    private var startedAtNs: Long? = null
    private var nextStartAtNs = 0L

    fun tryStart(nowNs: Long): Boolean {
        if (startedAtNs != null || nowNs < nextStartAtNs) return false
        startedAtNs = nowNs
        return true
    }

    fun finish(nowNs: Long) {
        val start = checkNotNull(startedAtNs)
        val duration = (nowNs - start).coerceAtLeast(0L)
        val cooldown = if (duration > LIVE_ANALYSIS_SLOW_THRESHOLD_NS) {
            minOf(duration / 2L, LIVE_ANALYSIS_SLOW_MAX_COOLDOWN_NS)
        } else {
            minOf(duration, LIVE_ANALYSIS_MAX_COOLDOWN_NS)
        }
        nextStartAtNs = maxOf(start + LIVE_ANALYSIS_MIN_INTERVAL_NS, nowNs + cooldown)
        startedAtNs = null
    }
}

internal fun isLiveAnalysisAllowed(currentSession: Boolean, lifecycleStarted: Boolean, captureInProgress: Boolean): Boolean =
    currentSession && lifecycleStarted && !captureInProgress

internal fun isLiveDetectionFresh(analyzedAtElapsedMs: Long, nowElapsedMs: Long): Boolean =
    nowElapsedMs - analyzedAtElapsedMs in 0..LIVE_DETECTION_MAX_AGE_MS

/** Keep closure and admission ordering testable without an Android ImageProxy. */
internal inline fun analyzeLiveFrame(
    scheduler: LiveAnalysisScheduler,
    nowNs: () -> Long,
    canAnalyze: () -> Boolean,
    close: () -> Unit,
    analyze: (Long) -> Unit,
) {
    try {
        if (!canAnalyze()) return
        val startedAt = nowNs()
        if (!scheduler.tryStart(startedAt)) return
        try {
            analyze(startedAt)
        } finally {
            scheduler.finish(nowNs())
        }
    } finally {
        close()
    }
}
