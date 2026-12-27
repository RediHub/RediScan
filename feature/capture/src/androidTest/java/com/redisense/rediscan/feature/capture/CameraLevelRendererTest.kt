package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class CameraLevelRendererTest {
    private companion object {
        const val TEST_DENSITY = 3f
        const val BITMAP_SIZE_PX = 600
    }

    @Test
    fun uprightGuideRendersPolicyThresholdAndCenteredPitchCue() {
        val bitmap = Bitmap.createBitmap(BITMAP_SIZE_PX, BITMAP_SIZE_PX, Bitmap.Config.ARGB_8888)
        try {
            val policy = CameraLevelPolicy()
            val state = policy.update(gravityZ(1f), 0)!!
            assertEquals(1, state.pitchRung)
            draw(bitmap, state)
            assertStrokeColor("aligned horizon should be warm yellow", 0xFFF2D179.toInt(), dpPixel(bitmap, 140, 100))
            assertStrokeColor("aligned first ladder rung should be bright green", 0xFFA8FF00.toInt(), dpPixel(bitmap, 100, 95))
            assertStrokeColor("second ladder rung stays white", 0xFFEEEEEE.toInt(), dpPixel(bitmap, 100, 90))
            assertAlphaNear("selected green rung is opaque", 255, dpPixel(bitmap, 100, 95))
            assertAlphaNear("white rung uses 80% alpha", 204, dpPixel(bitmap, 100, 90))
            assertTrue("fixed ring should remain visible", Color.alpha(dpPixel(bitmap, 100, 70)) > 150)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun gravityZBandsSelectOneSignedRungAtEachExactBoundary() {
        val bitmap = Bitmap.createBitmap(BITMAP_SIZE_PX, BITMAP_SIZE_PX, Bitmap.Config.ARGB_8888)
        try {
            val policy = CameraLevelPolicy()
            for ((z, rung) in listOf(
                0.499f to 0, 0.5f to 1, 1.499f to 1, 1.5f to 2,
                2.499f to 2, 2.5f to 3, 3.5f to 3, 3.501f to 0,
            )) {
                val state = policy.update(gravityZ(z), 0)!!
                assertEquals("z=$z m/s² rung", rung, state.pitchRung)
                bitmap.eraseColor(Color.TRANSPARENT)
                draw(bitmap, state)
                for (tick in 1..3) {
                    val reached = tick == rung
                    val color = if (reached) 0xFFA8FF00.toInt() else 0xFFEEEEEE.toInt()
                    val y = 100 - tick * 5
                    assertStrokeColor("z=$z +rung $tick", color, dpPixel(bitmap, 100, y))
                    assertAlphaNear("z=$z +rung $tick opacity", if (reached) 255 else 204,
                        dpPixel(bitmap, 100, y))
                    assertStrokeColor("z=$z -rung $tick stays white", 0xFFEEEEEE.toInt(),
                        dpPixel(bitmap, 100, 100 + tick * 5))
                    assertAlphaNear("z=$z -rung $tick opacity", 204,
                        dpPixel(bitmap, 100, 100 + tick * 5))
                }
                assertEquals("moving pitch marker is absent", Color.TRANSPARENT, dpPixel(bitmap, 100, 93))
            }

            policy.reset()
            for ((z, rung) in listOf(
                -0.499f to 0, -0.5f to -1, -1.499f to -1, -1.5f to -2,
                -2.499f to -2, -2.5f to -3, -3.5f to -3, -3.501f to 0,
            )) {
                val state = policy.update(gravityZ(z), 0)!!
                assertEquals("z=$z m/s² rung", rung, state.pitchRung)
                bitmap.eraseColor(Color.TRANSPARENT)
                draw(bitmap, state)
                for (tick in 1..3) {
                    val reached = -tick == rung
                    val color = if (reached) 0xFFA8FF00.toInt() else 0xFFEEEEEE.toInt()
                    val y = 100 + tick * 5
                    assertStrokeColor("z=$z -rung $tick", color, dpPixel(bitmap, 100, y))
                    assertAlphaNear("z=$z -rung $tick opacity", if (reached) 255 else 204,
                        dpPixel(bitmap, 100, y))
                    assertStrokeColor("z=$z +rung $tick stays white", 0xFFEEEEEE.toInt(),
                        dpPixel(bitmap, 100, 100 - tick * 5))
                    assertAlphaNear("z=$z +rung $tick opacity", 204,
                        dpPixel(bitmap, 100, 100 - tick * 5))
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun centeredPitchCueIsLongYellowAndGaugeHorizontalIndependentOfRoll() {
        val bitmap = Bitmap.createBitmap(BITMAP_SIZE_PX, BITMAP_SIZE_PX, Bitmap.Config.ARGB_8888)
        try {
            val policy = CameraLevelPolicy()
            val centered = policy.update(gravityZ(0.49f, rollDegrees = 40f), 0)!!
            assertTrue(centered.pitchCentered)
            assertTrue("pitch centering is independent of roll alignment", !centered.rollAligned)
            assertEquals(0, centered.pitchRung)
            draw(bitmap, centered)
            assertStrokeColor("center cue is yellow", 0xFFF2D179.toInt(), dpPixel(bitmap, 106, 100))
            assertAlphaNear("centered yellow cue uses 80% alpha", 204, dpPixel(bitmap, 106, 100))
            assertEquals("center cue ends at the 13dp second-rung length", Color.TRANSPARENT,
                dpPixel(bitmap, 108, 100))

            bitmap.eraseColor(Color.TRANSPARENT)
            policy.reset()
            // Separate the horizon from the short cue's endpoint when checking alpha;
            // overlapping translucent strokes correctly composite to a higher opacity.
            val outside = policy.update(gravityZ(0.5f, rollDegrees = 40f), 0)!!
            assertTrue("0.5 m/s² is outside the centered Z band", !outside.pitchCentered)
            draw(bitmap, outside)
            assertStrokeColor("uncentered cue is short and white", 0xFFEEEEEE.toInt(), dpPixel(bitmap, 103, 100))
            assertAlphaNear("white center cue uses 80% alpha", 204, dpPixel(bitmap, 103, 100))
            assertEquals("short cue ends at 7dp", Color.TRANSPARENT, dpPixel(bitmap, 105, 100))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun uprightGaugeRotatesRungsAndRingForLandscapeHeldPhone() {
        val bitmap = Bitmap.createBitmap(BITMAP_SIZE_PX, BITMAP_SIZE_PX, Bitmap.Config.ARGB_8888)
        try {
            val state = CameraLevelPolicy().update(gravityZ(1f, landscapeSide = 1), 0)!!
            assertEquals(90, state.uprightRotationDegrees)
            assertEquals(1, state.pitchRung)
            draw(bitmap, state)
            assertStrokeColor("landscape ladder rung is vertical", 0xFFA8FF00.toInt(), dpPixel(bitmap, 105, 100))
            assertAlphaNear("landscape green rung is opaque", 255, dpPixel(bitmap, 105, 100))
            assertTrue("rotated ring remains visible", Color.alpha(dpPixel(bitmap, 130, 100)) > 150)
            assertEquals("positive landscape turn places ring gap at the bottom", Color.TRANSPARENT,
                dpPixel(bitmap, 103, 130))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun uprightGaugeAndRingGapRotateForReverseLandscapeSide() {
        val bitmap = Bitmap.createBitmap(BITMAP_SIZE_PX, BITMAP_SIZE_PX, Bitmap.Config.ARGB_8888)
        try {
            val state = CameraLevelPolicy().update(gravityZ(1f, landscapeSide = -1), 0)!!
            assertEquals(-90, state.uprightRotationDegrees)
            assertEquals(1, state.pitchRung)
            draw(bitmap, state)
            assertStrokeColor("reverse landscape ladder rung is vertical", 0xFFA9FF2C.toInt(), dpPixel(bitmap, 95, 100))
            assertAlphaNear("reverse landscape green rung is opaque", 255, dpPixel(bitmap, 95, 100))
            assertTrue("reverse rotated ring remains visible", Color.alpha(dpPixel(bitmap, 130, 100)) > 150)
            assertEquals("reverse landscape turn places ring gap at the top", Color.TRANSPARENT,
                dpPixel(bitmap, 103, 70))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun flatGuideMovesOnePlusAndMergesTargetsWhenAligned() {
        val bitmap = Bitmap.createBitmap(BITMAP_SIZE_PX, BITMAP_SIZE_PX, Bitmap.Config.ARGB_8888)
        try {
            draw(
                bitmap,
                CameraLevelState(
                    mode = CameraLevelMode.FLAT,
                    rollDegrees = 0f,
                    pitchDegrees = 0f,
                    flatOffsetX = 1f,
                    flatOffsetY = 0f,
                    rollAligned = false,
                    flatAligned = false,
                    pitchCentered = false,
                ),
            )
            assertStrokeColor("moving plus should follow flat offset", 0xFFFCFCFC.toInt(), dpPixel(bitmap, 128, 100))
            assertStrokeColor("fixed target remains at center", 0xFFFCFCFC.toInt(), dpPixel(bitmap, 100, 100))

            bitmap.eraseColor(Color.TRANSPARENT)
            draw(
                bitmap,
                CameraLevelState(
                    mode = CameraLevelMode.FLAT,
                    rollDegrees = 0f,
                    pitchDegrees = 0f,
                    flatOffsetX = 0.02f,
                    flatOffsetY = -0.02f,
                    rollAligned = false,
                    flatAligned = true,
                    pitchCentered = false,
                ),
            )
            assertStrokeColor("aligned merged plus should be yellow", 0xFFFFCB0C.toInt(), dpPixel(bitmap, 100, 100))
            assertStrokeColor("aligned ring should be yellow", 0xFFFFCB0C.toInt(), dpPixel(bitmap, 100, 70))
            assertEquals("aligned mode must not draw a second offset plus", Color.TRANSPARENT, dpPixel(bitmap, 128, 100))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun exportsFourGuideStatesForVisualReview() {
        val outputDir = requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext.externalCacheDir)
        val samples = listOf(
            "tilted-pitch-green" to state(CameraLevelMode.UPRIGHT, roll = 9f, pitch = 10f,
                rollAligned = false, pitchCentered = false, pitchRung = 2),
            "level-yellow" to state(CameraLevelMode.UPRIGHT, roll = 0f, pitch = 0f,
                rollAligned = true, pitchCentered = true),
            "flat-unlevel" to state(CameraLevelMode.FLAT, flatX = 0.8f, flatY = -0.55f),
            "flat-aligned" to state(CameraLevelMode.FLAT, flatAligned = true),
        )
        for ((name, levelState) in samples) {
            val bitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.BLACK)
                drawCameraLevelOverlay(canvas, 1080f, 1920f, 3f, levelState)
                val file = File(outputDir, "camera-level-$name.png")
                FileOutputStream(file).use { stream ->
                    assertTrue("could not encode $name", bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                }
                Log.i("CameraLevelRendererTest", "wrote ${file.absolutePath}")
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun state(
        mode: CameraLevelMode,
        roll: Float = 0f,
        pitch: Float = 0f,
        flatX: Float = 0f,
        flatY: Float = 0f,
        rollAligned: Boolean = false,
        flatAligned: Boolean = false,
        pitchCentered: Boolean = false,
        uprightRotation: Int = 0,
        pitchRung: Int = 0,
    ) = CameraLevelState(mode, roll, pitch, flatX, flatY, rollAligned, flatAligned, pitchCentered,
        uprightRotation, pitchRung)

    private fun gravityZ(
        z: Float,
        rollDegrees: Float = 0f,
        landscapeSide: Int = 0,
    ): LevelGravity {
        val roll = Math.toRadians(rollDegrees.toDouble())
        val horizontal = kotlin.math.sqrt(9.80665f * 9.80665f - z * z)
        val x = when {
            landscapeSide > 0 -> horizontal
            landscapeSide < 0 -> -horizontal
            else -> horizontal * sin(roll).toFloat()
        }
        val y = if (landscapeSide == 0) horizontal * cos(roll).toFloat() else 0f
        return LevelGravity(x, y, z)
    }

    private fun assertStrokeColor(message: String, expected: Int, actual: Int) {
        assertTrue("$message should be visible; alpha=${Color.alpha(actual)}", Color.alpha(actual) >= 160)
        assertTrue("$message red expected=${Color.red(expected)} actual=${Color.red(actual)}",
            abs(Color.red(expected) - Color.red(actual)) <= 2)
        assertTrue("$message green expected=${Color.green(expected)} actual=${Color.green(actual)}",
            abs(Color.green(expected) - Color.green(actual)) <= 2)
        assertTrue("$message blue expected=${Color.blue(expected)} actual=${Color.blue(actual)}",
            abs(Color.blue(expected) - Color.blue(actual)) <= 2)
    }

    private fun assertAlphaNear(message: String, expected: Int, actual: Int) {
        assertTrue("$message expected=$expected actual=${Color.alpha(actual)}",
            abs(expected - Color.alpha(actual)) <= 5)
    }

    private fun draw(bitmap: Bitmap, state: CameraLevelState) {
        drawCameraLevelOverlay(Canvas(bitmap), bitmap.width.toFloat(), bitmap.height.toFloat(), TEST_DENSITY, state)
    }

    private fun dpPixel(bitmap: Bitmap, xDp: Int, yDp: Int): Int =
        bitmap.getPixel((xDp * TEST_DENSITY).toInt(), (yDp * TEST_DENSITY).toInt())
}
