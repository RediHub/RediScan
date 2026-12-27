package com.redisense.rediscan.core.sync

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * SPEC.md §15: "Property test it. Generate random op sequences, shuffle
 * them, apply in every order, assert every device converges to identical
 * state." No new test dependency — a hand-rolled seeded [Random] loop,
 * matching this project's ponytail discipline (no kotest/jqwik in the
 * catalog). `MaterializedState`'s `Map` fields compare order-independently
 * by Kotlin's own `Map.equals` contract, so no separate "normalize" step is
 * needed — direct `assertEquals` on two `MaterializedState`s already proves
 * convergence.
 */
class ReconcilerPropertyTest {

    @Test
    fun shuffleInvariance_convergesToIdenticalStateAcrossAllOrderings() {
        val master = Random(42L)
        repeat(TRIALS) { trial ->
            val ops = generateRandomOps(Random(master.nextLong()), OPS_PER_TRIAL)
            val baseline = Materializer.materialize(ops)
            repeat(SHUFFLES_PER_TRIAL) { shuffleIdx ->
                val shuffled = ops.shuffled(Random(master.nextLong()))
                val result = Materializer.materialize(shuffled)
                assertEquals("trial=$trial shuffle=$shuffleIdx diverged", baseline, result)
            }
        }
    }

    private companion object {
        const val TRIALS = 40
        const val OPS_PER_TRIAL = 30
        const val SHUFFLES_PER_TRIAL = 6
    }
}
