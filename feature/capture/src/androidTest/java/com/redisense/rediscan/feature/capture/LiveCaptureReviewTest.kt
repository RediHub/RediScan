package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import com.redisense.rediscan.core.imaging.Quad
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LiveCaptureReviewTest {
    @get:Rule val compose = createComposeRule()

    private fun writePage(file: File): PendingPage {
        val bitmap = Bitmap.createBitmap(400,600,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        bitmap.recycle()
        return PendingPage(file.name,file,400,600,Quad.fullFrame(400,600))
    }

    @Test fun reviewOpensBeforeCaptureFinishesAndRetainsItsRealTextureSurfaceUntilFileHandoff() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("live-review-", ".png",context.cacheDir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val release = CompletableDeferred<Unit>()
        val surfaces = AtomicInteger()
        val destroyed = AtomicInteger()
        val disposals = AtomicInteger()
        var visible by mutableStateOf(true)
        var busy by mutableStateOf(true)
        var pages by mutableStateOf(emptyList<PendingPage>())
        var cameraClicks = 0
        lateinit var capture: Job
        compose.runOnIdle {
            capture = scope.launch {
                release.await()
                val page = withContext(Dispatchers.IO) { writePage(file) }
                pages = listOf(page)
                busy = false
            }
        }
        try {
            compose.setContent {
                MaterialTheme {
                    CaptureReviewHost(visible,busy,camera = {
                        DisposableEffect(Unit) { onDispose { disposals.incrementAndGet();capture.cancel() } }
                        Box(Modifier.fillMaxSize()) {
                            AndroidView(factory = { androidContext ->
                                TextureView(androidContext).apply {
                                    surfaceTextureListener = object: TextureView.SurfaceTextureListener {
                                        override fun onSurfaceTextureAvailable(surface: SurfaceTexture,w: Int,h: Int) { surfaces.incrementAndGet() }
                                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { destroyed.incrementAndGet();return true }
                                        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture,w: Int,h: Int) = Unit
                                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                                    }
                                }
                            },modifier = Modifier.fillMaxSize())
                            Text("Camera action",Modifier.clickable { cameraClicks++ })
                        }
                    },review = {
                        CaptureReviewScreen(pages,0,{}, {}, {}, {}, {}, {}, {}, {}, { visible = true }, onBackToCamera = {}, processing = busy)
                    })
                }
            }
            compose.waitUntil(10_000) { surfaces.get() == 1 }
            compose.runOnIdle { visible = false }
            compose.onNodeWithText("Preparing image…").assertIsDisplayed()
            compose.onNodeWithContentDescription("Processing capture").assertIsDisplayed()
            compose.onNodeWithText("Save").assertIsNotEnabled()
            compose.onNodeWithText("Camera action").assertDoesNotExist()
            compose.onRoot().performTouchInput { click(Offset(5f,5f)) }
            compose.runOnIdle {
                assertEquals(0,cameraClicks)
                assertEquals(0,destroyed.get())
                assertEquals(0,disposals.get())
                assertTrue(capture.isActive)
            }
            compose.onNodeWithText("Keep scanning").performClick()
            compose.runOnIdle { assertTrue(visible);assertEquals(1,surfaces.get());visible = false }
            compose.runOnIdle { release.complete(Unit) }
            compose.waitUntil(10_000) { !busy && disposals.get() == 1 && destroyed.get() == 1 }
            compose.onNodeWithText("Page 1 of 1").assertIsDisplayed()
            compose.onNodeWithText("Save").assertIsEnabled()
            compose.onNodeWithContentDescription("Processing capture").assertDoesNotExist()
            compose.runOnIdle { assertFalse(capture.isCancelled);assertTrue(file.length()>0) }
        } finally { scope.cancel();file.delete() }
    }

    @Test fun finishedCaptureAppendsWithoutResettingExistingCropEdits() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = File.createTempFile("review-existing-", ".png",context.cacheDir)
        val next = File.createTempFile("review-next-", ".png",context.cacheDir)
        var pages by mutableStateOf(listOf(writePage(first).copy(quad=Quad.defaultInset(400,600,.1f))))
        var busy by mutableStateOf(true)
        var index by mutableStateOf(0)
        var saves = 0
        var edits = 0
        try {
            compose.setContent {
                MaterialTheme {
                    CaptureReviewScreen(pages,index,{ index=it },{}, { saves++ },{}, {},{},
                        { edits++;pages=pages.map { it.copy(quad=Quad.fullFrame(400,600)) } },{}, {}, onBackToCamera = {}, processing=busy)
                }
            }
            compose.onNodeWithText("Save").assertIsNotEnabled()
            compose.onNodeWithText("Select all").performClick()
            val edited = pages.single().quad.toFloatArray()
            compose.runOnIdle { assertEquals(1,edits);pages=pages+writePage(next);busy=false }
            compose.onNodeWithText("Page 1 of 2").assertIsDisplayed()
            compose.onNodeWithText("Save").assertIsEnabled()
            compose.runOnIdle { assertArrayEquals(edited,pages.first().quad.toFloatArray(),0f);assertEquals(0,index) }
            compose.onNodeWithText("Save").performClick()
            compose.runOnIdle { assertEquals(1,saves) }
        } finally { first.delete();next.delete() }
    }

    @Test fun failedFirstCaptureKeepsReviewUsableAndDoesNotEnableEmptySave() {
        var busy by mutableStateOf(true)
        var back = 0
        compose.setContent {
            MaterialTheme {
                CaptureReviewScreen(emptyList(),0,{}, {}, {}, {}, {}, {}, {}, {}, { back++ }, onBackToCamera = {},
                    processing=busy,processingMessage="Capture failed: retry from camera")
            }
        }
        compose.runOnIdle { busy=false }
        compose.onNodeWithText("Capture failed: retry from camera").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Keep scanning").performClick()
        compose.runOnIdle { assertEquals(1,back) }
    }
}
