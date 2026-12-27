package com.redisense.rediscan.feature.capture

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CornerModelPreloadTest {
    @After
    fun tearDown() {
        StillPreloadGuard.liveCameraActive = false
    }

    @Test
    fun preloadStillSkippedWhenLiveCameraActiveAndFlagSet() {
        StillPreloadGuard.liveCameraActive = true
        assertTrue(StillPreloadGuard.shouldSkip(skipIfLiveCameraActive = true))

        var gpuOrAssetTouched = false
        val ran = StillPreloadGuard.executeIfAllowed(skipIfLiveCameraActive = true) {
            gpuOrAssetTouched = true
        }
        assertFalse(ran)
        assertFalse(gpuOrAssetTouched)
    }

    @Test
    fun preloadStillRunsWhenLiveCameraInactiveOrFlagFalse() {
        StillPreloadGuard.liveCameraActive = false
        assertFalse(StillPreloadGuard.shouldSkip(skipIfLiveCameraActive = true))

        var ranCount = 0
        assertTrue(
            StillPreloadGuard.executeIfAllowed(skipIfLiveCameraActive = true) {
                ranCount++
            },
        )

        StillPreloadGuard.liveCameraActive = true
        assertFalse(StillPreloadGuard.shouldSkip(skipIfLiveCameraActive = false))
        assertTrue(
            StillPreloadGuard.executeIfAllowed(skipIfLiveCameraActive = false) {
                ranCount++
            },
        )
        assertTrue(ranCount == 2)
    }
}
