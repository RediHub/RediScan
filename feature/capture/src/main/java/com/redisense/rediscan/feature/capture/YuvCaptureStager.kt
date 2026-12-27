package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.DataSpace
import android.media.Image
import android.os.Build
import androidx.annotation.RequiresApi
import com.redisense.rediscan.core.imaging.NativeImaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Converts a still's camera-processed YUV pixels directly into one upright bitmap and stages
 * them as PNG, avoiding an intermediate lossy JPEG. Not RAW, HDR, or a zero-conversion path:
 * 8-bit YUV-to-RGB conversion still rounds samples. PNG preserves the converted pixels.
 *
 * Caller owns [Image] and MUST keep it open until this suspending call returns, then close it
 * in finally. We never close it ourselves or retain its direct plane buffers after returning.
 * Only full-frame crops are accepted, so downstream page coordinates remain unchanged.
 */
internal object YuvCaptureStager {
    suspend fun stage(image: Image, rotationDegrees: Int, outputFile: File): File {
        // Covers withContext's prompt-cancellation handoff, even if cancellation arrives just
        // after the IO block completed successfully. Never remove a pre-existing caller file.
        val ownsOutput = AtomicBoolean(false)
        try {
            return withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                require(image.format == ImageFormat.YUV_420_888) { "Expected YUV_420_888" }
                val width = image.width
                val height = image.height
                val crop = image.cropRect
                require(crop.left == 0 && crop.top == 0 && crop.right == width && crop.bottom == height) {
                    "Partial YUV crop would change capture framing"
                }
                val (uprightWidth, uprightHeight) = YuvPlaneLayout.uprightSize(width, height, rotationDegrees)
                // Covers the intended 12/24/50MP experiment, but not an accidental 200MP frame.
                require(width.toLong() * height <= MAX_JPEG_FREE_CAPTURE_PIXELS) { "YUV frame exceeds staging memory limit" }
                val isRgba = outputFile.extension.equals("rgba", ignoreCase = true)
                require(isRgba || outputFile.extension.equals("png", ignoreCase = true)) {
                    "YUV staging requires .rgba or .png"
                }
                require(!outputFile.exists()) { "Capture staging must not overwrite an existing file" }
                val parent = requireNotNull(outputFile.absoluteFile.parentFile)
                check(parent.isDirectory || parent.mkdirs()) { "Cannot create capture staging directory" }

                val planes = image.planes
                require(planes.size == 3) { "Expected three YUV planes" }
                // slice() honours the supplied position/limit, and gives JNI a base address
                // corresponding to its first available sample. No camera-owned buffer mutated.
                val buffers = planes.map { plane ->
                    plane.buffer.duplicate().slice().also { require(it.isDirect) { "Non-direct camera plane" } }
                }
                planes.forEachIndexed { index, plane ->
                    val planeWidth = if (index == 0) width else (width + 1) / 2
                    val planeHeight = if (index == 0) height else (height + 1) / 2
                    YuvPlaneLayout.validate(planeWidth, planeHeight, plane.rowStride, plane.pixelStride, buffers[index].remaining())
                }
                val colour = if (Build.VERSION.SDK_INT >= 33) colourModel(image.dataSpace) else ColourModel(601, false)
                var bitmap: Bitmap? = null
                var temporary: File? = null
                try {
                    bitmap = Bitmap.createBitmap(uprightWidth, uprightHeight, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
                    currentCoroutineContext().ensureActive()
                    check(NativeImaging.yuv420ToBitmap(
                        buffers[0], buffers[1], buffers[2], width, height,
                        planes[0].rowStride, planes[0].pixelStride,
                        planes[1].rowStride, planes[1].pixelStride,
                        planes[2].rowStride, planes[2].pixelStride,
                        rotationDegrees, colour.matrix, colour.fullRange, bitmap,
                    )) { "Native YUV conversion failed" }
                    currentCoroutineContext().ensureActive()
                    val upright = checkNotNull(bitmap)
                    if (isRgba) {
                        StagedImageIO.writeStagedRgba(upright, outputFile)
                        ownsOutput.set(true)
                        return@withContext outputFile
                    }
                    temporary = File.createTempFile("capture-yuv-", ".png.part", parent)
                    val stagingContext = currentCoroutineContext()
                    FileOutputStream(temporary).use { stream ->
                        LosslessPngWriter.write(upright.width, upright.height, stream) { y, row ->
                            stagingContext.ensureActive()
                            upright.getPixels(row, 0, upright.width, 0, y, upright.width, 1)
                        }
                        stream.fd.sync()
                    }
                    currentCoroutineContext().ensureActive()
                    check(temporary.length() > 0L && !outputFile.exists()) { "Invalid capture staging destination" }
                    check(temporary.renameTo(outputFile)) { "Cannot publish staged YUV capture" }
                    ownsOutput.set(true)
                    currentCoroutineContext().ensureActive()
                    outputFile
                } finally {
                    bitmap?.recycle()
                    temporary?.delete()
                }
            }
        } catch (failure: Throwable) {
            if (ownsOutput.get()) outputFile.delete()
            // A 50MP RGBA bitmap is ~200MB. Devices with insufficient capture headroom
            // must release this experiment's resources and take the existing JPEG path.
            if (failure is OutOfMemoryError) {
                throw IllegalStateException("Insufficient memory for full-resolution YUV staging", failure)
            }
            throw failure
        }
    }

    internal data class ColourModel(val matrix: Int, val fullRange: Boolean)

    @RequiresApi(33)
    internal fun colourModel(dataSpace: Int): ColourModel {
        // Camera drivers sometimes omit dataspace. Use the conventional camera YUV default
        // in that case, explicitly not claiming device-calibrated colour reproduction.
        if (dataSpace == DataSpace.DATASPACE_UNKNOWN) return ColourModel(601, false)
        val matrix = when (DataSpace.getStandard(dataSpace)) {
            DataSpace.STANDARD_UNSPECIFIED,
            DataSpace.STANDARD_BT601_625,
            DataSpace.STANDARD_BT601_525 -> 601
            DataSpace.STANDARD_BT709 -> 709
            else -> error("Unsupported wide-gamut YUV dataspace")
        }
        require(DataSpace.getTransfer(dataSpace) in setOf(
            DataSpace.TRANSFER_UNSPECIFIED, DataSpace.TRANSFER_SMPTE_170M,
            DataSpace.TRANSFER_SRGB, DataSpace.TRANSFER_GAMMA2_2,
        )) { "Unsupported YUV transfer function (HDR/linear)" }
        val fullRange = when (DataSpace.getRange(dataSpace)) {
            DataSpace.RANGE_FULL -> true
            DataSpace.RANGE_UNSPECIFIED, DataSpace.RANGE_LIMITED -> false
            else -> error("Unsupported YUV sample range")
        }
        return ColourModel(matrix, fullRange)
    }
}
