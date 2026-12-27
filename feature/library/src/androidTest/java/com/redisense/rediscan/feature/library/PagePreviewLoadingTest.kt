package com.redisense.rediscan.feature.library

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@RunWith(AndroidJUnit4::class)
class PagePreviewLoadingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun swipingShowsPageThumbnailsWhileFullUrisWaitAndThenLoadsTheCorrectImage() {
        val files = mutableListOf<File>()
        val gate = CompletableDeferred<Unit>()
        val resolved = ConcurrentHashMap.newKeySet<String>()
        fun image(color: Int): Uri {
            val file = File.createTempFile("pager-loading-", ".png",
                InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
            files += file
            val bitmap = Bitmap.createBitmap(80, 100, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            return Uri.fromFile(file)
        }
        val thumbnails = listOf(image(0xffff0000.toInt()), image(0xff00ff00.toInt()), image(0xff0000ff.toInt()))
        val full = listOf(image(0xff880000.toInt()), image(0xff008800.toInt()), image(0xff000088.toInt()))
        val pages = thumbnails.mapIndexed { i, uri -> DocumentPageUiRow("page$i", i.toLong(), uri, 80, 100) }
        var showing by mutableStateOf(true)
        try {
            compose.setContent {
                if (showing) {
                PagePreviewPager(
                    pages = pages, initialIndex = 0,
                    resolveUri = { id -> resolved += id; gate.await(); full[id.removePrefix("page").toInt()] },
                    highlightQuery = null, loadHighlights = { _, _ -> emptyList() }, pageBusy = null,
                    onRotate = {}, onExportImageRequested = { _, _ -> }, onExportPdfRequested = {},
                    observePlacements = { flowOf(emptyList()) }, resolveSignatureUri = { null },
                    resolveSignatureAspect = { 1f }, onAddSignature = {}, onEditPlacement = { _, _ -> },
                )
                }
            }
            compose.waitUntil(10_000) { centerIs(red = 1f, green = 0f, blue = 0f) }
            assertTrue("next page URI resolves before the swipe", "page1" in resolved)
            compose.onRoot().performTouchInput { swipeLeft(durationMillis = 400) }
            compose.onNodeWithText("2/3").assertExists()
            compose.waitUntil(10_000) { centerIs(red = 0f, green = 1f, blue = 0f) }
            assertTrue("full images still blocked while the correct thumbnail is visible", !gate.isCompleted)
            gate.complete(Unit)
            compose.waitUntil(10_000) { centerIs(red = 0f, green = 136f / 255, blue = 0f) }
            compose.onRoot().performTouchInput { swipeRight(durationMillis = 400) }
            compose.onNodeWithText("1/3").assertExists()
            compose.waitUntil(10_000) { centerIs(red = 136f / 255, green = 0f, blue = 0f) }
        } finally {
            gate.complete(Unit)
            compose.runOnIdle { showing = false }
            compose.waitForIdle()
            files.forEach { it.delete() }
        }
    }

    private fun centerIs(red: Float, green: Float, blue: Float): Boolean {
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val color = pixels[pixels.width / 2, pixels.height / 2]
        return kotlin.math.abs(color.red - red) < 0.03f &&
            kotlin.math.abs(color.green - green) < 0.03f && kotlin.math.abs(color.blue - blue) < 0.03f
    }
}
