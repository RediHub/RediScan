package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.redisense.rediscan.core.imaging.Quad
import java.io.File
import org.junit.Rule
import org.junit.Test

class MaskCropSwitcherTest {
    @get:Rule val compose = createComposeRule()

    @Test fun maskArrivalAndRepeatedSwitchingKeepPreviewDrawable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("mask-switch-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.LTGRAY)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val plane = 512 * 512
        val probabilities = FloatArray(3 * plane)
        for (y in 0 until 512) for (x in 0 until 512) {
            val main = x in 50..460 && y in 40..470
            probabilities[(if (main) 2 else 0) * plane + y * 512 + x] = 1f
        }
        V2Masks.remember(file, StillPrediction(null, probabilities, 512, 512))
        var mode by mutableStateOf(CropMode.FOUR_POINT)
        try {
            compose.setContent {
                MaterialTheme {
                    CaptureReviewScreen(
                        listOf(PendingPage("switch-test", file, 400, 600, Quad.fullFrame(400, 600), mode)),
                        0, {}, {}, {}, {}, {}, {}, {}, {}, {}, onBackToCamera = {},
                        onCropModeChanged = { mode = it },
                    )
                }
            }
            repeat(6) {
                compose.onNodeWithContentDescription("Switch to Mask crop").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText("Visible outline · straightened").fetchSemanticsNodes().isNotEmpty()
                }
                // Force a real render of the asynchronously delivered bitmap. The old
                // disposer recycled it during the null->bitmap state transition.
                compose.onRoot().captureToImage()
                compose.onNodeWithText("Save").assertIsEnabled()
                compose.onNodeWithContentDescription("Switch to 4-point crop").performClick()
                compose.onRoot().captureToImage()
            }
        } finally {
            file.delete()
        }
    }
}
