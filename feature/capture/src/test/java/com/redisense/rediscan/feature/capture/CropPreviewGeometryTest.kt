package com.redisense.rediscan.feature.capture

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CropPreviewGeometryTest {
    @Test
    fun knownAspectFitRectanglesReserveHandleSpaceInPortraitLandscapeAndSquareViewports() {
        val cases = listOf(
            Triple(360f,700f,Rect(24f,246f,336f,454f)),
            Triple(700f,360f,Rect(116f,24f,584f,336f)),
            Triple(500f,500f,Rect(24f,99.33333f,476f,400.66666f)),
            Triple(900f,520f,Rect(96f,24f,804f,496f)),
        )
        for ((width,height,expected) in cases) {
            val actual = cropPreviewFitRect(width,height,1200f,800f,24f)
            assertEquals(expected.left,actual.left,.001f)
            assertEquals(expected.top,actual.top,.001f)
            assertEquals(expected.right,actual.right,.001f)
            assertEquals(expected.bottom,actual.bottom,.001f)
        }
    }

    @Test
    fun reservesHandleRadiusAroundTheEntireImageWhenViewportAllowsIt() {
        val boxWidth = 420f
        val boxHeight = 760f
        val rect = cropPreviewFitRect(boxWidth, boxHeight, 1000f, 1500f, 24f)

        assertTrue(rect.left >= 24f)
        assertTrue(rect.top >= 24f)
        assertTrue(boxWidth - rect.right >= 24f)
        assertTrue(boxHeight - rect.bottom >= 24f)
        assertEquals(2f / 3f, rect.width / rect.height, 0.001f)
        assertTrue(rect.left <= boxWidth / 2f && rect.right >= boxWidth / 2f)
        assertTrue(rect.top <= boxHeight / 2f && rect.bottom >= boxHeight / 2f)
    }

    @Test
    fun tinyAndInvalidDimensionsNeverProduceNonfiniteGeometry() {
        val tiny = cropPreviewFitRect(12f, 9f, 400f, 600f, 24f)
        assertFinite(tiny)
        assertTrue(tiny.left >= 0f && tiny.top >= 0f)
        assertTrue(tiny.right <= 12f && tiny.bottom <= 9f)
        assertTrue(tiny.width >= 0f && tiny.height >= 0f)

        val invalid = listOf(
            cropPreviewFitRect(0f, 100f, 50f, 80f, 24f),
            cropPreviewFitRect(100f, Float.NaN, 50f, 80f, 24f),
            cropPreviewFitRect(100f, 80f, Float.POSITIVE_INFINITY, 80f, 24f),
            cropPreviewFitRect(100f, 80f, 50f, 0f, 24f),
            cropPreviewFitRect(100f, 80f, 50f, 80f, Float.NaN),
        )
        for (rect in invalid) {
            assertEquals(Rect.Zero, rect)
            assertFinite(rect)
        }
    }

    private fun assertFinite(rect: Rect) {
        assertTrue(rect.left.isFinite())
        assertTrue(rect.top.isFinite())
        assertTrue(rect.right.isFinite())
        assertTrue(rect.bottom.isFinite())
    }

}
