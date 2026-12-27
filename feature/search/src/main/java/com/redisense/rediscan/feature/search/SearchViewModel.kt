package com.redisense.rediscan.feature.search

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.FolderEntity
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.SearchFilters
import com.redisense.rediscan.core.imaging.EnhanceMode
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

data class SearchHitUiRow(val pageId: String, val thumbnailUri: Uri?, val snippet: String, val pageNumber: Int = 1)
data class GroupedSearchResult(
    val docId: String,
    val docName: String,
    val hits: List<SearchHitUiRow>,
    val isNameMatch: Boolean = false,
    val totalPageCount: Int = hits.size,
)

internal suspend fun groupSearchHits(
    hits: List<com.redisense.rediscan.core.data.SearchHit>,
    resolveThumb: suspend (com.redisense.rediscan.core.data.PageEntity) -> Uri?,
): List<GroupedSearchResult> = hits.groupBy { it.docId }.map { (docId, group) ->
    val first = group.first()
    GroupedSearchResult(
        docId = docId,
        docName = first.docName,
        hits = group.map { hit -> SearchHitUiRow(hit.page.id, resolveThumb(hit.page), hit.snippet, hit.pageNumber) },
        isNameMatch = first.isNameMatch,
        totalPageCount = if (first.isNameMatch) first.totalPageCount else group.size,
    )
}

/** "X of Y pages indexed" — for the full-screen OCR-backfill state shown while [query] is blank. */
data class OcrBackfillUiState(val indexed: Int, val total: Int) {
    val fraction: Float get() = if (total == 0) 1f else indexed.toFloat() / total
}

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: ScanLibraryRepository,
) : ViewModel() {
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _filters = MutableStateFlow(SearchFilters())
    val filters: StateFlow<SearchFilters> = _filters.asStateFlow()

    private val _results = MutableStateFlow<List<GroupedSearchResult>>(emptyList())
    val results: StateFlow<List<GroupedSearchResult>> = _results.asStateFlow()

    private val _matchingFolders = MutableStateFlow<List<FolderEntity>>(emptyList())
    val matchingFolders: StateFlow<List<FolderEntity>> = _matchingFolders.asStateFlow()

    private val _stillProcessingCount = MutableStateFlow(0)
    val stillProcessingCount: StateFlow<Int> = _stillProcessingCount.asStateFlow()

    private val _ocrBackfill = MutableStateFlow<OcrBackfillUiState?>(null)
    val ocrBackfill: StateFlow<OcrBackfillUiState?> = _ocrBackfill.asStateFlow()

    // Folder-filter picker state — a flat name-search list (feature/search doesn't depend on
    // feature/library's full breadcrumb-nested FolderPickerDialog, and a search filter doesn't
    // need one: typing part of a folder's name to pick it is enough).
    private val _folderPickerQuery = MutableStateFlow("")
    val folderPickerQuery: StateFlow<String> = _folderPickerQuery.asStateFlow()
    private val _folderPickerResults = MutableStateFlow<List<FolderEntity>>(emptyList())
    val folderPickerResults: StateFlow<List<FolderEntity>> = _folderPickerResults.asStateFlow()
    private val _selectedFolderName = MutableStateFlow<String?>(null)
    val selectedFolderName: StateFlow<String?> = _selectedFolderName.asStateFlow()

    init {
        viewModelScope.launch {
            // SPEC.md §9: "instant, as-you-type, debounced ~150ms."
            combine(_query.debounce(150), _filters) { q, f -> q to f }
                .distinctUntilChanged()
                .collectLatest { (q, f) ->
                    if (q.isBlank()) {
                        _results.value = emptyList()
                        _matchingFolders.value = emptyList()
                        return@collectLatest
                    }
                    val hits = repository.searchPages(q, f)
                    _results.value = groupSearchHits(hits) { page -> repository.resolveThumbUri(page) }
                    _matchingFolders.value = repository.searchFolders(q)
                }
        }
        // Separate from the query/filter collector above — these are live Room-backed Flows (OCR
        // results land continuously in the background), not a one-shot fetch. Previously this was
        // read once per query change via a suspend fn, so the "Finishing text recognition"
        // progress only ever advanced when the user re-typed the query or reopened Search.
        viewModelScope.launch {
            combine(
                _query, repository.observePagesStillProcessingCount(), repository.observeOcrEligiblePageCount(),
            ) { q, missing, total -> Triple(q, missing, total) }.collectLatest { (q, missing, total) ->
                _stillProcessingCount.value = missing
                _ocrBackfill.value = if (q.isBlank() && missing > 0) {
                    OcrBackfillUiState(indexed = (total - missing).coerceAtLeast(0), total = total)
                } else {
                    null
                }
            }
        }
        viewModelScope.launch {
            _folderPickerQuery.debounce(150).distinctUntilChanged().collectLatest { q ->
                _folderPickerResults.value = repository.searchFolders(q)
            }
        }
    }

    fun onQueryChanged(value: String) {
        _query.value = value.take(200)
    }

    fun onHasTextFilterChanged(hasText: Boolean?) {
        _filters.value = _filters.value.copy(hasText = hasText)
    }

    fun onEnhanceModeFilterChanged(mode: EnhanceMode?) {
        _filters.value = _filters.value.copy(enhanceMode = mode)
    }

    fun onDateRangeChanged(from: Long?, to: Long?) {
        _filters.value = _filters.value.copy(dateFrom = from, dateTo = to)
    }

    fun clearDateRange() = onDateRangeChanged(null, null)

    fun onFolderPickerQueryChanged(value: String) {
        _folderPickerQuery.value = value
    }

    fun onFolderFilterSelected(folder: FolderEntity?) {
        _filters.value = _filters.value.copy(folderId = folder?.id)
        _selectedFolderName.value = folder?.name
    }
}
