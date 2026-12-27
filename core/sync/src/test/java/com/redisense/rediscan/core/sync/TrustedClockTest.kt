package com.redisense.rediscan.core.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** Shared fake used across this module's tests — mutable wall/elapsed time, no reboot unless set explicitly. */
class FakeDeviceClock(
    var wallClockMillis: Long = 0L,
    var elapsedRealtimeMillis: Long = 0L,
) : DeviceClock {
    override fun elapsedRealtimeMillis(): Long = elapsedRealtimeMillis
    override fun wallClockMillis(): Long = wallClockMillis
}

class TrustedClockTest {

    @Test
    fun now_fallsBackToWallClock_beforeAnyObserve() {
        val device = FakeDeviceClock(wallClockMillis = 12345L)
        val clock = TrustedClock(device)
        assertEquals(12345L, clock.now())
    }

    @Test
    fun observe_calibratesAgainstDateHeader_withHalfRttCorrection() {
        val device = FakeDeviceClock(wallClockMillis = 0L, elapsedRealtimeMillis = 1000L)
        val clock = TrustedClock(device)
        clock.observe(dateHeaderMillis = 100_000L, rttMillis = 200L) // trustedAtSync = 100_000 + 100 = 100_100
        assertEquals(100_100L, clock.now()) // no elapsed time has passed yet
    }

    @Test
    fun now_advancesWithElapsedRealtime_afterObserve() {
        val device = FakeDeviceClock(wallClockMillis = 0L, elapsedRealtimeMillis = 1000L)
        val clock = TrustedClock(device)
        clock.observe(dateHeaderMillis = 100_000L, rttMillis = 0L) // trustedAtSync=100_000, elapsedAtSync=1000
        device.elapsedRealtimeMillis = 1500L // 500ms of real elapsed time passed, sleep or not
        assertEquals(100_500L, clock.now())
    }

    @Test
    fun now_survivesOfflineWeek_stillCorrectViaElapsedRealtime() {
        val device = FakeDeviceClock(wallClockMillis = 0L, elapsedRealtimeMillis = 1000L)
        val clock = TrustedClock(device)
        clock.observe(dateHeaderMillis = 100_000L, rttMillis = 0L)
        val oneWeekMs = 7L * 24 * 60 * 60 * 1000
        // Real time passing with no reboot advances BOTH clocks together —
        // bootAnchor (wallClock - elapsedRealtime) must stay constant.
        device.elapsedRealtimeMillis = 1000L + oneWeekMs
        device.wallClockMillis = oneWeekMs
        assertEquals(100_000L + oneWeekMs, clock.now())
    }

    @Test
    fun now_detectsReboot_invalidatesAnchor_fallsBackToWallClock() {
        val device = FakeDeviceClock(wallClockMillis = 0L, elapsedRealtimeMillis = 1000L)
        val clock = TrustedClock(device)
        clock.observe(dateHeaderMillis = 100_000L, rttMillis = 0L) // bootAnchor = 0 - 1000 = -1000

        // Reboot: elapsedRealtime resets to a small value, wallClock jumps to
        // a real epoch time — bootAnchor shifts by far more than 10s.
        device.elapsedRealtimeMillis = 50L
        device.wallClockMillis = 1_700_000_000_000L

        assertEquals(1_700_000_000_000L, clock.now()) // fell back, not a bogus calibrated value
    }

    @Test
    fun observe_reCalibratesAfterReboot_onNextDriveCall() {
        val device = FakeDeviceClock(wallClockMillis = 0L, elapsedRealtimeMillis = 1000L)
        val clock = TrustedClock(device)
        clock.observe(dateHeaderMillis = 100_000L, rttMillis = 0L)

        device.elapsedRealtimeMillis = 50L
        device.wallClockMillis = 1_700_000_000_000L
        clock.now() // triggers invalidation

        clock.observe(dateHeaderMillis = 1_700_000_005_000L, rttMillis = 0L)
        assertEquals(1_700_000_005_000L, clock.now())
    }

    @Test
    fun persistAndLoad_seedAnchorAcrossInstances() {
        var stored: TrustedClockAnchor? = null
        val device = FakeDeviceClock(wallClockMillis = 0L, elapsedRealtimeMillis = 1000L)
        val first = TrustedClock(device, persist = { stored = it }, load = { null })
        first.observe(dateHeaderMillis = 100_000L, rttMillis = 0L)

        val second = TrustedClock(device, persist = {}, load = { stored })
        assertEquals(first.now(), second.now())
    }
}
