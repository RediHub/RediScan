package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redisense.rediscan.core.imaging.NativeImaging
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LosslessYuvRowStagerTest {
    private data class OwnedFrame(val width: Int, val height: Int, val handle: Long, val planes: Array<ByteBuffer>) : AutoCloseable {
        override fun close() = NativeImaging.releaseYuvFrame(handle)
    }

    private fun newFrame(width: Int, height: Int): OwnedFrame {
        val handle = NativeImaging.allocateYuvFrame(width, height)
        check(handle != 0L) { "native YUV frame allocation failed" }
        val planes = requireNotNull(NativeImaging.yuvFramePlanes(handle))
        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        for (y in 0 until height) for (x in 0 until width) {
            planes[0].put(y * width + x, (42 + x * 29 + y * 37).toByte())
        }
        for (y in 0 until chromaHeight) for (x in 0 until chromaWidth) {
            val index = y * chromaWidth + x
            planes[1].put(index, (56 + x * 43 + y * 31).toByte())
            planes[2].put(index, (202 - x * 37 - y * 29).toByte())
        }
        return OwnedFrame(width, height, handle, planes)
    }

    private fun tempDirectory(): File {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        return File.createTempFile("lossless-yuv-row-", ".dir", cache).also {
            check(it.delete() && it.mkdir())
        }
    }

    private fun assertSamePixels(expected: Bitmap, actual: Bitmap, label: String) {
        assertEquals("$label width", expected.width, actual.width)
        assertEquals("$label height", expected.height, actual.height)
        for (y in 0 until expected.height) for (x in 0 until expected.width) {
            assertEquals("$label pixel ($x,$y)", expected.getPixel(x, y), actual.getPixel(x, y))
        }
    }

    @Test
    fun oddSizedDistinctChromaRowsMatchNativeFullFrameForEveryRotationAndColourMode() = runBlocking {
        val width = 5
        val height = 3
        val frame = newFrame(width, height)
        val directory = tempDirectory()
        try {
            for ((matrix, fullRange) in listOf(601 to false, 709 to true)) {
                for (rotation in listOf(0, 90, 180, 270)) {
                    val swapped = rotation == 90 || rotation == 270
                    val expected = Bitmap.createBitmap(
                        if (swapped) height else width,
                        if (swapped) width else height,
                        Bitmap.Config.ARGB_8888,
                    )
                    try {
                        assertTrue(NativeImaging.yuv420ToBitmap(
                            frame.planes[0].duplicate(), frame.planes[1].duplicate(), frame.planes[2].duplicate(),
                            width, height, width, 1, (width + 1) / 2, 1, (width + 1) / 2, 1,
                            rotation, matrix, fullRange, expected,
                        ))
                        val output = File(directory, "mode-$matrix-$fullRange-rotation-$rotation.png")
                        LosslessYuvRowStager.stagePlanes(
                            frame.planes, width, height, rotation, matrix, fullRange, output,
                        )
                        val decoded = requireNotNull(BitmapFactory.decodeFile(output.absolutePath))
                        try {
                            assertSamePixels(expected, decoded, "matrix=$matrix fullRange=$fullRange rotation=$rotation")
                        } finally {
                            decoded.recycle()
                        }
                    } finally {
                        expected.recycle()
                    }
                }
            }
        } finally {
            frame.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun cancellationRemovesPartialPngAndExistingDestinationIsNeverOverwritten() = runBlocking {
        val directory = tempDirectory()
        try {
            val cancelledOutput = File(directory, "cancelled.png")
            var cancelled = false
            try {
                LosslessBitmapStager.stageRows(8, 4, cancelledOutput) { row, pixels ->
                    pixels.fill(0xFF123456.toInt())
                    if (row == 1) throw CancellationException("synthetic row cancellation")
                }
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue("row callback cancellation should propagate", cancelled)
            assertFalse("cancelled output should not be published", cancelledOutput.exists())
            assertTrue(
                "partial PNG must be deleted",
                directory.listFiles().orEmpty().none { it.name.endsWith(".part") },
            )

            val existingOutput = File(directory, "existing.png")
            val originalBytes = byteArrayOf(7, 11, 19, 23)
            existingOutput.writeBytes(originalBytes)
            var callbackCalled = false
            try {
                LosslessBitmapStager.stageRows(2, 2, existingOutput) { _, _ -> callbackCalled = true }
                throw AssertionError("existing destination should be rejected")
            } catch (_: IllegalArgumentException) {
                // The caller-owned file stays untouched when staging refuses to overwrite it.
            }
            assertFalse("rows should not be read for an existing destination", callbackCalled)
            assertTrue("existing bytes changed", existingOutput.readBytes().contentEquals(originalBytes))
        } finally {
            directory.deleteRecursively()
        }
    }
}
