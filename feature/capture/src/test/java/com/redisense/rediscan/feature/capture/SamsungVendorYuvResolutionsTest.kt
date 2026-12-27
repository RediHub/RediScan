package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungVendorYuvResolutionsTest {
    @Test fun acceptsOnlyExactYuvOutputRecordsInThe24And50MegapixelRange() {
        val records = intArrayOf(
            35, 5712, 4284, 0, 35, 8160, 6120, 0,
            33, 8160, 6120, 0, 256, 8160, 6120, 0, // JPEG is never YUV evidence.
            35, 8160, 6120, 1, 35, 4080, 3060, 0,
            35, 16320, 12240, 0, 35, 8160, 4590, 0,
            35, 0, 6120, 0, 35, -8160, 6120, 0,
            35, Int.MAX_VALUE, Int.MAX_VALUE, 0,
        )
        assertEquals(listOf(CaptureResolution(5712, 4284, true), CaptureResolution(8160, 6120, true)),
            samsungVendorYuvResolutions(records))
    }

    @Test fun incompleteOrAbsentMetadataDoesNotAuthorizeACapture() {
        assertTrue(samsungVendorYuvResolutions(intArrayOf()).isEmpty())
        assertTrue(samsungVendorYuvResolutions(intArrayOf(35, 8160, 6120)).isEmpty())
        assertTrue(samsungVendorYuvResolutions(intArrayOf(35, 8160, 6120, 0, 35)).isEmpty())
    }

    @Test fun deduplicatesByDimensionsNotNominalMegapixels() {
        assertEquals(listOf(CaptureResolution(8160, 6120, true), CaptureResolution(8192, 6144, true)),
            samsungVendorYuvResolutions(intArrayOf(35, 8160, 6120, 0, 35, 8160, 6120, 0, 35, 8192, 6144, 0)))
    }

    @Test fun highresRecordsUseFiveFieldsAndExplicitDefaultPixelModeYuv() {
        val records = intArrayOf(
            0, 5712, 4284, 0, 35, 1, 8160, 6120, 0, 35,
            2, 8160, 6120, 1, 35, // Maximum-resolution pixel mode is not this session.
            3, 8160, 6120, 2, 35, 4, 8160, 6120, 3, 35,
            5, 8160, 6120, 0, 0, 6, 8160, 6120, 0, 32, // 0 means RAW in Samsung's parser.
            7, 8160, 6120, 0, 33, 8, 8160, 6120, 0, 256,
            9, 16320, 12240, 0, 35, 10, 0, 6120, 0, 35,
        )
        assertEquals(listOf(CaptureResolution(5712, 4284, true), CaptureResolution(8160, 6120, true)),
            samsungHighresYuvResolutions(records))
    }

    @Test fun metadataLayoutsAreNeverGuessedFromDivisibility() {
        assertTrue(samsungHighresYuvResolutions(intArrayOf(35, 8160, 6120, 0)).isEmpty())
        assertTrue(samsungHighresYuvResolutions(intArrayOf(0, 8160, 6120, 0, 35, 0)).isEmpty())
        // Twenty integers are divisible by both record widths: select by key,
        // not length. Four five-field records must not become four-field YUV.
        val highres = intArrayOf(0, 5712, 4284, 0, 35, 1, 8160, 6120, 0, 35,
            2, 8160, 6120, 0, 35, 3, 5712, 4284, 0, 35)
        assertEquals(2, samsungHighresYuvResolutions(highres).size)
        assertTrue(samsungVendorYuvResolutions(highres).isEmpty())
    }

    @Test fun deviceLogicalMetadataAuthorizesExact24And50NotItsSmallOr200MegapixelRecords() {
        // Records observed in the user's logical camera metadata. Its physical
        // camera exposes empty high/mid-resolution maps, which caused v6 to skip
        // both candidates. Stream ID 20 is metadata, not a hardcoded camera choice.
        val highres = samsungHighresYuvResolutions(intArrayOf(
            20, 16320, 12240, 0, 35,
            20, 8160, 6120, 0, 35,
            20, 4080, 3060, 2, 35,
        ))
        val midHighres = samsungHighresYuvResolutions(intArrayOf(
            20, 5712, 4284, 0, 35,
            20, 4000, 3000, 2, 35,
        ))
        assertEquals(listOf(CaptureResolution(8160, 6120, true)), highres)
        assertEquals(listOf(CaptureResolution(5712, 4284, true)), midHighres)
        val caps = CapturePixelCapabilities(samsungPictureYuvSizes = highres + midHighres,
            samsungHighresYuvSizes = highres + midHighres)
        for (mode in highres + midHighres) {
            assertEquals(listOf(CapturePixelFormat.SAMSUNG_YUV_PICTURE, CapturePixelFormat.SAMSUNG_YUV_HIGHRES,
                CapturePixelFormat.JPEG), planCapturePixels(mode, caps, api = 37, enabled = true,
                cameraAvailable = true, processedHeicSave = true, samsungEnabled = true))
        }
    }
}
