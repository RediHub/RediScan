package com.redisense.rediscan.feature.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.os.SystemClock
import com.redisense.rediscan.core.data.CapturePipelinePrefs
import com.redisense.rediscan.core.storage.StoredImageFormat
import com.redisense.rediscan.core.data.PageProcessingItem
import com.redisense.rediscan.core.data.PageProcessingStatus
import com.redisense.rediscan.core.data.PageProcessingTracker
import com.redisense.rediscan.core.data.ProgressNotifications
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.ImageEncoder
import com.redisense.rediscan.core.data.ImageEncodingPrefs
import com.redisense.rediscan.core.imaging.EnhanceMode
import com.redisense.rediscan.core.imaging.NativeImaging
import com.redisense.rediscan.core.imaging.Quad
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One confirmed page waiting for its full-res decode/warp/enhance/write
 * pass. [sourceAlreadyEnhanced] is true for a Re-crop resubmission — the
 * source file is the already-committed (already-enhanced) page, so
 * reapplying [enhanceMode] would double-apply it (e.g. re-thresholding an
 * already-B&W page). [enhanceMode] is still carried through either way —
 * it's always the value written into the committed page row.
 */
data class PageJob(
    val pageId: String,
    val capturedFile: File,
    val quad: Quad,
    val enhanceMode: EnhanceMode,
    val docId: String,
    val sourceAlreadyEnhanced: Boolean = false,
    val rotationDegrees: Int = 0,
)

enum class PageJobStatus { PENDING, DONE, FAILED }

/** Tray display state for one page — session-scoped, in-memory only (no Room to persist into yet). */
data class TrayItem(
    val pageId: String,
    val thumbnail: Bitmap?, // null until this job's turn in the serialized queue comes up
    val status: PageJobStatus,
)

/**
 * SPEC.md §5: "shutter never blocks... decode/warp/enhance/write queued in
 * background." A single serialized worker (`for (job in jobs)` over one
 * Channel) is "one full-res job at a time" — deliberate, not accidental:
 * a 12MP RGB Mat is ~36MB, and SPEC.md warns two or three alive at once
 * risks OOM on low-RAM devices. This is also what the queue-depth guard is
 * protecting: jobs back up behind exactly one worker.
 *
 * Application-scoped (like [CameraController]/[GyroMonitor]), so it
 * survives `CaptureViewModel` recreation and keeps draining across config
 * changes.
 */
@Singleton
class PageProcessingQueue @Inject constructor(
    private val scanLibraryRepository: ScanLibraryRepository,
    private val pageProcessingTracker: PageProcessingTracker,
    private val imageEncoder: ImageEncoder,
    private val imageEncodingPrefs: ImageEncodingPrefs,
    private val capturePipelinePrefs: CapturePipelinePrefs,
    private val processingWorkCoordinator: com.redisense.rediscan.core.ocr.ProcessingWorkCoordinator,
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val TAG = "PageProcessingQueue"
        const val MAX_PENDING_BEFORE_THROTTLE = 8 // SPEC.md §5: ">8 pending -> briefly throttle"
        // See MediaImporter.THUMB_MAX_DIMENSION's comment — same value, same reasoning (Library
        // grid ~324px, DocumentDetailScreen grid ~360px+ cells on a typical 3x-density phone).
        const val THUMB_MAX_DIMENSION = 720
        // Aperture (LOS's stock camera app, confirmed via its source) writes the HAL's JPEG straight
        // to disk untouched — zero re-encodes. We can't do that (perspective warp requires a
        // decode/resample/re-encode pass), so every capture pays one unavoidable JPEG generation loss
        // on top of the HAL's own. 92 made that generation visibly lossy on top of the warp's own
        // resampling softening; 97 keeps file size sane while making the loss much closer to invisible.
        private const val THUMB_JPEG_QUALITY = 80
        // Tiny subsampled preview (~128px long edge, ~40KB) for blurred placeholder cards while
        // full-res warp/encode runs in the serialized queue.
        private const val PLACEHOLDER_PREVIEW_MAX_DIM = 128
    }

    private val jobs = Channel<PageJob>(capacity = Channel.UNLIMITED)

    // Enhance is CPU-bound native work (CLAHE/Sauvola) — isolating it onto
    // its own single-parallelism Default worker (rather than lumping it
    // into the IO calls around it) matches SPEC.md's threading table and
    // resolves Batch 2's deferred note in CaptureViewModel.warpAndSave
    // ("move Enhance to Dispatchers.Default.limitedParallelism(1) when the
    // queue lets multiple pages process concurrently").
    private val enhanceDispatcher = Dispatchers.Default.limitedParallelism(1)

    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _pendingCount = MutableStateFlow(0)
    val pendingCount: StateFlow<Int> = _pendingCount.asStateFlow()

    private val _trayItems = MutableStateFlow<List<TrayItem>>(emptyList())
    val trayItems: StateFlow<List<TrayItem>> = _trayItems.asStateFlow()

    // "N of M" notification while this session's batch drains — M is redefined to the current
    // pending depth whenever the queue was empty right before this enqueue (a fresh batch), so a
    // burst of captures after a lull reads as "0 of 4," not a stale count left over from an
    // earlier, already-finished batch.
    private val totalInBatch = AtomicInteger(0)

    init {
        workerScope.launch { for (job in jobs) processJob(job) } // single consumer = "one full-res job at a time"
    }

    /** Pre-registers all pages in a save batch so DocumentDetailScreen renders all placeholder cards at once. */
    fun registerPendingBatch(docId: String, pageIds: List<String>) {
        if (pageIds.isEmpty()) return
        pageProcessingTracker.upsertBatch(
            pageIds.map { PageProcessingItem(it, docId, PageProcessingStatus.PENDING) },
        )
    }

    fun enqueue(job: PageJob) {
        upsertTrayItem(TrayItem(job.pageId, thumbnail = null, status = PageJobStatus.PENDING))
        pageProcessingTracker.upsert(PageProcessingItem(job.pageId, job.docId, PageProcessingStatus.PENDING))
        if (_pendingCount.value == 0) totalInBatch.set(0)
        _pendingCount.update { it + 1 }
        totalInBatch.incrementAndGet()
        notifyBatchProgress()
        // Decode a tiny ~128px subsampled preview off the main thread for the blurred placeholder card.
        workerScope.launch {
            runCatching {
                val decoded = StagedImageIO.decodeStagedSampled(job.capturedFile, PLACEHOLDER_PREVIEW_MAX_DIM)
                    ?: return@runCatching
                val preview = if (job.rotationDegrees != 0) {
                    rotateBitmapByDegrees(decoded, job.rotationDegrees).also { rotated ->
                        if (rotated !== decoded) decoded.recycle()
                    }
                } else {
                    decoded
                }
                if (!pageProcessingTracker.updatePreview(job.pageId, preview) && !preview.isRecycled) {
                    preview.recycle()
                }
            }
        }
        jobs.trySend(job)
    }

    private fun notifyBatchProgress() {
        val total = totalInBatch.get()
        val pending = _pendingCount.value
        if (pending == 0) {
            ProgressNotifications.cancel(context, ProgressNotifications.CAPTURE_NOTIFICATION_ID)
            pageProcessingTracker.clearBatch()
        } else {
            ProgressNotifications.notifyProgress(context, ProgressNotifications.CAPTURE_NOTIFICATION_ID, "Processing pages", (total - pending).coerceAtLeast(0), total)
            pageProcessingTracker.updateBatchProgress((total - pending).coerceAtLeast(0), total)
        }
    }

    private suspend fun processJob(job: PageJob) {
        val startedAt = SystemClock.elapsedRealtime()
        var sourceBitmap: Bitmap? = null
        var destinationBitmap: Bitmap? = null
        var generatedThumbnail: Bitmap? = null
        var retainedThumbnail: Bitmap? = null
        try {
            pageProcessingTracker.updateProgress(job.pageId, 0.08f, active = true)
            val src = withContext(Dispatchers.IO) {
                val decoded = StagedImageIO.decodeStagedFull(job.capturedFile)
                    ?: error("Failed to decode ${job.capturedFile}")
                val rotated = rotateBitmapByDegrees(decoded, job.rotationDegrees)
                if (rotated !== decoded) decoded.recycle()
                rotated
            }.also { sourceBitmap = it }
            pageProcessingTracker.updateProgress(job.pageId, 0.25f, active = true)
            val size = job.quad.outputSize(src.width, src.height)
            val dst = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                .also { destinationBitmap = it }

            val warpedAndEnhanced = if (!job.sourceAlreadyEnhanced) {
                withContext(Dispatchers.IO) {
                    NativeImaging.warpAndEnhanceBitmap(src, dst, job.quad.toFloatArray(), job.enhanceMode.nativeValue)
                }
            } else {
                withContext(Dispatchers.IO) {
                    NativeImaging.warpBitmap(src, dst, job.quad.toFloatArray())
                }
            }
            if (!warpedAndEnhanced) error("Native warp/enhance failed — see Logcat tag rediscan_imaging")
            // The source is no longer needed after warp; release it before encoding.
            src.recycle()
            pageProcessingTracker.updateProgress(job.pageId, 0.60f, active = true)
            val warpedAt = SystemClock.elapsedRealtime()
            val enhanceWaitMs = 0L
            val enhanceNativeMs = 0L
            val enhancedAt = warpedAt

            // Full-size image and JPEG thumbnail encode independently over the read-only bitmap.
            val thumbBitmap = withContext(Dispatchers.Default) { scaleDownToThumb(dst, THUMB_MAX_DIMENSION) }
                .also { generatedThumbnail = it }
            val targetFormat = imageEncodingPrefs.getFormat()
            val targetQuality = imageEncoder.defaultQualityFor(targetFormat)
            val (encodedImage, thumbBytes) = coroutineScope {
                val imageDeferred = async(Dispatchers.IO) { imageEncoder.encode(dst, targetFormat, targetQuality, enhanceMode = job.enhanceMode) }
                val thumbDeferred = async(Dispatchers.IO) { compressJpeg(thumbBitmap) }
                imageDeferred.await() to thumbDeferred.await()
            }
            pageProcessingTracker.updateProgress(job.pageId, 0.88f, active = true)
            val encodedAt = SystemClock.elapsedRealtime()

            withContext(Dispatchers.IO) {
                scanLibraryRepository.commitPage(
                    docId = job.docId,
                    pageId = job.pageId,
                    jpegBytes = encodedImage.bytes,
                    imageFormat = encodedImage.format,
                    thumbBytes = thumbBytes,
                    width = dst.width,
                    height = dst.height,
                    enhanceMode = job.enhanceMode,
                )
            }
            val committedAt = SystemClock.elapsedRealtime()
            val encoderTag = if (encodedImage.format == StoredImageFormat.HEIC) {
                " (${imageEncoder.describeHevcEncoder()})"
            } else ""
            capturePipelinePrefs.reportProcessing(
                "${dst.width}×${dst.height} ${encodedImage.format.name}$encoderTag, quality ${imageEncoder.defaultQualityFor(encodedImage.format)}. " +
                    "Decode/warp ${warpedAt - startedAt} ms; enhancement ${enhancedAt - warpedAt} ms " +
                    "(CPU wait $enhanceWaitMs ms, native $enhanceNativeMs ms); " +
                    "encode/thumbnail ${encodedAt - enhancedAt} ms; storage ${committedAt - encodedAt} ms.")

            upsertTrayItem(TrayItem(job.pageId, thumbBitmap, PageJobStatus.DONE))
            retainedThumbnail = thumbBitmap
            pageProcessingTracker.upsert(PageProcessingItem(job.pageId, job.docId, PageProcessingStatus.DONE, progress = 1f, active = false, previewBitmap = null))
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "Page ${job.pageId} ran out of memory during processing", e)
            upsertTrayItem(TrayItem(job.pageId, thumbnail = null, status = PageJobStatus.FAILED))
            pageProcessingTracker.upsert(PageProcessingItem(job.pageId, job.docId, PageProcessingStatus.FAILED, progress = 0f, active = false, previewBitmap = null))
        } catch (e: Exception) {
            Log.w(TAG, "Page ${job.pageId} failed to process", e)
            upsertTrayItem(TrayItem(job.pageId, thumbnail = null, status = PageJobStatus.FAILED))
            pageProcessingTracker.upsert(PageProcessingItem(job.pageId, job.docId, PageProcessingStatus.FAILED, progress = 0f, active = false, previewBitmap = null))
        } finally {
            // Full-resolution staging can be large. Reclaim pixels even when native work,
            // encoding, or storage fails; only the thumbnail published to the UI survives.
            // For tiny outputs the thumbnail can be the destination bitmap itself.
            listOf(sourceBitmap, destinationBitmap, generatedThumbnail).forEach { bitmap ->
                if (bitmap != null && bitmap !== retainedThumbnail && !bitmap.isRecycled) bitmap.recycle()
            }
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { job.capturedFile.delete() }
            _pendingCount.update { it - 1 }
            notifyBatchProgress()
        }
    }

    /**
     * Upserts by pageId (not append) — this is what makes retake "keep
     * position, keep the pageId" free: a retaken page's new PENDING/DONE
     * item replaces its old tray entry in place, list order preserved.
     */
    private fun upsertTrayItem(item: TrayItem) {
        _trayItems.update { list ->
            val idx = list.indexOfFirst { it.pageId == item.pageId }
            if (idx >= 0) list.toMutableList().apply { this[idx] = item } else list + item
        }
    }

    private fun compressJpeg(bitmap: Bitmap): ByteArray =
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, THUMB_JPEG_QUALITY, out)
            out.toByteArray()
        }

    private fun scaleDownToThumb(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val scale = maxDimension / maxOf(bitmap.width, bitmap.height).toFloat()
        if (scale >= 1f) return bitmap
        val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }
}
