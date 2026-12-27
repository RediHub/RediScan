package com.redisense.rediscan.core.data

import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import com.redisense.rediscan.core.ocr.OcrInput
import com.redisense.rediscan.core.ocr.ProcessingWorkCoordinator
import com.redisense.rediscan.core.ocr.TextRecognizer
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * Background OCR worker — SPEC.md §9: "runs in the background after
 * capture, never blocking the shutter... queued behind enhance." Mirrors
 * [com.redisense.rediscan.feature.capture.PageProcessingQueue]'s exact
 * shape (Channel + single serialized consumer + StateFlow-free here since
 * there's no tray UI to update, unlike enhance). Fed by three call sites —
 * [ScanLibraryRepository.commitPage] (fresh capture), backfill
 * (`ScanLibraryRepository.enqueueOcrBackfill`), and imported pages
 * (`LocalImportScanner`'s reconciliation) — one queue, one piece of
 * OCR-invocation logic.
 */
@Singleton
class PageOcrQueue @Inject constructor(
    private val pageDao: PageDao,
    private val repository: ScanLibraryRepository,
    private val recognizer: TextRecognizer,
    private val processingWorkCoordinator: ProcessingWorkCoordinator,
    private val capturePipelinePrefs: CapturePipelinePrefs,
) {
    companion object {
        private const val TAG = "PageOcrQueue"

        // Jobs drain strictly serially (one recognizer, limitedParallelism(1)) — one page
        // that never resolves would otherwise wedge every OCR job queued after it forever.
        private const val OCR_TIMEOUT_MS = 30_000L

        // ML Kit gains nothing from a full-resolution decode (a modern phone camera's raw
        // capture is easily 4000px+ on its long edge) but pays for it in decode memory — every
        // other bitmap-decode call site in this codebase downsamples (CaptureReviewScreen's
        // display decode caps at 1200), this one didn't, and a big-enough page was the likely
        // cause of an OutOfMemoryError here taking down processOne uncaught.
        // internal, not private: ScanLibraryRepository.findSearchHighlights reverses this same
        // sampleSize math (see ocrSampleSize below) to normalize OCR rects, which are recorded
        // in this downsampled bitmap's pixel space, not the page's full-res width/height.
        internal const val OCR_MAX_DIMENSION = 2000
    }

    // Own limitedParallelism(1) — separate from enhance's. "Queued behind
    // enhance" means "after commit," not "shares enhance's worker thread."
    // The shared CPU gate additionally coordinates each asynchronous model pass;
    // this coroutine dispatcher alone does not bound ML Kit's native workers.
    private val ocrDispatcher = Dispatchers.Default.limitedParallelism(1)

    private val jobs = Channel<String>(capacity = Channel.UNLIMITED)
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeCount = java.util.concurrent.atomic.AtomicInteger(0)

    val isActive: Boolean
        get() = activeCount.get() > 0

    init {
        workerScope.launch { for (pageId in jobs) processOneSafely(pageId) }
    }

    fun enqueue(pageId: String) {
        activeCount.incrementAndGet()
        if (jobs.trySend(pageId).isFailure) {
            activeCount.decrementAndGet()
        }
    }

    /**
     * [processOne] catches [Exception], not [Throwable] — an [OutOfMemoryError] or other
     * [Error] there would otherwise escape uncaught and kill this single consumer coroutine
     * for good, silently wedging every OCR job enqueued after it (the channel keeps accepting
     * `enqueue()` calls forever, just with nothing left to drain them) — exactly the queue-wide
     * hang this best-effort-per-page design is supposed to prevent. One page's failure, of any
     * kind, must never take the whole queue down with it.
     */
    private suspend fun processOneSafely(pageId: String) {
        try {
            processOne(pageId)
        } catch (e: Throwable) {
            if (e is CancellationException) coroutineContext.ensureActive()
            Log.w(TAG, "OCR crashed for page $pageId", e)
        } finally {
            activeCount.updateAndGet { if (it > 0) it - 1 else 0 }
        }
    }

    private suspend fun processOne(pageId: String) {
        val started = SystemClock.elapsedRealtime()
        var waitMs = 0L
        var decodeMs = 0L
        var dimensions = "not decoded"
        val stages = mutableListOf<String>()
        fun report(outcome: String) = capturePipelinePrefs.reportOcr(
            "$outcome. $dimensions; OCR slot wait $waitMs ms; decode $decodeMs ms; " +
                stages.joinToString("; ") + "; total ${SystemClock.elapsedRealtime() - started} ms.")
        try {
            val page = pageDao.getById(pageId) ?: return // deleted/gone before its turn — nothing to OCR
            // Backfill and imports can enqueue the same page before its first pass finishes.
            // A retake clears ocrHash in commitPage, so it still receives fresh recognition.
            if (!page.ocrHash.isNullOrBlank() || page.deleted) return
            val bytes = repository.readPageBytesOrNull(page) ?: return // blob not local yet, retried by next backfill pass
            val waitingAt = SystemClock.elapsedRealtime()
            val result = withTimeoutOrNull(OCR_TIMEOUT_MS) {
                // Acquire before decode: a timed-out task cannot accumulate more decoded
                // bitmaps or start another model while ML Kit still owns the first input.
                processingWorkCoordinator.recognize { flight ->
                    waitMs = SystemClock.elapsedRealtime() - waitingAt
                    val decodingAt = SystemClock.elapsedRealtime()
                    val bitmap = decodeSampledBitmap(bytes, OCR_MAX_DIMENSION)
                        ?: error("Failed to decode page $pageId for OCR")
                    OcrInput(bitmap, flight).use { input ->
                        decodeMs = SystemClock.elapsedRealtime() - decodingAt
                        dimensions = "${bitmap.width}×${bitmap.height}"
                        withContext(ocrDispatcher) {
                            recognizer.recognize(input) { script, elapsed -> stages += "$script $elapsed ms" }
                        }
                    }
                }
            }
            if (result == null) {
                if (dimensions == "not decoded") waitMs = SystemClock.elapsedRealtime() - waitingAt
                report("OCR timed out; unfinished model keeps its input until completion")
                Log.w(TAG, "OCR timed out for page $pageId")
            } else {
                // A retake can replace the page while the asynchronous model runs.
                if (pageDao.getById(pageId)?.blobHash != page.blobHash) {
                    report("OCR discarded because page changed")
                    return
                }
                val storingAt = SystemClock.elapsedRealtime()
                repository.recordOcrResult(pageId, result)
                stages += "index/storage ${SystemClock.elapsedRealtime() - storingAt} ms"
                report("OCR complete")
            }
        } catch (e: Exception) {
            if (e is CancellationException) coroutineContext.ensureActive()
            // Best-effort — page just stays ocrHash == null, picked up by the next periodic
            // backfill sweep (RediScanApp's "ocr_backfill_periodic" work).
            Log.w(TAG, "OCR failed for page $pageId", e)
            report("OCR failed")
        }
    }

    private fun decodeSampledBitmap(bytes: ByteArray, maxDimension: Int): android.graphics.Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)

        val opts = BitmapFactory.Options().apply { inSampleSize = ocrSampleSize(bounds.outWidth, bounds.outHeight, maxDimension) }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}

/**
 * Same power-of-2 [BitmapFactory.Options.inSampleSize] [PageOcrQueue.decodeSampledBitmap] picks
 * for a [width]x[height] source capped under [maxDimension] — pulled out so
 * [ScanLibraryRepository.findSearchHighlights] can derive the exact bitmap dimensions ML Kit
 * actually saw (rects are recorded in *that* pixel space) from just the page's full-res
 * width/height, without duplicating the formula and risking it drifting out of sync.
 */
fun ocrSampleSize(width: Int, height: Int, maxDimension: Int = PageOcrQueue.OCR_MAX_DIMENSION): Int {
    var sampleSize = 1
    while (width / sampleSize > maxDimension || height / sampleSize > maxDimension) sampleSize *= 2
    return sampleSize
}
