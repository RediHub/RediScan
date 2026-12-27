package com.redisense.rediscan.feature.capture

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException

class CapturePixelAttemptsTest {
    private val plan = listOf(CapturePixelFormat.YUV, CapturePixelFormat.HEIC, CapturePixelFormat.JPEG)

    @Test fun failedYuvFallsBackToHeicAndKeepsTheExactSuccessfulResult() = runBlocking {
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        val attempts = mutableListOf<CapturePixelFormat>()
        val notices = mutableListOf<String>()
        val pixels = Any()
        val result = attemptPixelFormats(plan, rejected, notices::add) { format ->
            attempts += format
            if (format == CapturePixelFormat.YUV) throw CaptureCapabilityFailure("unsupported session")
            pixels
        }
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.HEIC), attempts)
        assertSame(pixels, result?.first)
        assertEquals(CapturePixelFormat.HEIC, result?.second)
        assertEquals(mapOf(CapturePixelFormat.YUV to "YUV rejected: unsupported session"), rejected)
        assertEquals(listOf("YUV rejected: unsupported session"), notices)
    }

    @Test fun bothPixelFormatsFailAndJpegFallbackReceivesTheSameInput() = runBlocking {
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        val attempts = mutableListOf<CapturePixelFormat>()
        val notices = mutableListOf<String>()
        val selected = CaptureResolution(8160, 6120, vendorOnly = true)
        var jpegFallbackInput: CaptureResolution? = null
        val result = attemptPixelFormats<Any>(plan, rejected, notices::add) { format ->
            attempts += format
            throw CaptureCapabilityFailure("not exposed at ${selected.width}x${selected.height}")
        }
        if (result == null) jpegFallbackInput = selected
        assertNull(result)
        assertSame(selected, jpegFallbackInput)
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.HEIC), attempts)
        assertEquals(setOf(CapturePixelFormat.YUV, CapturePixelFormat.HEIC), rejected.keys)
        assertEquals(2, notices.size)
    }

    @Test fun cachedFormatIsSkippedButItsFallbackReasonIsReported() = runBlocking {
        val rejected = mutableMapOf(CapturePixelFormat.YUV to "previous YUV rejection")
        val attempts = mutableListOf<CapturePixelFormat>()
        val notices = mutableListOf<String>()
        val result = attemptPixelFormats(plan, rejected, notices::add) { format ->
            attempts += format
            "capture"
        }
        assertEquals(listOf(CapturePixelFormat.HEIC), attempts)
        assertEquals("capture" to CapturePixelFormat.HEIC, result)
        assertEquals(listOf("previous YUV rejection"), notices)
        assertEquals(1, rejected.size)
    }

    @Test fun cancellationPropagatesWithoutCachingOrTryingAnotherFormat() = runBlocking {
        val cancelled = CancellationException("camera closed")
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        val attempts = mutableListOf<CapturePixelFormat>()
        val notices = mutableListOf<String>()
        try {
            attemptPixelFormats<Any>(plan, rejected, notices::add) { format ->
                attempts += format
                throw cancelled
            }
            fail("Cancellation must propagate")
        } catch (e: CancellationException) {
            assertSame(cancelled, e)
        }
        assertEquals(listOf(CapturePixelFormat.YUV), attempts)
        assertTrue(rejected.isEmpty())
        assertTrue(notices.isEmpty())
    }

    @Test fun noPixelCandidatesNeverInvokesCapture() = runBlocking {
        for (formats in listOf(emptyList(), listOf(CapturePixelFormat.JPEG))) {
            val rejected = mutableMapOf<CapturePixelFormat, String>()
            val result = attemptPixelFormats<Any>(formats, rejected, { fail("Unexpected rejection") }) {
                fail("The helper must not attempt JPEG")
                Any()
            }
            assertNull(result)
            assertTrue(rejected.isEmpty())
        }
    }

    @Test fun absentFailureMessageStillProducesAUsefulCachedReason() = runBlocking {
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        val notices = mutableListOf<String>()
        val result = attemptPixelFormats<Any>(listOf(CapturePixelFormat.YUV), rejected, notices::add) {
            throw CaptureCapabilityFailure(null)
        }
        assertNull(result)
        assertEquals("YUV rejected: CaptureCapabilityFailure", rejected[CapturePixelFormat.YUV])
        assertEquals(listOf("YUV rejected: CaptureCapabilityFailure"), notices)
    }

    @Test fun rejectionOfOneSamsungOptionDoesNotDisableAnotherOrPublicFormats() = runBlocking {
        val routes = listOf(CapturePixelFormat.SAMSUNG_YUV_PICTURE, CapturePixelFormat.SAMSUNG_YUV_HIGHRES,
            CapturePixelFormat.HEIC, CapturePixelFormat.JPEG)
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        val attempted = mutableListOf<CapturePixelFormat>()
        val result = attemptPixelFormats(routes, rejected, {}) { route ->
            attempted += route
            if (route == CapturePixelFormat.SAMSUNG_YUV_PICTURE) throw CaptureCapabilityFailure("option 2 unsupported")
            "full-size YUV"
        }
        assertEquals("full-size YUV" to CapturePixelFormat.SAMSUNG_YUV_HIGHRES, result)
        assertEquals(routes.take(2), attempted)
        assertEquals(setOf(CapturePixelFormat.SAMSUNG_YUV_PICTURE), rejected.keys)
    }

    @Test fun allSamsungOptionsCanFailWithoutDisablingTheSelectedJpegResolution() = runBlocking {
        val selected = CaptureResolution(8160, 6120, true)
        val routes = listOf(CapturePixelFormat.SAMSUNG_YUV_PICTURE, CapturePixelFormat.SAMSUNG_YUV_HIGHRES,
            CapturePixelFormat.JPEG)
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        val result = attemptPixelFormats<Any>(routes, rejected, {}) { throw CaptureCapabilityFailure("unsupported") }
        assertNull(result)
        assertEquals(routes.take(2).toSet(), rejected.keys)
        assertTrue(selected.canAttemptSamsungStream(enabled = true, api = 33, cameraAvailable = true))
    }

    @Test fun lostBufferDoesNotDisableWorkingSamsungFormatForNextShutter() = runBlocking {
        val routes = listOf(CapturePixelFormat.SAMSUNG_YUV_PICTURE, CapturePixelFormat.JPEG)
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        val notices = mutableListOf<String>()
        val first = attemptPixelFormats<Any>(routes, rejected, notices::add) {
            throw CaptureTransientFailure("buffer lost")
        }
        assertNull(first)
        assertTrue(rejected.isEmpty())
        assertEquals(listOf("SAMSUNG_YUV_PICTURE failed (retryable): buffer lost"), notices)
        var shutters = 0
        val second = attemptPixelFormats(routes, rejected, {}) { shutters++; "50MP YUV" }
        assertEquals("50MP YUV" to CapturePixelFormat.SAMSUNG_YUV_PICTURE, second)
        assertEquals(1, shutters)
    }

    @Test fun unknownErrorsAreNotCapabilityEvidence() = runBlocking {
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        val notices = mutableListOf<String>()
        attemptPixelFormats<Any>(plan, rejected, notices::add) { throw IOException("device busy") }
        assertTrue(rejected.isEmpty())
        assertEquals(2, notices.size)
        assertTrue(notices.all { "failed (retryable)" in it })
    }

    @Test fun transientFailureCanFallbackWithoutPoisoningEarlierFormat() = runBlocking {
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        val result = attemptPixelFormats(plan, rejected, {}) { format ->
            if (format == CapturePixelFormat.YUV) throw CaptureTransientFailure("timeout")
            "HEIC"
        }
        assertEquals("HEIC" to CapturePixelFormat.HEIC, result)
        assertTrue(rejected.isEmpty())
    }
}
