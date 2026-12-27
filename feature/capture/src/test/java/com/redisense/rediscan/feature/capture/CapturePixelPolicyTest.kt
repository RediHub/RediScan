package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class CapturePixelPolicyTest {
    private val normal = CaptureResolution(4080, 3060)
    private val vendor50 = CaptureResolution(8160, 6120, vendorOnly = true)
    private val allFormats = CapturePixelCapabilities(
        publicYuvSizes = listOf(normal, vendor50.copy(vendorOnly = false)),
        publicHeicSizes = listOf(normal, vendor50.copy(vendorOnly = false)),
    )

    private fun plan(
        selected: CaptureResolution = normal,
        capabilities: CapturePixelCapabilities = allFormats,
        api: Int = 37,
        enabled: Boolean = true,
        cameraAvailable: Boolean = true,
        processedHeicSave: Boolean = true,
        samsungEnabled: Boolean = false,
    ) = planCapturePixels(selected, capabilities, api, enabled, cameraAvailable, processedHeicSave, samsungEnabled)

    @Test fun prefersUncompressedPixelsThenCameraHeicAndAlwaysKeepsJpegFallback() {
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.HEIC, CapturePixelFormat.JPEG), plan())
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.JPEG),
            plan(capabilities = CapturePixelCapabilities(publicYuvSizes = listOf(normal))))
        assertEquals(listOf(CapturePixelFormat.HEIC, CapturePixelFormat.JPEG),
            plan(capabilities = CapturePixelCapabilities(publicHeicSizes = listOf(normal))))
        assertEquals(listOf(CapturePixelFormat.JPEG), plan(capabilities = CapturePixelCapabilities()))
    }

    @Test fun everyOptInAndApiGuardPreservesExistingCapture() {
        val jpeg = listOf(CapturePixelFormat.JPEG)
        assertEquals(jpeg, plan(enabled = false))
        assertEquals(jpeg, plan(api = 32))
        assertEquals(jpeg, plan(cameraAvailable = false))
        assertEquals(jpeg, plan(processedHeicSave = false))
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.HEIC, CapturePixelFormat.JPEG),
            plan(api = 33))
    }

    @Test fun matchingMarketingLabelsOrSmallerSizesNeverAuthorizeAnUpscale() {
        val caps = CapturePixelCapabilities(
            publicYuvSizes = listOf(CaptureResolution(8192, 6144)),
            publicHeicSizes = listOf(normal),
        )
        assertEquals("50M", caps.publicYuvSizes.single().label)
        assertEquals("50M", vendor50.label)
        assertEquals(listOf(CapturePixelFormat.JPEG), plan(selected = vendor50, capabilities = caps))
    }

    @Test fun vendorJpegModeNeedsAnIndependentPublicDeclarationForEachPixelFormat() {
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.HEIC, CapturePixelFormat.JPEG),
            plan(selected = vendor50))
        assertEquals(listOf(CapturePixelFormat.JPEG), plan(selected = vendor50,
            capabilities = CapturePixelCapabilities(listOf(vendor50), listOf(vendor50))))
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.JPEG), plan(selected = vendor50,
            capabilities = CapturePixelCapabilities(publicYuvSizes = listOf(vendor50.copy(vendorOnly = false)))))
    }

    @Test fun metadataDimensionsAreSensorOrientedNotSwappedToMatchTheDisplay() {
        assertEquals(listOf(CapturePixelFormat.JPEG), plan(capabilities =
            CapturePixelCapabilities(listOf(CaptureResolution(normal.height, normal.width)))))
    }

    @Test fun invalidAndExcessivePixelAllocationsAreNeverAttempted() {
        for (mode in listOf(CaptureResolution(16320, 12240), CaptureResolution(0, 3060),
            CaptureResolution(-4080, -3060), CaptureResolution(Int.MAX_VALUE, Int.MAX_VALUE))) {
            assertEquals(listOf(CapturePixelFormat.JPEG), plan(selected = mode,
                capabilities = CapturePixelCapabilities(listOf(mode), listOf(mode))))
        }
        val limit = CaptureResolution(8500, 6000)
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.JPEG), plan(selected = limit,
            capabilities = CapturePixelCapabilities(publicYuvSizes = listOf(limit))))
    }

    @Test fun repeatedSizeDeclarationsDoNotCauseRepeatedCaptureAttempts() {
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.HEIC, CapturePixelFormat.JPEG),
            plan(capabilities = CapturePixelCapabilities(listOf(normal, normal), listOf(normal, normal))))
    }

    @Test fun samsungYuvUsesIndependentMetadataAndKeepsPublicRoutesAndJpeg() {
        val caps = allFormats.copy(samsungPictureYuvSizes = listOf(vendor50), samsungHighresYuvSizes = listOf(vendor50))
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.SAMSUNG_YUV_PICTURE,
            CapturePixelFormat.SAMSUNG_YUV_HIGHRES, CapturePixelFormat.HEIC, CapturePixelFormat.JPEG),
            plan(vendor50, caps, samsungEnabled = true))
        assertEquals(listOf(CapturePixelFormat.YUV, CapturePixelFormat.HEIC, CapturePixelFormat.JPEG),
            plan(vendor50, caps, samsungEnabled = false))
        assertEquals(listOf(CapturePixelFormat.JPEG), plan(vendor50, CapturePixelCapabilities(), samsungEnabled = true))
    }

    @Test fun samsung24And50CandidatesNeedTheirOwnExactSizeDeclaration() {
        val vendor24 = CaptureResolution(5712, 4284, vendorOnly = true)
        val caps = CapturePixelCapabilities(samsungPictureYuvSizes = listOf(vendor24, vendor50),
            samsungHighresYuvSizes = listOf(vendor24, vendor50))
        val expected = listOf(CapturePixelFormat.SAMSUNG_YUV_PICTURE, CapturePixelFormat.SAMSUNG_YUV_HIGHRES, CapturePixelFormat.JPEG)
        assertEquals(expected, plan(vendor24, caps, samsungEnabled = true))
        assertEquals(expected, plan(vendor50, caps, samsungEnabled = true))
        assertEquals(listOf(CapturePixelFormat.JPEG), plan(CaptureResolution(8192, 6144), caps, samsungEnabled = true))
        assertEquals(listOf(CapturePixelFormat.JPEG), plan(normal, caps, samsungEnabled = true))
        assertEquals(listOf(CapturePixelFormat.JPEG), plan(vendor50.copy(width = vendor50.height, height = vendor50.width),
            caps, samsungEnabled = true))
    }

    @Test fun samsungRoutesHonorEveryExistingOptInGuard() {
        val caps = CapturePixelCapabilities(samsungPictureYuvSizes = listOf(vendor50), samsungHighresYuvSizes = listOf(vendor50))
        val jpeg = listOf(CapturePixelFormat.JPEG)
        assertEquals(jpeg, plan(vendor50, caps, enabled = false, samsungEnabled = true))
        assertEquals(jpeg, plan(vendor50, caps, api = 32, samsungEnabled = true))
        assertEquals(jpeg, plan(vendor50, caps, cameraAvailable = false, samsungEnabled = true))
        assertEquals(jpeg, plan(vendor50, caps, processedHeicSave = false, samsungEnabled = true))
    }

    @Test fun samsungFlagsNeverApplyToPublicYuvOrHeic() {
        assertEquals(0L, CapturePixelFormat.YUV.samsungStreamUseCase)
        assertEquals(0L, CapturePixelFormat.HEIC.samsungStreamUseCase)
        assertEquals(131072L, CapturePixelFormat.SAMSUNG_YUV_PICTURE.samsungStreamUseCase)
        assertEquals(33685504L, CapturePixelFormat.SAMSUNG_YUV_HIGHRES.samsungStreamUseCase)
        for (route in listOf(CapturePixelFormat.YUV, CapturePixelFormat.SAMSUNG_YUV_PICTURE, CapturePixelFormat.SAMSUNG_YUV_HIGHRES)) {
            org.junit.Assert.assertTrue(route.isYuv)
        }
        org.junit.Assert.assertFalse(CapturePixelFormat.HEIC.isYuv)
    }
}
