package com.redisense.rediscan.core.sync

/**
 * SPEC.md §8 — "each sync run flushes [ops] as a brand new file (000002.jsonl)."
 * One op per line. Proves the segment *format* only — write-once-file
 * plumbing (AtomicWriter, SAF) is Phase 3's sync-loop job.
 */
fun encodeJsonl(ops: List<Op>): String =
    ops.joinToString("\n") { opJson.encodeToString(Op.serializer(), it) }

fun decodeJsonl(text: String): List<Op> =
    text.lineSequence()
        .filter { it.isNotBlank() }
        .map { opJson.decodeFromString(Op.serializer(), it) }
        .toList()
