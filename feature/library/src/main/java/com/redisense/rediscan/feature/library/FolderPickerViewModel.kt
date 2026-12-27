package com.redisense.rediscan.feature.library

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.DocumentEntity
import com.redisense.rediscan.core.data.FolderEntity
import com.redisense.rediscan.core.data.LibraryRow
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.sync.Hlc
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PickerFolderItem(
    val id: String,
    val name: String,
    val updatedAt: Long,
    val createdAt: Long,
    val sizeBytes: Long,
    val itemCount: Int,
    val thumbnailUris: List<Uri> = emptyList(),
)

data class PickerDocumentItem(
    val id: String,
    val name: String,
    val updatedAt: Long,
    val createdAt: Long,
    val sizeBytes: Long,
    val pageCount: Int,
    val thumbnailUri: Uri?,
)

data class PickerPageItem(
    val id: String,
    val rank: Long,
    val thumbnailUri: Uri?,
)

/** Backs [FolderPickerDialog] — its own in-memory folder-tree cursor, separate from [LibraryViewModel]'s (which is scoped to a nav back-stack entry, not a modal). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class FolderPickerViewModel @Inject constructor(
    private val repository: ScanLibraryRepository,
    @ApplicationContext context: Context,
) : ViewModel() {

    private val sortPrefs = context.getSharedPreferences("rediscan_folder_picker_prefs", Context.MODE_PRIVATE)
    private val _sortField = MutableStateFlow(
        LibrarySort.entries.firstOrNull { it.name == sortPrefs.getString("sort_field", null) } ?: LibrarySort.NAME,
    )
    val sortField: StateFlow<LibrarySort> = _sortField.asStateFlow()

    private val _sortAscending = MutableStateFlow(sortPrefs.getBoolean("sort_ascending", true))
    val sortAscending: StateFlow<Boolean> = _sortAscending.asStateFlow()

    fun setSortField(field: LibrarySort) {
        sortPrefs.edit().putString("sort_field", field.name).apply()
        _sortField.value = field
    }

    fun toggleSortDirection() {
        val next = !_sortAscending.value
        sortPrefs.edit().putBoolean("sort_ascending", next).apply()
        _sortAscending.value = next
    }

    private val _currentFolderId = MutableStateFlow<String?>(null)
    val currentFolderId: StateFlow<String?> = _currentFolderId.asStateFlow()

    private val _selectedDocument = MutableStateFlow<PickerDocumentItem?>(null)
    val selectedDocument: StateFlow<PickerDocumentItem?> = _selectedDocument.asStateFlow()

    private val contents = _currentFolderId.flatMapLatest { id -> repository.observeFolderContents(id) }

    val folders: StateFlow<List<FolderEntity>> = contents
        .map { rows -> rows.filterIsInstance<LibraryRow.Folder>().map { it.entity } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val folderItems: StateFlow<List<PickerFolderItem>> = contents
        .map { rows ->
            rows.filterIsInstance<LibraryRow.Folder>().map { row ->
                val ts = row.entity.hlcName?.let { runCatching { Hlc.parse(it).millis }.getOrNull() } ?: 0L
                PickerFolderItem(
                    id = row.entity.id,
                    name = row.entity.name,
                    updatedAt = ts,
                    createdAt = ts,
                    sizeBytes = 0L,
                    itemCount = row.folderCount + row.docCount,
                    thumbnailUris = row.thumbnailPages.mapNotNull { repository.resolveThumbUri(it) }.take(3),
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Only populated when the caller wants "pick an existing document" enabled (page-move flow) — Library's folder/document move ignores this. */
    val documents: StateFlow<List<DocumentEntity>> = contents
        .map { rows -> rows.filterIsInstance<LibraryRow.Document>().map { it.entity } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val documentItems: StateFlow<List<PickerDocumentItem>> = contents
        .map { rows ->
            rows.filterIsInstance<LibraryRow.Document>().map { row ->
                PickerDocumentItem(
                    id = row.entity.id,
                    name = row.entity.name,
                    updatedAt = row.entity.modifiedAt,
                    createdAt = row.entity.createdAt,
                    sizeBytes = row.sizeBytes,
                    pageCount = row.pageCount,
                    thumbnailUri = row.thumbnailPage?.let { repository.resolveThumbUri(it) },
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val documentPages: StateFlow<List<PickerPageItem>> = _selectedDocument
        .flatMapLatest { doc ->
            if (doc == null) flowOf(emptyList())
            else repository.observeDocumentPages(doc.id).map { pages ->
                coroutineScope {
                    pages.mapIndexed { idx, p ->
                        async {
                            PickerPageItem(
                                id = p.id,
                                rank = (idx + 1).toLong(),
                                thumbnailUri = repository.resolveThumbUri(p) ?: repository.resolvePageUri(p),
                            )
                        }
                    }.awaitAll()
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _breadcrumb = MutableStateFlow<List<FolderEntity>>(emptyList())
    val breadcrumb: StateFlow<List<FolderEntity>> = _breadcrumb.asStateFlow()

    fun open(folderId: String?) {
        _selectedDocument.value = null
        _currentFolderId.value = folderId
        viewModelScope.launch { _breadcrumb.value = repository.breadcrumbPath(folderId) }
    }

    fun openDocument(doc: PickerDocumentItem) {
        _selectedDocument.value = doc
    }

    fun createFolder(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val parentId = _currentFolderId.value
        viewModelScope.launch {
            repository.createFolder(parentId, trimmed)
        }
    }
}
