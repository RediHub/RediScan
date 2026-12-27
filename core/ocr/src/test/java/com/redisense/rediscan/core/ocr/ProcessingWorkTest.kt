package com.redisense.rediscan.core.ocr

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class ProcessingWorkTest {
    @Test fun readersKeepResourceAliveAfterOwnerCloses() {
        var releases = 0
        val lease = CompletionLease { releases++ }
        val first = lease.retain()
        val second = lease.retain()
        lease.close()
        lease.close()
        first.close()
        first.close()
        assertEquals(0, releases)
        second.close()
        assertEquals(1, releases)
        assertThrows(IllegalStateException::class.java) { lease.retain() }
    }

    @Test fun simultaneousReadersReleaseExactlyOnce() {
        val releases = AtomicInteger()
        val lease = CompletionLease { releases.incrementAndGet() }
        val readers = List(64) { lease.retain() }
        val executor = Executors.newFixedThreadPool(4)
        val finished = CountDownLatch(readers.size)
        try {
            lease.close()
            readers.forEach { reader -> executor.submit { reader.close(); reader.close(); finished.countDown() } }
            assertTrue(finished.await(5, TimeUnit.SECONDS))
            assertEquals(1, releases.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun activeOcrExcludesEnhancement() = runBlocking {
        val coordinator = ProcessingWorkCoordinator()
        val complete = CompletableDeferred<Unit>()
        val ocr = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.recognize { coordinator.recognizeStage { complete.await() } }
        }
        var enhanced = false
        val enhance = async(start = CoroutineStart.UNDISPATCHED) { coordinator.enhance { enhanced = true } }
        assertFalse(enhanced)
        complete.complete(Unit)
        withTimeout(1000) { ocr.await(); enhance.await() }
        assertTrue(enhanced)
    }

    @Test fun timedOutOcrPinsSlotButDoesNotWedgeEnhancement() = runBlocking {
        val coordinator = ProcessingWorkCoordinator()
        lateinit var outstandingTask: AutoCloseable
        val result = withTimeoutOrNull(30) {
            coordinator.recognize { flight ->
                outstandingTask = flight.retain()
                coordinator.recognizeStage { CompletableDeferred<Unit>().await() }
            }
        }
        assertNull(result)
        assertEquals("enhanced", withTimeout(1000) { coordinator.enhance { "enhanced" } })
        var decoded = false
        assertNull(withTimeoutOrNull(30) { coordinator.recognize { decoded = true } })
        assertFalse(decoded)
        outstandingTask.close()
        assertEquals("OCR", withTimeout(1000) { coordinator.recognize { "OCR" } })
    }

    @Test fun failedWorkReleasesBothGates() = runBlocking {
        val coordinator = ProcessingWorkCoordinator()
        try { coordinator.recognize<Unit> { error("model failed") } } catch (_: IllegalStateException) { }
        assertEquals(42, coordinator.recognize { 42 })
        try { coordinator.enhance<Unit> { error("native failed") } } catch (_: IllegalStateException) { }
        assertEquals(43, coordinator.enhance { 43 })
    }

    @Test fun canceledWaitDoesNotConsumeOcrSlot() = runBlocking {
        val coordinator = ProcessingWorkCoordinator()
        val done = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.recognize { done.await() }
        }
        assertNull(withTimeoutOrNull(30) { coordinator.recognize { error("must not start") } })
        done.complete(Unit)
        first.await()
        assertEquals(44, withTimeout(1000) { coordinator.recognize { 44 } })
    }

    @Test fun enhancementCanRunBetweenScripts() = runBlocking {
        val coordinator = ProcessingWorkCoordinator()
        val completeLatin = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val ocr = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.recognize {
                coordinator.recognizeStage { order += "English"; completeLatin.await() }
                coordinator.recognizeStage { order += "Hindi" }
            }
        }
        val enhance = async(start = CoroutineStart.UNDISPATCHED) { coordinator.enhance { order += "enhance" } }
        completeLatin.complete(Unit)
        withTimeout(1000) { ocr.await(); enhance.await() }
        assertEquals(listOf("English", "enhance", "Hindi"), order)
    }
}
