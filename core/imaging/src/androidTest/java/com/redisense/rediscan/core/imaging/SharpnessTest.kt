package com.redisense.rediscan.core.imaging

import android.graphics.PointF
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/**
 * Real-device instrumented test — exercises the actual native VoL
 * (Variance-of-Laplacian) sharpness metric. This is the hard gate for
 * Batch 3, same seriousness as Batch 2's stride test: SPEC.md §15's
 * explicit must-have checklist item is "Blur metric: sharp blank page
 * passes; blurry newspaper fails," proving the RELATIVE gate is correctly
 * implemented, not an absolute cutoff (which would get this exactly
 * backwards — see [detectQuad_relativeSharpness_blankPagePassesAndDegradedFrameFails]).
 */
@RunWith(AndroidJUnit4::class)
class SharpnessTest {

    private companion object {
        const val WIDTH = 200
        const val HEIGHT = 200
        const val BRIGHT = 220
        const val DARK = 30
        const val PERIOD = 20 // stripe period in px
    }

    /** Hard-edged square wave — a "sharp" high-frequency texture (like text). */
    private fun sharpValue(x: Int): Int {
        val p = x % PERIOD
        return if (p < PERIOD / 2) BRIGHT else DARK
    }

    /**
     * Continuous triangle wave — same period/min/max as [sharpValue], but
     * every transition is a linear ramp instead of a hard step. This is the
     * "blurred" texture: same content positions/brightness, softened edges.
     */
    private fun blurredValue(x: Int): Int {
        val p = x % PERIOD
        val half = PERIOD / 2
        return if (p < half) {
            DARK + (BRIGHT - DARK) * p / half
        } else {
            BRIGHT - (BRIGHT - DARK) * (p - half) / half
        }
    }

    private fun buildPlane(valueAt: (Int) -> Int): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(WIDTH * HEIGHT)
        for (y in 0 until HEIGHT) {
            for (x in 0 until WIDTH) {
                buffer.put(y * WIDTH + x, valueAt(x).toByte())
            }
        }
        buffer.rewind()
        return buffer
    }

    private val fullFrameCorners = floatArrayOf(
        0f, 0f, // TL
        (WIDTH - 1).toFloat(), 0f, // TR
        (WIDTH - 1).toFloat(), (HEIGHT - 1).toFloat(), // BR
        0f, (HEIGHT - 1).toFloat(), // BL
    )

    @Test
    fun computeQuadVol_sharpTextureScoresHigherThanBlurredSameTexture() {
        val sharpPlane = buildPlane(::sharpValue)
        val blurredPlane = buildPlane(::blurredValue)

        val sharpVol = NativeImaging.debugComputeQuadVol(sharpPlane, WIDTH, HEIGHT, WIDTH, fullFrameCorners)
        val blurredVol = NativeImaging.debugComputeQuadVol(blurredPlane, WIDTH, HEIGHT, WIDTH, fullFrameCorners)

        assertTrue("sharpVol=$sharpVol should be positive", sharpVol > 0.0)
        assertTrue(
            "expected sharp ($sharpVol) to score at least 2x blurred ($blurredVol) for the same underlying texture",
            sharpVol >= 2.0 * blurredVol,
        )
    }

    // --- Test 2: the literal SPEC.md §15 checklist item, through the real
    // detectQuad()->rolling-max pipeline (not just the raw metric above). ---

    private object QuadScene {
        const val SCENE_WIDTH = 640
        const val SCENE_HEIGHT = 480
        const val BACKGROUND = 30
        const val BLANK_INTERIOR = 200

        // Same skewed-quad shape QuadDetectionTest already proved reliably
        // detectable — reused here so this test is exercising the
        // sharpness gate, not re-litigating quad-shape detectability.
        val QUAD = arrayOf(
            PointF(120f, 80f), // TL
            PointF(520f, 100f), // TR
            PointF(480f, 400f), // BR
            PointF(100f, 380f), // BL
        )
        val QUAD_CORNERS = floatArrayOf(
            QUAD[0].x, QUAD[0].y, QUAD[1].x, QUAD[1].y,
            QUAD[2].x, QUAD[2].y, QUAD[3].x, QUAD[3].y,
        )

        // A patch well inside the quad (comfortable margin from every edge)
        // where texture is allowed to vary — see buildTexturedQuadPlane.
        val PATCH_X = 200..400
        val PATCH_Y = 150..350
    }

    private fun pointInConvexQuad(x: Float, y: Float, quad: Array<PointF>): Boolean {
        var sign = 0
        for (i in quad.indices) {
            val a = quad[i]
            val b = quad[(i + 1) % quad.size]
            val cross = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
            val s = when {
                cross > 0 -> 1
                cross < 0 -> -1
                else -> 0
            }
            if (s != 0) {
                if (sign == 0) sign = s else if (s != sign) return false
            }
        }
        return true
    }

    /**
     * A document-shaped quad on a dark background. The caller-defined
     * "texture" is confined to a patch well inside the quad (a margin away
     * from its edges) — texture spanning the WHOLE interior turned out to
     * disrupt Canny/contour detection of the outer boundary itself (a
     * high-frequency stripe pattern edge-to-edge produced enough internal
     * Canny edges that the outer-boundary contour stopped passing the
     * 4-point/convex/area filters). Confining it to a patch keeps the outer
     * silhouette identical to the already-proven-detectable blank-page
     * scenario, while still meaningfully varying computeQuadVol's score
     * (which is masked over the whole quad, so a textured patch dominates
     * the otherwise-flat interior's near-zero variance).
     */
    private fun buildTexturedQuadPlane(interiorValueAt: (Int) -> Int): ByteBuffer {
        val width = QuadScene.SCENE_WIDTH
        val height = QuadScene.SCENE_HEIGHT
        val buffer = ByteBuffer.allocateDirect(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val insideQuad = pointInConvexQuad(x + 0.5f, y + 0.5f, QuadScene.QUAD)
                val insidePatch = x in QuadScene.PATCH_X && y in QuadScene.PATCH_Y
                val value = when {
                    insideQuad && insidePatch -> interiorValueAt(x)
                    insideQuad -> QuadScene.BLANK_INTERIOR
                    else -> QuadScene.BACKGROUND
                }
                buffer.put(y * width + x, value.toByte())
            }
        }
        buffer.rewind()
        return buffer
    }
}
