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
