package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LiveQuadSmootherTest {
    private val width = 1000
    private val height = 1000

    private fun rectQuad(x: Float, y: Float, w: Float = 400f, h: Float = 500f): FloatArray = floatArrayOf(
        x, y,
        x + w, y,
        x + w, y + h,
        x, y + h,
    )

    private fun newSmoother(nowMs: Long = 0L) = LiveQuadSmoother { nowMs }

    @Test
    fun `fast move tracks immediately on frame 1 without hold`() {
        val smoother = newSmoother()
        val q0 = rectQuad(100f, 100f)
        // Diagonal = 1414.2; dx=180, dy=180 -> corner dist = 254.6 -> 0.18f (in 0.14f..0.28f)
        val qFast = rectQuad(280f, 280f)

        assertArrayEquals(q0, smoother.update(q0, width, height).coords!!, 0.001f)
        val tracked = smoother.update(qFast, width, height).coords!!
        // Fast-follow EMA alpha = 0.92f: 100 + 180 * 0.92 = 265.6f
        assertArrayEquals(rectQuad(265.6f, 265.6f), tracked, 0.01f)
    }

    @Test
    fun `single frame giant teleport is ignored on frame 1`() {
        val smoother = newSmoother()
        val q0 = rectQuad(100f, 100f)
        val teleport = rectQuad(500f, 500f) // > 0.28f * diag
        val q0Near = rectQuad(105f, 100f)

        assertArrayEquals(q0, smoother.update(q0, width, height).coords!!, 0.001f)
        assertArrayEquals(q0, smoother.update(teleport, width, height).coords!!, 0.001f)

        val recovered = smoother.update(q0Near, width, height).coords
        assertNotNull(recovered)
        // Should stay near q0 (EMA with a=0.30 -> x=101.5f), not jump toward teleport
        assertArrayEquals(rectQuad(101.5f, 100f), recovered!!, 0.01f)
    }

    @Test
    fun `two consecutive giant jumps snap on frame 2 for stationary or continuous motion`() {
        val smootherStationary = newSmoother()
        val q0 = rectQuad(50f, 50f)
        val q1 = rectQuad(450f, 450f) // ~0.40f > 0.28f
        assertArrayEquals(q0, smootherStationary.update(q0, width, height).coords!!, 0.001f)
        assertArrayEquals(q0, smootherStationary.update(q1, width, height).coords!!, 0.001f)
        assertArrayEquals(q1, smootherStationary.update(q1, width, height).coords!!, 0.001f)

        val smootherContinuous = newSmoother()
        val q2 = rectQuad(550f, 550f) // still > 0.28f from q0
        assertArrayEquals(q0, smootherContinuous.update(q0, width, height).coords!!, 0.001f)
        assertArrayEquals(q0, smootherContinuous.update(q1, width, height).coords!!, 0.001f)
        assertArrayEquals(q2, smootherContinuous.update(q2, width, height).coords!!, 0.001f)
    }

    @Test
    fun `miss persistence clears on 2nd consecutive miss`() {
        val smoother = newSmoother()
        val q0 = rectQuad(100f, 100f)
        assertArrayEquals(q0, smoother.update(q0, width, height).coords!!, 0.001f)
        assertArrayEquals(q0, smoother.update(null, width, height).coords!!, 0.001f)
        assertNull(smoother.update(null, width, height).coords)
    }

    @Test
    fun `slow device large jump snaps immediately when elapsed is at least 350ms`() {
        val smoother = newSmoother()
        val q0 = rectQuad(50f, 50f)
        val qJump = rectQuad(500f, 500f)
        assertArrayEquals(q0, smoother.update(q0, width, height, nowMs = 1_000L).coords!!, 0.001f)
        assertArrayEquals(qJump, smoother.update(qJump, width, height, nowMs = 1_360L).coords!!, 0.001f)
    }

    @Test
    fun `miss following pending jump clears stale quad immediately`() {
        val smoother = newSmoother()
        val q0 = rectQuad(50f, 50f)
        val qJump = rectQuad(500f, 500f)
        assertArrayEquals(q0, smoother.update(q0, width, height, nowMs = 1_000L).coords!!, 0.001f)
        assertArrayEquals(q0, smoother.update(qJump, width, height, nowMs = 1_050L).coords!!, 0.001f)
        assertNull(smoother.update(null, width, height, nowMs = 1_100L).coords)
    }

    @Test
    fun `staleness timeout clears held quad after 450ms`() {
        val smoother = newSmoother()
        val q0 = rectQuad(100f, 100f)
        assertArrayEquals(q0, smoother.update(q0, width, height, nowMs = 1_000L).coords!!, 0.001f)
        assertNull(smoother.update(null, width, height, nowMs = 1_460L).coords)
    }
}
