package com.redisense.rediscan.feature.library

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PageReorderPolicyTest {
    private val pages = listOf("A", "B", "C", "D", "E", "F", "G")
    private val cell = IntSize(100, 140)

    @Test fun movingForwardInsertsAndShiftsEveryInterveningPage() {
        assertEquals(listOf("B", "C", "D", "E", "A", "F", "G"), pages.movePageToIndex(0, 4))
    }

    @Test fun movingBackwardInsertsAndShiftsEveryInterveningPage() {
        assertEquals(listOf("A", "F", "B", "C", "D", "E", "G"), pages.movePageToIndex(5, 1))
    }

    @Test fun movingToEitherEndPreservesOtherPagesAndDoesNotMutateInput() {
        assertEquals(listOf("B", "C", "D", "E", "F", "G", "A"), pages.movePageToIndex(0, 6))
        assertEquals(listOf("G", "A", "B", "C", "D", "E", "F"), pages.movePageToIndex(6, 0))
        assertEquals(listOf("A", "B", "C", "D", "E", "F", "G"), pages)
        assertSame(pages, pages.movePageToIndex(2, 2))
        assertSame(pages, pages.movePageToIndex(-1, 2))
    }

    @Test fun verticalThresholdUsesActualRectangularCellHeight() {
        assertEquals(0, drag(0, Offset(0f, 60f)).index)
        val moved = drag(0, Offset(0f, 80f))
        assertEquals(3, moved.index)
        assertEquals(Offset(0f, -60f), moved.offset)
        assertEquals(listOf("B", "C", "D", "A", "E", "F", "G"), pages.movePageToIndex(0, moved.index))
    }

    @Test fun fastDiagonalDragMovesAcrossSeveralCellsWithoutSwapping() {
        val moved = drag(0, Offset(150f, 150f))
        assertEquals(5, moved.index)
        assertEquals(Offset(-50f, 10f), moved.offset)
        assertEquals(listOf("B", "C", "D", "E", "F", "A", "G"), pages.movePageToIndex(0, moved.index))
    }

    @Test fun incompleteLastRowClampsToLastPageAndKeepsFingerPosition() {
        val moved = drag(2, Offset(0f, 300f))
        assertEquals(6, moved.index)
        assertEquals(Offset(200f, 20f), moved.offset)
        assertEquals(moved, drag(moved.index, moved.offset))
    }

    @Test fun repeatedMovesAndReverseKeepDraggedPageUnderFinger() {
        var index = 0
        var offset = Offset.Zero
        var order = pages
        var pointer = Offset.Zero
        for (delta in listOf(Offset(160f, 155f), Offset(-80f, 110f), Offset(-80f, -265f))) {
            pointer += delta
            val moved = drag(index, offset + delta)
            order = order.movePageToIndex(index, moved.index)
            index = moved.index
            offset = moved.offset
            assertEquals("A", order[index])
            assertEquals(pointer.x, (index % 3) * cell.width + offset.x, 0.001f)
            assertEquals(pointer.y, (index / 3) * cell.height + offset.y, 0.001f)
            assertEquals(listOf("B", "C", "D", "E", "F", "G"), order.filterNot { it == "A" })
        }
        assertEquals(pages, order)
    }

    @Test fun dragOutsideGridDoesNotWrapRowsOrLosePages() {
        assertEquals(2, drag(2, Offset(400f, 0f)).index)
        assertEquals(0, drag(0, Offset(-400f, -400f)).index)
        assertEquals(PageReorderDrag(0, Offset(50f, 50f)), pageReorderDrag(0, 7, 3, IntSize.Zero, Offset(50f, 50f)))
    }

    private fun drag(index: Int, offset: Offset) = pageReorderDrag(index, pages.size, 3, cell, offset)
}
