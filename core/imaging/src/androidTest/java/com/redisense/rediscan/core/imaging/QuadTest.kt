package com.redisense.rediscan.core.imaging

import android.graphics.PointF
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Instrumented (not plain JVM): `android.graphics.PointF`'s constructor is a
 * no-op under this project's plain-JVM unit test stub `android.jar` (fields
 * silently stay at their JVM default 0f instead of throwing — confirmed
 * directly, not assumed), so any `Quad`/`PointF` logic needs a real Android
 * runtime to test meaningfully. Same reason `NativeImagingWarpTest` and
 * `QuadDetectionTest` in this same package are instrumented rather than
 * plain JVM tests.
 *
 * Verifies [Quad.outputSize]'s vanishing-point aspect recovery. The tilted
 * fixture's corners are precomputed (forward-projecting a known W x H
 * rectangle through a synthetic tilted pinhole camera) so the expected
 * aspect ratio is known by construction, not guessed — this is what actually
 * catches an algebra mistake in the recovery math, which a made-up "looks
 * tilted" quad can't do.
 */
@RunWith(AndroidJUnit4::class)
class QuadTest {

    @Test
    fun outputSize_recoversTrueAspectRatio_onTiltedQuad() {
        // 350x500 rectangle, tilted -15deg/35deg about X/Y, f=1200, distance=1500,
        // forward-projected into a 1600x1200 image (see plan derivation for the projection math).
        val quad = Quad(
            topLeft = PointF(528.411f, 236.584f),
            topRight = PointF(1013.680f, 114.302f),
            bottomRight = PointF(1108.211f, 1012.420f),
            bottomLeft = PointF(658.879f, 920.771f),
        )

        val size = quad.outputSize(1600, 1200)
        val recoveredRatio = size.width.toFloat() / size.height.toFloat()
        val expectedRatio = 350f / 500f

        assertTrue(
            "expected ratio ~$expectedRatio, got $recoveredRatio",
            abs(recoveredRatio - expectedRatio) < 0.01f,
        )
    }

    @Test
    fun outputSize_fallsBackToNaive_onFrontalQuad() {
        // Axis-aligned rectangle, no tilt — both edge pairs are parallel in the
        // image, so recovery has no vanishing point to find; v1 is exact here anyway.
        val quad = Quad(
            topLeft = PointF(100f, 100f),
            topRight = PointF(500f, 100f),
            bottomRight = PointF(500f, 300f),
            bottomLeft = PointF(100f, 300f),
        )

        val size = quad.outputSize(1000, 800)
        assertEquals(400, size.width)
        assertEquals(200, size.height)
    }

    @Test
    fun outputSize_neverCrashesOrProducesNonPositiveDimensions_onSliverQuad() {
        val quad = Quad(
            topLeft = PointF(100f, 100f),
            topRight = PointF(101f, 100f),
            bottomRight = PointF(101f, 500f),
            bottomLeft = PointF(100f, 500f),
        )

        val size = quad.outputSize(1000, 800)
        assertTrue(size.width > 0)
        assertTrue(size.height > 0)
    }
}
