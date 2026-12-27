package com.redisense.rediscan.core.sync

/** Serializable shape of the calibration anchor — SPEC.md §7. */
data class TrustedClockAnchor(
    val trustedAtSync: Long,
    val elapsedAtSync: Long,
    val bootAnchor: Long,
)

/**
 * SPEC.md §7 "The trusted clock" — calibrates against the `Date` header of
 * every drive HTTP response instead of NTP (blocked on many networks).
 * Anchored to [DeviceClock.elapsedRealtimeMillis], which is monotonic and
 * survives deep sleep/offline weeks; a reboot resets `elapsedRealtime` to 0,
 * detected by [now] and invalidating the anchor.
 *
 * This batch: the class exists and is fully unit-testable via a fake
 * [DeviceClock]. Nothing calls [observe] in production yet — no network
 * (Phase 2 scope) — so [now] always falls back to [DeviceClock.wallClockMillis]
 * until Phase 3's real HTTP responses start calling it.
 *
 * [persist]/[load] are plain lambdas, not a second interface: only one real
 * implementation of persistence exists this batch (a test double holding a
 * `var`). A Room-backed pair is Phase 3's job once `:core:data` depends on
 * `:core:sync` — swapping lambdas at the call site needs no new file.
 */
class TrustedClock(
    private val deviceClock: DeviceClock,
    private val persist: (TrustedClockAnchor) -> Unit = {},
    private val load: () -> TrustedClockAnchor? = { null },
) {
    private var anchor: TrustedClockAnchor? = load()

    /** Call on every drive HTTP response. */
    fun observe(dateHeaderMillis: Long, rttMillis: Long) {
        val elapsed = deviceClock.elapsedRealtimeMillis()
        val a = TrustedClockAnchor(
            trustedAtSync = dateHeaderMillis + rttMillis / 2, // half round-trip correction
            elapsedAtSync = elapsed,
            bootAnchor = deviceClock.wallClockMillis() - elapsed,
        )
        anchor = a
        persist(a)
    }

    fun now(): Long {
        val a = anchor ?: return deviceClock.wallClockMillis()
        val currentBootAnchor = deviceClock.wallClockMillis() - deviceClock.elapsedRealtimeMillis()
        if (kotlin.math.abs(currentBootAnchor - a.bootAnchor) > REBOOT_THRESHOLD_MS) {
            // Reboot happened (elapsedRealtime reset) — invalidate, fall back
            // until the next drive call re-seeds this (takes seconds).
            anchor = null
            return deviceClock.wallClockMillis()
        }
        return a.trustedAtSync + (deviceClock.elapsedRealtimeMillis() - a.elapsedAtSync)
    }

    private companion object {
        const val REBOOT_THRESHOLD_MS = 10_000L
    }
}
