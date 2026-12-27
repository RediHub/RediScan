package com.redisense.rediscan.feature.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.redisense.rediscan.core.data.BlobFetcher
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.ImageEncoder
import com.redisense.rediscan.core.storage.StoredImageFormat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

enum class ImageFormat(val mime: String, val extension: String) {
    JPEG("image/jpeg", "jpg"),
    HEIC("image/heic", "heic"),
    PNG("image/png", "png"),
}

/**
 * Per-page image export — sibling to [PdfExporter], not a mode flag on it (zero shared library
 * dependency: this needs no pdfbox). Same "export is a view, never the storage format" rule:
 * files land only in [Context.getCacheDir], never the synced SAF tree.
 */
class ImageExporter @Inject constructor(
    private val repository: ScanLibraryRepository,
    private val pageBlobFetcher: BlobFetcher,
    private val imageEncoder: ImageEncoder,
    @ApplicationContext private val context: Context,
) {
    suspend fun export(pageIds: List<String>, format: ImageFormat): List<File> = withContext(Dispatchers.IO) {
        pruneStaleExports(File(context.cacheDir, "exports"))
        pageIds.map { exportOne(it, format) }
    }

    private suspend fun exportOne(pageId: String, format: ImageFormat): File {
        val page = repository.getPage(pageId) ?: error("Page $pageId not found")
        val rawBytes = repository.readPageBytesOrNull(page)
            ?: pageBlobFetcher.fetchIfNeeded(page)
            ?: error("Page file not found for $pageId")
        val outDir = File(context.cacheDir, "exports/images").apply { mkdirs() }
        val safePageId = requireSafeExportToken("pageId", pageId)
        val safeBlobHash = requireSafeExportToken("blobHash", page.blobHash)
        val outFile = File(outDir, "$safePageId~$safeBlobHash.${format.extension}")
        require(outFile.canonicalFile.parentFile == outDir.canonicalFile) {
            "Export path escapes output directory"
        }
        val flattenedBitmap = flattenSignaturesToBitmapOrNull(repository, pageBlobFetcher, page, rawBytes)
        if (flattenedBitmap != null) {
            try {
                when (format) {
                    ImageFormat.PNG -> outFile.outputStream().use { check(flattenedBitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    ImageFormat.JPEG -> outFile.writeBytes(imageEncoder.encode(flattenedBitmap, StoredImageFormat.JPEG).bytes)
                    ImageFormat.HEIC -> outFile.writeBytes(imageEncoder.encode(flattenedBitmap, StoredImageFormat.HEIC, allowJpegFallback = false).bytes)
                }
            } finally {
                if (!flattenedBitmap.isRecycled) flattenedBitmap.recycle()
            }
        } else {
            val stored = StoredImageFormat.detect(rawBytes)
            if ((format == ImageFormat.JPEG && stored == StoredImageFormat.JPEG) ||
                (format == ImageFormat.HEIC && stored == StoredImageFormat.HEIC) ||
                (format == ImageFormat.PNG && stored == StoredImageFormat.PNG)) {
                outFile.writeBytes(rawBytes)
            } else {
                val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: error("Could not decode page $pageId")
                try {
                    when (format) {
                        ImageFormat.PNG -> outFile.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                        ImageFormat.JPEG -> outFile.writeBytes(imageEncoder.encode(bitmap, StoredImageFormat.JPEG).bytes)
                        ImageFormat.HEIC -> outFile.writeBytes(imageEncoder.encode(bitmap, StoredImageFormat.HEIC, allowJpegFallback = false).bytes)
                    }
                } finally { bitmap.recycle() }
            }
        }
        return outFile
    }

    private fun requireSafeExportToken(label: String, value: String): String {
        require(value.isNotBlank() && value != "." && value != ".." && SAFE_TOKEN_REGEX.matches(value)) {
            "Invalid $label token: '$value'"
        }
        return value
    }

    private companion object {
        val SAFE_TOKEN_REGEX = Regex("^[A-Za-z0-9._-]+$")
    }
}
