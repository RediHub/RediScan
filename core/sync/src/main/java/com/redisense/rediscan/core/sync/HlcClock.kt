package com.redisense.rediscan.core.sync

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * SPEC.md §8.1 — generates and observes [Hlc] values for one device.
 * [observe] is the clever half: reading a remote op drags this device's
 * clock forward, so clocks pull each other into agreement with no server.
 */
class HlcClock(private val deviceId: String, private val trustedClock: TrustedClock) {
    var last: Hlc = Hlc(0, 0, deviceId)
        private set

    private var seeded = false
    private val seedMutex = Mutex()

    /**
     * Restores [last] from persisted state on first call — [last] otherwise
     * always starts at `Hlc(0,0,deviceId)`, which would make every local op
     * emitted after a process restart look older than ops this device
     * already published. Idempotent, safe to call from multiple entry
     * points (whichever runs first in the process wins).
     */
    suspend fun ensureSeeded(loadPersisted: suspend () -> Hlc?) {
        if (seeded) return
        seedMutex.withLock {
            if (seeded) return
            loadPersisted()?.let { persisted -> if (persisted > last) last = persisted }
            seeded = true
        }
    }

    /** Mints a fresh Hlc for a local write. */
    fun local(): Hlc {
        val now = trustedClock.now()
        last = if (now > last.millis) {
            Hlc(now, 0, deviceId)
        } else {
            val nextCounter = if (last.counter == Int.MAX_VALUE) Int.MAX_VALUE else last.counter + 1
            Hlc(last.millis, nextCounter, deviceId)
        }
        return last
    }

    /** Call when reading ANY remote op — advances this device's clock past it. */
    fun observe(remote: Hlc) {
        val now = trustedClock.now()
        val m = maxOf(now, last.millis, remote.millis)
        last = when (m) {
            last.millis, remote.millis -> {
                val maxCounter = maxOf(last.counter, remote.counter)
                val nextCounter = if (maxCounter == Int.MAX_VALUE) Int.MAX_VALUE else maxCounter + 1
                Hlc(m, nextCounter, deviceId)
            }
            else -> Hlc(m, 0, deviceId)
        }
    }
}

/**
 * SPEC.md §8.1 guard: an op whose Hlc is more than 1 hour ahead of trusted
 * local time is quarantined (one catastrophically-wrong clock would
 * otherwise poison ordering permanently). A standalone pure function, not a
 * [HlcClock] method — applied by the caller BEFORE ops reach the
 * Materializer, which stays a pure structural fold with no clock dependency.
 */
fun isPoisoned(opHlc: Hlc, trustedNowMillis: Long): Boolean =
    opHlc.millis > trustedNowMillis + 60L * 60L * 1000L
