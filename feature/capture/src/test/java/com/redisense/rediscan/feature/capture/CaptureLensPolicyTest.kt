package com.redisense.rediscan.feature.capture

import org.junit.Assert.*
import org.junit.Test

class CaptureLensPolicyTest {
    @Test fun highResolutionCaptureUsesWideWhileNormalCaptureRetainsSwitching() {
        assertEquals("5", wideLensForResolution(CaptureResolution(8160, 6120, true), "5"))
        assertEquals("5", wideLensForResolution(CaptureResolution(5712, 4284, true), "5"))
        assertNull(wideLensForResolution(CaptureResolution(4080, 3060), "5"))
        assertNull(wideLensForResolution(CaptureResolution(8160, 6120, true), null))
        assertNull(wideLensForResolution(null, "5"))
    }

    @Test fun mainSensorSelectionDoesNotConfuseTelephotoOrUltrawideForWide() {
        val sensors = listOf(SensorCandidate("2", 24.5, 2.2), SensorCandidate("5", 71.9, 6.25), SensorCandidate("6", 10.0, 7.0))
        assertEquals("5", selectMainSensor(sensors, 6.25))
    }

    @Test fun highResolutionCandidatesAndCacheIdentityCarryTheSamePhysicalLens() {
        val normal = CaptureResolution(4080, 3060)
        val full = CaptureResolution(8160, 6120, true)
        val capabilities = CapturePixelCapabilities(publicYuvSizes = listOf(normal), samsungPictureYuvSizes = listOf(full))
        val pinned = yuvCompatibilityCandidates(capabilities, "5")
        assertNull(pinned.first().physicalCameraId)
        assertEquals("5", pinned.last().physicalCameraId)
        assertNotEquals(yuvCompatibilityCacheKey("device", "firmware", "0", pinned),
            yuvCompatibilityCacheKey("device", "firmware", "0", yuvCompatibilityCandidates(capabilities)))
        assertNotEquals(pinned.last().cacheId, pinned.last().copy(physicalCameraId = "2").cacheId)
    }

    @Test fun compatibilityCheckIncludesTwoAndNominalFiftyButExcludesPreviewAndLargerModes() {
        assertTrue(isCompatibilityTestSize(CaptureResolution(1920, 1080)))
        assertTrue(isCompatibilityTestSize(CaptureResolution(2000, 1000)))
        assertTrue(isCompatibilityTestSize(CaptureResolution(8160, 6120)))
        assertTrue(isCompatibilityTestSize(CaptureResolution(8192, 6144)))
        assertFalse(isCompatibilityTestSize(CaptureResolution(640, 480)))
        assertFalse(isCompatibilityTestSize(CaptureResolution(1999, 1000)))
        assertFalse(isCompatibilityTestSize(CaptureResolution(9200, 6900)))
        assertFalse(isCompatibilityTestSize(CaptureResolution(16320, 12240)))
    }
}
