package com.redisense.rediscan.feature.capture

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HdrOn
import androidx.compose.material.icons.filled.Layers
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.redisense.rediscan.core.data.CaptureMultiFrameMode
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureControlRenderTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.v2.createComposeRule()

    @Test fun selectedFusionAndHdrKeepYellowContainersAcrossRecompositionAndDisabledState() {
        var mode by mutableStateOf(CaptureMultiFrameMode.FUSION_HDR)
        var enabled by mutableStateOf(true)
        compose.setContent {
            Row(Modifier.background(Color.Black), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CaptureModeToggle(Icons.Filled.Layers, "Frame fusion", checked = mode.fusionEnabled,
                    enabled = enabled, onCheckedChange = { mode = mode.withFusionEnabled(it) })
                CaptureModeToggle(Icons.Filled.HdrOn, "HDR", checked = mode.hdrEnabled,
                    enabled = enabled, onCheckedChange = { mode = mode.withHdrEnabled(it) })
            }
        }
        compose.waitForIdle()
        assertYellowContainer("Frame fusion")
        assertYellowContainer("HDR")
        compose.runOnIdle { mode = CaptureMultiFrameMode.OFF }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Frame fusion").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithContentDescription("HDR").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithContentDescription("Frame fusion").assertIsOn()
        compose.onNodeWithContentDescription("HDR").assertIsOn()
        assertYellowContainer("Frame fusion")
        assertYellowContainer("HDR")
        compose.runOnIdle { enabled = false }
        compose.waitForIdle()
        assertYellowContainer("Frame fusion")
        assertYellowContainer("HDR")
        compose.runOnIdle { enabled = true }
        compose.onNodeWithContentDescription("HDR").performClick().assertIsOff()
        compose.onNodeWithContentDescription("Frame fusion").assertIsOn()
        assertYellowContainer("Frame fusion")
    }

    private fun assertYellowContainer(description: String) {
        val pixels = compose.onNodeWithContentDescription(description).captureToImage().toPixelMap()
        var yellowCount = 0
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val color = pixels[x, y]
            if (color.red > 0.9f && color.green > 0.7f && color.blue < 0.15f && color.alpha > 0.95f) yellowCount++
        }
        assertTrue("$description must show a solid yellow selected container, found $yellowCount pixels",
            yellowCount > pixels.width * pixels.height / 3)
    }
}
