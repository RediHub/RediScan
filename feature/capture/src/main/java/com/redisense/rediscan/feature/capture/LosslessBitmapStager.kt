package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Writes a borrowed fused bitmap to a lossless PNG. The caller retains bitmap ownership and
 * must keep it alive until this suspending call returns. Only files created here are removed
 * after cancellation or failure.
 */
internal object LosslessBitmapStager {
    suspend fun stage(bitmap: Bitmap, outputFile: File): File {
        check(!bitmap.isRecycled) { "Fused bitmap was already recycled" }
        require(bitmap.config == Bitmap.Config.ARGB_8888) { "Expected ARGB_8888 fused bitmap" }
        if (outputFile.extension.equals("rgba", ignoreCase = true)) {
            return withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                require(bitmap.width > 0 && bitmap.height > 0 &&
                    bitmap.width.toLong() * bitmap.height <= MAX_JPEG_FREE_CAPTURE_PIXELS) {
                    "Fused bitmap exceeds the 51MP staging limit"
                }
                require(!outputFile.exists()) { "Capture staging must not overwrite an existing file" }
                StagedImageIO.writeStagedRgba(bitmap, outputFile)
            }
        }
        return stageRows(bitmap.width, bitmap.height, outputFile) { y, row ->
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
        }
    }

    /** Streams pixels with one row of scratch storage; no full-frame bitmap required. */
    suspend fun stageRows(width: Int, height: Int, outputFile: File,
        readRow: (Int, IntArray) -> Unit): File {
        val ownsOutput = AtomicBoolean(false)
        try {
            return withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                context.ensureActive()
                require(width > 0 && height > 0 && width.toLong() * height <= MAX_JPEG_FREE_CAPTURE_PIXELS) {
                    "Fused bitmap exceeds the 51MP staging limit"
                }
                val isRgba = outputFile.extension.equals("rgba", ignoreCase = true)
                require(isRgba || outputFile.extension.equals("png", ignoreCase = true)) {
                    "Bitmap staging requires .rgba or .png"
                }
                require(!outputFile.exists()) { "Capture staging must not overwrite an existing file" }
                if (isRgba) {
                    return@withContext StagedImageIO.writeStagedRgbaRows(width, height, outputFile) { y, row ->
                        context.ensureActive()
                        readRow(y, row)
                    }
                }
                val parent = requireNotNull(outputFile.absoluteFile.parentFile)
                check(parent.isDirectory || parent.mkdirs()) { "Cannot create capture staging directory" }

                var temporary: File? = null
                try {
                    temporary = File.createTempFile("capture-fused-", ".png.part", parent)
                    FileOutputStream(temporary).use { stream ->
                        LosslessPngWriter.write(width, height, stream) { y, row ->
                            context.ensureActive()
                            readRow(y, row)
                        }
                        stream.fd.sync()
                    }
                    context.ensureActive()
                    check(temporary.length() > 0L && !outputFile.exists()) {
                        "Invalid fused bitmap staging destination"
                    }
                    check(temporary.renameTo(outputFile)) { "Cannot publish fused bitmap staging" }
                    ownsOutput.set(true)
                    context.ensureActive()
                    outputFile
                } finally {
                    temporary?.delete()
                }
            }
        } catch (failure: Throwable) {
            if (ownsOutput.get()) outputFile.delete()
            throw failure
        }
    }
}
