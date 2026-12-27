package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class CaptureResolutionTest {
    @Test fun experimentIsExplicitlyGatedAndMemoryBounded() {
        val mode = CaptureResolution(8160, 6120, vendorOnly = true)
        assertTrue(mode.canAttemptSamsungStream(true, 37, true))
        assertFalse(mode.canAttemptSamsungStream(false, 37, true))
        assertFalse(mode.canAttemptSamsungStream(true, 32, true))
        assertFalse(mode.canAttemptSamsungStream(true, 37, false))
        assertFalse(CaptureResolution(16320, 12240, true).canAttemptSamsungStream(true, 37, true))
        assertFalse(CaptureResolution(8160, 6120).canAttemptSamsungStream(true, 37, true))
        assertEquals(131072L, SAMSUNG_EXPERIMENTAL_PICTURE_USE_CASE)
    }

    @Test fun smallerImagesAndMatchingMarketingLabelsAreNotAccepted() {
        val mode = CaptureResolution(8160, 6120, true)
        assertTrue(mode.matchesExactDimensions(8160, 6120))
        assertTrue(mode.matchesExactDimensions(6120, 8160))
        assertFalse(mode.matchesExactDimensions(4080, 3060))
        assertFalse(mode.matchesExactDimensions(8192, 6144))
        assertFalse(mode.matchesExactDimensions(-1, -1))
        assertTrue(CaptureResolution(5712, 4284, true).matchesExactDimensions(5712, 4284))
    }

    @Test fun samsungModesAreExactButNotCaptureOptions() {
        val modes = samsungVendorResolutions(intArrayOf(
            33, 16320, 12240, 0, 33, 8160, 6120, 0, 33, 5712, 4284, 0,
            33, 8160, 4592, 0, 32, 8160, 6120, 0, 33, 4080, 3060, 0,
            33, 8160, 6120, 0,
        ))
        assertEquals(listOf("50M", "24M"), modes.map { it.displayLabel })
        assertEquals(49_939_200L, modes.first().pixelCount)
        assertTrue(modes.all { it.vendorOnly && it.unavailableReason != null })
        assertNull(CaptureResolution(8160, 6120).unavailableReason)
    }

    @Test fun malformedVendorMetadataDoesNotBecomeAnOption() {
        assertTrue(samsungVendorResolutions(intArrayOf(33, -8160, -6120, 0, 33, 10)).isEmpty())
        assertTrue(samsungVendorResolutions(intArrayOf(33, 8160, 6120, 1)).isEmpty())
        assertEquals("12M", CaptureResolution(4080, 3060).displayLabel)
    }

    @Test fun mainSelectionDoesNotPickUltrawideOrTelephoto() {
        assertEquals("5", selectMainSensor(listOf(
            SensorCandidate("2", 5.712 * 4.284, 2.2),
            SensorCandidate("6", 3.648 * 2.736, 7.0),
            SensorCandidate("5", 9.792 * 7.344, 6.25),
        ), 6.25))
        assertNull(selectMainSensor(emptyList(), 0.0))
    }
}
