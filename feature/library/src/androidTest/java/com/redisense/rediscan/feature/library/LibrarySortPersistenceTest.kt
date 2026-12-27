package com.redisense.rediscan.feature.library

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibrarySortPersistenceTest {
    private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences("sort_persistence_test_$name", mode)
    }
    private val file get() = context.getSharedPreferences("library_sort", Context.MODE_PRIVATE)

    @Before fun clear() { file.edit().clear().commit() }
    @After fun cleanUp() { file.edit().clear().commit() }

    @Test fun fieldAndDirectionSurviveRecreationForEveryMenuChoice() {
        for (field in LibrarySort.entries) {
            for (direction in LibrarySortDirection.entries) {
                val current = LibrarySortPrefs(context)
                current.setSort(field)
                current.setDirection(direction)
                // Wait for queued apply writes, then verify the actual XML on disk too.
                file.edit().commit()
                val xml = java.io.File(context.applicationInfo.dataDir,
                    "shared_prefs/sort_persistence_test_library_sort.xml").readText()
                org.junit.Assert.assertTrue(xml.contains(">" + field.name + "<"))
                org.junit.Assert.assertTrue(xml.contains(">" + direction.name + "<"))
                val reopened = LibrarySortPrefs(context)
                assertEquals(field, reopened.sort.value)
                assertEquals(direction, reopened.explicitDirection.value)
            }
        }
    }

    @Test fun explicitDirectionStaysSelectedWhenChangingSortField() {
        val prefs = LibrarySortPrefs(context)
        prefs.setDirection(LibrarySortDirection.ASCENDING)
        prefs.setSort(LibrarySort.MODIFIED)
        prefs.setSort(LibrarySort.SIZE)
        assertEquals(LibrarySortDirection.ASCENDING, prefs.explicitDirection.value)
        val reopened = LibrarySortPrefs(context)
        assertEquals(LibrarySort.SIZE, reopened.sort.value)
        assertEquals(LibrarySortDirection.ASCENDING, reopened.explicitDirection.value)
    }

    @Test fun firstUseKeepsFieldDefaultsUntilDirectionIsExplicitlyChosen() {
        val prefs = LibrarySortPrefs(context)
        assertEquals(LibrarySort.NAME, prefs.sort.value)
        assertNull(prefs.explicitDirection.value)
        prefs.setSort(LibrarySort.CREATED)
        val reopened = LibrarySortPrefs(context)
        assertEquals(LibrarySortDirection.DESCENDING,
            reopened.explicitDirection.value ?: reopened.sort.value.defaultDirection())
    }

    @Test fun unknownSavedNamesFallBackToUsableDefaults() {
        file.edit().putString("field", "FUTURE_FIELD").putString("direction", "FUTURE_DIRECTION").commit()
        val reopened = LibrarySortPrefs(context)
        assertEquals(LibrarySort.NAME, reopened.sort.value)
        assertNull(reopened.explicitDirection.value)
    }
}
