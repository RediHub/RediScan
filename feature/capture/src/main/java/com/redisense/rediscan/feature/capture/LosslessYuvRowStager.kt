package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import com.redisense.rediscan.core.imaging.NativeImaging
import kotlinx.coroutines.*
import java.io.File
import java.nio.ByteBuffer

/** Allocation fallback preserves the baseline at its selected resolution using one RGB row. */
internal object LosslessYuvRowStager {
    suspend fun stage(frame: OwnedYuvFrame, outputFile: File): File =
        stagePlanes(frame.planes, frame.width, frame.height, frame.rotationDegrees,
            frame.matrix, frame.fullRange, outputFile)

    internal suspend fun stagePlanes(planes: Array<ByteBuffer>, width: Int, height: Int,
        rotation: Int, matrix: Int, fullRange: Boolean, outputFile: File): File {
        require(width > 0 && height > 0 && width.toLong() * height <= MAX_JPEG_FREE_CAPTURE_PIXELS)
        require(rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270)
        require(matrix == 601 || matrix == 709)
        require(planes.size == 3)
        planes.forEachIndexed { index, plane ->
            val w = if (index == 0) width else (width + 1) / 2
            val h = if (index == 0) height else (height + 1) / 2
            require(plane.isDirect && plane.position() == 0)
            YuvPlaneLayout.validate(w, h, w, 1, plane.remaining())
        }
        val swap = rotation == 90 || rotation == 270
        val uprightWidth = if (swap) height else width
        val uprightHeight = if (swap) width else height
        var rowBitmap: Bitmap? = null
        try {
            return withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                val row = Bitmap.createBitmap(uprightWidth, 1, Bitmap.Config.ARGB_8888).also { rowBitmap = it }
                val chromaWidth = (width + 1) / 2
                LosslessBitmapStager.stageRows(uprightWidth, uprightHeight, outputFile) { y, pixels ->
                    // For 90/270 degrees, one output row is a sensor column. A width-one
                    // strided YUV image addresses that column without copying its samples.
                    val column = when (rotation) { 90 -> y; 270 -> width - 1 - y; else -> 0 }
                    val sourceRow = if (rotation == 180) height - 1 - y else y
                    val yOffset = if (swap) column else sourceRow * width
                    val uvOffset = if (swap) column / 2 else (sourceRow / 2) * chromaWidth
                    fun view(index: Int, offset: Int) = planes[index].duplicate().apply { position(offset) }.slice()
                    check(NativeImaging.yuv420ToBitmap(view(0, yOffset), view(1, uvOffset), view(2, uvOffset),
                        if (swap) 1 else width, if (swap) height else 1, width, 1,
                        chromaWidth, 1, chromaWidth, 1, rotation, matrix, fullRange, row)) {
                        "Could not prepare baseline YUV row"
                    }
                    row.getPixels(pixels, 0, uprightWidth, 0, 0, uprightWidth, 1)
                }
            }
        } finally {
            rowBitmap?.recycle()
        }
    }
}
