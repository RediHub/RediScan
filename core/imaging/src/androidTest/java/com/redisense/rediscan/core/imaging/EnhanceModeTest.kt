package com.redisense.rediscan.core.imaging

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Real-device instrumented test — exercises the actual native enhance
 * pipeline (NativeImaging.applyEnhance). Should be green before wiring
 * enhance modes into CaptureViewModel.warpAndSave.
 */
@RunWith(AndroidJUnit4::class)
class EnhanceModeTest {

    private companion object {
        const val WIDTH = 400
        const val HEIGHT = 200
        const val BG_BRIGHT = 220
        const val BG_DARK = 90
        const val TEXT_VALUE = 20
    }

    /**
     * Background is a horizontal illumination gradient (shadow); text is a
     * fixed-dark thin stroke (5px, narrower than the ~15px Sauvola window —
     * a stroke wider than the window has no local contrast in its interior
     * and would trivially fail any local-threshold method, real text or
     * not; real ink strokes are thin for the same reason this needs to be).
     */
    private fun buildShadowGradientBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        for (y in 0 until HEIGHT) {
            for (x in 0 until WIDTH) {
                val bg = BG_BRIGHT - (BG_BRIGHT - BG_DARK) * x / (WIDTH - 1)
                val inStroke1 = x in 48..52 && y in 90..110 // bright-side text
                val inStroke2 = x in 348..352 && y in 90..110 // dark-side text
                val value = if (inStroke1 || inStroke2) TEXT_VALUE else bg
                bmp.setPixel(x, y, Color.rgb(value, value, value))
            }
        }
        return bmp
    }

    private fun meanLuma(bitmap: Bitmap, xRange: IntRange): Double {
        var sum = 0.0
        var count = 0
        for (y in 0 until bitmap.height) {
            for (x in xRange) {
                val pixel = bitmap.getPixel(x, y)
                sum += 0.299 * Color.red(pixel) + 0.587 * Color.green(pixel) + 0.114 * Color.blue(pixel)
                count++
            }
        }
        return sum / count
    }

    private fun luma(pixel: Int): Double =
        0.299 * Color.red(pixel) + 0.587 * Color.green(pixel) + 0.114 * Color.blue(pixel)

    private fun lumaStdDev(bitmap: Bitmap, left: Int, top: Int, width: Int, height: Int): Double {
        var sum = 0.0
        var squared = 0.0
        val count = width * height
        for (y in top until top + height) for (x in left until left + width) {
            val value = luma(bitmap.getPixel(x, y))
            sum += value
            squared += value * value
        }
        val mean = sum / count
        return kotlin.math.sqrt((squared / count - mean * mean).coerceAtLeast(0.0))
    }

    @Test
    fun applyEnhance_blackAndWhite_sauvolaHandlesShadowedBackground() {
        val bitmap = buildShadowGradientBitmap()

        val ok = NativeImaging.applyEnhance(bitmap, EnhanceMode.BLACK_AND_WHITE.nativeValue)
        assertTrue("applyEnhance returned false — check Logcat tag rediscan_imaging", ok)

        // Text: black at both ends. Background: white at both ends — the
        // property a global-Otsu threshold fails (dark-side background
        // would go solid black since it's below one global cutoff).
        assertTrue("bright-side text should be black", Color.red(bitmap.getPixel(50, 100)) < 128)
        assertTrue("dark-side text should be black", Color.red(bitmap.getPixel(350, 100)) < 128)
        assertTrue("bright-side background should be white", Color.red(bitmap.getPixel(100, 100)) > 128)
        assertTrue("dark-side background should be white", Color.red(bitmap.getPixel(300, 100)) > 128)

        bitmap.recycle()
    }

    @Test
    fun applyEnhance_grayscale_producesAchromaticOutput() {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        for (y in 0 until 64) {
            for (x in 0 until 64) {
                bitmap.setPixel(x, y, Color.rgb(x * 4, y * 4, (x + y) * 2))
            }
        }

        val ok = NativeImaging.applyEnhance(bitmap, EnhanceMode.GRAYSCALE.nativeValue)
        assertTrue("applyEnhance returned false — check Logcat tag rediscan_imaging", ok)

        val tolerance = 2
        for (y in 0 until 64 step 8) {
            for (x in 0 until 64 step 8) {
                val pixel = bitmap.getPixel(x, y)
                val r = Color.red(pixel)
                val g = Color.green(pixel)
                val b = Color.blue(pixel)
                assertTrue(
                    "($x,$y) not achromatic: r=$r g=$g b=$b",
                    abs(r - g) <= tolerance && abs(g - b) <= tolerance,
                )
            }
        }

        bitmap.recycle()
    }

    @Test
    fun applyEnhance_documentColor_flattensIllumination() {
        val before = buildShadowGradientBitmap()
        val lumaBrightBefore = meanLuma(before, 0 until 30) // avoid the text rects
        val lumaDarkBefore = meanLuma(before, 370 until 400)
        val diffBefore = abs(lumaBrightBefore - lumaDarkBefore)

        val after = buildShadowGradientBitmap()
        val ok = NativeImaging.applyEnhance(after, EnhanceMode.MAGIC_COLOR.nativeValue)
        assertTrue("applyEnhance returned false — check Logcat tag rediscan_imaging", ok)

        val lumaBrightAfter = meanLuma(after, 0 until 30)
        val lumaDarkAfter = meanLuma(after, 370 until 400)
        val diffAfter = abs(lumaBrightAfter - lumaDarkAfter)

        assertTrue(
            "expected illumination-normalize to shrink the bright/dark gap: before=$diffBefore after=$diffAfter",
            diffAfter < diffBefore,
        )

        before.recycle()
        after.recycle()
    }

    @Test
    fun applyEnhance_documentColor_flattensShadowWithoutLosingColoredThinInkOrAmplifyingPaperNoise() {
        val width = 480
        val height = 320
        val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val random = java.util.Random(41)
        for (y in 0 until height) for (x in 0 until width) {
            val paper = 125 + (105 * x / (width - 1))
            val noise = if (x in 250..300 && y in 80..230) random.nextInt(11) - 5 else 0
            val faintShowThrough = if (x == 335 && y in 120..200) 14 else 0
            source.setPixel(x, y, Color.rgb(paper + noise - faintShowThrough,
                paper + noise - faintShowThrough, paper + noise - faintShowThrough))
        }
        // One-pixel black handwriting and a fine blue pen stroke on both sides of
        // the shadow gradient. Their position and hue must survive normalization.
        for (y in 50 until 270) {
            source.setPixel(42, y, Color.rgb(28, 28, 28))
            source.setPixel(438, y, Color.rgb(28, 28, 28))
            source.setPixel(70, y, Color.rgb(35, 75, 145))
            source.setPixel(410, y, Color.rgb(35, 75, 145))
        }
        try {
            val beforeGap = abs(meanLuma(source, 0..15) - meanLuma(source, width - 16 until width))
            val paperNoiseBefore = lumaStdDev(source, 260, 100, 24, 80)
            assertTrue(NativeImaging.applyEnhance(source, EnhanceMode.MAGIC_COLOR.nativeValue))
            val afterGap = abs(meanLuma(source, 0..15) - meanLuma(source, width - 16 until width))
            val paperNoiseAfter = lumaStdDev(source, 260, 100, 24, 80)
            assertTrue("paper shadow gradient remains: before=$beforeGap after=$afterGap", afterGap < beforeGap * 0.55)
            assertTrue("paper noise was locally amplified: before=$paperNoiseBefore after=$paperNoiseAfter",
                paperNoiseAfter <= paperNoiseBefore * 1.8 + 1.0)

            for ((x, nearbyPaperX) in listOf(42 to 45, 438 to 435)) {
                assertTrue("thin black stroke disappeared at x=$x",
                    luma(source.getPixel(nearbyPaperX, 150)) - luma(source.getPixel(x, 150)) > 24)
            }
            for ((x, nearbyPaperX) in listOf(70 to 73, 410 to 407)) {
                val ink = source.getPixel(x, 150)
                assertTrue("blue handwriting hue shifted at x=$x", Color.blue(ink) > Color.green(ink) + 20)
                assertTrue("blue handwriting lost local contrast at x=$x",
                    luma(source.getPixel(nearbyPaperX, 150)) - luma(ink) > 22)
            }
            val showThroughBefore = luma(Color.rgb(200, 200, 200)) - luma(Color.rgb(186, 186, 186))
            val showThroughAfter = luma(source.getPixel(334, 150)) - luma(source.getPixel(335, 150))
            assertTrue("faint show-through was over-amplified: before=$showThroughBefore after=$showThroughAfter",
                showThroughAfter in 0.0..(showThroughBefore * 2.0 + 2.0))
            // The illumination map is global and smoothly interpolated; processing
            // strip edges must not create an artificial horizontal jump.
            for (x in 120..360 step 30) {
                assertTrue("strip seam at x=$x",
                    abs(luma(source.getPixel(x, 255)) - luma(source.getPixel(x, 256))) <= 1.0)
            }
        } finally {
            source.recycle()
        }
    }
}
