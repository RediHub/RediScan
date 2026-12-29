package com.redisense.rediscan.feature.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.BlobFetcher
import com.redisense.rediscan.core.data.NewPageBadgeTracker
import com.redisense.rediscan.core.data.PageEntity
import com.redisense.rediscan.core.data.PageProcessingStatus
import com.redisense.rediscan.core.data.PageProcessingTracker
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.NormalizedRect
import com.redisense.rediscan.core.data.SyncTrigger
import com.redisense.rediscan.core.data.ImageEncoder
import com.redisense.rediscan.core.data.storageFormat
import com.redisense.rediscan.core.imaging.EnhanceMode
import com.redisense.rediscan.core.storage.DeviceIdRepository
import com.redisense.rediscan.core.sync.Hlc
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

data class DocumentPageUiRow(
    val id: String,
    val rank: Long,
    val thumbnailUri: Uri?,
    val width: Int,
    val height: Int,
    val sizeBytes: Long = 0L,
    val addedAtMillis: Long? = null,
    val isPending: Boolean = false,
    val isActivelyProcessing: Boolean = false,
    val processingProgress: Float = 0f,
    val previewBitmap: Bitmap? = null,
)

enum class ConflictResolution { KEEP_THIS, KEEP_OTHER, KEEP_BOTH }

data class ConflictCardUiState(
    val copyId: String,
    val winnerId: String,
    val copyThumbnailUri: Uri?,
    val winnerThumbnailUri: Uri?,
    val copyIsThisDevice: Boolean,
    val copyEditedAgo: String,
    val winnerIsThisDevice: Boolean,
    val winnerEditedAgo: String,
    val pageOrdinal: Int,
    val resolution: ConflictResolution? = null,
)

private data class ResolvedConflict(val cardState: ConflictCardUiState, val resolution: ConflictResolution)

@HiltViewModel
class DocumentDetailViewModel @Inject constructor(
    private val repository: ScanLibraryRepository,
    private val pageBlobFetcher: BlobFetcher,
    private val syncTrigger: SyncTrigger,
    private val pageProcessingTracker: PageProcessingTracker,
    private val newPageBadgeTracker: NewPageBadgeTracker,
    private val imageEncoder: ImageEncoder,
    deviceIdRepository: DeviceIdRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val deviceId = deviceIdRepository.deviceId

    val documentId: String = checkNotNull(savedStateHandle["documentId"]) { "DocumentDetailScreen requires a documentId nav arg" }

    val newPageIds: StateFlow<Set<String>> = newPageBadgeTracker.newPageIds

    private val seenPageIds = ConcurrentHashMap.newKeySet<String>()

    fun markPageViewed(pageId: String) {
        newPageBadgeTracker.clear(pageId)
    }

    override fun onCleared() {
        newPageBadgeTracker.clearPages(seenPageIds.toSet())
        newPageBadgeTracker.clearDocument(documentId)
        super.onCleared()
    }

    init {
        // SPEC.md §7 "document opened -> delta for that doc, immediate" — reinterpreted as
        // the same global expedited trigger (Drive's changes.list has no per-path scoping,
        // a real transport limitation). Coalesced/cheap, no re-instantiation guard needed.
        syncTrigger.requestExpedited()
    }

    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedIds: StateFlow<Set<String>> = _selectedIds.asStateFlow()

    // "Select" entry point (mirrors LibraryViewModel) needs to turn on
    // selection mode with nothing selected yet, distinct from "off" —
    // selectedIds alone can't represent that. Without this, tapping a page
    // could only ever toggle selection, with no way to just look at it.
    private val _selectionModeForced = MutableStateFlow(false)
    val selectionMode: StateFlow<Boolean> = combine(_selectedIds, _selectionModeForced) { ids, forced ->
        ids.isNotEmpty() || forced
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun enterSelectionMode() {
        _selectionModeForced.value = true
    }

    private val rawPages: StateFlow<List<PageEntity>?> = repository.observeDocumentPages(documentId)
        .onEach { list -> list.forEach { seenPageIds += it.id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Pages of THIS document still draining through PageProcessingQueue or ImportWorker — 0 hides the banner. */
    val pendingPageCount: StateFlow<Int> = combine(
        rawPages,
        pageProcessingTracker.items,
        pageProcessingTracker.importTargetTotalByDoc,
    ) { committed, items, importTargetByDoc ->
        val committedCount = committed?.size ?: 0
        val queuePending = items.count { it.docId == documentId && it.status == PageProcessingStatus.PENDING }
        val importTarget = importTargetByDoc[documentId] ?: 0
        val importPending = (importTarget - committedCount - queuePending).coerceAtLeast(0)
        queuePending + importPending
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    // Null while the initial Room query is still in flight so the UI never flashes
    // "No pages yet" before a large document loads. Bulk-resolves thumbnail URIs via a
    // single directory listing instead of N per-page stat() calls, then appends all
    // in-flight placeholder rows (capture/review batch + PDF import batch) at once.
    val pages: StateFlow<List<DocumentPageUiRow>?> = combine(
        rawPages,
        pageProcessingTracker.items,
        pageProcessingTracker.importTargetTotalByDoc,
        pageProcessingTracker.importActiveProgressByDoc,
    ) { list, processingItems, importTargetByDoc, importProgressByDoc ->
        if (list == null) return@combine null
        val committedRows = buildUiRows(list)
        val pendingItems = processingItems.filter {
            it.docId == documentId && it.status == PageProcessingStatus.PENDING
        }
        val pendingById = pendingItems.associateBy { it.pageId }
        val committedIds = committedRows.mapTo(HashSet(committedRows.size)) { it.id }

        // Retake-in-place reuses an existing pageId: overlay pending state on that slot.
        val mergedCommitted = if (pendingById.isEmpty()) {
            committedRows
        } else {
            committedRows.map { row ->
                val pending = pendingById[row.id]
                if (pending != null) {
                    row.copy(
                        isPending = true,
                        isActivelyProcessing = pending.active,
                        processingProgress = pending.progress,
                        previewBitmap = pending.previewBitmap,
                    )
                } else {
                    row
                }
            }
        }

        val lastRank = mergedCommitted.lastOrNull()?.rank ?: 0L
        val appendedPending = pendingItems
            .filter { it.pageId !in committedIds }
            .mapIndexed { idx, item ->
                DocumentPageUiRow(
                    id = item.pageId,
                    rank = lastRank + idx + 1L,
                    thumbnailUri = null,
                    width = 0,
                    height = 0,
                    isPending = true,
                    isActivelyProcessing = item.active,
                    processingProgress = item.progress,
                    previewBitmap = item.previewBitmap,
                )
            }

        val importTarget = importTargetByDoc[documentId] ?: 0
        val importRemaining = (importTarget - mergedCommitted.size - appendedPending.size).coerceAtLeast(0)
        val activeImportProgress = (importProgressByDoc[documentId] ?: 0f).coerceIn(0f, 1f)
        val importStartRank = lastRank + appendedPending.size + 1L
        val importPlaceholders = if (importRemaining > 0) {
            List(importRemaining) { idx ->
                DocumentPageUiRow(
                    id = "pending-import-$documentId-${mergedCommitted.size + idx}",
                    rank = importStartRank + idx,
                    thumbnailUri = null,
                    width = 0,
                    height = 0,
                    isPending = true,
                    isActivelyProcessing = idx == 0,
                    processingProgress = if (idx == 0) activeImportProgress else 0f,
                    previewBitmap = null,
                )
            }
        } else {
            emptyList()
        }

        mergedCommitted + appendedPending + importPlaceholders
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** "24 pages · 18.4 MB" header subtitle — both values already on PageEntity, no extra I/O. */
    val headerStats: StateFlow<String> = rawPages
        .map { pages ->
            if (pages == null) return@map ""
            val pageWord = if (pages.size == 1) "page" else "pages"
            "${pages.size} $pageWord · ${formatSize(pages.sumOf { it.sizeBytes })}"
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    private val _resolvedConflicts = MutableStateFlow<Map<String, ResolvedConflict>>(emptyMap())

    // observeInDocument already filters deleted=0, so a copy/winner row disappears from
    // rawPages the instant it's soft-deleted — this alone would jump-cut a just-resolved
    // card away with no confirmation text. _resolvedConflicts caches each card's last-known
    // state (thumbnails etc.) so undoResolution can still render it after that.
    private val liveConflictCards: Flow<List<ConflictCardUiState>> = rawPages.map { rawList ->
        val list = rawList ?: return@map emptyList()
        val byId = list.associateBy { it.id }
        list.mapIndexedNotNull { index, page ->
            val winner = page.conflictOf?.let { byId[it] } ?: return@mapIndexedNotNull null
            if (page.conflictAcknowledged) return@mapIndexedNotNull null
            val copyHlc = page.hlcBlobHash?.let { Hlc.parse(it) }
            val winnerHlc = winner.hlcBlobHash?.let { Hlc.parse(it) }
            ConflictCardUiState(
                copyId = page.id,
                winnerId = winner.id,
                copyThumbnailUri = repository.resolveThumbUri(page),
                winnerThumbnailUri = repository.resolveThumbUri(winner),
                copyIsThisDevice = copyHlc?.dev == deviceId,
                copyEditedAgo = copyHlc?.let { formatRelativeTime(it.millis) } ?: "",
                winnerIsThisDevice = winnerHlc?.dev == deviceId,
                winnerEditedAgo = winnerHlc?.let { formatRelativeTime(it.millis) } ?: "",
                pageOrdinal = index + 1,
            )
        }
    }

    val conflictCards: StateFlow<List<ConflictCardUiState>> = combine(liveConflictCards, _resolvedConflicts) { live, resolved ->
        val liveCopyIds = live.map { it.copyId }.toSet()
        val resolvedCards = resolved.values
            .filter { it.cardState.copyId !in liveCopyIds }
            .map { it.cardState.copy(resolution = it.resolution) }
        (live + resolvedCards).sortedBy { it.pageOrdinal }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun resolveConflict(copyId: String, winnerId: String, resolution: ConflictResolution) {
        viewModelScope.launch {
            val cardState = conflictCards.value.find { it.copyId == copyId } ?: return@launch
            when (resolution) {
                ConflictResolution.KEEP_THIS -> repository.softDeletePage(winnerId)
                ConflictResolution.KEEP_OTHER -> repository.softDeletePage(copyId)
                ConflictResolution.KEEP_BOTH -> repository.setConflictAcknowledged(copyId, true)
            }
            _resolvedConflicts.update { it + (copyId to ResolvedConflict(cardState, resolution)) }
        }
    }

    // Transient, in-session-only — cleared when this ViewModel is destroyed, not a
    // persisted undo log. Re-opening the document later shows the real resolved state,
    // no stale "Undo" chip.
    // ponytail: session-scoped undo only, add a persisted log if users want cross-visit undo.
    fun undoResolution(copyId: String) {
        viewModelScope.launch {
            val resolved = _resolvedConflicts.value[copyId] ?: return@launch
            when (resolved.resolution) {
                ConflictResolution.KEEP_THIS -> repository.restorePage(resolved.cardState.winnerId)
                ConflictResolution.KEEP_OTHER -> repository.restorePage(copyId)
                ConflictResolution.KEEP_BOTH -> repository.setConflictAcknowledged(copyId, false)
            }
            _resolvedConflicts.update { it - copyId }
        }
    }

    val document: StateFlow<com.redisense.rediscan.core.data.DocumentEntity?> = repository.observeDocument(documentId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _documentName = MutableStateFlow("")
    val documentName: StateFlow<String> = _documentName.asStateFlow()

    init {
        viewModelScope.launch { _documentName.value = repository.getDocumentName(documentId) ?: "" }
    }

    fun renameDocument(newName: String) {
        viewModelScope.launch {
            repository.renameDocument(documentId, newName)
            _documentName.value = newName
        }
    }

    private suspend fun buildUiRows(pages: List<PageEntity>): List<DocumentPageUiRow> {
        val thumbUris = repository.resolveThumbUris(pages)
        return pages.map { page ->
            DocumentPageUiRow(
                id = page.id,
                rank = page.rank,
                thumbnailUri = thumbUris[page.id],
                width = page.width,
                height = page.height,
                sizeBytes = page.sizeBytes,
                addedAtMillis = (page.hlcDocId ?: page.hlcBlobHash)?.let { Hlc.parse(it).millis },
            )
        }
    }

    fun toggleSelected(id: String) {
        _selectedIds.update { current -> if (id in current) current - id else current + id }
    }

    fun setSelectedIds(ids: Set<String>) {
        _selectedIds.value = ids
    }

    fun clearSelection() {
        _selectedIds.value = emptySet()
        _selectionModeForced.value = false
    }

    /** Normalized search-hit boxes for the full-screen preview's highlight overlay — see [ScanLibraryRepository.findSearchHighlights]. */
    suspend fun loadSearchHighlights(pageId: String, query: String): List<NormalizedRect> =
        withContext(Dispatchers.IO) {
            val existing = repository.findSearchHighlights(pageId, query)
            if (existing.isNotEmpty()) return@withContext existing
            val page = repository.getPage(pageId) ?: return@withContext emptyList()
            if (page.ocrHash == null || repository.readOcrSidecarBytesOrNull(page) != null) {
                return@withContext emptyList()
            }
            pageBlobFetcher.fetchOcrSidecarIfNeeded(page) ?: return@withContext emptyList()
            repository.findSearchHighlights(pageId, query)
        }

    /** Resolves a page's full-res file Uri for the full-screen preview overlay — null if unavailable. */
    // Root cause, not per-call-site patching: this does real disk I/O (SAF find) and, on a
    // cache miss, network I/O (Drive fetch) — produceState's default dispatcher is
    // Main.immediate, same class of bug SyncViewModel.runSync() had (see that fix).
    suspend fun resolvePreviewUri(pageId: String): Uri? = withContext(Dispatchers.IO) {
        val page = repository.getPage(pageId) ?: return@withContext null
        repository.resolvePageUri(page)?.let { return@withContext it }
        // Not on this device yet (peer-only page) — fetch from Drive on demand, then resolve again.
        pageBlobFetcher.fetchIfNeeded(page) ?: return@withContext null
        repository.resolvePageUri(page)
    }

    fun observePlacementsForPage(pageId: String) = repository.observePlacementsForPage(pageId)

    /** Mirrors [resolvePreviewUri] — resolves a signature's PNG file Uri for the live overlay, fetching from a peer if not local yet. */
    suspend fun resolveSignatureUri(signatureId: String): Uri? = withContext(Dispatchers.IO) {
        val signature = repository.getSignature(signatureId) ?: return@withContext null
        repository.resolveSignatureUri(signature)?.let { return@withContext it }
        pageBlobFetcher.fetchSignatureIfNeeded(signature) ?: return@withContext null
        repository.resolveSignatureUri(signature)
    }

    /** height/width of the signature's own PNG — so the live overlay box matches its true aspect ratio instead of guessing one. */
    suspend fun resolveSignatureAspect(signatureId: String): Float = withContext(Dispatchers.IO) {
        val signature = repository.getSignature(signatureId) ?: return@withContext 1f
        val bytes = repository.resolveSignatureBytesOrNull(signature) ?: pageBlobFetcher.fetchSignatureIfNeeded(signature) ?: return@withContext 1f
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth > 0) opts.outHeight.toFloat() / opts.outWidth else 1f
    }

    fun deleteSelected() {
        val ids = _selectedIds.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.softDeletePages(ids)
            clearSelection()
        }
    }

    fun deletePage(pageId: String) {
        viewModelScope.launch {
            repository.softDeletePage(pageId)
            _selectedIds.update { it - pageId }
        }
    }

    /** Pulls the selected pages out into a brand-new single-page document per page, in [destFolderId]. */
    fun movePagesToNewDocument(destFolderId: String?) {
        val ids = _selectedIds.value
        viewModelScope.launch {
            for (id in ids) {
                val page = repository.getPage(id) ?: continue
                val bytes = repository.readPageBytesOrNull(page) ?: pageBlobFetcher.fetchIfNeeded(page) ?: continue
                repository.movePageToNewDocument(id, destFolderId, bytes)
            }
            clearSelection()
        }
    }

    /** Appends the selected pages onto the end of an existing document [destDocId] in one batch. */
    fun movePagesToDocument(destDocId: String) {
        val ids = _selectedIds.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.movePagesToDocument(ids, destDocId) { page ->
                repository.readPageBytesOrNull(page) ?: pageBlobFetcher.fetchIfNeeded(page)
            }
            clearSelection()
        }
    }

    /** Copies the selected pages out into a brand-new single-page document per page, in [destFolderId] — originals untouched. */
    fun copyPagesToNewDocument(destFolderId: String?) {
        val ids = _selectedIds.value
        viewModelScope.launch {
            for (id in ids) {
                val page = repository.getPage(id) ?: continue
                val bytes = repository.readPageBytesOrNull(page) ?: pageBlobFetcher.fetchIfNeeded(page) ?: continue
                repository.copyPageToNewDocument(id, destFolderId, bytes)
            }
            clearSelection()
        }
    }

    /** Copies the selected pages onto the end of an existing document [destDocId] in one batch — originals untouched. */
    fun copyPagesToDocument(destDocId: String) {
        val ids = _selectedIds.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.copyPagesToDocument(ids, destDocId) { page ->
                repository.readPageBytesOrNull(page) ?: pageBlobFetcher.fetchIfNeeded(page)
            }
            clearSelection()
        }
    }

    /** Called once a drag gesture ends — [orderedIds] is the full new page order. */
    fun commitReorder(orderedIds: List<String>) {
        viewModelScope.launch { repository.reorderPages(orderedIds) }
    }

    // pageId currently being rotated/re-encoded, else null — gates the preview bottom bar so a
    // second tap can't race the first (two concurrent commits on the same page would each read a
    // stale prevBlobHash and clobber each other).
    private val _pageBusy = MutableStateFlow<String?>(null)
    val pageBusy: StateFlow<String?> = _pageBusy.asStateFlow()

    fun rotatePage(pageId: String) {
        if (_pageBusy.value != null) return
        viewModelScope.launch {
            _pageBusy.value = pageId
            try {
                withContext(Dispatchers.IO) { commitMutatedBitmap(pageId) { bmp -> rotate90Cw(bmp) } }
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "rotate OOM for $pageId", e)
            } catch (e: Exception) {
                Log.w(TAG, "rotate failed for $pageId", e)
            } finally {
                _pageBusy.value = null
            }
        }
    }

    /** Decodes the page's current bytes, applies [mutate], re-encodes full+thumb, recommits via
     * [ScanLibraryRepository.commitPage] (same "retake-in-place" write path capture uses). */
    private suspend fun commitMutatedBitmap(pageId: String, mutate: (Bitmap) -> Bitmap) {
        val page = repository.getPage(pageId) ?: return
        val bytes = repository.readPageBytesOrNull(page) ?: pageBlobFetcher.fetchIfNeeded(page) ?: return
        val original = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
        var mutated: Bitmap? = null
        var thumb: Bitmap? = null
        try {
            val rotated = mutate(original).also { mutated = it }
            if (rotated !== original) original.recycle()
            val encoded = imageEncoder.encode(rotated, page.storageFormat, JPEG_QUALITY)
            val thumbBitmap = scaleDownToThumb(rotated, THUMB_MAX_DIMENSION).also { thumb = it }
            val thumbBytes = compressJpeg(thumbBitmap, JPEG_QUALITY)
            val width = rotated.width
            val height = rotated.height
            val mode = EnhanceMode.entries.firstOrNull { it.nativeValue == page.enhanceMode } ?: EnhanceMode.ORIGINAL
            repository.commitPage(page.docId, pageId, encoded.bytes, thumbBytes, width, height, mode, encoded.format)
        } finally {
            if (thumb != null && thumb !== mutated && !thumb.isRecycled) thumb.recycle()
            if (mutated != null && mutated !== original && !mutated.isRecycled) mutated.recycle()
            if (!original.isRecycled) original.recycle()
        }
    }

    private fun rotate90Cw(bitmap: Bitmap): Bitmap =
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(90f) }, true)

    private fun compressJpeg(bitmap: Bitmap, quality: Int): ByteArray =
        ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out); out.toByteArray() }

    private fun scaleDownToThumb(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val scale = maxDimension / maxOf(bitmap.width, bitmap.height).toFloat()
        if (scale >= 1f) return bitmap
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    }

    private companion object {
        const val TAG = "DocumentDetailViewModel"
        const val JPEG_QUALITY = 92
        // See MediaImporter.THUMB_MAX_DIMENSION's comment — same value, same reasoning.
        const val THUMB_MAX_DIMENSION = 720
    }
}
