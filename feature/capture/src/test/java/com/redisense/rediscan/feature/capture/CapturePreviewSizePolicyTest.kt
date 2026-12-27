package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapturePreviewSizePolicyTest {
    private val vga = CapturePreviewSize(640, 480)

    @Test
    fun invalidAdvertisedDimensionsAreIgnoredAndInvalidStillDimensionsUseFallback() {
        assertEquals(
            listOf(CapturePreviewSize(1920, 1080), vga),
            capturePreviewCandidates(
                listOf(CapturePreviewSize(0, 1080), CapturePreviewSize(1920, -1), CapturePreviewSize(1920, 1080)),
                stillWidth = 4000,
                stillHeight = 3000,
            ),
        )
        assertEquals(listOf(vga), capturePreviewCandidates(emptyList(), 0, 3000))
        assertFalse(CapturePreviewSize(0, 1920).fullHd)
    }

    @Test
    fun duplicateAdvertisedSizesAppearOnce() {
        val size = CapturePreviewSize(1920, 1080)
        assertEquals(listOf(size, vga), capturePreviewCandidates(listOf(size, size, size), 4000, 2250))
    }

    @Test
    fun portraitStillMatchesLandscapePreviewAspect() {
        val matching = CapturePreviewSize(1920, 1080)
        val lessSimilar = CapturePreviewSize(2560, 1280)
        assertEquals(
            listOf(matching, lessSimilar, vga),
            capturePreviewCandidates(listOf(lessSimilar, matching), stillWidth = 1080, stillHeight = 1920),
        )
    }

    @Test
    fun aspectMatchRanksAheadOfSmallerPixelCount() {
        val exactButLarger = CapturePreviewSize(2560, 1440)
        val smallerButWiderAspectDifference = CapturePreviewSize(1920, 1200)
        val baseline = CapturePreviewSize(1920, 1080)
        val candidates = capturePreviewCandidates(
            listOf(smallerButWiderAspectDifference, exactButLarger, baseline),
            stillWidth = 4000,
            stillHeight = 2250,
        )
        assertEquals(listOf(baseline, exactButLarger, smallerButWiderAspectDifference, vga), candidates)
    }

    @Test
    fun oversizedPreviewModesAreExcludedByPixelAndLongEdgeCaps() {
        val eligible = CapturePreviewSize(2560, 1440)
        val tooManyPixels = CapturePreviewSize(2560, 1600)
        val tooLong = CapturePreviewSize(3000, 1200)
        val candidates = capturePreviewCandidates(listOf(tooManyPixels, tooLong, eligible), 4000, 2250)
        assertEquals(listOf(eligible, vga), candidates)
        assertTrue(eligible.pixelCount <= 4_000_000L)
        assertTrue(tooManyPixels.pixelCount > 4_000_000L)
    }

    @Test
    fun fullHdCandidatesExclude720pAndReserveAdvertised1920By1080() {
        val baseline = CapturePreviewSize(1920, 1080)
        val close1 = CapturePreviewSize(1920, 1200)
        val close2 = CapturePreviewSize(2240, 1400)
        val close3 = CapturePreviewSize(2400, 1500)
        val candidates = capturePreviewCandidates(
            listOf(CapturePreviewSize(1280, 720), close1, close2, close3, baseline),
            stillWidth = 4000,
            stillHeight = 2500,
        )
        assertEquals(4, candidates.size)
        assertTrue(candidates.take(3).contains(baseline))
        assertFalse(CapturePreviewSize(1280, 720) in candidates)
        assertEquals(vga, candidates.last())
    }

    @Test
    fun withoutFullHdPicksBestMatching1080ShortSideAndKeepsLegacyFallback() {
        val belowFullHd = CapturePreviewSize(1600, 1200)
        assertEquals(
            listOf(belowFullHd, vga),
            capturePreviewCandidates(
                listOf(CapturePreviewSize(1280, 720), belowFullHd, CapturePreviewSize(640, 480)),
                stillWidth = 4000,
                stillHeight = 3000,
            ),
        )
    }

    @Test
    fun samsungFourByThreePrefers1440By1080Over1920By1440() {
        val p1440 = CapturePreviewSize(1440, 1080)
        val p1920 = CapturePreviewSize(1920, 1440)
        assertEquals(
            listOf(p1440, p1920, vga),
            capturePreviewCandidates(
                listOf(p1920, p1440),
                stillWidth = 4080,
                stillHeight = 3060,
            ),
        )
    }

    @Test
    fun dimensity8100FourByThreePicks1600By1200Over1920By1440And1280By960() {
        val p1920 = CapturePreviewSize(1920, 1440)
        val p1600 = CapturePreviewSize(1600, 1200)
        val p1280 = CapturePreviewSize(1280, 960)
        assertEquals(
            listOf(p1600, p1920, p1280, vga),
            capturePreviewCandidates(
                listOf(p1920, p1600, p1280),
                stillWidth = 4000,
                stillHeight = 3000,
            ),
        )
    }
}
