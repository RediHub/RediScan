package com.redisense.rediscan.feature.capture

import android.graphics.ImageFormat
import android.media.Image
import android.os.Build
import android.annotation.SuppressLint
import com.redisense.rediscan.core.imaging.NativeImaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Owns a packed native YUV420 frame. [planes] are direct views into [nativeHandle]'s storage
 * and remain valid only until [close]. Keep this object open through the synchronous native
 * merge, then close it exactly once (repeated closes are harmless).
 */
internal class OwnedYuvFrame private constructor(
    private val nativeHandle: Long,
    val width: Int,
    val height: Int,
    val planes: Array<ByteBuffer>,
    val matrix: Int,
    val fullRange: Boolean,
    val rotationDegrees: Int,
    val metadata: CaptureFrameMetadata?,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (closed.compareAndSet(false, true)) NativeImaging.releaseYuvFrame(nativeHandle)
    }

    companion object {
        /**
         * Copies, but never closes, the caller-owned Image in [frame]. Copying is row/chunk
         * cancellable and leaves the camera's buffer position and crop untouched.
         */
        @SuppressLint("NewApi")
        suspend fun copy(frame: CapturedPixelFrame): OwnedYuvFrame {
            val context = currentCoroutineContext()
            val pendingHandle = AtomicLong(0L)
            try {
                val owned = withContext(Dispatchers.IO) {
                    context.ensureActive()
                    val image = frame.image
                    require(image.format == ImageFormat.YUV_420_888) { "Expected YUV_420_888" }
                    val width = image.width
                    val height = image.height
                    require(width > 0 && height > 0 && width.toLong() * height <= MAX_JPEG_FREE_CAPTURE_PIXELS) {
                        "YUV frame exceeds the 51MP native staging limit"
                    }
                    require(frame.rotationDegrees == 0 || frame.rotationDegrees == 90 ||
                        frame.rotationDegrees == 180 || frame.rotationDegrees == 270
                    ) { "Rotation must be a clockwise quarter turn" }
                    val crop = image.cropRect
                    require(crop.left == 0 && crop.top == 0 && crop.right == width && crop.bottom == height) {
                        "Partial YUV crop would change capture framing"
                    }

                    val imagePlanes = image.planes
                    require(imagePlanes.size == 3) { "Expected three YUV planes" }
                    val planeBuffers = imagePlanes.map { plane ->
                        plane.buffer.duplicate().slice().also {
                            require(it.isDirect) { "Camera YUV plane is not direct" }
                        }
                    }
                    imagePlanes.forEachIndexed { index, plane ->
                        val planeWidth = if (index == 0) width else (width + 1) / 2
                        val planeHeight = if (index == 0) height else (height + 1) / 2
                        YuvPlaneLayout.validate(
                            planeWidth,
                            planeHeight,
                            plane.rowStride,
                            plane.pixelStride,
                            planeBuffers[index].remaining(),
                        )
                    }

                    val colour = if (Build.VERSION.SDK_INT >= 33) {
                        YuvCaptureStager.colourModel(image.dataSpace)
                    } else {
                        YuvCaptureStager.ColourModel(matrix = 601, fullRange = false)
                    }

                    val handle = NativeImaging.allocateYuvFrame(width, height)
                    check(handle != 0L) { "Could not allocate packed native YUV frame" }
                    pendingHandle.set(handle)
                    context.ensureActive()

                    val destinationPlanes = NativeImaging.yuvFramePlanes(handle)
                        ?: error("Could not access packed native YUV planes")
                    require(destinationPlanes.size == 3) { "Native YUV frame must contain three planes" }
                    imagePlanes.forEachIndexed { index, sourcePlane ->
                        val planeWidth = if (index == 0) width else (width + 1) / 2
                        val planeHeight = if (index == 0) height else (height + 1) / 2
                        YuvPlaneLayout.validate(
                            planeWidth,
                            planeHeight,
                            planeWidth,
                            1,
                            destinationPlanes[index].capacity(),
                        )
                        copyPlaneRows(
                            source = planeBuffers[index],
                            destination = destinationPlanes[index],
                            width = planeWidth,
                            height = planeHeight,
                            rowStride = sourcePlane.rowStride,
                            pixelStride = sourcePlane.pixelStride,
                            context = context,
                        )
                    }

                    context.ensureActive()
                    OwnedYuvFrame(
                        nativeHandle = handle,
                        width = width,
                        height = height,
                        planes = destinationPlanes.map { it.duplicate().apply { clear() } }.toTypedArray(),
                        matrix = colour.matrix,
                        fullRange = colour.fullRange,
                        rotationDegrees = frame.rotationDegrees,
                        metadata = frame.metadata,
                    )
                }

                // Transfer ownership only after withContext's prompt-cancellation handoff.
                check(pendingHandle.compareAndSet(owned.nativeHandle, 0L)) {
                    "Native YUV frame ownership transfer failed"
                }
                return owned
            } finally {
                pendingHandle.getAndSet(0L).takeIf { it != 0L }?.let { NativeImaging.releaseYuvFrame(it) }
            }
        }

        private fun copyPlaneRows(
            source: ByteBuffer,
            destination: ByteBuffer,
            width: Int,
            height: Int,
            rowStride: Int,
            pixelStride: Int,
            context: kotlin.coroutines.CoroutineContext,
        ) {
            context.ensureActive()
            val sourceView = source.duplicate()
            val destinationView = destination.duplicate().apply { clear() }
            if (sourceView.isDirect && destinationView.isDirect &&
                NativeImaging.copyYuvPlaneToBuffer(
                    src = sourceView,
                    srcOffset = sourceView.position(),
                    dst = destinationView,
                    dstOffset = destinationView.position(),
                    width = width,
                    height = height,
                    rowStride = rowStride,
                    pixelStride = pixelStride,
                )
            ) {
                destinationView.position(destinationView.position() + width * height)
                return
            }
            val chunk = ByteArray(minOf(width, COPY_CHUNK_BYTES))
            for (row in 0 until height) {
                context.ensureActive()
                val sourceRow = row.toLong() * rowStride
                var x = 0
                while (x < width) {
                    context.ensureActive()
                    val count = minOf(chunk.size, width - x)
                    if (pixelStride == 1) {
                        val offset = sourceRow + x
                        sourceView.position(offset.toInt())
                        sourceView.get(chunk, 0, count)
                    } else {
                        for (column in 0 until count) {
                            val offset = sourceRow + (x + column).toLong() * pixelStride
                            chunk[column] = sourceView.get(offset.toInt())
                        }
                    }
                    destinationView.put(chunk, 0, count)
                    x += count
                }
            }
        }

        private const val COPY_CHUNK_BYTES = 64 * 1024
    }
}
