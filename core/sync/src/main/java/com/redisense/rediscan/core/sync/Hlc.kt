package com.redisense.rediscan.core.sync

/**
 * Hybrid Logical Clock — SPEC.md §8.1. `(millis, counter, dev)`, compared
 * left to right. `dev` is the final, arbitrary-but-consistent tiebreak: two
 * devices must pick the same winner on an exact tie or they diverge forever.
 */
data class Hlc(val millis: Long, val counter: Int, val dev: String) : Comparable<Hlc> {
    override fun compareTo(other: Hlc): Int {
        millis.compareTo(other.millis).let { if (it != 0) return it }
        counter.compareTo(other.counter).let { if (it != 0) return it }
        return dev.compareTo(other.dev)
    }

    /**
     * Canonical string form — zero-padded so plain lexicographic string
     * sort matches semantic Hlc order (needed since every `hlc*` DB column
     * and the `Op.hlc` JSON field store this as a bare String). `|`, not
     * `-`, since `dev` is a UUID and already contains hyphens.
     */
    override fun toString(): String = "%013d|%06d|%s".format(millis, counter, dev)

    companion object {
        fun parse(s: String): Hlc {
            val (m, c, d) = s.split("|", limit = 3)
            return Hlc(m.toLong(), c.toInt(), d)
        }
    }
}
