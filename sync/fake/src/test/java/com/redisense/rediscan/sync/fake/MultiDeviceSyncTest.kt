package com.redisense.rediscan.sync.fake

import com.redisense.rediscan.core.sync.DeviceClock
import com.redisense.rediscan.core.sync.EntityType
import com.redisense.rediscan.core.sync.Hlc
import com.redisense.rediscan.core.sync.HlcClock
import com.redisense.rediscan.core.sync.Materializer
import com.redisense.rediscan.core.sync.Op
import com.redisense.rediscan.core.sync.TrustedClock
import com.redisense.rediscan.core.sync.decodeJsonl
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SPEC.md §15 checklist items that need a real (fake) transport, not just
 * pure in-memory op lists — routed through [FakeProvider]/[DeviceOpLog].
 */
class MultiDeviceSyncTest {

    private class ControllableDeviceClock(var millis: Long) : DeviceClock {
        override fun elapsedRealtimeMillis(): Long = millis
        override fun wallClockMillis(): Long = millis
    }

    @Test
    fun newDeviceSeedsHlcFromReplayedHistory() = runBlocking {
        val provider = FakeProvider()

        // Device A already has synced history: 5 ops, uploaded as one segment.
        val clockA = ControllableDeviceClock(1_000_000L)
        val hlcA = HlcClock("dev-A", TrustedClock(clockA))
        val logA = DeviceOpLog()
        repeat(5) { i ->
            clockA.millis += 100
            logA.append(Op.Upsert(EntityType.folder, "f$i", hlcA.local().toString(), "dev-A", mapOf("name" to JsonPrimitive("F$i"))))
        }
        provider.putSegment("dev-A", seq = 1, jsonl = logA.flush().toByteArray())

        // New device C, clock starts far BEHIND A's history. SPEC §11's
        // actual new-device flow: listPeers() + listSegments(afterSeq=0)
        // for full replay, not pollChanges (that's for ongoing deltas only).
        val clockC = ControllableDeviceClock(1L)
        val hlcC = HlcClock("dev-C", TrustedClock(clockC))

        val allOps = provider.listPeers()
            .flatMap { peerId -> provider.listSegments(peerId, afterSeq = 0) }
            .flatMap { ref -> decodeJsonl(String(provider.getSegment(ref))) }
        allOps.forEach { op -> hlcC.observe(Hlc.parse(op.hlc)) }

        val nextLocal = hlcC.local()
        assertTrue(allOps.all { Hlc.parse(it.hlc) < nextLocal })
    }

    @Test
    fun fastClockDevice_doesNotWinEveryConflict() {
        // Device F's clock is 3h fast — its first edit gets an inflated Hlc
        // and wins a conflict against A's normally-timed edit, in isolation.
        val threeHoursMs = 3L * 60 * 60 * 1000
        val clockF = ControllableDeviceClock(1_000_000L + threeHoursMs)
        val hlcF = HlcClock("dev-F", TrustedClock(clockF))
        val fastEdit = hlcF.local()

        val clockA = ControllableDeviceClock(1_000_100L) // normal clock, slightly after F's real-world moment
        val hlcA = HlcClock("dev-A", TrustedClock(clockA))
        val normalEdit = hlcA.local()
        assertTrue("sanity: F's skewed clock trivially wins the first isolated conflict", fastEdit > normalEdit)

        // A syncs: observes F's op. HLC's observe() drags A's clock forward —
        // this is the mechanism that stops F from winning FOREVER (SPEC §8.1).
        hlcA.observe(fastEdit)
        val aEditAfterObserving = hlcA.local()

        assertTrue(
            "A's clock, once dragged forward by observe(), can now outrank F's original edit — not permanently behind",
            aEditAfterObserving > fastEdit,
        )
    }

    @Test
    fun duplicateSegmentUpload_idempotent_blindRetryDoesNotDoubleApply() = runBlocking {
        val clock = ControllableDeviceClock(1_000_000L)
        val hlc = HlcClock("dev-A", TrustedClock(clock))
        val log = DeviceOpLog()
        log.append(Op.Upsert(EntityType.folder, "f1", hlc.local().toString(), "dev-A", mapOf("name" to JsonPrimitive("Work"))))
        val segmentBytes = log.flush().toByteArray()

        // Simulate a blind retry after an ambiguous failure (caller doesn't
        // know if the first putSegment() landed) — a retry re-sends the SAME
        // seq; a real provider either overwrites (harmless, same bytes) or
        // this fake's own duplicate-name path takes over — either way the
        // content that actually reaches any device is identical.
        val provider = FakeProvider()
        provider.putSegment("dev-A", seq = 1, jsonl = segmentBytes)
        provider.putSegment("dev-A", seq = 1, jsonl = segmentBytes) // retry, same content

        val allOps = provider.listSegments("dev-A", afterSeq = 0)
            .flatMap { ref -> decodeJsonl(String(provider.getSegment(ref))) }

        // Materializing is idempotent regardless — duplicate identical ops
        // collapse to one state (Materializer's own per-field-max-hlc logic,
        // already proven by MaterializerTest.duplicateOpsInList_noDoubleApply).
        val fromRetried = Materializer.materialize(allOps)
        val fromSingle = Materializer.materialize(listOf(decodeJsonl(String(segmentBytes)).single()))
        assertEquals(fromSingle, fromRetried)
    }
}
