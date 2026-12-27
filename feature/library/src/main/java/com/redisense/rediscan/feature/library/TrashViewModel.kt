package com.redisense.rediscan.feature.library

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.TrashRow
import com.redisense.rediscan.core.data.resolveDeviceDisplayName
import com.redisense.rediscan.core.data.trashDaysLeft
import com.redisense.rediscan.core.sync.Hlc
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

enum class TrashKind { FOLDER, DOCUMENT, PAGE }

data class TrashUiRow(
    val id: String,
    val label: String,
    val deletedTimeLine: String,
    val thumbnailUri: Uri?,
    val kind: TrashKind,
)

@HiltViewModel
class TrashViewModel @Inject constructor(
    private val repository: ScanLibraryRepository,
    @ApplicationContext private val context: Context,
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

    private val _operationError = MutableStateFlow<String?>(null)
    val operationError: StateFlow<String?> = _operationError.asStateFlow()
    private val _operationBusy = MutableStateFlow(false)
    val operationBusy: StateFlow<Boolean> = _operationBusy.asStateFlow()

    fun dismissOperationError() { _operationError.value = null }

    private fun runOperation(action: String, block: suspend () -> Unit) {
        if (_operationBusy.value) return
        _operationBusy.value = true
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _operationError.value = "Could not $action. ${error.message ?: "Please try again."}"
            } finally {
                _operationBusy.value = false
            }
        }
    }

    val rows: StateFlow<List<TrashUiRow>> = combine(
        repository.observeTrash(),
        repository.observeDevices(),
    ) { trashRows, devices ->
        val peerNames = devices.associate { it.deviceId to it.displayName }
        _peerNamesById.value = peerNames
        trashRows.map { toUiRow(it, peerNames) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Hold-to-select, same shape as LibraryViewModel — no separate "Select" text-link entry
    // point here (nothing else to tap a trash row *for*; restore already has its own icon).
    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedIds: StateFlow<Set<String>> = _selectedIds.asStateFlow()
    val selectionMode: StateFlow<Boolean> = selectedIds.map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun onRowLongPressed(id: String) = toggleSelected(id)

    fun setSelectedIds(ids: Set<String>) {
        _selectedIds.value = ids
    }

    fun onRowClicked(id: String) {
        if (_selectedIds.value.isNotEmpty()) toggleSelected(id)
    }

    private fun toggleSelected(id: String) = _selectedIds.update { current -> if (id in current) current - id else current + id }

    fun exitSelectionMode() {
        _selectedIds.value = emptySet()
    }

    /** Selection-mode "Delete permanently" — only the chosen ids; every other trash item keeps waiting out its own countdown. */
    fun deleteSelectedPermanently() {
        val selected = _selectedIds.value
        if (selected.isEmpty()) return
        val current = rows.value
        runOperation("delete selected items") {
            repository.purgeTrashItems(
                folderIds = current.filter { it.id in selected && it.kind == TrashKind.FOLDER }.map { it.id },
                documentIds = current.filter { it.id in selected && it.kind == TrashKind.DOCUMENT }.map { it.id },
                pageIds = current.filter { it.id in selected && it.kind == TrashKind.PAGE }.map { it.id },
            )
            _selectedIds.value = emptySet()
        }
    }

    /** "Empty Trash" — every currently-trashed item, ignoring the retention countdown entirely. */
    fun emptyTrash() {
        runOperation("empty Trash") { repository.purgeAllTrash() }
    }

    fun restore(id: String, kind: TrashKind) {
        runOperation("restore item") {
            when (kind) {
                TrashKind.FOLDER -> repository.restoreFolder(id)
                TrashKind.DOCUMENT -> repository.restoreDocument(id)
                TrashKind.PAGE -> repository.restorePage(id)
            }
        }
    }

    fun deletePermanently(row: TrashUiRow) {
        runOperation("delete item") {
            repository.purgeTrashItems(
                folderIds = if (row.kind == TrashKind.FOLDER) listOf(row.id) else emptyList(),
                documentIds = if (row.kind == TrashKind.DOCUMENT) listOf(row.id) else emptyList(),
                pageIds = if (row.kind == TrashKind.PAGE) listOf(row.id) else emptyList(),
            )
        }
    }

    private suspend fun toUiRow(row: TrashRow, peerNamesById: Map<String, String>): TrashUiRow = when (row) {
        is TrashRow.Folder -> TrashUiRow(
            id = row.entity.id,
            label = row.entity.name,
            deletedTimeLine = deletedTimeLine(row.entity.hlcDeleted, peerNamesById),
            thumbnailUri = null,
            kind = TrashKind.FOLDER,
        )
        is TrashRow.Document -> TrashUiRow(
            id = row.entity.id,
            label = row.entity.name,
            deletedTimeLine = deletedTimeLine(row.entity.hlcDeleted, peerNamesById),
            thumbnailUri = repository.resolveDocumentThumbUri(row.entity.id),
            kind = TrashKind.DOCUMENT,
        )
        is TrashRow.Page -> TrashUiRow(
            id = row.entity.id,
            label = row.docName,
            deletedTimeLine = deletedTimeLine(row.entity.hlcDeleted, peerNamesById),
            thumbnailUri = repository.resolveThumbUri(row.entity) ?: repository.resolvePageUri(row.entity),
            kind = TrashKind.PAGE,
        )
    }

    // hlcDeleted is only ever null for a legacy pre-oplog row that was never soft-deleted through
    // this code path — can't happen for a row observeTrash() actually returns (deleted=1 requires
    // a winning Delete/Upsert op, which always stamps deletedHlc). Fallback exists only to avoid a crash.
    private fun deletedTimeLine(hlcDeleted: String?, peerNamesById: Map<String, String>): String {
        if (hlcDeleted == null) return "Deleted recently"
        val now = System.currentTimeMillis()
        val daysLeft = trashDaysLeft(hlcDeleted, now)
        val base = "Deleted ${formatRelativeTime(Hlc.parse(hlcDeleted).millis)} · $daysLeft day${if (daysLeft == 1) "" else "s"} left"
        val deviceName = resolveAttributionDeviceName(hlcDeviceId(hlcDeleted), peerNamesById, localDeviceId, localDeviceName)
        return formatDeviceTimeLine(base, deviceName)
    }
}
