package com.redisense.rediscan.core.data

import android.graphics.Bitmap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class PageProcessingStatus { PENDING, DONE, FAILED }

data class PageProcessingItem(
    val pageId: String,
    val docId: String,
    val status: PageProcessingStatus,
    val progress: Float = 0f,
    val active: Boolean = false,
    val previewBitmap: Bitmap? = null,
)

/** "N of M" while this batch drains — null once nothing is in flight. */
data class PageBatchProgress(val current: Int, val total: Int)

/**
 * Bridges `feature:capture`'s `PageProcessingQueue` and `ImportWorker` into plain Flows
 * `feature:library` can observe for banners and live placeholder page cards — same reasoning as
 * [ImportProgressTracker]: the feature modules don't depend on each other, so a shared `core:data`
 * singleton is how progress crosses that boundary.
 */
@Singleton
class PageProcessingTracker @Inject constructor() {
    private val _items = MutableStateFlow<List<PageProcessingItem>>(emptyList())
    val items: StateFlow<List<PageProcessingItem>> = _items.asStateFlow()

    private val _batchProgress = MutableStateFlow<PageBatchProgress?>(null)
    val batchProgress: StateFlow<PageBatchProgress?> = _batchProgress.asStateFlow()

    /** Per-document target total page count during an active [ImportWorker] batch (existing + incoming). */
    private val _importTargetTotalByDoc = MutableStateFlow<Map<String, Int>>(emptyMap())
    val importTargetTotalByDoc: StateFlow<Map<String, Int>> = _importTargetTotalByDoc.asStateFlow()

    /** Active-page 0..1 progress for the currently rendering page in [ImportWorker] per doc. */
    private val _importActiveProgressByDoc = MutableStateFlow<Map<String, Float>>(emptyMap())
    val importActiveProgressByDoc: StateFlow<Map<String, Float>> = _importActiveProgressByDoc.asStateFlow()

    /** Upserts by pageId, preserving an existing previewBitmap when the incoming item omits it on PENDING. */
    fun upsert(item: PageProcessingItem) {
        _items.update { list ->
            val idx = list.indexOfFirst { it.pageId == item.pageId }
            if (idx >= 0) {
                val merged = if (item.status == PageProcessingStatus.PENDING && item.previewBitmap == null) {
                    item.copy(previewBitmap = list[idx].previewBitmap)
                } else {
                    item
                }
                list.toMutableList().apply { this[idx] = merged }
            } else {
                list + item
            }
        }
    }

    /** Registers all pending pages of a save batch in one atomic emission so placeholder cards appear together. */
    fun upsertBatch(items: List<PageProcessingItem>) {
        if (items.isEmpty()) return
        _items.update { existing ->
            val result = existing.toMutableList()
            for (item in items) {
                val idx = result.indexOfFirst { it.pageId == item.pageId }
                if (idx >= 0) {
                    val merged = if (item.status == PageProcessingStatus.PENDING && item.previewBitmap == null) {
                        item.copy(previewBitmap = result[idx].previewBitmap)
                    } else {
                        item
                    }
                    result[idx] = merged
                } else {
                    result += item
                }
            }
            result
        }
    }

    /** Updates progress for an in-flight PENDING page without clobbering a finished status or preview. */
    fun updateProgress(pageId: String, progress: Float, active: Boolean = true) {
        _items.update { list ->
            val idx = list.indexOfFirst { it.pageId == pageId }
            if (idx < 0 || list[idx].status != PageProcessingStatus.PENDING) return@update list
            list.toMutableList().apply {
                this[idx] = this[idx].copy(
                    progress = progress.coerceIn(0f, 1f),
                    active = active,
                )
            }
        }
    }

    /** Attaches a lightweight downsampled preview bitmap to a PENDING page; returns false if already finished. */
    fun updatePreview(pageId: String, preview: Bitmap): Boolean {
        var attached = false
        _items.update { list ->
            val idx = list.indexOfFirst { it.pageId == pageId }
            if (idx < 0 || list[idx].status != PageProcessingStatus.PENDING) return@update list
            attached = true
            list.toMutableList().apply {
                this[idx] = this[idx].copy(previewBitmap = preview)
            }
        }
        return attached
    }

    fun setImportTargetTotals(targets: Map<String, Int>) {
        _importTargetTotalByDoc.value = targets.filterValues { it > 0 }
    }

    fun setDocumentImportTargetTotal(docId: String, targetTotal: Int) {
        _importTargetTotalByDoc.update { current ->
            if (targetTotal > 0) current + (docId to targetTotal) else current - docId
        }
    }

    fun updateImportActiveProgress(docId: String, progress: Float) {
        _importActiveProgressByDoc.update { current ->
            current + (docId to progress.coerceIn(0f, 1f))
        }
    }

    fun clearImportPending() {
        _importTargetTotalByDoc.value = emptyMap()
        _importActiveProgressByDoc.value = emptyMap()
    }

    fun updateBatchProgress(current: Int, total: Int) {
        _batchProgress.value = PageBatchProgress(current, total)
    }

    fun clearBatch() {
        _batchProgress.value = null
    }
}
