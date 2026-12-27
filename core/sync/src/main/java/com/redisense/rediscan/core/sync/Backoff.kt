package com.redisense.rediscan.core.sync

import kotlin.random.Random

private const val BASE_DELAY_MILLIS = 1_000L
private const val MAX_DELAY_MILLIS = 5L * 60L * 1000L

/**
 * SPEC.md §10.4 — `min(2^n × 1s, 5min)` + full jitter. Full jitter (a
 * uniform draw over `[0, cap]`, not a small +/- wobble around the cap) is
 * the strongest decorrelation — matches SPEC's own stated reason for
 * jitter: "without it, two devices retry in lockstep and hammer the server
 * together." [retryAfterMillis] (from a `Retry-After` header) always wins
 * when present — the server is telling us exactly how long to wait.
 */
fun backoffDelayMillis(attempt: Int, retryAfterMillis: Long? = null, random: Random = Random.Default): Long {
    if (retryAfterMillis != null) return retryAfterMillis
    val cap = minOf(BASE_DELAY_MILLIS shl attempt.coerceIn(0, 32), MAX_DELAY_MILLIS)
    return random.nextLong(0L, cap + 1)
}
