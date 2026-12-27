package com.redisense.rediscan.feature.library

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class LibraryInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun reversingOrderResetsListAndGridInsteadOfFollowingOldDocumentToBottom() {
        var direction by mutableStateOf(LibrarySortDirection.ASCENDING)
        var grid by mutableStateOf(false)
        lateinit var viewport: LibraryViewport
        lateinit var scope: CoroutineScope
        val source = (0..49).map { "Document ${it.toString().padStart(2, '0')}" }
        compose.setContent {
            LibraryChrome {
                viewport = rememberLibraryViewport(LibrarySort.NAME, direction)
                scope = rememberCoroutineScope()
                val ordered = if (direction == LibrarySortDirection.ASCENDING) source else source.reversed()
                Column(Modifier.width(360.dp).height(600.dp)) {
                    LibrarySortControl(LibrarySort.NAME, direction, {}, { direction = it })
                    if (grid) {
                        LazyVerticalGrid(columns = GridCells.Fixed(2), state = viewport.grid) {
                            gridItems(ordered, key = { it }) { Text(it, Modifier.height(80.dp)) }
                        }
                    } else {
                        LazyColumn(state = viewport.list) {
                            items(ordered, key = { it }) { Text(it, Modifier.height(64.dp)) }
                        }
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Ascending; sort descending").performClick()
        compose.runOnIdle { assertEquals(0, viewport.list.firstVisibleItemIndex) }
        compose.onNodeWithText("Document 49").assertIsDisplayed()
        compose.runOnIdle { scope.launch { viewport.list.scrollToItem(20) } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Descending; sort ascending").performClick()
        compose.runOnIdle { assertEquals(0, viewport.list.firstVisibleItemIndex) }
        compose.onNodeWithText("Document 00").assertIsDisplayed()
        compose.runOnIdle { grid = true }
        compose.runOnIdle { scope.launch { viewport.grid.scrollToItem(20) } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Ascending; sort descending").performClick()
        compose.runOnIdle { assertEquals(0, viewport.grid.firstVisibleItemIndex) }
        compose.onNodeWithText("Document 49").assertIsDisplayed()
        compose.runOnIdle { grid = false }
        compose.runOnIdle { assertEquals(0, viewport.list.firstVisibleItemIndex) }
    }

    @Test fun normalDataUpdatesKeepTheVisibleDocumentAnchored() {
        var rows by mutableStateOf((0..39).map { "Document $it" })
        lateinit var viewport: LibraryViewport
        lateinit var scope: CoroutineScope
        compose.setContent {
            viewport = rememberLibraryViewport(LibrarySort.NAME, LibrarySortDirection.ASCENDING)
            scope = rememberCoroutineScope()
            LazyColumn(Modifier.width(360.dp).height(500.dp), state = viewport.list) {
                items(rows, key = { it }) { Text(it, Modifier.height(64.dp)) }
            }
        }
        compose.runOnIdle { scope.launch { viewport.list.scrollToItem(10) } }
        compose.waitForIdle()
        compose.runOnIdle { rows = listOf("New document") + rows }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals("Document 10", viewport.list.layoutInfo.visibleItemsInfo.first().key)
            assertEquals(11, viewport.list.firstVisibleItemIndex)
        }
    }

    @Test fun restoredViewportDoesNotResetWithoutAnOrderingChange() {
        val restoration = StateRestorationTester(compose)
        lateinit var viewport: LibraryViewport
        lateinit var scope: CoroutineScope
        restoration.setContent {
            viewport = rememberLibraryViewport(LibrarySort.MODIFIED, LibrarySortDirection.DESCENDING)
            scope = rememberCoroutineScope()
            LazyColumn(Modifier.width(360.dp).height(500.dp), state = viewport.list) {
                items((0..39).toList(), key = { it }) { Text("Document $it", Modifier.height(64.dp)) }
            }
        }
        compose.runOnIdle { scope.launch { viewport.list.scrollToItem(12) } }
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(12, viewport.list.firstVisibleItemIndex) }
    }

    @Test fun selectionKeepsContentAtTheSameHeightAndHasNoSelectLink() {
        var selected by mutableStateOf(false)
        var fontScale by mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                LibraryChrome {
                    Column(Modifier.width(360.dp).height(650.dp).background(LibraryCanvas)) {
                        Header(selected, { selected = false }, false, "", {}, {}, {})
                        SyncStatusLine(null, null, false, null, true, 0, null, {}, trailingContent = {
                            if (!selected) LibrarySortControl(LibrarySort.NAME, LibrarySortDirection.ASCENDING, {}, {})
                        })
                        Text("Document rows", Modifier.testTag("rows"))
                    }
                }
            }
        }
        for (scale in listOf(1f, 1.3f)) {
            compose.runOnIdle { fontScale = scale; selected = false }
            val top = compose.onNodeWithTag("rows").fetchSemanticsNode().boundsInRoot.top
            compose.runOnIdle { selected = true }
            val selectedTop = compose.onNodeWithTag("rows").fetchSemanticsNode().boundsInRoot.top
            assertTrue("Selection moved content at font $scale", abs(top - selectedTop) < 1f)
            compose.onNodeWithText("Select").assertDoesNotExist()
            compose.onNodeWithContentDescription("Cancel selection").performClick()
            val restoredTop = compose.onNodeWithTag("rows").fetchSemanticsNode().boundsInRoot.top
            assertTrue(abs(top - restoredTop) < 1f)
        }
    }

    @Test fun searchMovesTheSameFieldUpFocusesItAndRestoresHeaderOnClose() {
        var active by mutableStateOf(false)
        var query by mutableStateOf("")
        var hostView: View? = null
        compose.setContent {
            hostView = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                LibraryChrome {
                    Column(Modifier.width(360.dp).fillMaxHeight().imePadding().background(LibraryCanvas)) {
                        Header(false, {}, active, query, { query = it }, { active = true }, { active = false; query = "" })
                        Text(if (active) "Inline results" else "Document rows")
                    }
                }
            }
        }
        val originalTop = compose.onNodeWithContentDescription("Search documents").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithContentDescription("Search documents").performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused().performTextInput("Chemistry")
        compose.runOnIdle { assertEquals("Chemistry", query) }
        compose.onNodeWithText("Inline results").assertIsDisplayed()
        val activeTop = compose.onNodeWithContentDescription("Search documents").fetchSemanticsNode().boundsInRoot.top
        assertTrue("Search field did not slide upwards", activeTop < originalTop - 1f)
        compose.waitUntil(10_000) { imeVisible(hostView!!) }
        compose.onNodeWithContentDescription("Close search", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Document rows").assertIsDisplayed()
        compose.waitUntil(10_000) { !imeVisible(hostView!!) }
        val restoredTop = compose.onNodeWithContentDescription("Search documents").fetchSemanticsNode().boundsInRoot.top
        assertTrue("Header did not restore", abs(originalTop - restoredTop) < 1f)
        compose.runOnIdle { assertFalse(active); assertEquals("", query) }
    }

    @Composable
    private fun Header(selected: Boolean, clearSelection: () -> Unit, active: Boolean, query: String,
        onQuery: (String) -> Unit, onSearch: () -> Unit, onClose: () -> Unit) {
        LibraryHeader(
            title = { BreadcrumbTitle(emptyList()) },
            selectionMode = selected, selectedCount = if (selected) 1 else 0, onClearSelection = clearSelection,
            viewMode = LibraryViewMode.LIST, onNewFolder = {}, onImport = {}, onSignatures = {}, onToggleView = {},
            searchActive = active, query = query, onQueryChange = onQuery, onSearch = onSearch, onCloseSearch = onClose,
        )
    }

    private fun imeVisible(view: View): Boolean = ViewCompat.getRootWindowInsets(view)
        ?.isVisible(WindowInsetsCompat.Type.ime()) == true
}
