package com.redisense.rediscan.feature.capture
import org.junit.Assert.*
import org.junit.Test
class V2ModelGeometryTest {
    @Test fun portraitGeometryMatchesTraining() {
        val t=V2ModelGeometry.transform(3024,4032)
        assertEquals(768,t.resizedWidth);assertEquals(1024,t.resizedHeight);assertEquals(128,t.left);assertEquals(0,t.top)
        assertEquals(1234f,t.sourceX((t.left+1234*t.sx).toFloat()),.001f)
    }
    @Test fun landscapeGeometryAndEndpoints() {
        val t=V2ModelGeometry.transform(4032,3024)
        assertEquals(128,t.top);assertEquals(4031f,t.sourceX(1024f),.001f)
        assertEquals(0f,t.sourceY(0f),0f)
    }
    @Test fun still1152x1536PortraitZeroLetterbox() {
        val t=V2ModelGeometry.transform(3024,4032,1152,1536)
        assertEquals(1152,t.resizedWidth);assertEquals(1536,t.resizedHeight)
        assertEquals(0,t.left);assertEquals(0,t.top)
        assertEquals(1512f,t.sourceX((1512*t.sx).toFloat()),.01f)
        assertEquals(2016f,t.sourceY((2016*t.sy).toFloat()),.01f)
    }
    @Test fun still960x1280PortraitZeroLetterbox() {
        val t=V2ModelGeometry.transform(3024,4032,960,1280)
        assertEquals(960,t.resizedWidth);assertEquals(1280,t.resizedHeight)
        assertEquals(0,t.left);assertEquals(0,t.top)
        assertEquals(1512f,t.sourceX((1512*t.sx).toFloat()),.01f)
        assertEquals(2016f,t.sourceY((2016*t.sy).toFloat()),.01f)
    }
    @Test fun localSoftArgmaxIgnoresDistantSecondaryBlob() {
        val w = 60; val h = 80
        val hm = Array(h) { FloatArray(w) { -10f } }
        // Strong peak at (10, 12)
        hm[12][10] = 8.0f
        hm[12][11] = 6.0f
        // Faint distant secondary blob at (45, 65) that would drag global soft-argmax
        for (dy in -2..2) for (dx in -2..2) hm[65 + dy][45 + dx] = 5.5f
        val pt = localSoftArgmax(hm, w, h, 960, 1280, radius = 4)
        // Expected x near 10.12 * 16 = 162, y near 12 * 16 = 192 (NOT dragged toward x=720, y=1040)
        assertTrue("Expected x near 162, got ${pt[0]}", pt[0] in 155f..170f)
        assertTrue("Expected y near 192, got ${pt[1]}", pt[1] in 185f..199f)
    }
    @Test fun unrotateCw90MaskPreservesCorners() {
        val rw = 4; val rh = 6; val plane = rw * rh
        val rotProbs = FloatArray(3 * plane)
        // Mark rotated TR (rx=3, ry=0) in class 2 -> should land at orig TL (ox=0, oy=0)
        rotProbs[2 * plane + 0 * rw + 3] = 0.9f
        // Mark rotated BL (rx=0, ry=5) in class 1 -> should land at orig BR (ox=5, oy=3)
        rotProbs[1 * plane + 5 * rw + 0] = 0.8f
        val orig = unrotateCw90Prediction(StillPrediction(null, rotProbs, rw, rh), origHeight = 3000)
        assertEquals(6, orig.maskWidth)
        assertEquals(4, orig.maskHeight)
        val op = orig.probabilities!!
        assertEquals(0.9f, op[2 * plane + 0 * 6 + 0], 1e-6f)
        assertEquals(0.8f, op[1 * plane + 3 * 6 + 5], 1e-6f)
    }
}
