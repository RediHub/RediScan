package com.redisense.rediscan.feature.capture

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CameraDeviceCloseBarrierTest {
    @Test fun waitsForActualClosedCallbackBeforeCapture() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val device = Any()
        val events = mutableListOf<String>()
        barrier.onOpened(device)
        val capture = async(start = CoroutineStart.UNDISPATCHED) {
            barrier.releaseAndAwait { events += "unbind" }
            events += "capture"
        }
        assertEquals(listOf("unbind"), events)
        assertFalse(capture.isCompleted)
        barrier.onClosed(device)
        capture.await()
        assertEquals(listOf("unbind", "capture"), events)
    }

    @Test fun closedCallbackDuringUnbindIsNotLost() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val device = Any()
        barrier.onOpened(device)
        barrier.releaseAndAwait { barrier.onClosed(device) }
    }

    @Test fun wrongDeviceCannotConfirmClosureEvenWhenIdsCompareEqual() = runBlocking {
        data class FakeDevice(val cameraId: String)
        val barrier = CameraDeviceCloseBarrier<FakeDevice>()
        val active = FakeDevice("0")
        val stale = FakeDevice("0")
        barrier.onOpened(active)
        val capture = async(start = CoroutineStart.UNDISPATCHED) { barrier.releaseAndAwait {} }
        barrier.onClosed(stale)
        assertFalse(capture.isCompleted)
        barrier.onClosed(active)
        capture.await()
    }

    @Test fun waitsForEveryObservedOpenDevice() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val first = Any()
        val second = Any()
        barrier.onOpened(first)
        barrier.onOpened(second)
        val capture = async(start = CoroutineStart.UNDISPATCHED) { barrier.releaseAndAwait {} }
        barrier.onClosed(first)
        assertFalse(capture.isCompleted)
        barrier.onClosed(second)
        capture.await()
    }

    @Test fun duplicateCallbacksAreHarmless() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val device = Any()
        barrier.onOpened(device)
        barrier.onOpened(device)
        barrier.releaseAndAwait { barrier.onClosed(device); barrier.onClosed(device) }
    }

    @Test fun oldClosedGenerationDoesNotReleaseNewGeneration() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val old = Any()
        val current = Any()
        barrier.onOpened(old)
        barrier.onClosed(old)
        barrier.onOpened(current)
        val capture = async(start = CoroutineStart.UNDISPATCHED) { barrier.releaseAndAwait {} }
        barrier.onClosed(old)
        assertFalse(capture.isCompleted)
        barrier.onClosed(current)
        capture.await()
    }

    @Test fun reopeningDuringReleasePreventsCapture() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val device = Any()
        barrier.onOpened(device)
        try {
            barrier.releaseAndAwait { barrier.onOpened(Any()); barrier.onClosed(device) }
            fail("Must reject a new open device")
        } catch (expected: CaptureTransientFailure) {
            assertTrue(expected.message!!.contains("opened another raw device"))
        }
    }

    @Test fun missingOpenedCallbackTimesOutWithoutUnbindingOrCapturing() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>(timeoutMillis = 5)
        var released = false
        try {
            barrier.releaseAndAwait { released = true }
            fail("Must fail without raw open evidence")
        } catch (expected: CaptureTransientFailure) {
            assertTrue(expected.message!!.contains("raw onOpened was not observed"))
        }
        assertFalse(released)
    }

    @Test fun missingClosedCallbackTimesOutWithoutCapturing() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>(timeoutMillis = 5)
        barrier.onOpened(Any())
        var released = false
        var captured = false
        try {
            barrier.releaseAndAwait { released = true }
            captured = true
            fail("Must fail without actual closure")
        } catch (expected: CaptureTransientFailure) {
            assertTrue(expected.message!!.contains("actual CameraDevice.onClosed was not observed"))
        }
        assertTrue(released)
        assertFalse(captured)
    }

    @Test fun alreadyClosedDevicePreventsHandoff() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val device = Any()
        barrier.onOpened(device)
        barrier.onClosed(device)
        var released = false
        try {
            barrier.releaseAndAwait { released = true }
            fail("Must require an open preview device")
        } catch (expected: CaptureTransientFailure) {
            assertTrue(expected.message!!.contains("already closed before release"))
        }
        assertFalse(released)
    }

    @Test fun cancellationWhileWaitingForOpenNeverUnbinds() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        var released = false
        val capture = async(start = CoroutineStart.UNDISPATCHED) { barrier.releaseAndAwait { released = true } }
        capture.cancelAndJoin()
        barrier.onOpened(Any())
        assertFalse(released)
    }

    @Test fun cancellationWhileWaitingForCloseNeverCaptures() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val device = Any()
        barrier.onOpened(device)
        var captured = false
        val capture = async(start = CoroutineStart.UNDISPATCHED) {
            barrier.releaseAndAwait {}
            captured = true
        }
        capture.cancelAndJoin()
        barrier.onClosed(device)
        assertFalse(captured)
    }

    @Test fun releaseFailureNeverCaptures() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        barrier.onOpened(Any())
        try {
            barrier.releaseAndAwait { error("unbind failed") }
            fail("Must propagate release error")
        } catch (expected: IllegalStateException) { assertEquals("unbind failed", expected.message) }
    }

    @Test fun callbackOnWorkerThreadCompletesBarrier() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val device = Any()
        Thread { barrier.onOpened(device) }.apply { start(); join() }
        barrier.releaseAndAwait { Thread { barrier.onClosed(device) }.apply { start(); join() } }
    }

    @Test fun handoffUsesDeviceOpenedBeforeModeSelectionWithoutReplay() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val device = Any()
        // Initial normal preview opens the device. Resolution rebinds keep this observer.
        barrier.onOpened(device)
        assertEquals(1, barrier.trackedDeviceCount)
        var captured = false
        barrier.releaseAndAwait { barrier.onClosed(device) }
        captured = true
        assertTrue(captured)
        assertEquals(0, barrier.trackedDeviceCount)
    }

    @Test fun sameObserverWorksAcrossSuccessivePreviewRestorations() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        repeat(3) {
            val device = Any()
            barrier.onOpened(device)
            barrier.releaseAndAwait { barrier.onClosed(device) }
            assertEquals(0, barrier.trackedDeviceCount)
        }
    }

    @Test fun cancellationDoesNotPoisonFutureDeviceClosureWait() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val first = Any()
        barrier.onOpened(first)
        val cancelled = async(start = CoroutineStart.UNDISPATCHED) { barrier.releaseAndAwait {} }
        cancelled.cancelAndJoin()
        barrier.onClosed(first)
        val next = Any()
        barrier.onOpened(next)
        barrier.releaseAndAwait { barrier.onClosed(next) }
    }

    @Test fun lateCloseAfterTimeoutDoesNotPoisonNextHandoff() = runBlocking {
        val barrier = CameraDeviceCloseBarrier<Any>(timeoutMillis = 5)
        val first = Any()
        barrier.onOpened(first)
        try {
            barrier.releaseAndAwait {}
            fail("Must time out")
        } catch (expected: CaptureTransientFailure) {
            assertTrue(expected.message!!.contains("actual CameraDevice.onClosed was not observed"))
        }
        barrier.onClosed(first)
        val next = Any()
        barrier.onOpened(next)
        barrier.releaseAndAwait { barrier.onClosed(next) }
    }

    @Test fun controllerLifetimeObserverDoesNotRetainClosedDevices() {
        val barrier = CameraDeviceCloseBarrier<Any>()
        repeat(100) {
            val device = Any()
            barrier.onOpened(device)
            assertEquals(1, barrier.trackedDeviceCount)
            barrier.onClosed(device)
            assertEquals(0, barrier.trackedDeviceCount)
        }
    }

    @Test fun staleAndDuplicateClosureDoNotRemoveCurrentDevice() {
        val barrier = CameraDeviceCloseBarrier<Any>()
        val old = Any()
        val current = Any()
        barrier.onOpened(old)
        barrier.onClosed(old)
        barrier.onOpened(current)
        barrier.onClosed(old)
        barrier.onClosed(Any())
        assertEquals(1, barrier.trackedDeviceCount)
        barrier.onClosed(current)
        assertEquals(0, barrier.trackedDeviceCount)
    }
}
