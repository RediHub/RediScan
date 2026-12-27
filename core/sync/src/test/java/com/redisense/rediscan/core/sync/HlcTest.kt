package com.redisense.rediscan.core.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HlcTest {

    // ---- comparison ----

    @Test
    fun compareTo_ordersByMillisFirst() {
        assertTrue(Hlc(1, 99, "z") < Hlc(2, 0, "a"))
    }

    @Test
    fun compareTo_ordersByCounterWhenMillisEqual() {
        assertTrue(Hlc(5, 1, "z") < Hlc(5, 2, "a"))
    }

    @Test
    fun compareTo_ordersByDevWhenMillisAndCounterEqual() {
        assertTrue(Hlc(5, 1, "a") < Hlc(5, 1, "b"))
    }

    // ---- string round-trip ----

    @Test
    fun toString_parse_roundTrips() {
        val h = Hlc(1_700_000_000_123L, 42, "device-a")
        assertEquals(h, Hlc.parse(h.toString()))
    }

    @Test
    fun toString_lexicographicSortMatchesSemanticOrder() {
        val a = Hlc(1, 0, "z")
        val b = Hlc(2, 0, "a")
        val sortedByString = listOf(b.toString(), a.toString()).sorted()
        assertEquals(listOf(a.toString(), b.toString()), sortedByString)
    }

    // ---- HlcClock.local() ----

    @Test
    fun local_advancesMillisWhenTrustedTimeMoved() {
        val deviceClock = FakeDeviceClock(wallClockMillis = 1000L)
        val hlc = HlcClock("dev-a", TrustedClock(deviceClock))
        val first = hlc.local()
        deviceClock.wallClockMillis = 2000L
        val second = hlc.local()
        assertEquals(1000L, first.millis)
        assertEquals(2000L, second.millis)
        assertEquals(0, second.counter)
    }

    @Test
    fun local_bumpsCounterWhenTrustedTimeStandsStill_bursting30PagesSameMillis() {
        val deviceClock = FakeDeviceClock(wallClockMillis = 1000L)
        val hlc = HlcClock("dev-a", TrustedClock(deviceClock))
        val ops = (0 until 30).map { hlc.local() }
        assertTrue(ops.all { it.millis == 1000L })
        assertEquals((0 until 30).toList(), ops.map { it.counter })
    }

    // ---- HlcClock.observe() ----

    @Test
    fun observe_dragsClockForwardToRemote_whenRemoteIsAhead() {
        val deviceClock = FakeDeviceClock(wallClockMillis = 1000L)
        val hlc = HlcClock("dev-a", TrustedClock(deviceClock))
        hlc.local() // last = (1000, 0, dev-a)
        hlc.observe(Hlc(5000L, 3, "dev-b"))
        assertEquals(5000L, hlc.last.millis)
        assertEquals(4, hlc.last.counter) // max(0,3)+1
        assertEquals("dev-a", hlc.last.dev)

        val next = hlc.local() // still trusted time 1000 < 5000 -> counter bump, own dev
        assertEquals(5000L, next.millis)
        assertEquals(5, next.counter)
    }

    @Test
    fun observe_keepsOwnClock_whenLocalTrustedTimeIsAhead() {
        val deviceClock = FakeDeviceClock(wallClockMillis = 9000L)
        val hlc = HlcClock("dev-a", TrustedClock(deviceClock))
        hlc.observe(Hlc(1000L, 9, "dev-b")) // trusted now (9000) beats both -> fresh, counter 0
        assertEquals(9000L, hlc.last.millis)
        assertEquals(0, hlc.last.counter)
    }

    // ---- ensureSeeded ----

    @Test
    fun ensureSeeded_adoptsPersistedWhenAheadOfDefault() = runBlocking {
        val hlc = HlcClock("dev-a", TrustedClock(FakeDeviceClock(wallClockMillis = 1000L)))
        val persisted = Hlc(5_000_000L, 7, "dev-a")
        hlc.ensureSeeded { persisted }
        assertEquals(persisted, hlc.last)
    }

    @Test
    fun ensureSeeded_onlyRunsOnce() = runBlocking {
        val hlc = HlcClock("dev-a", TrustedClock(FakeDeviceClock(wallClockMillis = 1000L)))
        hlc.ensureSeeded { Hlc(5_000_000L, 7, "dev-a") }
        hlc.ensureSeeded { Hlc(9_000_000L, 1, "dev-a") } // ignored, already seeded
        assertEquals(5_000_000L, hlc.last.millis)
    }

    @Test
    fun ensureSeeded_ignoresPersistedWhenBehindCurrent() = runBlocking {
        val hlc = HlcClock("dev-a", TrustedClock(FakeDeviceClock(wallClockMillis = 1000L)))
        hlc.local() // last = (1000, 0, dev-a)
        hlc.ensureSeeded { Hlc(500L, 9, "dev-a") } // behind -> ignored
        assertEquals(1000L, hlc.last.millis)
    }

    // ---- isPoisoned guard ----

    @Test
    fun isPoisoned_falseWithinOneHour() {
        assertTrue(!isPoisoned(Hlc(1_000_000L, 0, "d"), trustedNowMillis = 1_000_000L))
    }

    @Test
    fun isPoisoned_trueMoreThanOneHourAhead() {
        val trustedNow = 1_000_000L
        val poisoned = Hlc(trustedNow + 60L * 60L * 1000L + 1L, 0, "d")
        assertTrue(isPoisoned(poisoned, trustedNow))
    }

    @Test
    fun observe_and_local_clampCounterAtIntMaxValue() {
        val deviceClock = FakeDeviceClock(wallClockMillis = 1000L)
        val hlc = HlcClock("dev-a", TrustedClock(deviceClock))
        hlc.observe(Hlc(5000L, Int.MAX_VALUE, "dev-b"))
        assertEquals(5000L, hlc.last.millis)
        assertEquals(Int.MAX_VALUE, hlc.last.counter)
        val next = hlc.local()
        assertEquals(5000L, next.millis)
        assertEquals(Int.MAX_VALUE, next.counter)
    }
}
