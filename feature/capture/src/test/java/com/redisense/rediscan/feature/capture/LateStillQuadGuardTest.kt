package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LateStillQuadGuardTest {
    @Test
    fun uneditedPageReceivesLateStillQuadWithoutAndWithRotation() {
        val guard = LateStillQuadGuard()
        val raw = floatArrayOf(10f, 20f, 90f, 20f, 90f, 180f, 10f, 180f)

        val unrotated = guard.resolveLateQuadCoords("p1", raw, width = 100, height = 200, rotationDegrees = 0)
        assertArrayEquals(raw, unrotated!!, 0.001f)

        // Rotated 90° CW: current page is 200x100 (unrotated was 100x200)
        // Expected 90° CW: (x,y)->(199-y, x), TL<-BL(10,180)->(19,10), TR<-TL(10,20)->(179,10),
        // BR<-TR(90,20)->(179,90), BL<-BR(90,180)->(19,90)
        val rotated = guard.resolveLateQuadCoords("p1", raw, width = 200, height = 100, rotationDegrees = 90)
        assertArrayEquals(floatArrayOf(19f, 10f, 179f, 10f, 179f, 90f, 19f, 90f), rotated!!, 0.001f)
    }

    @Test
    fun manuallyEditedPagePreservesUserQuadWhenLateStillArrives() {
        val guard = LateStillQuadGuard()
        val raw = floatArrayOf(10f, 20f, 90f, 20f, 90f, 180f, 10f, 180f)

        guard.markManuallyEdited("p1")
        assertNull(guard.resolveLateQuadCoords("p1", raw, width = 100, height = 200, rotationDegrees = 0))

        // Unrelated page is unaffected
        val other = guard.resolveLateQuadCoords("p2", raw, width = 100, height = 200, rotationDegrees = 0)
        assertArrayEquals(raw, other!!, 0.001f)

        // Clearing the page allows future detections (e.g. if ID were ever reused)
        guard.clearPage("p1")
        assertArrayEquals(raw, guard.resolveLateQuadCoords("p1", raw, width = 100, height = 200, rotationDegrees = 0)!!, 0.001f)
    }
}
