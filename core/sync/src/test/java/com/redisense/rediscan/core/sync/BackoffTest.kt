package com.redisense.rediscan.core.sync

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackoffTest {

    @Test
    fun attempt0_capsAtBaseDelay() {
        val delay = backoffDelayMillis(0, random = Random(1))
        assertTrue(delay in 0..1_000L)
    }

    @Test
    fun attempt_growsExponentially_beforeCeiling() {
        val delay = backoffDelayMillis(3, random = Random(1)) // cap = 8s
        assertTrue(delay in 0..8_000L)
    }

    @Test
    fun largeAttempt_staysCappedAtFiveMinutes() {
        val delay = backoffDelayMillis(20, random = Random(1))
        assertTrue(delay in 0..(5L * 60 * 1000))
    }

    @Test
    fun jitter_neverNegative_neverExceedsCap() {
        repeat(200) { seed ->
            val delay = backoffDelayMillis(4, random = Random(seed.toLong())) // cap = 16s
            assertTrue(delay in 0..16_000L)
        }
    }

    @Test
    fun retryAfterMillis_shortCircuitsTheFormula() {
        assertEquals(42_000L, backoffDelayMillis(attempt = 10, retryAfterMillis = 42_000L, random = Random(1)))
    }
}
