// Construct real Compose pointer changes in JVM tests; its current constructor is internal.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.redisense.rediscan.feature.library

import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class ViewerGesturePolicyTest {
    private val image = IntSize(400, 500)
    private val viewport = IntSize(400, 500)
    private fun finger(id: Long, old: Offset, now: Offset, down: Boolean = true) = PointerInputChange(
        id = PointerId(id), uptimeMillis = 20L, position = now, pressed = down,
        previousUptimeMillis = 10L, previousPosition = old, previousPressed = true,
        pressure = 1f, isInitiallyConsumed = false, type = PointerType.Touch,
        historical = emptyList(), scrollDelta = Offset.Zero, scaleFactor = 1f,
        panOffset = Offset.Zero, originalEventPosition = now,
    )

    @Test fun dragThenReleaseKeepsZoomAndPan() {
        var state = ViewerTransform(2f, Offset.Zero)
        val move = PointerEvent(listOf(finger(1, Offset(100f, 100f), Offset(175f, 140f))))
        state = applyViewerGesture(state, move, image, viewport) ?: state
        assertEquals(Offset(75f, 40f), state.pan)
        val release = PointerEvent(listOf(finger(1, Offset(175f, 140f), Offset(175f, 140f), false)))
        // Exercise Compose's real pointer-up behavior, which exposed the bug.
        assertFalse(release.calculateCentroid(useCurrent = false).x.isFinite())
        val before = state
        state = applyViewerGesture(state, release, image, viewport) ?: state
        assertEquals(before, state)
    }

    @Test fun bothPinchFingersReleasedKeepExistingOffset() {
        val state = ViewerTransform(3f, Offset(-120f, 80f))
        val up = PointerEvent(listOf(
            finger(1, Offset(100f, 100f), Offset(100f, 100f), false),
            finger(2, Offset(300f, 300f), Offset(300f, 300f), false),
        ))
        assertNull(applyViewerGesture(state, up, image, viewport))
    }

    @Test fun liftingOnePinchFingerThenDraggingRemainingFingerDoesNotJump() {
        val state = ViewerTransform(2f, Offset(25f, 35f))
        val event = PointerEvent(listOf(
            finger(1, Offset(100f, 100f), Offset(100f, 100f), false),
            finger(2, Offset(300f, 300f), Offset(310f, 320f)),
        ))
        val next = requireNotNull(applyViewerGesture(state, event, image, viewport))
        assertEquals(2f, next.zoom, 0f)
        assertEquals(Offset(35f, 55f), next.pan)
    }

    @Test fun unitZoomSingleFingerDragPassesToPager() {
        val event = PointerEvent(listOf(finger(1, Offset.Zero, Offset(100f, 0f))))
        assertNull(applyViewerGesture(ViewerTransform(1f, Offset.Zero), event, image, viewport))
    }

    @Test fun pinchPreservesOffCenterFocusAndStillClampsAtPageEdges() {
        val event = PointerEvent(listOf(
            finger(1, Offset(200f, 200f), Offset(150f, 150f)),
            finger(2, Offset(300f, 300f), Offset(350f, 350f)),
        ))
        val next = requireNotNull(applyViewerGesture(ViewerTransform(1f, Offset.Zero), event, image, viewport))
        assertEquals(2f, next.zoom, 0.001f)
        assertEquals(-50f, next.pan.x, 0.001f)
        assertEquals(0f, next.pan.y, 0.001f)
        val drag = PointerEvent(listOf(finger(1, Offset.Zero, Offset(1000f, -1000f))))
        val edge = requireNotNull(applyViewerGesture(next, drag, image, viewport))
        assertEquals(Offset(200f, -250f), edge.pan)
    }
}
