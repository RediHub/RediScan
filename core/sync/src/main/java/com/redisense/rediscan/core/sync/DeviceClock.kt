package com.redisense.rediscan.core.sync

import android.os.SystemClock

/**
 * Seam for [TrustedClock]'s two raw clock reads, so JVM tests can substitute
 * a fake without Robolectric. Two real implementations exist ([SystemDeviceClock]
 * prod, a fake in tests) — a real interface, not over-engineering.
 */
interface DeviceClock {
    /** Monotonic, counts through deep sleep, cannot be changed by the user — `SystemClock.elapsedRealtime()`. */
    fun elapsedRealtimeMillis(): Long

    /** Wall-clock time — `System.currentTimeMillis()`. */
    fun wallClockMillis(): Long
}

object SystemDeviceClock : DeviceClock {
    override fun elapsedRealtimeMillis(): Long = SystemClock.elapsedRealtime()
    override fun wallClockMillis(): Long = System.currentTimeMillis()
}
