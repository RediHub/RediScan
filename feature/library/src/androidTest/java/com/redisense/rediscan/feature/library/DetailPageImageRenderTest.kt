package com.redisense.rediscan.feature.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.compose.AsyncImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class DetailPageImageRenderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun nativeVisibleRegionRetainsFineBarsBeyondBoundedCoilPreviewAtZoom() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("viewer-render-", ".png", context.cacheDir)
        val source = Bitmap.createBitmap(SOURCE_SIZE, SOURCE_SIZE, Bitmap.Config.ARGB_8888)
        var reference: Bitmap? = null
        try {
            val row = IntArray(SOURCE_SIZE)
            val random = Random(713)
            var x = 0
            var black = true
            while (x < SOURCE_SIZE) {
                val end = minOf(SOURCE_SIZE, x + random.nextInt(2, 7))
                val color = if (black) 0xff000000.toInt() else 0xffffffff.toInt()
                for (column in x until end) row[column] = color
                x = end
                black = !black
            }
            for (y in 0 until SOURCE_SIZE) source.setPixels(row, 0, SOURCE_SIZE, 0, y, SOURCE_SIZE, 1)
            file.outputStream().use { check(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val uri = Uri.fromFile(file)

            var useNativeRegion by mutableStateOf(false)
            var measuredSize by mutableStateOf(IntSize.Zero)
            var coilLoaded by mutableStateOf(false)
            var coilDecodedSize by mutableStateOf("unknown")
            compose.setContent {
                Box(
                    Modifier
                        .size(200.dp)
                        .onSizeChanged { measuredSize = it }
                        .clipToBounds()
                        .testTag(IMAGE_TAG),
                ) {
                    Box(Modifier.fillMaxSize().graphicsLayer {
                        scaleX = TEST_ZOOM
                        scaleY = TEST_ZOOM
                    }) {
                        if (useNativeRegion) {
                            DetailPageImage(
                                uri = uri,
                                sourceWidth = SOURCE_SIZE,
                                sourceHeight = SOURCE_SIZE,
                                imageSize = measuredSize,
                                viewportSize = measuredSize,
                                zoom = TEST_ZOOM,
                                pan = androidx.compose.ui.geometry.Offset.Zero,
                                active = true,
                            )
                        } else {
                            AsyncImage(
                                model = uri,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                                onSuccess = { result ->
                                    coilDecodedSize = "${result.result.image.width}x${result.result.image.height}"
                                    coilLoaded = true
                                },
                            )
                        }
                    }
                }
            }

            compose.waitUntil(timeoutMillis = 10_000) { measuredSize != IntSize.Zero && coilLoaded }
            val referenceBitmap = expectedZoomedCenter(source, measuredSize.width, measuredSize.height)
            reference = referenceBitmap
            val coilError = meanCenterLineError(referenceBitmap)
            Log.i(LOG_TAG, "Coil URI preview image=$coilDecodedSize, reference mean error=$coilError")

            compose.runOnIdle { useNativeRegion = true }
            compose.waitForIdle()
            compose.onNodeWithTag(IMAGE_TAG).assertExists()
            var lastNativeError = Double.POSITIVE_INFINITY
            val nativeError = try {
                compose.waitUntil(timeoutMillis = 10_000) {
                    lastNativeError = meanCenterLineError(referenceBitmap)
                    lastNativeError < minOf(MIN_NATIVE_ERROR, coilError - MIN_ERROR_REDUCTION)
                }
                lastNativeError
            } catch (failure: Throwable) {
                Log.e(LOG_TAG, "Detail-region wait failed: Coil error=$coilError, native error=$lastNativeError, Coil image=$coilDecodedSize", failure)
                throw failure
            }
            Log.i(LOG_TAG, "Native-region mean error=$nativeError (Coil error=$coilError, Coil image=$coilDecodedSize)")

            assertTrue(
                "native zoom crop should closely match the full-resolution reference: Coil error=$coilError, native error=$nativeError",
                nativeError < MIN_NATIVE_ERROR && coilError - nativeError > MIN_ERROR_REDUCTION,
            )
        } finally {
            reference?.recycle()
            source.recycle()
            file.delete()
        }
    }

    private fun expectedZoomedCenter(source: Bitmap, width: Int, height: Int): Bitmap {
        val expected = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val visibleWidth = source.width / TEST_ZOOM
        val visibleHeight = source.height / TEST_ZOOM
        val left = ((source.width - visibleWidth) / 2f).toInt()
        val top = ((source.height - visibleHeight) / 2f).toInt()
        val sourceRect = Rect(left, top, (left + visibleWidth).toInt(), (top + visibleHeight).toInt())
        Canvas(expected).drawBitmap(source, sourceRect, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
        return expected
    }

    private fun meanCenterLineError(reference: Bitmap): Double {
        val pixels = compose.onNodeWithTag(IMAGE_TAG).captureToImage().toPixelMap()
        check(pixels.width == reference.width && pixels.height == reference.height) {
            "Captured ${pixels.width}x${pixels.height}, reference is ${reference.width}x${reference.height}"
        }
        val y = pixels.height / 2
        val left = pixels.width / 5
        val right = pixels.width * 4 / 5
        var error = 0.0
        var count = 0
        for (x in left until right) {
            val actual = pixels[x, y]
            val expected = reference.getPixel(x, y)
            val expectedLuma = 0.2126 * android.graphics.Color.red(expected) +
                0.7152 * android.graphics.Color.green(expected) + 0.0722 * android.graphics.Color.blue(expected)
            val actualLuma = (0.2126 * actual.red + 0.7152 * actual.green + 0.0722 * actual.blue) * 255.0
            error += kotlin.math.abs(actualLuma - expectedLuma)
            count++
        }
        return error / count
    }

    private companion object {
        const val IMAGE_TAG = "zoomed-page"
        const val LOG_TAG = "DetailPageImageTest"
        const val SOURCE_SIZE = 3600
        const val TEST_ZOOM = 5f
        const val MIN_ERROR_REDUCTION = 15.0
        const val MIN_NATIVE_ERROR = 30.0
    }
}
