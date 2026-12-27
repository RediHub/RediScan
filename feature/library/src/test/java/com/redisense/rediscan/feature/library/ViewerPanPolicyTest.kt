package com.redisense.rediscan.feature.library

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerPanPolicyTest {
    @Test
    fun clampsPortraitAndLandscapeAxesAgainstFittedImageBounds() {
        // Portrait viewport: the fitted landscape image is narrower, so horizontal pan is zero.
        assertEquals(
            Offset(0f, 250f),
            constrainViewerPan(200f, 500f, 400f, 500f, 2f, Offset(90f, 500f)),
        )
        // Landscape viewport: the fitted portrait image is shorter, so vertical pan is zero.
        assertEquals(
            Offset(-250f, 0f),
            constrainViewerPan(500f, 200f, 500f, 400f, 2f, Offset(-500f, 90f)),
        )
    }

    @Test
    fun centeredAtUnitZoomAndWhenScaledImageStillFits() {
        assertEquals(Offset.Zero, constrainViewerPan(300f, 500f, 400f, 600f, 1f, Offset(80f, -90f)))
        assertEquals(Offset.Zero, constrainViewerPan(300f, 500f, 400f, 600f, 1.1f, Offset(80f, -90f)))
    }

    @Test
    fun recomputesBoundsAfterViewportResizeAndRejectsInvalidGeometry() {
        assertEquals(Offset(0f, 300f), constrainViewerPan(300f, 600f, 600f, 600f, 2f, Offset(50f, 500f)))
        assertEquals(Offset(100f, 300f), constrainViewerPan(300f, 600f, 400f, 600f, 2f, Offset(500f, 500f)))
        assertEquals(Offset(650f, 1400f), constrainViewerPan(300f, 600f, 200f, 200f, 5f, Offset(1000f, 2000f)))
        assertEquals(Offset.Zero, constrainViewerPan(300f, 600f, 0f, 500f, 2f, Offset(50f, 50f)))
        assertEquals(Offset.Zero, constrainViewerPan(300f, 600f, 400f, 500f, Float.NaN, Offset(50f, 50f)))
    }
}
