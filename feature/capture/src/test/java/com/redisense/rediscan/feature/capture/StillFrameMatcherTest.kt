package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class StillFrameMatcherTest {
    @Test fun imageCanArriveBeforeItsCaptureMetadata() {
        val matcher = StillFrameMatcher<TrackedFrame>()
        val frame = TrackedFrame()
        matcher.offer(42L, frame)
        assertNull(matcher.take())

        matcher.expect(42L)
        assertSame(frame, matcher.take())
        assertNull(matcher.take())
        assertEquals(0, frame.closeCount.get())
        matcher.close()
        assertEquals(0, frame.closeCount.get())
        frame.close()
        assertEquals(1, frame.closeCount.get())
    }

    @Test fun metadataCanArriveBeforeItsImage() {
        val matcher = StillFrameMatcher<TrackedFrame>()
        matcher.expect(84L)
        assertNull(matcher.take())

        val frame = TrackedFrame()
        matcher.offer(84L, frame)
        assertSame(frame, matcher.take())
        assertNull(matcher.take())
        assertEquals(0, frame.closeCount.get())
    }

    @Test fun staleImageAndLaterStaleCallbacksAreClosed() {
        val matcher = StillFrameMatcher<TrackedFrame>()
        val previousStill = TrackedFrame()
        matcher.offer(100L, previousStill)
        matcher.expect(101L)
        assertEquals(1, previousStill.closeCount.get())

        val latePreviousStill = TrackedFrame()
        matcher.offer(100L, latePreviousStill)
        assertEquals(1, latePreviousStill.closeCount.get())

        val currentStill = TrackedFrame()
        matcher.offer(101L, currentStill)
        assertSame(currentStill, matcher.take())
        assertEquals(0, currentStill.closeCount.get())
        matcher.close()
        assertEquals(0, currentStill.closeCount.get())
    }

    @Test fun duplicateTimestampClosesNewFrameAndKeepsOriginal() {
        val matcher = StillFrameMatcher<TrackedFrame>()
        val first = TrackedFrame()
        val duplicate = TrackedFrame()
        matcher.offer(7L, first)
        matcher.offer(7L, duplicate)

        assertEquals(0, first.closeCount.get())
        assertEquals(1, duplicate.closeCount.get())
        matcher.expect(7L)
        assertSame(first, matcher.take())
    }

    @Test fun unmatchedPreMetadataImagesAreBoundedToTwo() {
        val matcher = StillFrameMatcher<TrackedFrame>()
        val oldest = TrackedFrame()
        val middle = TrackedFrame()
        val newest = TrackedFrame()
        matcher.offer(1L, oldest)
        matcher.offer(2L, middle)
        matcher.offer(3L, newest)

        assertEquals(1, oldest.closeCount.get())
        assertEquals(0, middle.closeCount.get())
        assertEquals(0, newest.closeCount.get())
        matcher.expect(2L)
        assertSame(middle, matcher.take())
        assertEquals(1, newest.closeCount.get())
    }

    @Test fun closeReleasesRetainedFramesAndLateCallbacksImmediately() {
        val matcher = StillFrameMatcher<TrackedFrame>()
        val first = TrackedFrame()
        val second = TrackedFrame()
        matcher.offer(1L, first)
        matcher.offer(2L, second)
        matcher.close()
        matcher.close()

        assertEquals(1, first.closeCount.get())
        assertEquals(1, second.closeCount.get())
        val late = TrackedFrame()
        matcher.offer(3L, late)
        assertEquals(1, late.closeCount.get())
        matcher.expect(3L)
        assertNull(matcher.take())
    }

    @Test fun closeAttemptsEveryRetainedFrameIfOneCloseThrows() {
        val matcher = StillFrameMatcher<AutoCloseable>()
        val firstAttempts = AtomicInteger()
        val secondAttempts = AtomicInteger()
        val first = AutoCloseable { firstAttempts.incrementAndGet(); error("first close failed") }
        val second = AutoCloseable { secondAttempts.incrementAndGet() }
        matcher.offer(1L, first)
        matcher.offer(2L, second)

        assertThrows(IllegalStateException::class.java) { matcher.close() }
        matcher.close()
        assertEquals(1, firstAttempts.get())
        assertEquals(1, secondAttempts.get())
    }

    private class TrackedFrame : AutoCloseable {
        val closeCount = AtomicInteger()
        override fun close() {
            closeCount.incrementAndGet()
        }
    }
}
