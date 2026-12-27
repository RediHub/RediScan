package com.redisense.rediscan.core.data

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class PageProcessingStatus { PENDING, DONE, FAILED }

data class PageProcessingItem(val pageId: String, val docId: String, val status: PageProcessingStatus)

/** "N of M" while this batch drains — null once nothing is in flight. */
data class PageBatchProgress(val current: Int, val total: Int)

/**
 * Bridges `feature:capture`'s `PageProcessingQueue` into plain Flows `feature:library` can
 * observe for a Library-wide "processing pages" banner and a per-document one on Document
 * Detail — same reasoning as [ImportProgressTracker]: the two feature modules don't depend on
 * each other, so a shared `core:data` singleton is how progress crosses that boundary.
 */
@Singleton
class PageProcessingTracker @Inject constructor() {
    private val _items = MutableStateFlow<List<PageProcessingItem>>(emptyList())
    val items: StateFlow<List<PageProcessingItem>> = _items.asStateFlow()

    private val _batchProgress = MutableStateFlow<PageBatchProgress?>(null)
    val batchProgress: StateFlow<PageBatchProgress?> = _batchProgress.asStateFlow()

    /** Upserts by pageId, mirroring `PageProcessingQueue.TrayItem`'s own upsert-not-append semantics (a retake reuses the same pageId). */
    fun upsert(item: PageProcessingItem) {
        _items.update { list ->
            val idx = list.indexOfFirst { it.pageId == item.pageId }
            if (idx >= 0) list.toMutableList().apply { this[idx] = item } else list + item
        }
    }

    fun updateBatchProgress(current: Int, total: Int) {
        _batchProgress.value = PageBatchProgress(current, total)
    }

    fun clearBatch() {
        _batchProgress.value = null
    }
}
