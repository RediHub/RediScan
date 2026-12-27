package com.redisense.rediscan.feature.capture

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class A55YuvSessionProbeTest {
    private val fullSize = CaptureResolution(8160, 6120, vendorOnly = true)
    private val probe = CapturePixelFormat.SAMSUNG_YUV_SESSION_PROBE

    private fun candidates(
        enabled: Boolean = true,
        model: String = "SM-A556E",
        publicCamera: Boolean = true,
        jpegSizes: List<CaptureResolution> = listOf(fullSize),
    ) = a55YuvSessionProbeResolutions(enabled, model, publicCamera, jpegSizes)

    private fun plan(candidates: List<CaptureResolution>, samsungEnabled: Boolean = true,
        enabled: Boolean = true, api: Int = 36, heic: Boolean = true, cameraAvailable: Boolean = true,
        declaredYuv: List<CaptureResolution> = emptyList(), selected: CaptureResolution = fullSize,
    ) = planCapturePixels(selected, CapturePixelCapabilities(samsungSessionProbeSizes = candidates,
        samsungPictureYuvSizes = declaredYuv), api, enabled, cameraAvailable, heic, samsungEnabled)

    @Test fun onlyTheObservedModelAndPublicSelectedDeviceCanBeQueried() {
        assertEquals(listOf(fullSize), candidates())
        assertTrue(candidates(enabled = false).isEmpty())
        assertTrue(candidates(model = "SM-F976B").isEmpty())
        assertTrue(candidates(model = "SM-A556B").isEmpty())
        assertTrue(candidates(publicCamera = false).isEmpty())
    }

    @Test fun probeDimensionsComeFromExactVendorJpegMetadataWithoutReinterpretingRaw() {
        val observed = samsungVendorResolutions(intArrayOf(33, 8160, 6120, 0, 32, 8160, 6120, 0))
        assertEquals(listOf(fullSize), candidates(jpegSizes = observed))
        assertTrue(candidates(jpegSizes = samsungVendorResolutions(intArrayOf(32, 8160, 6120, 0))).isEmpty())
        assertTrue(candidates(jpegSizes = listOf(CaptureResolution(8192, 6144, true),
            CaptureResolution(6120, 8160, true), fullSize.copy(vendorOnly = false))).isEmpty())
        assertEquals(listOf(fullSize), candidates(jpegSizes = listOf(fullSize, fullSize)))
    }

    @Test fun diagnosticRespectsExistingOptInsAndDoesNotDuplicateDeclaredPictureYuv() {
        val jpeg = listOf(CapturePixelFormat.JPEG)
        assertEquals(listOf(probe, CapturePixelFormat.JPEG), plan(candidates()))
        assertEquals(jpeg, plan(candidates(), samsungEnabled = false))
        assertEquals(jpeg, plan(candidates(), enabled = false))
        assertEquals(jpeg, plan(candidates(), api = 32))
        assertEquals(jpeg, plan(candidates(), heic = false))
        assertEquals(jpeg, plan(candidates(), cameraAvailable = false))
        assertEquals(jpeg, plan(candidates(), selected = CaptureResolution(8192, 6144, true)))
        assertEquals(listOf(CapturePixelFormat.SAMSUNG_YUV_PICTURE, CapturePixelFormat.JPEG),
            plan(candidates(), declaredYuv = listOf(fullSize)))
        assertTrue(probe.isYuv)
        assertEquals(131072L, probe.samsungStreamUseCase)
    }

    @Test fun publicYuvDoesNotGainASecondVendorFlaggedAttempt() {
        val caps = CapturePixelCapabilities(publicYuvSizes = listOf(fullSize.copy(vendorOnly = false)),
            samsungSessionProbeSizes = candidates())
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.JPEG),
            planCapturePixels(fullSize, caps, 36, true, true, true, true))
    }

    @Test fun unsupportedQueryPreventsConfigurationAndCaptureAndIsCachedForFallback() = runBlocking {
        var queries = 0
        var configurations = 0
        var shutterRequests = 0
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        repeat(2) {
            val result = attemptPixelFormats(plan(candidates()), rejected, {}) { format ->
                configurePixelSession(format, { queries++; false }) {
                    configurations++
                    shutterRequests++
                }
                "unexpected YUV"
            }
            assertEquals(null, result)
        }
        assertEquals(1, queries)
        assertEquals(0, configurations)
        assertEquals(0, shutterRequests)
        assertTrue(rejected.getValue(probe).contains("unsupported"))
        assertFalse(rejected.containsKey(CapturePixelFormat.JPEG))
    }

    @Test fun unavailableOrInvalidQueryCannotFallThroughToConfiguration() {
        for (failure in listOf(UnsupportedOperationException("no query"), IllegalArgumentException("invalid"))) {
            var configured = false
            val result = assertThrows(CaptureCapabilityFailure::class.java) {
                configurePixelSession(probe, { throw failure }) { configured = true }
            }
            assertSame(failure, result.cause)
            assertFalse(configured)
        }
    }

    @Test fun transientQueryErrorIsNotCachedAndRetryCanConfigureAfterPositiveQuery() = runBlocking {
        val rejected = mutableMapOf<CapturePixelFormat, String>()
        val events = mutableListOf<String>()
        var retry = false
        suspend fun attempt() = attemptPixelFormats(plan(candidates()), rejected, {}) { format ->
            configurePixelSession(format, {
                events += "query"
                if (!retry) throw CaptureTransientFailure("device busy")
                true
            }) { events += "configure" }
            "YUV"
        }
        assertEquals(null, attempt())
        assertTrue(rejected.isEmpty())
        retry = true
        assertEquals("YUV" to probe, attempt())
        assertEquals(listOf("query", "query", "configure"), events)
    }

    @Test fun ordinaryFormatsKeepTheirExistingConfigurationPath() {
        var configured = 0
        for (format in listOf(CapturePixelFormat.YUV, CapturePixelFormat.SAMSUNG_YUV_PICTURE,
            CapturePixelFormat.SAMSUNG_YUV_HIGHRES, CapturePixelFormat.HEIC)) {
            configurePixelSession(format, { error("Ordinary formats must not use the diagnostic query") }) {
                configured++
            }
        }
        assertEquals(4, configured)
    }
}
