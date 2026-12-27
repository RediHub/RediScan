package com.redisense.rediscan.feature.capture

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PrepareOwnedCaptureTest {
    private class Input(val events: MutableList<String>) : AutoCloseable {
        var closed = false
        override fun close() { closed = true; events += "close" }
    }

    @Test fun preparationRunsAfterAcquireAndRestore() = runBlocking {
        val events = mutableListOf<String>()
        val input = Input(events)
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        val acquired = try {
            attemptPixelFormats(listOf(CapturePixelFormat.YUV), rejected, {}) {
                events += "acquire"
                input
            }
        } finally { events += "restore" }
        val result = prepareOwnedCapture(checkNotNull(acquired).first) {
            events += "prepare"
            "lossless"
        }
        assertEquals("lossless", result)
        assertEquals(listOf("acquire", "restore", "prepare", "close"), events)
        assertTrue(rejected.isEmpty())
    }

    @Test fun stagingFailureDoesNotRetryOrRejectWorkingFormat() = runBlocking {
        val events = mutableListOf<String>()
        val input = Input(events)
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        var shutters = 0
        val acquired = attemptPixelFormats(listOf(CapturePixelFormat.YUV, CapturePixelFormat.HEIC), rejected, {}) {
            shutters++
            input
        }
        try {
            prepareOwnedCapture(checkNotNull(acquired).first) { error("disk full") }
            fail("Must fail")
        } catch (expected: IllegalStateException) { assertEquals("disk full", expected.message) }
        assertEquals(1, shutters)
        assertTrue(rejected.isEmpty())
        assertTrue(input.closed)
    }

    @Test fun cancellationReleasesAcquiredBuffer() = runBlocking {
        val input = Input(mutableListOf())
        try {
            prepareOwnedCapture(input) { throw CancellationException("navigation") }
            fail("Must cancel")
        } catch (expected: CancellationException) { assertEquals("navigation", expected.message) }
        assertTrue(input.closed)
    }
}
