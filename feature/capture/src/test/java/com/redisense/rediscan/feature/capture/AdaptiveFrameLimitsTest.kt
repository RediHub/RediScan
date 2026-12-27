package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveFrameLimitsTest {
    private fun healthy(
        width: Int = 4000,
        height: Int = 3000,
        availableMemoryBytes: Long = gibibytes(2),
        maxHeapBytes: Long = mebibytes(512),
        lowRam: Boolean = false,
        lastCaptureMs: Long? = 500L,
        lastMergeMs: Long? = 300L,
        queuedPages: Int = 0,
        maximumFrames: Int = 3,
    ) = FrameLimitInput(
        width = width,
        height = height,
        availableMemoryBytes = availableMemoryBytes,
        maxHeapBytes = maxHeapBytes,
        lowRam = lowRam,
        lastCaptureMs = lastCaptureMs,
        lastMergeMs = lastMergeMs,
        queuedPages = queuedPages,
        maximumFrames = maximumFrames,
    )

    @Test fun healthyTwelveMegapixelCaptureAllowsThreeFramesWithoutChangingDimensions() {
        val input = healthy()

        val decision = adaptiveFrameLimits(input)

        assertEquals(3, decision.frameCount)
        assertNull(decision.reason)
        assertEquals(4000, input.width)
        assertEquals(3000, input.height)
    }

    @Test fun enabledFusionAndHdrCanUseFourFramesWhenMemoryAllows() {
        val decision = adaptiveFrameLimits(healthy(maximumFrames = 4))

        assertEquals(4, decision.frameCount)
        assertNull(decision.reason)
    }

    @Test fun fourFrameCeilingStillHonorsPendingQueueBudget() {
        val decision = adaptiveFrameLimits(healthy(maximumFrames = 4, queuedPages = 1))

        assertEquals(2, decision.frameCount)
        assertTrue(decision.reason.orEmpty().contains("queued page"))
    }

    @Test fun exactBudgetBoundaryAllowsThreeFramesAndOneByteBelowFallsToTwo() {
        val exactHeapBudget = mebibytes(51)
        val exact = healthy(
            width = 1024,
            height = 1024,
            maxHeapBytes = exactHeapBudget,
        )
        val below = exact.copy(maxHeapBytes = exactHeapBudget - 2L)

        assertEquals(3, adaptiveFrameLimits(exact).frameCount)
        val belowDecision = adaptiveFrameLimits(below)
        assertEquals(2, belowDecision.frameCount)
        assertNotNull(belowDecision.reason)
    }

    @Test fun exactTwoFrameBudgetAndOneByteBelowFallToOne() {
        val exactHeapBudget = mebibytes(48)
        val exact = healthy(
            width = 1024,
            height = 1024,
            maxHeapBytes = exactHeapBudget,
        )
        val below = exact.copy(maxHeapBytes = exactHeapBudget - 2L)

        assertEquals(2, adaptiveFrameLimits(exact).frameCount)
        val belowDecision = adaptiveFrameLimits(below)
        assertEquals(1, belowDecision.frameCount)
        assertTrue(belowDecision.reason.orEmpty().contains("memory budget"))
    }

    @Test fun lowMemoryAtTwelveMegapixelsReducesToOneFrame() {
        val decision = adaptiveFrameLimits(
            healthy(maxHeapBytes = mebibytes(128), availableMemoryBytes = mebibytes(384)),
        )

        assertEquals(1, decision.frameCount)
        assertTrue(decision.reason.orEmpty().contains("memory budget"))
    }

    @Test fun fiftyMegapixelCaptureUsesOneFrameWhenOneGiBHeapCannotBudgetEvenOne() {
        val decision = adaptiveFrameLimits(
            healthy(width = 8160, height = 6120, maxHeapBytes = gibibytes(1)),
        )

        assertEquals(1, decision.frameCount)
        assertTrue(decision.reason.orEmpty().contains("memory budget"))
    }

    @Test fun lowRamDeviceCapsOtherwiseHealthyCaptureAtOneFrame() {
        val decision = adaptiveFrameLimits(healthy(lowRam = true))

        assertEquals(1, decision.frameCount)
        assertTrue(decision.reason.orEmpty().contains("Low-memory device limits fusion to one frame"))
    }

    @Test fun oneQueuedPageCapsAtTwoAndTwoQueuedPagesCapsAtOne() {
        val oneQueued = adaptiveFrameLimits(healthy(queuedPages = 1))
        val twoQueued = adaptiveFrameLimits(healthy(queuedPages = 2))

        assertEquals(2, oneQueued.frameCount)
        assertTrue(oneQueued.reason.orEmpty().contains("queued page"))
        assertEquals(1, twoQueued.frameCount)
        assertTrue(twoQueued.reason.orEmpty().contains("Queued pages"))
    }

    @Test fun slowCaptureReducesToTwoAndVerySlowCaptureToOne() {
        val slow = adaptiveFrameLimits(healthy(lastCaptureMs = 2_500L))
        val verySlow = adaptiveFrameLimits(healthy(lastCaptureMs = 5_000L))

        assertEquals(2, slow.frameCount)
        assertTrue(slow.reason.orEmpty().contains("Slow capture"))
        assertEquals(1, verySlow.frameCount)
    }

    @Test fun slowMergeReducesToTwoAndVerySlowMergeToOne() {
        val slow = adaptiveFrameLimits(healthy(lastMergeMs = 1_500L))
        val verySlow = adaptiveFrameLimits(healthy(lastMergeMs = 3_500L))

        assertEquals(2, slow.frameCount)
        assertTrue(slow.reason.orEmpty().contains("Slow merge"))
        assertEquals(1, verySlow.frameCount)
    }

    @Test fun invalidDimensionsMemoryQueueAndTimingsFailClosedToSingleFrame() {
        val invalid = listOf(
            healthy(width = 0),
            healthy(height = -1),
            healthy(availableMemoryBytes = 0),
            healthy(maxHeapBytes = -1),
            healthy(queuedPages = -1),
            healthy(lastCaptureMs = -1),
            healthy(lastMergeMs = -1),
        )

        invalid.forEach { input ->
            val decision = adaptiveFrameLimits(input)
            assertEquals(1, decision.frameCount)
            assertTrue(decision.reason.orEmpty().contains("Invalid"))
        }
    }

    @Test fun pixelAndByteOverflowFailClosedWithoutThrowing() {
        val decision = adaptiveFrameLimits(
            healthy(width = Int.MAX_VALUE, height = Int.MAX_VALUE),
        )

        assertEquals(1, decision.frameCount)
        assertTrue(decision.reason.orEmpty().contains("memory budget"))
    }

    @Test fun finiteMemoryAtSmallDimensionsAllowsThreeFrames() {
        val decision = adaptiveFrameLimits(
            healthy(
                width = 100,
                height = 100,
                availableMemoryBytes = mebibytes(256),
                maxHeapBytes = mebibytes(128),
            ),
        )

        assertEquals(3, decision.frameCount)
    }

    private fun mebibytes(value: Long) = value * 1024L * 1024L
    private fun gibibytes(value: Long) = value * 1024L * 1024L * 1024L
}
