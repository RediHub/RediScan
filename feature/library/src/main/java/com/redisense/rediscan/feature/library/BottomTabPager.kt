package com.redisense.rediscan.feature.library

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Native scrolling follows the pointer directly; only the remaining distance settles on release. */
@Composable
fun BottomTabPager(
    state: PagerState,
    swipeEnabled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (BottomNavTab, isActive: Boolean) -> Unit,
) {
    HorizontalPager(
        state = state,
        modifier = modifier.fillMaxSize(),
        userScrollEnabled = swipeEnabled,
        key = { BottomNavTab.entries[it] },
        beyondViewportPageCount = BottomNavTab.entries.size - 1,
    ) { page ->
        val active = state.settledPage == page && !state.isScrollInProgress
        TabPageLifecycle(active) { content(BottomNavTab.entries[page], active) }
    }
}

private class TabLifecycleOwner : LifecycleOwner {
    val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
}

/** Draw neighboring pages without activating their Back handlers or consuming sync UI events. */
@Composable
private fun TabPageLifecycle(active: Boolean, content: @Composable () -> Unit) {
    val parent = LocalLifecycleOwner.current
    val owner = remember(parent) { TabLifecycleOwner() }
    DisposableEffect(owner) {
        onDispose { owner.registry.currentState = Lifecycle.State.DESTROYED }
    }
    DisposableEffect(parent, owner, active) {
        fun update() {
            val maximum = if (active) Lifecycle.State.RESUMED else Lifecycle.State.CREATED
            owner.registry.currentState = minOf(parent.lifecycle.currentState, maximum)
        }
        val observer = LifecycleEventObserver { _, _ -> update() }
        parent.lifecycle.addObserver(observer)
        update()
        onDispose { parent.lifecycle.removeObserver(observer) }
    }
    CompositionLocalProvider(LocalLifecycleOwner provides owner, content = content)
}
