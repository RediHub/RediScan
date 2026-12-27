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

sealed interface ExportUiState {
    data object Preparing : ExportUiState
    data class Ready(val files: List<File>) : ExportUiState
    data class Failed(val message: String) : ExportUiState
}

@HiltViewModel
class ExportViewModel @Inject constructor(
    private val exporter: PdfExporter,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // Navigation-Compose's type-safe List<String> nav args land in the
    // SavedStateHandle's backing Bundle as a String[] (Bundle has no plain
    // List put/get), not a java.util.List — reading them as List<String>
    // directly throws a ClassCastException at runtime.
    private val documentIds: List<String> =
        checkNotNull(savedStateHandle.get<Array<String>>("documentIds")) { "ExportScreen requires a documentIds nav arg" }.toList()
    private val pageIds: List<String>? = savedStateHandle.get<Array<String>>("pageIds")?.toList()

    private val _state = MutableStateFlow<ExportUiState>(ExportUiState.Preparing)
    val state: StateFlow<ExportUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            _state.value = try {
                ExportUiState.Ready(exporter.export(documentIds, pageIds))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ExportUiState.Failed(e.message ?: "Export failed")
            }
        }
    }
}
