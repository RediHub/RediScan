package com.redisense.rediscan.feature.library

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import com.redisense.rediscan.core.data.ImportProgressTracker
import com.redisense.rediscan.core.data.ImportWorker
import com.redisense.rediscan.core.imaging.EnhanceMode
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface ImportUiState {
    data class Importing(val current: Int, val total: Int) : ImportUiState
    data class Paused(val current: Int, val total: Int) : ImportUiState
    data class Done(val docIds: List<String>) : ImportUiState
    data class Failed(val message: String) : ImportUiState
}

/**
 * The actual import runs in [ImportWorker] (WorkManager), not here — this ViewModel just enqueues
 * it once and observes its progress. That split is the whole point: navigating away from this
 * screen (system back, or the app getting backgrounded) clears this ViewModel but does NOT cancel
 * the import, since it was never tied to `viewModelScope` in the first place.
 *
 * [pause]/[resume]/[cancel] all go through [ImportProgressTracker] — WorkManager has no native
 * "pause," so [pause] is really a cancel that leaves the checkpoint intact (resumable), while
 * [cancel] discards it too. Since WorkManager reports both as the same [WorkInfo.State.CANCELLED],
 * [isPausedByUser] is how this ViewModel tells them apart when mapping to UI state.
 */
@HiltViewModel
class ImportViewModel @Inject constructor(
    private val importProgressTracker: ImportProgressTracker,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // Same Bundle-array quirk as ExportViewModel's documentIds — nav-compose List<String> args
    // land as a String[], not a java.util.List.
    private val uris: List<Uri> =
        checkNotNull(savedStateHandle.get<Array<String>>("uris")) { "ImportScreen requires a uris nav arg" }
            .map(Uri::parse)
    private val folderId: String? = savedStateHandle["folderId"]
    private val destDocId: String? = savedStateHandle["destDocId"]
    private val enhanceMode: EnhanceMode = savedStateHandle.get<Int>("enhanceMode")
        ?.let { value -> EnhanceMode.entries.firstOrNull { it.nativeValue == value } }
        ?: EnhanceMode.ORIGINAL

    private val _state = MutableStateFlow<ImportUiState>(ImportUiState.Importing(0, 0))
    val state: StateFlow<ImportUiState> = _state.asStateFlow()

    private var isPausedByUser = false
    private var lastKnownProgress = 0 to 0 // (current, total) — Paused needs a frozen snapshot, WorkInfo.progress isn't guaranteed to survive cancellation
    private var observeJob: Job? = null

    init {
        startObserving(importProgressTracker.enqueue(uris, folderId, destDocId, enhanceMode).id)
    }

    fun pause() {
        isPausedByUser = true
        importProgressTracker.pause()
    }

    fun resume() {
        isPausedByUser = false
        startObserving(importProgressTracker.resume().id)
    }

    fun cancel() {
        isPausedByUser = false
        viewModelScope.launch { importProgressTracker.cancel() }
    }

    private fun startObserving(requestId: UUID) {
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            importProgressTracker.observeById(requestId).collect { info -> _state.value = toUiState(info) }
        }
    }

    private fun toUiState(info: WorkInfo?): ImportUiState = when {
        info == null -> ImportUiState.Importing(0, 0)
        info.state == WorkInfo.State.SUCCEEDED ->
            ImportUiState.Done(info.outputData.getStringArray(ImportWorker.KEY_DOC_IDS)?.toList() ?: emptyList())
        info.state == WorkInfo.State.FAILED -> ImportUiState.Failed("Import failed")
        info.state == WorkInfo.State.CANCELLED && isPausedByUser ->
            ImportUiState.Paused(lastKnownProgress.first, lastKnownProgress.second)
        info.state == WorkInfo.State.CANCELLED -> ImportUiState.Done(emptyList())
        else -> {
            val current = info.progress.getInt(ImportWorker.KEY_CURRENT, 0)
            val total = info.progress.getInt(ImportWorker.KEY_TOTAL, 0)
            lastKnownProgress = current to total
            ImportUiState.Importing(current, total)
        }
    }
}
