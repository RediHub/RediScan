package com.redisense.rediscan.feature.library

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThumbnailSpacingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun documentThumbnailHasOnlyRowPaddingBelowItAtNormalAndLargeFont() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "spacing-white-page.png")
        Bitmap.createBitmap(200, 282, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.WHITE)
            file.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }
            recycle()
        }
        var fontScale by mutableStateOf(1f)
        var folder by mutableStateOf(false)
        var density = 1f
        compose.setContent {
            density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    LibraryChrome {
                        Column(Modifier.width(360.dp).background(LibraryCanvas).testTag("rows")) {
                            repeat(2) {
                                LibraryRowItem(Uri.fromFile(file), "Generic document", "2 pages · 1.2 MB",
                                    "Modified 1 day ago", folder, false, false, {}, {},
                                    trailingContent = { RowMoreMenu("Generic document") {} })
                            }
                        }
                    }
                }
            }
        }
        try {
            for (scale in listOf(1f, 1.3f)) {
                compose.runOnIdle { fontScale = scale }
                compose.waitUntil(5_000) {
                    val pixels = compose.onNodeWithTag("rows").captureToImage().toPixelMap()
                    (0 until pixels.height).any { y -> pixels[(32 * density).toInt(), y].red > 0.95f }
                }
                val pixels = compose.onNodeWithTag("rows").captureToImage().toPixelMap()
                val whiteRows = (0 until pixels.height).filter { y ->
                    val c = pixels[(32 * density).toInt(), y]
                    c.red > 0.95f && c.green > 0.95f && c.blue > 0.95f
                }
                val first = whiteRows.first()
                val firstEnd = whiteRows.zipWithNext().first { (a, b) -> b - a > 1 }.first
                val rowHeight = pixels.height / 2f
                val bottomGap = rowHeight - firstEnd - 1f
                assertTrue("Bottom gap $bottomGap px should match top $first px at font $scale",
                    abs(bottomGap - first) <= 2.5f * density)
                assertTrue("Thumbnail container leaves blank space: $bottomGap px",
                    bottomGap <= 5f * density)
            }
            // Folder layers still need their original extra height; the document fix is scoped.
            val documentHeight = compose.onNodeWithTag("rows").captureToImage().height
            compose.runOnIdle { folder = true }
            val folderHeight = compose.onNodeWithTag("rows").captureToImage().height
            assertTrue("Folder stack footprint must remain larger", folderHeight > documentHeight + 15f * density)
        } finally {
            file.delete()
        }
    }
}
