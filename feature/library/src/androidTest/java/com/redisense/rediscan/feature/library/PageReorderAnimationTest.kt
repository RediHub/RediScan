package com.redisense.rediscan.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class PageReorderAnimationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun neighboringPagesMoveThroughIntermediatePositionsAndSettleInNewSlots() {
        val pages = mutableStateOf(listOf("A", "B", "C", "D"))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LazyVerticalGrid(columns = GridCells.Fixed(2)) {
                items(pages.value, key = { it }) { pageId ->
                    Box(
                        pageReorderPlacementAnimation(isDragging = pageId == "A")
                            .size(100.dp)
                            .testTag(pageId),
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(100)
        val originalTop = top("C")

        compose.runOnIdle { pages.value = listOf("B", "C", "A", "D") }
        compose.mainClock.advanceTimeBy(64)
        val inFlightTop = top("C")
        val finalTop = originalTop - compose.density.run { 100.dp.toPx() }

        assertTrue("neighbor should move during the animation", inFlightTop < originalTop)
        assertTrue("neighbor should not jump directly to its final slot", inFlightTop > finalTop + 1f)

        compose.mainClock.advanceTimeBy(500)
        assertTrue("neighbor should settle into the new row", kotlin.math.abs(top("C") - finalTop) < 1f)
    }

    private fun top(tag: String): Float =
        compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top
}
