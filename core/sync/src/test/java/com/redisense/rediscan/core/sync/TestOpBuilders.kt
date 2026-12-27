package com.redisense.rediscan.core.sync

import kotlin.random.Random
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

internal fun h(millis: Long, counter: Int = 0, dev: String = "dev") = Hlc(millis, counter, dev).toString()

internal fun upsert(entity: EntityType, id: String, hlc: String, dev: String = "dev", vararg fields: Pair<String, Any?>) =
    Op.Upsert(entity, id, hlc, dev, fields.associate { (k, v) -> k to jsonOf(v) })

internal fun delete(entity: EntityType, id: String, hlc: String, dev: String = "dev") = Op.Delete(entity, id, hlc, dev)

private fun jsonOf(v: Any?) = when (v) {
    null -> JsonNull
    is String -> JsonPrimitive(v)
    is Long -> JsonPrimitive(v)
    is Int -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    else -> error("unsupported test value $v")
}

/** Both clock reads return the same controllable value — reboot detection isn't exercised here, only monotonic Hlc generation. */
private class ControllableDeviceClock(var millis: Long) : DeviceClock {
    override fun elapsedRealtimeMillis(): Long = millis
    override fun wallClockMillis(): Long = millis
}

/**
 * Shared by [ReconcilerPropertyTest] (shuffle-invariance) and
 * [MaterializerSeedPropertyTest] (seed-equivalence) — same random op mix,
 * routed through real per-device [HlcClock]s so each device's own sequence
 * is strictly increasing, exactly like real usage (hand-rolled Hlc values
 * could accidentally tie, which a real HlcClock structurally cannot).
 */
internal fun generateRandomOps(rng: Random, count: Int): List<Op> {
    val devices = listOf("dev-A", "dev-B", "dev-C")
    val folderIds = (0 until 4).map { "folder-$it" }
    val docIds = (0 until 4).map { "doc-$it" }
    val pageIds = (0 until 6).map { "page-$it" }
    val ops = mutableListOf<Op>()

    val deviceClocks = devices.associateWith { ControllableDeviceClock(1_000_000L) }
    val hlcClocks = devices.associateWith { dev -> HlcClock(dev, TrustedClock(deviceClocks.getValue(dev))) }

    // Real blobHash values are content hashes (SHA-256-ish) — collisions across unrelated
    // edits are practically impossible. A small reused alphabet here ("v0".."v3") let two
    // genuinely-unrelated ops coincidentally share a blobHash string with different
    // prevBlobHash provenance, which made synthesizeConflictCopies's `firstOrNull` ancestor
    // walk pick whichever same-valued op happened to come first in list order — an ambiguity
    // that can never arise with real hashes. Globally-unique values per page-history entry
    // (with prevBlobHash always drawn from that SAME page's own real prior values) preserves
    // every branch/fork scenario this generator is meant to exercise, without the collision.
    var blobCounter = 0
    val pageBlobHistory = pageIds.associateWith { mutableListOf<String?>(null) }

    repeat(count) {
        val dev = devices.random(rng)
        deviceClocks.getValue(dev).millis += rng.nextLong(0, 5) // sometimes stays flat -> exercises the counter tiebreak
        val hlcStr = hlcClocks.getValue(dev).local().toString()

        when (rng.nextInt(6)) {
            0 -> ops += upsert(
                EntityType.folder, folderIds.random(rng), hlcStr, dev,
                "name" to "F-${rng.nextInt(3)}",
                "parentId" to (if (rng.nextBoolean()) null else folderIds.random(rng)),
            )
            1 -> ops += upsert(
                EntityType.document, docIds.random(rng), hlcStr, dev,
                "name" to "D-${rng.nextInt(3)}",
                "parentId" to (if (rng.nextBoolean()) null else folderIds.random(rng)),
                "rank" to "a${rng.nextInt(3)}",
            )
            2 -> {
                val id = pageIds.random(rng)
                val blobHash = "blob-${blobCounter++}"
                val history = pageBlobHistory.getValue(id)
                val prev = history.random(rng) // this page's own real prior value (or null) -> forks when reused
                ops += upsert(
                    EntityType.page, id, hlcStr, dev,
                    "docId" to docIds.random(rng), "rank" to "a${rng.nextInt(3)}",
                    "blobHash" to blobHash, "prevBlobHash" to prev,
                )
                history += blobHash
            }
            3 -> ops += delete(EntityType.folder, folderIds.random(rng), hlcStr, dev)
            4 -> ops += delete(EntityType.document, docIds.random(rng), hlcStr, dev)
            5 -> ops += delete(EntityType.page, pageIds.random(rng), hlcStr, dev)
        }
    }
    return ops
}
