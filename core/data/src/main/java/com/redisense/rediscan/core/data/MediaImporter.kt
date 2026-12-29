package com.redisense.rediscan.core.data

import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.redisense.rediscan.core.imaging.EnhanceMode
import com.redisense.rediscan.core.imaging.NativeImaging
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/**
 * User-facing import (SPEC item 4: gallery/file-picker + Android share intent) — distinct from
 * [LocalImportScanner], which restores op-log sync history from a pasted `.scandoc` folder, not
 * user media. A PDF's pages are rasterized and committed as individual pages (never kept as an
 * embedded PDF), a plain image becomes a page.
 *
 * A pure per-Uri renderer — batch orchestration (which Document each Uri targets, resuming a
 * killed/retried run from a checkpoint) lives in [ImportWorker], the sole caller, since that's a
 * WorkManager-retry concern, not a rendering one.
 */
@Singleton
class MediaImporter @Inject constructor(
    private val repository: ScanLibraryRepository,
    private val importSettingsPrefs: ImportSettingsPrefs,
    private val imageEncoder: ImageEncoder,
    private val imageEncodingPrefs: ImageEncodingPrefs,
    @ApplicationContext private val context: Context,
) {
    /** 1 for a plain image; a PDF's real page count (falls back to 1 if it can't even be opened — the real attempt below will then fail and get skipped same as always). */
    suspend fun pageCountOf(uri: Uri): Int = withContext(Dispatchers.IO) {
        if (!isPdf(uri)) return@withContext 1
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd -> PdfRenderer(pfd).use { it.pageCount } } ?: 1
        }.getOrDefault(1)
    }

    /** PDFs always retain ORIGINAL; image Uris carry the user's selected filter. */
    fun effectiveEnhanceMode(uri: Uri, requestedMode: Int): Int =
        resolveImportedEnhanceMode(isPdf(uri), requestedMode)

    /** Current committed page count in [docId] (used to compute race-free placeholder target totals). */
    suspend fun pageCountInDocument(docId: String): Int =
        repository.getPageCountAndSize(docId).first

    /** Creates a new Document for [uri] under [destFolderId] (name derived from the Uri), returning its id. */
    suspend fun createDestDocument(destFolderId: String?, uri: Uri): String =
        repository.createDocument(destFolderId, defaultName(uri)).id

    /** Permanently removes an empty document (e.g. when every URI in a new-doc import failed). */
    suspend fun deleteDocumentIfEmpty(docId: String) {
        repository.deleteDocumentIfEmptyPermanently(docId)
    }

    /**
     * Imports [uri]'s pages into [docId], skipping the first [startPageIndex] pages — the caller
     * (`ImportWorker`) is responsible for knowing that count from a prior partial run's checkpoint;
     * pages before it are assumed already durably committed. [onPageCommitted] fires after each
     * newly-committed page with the running 1-based total pages committed for THIS Uri (including
     * [startPageIndex]), so the caller can persist an updated resume checkpoint incrementally.
     */
    suspend fun importUriFromPage(
        uri: Uri,
        docId: String,
        startPageIndex: Int,
        enhanceMode: Int = EnhanceMode.ORIGINAL.nativeValue,
        onStageProgress: (Float) -> Unit = {},
        onPageCommitted: suspend (pagesCommittedSoFar: Int) -> Unit,
    ) =
        withContext(Dispatchers.IO) {
            if (isPdf(uri)) importPdfPagesFrom(uri, docId, startPageIndex, onStageProgress, onPageCommitted)
            else importImagePageInto(uri, docId, onStageProgress, onPageCommitted, enhanceMode)
        }

    private fun defaultName(uri: Uri): String =
        displayName(uri)?.substringBeforeLast(".") ?: if (isPdf(uri)) "Imported PDF" else "Imported"

    // A plain file:// Uri (our own locally-cached copy of a share-sheet Uri, see MainActivity's
    // copySharedUriToLocalFile) isn't backed by any ContentProvider, so both getType() and
    // displayName()'s query() come back empty for it — fall back to the Uri's own filesystem path,
    // which content:// Uris don't meaningfully have (their .path is an opaque provider-specific
    // string), so this is a safe no-op addition for every other Uri source.
    internal fun isPdf(uri: Uri): Boolean =
        context.contentResolver.getType(uri) == "application/pdf" ||
            displayName(uri)?.endsWith(".pdf", ignoreCase = true) == true ||
            uri.path?.endsWith(".pdf", ignoreCase = true) == true

    private suspend fun importPdfPagesFrom(
        uri: Uri,
        docId: String,
        startPageIndex: Int,
        onStageProgress: (Float) -> Unit,
        onPageCommitted: suspend (Int) -> Unit,
    ) {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: error("Cannot open $uri")
        pfd.use {
            val configuredDpi = importSettingsPrefs.getDpi()
            PdfRenderer(it).use { renderer ->
                val pageSizesPt = List(renderer.pageCount) { idx ->
                    renderer.openPage(idx).use { p -> p.width to p.height }
                }
                val nativePageDpis = PdfNativeDpiInspector.inspectNativePageDpis(it.fileDescriptor, pageSizesPt)
                for (i in 0 until renderer.pageCount) {
                    if (i < startPageIndex) continue // already committed in a prior run — cheap skip, no render/decode
                    onStageProgress(0.12f)
                    renderer.openPage(i).use { page ->
                        check(page.width > 0 && page.height > 0) { "Invalid PDF page dimensions: ${page.width}x${page.height}" }
                        val effectiveDpi = PdfNativeDpiInspector.resolveEffectiveDpi(
                            configuredDpi = configuredDpi,
                            nativeImageDpi = nativePageDpis[i],
                        )
                        val requestedScale = effectiveDpi / 72f // PdfRenderer's native page size is 72dpi points
                        val maxDimScale = MAX_IMAGE_LONG_EDGE.toFloat() / maxOf(page.width, page.height).toFloat()
                        val maxAreaScale = kotlin.math.sqrt(MAX_IMAGE_PIXELS.toDouble() / (page.width.toDouble() * page.height.toDouble())).toFloat()
                        val renderScale = minOf(requestedScale, maxDimScale, maxAreaScale).coerceAtLeast(0.01f)
                        val targetW = (page.width * renderScale).roundToInt().coerceIn(1, MAX_IMAGE_LONG_EDGE)
                        val targetH = (page.height * renderScale).roundToInt().coerceIn(1, MAX_IMAGE_LONG_EDGE)
                        val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(android.graphics.Color.WHITE) // PDF pages can be transparent — a scanned "page" should read as white paper, not black
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        onStageProgress(0.55f)
                        commitBitmapAsPage(docId, bitmap, EnhanceMode.ORIGINAL, onStageProgress)
                    }
                    onPageCommitted(i + 1)
                }
            }
        }
    }

    private suspend fun importImagePageInto(
        uri: Uri,
        docId: String,
        onStageProgress: (Float) -> Unit,
        onPageCommitted: suspend (Int) -> Unit,
        enhanceMode: Int,
    ) {
        onStageProgress(0.12f)
        val bytes = context.contentResolver.openInputStream(uri)?.use { readBytesCapped(it, MAX_IMPORT_IMAGE_BYTES) }
            ?: error("Cannot open $uri")
        // ImageDecoder applies JPEG/HEIC orientation and produces pixels suitable for processing.
        val bitmap = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setMutableRequired(true)
                val (tw, th) = boundedImageTargetSize(info.size.width, info.size.height, MAX_IMAGE_LONG_EDGE, MAX_IMAGE_PIXELS)
                if (tw != info.size.width || th != info.size.height) {
                    decoder.setTargetSize(tw, th)
                }
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Cannot decode image bounds for $uri" }
            val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, MAX_IMAGE_LONG_EDGE, MAX_IMAGE_PIXELS)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = true
                inSampleSize = sampleSize
            }) ?: error("Cannot decode $uri")
        }
        val mutableBitmap = try {
            ensureMutableSoftwareArgb8888(bitmap)
        } catch (error: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw error
        }
        try {
            val mode = EnhanceMode.entries.firstOrNull { it.nativeValue == enhanceMode } ?: EnhanceMode.ORIGINAL
            check(applyImportedImageEnhancement(mutableBitmap, mode)) { "Could not apply ${mode.name} filter" }
            onStageProgress(0.55f)
            commitBitmapAsPage(docId, mutableBitmap, mode, onStageProgress)
            onPageCommitted(1)
        } finally {
            if (!mutableBitmap.isRecycled) mutableBitmap.recycle()
        }
    }

    private suspend fun commitBitmapAsPage(
        docId: String,
        bitmap: Bitmap,
        enhanceMode: EnhanceMode,
        onStageProgress: (Float) -> Unit = {},
    ) {
        var thumb: Bitmap? = null
        try {
            val pageId = UUID.randomUUID().toString()
            val format = imageEncodingPrefs.getFormat()
            val encoded = imageEncoder.encode(bitmap, format, imageEncoder.defaultQualityFor(format), enhanceMode = enhanceMode)
            thumb = scaleDownToThumb(bitmap, THUMB_MAX_DIMENSION)
            val thumbBytes = compressJpeg(thumb, THUMB_JPEG_QUALITY)
            onStageProgress(0.88f)
            val width = bitmap.width
            val height = bitmap.height
            repository.commitPage(docId, pageId, encoded.bytes, thumbBytes, width, height, enhanceMode, encoded.format)
        } finally {
            if (thumb != null && thumb !== bitmap && !thumb.isRecycled) thumb.recycle()
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun displayName(uri: Uri): String? {
        // A plain file:// Uri isn't backed by any ContentProvider, so query() below always misses
        // for our own locally-cached share-sheet copies — recover the original name from the
        // filename itself (MainActivity's copySharedUriToLocalFile names files "<uuid>_<original name>").
        if (uri.scheme == "file") return uri.path?.substringAfterLast('/')?.substringAfter('_', missingDelimiterValue = "")?.takeIf { it.isNotEmpty() }

        var cursor: Cursor? = null
        return try {
            cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) cursor.getString(0) else null
        } catch (e: Exception) {
            null
        } finally {
            cursor?.close()
        }
    }

    private fun compressJpeg(bitmap: Bitmap, quality: Int): ByteArray =
        ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out); out.toByteArray() }

    private fun scaleDownToThumb(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val scale = maxDimension / maxOf(bitmap.width, bitmap.height).toFloat()
        if (scale >= 1f) return bitmap
        return Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
    }

    private companion object {
        const val THUMB_JPEG_QUALITY = 80
        const val MAX_IMPORT_IMAGE_BYTES = 100L * 1024 * 1024
        const val MAX_IMAGE_LONG_EDGE = 6000
        const val MAX_IMAGE_PIXELS = 36_000_000L
        // 200 was legible nowhere it's actually displayed: Library's grid cells render at ~324px
        // and DocumentDetailScreen's 3-col page grid at ~360px+ on a typical 3x-density phone —
        // both well above the old source resolution, so Coil was upscaling a blurry source rather
        // than downsampling a sharp one. Bumped once to 480, then again to 720 (user-requested
        // "next step up") for extra headroom on high-density/tablet-sized grid cells.
        const val THUMB_MAX_DIMENSION = 720
    }
}

internal fun resolveImportedEnhanceMode(isPdf: Boolean, requestedMode: Int): Int =
    if (isPdf) EnhanceMode.ORIGINAL.nativeValue
    else EnhanceMode.entries.firstOrNull { it.nativeValue == requestedMode }?.nativeValue
        ?: EnhanceMode.ORIGINAL.nativeValue

internal fun ensureMutableSoftwareArgb8888(bitmap: Bitmap): Bitmap {
    if (bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.isMutable) return bitmap
    val converted = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        ?: error("Could not prepare image for document processing")
    bitmap.recycle()
    return converted
}

internal fun readBytesCapped(input: java.io.InputStream, maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) error("Imported image exceeds maximum allowed size ($maxBytes bytes)")
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

internal fun boundedImageTargetSize(width: Int, height: Int, maxLongEdge: Int, maxPixels: Long): Pair<Int, Int> {
    if (width <= 0 || height <= 0) return 1 to 1
    val longEdge = maxOf(width, height)
    val area = width.toLong() * height.toLong()
    if (longEdge <= maxLongEdge && area <= maxPixels) return width to height
    val edgeScale = maxLongEdge.toDouble() / longEdge.toDouble()
    val areaScale = kotlin.math.sqrt(maxPixels.toDouble() / area.toDouble())
    val scale = minOf(edgeScale, areaScale, 1.0)
    return (width * scale).roundToInt().coerceIn(1, maxLongEdge) to
        (height * scale).roundToInt().coerceIn(1, maxLongEdge)
}

internal fun computeInSampleSize(width: Int, height: Int, maxLongEdge: Int, maxPixels: Long): Int {
    var sample = 1
    while (
        (maxOf(width / sample, height / sample) > maxLongEdge) ||
        ((width / sample).toLong() * (height / sample).toLong() > maxPixels)
    ) {
        sample *= 2
    }
    return sample
}

/** Shared image-import path: ORIGINAL preserves decoded pixels; other modes use the native filter once. */
internal fun applyImportedImageEnhancement(bitmap: Bitmap, mode: EnhanceMode): Boolean =
    mode == EnhanceMode.ORIGINAL || NativeImaging.applyEnhance(bitmap, mode.nativeValue)
