package com.redisense.rediscan.feature.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DragSelectTest {

    @Test
    fun edgeVelocity_zeroInMiddleAndInvalidViewport() {
        assertEquals(0f, computeDragSelectEdgeVelocityPxPerSec(400f, 800f, 72f), 0.01f)
        assertEquals(0f, computeDragSelectEdgeVelocityPxPerSec(72f, 800f, 72f), 0.01f)
        assertEquals(0f, computeDragSelectEdgeVelocityPxPerSec(728f, 800f, 72f), 0.01f)
        assertEquals(0f, computeDragSelectEdgeVelocityPxPerSec(10f, 0f, 72f), 0.01f)
        assertEquals(0f, computeDragSelectEdgeVelocityPxPerSec(10f, 800f, 0f), 0.01f)
    }

    @Test
    fun edgeVelocity_proportionalQuadraticRampAndClampedBeyondEdges() {
        val topGentle = computeDragSelectEdgeVelocityPxPerSec(36f, 800f, 72f)
        val topMax = computeDragSelectEdgeVelocityPxPerSec(0f, 800f, 72f)
        val topPast = computeDragSelectEdgeVelocityPxPerSec(-50f, 800f, 72f)
        assertTrue(topGentle < 0f && topGentle > topMax)
        assertEquals(-2200f, topMax, 0.01f)
        assertEquals(topMax, topPast, 0.01f)

        val bottomGentle = computeDragSelectEdgeVelocityPxPerSec(764f, 800f, 72f)
        val bottomMax = computeDragSelectEdgeVelocityPxPerSec(800f, 800f, 72f)
        val bottomPast = computeDragSelectEdgeVelocityPxPerSec(860f, 800f, 72f)
        assertTrue(bottomGentle > 0f && bottomGentle < bottomMax)
        assertEquals(2200f, bottomMax, 0.01f)
        assertEquals(bottomMax, bottomPast, 0.01f)
    }

    @Test
    fun rangeIds_forwardBackwardRetreatAndDeselect() {
        val ids = listOf("a", "b", "c", "d", "e")

        // Forward drag from b(1) to d(3)
        assertEquals(setOf("b", "c", "d"), computeDragSelectRangeIds(ids, emptySet(), 1, 3, selectMode = true))

        // Backward drag from d(3) to b(1)
        assertEquals(setOf("b", "c", "d"), computeDragSelectRangeIds(ids, emptySet(), 3, 1, selectMode = true))

        // Retreat back toward anchor b(1) to c(2) restores only [b, c]
        assertEquals(setOf("b", "c"), computeDragSelectRangeIds(ids, emptySet(), 1, 2, selectMode = true))

        // Preserves existing base selection
        assertEquals(setOf("a", "c", "d"), computeDragSelectRangeIds(ids, setOf("a"), 2, 3, selectMode = true))

        // Deselect mode removes only dragged range from base selection
        assertEquals(setOf("a", "e"), computeDragSelectRangeIds(ids, setOf("a", "b", "c", "d", "e"), 1, 3, selectMode = false))
    }
}
