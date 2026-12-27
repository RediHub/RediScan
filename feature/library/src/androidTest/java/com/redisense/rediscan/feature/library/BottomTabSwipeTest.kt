package com.redisense.rediscan.feature.library

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BottomTabSwipeTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var pager: PagerState
    private lateinit var scope: CoroutineScope
    private var enabled by mutableStateOf(true)
    private val lifecycles = mutableMapOf<BottomNavTab, Lifecycle>()

    private fun showPager() {
        compose.setContent {
            pager = rememberPagerState { BottomNavTab.entries.size }
            scope = rememberCoroutineScope()
            BottomTabPager(pager, enabled, Modifier.size(360.dp, 500.dp).testTag("tabs")) { tab, _ ->
                lifecycles[tab] = LocalLifecycleOwner.current.lifecycle
                Column(Modifier.fillMaxSize().testTag("page-${tab.name}")
                    .verticalScroll(rememberScrollState())) {
                    Spacer(Modifier.height(3000.dp))
                }
            }
        }
    }

    @Test fun pageFollowsHeldFingerAndReversesBeforeRelease() {
        showPager()
        val tabs = compose.onNodeWithTag("tabs")
        tabs.performTouchInput { down(Offset(width * .8f, height * .5f)); moveBy(Offset(-width * .3f, 0f), 100) }
        var firstOffset = 0f
        compose.runOnIdle {
            assertTrue("Page must move while finger is still down", pager.currentPageOffsetFraction > .1f)
            assertEquals(0, pager.settledPage)
            firstOffset = pager.currentPageOffsetFraction
        }
        tabs.performTouchInput { moveBy(Offset(-width * .1f, 0f), 100) }
        compose.runOnIdle {
            assertTrue("Further finger movement must immediately move page", pager.currentPageOffsetFraction > firstOffset + .05f)
        }
        tabs.performTouchInput { moveBy(Offset(width * .3f, 0f), 150); advanceEventTime(200); up() }
        compose.runOnIdle {
            assertEquals("Reversing a short drag should settle back", 0, pager.settledPage)
            assertEquals(0f, pager.currentPageOffsetFraction, .001f)
        }
    }

    @Test fun horizontalPagingPreservesVerticalScrollDisabledModesAndEndBounds() {
        showPager()
        val tabs = compose.onNodeWithTag("tabs")
        tabs.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
        tabs.performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(0, pager.settledPage) }
        tabs.performTouchInput { swipeUp() }
        tabs.performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(0, pager.settledPage); enabled = false }
        tabs.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(0, pager.settledPage); enabled = true }
        tabs.performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(0, pager.settledPage) }
        compose.runOnIdle { scope.launch { pager.scrollToPage(3) } }
        tabs.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(3, pager.settledPage) }
    }

    @Test fun onlySettledPageActivatesItsLifecycleAndButtonChangesUseSamePager() {
        showPager()
        compose.runOnIdle {
            assertTrue(lifecycles.getValue(BottomNavTab.LIBRARY).currentState.isAtLeast(Lifecycle.State.STARTED))
            assertEquals(Lifecycle.State.CREATED, lifecycles.getValue(BottomNavTab.RECENTS).currentState)
            scope.launch { pager.animateScrollToPage(3) }
        }
        compose.runOnIdle {
            assertEquals(3, pager.settledPage)
            assertTrue(lifecycles.getValue(BottomNavTab.SETTINGS).currentState.isAtLeast(Lifecycle.State.STARTED))
            assertFalse(lifecycles.getValue(BottomNavTab.TRASH).currentState.isAtLeast(Lifecycle.State.STARTED))
        }
    }

    @Test fun selectedTabRestoresAndRtlUsesNativePagingDirection() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            pager = rememberPagerState { BottomNavTab.entries.size }
            scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                BottomTabPager(pager, true, Modifier.size(360.dp, 500.dp).testTag("tabs")) { _, _ ->
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        compose.runOnIdle { scope.launch { pager.scrollToPage(1) } }
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
        compose.onNodeWithTag("tabs").performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(2, pager.settledPage) }
    }
}
