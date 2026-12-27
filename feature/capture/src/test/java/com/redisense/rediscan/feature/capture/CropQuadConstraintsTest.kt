package com.redisense.rediscan.feature.capture

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class CropQuadConstraintsTest {
    private val width = 1000f
    private val height = 1400f
    private val quad = listOf(Offset(100f, 100f), Offset(900f, 100f), Offset(900f, 1300f), Offset(100f, 1300f))
    @Test fun validPerspectiveAdjustmentsRemainExact() {
        val target = quad.toMutableList().apply { this[0] = Offset(250f, 300f) }
        assertEquals(target, constrainCropPoints(quad, target, width, height))
    }
    @Test fun everyCornerStopsBeforeCrossingTheOppositeEdges() {
        for (index in 0..3) {
            val target = quad.toMutableList().apply { this[index] = quad[(index + 2) % 4] }
            val result = constrainCropPoints(quad, target, width, height)
            assertTrue("Corner $index invalid", isValidCropPoints(result, width, height))
            assertNotEquals(target, result)
            assertTrue((result[index] - quad[index]).getDistance() > 1f)
            for (other in 0..3) if (other != index) assertEquals(quad[other], result[other])
        }
    }
    @Test fun everyEdgeStopsBeforePassingItsOppositeEdge() {
        for (index in 0..3) {
            val next = (index + 1) % 4
            val midpoint = (quad[index] + quad[next]) / 2f
            val delta = (Offset(width / 2, height / 2) - midpoint) * 3f
            val target = quad.mapIndexed { i, p -> if (i == index || i == next) p + delta else p }
            val result = constrainCropPoints(quad, target, width, height)
            assertTrue("Edge $index invalid", isValidCropPoints(result, width, height))
            val movedA = result[index] - quad[index]
            val movedB = result[next] - quad[next]
            assertEquals(movedA.x, movedB.x, .01f)
            assertEquals(movedA.y, movedB.y, .01f)
        }
    }
    @Test fun crossedReversedConcaveAndCollapsedQuadsAreRejected() {
        assertFalse(isValidCropPoints(listOf(quad[0], quad[2], quad[1], quad[3]), width, height))
        assertFalse(isValidCropPoints(quad.reversed(), width, height))
        assertFalse(isValidCropPoints(quad.toMutableList().apply { this[1] = Offset(200f, 700f) }, width, height))
        assertFalse(isValidCropPoints(List(4) { Offset(400f, 400f) }, width, height))
    }
    @Test fun boundaryAndInvalidInputsDoNotCreateInvertedOrTinyCrops() {
        assertEquals(quad, constrainCropPoints(quad, quad.toMutableList().apply { this[0] = Offset(Float.NaN, 0f) }, width, height))
        val result = constrainCropPoints(quad, List(4) { Offset(-500f, -500f) }, width, height)
        assertTrue(isValidCropPoints(result, width, height))
    }
    @Test fun fullFrameCropRetainsEveryOriginalImageEdge() {
        val fullFrame = listOf(Offset.Zero, Offset(width, 0f), Offset(width, height), Offset(0f, height))
        assertTrue(isValidCropPoints(fullFrame, width, height))
        assertEquals(fullFrame, constrainCropPoints(fullFrame, fullFrame, width, height))
    }
    @Test fun rapidRepeatedRandomCornerAndEdgeDragsAlwaysKeepPositiveConvexArea() {
        val random = Random(50)
        var current = quad
        repeat(5000) {
            val corner = random.nextInt(4)
            val edge = random.nextBoolean()
            val delta = Offset(random.nextFloat() * 3000f - 1500f, random.nextFloat() * 4000f - 2000f)
            val target = current.mapIndexed { i, p -> if (i == corner || edge && i == (corner + 1) % 4) p + delta else p }
            current = constrainCropPoints(current, target, width, height)
            assertTrue("Invalid after drag $it", isValidCropPoints(current, width, height))
        }
    }
}
