package com.redisense.rediscan.core.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Real-device instrumented test — exercises the actual JNI + OpenCV `.so`,
 * not something Robolectric can fake cheaply. This is the Batch-1 gate: the
 * riskiest plumbing in the batch is the Kotlin<->C++ boundary, so this must
 * be green before any UI work is built on top of it.
 *
 * Draws a skewed quadrilateral with a uniquely-colored marker at each corner
 * (TL=red, TR=green, BR=blue, BL=yellow), warps it, and checks each output
 * corner recovers the right color. This is what actually catches a shear or
 * swapped-corner-order bug — the Batch-1 analog of SPEC.md's rowStride test
 * (that one applies once ImageAnalysis/YUV planes exist, in a later batch).
 */
@RunWith(AndroidJUnit4::class)
class NativeImagingWarpTest {

    private companion object {
        const val SRC_WIDTH = 800
        const val SRC_HEIGHT = 600
        const val MARKER_RADIUS = 40f
        const val COLOR_TOLERANCE = 60 // per-channel; interpolation + AA near edges

        // Deliberately skewed, not axis-aligned — a bug that only breaks on
        // a perfect rectangle wouldn't be caught here.
        val TL = PointF(150f, 80f)
        val TR = PointF(650f, 120f)
        val BR = PointF(600f, 520f)
        val BL = PointF(100f, 480f)

        const val COLOR_TL = Color.RED
        const val COLOR_TR = Color.GREEN
        const val COLOR_BR = Color.BLUE
        const val COLOR_BL = Color.YELLOW
    }

    private fun buildSourceBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(SRC_WIDTH, SRC_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)

        val quadPaint = Paint().apply { color = Color.WHITE }
        val path = Path().apply {
            moveTo(TL.x, TL.y)
            lineTo(TR.x, TR.y)
            lineTo(BR.x, BR.y)
            lineTo(BL.x, BL.y)
            close()
        }
        canvas.drawPath(path, quadPaint)

        val markerPaint = Paint()
        for ((point, color) in listOf(TL to COLOR_TL, TR to COLOR_TR, BR to COLOR_BR, BL to COLOR_BL)) {
            markerPaint.color = color
            canvas.drawCircle(point.x, point.y, MARKER_RADIUS, markerPaint)
        }
        return bmp
    }

    private fun assertChannelClose(expected: Int, actual: Int, label: String) {
        val dr = abs(Color.red(expected) - Color.red(actual))
        val dg = abs(Color.green(expected) - Color.green(actual))
        val db = abs(Color.blue(expected) - Color.blue(actual))
        assertTrue(
            "$label: expected ~#${Integer.toHexString(expected)}, got #${Integer.toHexString(actual)} " +
                "(dr=$dr dg=$dg db=$db, tolerance=$COLOR_TOLERANCE)",
            dr <= COLOR_TOLERANCE && dg <= COLOR_TOLERANCE && db <= COLOR_TOLERANCE,
        )
    }

    @Test
    fun warpBitmap_recoversCornersInRightPlaces_withNoShear() {
        val quad = Quad(topLeft = TL, topRight = TR, bottomRight = BR, bottomLeft = BL)
        // Sizing formula itself (v1 naive + v2 vanishing-point recovery) is
        // verified separately in QuadTest — this test's job is the JNI/OpenCV
        // warp boundary (shear, corner order), so just a sanity bound here.
        val size = quad.outputSize(SRC_WIDTH, SRC_HEIGHT)
        assertTrue("width", size.width > 0)
        assertTrue("height", size.height > 0)

        val src = buildSourceBitmap()
        val dst = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)

        val ok = NativeImaging.warpBitmap(src, dst, quad.toFloatArray())
        assertTrue("warpBitmap returned false — check Logcat tag rediscan_imaging", ok)

        val inset = 8
        assertChannelClose(COLOR_TL, dst.getPixel(inset, inset), "top-left")
        assertChannelClose(COLOR_TR, dst.getPixel(size.width - 1 - inset, inset), "top-right")
        assertChannelClose(COLOR_BR, dst.getPixel(size.width - 1 - inset, size.height - 1 - inset), "bottom-right")
        assertChannelClose(COLOR_BL, dst.getPixel(inset, size.height - 1 - inset), "bottom-left")

        src.recycle()
        dst.recycle()
    }

    @Test
    fun warpBitmap_rejectsWrongBitmapConfig() {
        val quad = Quad.defaultInset(SRC_WIDTH, SRC_HEIGHT)
        val src = Bitmap.createBitmap(SRC_WIDTH, SRC_HEIGHT, Bitmap.Config.RGB_565)
        val dst = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)

        val ok = NativeImaging.warpBitmap(src, dst, quad.toFloatArray())
        assertTrue("expected warpBitmap to reject a non-ARGB_8888 source, not crash", !ok)

        src.recycle()
        dst.recycle()
    }
}
