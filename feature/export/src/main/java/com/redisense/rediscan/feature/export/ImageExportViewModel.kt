package com.redisense.rediscan.feature.export

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

sealed interface ImageExportUiState {
    data object Preparing : ImageExportUiState
    data class Ready(val files: List<File>, val mime: String) : ImageExportUiState
    data class Failed(val message: String) : ImageExportUiState
}

@HiltViewModel
class ImageExportViewModel @Inject constructor(
    private val exporter: ImageExporter,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // Same Bundle-array quirk as ExportViewModel's documentIds — nav-compose List<String> args
    // land as a String[], not a java.util.List.
    private val pageIds: List<String> =
        checkNotNull(savedStateHandle.get<Array<String>>("pageIds")) { "ImageExportScreen requires a pageIds nav arg" }.toList()
    private val format: ImageFormat =
        ImageFormat.entries.first { it.extension == savedStateHandle.get<String>("format") }

    private val _state = MutableStateFlow<ImageExportUiState>(ImageExportUiState.Preparing)
    val state: StateFlow<ImageExportUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            _state.value = try {
                ImageExportUiState.Ready(exporter.export(pageIds, format), format.mime)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ImageExportUiState.Failed(e.message ?: "Export failed")
            }
        }
    }
}
