package com.redisense.rediscan.feature.library

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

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

private suspend fun PointerInputScope.detectDragSelectAfterLongPress(
    onDragStart: (Offset) -> Boolean,
    onDrag: (PointerInputChange) -> Unit,
    onDragEnd: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        if (!onDragStart(longPress.position)) return@awaitEachGesture
        try {
            val pointerId = longPress.id
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == pointerId }
                if (change == null) {
                    event.changes.forEach { it.consume() }
                    if (event.changes.none { it.pressed }) break
                    continue
                }
                if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                    // Consume the release in Initial pass BEFORE any child clickable sees it
                    // in Main pass; otherwise holding still and lifting triggers child onClick
                    // and immediately deselects the item.
                    change.consume()
                    break
                }
                val moved = change.positionChangedIgnoreConsumed()
                change.consume()
                if (moved) {
                    onDrag(change)
                }
            }
        } finally {
            onDragEnd()
        }
    }
}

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

private fun LazyGridState.hitTestDirectItemIndex(pointerOffset: Offset, orderedIds: List<String>): Int? {
    val visible = layoutInfo.visibleItemsInfo
    if (visible.isEmpty() || orderedIds.isEmpty()) return null
    val contentX = pointerOffset.x
    val contentY = pointerOffset.y + layoutInfo.viewportStartOffset
    val direct = visible.firstOrNull { item ->
        contentX >= item.offset.x &&
            contentX <= item.offset.x + item.size.width &&
            contentY >= item.offset.y &&
            contentY <= item.offset.y + item.size.height
    } ?: return null
    val key = direct.key as? String ?: return null
    return orderedIds.indexOf(key).takeIf { it >= 0 }
}

private data class ActiveDirectReorder(
    val pageId: String,
    val pointerOffset: Offset,
    val grabOffset: Offset,
)

internal fun LazyGridState.itemVisualTopLeft(key: String): Offset? {
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return null
    return Offset(
        x = item.offset.x.toFloat(),
        y = (item.offset.y - info.viewportStartOffset).toFloat(),
    )
}

/**
 * Unified long-press gesture for the document page grid (outside dedicated reorder mode):
 * - Holding a page selects/toggles it immediately and consumes the release in
 *   [PointerEventPass.Initial] so child clickables never fire on lift.
 * - Dragging past a generous slop (from normal view on a multi-page doc) transitions smoothly
 *   into dragging that page to reorder, with edge auto-scroll and exact pointer-to-slot tracking.
 * - Releasing without ever crossing into another slot snaps back and keeps the page selected.
 */
@Composable
internal fun Modifier.longPressSelectOrReorder(
    gridState: LazyGridState,
    orderedIds: () -> List<String>,
    currentSelection: () -> Set<String>,
    onSelectionChange: (Set<String>) -> Unit,
    onReorderStart: (pageId: String, pointerOffset: Offset, grabOffset: Offset) -> Unit,
    onReorderMove: (pageId: String, pointerOffset: Offset, targetIndex: Int?) -> Boolean,
    onReorderEnd: (pageId: String, initialIndex: Int, everMovedSlot: Boolean, wasInSelectionMode: Boolean) -> Unit,
    enabled: Boolean = true,
): Modifier = composed {
    if (!enabled) return@composed this
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
    val edgeZonePx = with(density) { 72.dp.toPx() }
    val reorderSlopPx = max(viewConfig.touchSlop, with(density) { 16.dp.toPx() })
    val latestOrderedIds by rememberUpdatedState(orderedIds)
    val latestSelection by rememberUpdatedState(currentSelection)
    val latestOnSelectionChange by rememberUpdatedState(onSelectionChange)
    val latestOnReorderStart by rememberUpdatedState(onReorderStart)
    val latestOnReorderMove by rememberUpdatedState(onReorderMove)
    val latestOnReorderEnd by rememberUpdatedState(onReorderEnd)
    var activeReorder by remember { mutableStateOf<ActiveDirectReorder?>(null) }
    var activeDragSelect by remember { mutableStateOf<ActiveDragSelect?>(null) }
    var everMovedSlotRef by remember { mutableStateOf(false) }

    LaunchedEffect(activeReorder != null || activeDragSelect != null, gridState) {
        if (activeReorder == null && activeDragSelect == null) return@LaunchedEffect
        var lastFrameNanos = 0L
        while (activeReorder != null || activeDragSelect != null) {
            withFrameNanos { frameNanos ->
                val dtSec = if (lastFrameNanos == 0L) 0f else ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceAtMost(0.05f)
                lastFrameNanos = frameNanos
                val viewportHeight = gridState.layoutInfo.viewportSize.height.toFloat()
                val reorderState = activeReorder
                val selectState = activeDragSelect
                if (reorderState != null) {
                    val velocity = computeDragSelectEdgeVelocityPxPerSec(reorderState.pointerOffset.y, viewportHeight, edgeZonePx)
                    if (velocity != 0f && dtSec > 0f) {
                        val scrolled = gridState.dispatchRawDelta(velocity * dtSec)
                        if (scrolled != 0f) {
                            val target = gridState.hitTestItemIndex(reorderState.pointerOffset, latestOrderedIds())
                            if (latestOnReorderMove(reorderState.pageId, reorderState.pointerOffset, target)) {
                                everMovedSlotRef = true
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    }
                } else if (selectState != null) {
                    val velocity = computeDragSelectEdgeVelocityPxPerSec(selectState.pointerOffset.y, viewportHeight, edgeZonePx)
                    if (velocity != 0f && dtSec > 0f) {
                        val scrolled = gridState.dispatchRawDelta(velocity * dtSec)
                        if (scrolled != 0f) {
                            val ids = latestOrderedIds()
                            val target = gridState.hitTestItemIndex(selectState.pointerOffset, ids)
                            if (target != null && target != selectState.lastTargetIndex) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                latestOnSelectionChange(
                                    computeDragSelectRangeIds(
                                        orderedIds = ids,
                                        baseSelection = selectState.baseSelection,
                                        anchorIndex = selectState.anchorIndex,
                                        currentIndex = target,
                                        selectMode = selectState.selectMode,
                                    ),
                                )
                                activeDragSelect = selectState.copy(lastTargetIndex = target)
                            }
                        }
                    }
                }
            }
        }
    }

    this.pointerInput(gridState, enabled) {
        val touchSlopPx = viewConfig.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val idsAtDown = latestOrderedIds()
            val baseAtDown = latestSelection()
            val inSelectionMode = baseAtDown.isNotEmpty()
            val downAnchor = gridState.hitTestDirectItemIndex(down.position, idsAtDown)

            // Selection mode + finger placed on an UNSELECTED page: dragging immediately selects a
            // range and edge-scrolls (no second long-press required). Tapping without crossing slop
            // leaves the event unconsumed so child clickable toggles that single page normally.
            if (inSelectionMode && downAnchor != null && idsAtDown[downAnchor] !in baseAtDown) {
                val pointerId = down.id
                var dragEngaged = false
                var totalDelta = Offset.Zero
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == pointerId }
                        if (change == null) {
                            if (dragEngaged) event.changes.forEach { it.consume() }
                            if (event.changes.none { it.pressed }) break
                            continue
                        }
                        if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                            if (dragEngaged) change.consume()
                            break
                        }
                        if (!dragEngaged) {
                            totalDelta += change.positionChangeIgnoreConsumed()
                            if (hypot(totalDelta.x.toDouble(), totalDelta.y.toDouble()) >= touchSlopPx) {
                                dragEngaged = true
                                change.consume()
                                val ids = latestOrderedIds()
                                val anchor = downAnchor.coerceIn(ids.indices)
                                val base = latestSelection()
                                val target = gridState.hitTestItemIndex(change.position, ids) ?: anchor
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                latestOnSelectionChange(
                                    computeDragSelectRangeIds(ids, base, anchor, target, selectMode = true),
                                )
                                activeDragSelect = ActiveDragSelect(
                                    anchorIndex = anchor,
                                    baseSelection = base,
                                    selectMode = true,
                                    pointerOffset = change.position,
                                    lastTargetIndex = target,
                                )
                            }
                        } else {
                            val moved = change.positionChangedIgnoreConsumed()
                            change.consume()
                            if (moved) {
                                val selState = activeDragSelect ?: continue
                                val ids = latestOrderedIds()
                                val target = gridState.hitTestItemIndex(change.position, ids) ?: selState.lastTargetIndex
                                if (target != selState.lastTargetIndex) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    latestOnSelectionChange(
                                        computeDragSelectRangeIds(
                                            orderedIds = ids,
                                            baseSelection = selState.baseSelection,
                                            anchorIndex = selState.anchorIndex,
                                            currentIndex = target,
                                            selectMode = selState.selectMode,
                                        ),
                                    )
                                }
                                activeDragSelect = selState.copy(pointerOffset = change.position, lastTargetIndex = target)
                            }
                        }
                    }
                } finally {
                    activeDragSelect = null
                }
                return@awaitEachGesture
            }

            // Normal mode (or long-press on a selected page): wait for long-press.
            val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val ids = latestOrderedIds()
            val anchor = gridState.hitTestDirectItemIndex(longPress.position, ids) ?: return@awaitEachGesture
            val pageId = ids[anchor]
            val base = latestSelection()
            val wasInSelectionMode = base.isNotEmpty()
            val selectMode = pageId !in base
            val nextSelection = if (selectMode) base + pageId else base - pageId
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            latestOnSelectionChange(nextSelection)

            var reorderEngaged = false
            everMovedSlotRef = false
            var accumulatedDrag = Offset.Zero
            val grabOffset = gridState.itemVisualTopLeft(pageId)?.let { longPress.position - it } ?: Offset.Zero
            if (wasInSelectionMode) {
                activeDragSelect = ActiveDragSelect(
                    anchorIndex = anchor,
                    baseSelection = base,
                    selectMode = selectMode,
                    pointerOffset = longPress.position,
                    lastTargetIndex = anchor,
                )
            }
            try {
                val pointerId = longPress.id
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == pointerId }
                    if (change == null) {
                        event.changes.forEach { it.consume() }
                        if (event.changes.none { it.pressed }) break
                        continue
                    }
                    if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                        change.consume()
                        break
                    }
                    val moved = change.positionChangedIgnoreConsumed()
                    change.consume()
                    if (!moved) continue

                    val selState = activeDragSelect
                    if (selState != null) {
                        val currentIds = latestOrderedIds()
                        val target = gridState.hitTestItemIndex(change.position, currentIds) ?: selState.lastTargetIndex
                        if (target != selState.lastTargetIndex) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnSelectionChange(
                                computeDragSelectRangeIds(
                                    orderedIds = currentIds,
                                    baseSelection = selState.baseSelection,
                                    anchorIndex = selState.anchorIndex,
                                    currentIndex = target,
                                    selectMode = selState.selectMode,
                                ),
                            )
                        }
                        activeDragSelect = selState.copy(pointerOffset = change.position, lastTargetIndex = target)
                        continue
                    }

                    val delta = change.positionChangeIgnoreConsumed()
                    if (!reorderEngaged) {
                        accumulatedDrag += delta
                        if (shouldEngageDirectReorder(
                                wasInSelectionMode = wasInSelectionMode,
                                pageCount = latestOrderedIds().size,
                                accumulatedDrag = accumulatedDrag,
                                slopPx = reorderSlopPx,
                            )
                        ) {
                            reorderEngaged = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnReorderStart(pageId, change.position, grabOffset)
                            activeReorder = ActiveDirectReorder(
                                pageId = pageId,
                                pointerOffset = change.position,
                                grabOffset = grabOffset,
                            )
                            val target = gridState.hitTestDirectItemIndex(change.position, latestOrderedIds())
                            if (latestOnReorderMove(pageId, change.position, target)) {
                                everMovedSlotRef = true
                            }
                        }
                    } else {
                        activeReorder = ActiveDirectReorder(
                            pageId = pageId,
                            pointerOffset = change.position,
                            grabOffset = grabOffset,
                        )
                        val target = gridState.hitTestDirectItemIndex(change.position, latestOrderedIds())
                        if (latestOnReorderMove(pageId, change.position, target)) {
                            everMovedSlotRef = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                }
            } finally {
                val moved = everMovedSlotRef
                val engaged = reorderEngaged
                everMovedSlotRef = false
                activeReorder = null
                activeDragSelect = null
                if (engaged) {
                    latestOnReorderEnd(pageId, anchor, moved, wasInSelectionMode)
                }
            }
        }
    }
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
        detectDragSelectAfterLongPress(
            onDragStart = { startOffset ->
                val ids = latestOrderedIds
                val anchor = listState.hitTestItemIndex(startOffset.y, ids) ?: return@detectDragSelectAfterLongPress false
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
                true
            },
            onDrag = { change ->
                val state = active ?: return@detectDragSelectAfterLongPress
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
        detectDragSelectAfterLongPress(
            onDragStart = { startOffset ->
                val ids = latestOrderedIds
                val anchor = gridState.hitTestItemIndex(startOffset, ids) ?: return@detectDragSelectAfterLongPress false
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
                true
            },
            onDrag = { change ->
                val state = active ?: return@detectDragSelectAfterLongPress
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
        )
    }
}
