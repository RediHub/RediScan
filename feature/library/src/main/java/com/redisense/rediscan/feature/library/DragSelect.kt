package com.redisense.rediscan.feature.library

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Proportional quadratic edge auto-scroll velocity (px/sec) for hold-and-drag multi-select.
 * Negative scrolls upward (towards earlier items); positive scrolls downward.
 */
internal fun computeDragSelectEdgeVelocityPxPerSec(
    pointerY: Float,
    viewportHeight: Float,
    edgeZonePx: Float,
    minSpeedPxPerSec: Float = 220f,
    maxSpeedPxPerSec: Float = 2200f,
): Float {
    if (viewportHeight <= 0f || edgeZonePx <= 0f) return 0f
    return when {
        pointerY < edgeZonePx -> {
            val t = ((edgeZonePx - pointerY) / edgeZonePx).coerceIn(0f, 1f)
            -(minSpeedPxPerSec + (maxSpeedPxPerSec - minSpeedPxPerSec) * t * t)
        }
        pointerY > viewportHeight - edgeZonePx -> {
            val t = ((pointerY - (viewportHeight - edgeZonePx)) / edgeZonePx).coerceIn(0f, 1f)
            minSpeedPxPerSec + (maxSpeedPxPerSec - minSpeedPxPerSec) * t * t
        }
        else -> 0f
    }
}

/**
 * Applies a drag-selection range `[min(anchorIndex, currentIndex)..max(anchorIndex, currentIndex)]`
 * over [baseSelection] (adding when [selectMode] is true, removing when false).
 */
internal fun computeDragSelectRangeIds(
    orderedIds: List<String>,
    baseSelection: Set<String>,
    anchorIndex: Int,
    currentIndex: Int,
    selectMode: Boolean,
): Set<String> {
    if (orderedIds.isEmpty()) return baseSelection
    val a = anchorIndex.coerceIn(orderedIds.indices)
    val c = currentIndex.coerceIn(orderedIds.indices)
    val lo = minOf(a, c)
    val hi = maxOf(a, c)
    val range = orderedIds.subList(lo, hi + 1)
    return if (selectMode) baseSelection + range else baseSelection - range
}

private data class ActiveDragSelect(
    val anchorIndex: Int,
    val baseSelection: Set<String>,
    val selectMode: Boolean,
    val pointerOffset: Offset,
    val lastTargetIndex: Int,
)

private fun LazyListState.hitTestItemIndex(pointerY: Float, orderedIds: List<String>): Int? {
    val visible = layoutInfo.visibleItemsInfo
    if (visible.isEmpty() || orderedIds.isEmpty()) return null
    val contentY = pointerY + layoutInfo.viewportStartOffset
    val direct = visible.firstOrNull { item ->
        contentY >= item.offset && contentY <= item.offset + item.size
    }
    val chosen = direct ?: visible.minByOrNull { item ->
        val center = item.offset + item.size * 0.5f
        abs(contentY - center)
    } ?: return null
    val key = chosen.key as? String ?: return null
    return orderedIds.indexOf(key).takeIf { it >= 0 }
}

private fun LazyGridState.hitTestItemIndex(pointerOffset: Offset, orderedIds: List<String>): Int? {
    val visible = layoutInfo.visibleItemsInfo
    if (visible.isEmpty() || orderedIds.isEmpty()) return null
    val contentX = pointerOffset.x
    val contentY = pointerOffset.y + layoutInfo.viewportStartOffset
    val direct = visible.firstOrNull { item ->
        contentX >= item.offset.x &&
            contentX <= item.offset.x + item.size.width &&
            contentY >= item.offset.y &&
            contentY <= item.offset.y + item.size.height
    }
    val chosen = direct ?: visible.minByOrNull { item ->
        val cx = item.offset.x + item.size.width * 0.5f
        val cy = item.offset.y + item.size.height * 0.5f
        hypot((contentX - cx).toDouble(), (contentY - cy).toDouble())
    } ?: return null
    val key = chosen.key as? String ?: return null
    return orderedIds.indexOf(key).takeIf { it >= 0 }
}

@Composable
internal fun Modifier.dragSelectAfterLongPress(
    listState: LazyListState,
    orderedIds: List<String>,
    currentSelection: () -> Set<String>,
    onSelectionChange: (Set<String>) -> Unit,
    enabled: Boolean = true,
): Modifier = composed {
    if (!enabled) return@composed this
    val haptic = LocalHapticFeedback.current
    val edgeZonePx = with(LocalDensity.current) { 72.dp.toPx() }
    val latestOrderedIds by rememberUpdatedState(orderedIds)
    val latestSelection by rememberUpdatedState(currentSelection)
    val latestOnChange by rememberUpdatedState(onSelectionChange)
    var active by remember { mutableStateOf<ActiveDragSelect?>(null) }

    LaunchedEffect(active != null, listState) {
        if (active == null) return@LaunchedEffect
        var lastFrameNanos = 0L
        while (active != null) {
            withFrameNanos { frameNanos ->
                val dtSec = if (lastFrameNanos == 0L) 0f else ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceAtMost(0.05f)
                lastFrameNanos = frameNanos
                val state = active ?: return@withFrameNanos
                val viewportHeight = listState.layoutInfo.viewportSize.height.toFloat()
                val velocity = computeDragSelectEdgeVelocityPxPerSec(state.pointerOffset.y, viewportHeight, edgeZonePx)
                if (velocity != 0f && dtSec > 0f) {
                    val delta = velocity * dtSec
                    listState.dispatchRawDelta(delta)
                    val target = listState.hitTestItemIndex(state.pointerOffset.y, latestOrderedIds)
                    if (target != null && target != state.lastTargetIndex) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnChange(
                            computeDragSelectRangeIds(
                                orderedIds = latestOrderedIds,
                                baseSelection = state.baseSelection,
                                anchorIndex = state.anchorIndex,
                                currentIndex = target,
                                selectMode = state.selectMode,
                            ),
                        )
                        active = state.copy(lastTargetIndex = target)
                    }
                }
            }
        }
    }

    this.pointerInput(listState, enabled) {
        detectDragGesturesAfterLongPress(
            onDragStart = { startOffset ->
                val ids = latestOrderedIds
                val anchor = listState.hitTestItemIndex(startOffset.y, ids) ?: return@detectDragGesturesAfterLongPress
                val anchorId = ids[anchor]
                val base = latestSelection()
                val selectMode = anchorId !in base
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                latestOnChange(computeDragSelectRangeIds(ids, base, anchor, anchor, selectMode))
                active = ActiveDragSelect(
                    anchorIndex = anchor,
                    baseSelection = base,
                    selectMode = selectMode,
                    pointerOffset = startOffset,
                    lastTargetIndex = anchor,
                )
            },
            onDrag = { change, _ ->
                val state = active ?: return@detectDragGesturesAfterLongPress
                change.consume()
                val pos = change.position
                val ids = latestOrderedIds
                val target = listState.hitTestItemIndex(pos.y, ids) ?: state.lastTargetIndex
                if (target != state.lastTargetIndex) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    latestOnChange(
                        computeDragSelectRangeIds(
                            orderedIds = ids,
                            baseSelection = state.baseSelection,
                            anchorIndex = state.anchorIndex,
                            currentIndex = target,
                            selectMode = state.selectMode,
                        ),
                    )
                }
                active = state.copy(pointerOffset = pos, lastTargetIndex = target)
            },
            onDragEnd = { active = null },
            onDragCancel = { active = null },
        )
    }
}

@Composable
internal fun Modifier.dragSelectAfterLongPress(
    gridState: LazyGridState,
    orderedIds: List<String>,
    currentSelection: () -> Set<String>,
    onSelectionChange: (Set<String>) -> Unit,
    enabled: Boolean = true,
): Modifier = composed {
    if (!enabled) return@composed this
    val haptic = LocalHapticFeedback.current
    val edgeZonePx = with(LocalDensity.current) { 72.dp.toPx() }
    val latestOrderedIds by rememberUpdatedState(orderedIds)
    val latestSelection by rememberUpdatedState(currentSelection)
    val latestOnChange by rememberUpdatedState(onSelectionChange)
    var active by remember { mutableStateOf<ActiveDragSelect?>(null) }

    LaunchedEffect(active != null, gridState) {
        if (active == null) return@LaunchedEffect
        var lastFrameNanos = 0L
        while (active != null) {
            withFrameNanos { frameNanos ->
                val dtSec = if (lastFrameNanos == 0L) 0f else ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceAtMost(0.05f)
                lastFrameNanos = frameNanos
                val state = active ?: return@withFrameNanos
                val viewportHeight = gridState.layoutInfo.viewportSize.height.toFloat()
                val velocity = computeDragSelectEdgeVelocityPxPerSec(state.pointerOffset.y, viewportHeight, edgeZonePx)
                if (velocity != 0f && dtSec > 0f) {
                    val delta = velocity * dtSec
                    gridState.dispatchRawDelta(delta)
                    val target = gridState.hitTestItemIndex(state.pointerOffset, latestOrderedIds)
                    if (target != null && target != state.lastTargetIndex) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnChange(
                            computeDragSelectRangeIds(
                                orderedIds = latestOrderedIds,
                                baseSelection = state.baseSelection,
                                anchorIndex = state.anchorIndex,
                                currentIndex = target,
                                selectMode = state.selectMode,
                            ),
                        )
                        active = state.copy(lastTargetIndex = target)
                    }
                }
            }
        }
    }

    this.pointerInput(gridState, enabled) {
        detectDragGesturesAfterLongPress(
            onDragStart = { startOffset ->
                val ids = latestOrderedIds
                val anchor = gridState.hitTestItemIndex(startOffset, ids) ?: return@detectDragGesturesAfterLongPress
                val anchorId = ids[anchor]
                val base = latestSelection()
                val selectMode = anchorId !in base
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                latestOnChange(computeDragSelectRangeIds(ids, base, anchor, anchor, selectMode))
                active = ActiveDragSelect(
                    anchorIndex = anchor,
                    baseSelection = base,
                    selectMode = selectMode,
                    pointerOffset = startOffset,
                    lastTargetIndex = anchor,
                )
            },
            onDrag = { change, _ ->
                val state = active ?: return@detectDragGesturesAfterLongPress
                change.consume()
                val pos = change.position
                val ids = latestOrderedIds
                val target = gridState.hitTestItemIndex(pos, ids) ?: state.lastTargetIndex
                if (target != state.lastTargetIndex) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    latestOnChange(
                        computeDragSelectRangeIds(
                            orderedIds = ids,
                            baseSelection = state.baseSelection,
                            anchorIndex = state.anchorIndex,
                            currentIndex = target,
                            selectMode = state.selectMode,
                        ),
                    )
                }
                active = state.copy(pointerOffset = pos, lastTargetIndex = target)
            },
            onDragEnd = { active = null },
            onDragCancel = { active = null },
        )
    }
}
