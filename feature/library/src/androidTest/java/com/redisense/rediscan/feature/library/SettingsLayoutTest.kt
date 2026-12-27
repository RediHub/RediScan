package com.redisense.rediscan.feature.library

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.redisense.rediscan.core.data.CaptureMultiFrameMode
import com.redisense.rediscan.core.storage.StoredImageFormat
import com.redisense.rediscan.core.sync.AccountInfo
import com.redisense.rediscan.sync.gdrive.GDRIVE_PROVIDER_ID
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SettingsLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun compactRowsKeepIndependentTogglesFormatDpiNavigationAndHelp() {
        var format by mutableStateOf(StoredImageFormat.JPEG)
        var mode by mutableStateOf(CaptureMultiFrameMode.FUSION)
        var dpi by mutableIntStateOf(400)
        var uncompressed by mutableStateOf(true)
        var cameraCalls = 0
        compose.setContent {
            MaterialTheme { LibraryChrome {
                Column(Modifier.width(360.dp).height(900.dp).background(LibraryCanvas).verticalScroll(rememberScrollState())) {
                    SettingsScanningSection(format, true, uncompressed, mode, dpi, "Encoder notice",
                        { format = it }, { uncompressed = it }, { mode = it }, { dpi = it }, { cameraCalls++ }, true)
                }
            } }
        }
        compose.onNodeWithText("Scanning & image quality").assertIsDisplayed()
        compose.onNodeWithText("HEIC").performClick()
        compose.runOnIdle { assertEquals(StoredImageFormat.HEIC, format) }
        compose.onNodeWithContentDescription("About Frame fusion").performClick()
        compose.onNodeWithText(SettingsHelp.FUSION).assertIsDisplayed()
        compose.runOnIdle { assertEquals(CaptureMultiFrameMode.FUSION, mode) }
        compose.onNodeWithContentDescription("Close Frame fusion information").performClick()
        compose.onNodeWithContentDescription("Frame fusion").assertIsOn().performClick()
        compose.onNodeWithContentDescription("HDR processing").assertIsOff().performClick()
        compose.runOnIdle { assertFalse(mode.fusionEnabled); assertTrue(mode.hdrEnabled) }
        compose.onNodeWithContentDescription("Uncompressed capture").performClick()
        compose.runOnIdle { assertFalse(uncompressed) }
        compose.onNodeWithContentDescription("About Camera compatibility").performClick()
        compose.runOnIdle { assertEquals(0, cameraCalls) }
        compose.onNodeWithContentDescription("Close Camera compatibility information").performClick()
        compose.onNodeWithText("Camera compatibility").performClick()
        compose.runOnIdle { assertEquals(1, cameraCalls) }
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        compose.runOnIdle { assertEquals(500, dpi) }
        compose.onNodeWithText("Encoder notice").assertIsDisplayed()
    }

    @Test fun layoutAndSettingsBottomBarUseTheSamePaletteInLightAndDarkHosts() {
        var light by mutableStateOf(true)
        var width by mutableIntStateOf(360)
        var fontScale by mutableFloatStateOf(1f)
        var background: Color? = null
        var foreground: Color? = null
        var accent: Color? = null
        val green = Color(0xFFAAF0BA)
        compose.setContent {
            val density = LocalDensity.current.density
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale), LocalConfiguration provides config) {
                MaterialTheme(colorScheme = if (light) lightColorScheme(primary = green) else darkColorScheme(primary = green)) {
                    LibraryChrome {
                        val colors = MaterialTheme.colorScheme
                        SideEffect { background = colors.background; foreground = colors.onSurface; accent = colors.primary }
                        Column(Modifier.width(width.dp).height(900.dp).background(LibraryCanvas).testTag("settings-scene")) {
                            Text("Settings", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(16.dp))
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                                SettingsScanningSection(StoredImageFormat.HEIC, true, true, CaptureMultiFrameMode.FUSION,
                                    400, null, {}, {}, {}, {}, {}, true)
                                SettingsGroupDivider()
                                SettingsGroupTitle("Sync & backup", SettingsHelp.SYNC)
                                SettingsSyncSection(null, null, null, SyncStatus.Idle, null, {}, {}, {}, {}, {}, {})
                                SettingsGroupDivider()
                                SettingsStorageSection("/storage/emulated/0/Android/media/com.redisense.rediscan", null)
                            }
                            Box(Modifier.testTag("settings-bar")) { BottomNavBar(BottomNavTab.SETTINGS) {} }
                        }
                    }
                }
            }
        }
        for ((label, isLight, w, scale) in listOf(
            arrayOf<Any>("reference", true, 360, 1f),
            arrayOf<Any>("narrow-large", false, 320, 1.3f),
        )) {
            compose.runOnIdle { light = isLight as Boolean; width = w as Int; fontScale = scale as Float }
            compose.waitForIdle()
            compose.runOnIdle {
                assertEquals(LibraryCanvas, background)
                assertEquals(LibraryText, foreground)
                assertEquals(green, accent)
            }
            compose.onNodeWithText("Scanning & image quality").assertIsDisplayed()
            compose.onNodeWithContentDescription("Uncompressed capture").assertIsDisplayed()
            val pixels = compose.onNodeWithTag("settings-bar").captureToImage().toPixelMap()
            assertEquals(LibrarySurface, pixels[2, 2])
            val selected = compose.onNode(hasText("Settings") and hasAnyAncestor(hasTestTag("settings-bar")))
                .captureToImage().toPixelMap()
            val hasReadableAccent = (0 until selected.height).any { y -> (0 until selected.width).any { x ->
                val p = selected[x, y]
                kotlin.math.abs(p.red - green.red) < .03f && kotlin.math.abs(p.green - green.green) < .03f &&
                    kotlin.math.abs(p.blue - green.blue) < .03f
            } }
            assertTrue("Selected Settings label must use the readable accent", hasReadableAccent)
            val output = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "settings-v52-$label.png")
            output.outputStream().use {
                compose.onNodeWithTag("settings-scene").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Test fun connectedSyncRetainsErrorsPauseResumeAndUnlinkAndStorageDetails() {
        var resumes = 0
        var unlinks = 0
        var syncs = 0
        compose.setContent {
            MaterialTheme { LibraryChrome {
                Column(Modifier.width(360.dp).height(800.dp).background(LibraryCanvas)) {
                    SettingsSyncSection(GDRIVE_PROVIDER_ID, AccountInfo("Tester", "tester@example.invalid"), null,
                        SyncStatus.Error("Offline"), Long.MAX_VALUE, {}, {}, { syncs++ }, {}, { resumes++ }, { unlinks++ })
                    SettingsStorageSection("/storage/emulated/0/Android/media/example", "Storage notice")
                }
            } }
        }
        compose.onNodeWithText("Sync failed: Offline").assertIsDisplayed()
        compose.onNodeWithText("Sync is paused").assertIsDisplayed()
        compose.onNodeWithText("Resume").performClick()
        compose.onNodeWithText("Unlink").performClick()
        compose.onNodeWithText("Sync now").performClick()
        compose.runOnIdle { assertEquals(1, resumes); assertEquals(1, unlinks); assertEquals(1, syncs) }
        compose.onNodeWithText("App media folder").performClick()
        compose.onNodeWithText(SettingsHelp.STORAGE + "\n\nLocation\n/storage/emulated/0/Android/media/example").assertIsDisplayed()
    }
}
