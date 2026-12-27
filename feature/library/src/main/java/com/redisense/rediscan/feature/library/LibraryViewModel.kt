package com.redisense.rediscan.feature.library

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.ActiveProviderStore
import com.redisense.rediscan.core.data.AppUpdatePort
import com.redisense.rediscan.core.data.AppUpdateUiState
import com.redisense.rediscan.core.data.DeviceNameHistory
import com.redisense.rediscan.core.data.mergeDeviceNames
import com.redisense.rediscan.core.data.BlobFetcher
import com.redisense.rediscan.core.data.FolderEntity
import com.redisense.rediscan.core.data.ImportPreview
import com.redisense.rediscan.core.data.LibraryRow
import com.redisense.rediscan.core.data.ImportProgress
import com.redisense.rediscan.core.data.ImportProgressTracker
import com.redisense.rediscan.core.data.ImageImportBannerSnapshot
import com.redisense.rediscan.core.data.ImageImportTracker
import com.redisense.rediscan.core.data.LocalImportScanner
import com.redisense.rediscan.core.data.PageBatchProgress
import com.redisense.rediscan.core.data.NewPageBadgeTracker
import com.redisense.rediscan.core.data.PageProcessingTracker
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.resolveDeviceDisplayName
import com.redisense.rediscan.core.sync.RECOVERED_FOLDER_ID
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class LibraryViewMode { LIST, GRID }

data class ImportPromptUiState(val documentCount: Int, val pageCount: Int)

/** Library's import banner — [isPaused] true means the user paused it from here (still resumable, checkpoint intact). */
data class ImportBannerState(val current: Int, val total: Int, val isPaused: Boolean)

data class LibraryUiRow(
    val id: String,
    val name: String,
    val thumbnailUri: Uri?,
    val identityLine: String,
    val timeLine: String,
    val isFolder: Boolean,
    val hasConflict: Boolean = false,
    val isRecovered: Boolean = false,
    // Only Document rows populate this (folders carry no blob of their own to be "not
    // downloaded") — lets isNotDownloaded below tell "genuinely empty" from "content exists but
    // this device hasn't fetched its blob yet" without re-parsing identityLine's display text.
    val pageCount: Int = 0,
    // Filled in by the screen (LibraryScreen combines viewModel.rows with SyncViewModel's
    // pendingEntityIds/isOnline/status), not by toUiRow below — sync state isn't something
    // LibraryViewModel/LibraryRow know about today.
    val isSyncing: Boolean = false,
    val syncFraction: Float? = null,
    val isOffline: Boolean = false,
    val isNotDownloaded: Boolean = false,
    val thumbnailUris: List<Uri> = listOfNotNull(thumbnailUri),
)

/** Rows and their applied ordering travel together so the viewport resets against the new data. */
data class LibraryRowsSnapshot(
    val rows: List<LibraryUiRow>,
    val sort: LibrarySort,
    val direction: LibrarySortDirection,
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repository: ScanLibraryRepository,
    private val importScanner: LocalImportScanner,
    private val pageBlobFetcher: BlobFetcher,
    private val importProgressTracker: ImportProgressTracker,
    private val imageImportTracker: ImageImportTracker,
    private val pageProcessingTracker: PageProcessingTracker,
    private val newPageBadgeTracker: NewPageBadgeTracker,
    private val sortPrefs: LibrarySortPrefs,
    private val activeProviderStore: ActiveProviderStore,
    private val deviceNameHistory: DeviceNameHistory,
    private val appUpdatePort: AppUpdatePort,
    @ApplicationContext private val context: Context,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val localDeviceId: String = repository.localDeviceId()
    private val localDeviceName: String = resolveDeviceDisplayName(context)

    private val _peerNamesById = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _selectedDetails = MutableStateFlow<DocumentDetailsUiState?>(null)
    val selectedDetails: StateFlow<DocumentDetailsUiState?> = _selectedDetails.asStateFlow()

    fun loadDocumentDetails(docId: String) {
        viewModelScope.launch {
            _selectedDetails.value = loadDocumentDetailsState(docId, repository, _peerNamesById.value, context)
        }
    }

    fun dismissDocumentDetails() {
        _selectedDetails.value = null
    }

    val folderId: String? = savedStateHandle["folderId"]

    /** Library-wide "processing pages" banner — null while nothing's in flight. */
    val pageBatchProgress: StateFlow<PageBatchProgress?> = pageProcessingTracker.batchProgress

    val newDocumentIds: StateFlow<Set<String>> = newPageBadgeTracker.newDocumentIds
    val newFolderIds: StateFlow<Set<String>> = newPageBadgeTracker.newFolderIds
    val pendingRevealDocumentId: StateFlow<String?> = newPageBadgeTracker.pendingRevealDocumentId

    fun consumeRevealDocument(docId: String) {
        newPageBadgeTracker.consumeRevealDocument(docId)
    }

    /** Background image-import preparation / ready-for-review banner — survives Back and backgrounding. */
    val imageImportBannerState: StateFlow<ImageImportBannerSnapshot?> = imageImportTracker.state

    val appUpdateState: StateFlow<AppUpdateUiState> = appUpdatePort.state

    fun installStagedUpdate() = appUpdatePort.installStagedNow()

    fun cancelOrDiscardImageImport() = imageImportTracker.cancelOrDiscard()

    // Set by pauseImport()/resumeImport() below — WorkManager reports a paused import as the same
    // CANCELLED state as a real cancel, so this local flag is how the banner tells them apart
    // (same reasoning as ImportViewModel's isPausedByUser). lastKnownImportProgress freezes the
    // last real numbers so "Paused" shows where it left off instead of resetting to 0.
    private val _isImportPaused = MutableStateFlow(false)
    private var lastKnownImportProgress = ImportProgress(0, 0)

    /** Banner shown while a background import (ImportWorker) is running — survives navigating away from the Import screen itself. */
    val importBannerState: StateFlow<ImportBannerState?> =
        combine(importProgressTracker.observeAny(), _isImportPaused) { progress, paused ->
            if (progress != null) lastKnownImportProgress = progress
            when {
                paused -> ImportBannerState(lastKnownImportProgress.current, lastKnownImportProgress.total, isPaused = true)
                progress != null -> ImportBannerState(progress.current, progress.total, isPaused = false)
                else -> null
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun pauseImport() {
        _isImportPaused.value = true
        importProgressTracker.pause()
    }

    fun resumeImport() {
        _isImportPaused.value = false
        importProgressTracker.resume()
    }

    fun cancelImport() {
        _isImportPaused.value = false
        viewModelScope.launch { importProgressTracker.cancel() }
    }

    private val _sort = sortPrefs.sort
    val sort: StateFlow<LibrarySort> = _sort
    private val _explicitSortDirection = sortPrefs.explicitDirection
    val sortDirection: StateFlow<LibrarySortDirection> = combine(_sort, _explicitSortDirection) { mode, explicit ->
        explicit ?: mode.defaultDirection()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, _explicitSortDirection.value ?: _sort.value.defaultDirection())

    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedIds: StateFlow<Set<String>> = _selectedIds.asStateFlow()

    // "Select" entry point (mockup) needs to turn on selection mode with
    // nothing selected yet, distinct from "off" — selectedIds alone can't
    // represent that.
    private val _selectionModeForced = MutableStateFlow(false)
    val selectionMode: StateFlow<Boolean> = combine(_selectedIds, _selectionModeForced) { ids, forced ->
        ids.isNotEmpty() || forced
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _viewMode = MutableStateFlow(LibraryViewMode.LIST)
    val viewMode: StateFlow<LibraryViewMode> = _viewMode.asStateFlow()

    fun setViewMode(mode: LibraryViewMode) {
        _viewMode.value = mode
    }

    fun enterSelectionMode() {
        _selectionModeForced.value = true
    }

    private val _breadcrumb = MutableStateFlow<List<FolderEntity>>(emptyList())
    val breadcrumb: StateFlow<List<FolderEntity>> = _breadcrumb.asStateFlow()

    // Snapshot kept so click/delete handling knows folder-vs-document per id without re-querying.
    private var lastRows: List<LibraryUiRow> = emptyList()

    // deleteSelected() below fills this in to hide just-deleted rows INSTANTLY, rather than
    // waiting for repository.observeFolderContents' reactive query to drain them one commit at a
    // time (each softDelete is a separate suspend call awaited in sequence) — that's what made a
    // multi-select delete look like it was blocking/draining slowly.
    // Self-prunes below rather than relying on "this ViewModel is recreated fresh on every folder
    // navigation" (true for navigating INTO a folder, false for the bottom-nav tab switch that
    // reuses the same back-stack entry) — that assumption held right up until Trash restore made
    // an id soft-deleted from HERE reappear via a DIFFERENT screen's ViewModel, which has no way
    // to know this set even exists: restoring stayed invisible in Library until an actual app
    // restart recreated this ViewModel from scratch. Pruning an id the instant the real query
    // confirms it's actually gone means a later restore's real re-appearance is never masked —
    // it can only still be filtered while the soft-delete genuinely hasn't propagated yet.
    private val _recentlyDeletedIds = MutableStateFlow<Set<String>>(emptySet())

    val content: StateFlow<LibraryRowsSnapshot> = combine(
        repository.observeFolderContents(folderId),
        _sort,
        _explicitSortDirection,
        _recentlyDeletedIds,
        combine(
            repository.observeDevices(),
            deviceNameHistory.namesById,
            activeProviderStore.activeProviderIdFlow,
        ) { devices, historyNames, activeProvider ->
            val merged = mergeDeviceNames(historyNames, devices)
            merged to (activeProvider != null || merged.isNotEmpty())
        },
    ) { contents, sortMode, explicitDirection, deletedIds, (peerNames, showAttribution) ->
        _peerNamesById.value = peerNames
        val contentIds = contents.map { row -> when (row) { is LibraryRow.Folder -> row.entity.id; is LibraryRow.Document -> row.entity.id } }.toSet()
        val stillPending = deletedIds intersect contentIds // not yet drained out of the real query
        if (stillPending.size != deletedIds.size) _recentlyDeletedIds.value = stillPending
        val visibleRows = contents.filterNot { row ->
            when (row) { is LibraryRow.Folder -> row.entity.id; is LibraryRow.Document -> row.entity.id } in stillPending
        }
        val direction = explicitDirection ?: sortMode.defaultDirection()
        val conflictedDocIds = repository.docIdsWithUnresolvedConflicts()
        LibraryRowsSnapshot(
            rows = sortLibraryRows(visibleRows, sortMode, direction).map {
                toUiRow(it, peerNames, showAttribution, conflictedDocIds)
            },
            sort = sortMode,
            direction = direction,
        )
    // Query results can arrive while the list is flinging (for example during OCR/sync).
    // Keep sorting, formatting and thumbnail resolution off the UI dispatcher.
    }.flowOn(kotlinx.coroutines.Dispatchers.Default).map { snapshot ->
        lastRows = snapshot.rows
        snapshot
    }.stateIn(viewModelScope, SharingStarted.Eagerly,
        LibraryRowsSnapshot(emptyList(), _sort.value, _explicitSortDirection.value ?: _sort.value.defaultDirection()))

    val rows: StateFlow<List<LibraryUiRow>> = content.map { it.rows }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _importPrompt = MutableStateFlow<ImportPromptUiState?>(null)
    val importPrompt: StateFlow<ImportPromptUiState?> = _importPrompt.asStateFlow()
    private var pendingImportPreview: ImportPreview? = null

    init {
        viewModelScope.launch { _breadcrumb.value = repository.breadcrumbPath(folderId) }
        // Library root only, once per app session — this ViewModel is re-instantiated on
        // every folder navigation (a fresh savedStateHandle["folderId"] per back-stack
        // entry), so an unguarded call here would re-scan+re-prompt on every folder tap.
        if (folderId == null) checkForImport()
    }

    /** SPEC.md §11 "the pasted folder — must work": on startup, scan for op-log segments this device has no DB record of. */
    fun checkForImport() {
        viewModelScope.launch {
            val preview = importScanner.scanForImport() ?: return@launch
            pendingImportPreview = preview
            _importPrompt.value = ImportPromptUiState(preview.newDocumentCount, preview.newPageCount)
        }
    }

    fun confirmImport() {
        viewModelScope.launch {
            pendingImportPreview?.let { importScanner.commitImport(it) }
            pendingImportPreview = null
            _importPrompt.value = null
        }
    }

    // No snooze/never-ask-again state — SPEC: "prompt, never silent." Declining just leaves
    // the candidate files unconsumed; the next launch's scan finds them again.
    fun dismissImport() {
        pendingImportPreview = null
        _importPrompt.value = null
    }

    fun setSort(newSort: LibrarySort) {
        sortPrefs.setSort(newSort)
    }

    fun setSortDirection(direction: LibrarySortDirection) {
        sortPrefs.setDirection(direction)
    }

    fun onRowClicked(id: String, onNavigateToFolder: (String) -> Unit, onNavigateToDocument: (String) -> Unit) {
        if (selectionMode.value) {
            toggleSelected(id)
            return
        }
        val row = lastRows.find { it.id == id } ?: return
        if (row.isFolder) {
            newPageBadgeTracker.clearFolder(id)
            onNavigateToFolder(id)
        } else {
            newPageBadgeTracker.clearDocument(id)
            onNavigateToDocument(id)
        }
    }

    fun onRowLongPressed(id: String) = toggleSelected(id)

    fun setSelectedIds(ids: Set<String>) {
        _selectedIds.value = ids
    }

    private fun toggleSelected(id: String) {
        _selectedIds.update { current -> if (id in current) current - id else current + id }
    }

    fun clearSelection() {
        _selectedIds.value = emptySet()
        _selectionModeForced.value = false
    }

    /**
     * Hides the selected rows and drops out of selection mode IMMEDIATELY — the actual
     * soft-deletes then run in the background, unwatched, letting the user start any other
     * action right away instead of the bottom bar/selection sitting there until every delete
     * commits one by one.
     */
    fun deleteSelected() {
        val ids = _selectedIds.value
        val rowsById = lastRows.associateBy { it.id }
        _recentlyDeletedIds.update { it + ids }
        clearSelection()
        val items = ids.mapNotNull { id -> rowsById[id]?.let { id to it.isFolder } }
        viewModelScope.launch {
            repository.softDeleteItems(items)
        }
    }

    fun createFolder(name: String) {
        viewModelScope.launch { repository.createFolder(folderId, name) }
    }

    fun deleteItem(id: String) {
        val row = lastRows.find { it.id == id } ?: return
        _recentlyDeletedIds.update { it + id }
        viewModelScope.launch {
            if (row.isFolder) repository.softDeleteFolder(id) else repository.softDeleteDocument(id)
        }
    }

    fun rename(id: String, newName: String) {
        val row = lastRows.find { it.id == id } ?: return
        viewModelScope.launch {
            if (row.isFolder) repository.renameFolder(id, newName) else repository.renameDocument(id, newName)
        }
    }

    /** Renames the folder currently being viewed (title-bar rename) — not a row lookup, since
     * the current folder is never a member of its own [lastRows] (that list is its children). */
    fun renameCurrentFolder(newName: String) {
        val id = folderId ?: return
        viewModelScope.launch {
            repository.renameFolder(id, newName)
            // Breadcrumb is a one-shot fetch (init{} above), not a live query — the title bar
            // won't pick up the new name on its own, needs an explicit re-fetch.
            _breadcrumb.value = repository.breadcrumbPath(id)
        }
    }

    /** Moves the selected rows into [destFolderId] (null = library root). Cycle-safety for a folder moved into its own descendant is enforced by Materializer, not here. */
    fun moveSelected(destFolderId: String?) {
        val ids = _selectedIds.value
        val rowsById = lastRows.associateBy { it.id }
        val items = ids.mapNotNull { id -> rowsById[id]?.let { id to it.isFolder } }
        viewModelScope.launch {
            repository.moveItems(items, destFolderId)
            clearSelection()
        }
    }

    /** Deep-copies the selected rows (recursive for folders) into [destFolderId] — originals untouched. */
    fun copySelected(destFolderId: String?) {
        val ids = _selectedIds.value
        val rowsById = lastRows.associateBy { it.id }
        val resolveBytes: suspend (com.redisense.rediscan.core.data.PageEntity) -> ByteArray? =
            { page -> repository.readPageBytesOrNull(page) ?: pageBlobFetcher.fetchIfNeeded(page) }
        viewModelScope.launch {
            for (id in ids) {
                val row = rowsById[id] ?: continue
                if (row.isFolder) repository.copyFolder(id, destFolderId, resolveBytes) else repository.copyDocument(id, destFolderId, resolveBytes)
            }
            clearSelection()
        }
    }

    /** Folders in the selection are silently skipped — export only knows how to produce a PDF per Document. */
    fun exportableDocumentIds(): List<String> {
        val rowsById = lastRows.associateBy { it.id }
        return _selectedIds.value.filter { id -> rowsById[id]?.isFolder == false }
    }

    /** Folder ids currently selected — the picker excludes these so a folder can't be "moved into itself" at the UI level. */
    fun selectedFolderIds(): Set<String> {
        val rowsById = lastRows.associateBy { it.id }
        return _selectedIds.value.filterTo(mutableSetOf()) { id -> rowsById[id]?.isFolder == true }
    }

    private suspend fun toUiRow(
        row: LibraryRow,
        peerNamesById: Map<String, String>,
        showAttribution: Boolean,
        conflictedDocIds: Set<String>,
    ): LibraryUiRow = when (row) {
        is LibraryRow.Folder -> {
            val uris = row.thumbnailPages.mapNotNull { repository.resolveThumbUri(it) }.take(3)
            LibraryUiRow(
                id = row.entity.id,
                name = row.entity.name,
                thumbnailUri = uris.firstOrNull(),
                identityLine = "${row.folderCount} folders · ${row.docCount} docs",
                timeLine = "", // Folders carry no timestamp columns this batch (schema-only local cache is Document/Page).
                isFolder = true,
                isRecovered = row.entity.id == RECOVERED_FOLDER_ID,
                thumbnailUris = uris,
            )
        }
        is LibraryRow.Document -> row.toUiRow(
            repository = repository,
            hasConflict = row.entity.id in conflictedDocIds,
            deviceName = if (showAttribution) {
                resolveAttributionDeviceName(hlcDeviceId(row.latestHlc), peerNamesById, localDeviceId, localDeviceName)
            } else null,
        )
    }

}

/** Shared with [RecentsViewModel] — the one row-shape both screens need for a Document. */
internal suspend fun LibraryRow.Document.toUiRow(
    repository: ScanLibraryRepository,
    hasConflict: Boolean = false,
    deviceName: String? = null,
): LibraryUiRow = LibraryUiRow(
    id = entity.id,
    name = entity.name,
    thumbnailUri = thumbnailPage?.let { repository.resolveThumbUri(it) },
    identityLine = "$pageCount ${if (pageCount == 1) "page" else "pages"} · ${formatSize(sizeBytes)}",
    timeLine = formatDeviceTimeLine("Modified ${formatRelativeTime(entity.modifiedAt)}", deviceName),
    isFolder = false,
    hasConflict = hasConflict,
    pageCount = pageCount,
)
