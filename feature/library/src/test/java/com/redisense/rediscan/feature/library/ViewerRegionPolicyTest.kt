package com.redisense.rediscan.feature.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerRegionPolicyTest {
    @Test fun centeredViewportIsExpandedAndClamped() {
        val region = region(zoom = 2f)
        assertEquals(ViewerRegion(200, 200, 800, 800, 1), region)
    }

    @Test fun positiveAndNegativePanMoveVisibleSourceWindowInOppositeDirections() {
        val positive = viewerRegion(2000, 2000, 1000f, 1000f, 1000f, 1000f, 2f, 100f, 0f)
        val negative = viewerRegion(2000, 2000, 1000f, 1000f, 1000f, 1000f, 2f, -100f, 0f)
        assertTrue(positive!!.left < negative!!.left)
        assertTrue(positive.right < negative.right)
    }

    @Test fun clipsAtEdgesAndReturnsNullWhenImageDoesNotIntersect() {
        val edge = viewerRegion(1000, 1000, 1000f, 1000f, 1000f, 1000f, 2f, -900f, 0f)
        assertEquals(650, edge!!.left)
        assertEquals(1000, edge.right)
        assertNull(viewerRegion(1000, 1000, 1000f, 1000f, 1000f, 1000f, 2f, 3000f, 0f))
    }

    @Test fun rejectsInvalidInputsAndUnzoomedViewer() {
        assertNull(region(zoom = 1f))
        assertNull(region(zoom = Float.NaN))
        assertNull(region(zoom = 2f, panX = Float.POSITIVE_INFINITY))
        assertNull(viewerRegion(0, 1000, 1000f, 1000f, 1000f, 1000f, 2f, 0f, 0f))
    }

    @Test fun usefulZoomKeepsNativePixelsWhileLowZoomCanUseCoarserDecode() {
        val coarse = viewerRegion(10_000, 10_000, 1000f, 1000f, 1000f, 1000f, 1.02f, 0f, 0f)!!
        val native = viewerRegion(10_000, 10_000, 1000f, 1000f, 1000f, 1000f, 5f, 0f, 0f)!!
        assertTrue(coarse.sampleSize > 1)
        assertEquals(1, native.sampleSize)
    }

    @Test fun tallViewportAndHugeSourceStayWithinDecodedPixelBudget() {
        val region = viewerRegion(
            Int.MAX_VALUE, Int.MAX_VALUE, 1000f, 20_000f, 1000f, 20_000f, 2f, 0f, 0f,
        )!!
        val decodedPixels = (region.right.toLong() - region.left + region.sampleSize - 1) / region.sampleSize *
            ((region.bottom.toLong() - region.top + region.sampleSize - 1) / region.sampleSize)
        assertTrue(region.sampleSize > 1)
        assertTrue(decodedPixels <= 8_000_000L)
    }

    private fun region(zoom: Float, panX: Float = 0f) =
        viewerRegion(1000, 1000, 1000f, 1000f, 1000f, 1000f, zoom, panX, 0f)
}
