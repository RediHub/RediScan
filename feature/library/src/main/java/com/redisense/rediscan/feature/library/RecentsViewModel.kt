package com.redisense.rediscan.feature.library

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.ActiveProviderStore
import com.redisense.rediscan.core.data.DeviceNameHistory
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.mergeDeviceNames
import com.redisense.rediscan.core.data.resolveDeviceDisplayName
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val RECENTS_LIMIT = 10

/** Flat, library-wide, reverse-chronological document list — no folder scoping, no selection/move/copy (Library already owns those). */
@HiltViewModel
class RecentsViewModel @Inject constructor(
    private val repository: ScanLibraryRepository,
    private val activeProviderStore: ActiveProviderStore,
    private val deviceNameHistory: DeviceNameHistory,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val localDeviceId: String = repository.localDeviceId()
    private val localDeviceName: String = resolveDeviceDisplayName(context)
    private val _peerNamesById = MutableStateFlow<Map<String, String>>(emptyMap())

    private val _selectedDetails = MutableStateFlow<DocumentDetailsUiState?>(null)
    val selectedDetails: StateFlow<DocumentDetailsUiState?> = _selectedDetails.asStateFlow()

    val rows: StateFlow<List<LibraryUiRow>> = combine(
        repository.observeRecentDocuments(RECENTS_LIMIT),
        repository.observeDevices(),
        deviceNameHistory.namesById,
        activeProviderStore.activeProviderIdFlow,
    ) { docs, devices, historyNames, activeProvider ->
        val peerNames = mergeDeviceNames(historyNames, devices)
        _peerNamesById.value = peerNames
        val showAttribution = activeProvider != null || peerNames.isNotEmpty()
        val conflictedDocIds = repository.docIdsWithUnresolvedConflicts()
        docs.map { doc ->
            doc.toUiRow(
                repository = repository,
                hasConflict = doc.entity.id in conflictedDocIds,
                deviceName = if (showAttribution) {
                    resolveAttributionDeviceName(hlcDeviceId(doc.latestHlc), peerNames, localDeviceId, localDeviceName)
                } else null,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun loadDocumentDetails(docId: String) {
        viewModelScope.launch {
            _selectedDetails.value = loadDocumentDetailsState(docId, repository, _peerNamesById.value, context)
        }
    }

    fun dismissDocumentDetails() {
        _selectedDetails.value = null
    }
}
