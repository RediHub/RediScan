package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MagnifierLoupeRenderTest {
    @Test fun allCornersAndEdgesKeepTheFocalPixelAtTheCrosshair() {
        val source = patternedBitmap(80, 60)
        try {
            for (focus in listOf(
                Offset(0f, 0f), Offset(80f, 0f), Offset(0f, 60f), Offset(80f, 60f),
                Offset(1f, 30f), Offset(79f, 30f), Offset(40f, 1f), Offset(40f, 59f),
                Offset(40f, 30f),
            )) assertSampling(source, focus)
        } finally { source.recycle() }
    }

    @Test fun smallBitmapKeepsTheSameZoomAndNeutralSpaceOutsideItsBounds() {
        val source = patternedBitmap(12, 8)
        try { assertSampling(source, Offset(6f, 4f)) } finally { source.recycle() }
    }

    private fun assertSampling(source: Bitmap, focus: Offset) {
        val result = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        try {
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr,
                Canvas(result.asImageBitmap()), Size(96f, 96f)) {
                drawMagnifierLoupe(source.asImageBitmap(), focus, 2f)
            }
            // Away from ring/crosshair: sample all four quadrants at a fixed zoom.
            for (dx in listOf(-14, -6, 6, 14)) for (dy in listOf(-14, -6, 6, 14)) {
                val sx = (focus.x + dx / 2f).toInt()
                val sy = (focus.y + dy / 2f).toInt()
                val inside = sx in 0 until source.width && sy in 0 until source.height
                val expected = if (inside)
                    source.getPixel(sx, sy) else 0xFF202124.toInt()
                val actual = result.getPixel(48 + dx, 48 + dy)
                if (!inside) assertEquals("outside bitmap stays neutral", expected, actual)
                else for (shift in listOf(24, 16, 8, 0)) {
                    // Filtering at a cell boundary can blend the neighboring source pixel.
                    val delta = kotlin.math.abs(((expected ushr shift) and 255) - ((actual ushr shift) and 255))
                    assertTrue("focus=$focus sample=($dx,$dy) channel=$shift delta=$delta", delta <= 8)
                }
            }
        } finally { result.recycle() }
    }

    private fun patternedBitmap(width: Int, height: Int) =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until height) for (x in 0 until width) {
                // 8px cells expose a window sliding inward or an axis being stretched.
                setPixel(x, y, android.graphics.Color.rgb(x / 8 * 20, y / 8 * 25, 90))
            }
        }
}
