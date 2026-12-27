package com.redisense.rediscan.feature.library

import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PagePreviewControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun preloadedPagesHideOnZoomAndTapsToggleBothControlsAndSystemBars() {
        val file = File.createTempFile("viewer-controls-", ".png",
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        val bitmap = Bitmap.createBitmap(96, 120, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xffeeeeee.toInt())
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        val uri = Uri.fromFile(file)
        val pages = (0..2).map { DocumentPageUiRow("page$it", it.toLong(), uri, 96, 120) }
        var showing by mutableStateOf(true)
        var hostView: View? = null
        try {
            compose.setContent {
                hostView = LocalView.current
                if (showing) PagePreviewPager(
                    pages = pages, initialIndex = 0, resolveUri = { uri },
                    highlightQuery = null, loadHighlights = { _, _ -> emptyList() }, pageBusy = null,
                    onRotate = {}, onExportImageRequested = { _, _ -> }, onExportPdfRequested = {},
                    observePlacements = { flowOf(emptyList()) }, resolveSignatureUri = { null },
                    resolveSignatureAspect = { 1f }, onAddSignature = {}, onEditPlacement = { _, _ -> },
                )
            }
            compose.onNodeWithText("1/3").assertIsDisplayed()
            // This page's pointer handler was composed while page0 was still current.
            compose.onRoot().performTouchInput { swipeLeft(durationMillis = 400) }
            compose.onNodeWithText("2/3").assertIsDisplayed()
            pinch(zoomIn = true)
            assertUi(hidden = true, hostView = { hostView })
            compose.onRoot().performTouchInput { click() }
            assertUi(hidden = false, hostView = { hostView })
            // A pan must preserve the user's revealed controls rather than count as a tap.
            compose.onRoot().performTouchInput {
                down(center)
                moveTo(center + Offset(width * 0.15f, 0f))
                up()
            }
            assertUi(hidden = false, hostView = { hostView })
            compose.onRoot().performTouchInput { click() }
            assertUi(hidden = true, hostView = { hostView })
            compose.onRoot().performTouchInput {
                down(center)
                advanceEventTime(800)
                up()
            }
            assertUi(hidden = true, hostView = { hostView })
            pinch(zoomIn = false)
            assertUi(hidden = false, hostView = { hostView })
            compose.onNodeWithText("2/3").assertIsDisplayed()
            // Repeat on the other preloaded page to catch stale current-page state.
            compose.onRoot().performTouchInput { swipeLeft(durationMillis = 400) }
            compose.onNodeWithText("3/3").assertIsDisplayed()
            pinch(zoomIn = true)
            assertUi(hidden = true, hostView = { hostView })
            compose.runOnIdle { showing = false }
            compose.waitUntil(10_000) { systemBarsShown(hostView!!) }
        } finally {
            compose.runOnIdle { showing = false }
            compose.waitForIdle()
            file.delete()
        }
    }

    private fun pinch(zoomIn: Boolean) {
        compose.onRoot().performTouchInput {
            val small = width * 0.08f
            val large = width * 0.35f
            val start = if (zoomIn) small else large
            val end = if (zoomIn) large else small / 2
            down(0, center - Offset(start, 0f))
            down(1, center + Offset(start, 0f))
            for (step in 1..16) {
                val distance = start + (end - start) * step / 16
                moveTo(0, center - Offset(distance, 0f))
                moveTo(1, center + Offset(distance, 0f))
            }
            up(0)
            up(1)
        }
    }

    private fun assertUi(hidden: Boolean, hostView: () -> View?) {
        if (hidden) compose.onNodeWithText("Rotate").assertDoesNotExist()
        else compose.onNodeWithText("Rotate").assertIsDisplayed()
        compose.waitUntil(10_000) {
            val view = hostView() ?: return@waitUntil false
            if (hidden) systemBarsHidden(view) else systemBarsShown(view)
        }
    }

    private fun systemBarsHidden(view: View): Boolean {
        val insets = ViewCompat.getRootWindowInsets(view) ?: return false
        return !insets.isVisible(WindowInsetsCompat.Type.statusBars()) &&
            !insets.isVisible(WindowInsetsCompat.Type.navigationBars())
    }

    private fun systemBarsShown(view: View): Boolean {
        val insets = ViewCompat.getRootWindowInsets(view) ?: return false
        return insets.isVisible(WindowInsetsCompat.Type.statusBars()) &&
            insets.isVisible(WindowInsetsCompat.Type.navigationBars())
    }
}
