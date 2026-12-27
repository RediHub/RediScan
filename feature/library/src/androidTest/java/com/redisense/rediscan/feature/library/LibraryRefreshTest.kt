package com.redisense.rediscan.feature.library

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LibraryRefreshTest {
    @get:Rule val compose = createComposeRule()

    @Test fun headerActionsFitNarrowTypicalAndTabletWidthsAtLargeFont() {
        var width by mutableStateOf(360)
        var fontScale by mutableStateOf(1f)
        var accent by mutableStateOf(Color(0xFF9AB8FF))
        val calls = mutableListOf<String>()
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                MaterialTheme(colorScheme = darkColorScheme(primary = accent)) {
                    LibraryChrome {
                        Column(Modifier.width(width.dp).background(LibraryCanvas).testTag("scene")) {
                            LibraryToolbar(
                                title = { BreadcrumbTitle(emptyList()) },
                                viewMode = LibraryViewMode.LIST,
                                onNewFolder = { calls += "folder" }, onImport = { calls += "import" },
                                onSignatures = { calls += "signature" }, onToggleView = { calls += "view" },
                            )
                            LibrarySearchField { calls += "search" }
                        }
                    }
                }
            }
        }
        for (size in listOf(360, 393, 720)) {
            for (scale in listOf(1f, 1.3f)) {
                compose.runOnIdle { width = size; fontScale = scale }
                val scene = compose.onNodeWithTag("scene").fetchSemanticsNode().boundsInRoot
                for (label in listOf("Create folder", "Import documents", "Saved signatures", "Switch to grid view")) {
                    val action = compose.onNodeWithContentDescription(label)
                    action.assertIsDisplayed().assertHasClickAction()
                    val bounds = action.fetchSemanticsNode().boundsInRoot
                    assertTrue("$label clipped at $size/$scale", bounds.left >= scene.left && bounds.right <= scene.right)
                    action.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                }
                compose.onNodeWithText("Library").assertIsDisplayed()
                screenshot("header-${size}-${scale}")
            }
        }
        compose.runOnIdle { width = 360; fontScale = 1.3f; accent = Color(0xFFA8D5BA) }
        compose.onNodeWithContentDescription("Create folder").performClick()
        compose.onNodeWithContentDescription("Import documents").performClick()
        compose.onNodeWithContentDescription("Saved signatures").performClick()
        compose.onNodeWithContentDescription("Switch to grid view").performClick()
        compose.onNodeWithContentDescription("Search documents").performClick()
        compose.runOnIdle { assertEquals(listOf("folder", "import", "signature", "view", "search"), calls) }
        screenshot("header-green-accent")
    }

    @Test fun fieldPickerAndDirectionAreIndependentAndReflectTheirState() {
        var sort by mutableStateOf(LibrarySort.NAME)
        var direction by mutableStateOf(LibrarySortDirection.ASCENDING)
        compose.setContent {
            LibraryChrome {
                Row(Modifier.width(360.dp).background(LibraryCanvas)) {
                    Text("Not synced yet", Modifier.weight(1f))
                    LibrarySortControl(sort, direction, { sort = it }, { direction = it })
                }
            }
        }
        compose.onNodeWithContentDescription("Sort by Name").performClick()
        compose.onNodeWithText("Page count").performClick()
        compose.runOnIdle { assertEquals(LibrarySort.PAGE_COUNT, sort); assertEquals(LibrarySortDirection.ASCENDING, direction) }
        compose.onNodeWithContentDescription("Ascending; sort descending").performClick()
        compose.runOnIdle { assertEquals(LibrarySort.PAGE_COUNT, sort); assertEquals(LibrarySortDirection.DESCENDING, direction) }
        compose.onNodeWithContentDescription("Descending; sort ascending").assertIsDisplayed()
    }

    @Test fun listAndGridKeepLongPressAndRenameIndependentFromOpening() {
        var opens = 0
        var selects = 0
        var rename: String? = null
        compose.setContent {
            LibraryChrome {
                Column(Modifier.width(360.dp).background(LibraryCanvas)) {
                    LibraryRowItem(null, "List document", "2 pages · 1.2 MB", "Modified recently", false,
                        false, false, { opens++ }, { selects++ },
                        trailingContent = { RowMoreMenu("List document") { rename = it } })
                    LibraryGridItem(null, "Grid document", "1 page · 0.7 MB", false,
                        false, false, { opens++ }, { selects++ }, modifier = Modifier.width(160.dp),
                        trailingContent = { RowMoreMenu("Grid document") { rename = it } })
                }
            }
        }
        compose.onNodeWithText("List document").performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(1, selects); assertEquals(0, opens) }
        compose.onNodeWithText("Grid document").performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(2, selects); assertEquals(0, opens) }
        compose.onNodeWithContentDescription("More options for Grid document").performClick()
        compose.onNodeWithText("Rename").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Renamed grid")
        compose.onAllNodesWithText("Rename").onLast().performClick()
        compose.runOnIdle { assertEquals("Renamed grid", rename); assertEquals(0, opens) }
    }

    @Test fun permanentDeleteRequiresConfirmationAndRestoreUsesExactItem() {
        val row = TrashUiRow("trash-id", "Generic scan", "Deleted 1 hour ago · 29 days left", null, TrashKind.DOCUMENT)
        var deletes = 0
        var restored: Pair<String, TrashKind>? = null
        compose.setContent {
            LibraryChrome {
                Column(Modifier.width(360.dp).background(LibraryCanvas).testTag("scene")) {
                    LibraryDestinationHeader("Recently deleted", "Items are kept for 30 days")
                    TrashRowItem(row, false, false, { id, kind -> restored = id to kind }, { deletes++ }, onClick = {}, onLongClick = {})
                }
            }
        }
        screenshot("trash")
        compose.onNodeWithContentDescription("Restore Generic scan").performClick()
        compose.runOnIdle { assertEquals("trash-id" to TrashKind.DOCUMENT, restored) }
        compose.onNodeWithContentDescription("More options for Generic scan").performClick()
        compose.onNodeWithText("Delete permanently").performClick()
        compose.runOnIdle { assertEquals(0, deletes) }
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(0, deletes) }
        compose.onNodeWithContentDescription("More options for Generic scan").performClick()
        compose.onNodeWithText("Delete permanently").performClick()
        compose.onNodeWithText("Delete permanently").performClick()
        compose.runOnIdle { assertEquals(1, deletes) }
    }

    @Test fun scopedColorsPreserveAccentRolesAndDoNotLeakToExcludedScreens() {
        val host = darkColorScheme(primary = Color(0xFFAAF0BA), primaryContainer = Color(0xFF224D33),
            surface = Color(0xFF555555), background = Color(0xFF141518))
        var outer: Color? = null
        var inner: Color? = null
        var accent: Color? = null
        var outsideAfter: Color? = null
        compose.setContent {
            MaterialTheme(colorScheme = host) {
                outer = MaterialTheme.colorScheme.surface
                LibraryChrome {
                    inner = MaterialTheme.colorScheme.surface
                    accent = MaterialTheme.colorScheme.primary
                }
                outsideAfter = MaterialTheme.colorScheme.surface
            }
        }
        compose.runOnIdle {
            assertEquals(host.surface, outer)
            assertEquals(LibrarySurface, inner)
            assertEquals(host.primary, accent)
            assertEquals(host.surface, outsideAfter)
        }
    }

    @Test fun genericDocumentScenesRenderListGridRecentsAndTrash() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "generic-document-v45.png")
        val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.WHITE)
        val ink = android.graphics.Paint().apply { color = android.graphics.Color.DKGRAY; strokeWidth = 3f }
        for (line in 0..12) canvas.drawLine(24f, 32f + line * 20f, 210f, 32f + line * 20f, ink)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val uri = android.net.Uri.fromFile(file)
        var scene by mutableStateOf("library-list")
        var fontScale by mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF9AB8FF))) {
                    LibraryChrome {
                        Column(Modifier.width(360.dp).height(780.dp).background(LibraryCanvas).testTag("scene")) {
                            if (scene.startsWith("library")) {
                                LibraryToolbar({ BreadcrumbTitle(emptyList()) }, LibraryViewMode.LIST, {}, {}, {}, {})
                                LibrarySearchField {}
                                SyncStatusLine(null, null, false, null, true, 0, null, {},
                                    trailingContent = { LibrarySortControl(LibrarySort.NAME, LibrarySortDirection.ASCENDING, {}, {}) })
                            } else {
                                LibraryDestinationHeader(if (scene == "recents") "Recents" else "Recently deleted",
                                    if (scene == "recents") "Recently modified" else "Items are kept for 30 days")
                            }
                            HorizontalDivider(color = LibraryOutline)
                            Column(Modifier.weight(1f)) {
                                when (scene) {
                                    "library-grid" -> androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                                        columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(148.dp),
                                        contentPadding = PaddingValues(16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(16.dp),
                                    ) {
                                        items(4) { index ->
                                            LibraryGridItem(uri, "Generic document ${index + 1}", "2 pages · 1.2 MB", false, false, false, {}, {},
                                                trailingContent = { RowMoreMenu("Generic document ${index + 1}") {} })
                                        }
                                    }
                                    "trash" -> TrashRowItem(
                                        TrashUiRow("test", "Generic document", "Deleted 1 hour ago · 29 days left", null, TrashKind.DOCUMENT),
                                        false, false, { _, _ -> }, {}, onClick = {}, onLongClick = {})
                                    else -> repeat(4) { index ->
                                        LibraryRowItem(uri, "Generic document ${index + 1}", "2 pages · 1.2 MB", "Modified 1 day ago", false, false, false, {}, {},
                                            trailingContent = if (scene == "recents") null else {{ RowMoreMenu("Generic document ${index + 1}") {} }})
                                    }
                                }
                            }
                            BottomNavBar(when(scene) { "recents" -> BottomNavTab.RECENTS; "trash" -> BottomNavTab.TRASH; else -> BottomNavTab.LIBRARY }) {}
                        }
                    }
                }
            }
        }
        for (name in listOf("library-list", "library-grid", "recents", "trash")) {
            compose.runOnIdle { scene = name }
            compose.waitForIdle()
            screenshot(name)
        }
        compose.runOnIdle { scene = "library-list"; fontScale = 1.3f }
        screenshot("library-list-large-font")
        file.delete()
    }

    @Test fun canvasContrastChangesOnlyUnusableForegroundsAndLeavesWidgetSurfacesReadable() {
        val darkText = Color(0xFF111213)
        val lightText = Color(0xFFEAEAEA)
        assertEquals(lightText, canvasForeground(lightText))
        assertEquals(Color(0xFFF3F3F6), canvasForeground(darkText))
        var rootColor: Color? = null
        var cardColor: Color? = null
        val host = lightColorScheme(onBackground = darkText, onSurface = darkText)
        compose.setContent {
            MaterialTheme(colorScheme = host.copy(background = LibraryCanvas, onBackground = canvasForeground(host.onBackground))) {
                Scaffold { padding ->
                    Column(Modifier.padding(padding)) {
                        rootColor = LocalContentColor.current
                        Surface {
                            cardColor = LocalContentColor.current
                            Text("Existing widget")
                        }
                    }
                }
            }
        }
        compose.runOnIdle {
            assertEquals(Color(0xFFF3F3F6), rootColor)
            assertEquals(darkText, cardColor)
        }
    }

    private fun screenshot(name: String) {
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "library-v45")
        directory.mkdirs()
        compose.onNodeWithTag("scene").captureToImage().asAndroidBitmap().let { bitmap ->
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
