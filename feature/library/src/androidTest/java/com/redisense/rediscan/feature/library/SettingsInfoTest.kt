package com.redisense.rediscan.feature.library

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SettingsInfoTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tappingInformationDoesNotChangeItsSettingAndCloseRestoresInteraction() {
        var checked by mutableStateOf(false)
        var changes = 0
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Row(Modifier.width(360.dp).background(Color(0xFF141518)), verticalAlignment = Alignment.CenterVertically) {
                    Text("Capture", Modifier.weight(1f))
                    SettingsInfoButton("Uncompressed capture", SettingsHelp.UNCOMPRESSED)
                    Switch(checked, { checked = it; changes++ })
                }
            }
        }
        val info = compose.onNodeWithContentDescription("About Uncompressed capture")
        info.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText(SettingsHelp.UNCOMPRESSED).assertIsDisplayed()
        val screenshot = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "settings-help-v51.png")
        screenshot.outputStream().use {
            compose.onNode(isPopup()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.runOnIdle { assertFalse(checked); assertEquals(0, changes) }
        compose.onNodeWithContentDescription("Close Uncompressed capture information").performClick()
        compose.onNodeWithText(SettingsHelp.UNCOMPRESSED).assertDoesNotExist()
        compose.onNode(isToggleable()).performClick()
        compose.runOnIdle { assertTrue(checked); assertEquals(1, changes) }
    }

    @Test fun backDismissesTheFloatingExplanation() {
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.size(360.dp, 600.dp)) {
                    SettingsInfoButton("HDR", SettingsHelp.HDR)
                }
            }
        }
        compose.onNodeWithContentDescription("About HDR").performClick()
        compose.onNodeWithText(SettingsHelp.HDR).assertIsDisplayed()
        Espresso.pressBack()
        compose.onNodeWithText(SettingsHelp.HDR).assertDoesNotExist()
        compose.onNodeWithContentDescription("About HDR").assertIsDisplayed()
    }

    @Test fun longInformationScrollsAndFitsANarrowScreenAtLargeFont() {
        val details = (1..12).joinToString("\n\n") { "Explanation $it. Detailed information remains available without filling the Settings page." }
        var density = 1f
        compose.setContent {
            density = LocalDensity.current.density
            val configuration = Configuration(LocalConfiguration.current).apply { screenWidthDp = 320 }
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalDensity provides Density(density, 1.5f)) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Box(Modifier.size(320.dp, 600.dp).background(Color(0xFF141518))) {
                        SettingsInfoButton("Long setting", details)
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("About Long setting").performClick()
        val popup = compose.onNode(isPopup()).fetchSemanticsNode().boundsInRoot
        assertTrue("Popup exceeds the narrow screen", popup.width <= 288f * density + 2f)
        assertTrue("Popup exceeds its scrollable height", popup.height <= 420f * density + 2f)
        val scroll = compose.onNode(hasScrollAction())
        val before = scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        scroll.performTouchInput { swipeUp() }
        val after = scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue("Long information should scroll", after > before)
        Espresso.pressBack()
        compose.onNode(isPopup()).assertDoesNotExist()
    }
}
