package com.redisense.rediscan.feature.library

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/** Inserts the dragged page at its destination, preserving the order of every other page. */
internal fun <T> List<T>.movePageToIndex(from: Int, to: Int): List<T> {
    if (from !in indices || to !in indices || from == to) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

internal data class PageReorderDrag(val index: Int, val offset: Offset)

/** Uses measured grid strides, including cell padding, to keep the page under the finger. */
internal fun pageReorderDrag(
    index: Int,
    pageCount: Int,
    columns: Int,
    cellSize: IntSize,
    offset: Offset,
): PageReorderDrag {
    if (index !in 0 until pageCount || columns <= 0 || cellSize.width <= 0 || cellSize.height <= 0) {
        return PageReorderDrag(index, offset)
    }
    val column = index % columns
    val row = index / columns
    val targetColumn = (column + offset.x / cellSize.width).roundToInt().coerceIn(0, columns - 1)
    val targetRow = (row + offset.y / cellSize.height).roundToInt().coerceIn(0, (pageCount - 1) / columns)
    val target = (targetRow * columns + targetColumn).coerceAtMost(pageCount - 1)
    return PageReorderDrag(
        target,
        offset + Offset(
            ((column - target % columns) * cellSize.width).toFloat(),
            ((row - target / columns) * cellSize.height).toFloat(),
        ),
    )
}

/**
 * Direct long-press reorder only engages when starting from normal view on a multi-page
 * document and dragging past [slopPx] (larger than standard touchSlop to ignore thumb wobble).
 */
internal fun shouldEngageDirectReorder(
    wasInSelectionMode: Boolean,
    pageCount: Int,
    accumulatedDrag: Offset,
    slopPx: Float,
): Boolean {
    if (wasInSelectionMode || pageCount <= 1 || slopPx < 0f) return false
    return accumulatedDrag.getDistance() >= slopPx
}

internal data class DirectReorderOutcome(
    val commitReorder: Boolean,
    val clearSelection: Boolean,
)

/**
 * Decides whether releasing a direct long-press gesture commits a reorder and/or clears the
 * initial selection. Accidental slight drift that never crosses into another slot keeps the
 * page selected and does not commit.
 */
internal fun resolveDirectReorderOutcome(
    wasInSelectionMode: Boolean,
    initialIndex: Int,
    finalIndex: Int,
    everMovedSlot: Boolean,
): DirectReorderOutcome {
    if (wasInSelectionMode) {
        return DirectReorderOutcome(commitReorder = false, clearSelection = false)
    }
    val positionChanged = finalIndex >= 0 && finalIndex != initialIndex
    return DirectReorderOutcome(
        commitReorder = positionChanged,
        clearSelection = everMovedSlot || positionChanged,
    )
}
