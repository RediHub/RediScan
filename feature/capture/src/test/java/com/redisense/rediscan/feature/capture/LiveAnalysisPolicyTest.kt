package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LiveAnalysisPolicyTest {
    @Test fun firstFrameStartsImmediately() {
        assertTrue(LiveAnalysisScheduler().tryStart(0L))
    }

    @Test fun fastAnalysisEnforcesMinimumStartInterval() {
        val scheduler = LiveAnalysisScheduler()
        assertTrue(scheduler.tryStart(1_000L))
        scheduler.finish(2_000L)

        assertFalse(scheduler.tryStart(1_000L + LIVE_ANALYSIS_MIN_INTERVAL_NS - 1L))
        assertTrue(scheduler.tryStart(1_000L + LIVE_ANALYSIS_MIN_INTERVAL_NS))
    }

    @Test fun slowAnalysisUsesBoundedCooldownAfterFinishing() {
        val scheduler = LiveAnalysisScheduler()
        val start = 10L
        val duration = LIVE_ANALYSIS_SLOW_THRESHOLD_NS
        val finish = start + duration
        scheduler.tryStart(start)
        scheduler.finish(finish)

        assertFalse(scheduler.tryStart(finish + LIVE_ANALYSIS_MAX_COOLDOWN_NS - 1L))
        assertTrue(scheduler.tryStart(finish + LIVE_ANALYSIS_MAX_COOLDOWN_NS))
    }

    @Test fun slowGpuAnalysisUsesAdaptiveHalfDurationCooldownUpToCap() {
        val midSlow = LiveAnalysisScheduler()
        midSlow.tryStart(0L)
        midSlow.finish(200_000_000L)
        assertFalse(midSlow.tryStart(200_000_000L + 100_000_000L - 1L))
        assertTrue(midSlow.tryStart(200_000_000L + 100_000_000L))

        val verySlow = LiveAnalysisScheduler()
        verySlow.tryStart(0L)
        verySlow.finish(500_000_000L)
        assertFalse(verySlow.tryStart(500_000_000L + LIVE_ANALYSIS_SLOW_MAX_COOLDOWN_NS - 1L))
        assertTrue(verySlow.tryStart(500_000_000L + LIVE_ANALYSIS_SLOW_MAX_COOLDOWN_NS))
    }

    @Test fun inFlightAnalysisRejectsAnotherStart() {
        val scheduler = LiveAnalysisScheduler()
        assertTrue(scheduler.tryStart(0L))
        assertFalse(scheduler.tryStart(LIVE_ANALYSIS_MIN_INTERVAL_NS * 5L))
    }

    @Test fun eachSchedulerHasIndependentAdmissionState() {
        val first = LiveAnalysisScheduler()
        val second = LiveAnalysisScheduler()
        assertTrue(first.tryStart(0L))
        assertFalse(first.tryStart(1L))
        assertTrue(second.tryStart(1L))
    }

    @Test fun longIdleAllowsOneStartWithoutCatchUpState() {
        val scheduler = LiveAnalysisScheduler()
        assertTrue(scheduler.tryStart(0L))
        scheduler.finish(1L)
        assertTrue(scheduler.tryStart(10_000_000_000L))
        assertFalse(scheduler.tryStart(10_000_000_001L))
    }

    @Test fun negativeDurationUsesConservativeMinimumInterval() {
        val scheduler = LiveAnalysisScheduler()
        assertTrue(scheduler.tryStart(100L))
        scheduler.finish(50L)
        assertFalse(scheduler.tryStart(100L + LIVE_ANALYSIS_MIN_INTERVAL_NS - 1L))
        assertTrue(scheduler.tryStart(100L + LIVE_ANALYSIS_MIN_INTERVAL_NS))
    }

    @Test fun liveAnalysisRequiresCurrentStartedSessionWithoutCapture() {
        for (current in listOf(false, true)) {
            for (started in listOf(false, true)) {
                for (capturing in listOf(false, true)) {
                    assertEquals(
                        current && started && !capturing,
                        isLiveAnalysisAllowed(current, started, capturing),
                    )
                }
            }
        }
    }

    @Test fun detectionFreshnessIncludesBothAgeBoundaries() {
        assertTrue(isLiveDetectionFresh(1_000L, 1_000L))
        assertTrue(isLiveDetectionFresh(1_000L, 1_000L + LIVE_DETECTION_MAX_AGE_MS))
    }

    @Test fun detectionFreshnessRejectsStaleAndFutureResults() {
        assertFalse(isLiveDetectionFresh(1_000L, 1_001L + LIVE_DETECTION_MAX_AGE_MS))
        assertFalse(isLiveDetectionFresh(1_001L, 1_000L))
    }

    @Test fun blockedFrameClosesOnceWithoutReadingClockOrAnalyzing() {
        var clockCalls = 0
        var analyzeCalls = 0
        var closes = 0

        analyzeLiveFrame(LiveAnalysisScheduler(), { clockCalls++; 0L }, { false }, { closes++ }) {
            analyzeCalls++
        }

        assertEquals(0, clockCalls)
        assertEquals(0, analyzeCalls)
        assertEquals(1, closes)
    }

    @Test fun throttledFrameClosesOnceWithoutAnalyzing() {
        val scheduler = LiveAnalysisScheduler()
        assertTrue(scheduler.tryStart(0L))
        scheduler.finish(1L)
        var analyzeCalls = 0
        var closes = 0

        analyzeLiveFrame(scheduler, { LIVE_ANALYSIS_MIN_INTERVAL_NS - 1L }, { true }, { closes++ }) {
            analyzeCalls++
        }

        assertEquals(0, analyzeCalls)
        assertEquals(1, closes)
    }

    @Test fun successfulFrameClosesOnceAndMeasuresAnalysisCost() {
        val scheduler = LiveAnalysisScheduler()
        val clockReadings = ArrayDeque(listOf(100L, 100_000_100L))
        var analyzedAt = -1L
        var closes = 0

        analyzeLiveFrame(scheduler, { clockReadings.removeFirst() }, { true }, { closes++ }) {
            analyzedAt = it
        }

        assertEquals(100L, analyzedAt)
        assertEquals(1, closes)
        assertFalse(scheduler.tryStart(100_000_100L + LIVE_ANALYSIS_MAX_COOLDOWN_NS - 1L))
        assertTrue(scheduler.tryStart(100_000_100L + LIVE_ANALYSIS_MAX_COOLDOWN_NS))
    }

    @Test fun exceptionClosesOnceMeasuresCostAndReleasesScheduler() {
        val scheduler = LiveAnalysisScheduler()
        val clockReadings = ArrayDeque(listOf(100L, 100_000_100L))
        var closes = 0

        try {
            analyzeLiveFrame(scheduler, { clockReadings.removeFirst() }, { true }, { closes++ }) {
                throw IllegalStateException("analysis failed")
            }
            fail("Analysis failure must propagate")
        } catch (e: IllegalStateException) {
            assertEquals("analysis failed", e.message)
        }

        assertEquals(1, closes)
        assertFalse(scheduler.tryStart(100_000_100L + LIVE_ANALYSIS_MAX_COOLDOWN_NS - 1L))
        assertTrue(scheduler.tryStart(100_000_100L + LIVE_ANALYSIS_MAX_COOLDOWN_NS))
    }

    @Test fun earlyReturnClosesOnceAndReleasesScheduler() {
        val scheduler = LiveAnalysisScheduler()
        val clockReadings = ArrayDeque(listOf(100L, 100_000_100L))
        var closes = 0

        run {
            analyzeLiveFrame(scheduler, { clockReadings.removeFirst() }, { true }, { closes++ }) {
                return@run
            }
        }

        assertEquals(1, closes)
        assertFalse(scheduler.tryStart(100_000_100L + LIVE_ANALYSIS_MAX_COOLDOWN_NS - 1L))
        assertTrue(scheduler.tryStart(100_000_100L + LIVE_ANALYSIS_MAX_COOLDOWN_NS))
    }
}
