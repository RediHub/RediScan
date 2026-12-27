package com.redisense.rediscan.feature.library

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

internal class LibraryViewport(val list: LazyListState, val grid: LazyGridState)

/** Preserve position on updates/navigation; reset both layouts only when newly ordered rows arrive. */
@Composable
internal fun rememberLibraryViewport(sort: LibrarySort, direction: LibrarySortDirection): LibraryViewport {
    val list = rememberLazyListState()
    val grid = rememberLazyGridState()
    val orderKey = "${sort.name}/${direction.name}"
    var appliedOrder by rememberSaveable { mutableStateOf(orderKey) }
    SideEffect {
        if (appliedOrder != orderKey) {
            // requestScrollToItem also opts out of keeping the old first item's stable key.
            // scrollToItem before async sorted rows arrive would anchor that item again.
            list.requestScrollToItem(0)
            grid.requestScrollToItem(0)
            appliedOrder = orderKey
        }
    }
    return remember(list, grid) { LibraryViewport(list, grid) }
}
