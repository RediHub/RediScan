package com.redisense.rediscan.feature.capture

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Canvas
import com.redisense.rediscan.core.ui.RsTokens

/**
 * Draggable corner-adjust handle. Hit target is 44dp+ even though the
 * visible ring is smaller (SPEC.md §5 / token sheet) — dragging must stay
 * forgiving on a phone held at arm's length. Dark translucent fill with an
 * accent-color ring, matching the design mockup's `sec-corner` handle style.
 */
@Composable
fun CornerHandle(
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)

    Box(
        modifier = modifier
            .size(44.dp)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { currentOnDragStart() },
                    onDragEnd = { currentOnDragEnd() },
                    onDragCancel = { currentOnDragEnd() },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        currentOnDrag(dragAmount)
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.size(44.dp)) {
            val radius = 6.25.dp.toPx()
            drawCircle(color = Color.White, radius = radius)
            drawCircle(color = RsTokens.PrimaryBlue, radius = radius, style = Stroke(width = 1.75.dp.toPx()))
        }
    }
}

/**
 * Draggable edge-midpoint handle — drags both corners on that side together, so a whole edge
 * (a skewed side from a perspective shot) can be nudged as a unit instead of one corner at a
 * time. Same 48dp+ hit-target-bigger-than-the-visible-mark philosophy and gesture wiring as
 * [CornerHandle] (rememberUpdatedState for the same reason: pointerInput(Unit) never restarts),
 * just a slender rounded-rect pill instead of a circle, oriented along the edge it belongs to.
 */
@Composable
fun EdgeHandle(
    horizontal: Boolean,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
    angleDegrees: Float = if (horizontal) 0f else 90f,
) {
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)

    Box(
        modifier = modifier
            .size(48.dp)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { currentOnDragStart() },
                    onDragEnd = { currentOnDragEnd() },
                    onDragCancel = { currentOnDragEnd() },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        // Axis-locked: a top/bottom edge only moves vertically, a left/right edge
                        // only horizontally — matches how a real page edge should nudge, and stops
                        // an edge drag from silently skewing the quad sideways too.
                        currentOnDrag(if (horizontal) Offset(0f, dragAmount.y) else Offset(dragAmount.x, 0f))
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.size(48.dp)) {
            val pillLength = 34.dp.toPx()
            val pillThickness = 7.5.dp.toPx()
            val topLeft = Offset((size.width - pillLength) / 2f, (size.height - pillThickness) / 2f)
            val pillSize = Size(pillLength, pillThickness)
            val radius = CornerRadius(pillThickness / 2f)
            rotate(degrees = angleDegrees, pivot = center) {
                drawRoundRect(color = Color.White, topLeft = topLeft, size = pillSize, cornerRadius = radius)
                drawRoundRect(color = RsTokens.PrimaryBlue, topLeft = topLeft, size = pillSize, cornerRadius = radius, style = Stroke(width = 1.75.dp.toPx()))
            }
        }
    }
}
