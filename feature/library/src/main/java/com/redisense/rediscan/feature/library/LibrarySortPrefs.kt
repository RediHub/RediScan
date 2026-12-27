package com.redisense.rediscan.feature.library

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Shared by every library folder; enum names stay stable across app updates. */
@Singleton
class LibrarySortPrefs @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("library_sort", Context.MODE_PRIVATE)
    private val _sort = MutableStateFlow(
        LibrarySort.entries.firstOrNull { it.name == prefs.getString("field", null) } ?: LibrarySort.NAME,
    )
    val sort = _sort.asStateFlow()
    private val _explicitDirection = MutableStateFlow(
        LibrarySortDirection.entries.firstOrNull { it.name == prefs.getString("direction", null) },
    )
    val explicitDirection = _explicitDirection.asStateFlow()

    fun setSort(sort: LibrarySort) {
        prefs.edit().putString("field", sort.name).apply()
        _sort.value = sort
    }

    fun setDirection(direction: LibrarySortDirection) {
        prefs.edit().putString("direction", direction.name).apply()
        _explicitDirection.value = direction
    }
}
