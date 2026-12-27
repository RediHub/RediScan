package com.redisense.rediscan.feature.capture

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CaptureMeteringDrainTest {
    @Test fun captureWaitsUntilRepeatingSequenceIsDrained() = runBlocking {
        val drain = CaptureMeteringDrain()
        val events = mutableListOf<String>()
        assertFalse(drain.isStopping)
        val capture = async(start = CoroutineStart.UNDISPATCHED) {
            drain.stopAndAwait { assertTrue(drain.isStopping); events += "stop" }
            events += "still"
        }
        assertFalse(capture.isCompleted)
        assertEquals(listOf("stop"), events)
        drain.onSequenceFinished()
        capture.await()
        assertEquals(listOf("stop", "still"), events)
    }

    @Test fun alreadyFinishedSequenceDoesNotWaitAgain() = runBlocking {
        val drain = CaptureMeteringDrain()
        drain.onSequenceFinished()
        var stopped = false
        drain.stopAndAwait { stopped = true }
        assertTrue(stopped)
    }

    @Test fun duplicateSequenceCompletionIsHarmless() = runBlocking {
        val drain = CaptureMeteringDrain()
        drain.onSequenceFinished()
        drain.onSequenceFinished()
        drain.stopAndAwait {}
    }

    @Test fun cancellationDuringDrainNeverSubmitsStill() = runBlocking {
        val drain = CaptureMeteringDrain()
        var submitted = false
        val capture = async(start = CoroutineStart.UNDISPATCHED) {
            drain.stopAndAwait {}
            submitted = true
        }
        capture.cancelAndJoin()
        assertFalse(submitted)
    }

    @Test fun stopFailurePreventsStillSubmission() = runBlocking {
        val drain = CaptureMeteringDrain()
        var submitted = false
        try {
            drain.stopAndAwait { error("device disconnected") }
            submitted = true
            fail("Must fail")
        } catch (expected: IllegalStateException) { assertEquals("device disconnected", expected.message) }
        assertFalse(submitted)
    }

    @Test fun missingSequenceCompletionTimesOutWithoutSubmittingStill() = runBlocking {
        val drain = CaptureMeteringDrain(timeoutMillis = 5)
        var submitted = false
        try {
            drain.stopAndAwait {}
            submitted = true
            fail("Must time out")
        } catch (expected: CaptureTransientFailure) {
            assertTrue(expected.message!!.contains("no still photo was submitted"))
        }
        assertFalse(submitted)
    }
}
