package com.redisense.rediscan.feature.library

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.BlobFetcher
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.SignatureEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PlacementTransformUi(
    val centerXNorm: Float = 0.5f,
    val centerYNorm: Float = 0.5f,
    val scale: Float = 1f,
    val rotationDegrees: Float = 0f,
)

sealed interface PlacementUiState {
    data object Loading : PlacementUiState
    data class Ready(
        val pageUri: Uri?,
        val pageAspect: Float,
        val signatureUri: Uri?,
        val signatureAspect: Float,
        val transform: PlacementTransformUi,
    ) : PlacementUiState
}

/**
 * Backs [SignaturePlacementScreen]. Two entry shapes (see [AppRoute.SignaturePlacement]):
 * arriving with [signatureId] (no [placementId] yet) immediately creates a new placement at a
 * centered default pose — this screen only ever edits an already-persisted placement, there's no
 * separate "draft, not yet saved" state to manage. Arriving with [placementId] loads its existing
 * transform for further editing/deletion.
 */
@HiltViewModel
class SignaturePlacementViewModel @Inject constructor(
    private val repository: ScanLibraryRepository,
    private val blobFetcher: BlobFetcher,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val pageId: String = checkNotNull(savedStateHandle["pageId"])
    private var placementId: String? = savedStateHandle["placementId"]
    private val initialSignatureId: String? = savedStateHandle["signatureId"]

    private val _state = MutableStateFlow<PlacementUiState>(PlacementUiState.Loading)
    val state: StateFlow<PlacementUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val existingId = placementId
            val resolvedTransform: PlacementTransformUi
            val resolvedSignatureId: String
            if (existingId != null) {
                val row = repository.getPlacement(existingId) ?: return@launch
                resolvedSignatureId = row.signatureId
                resolvedTransform = PlacementTransformUi(row.centerXNorm, row.centerYNorm, row.scale, row.rotationDegrees)
            } else {
                val created = repository.addPlacement(pageId, initialSignatureId!!, 0.5f, 0.5f, 1f, 0f)
                placementId = created.id
                resolvedSignatureId = created.signatureId
                resolvedTransform = PlacementTransformUi(created.centerXNorm, created.centerYNorm, created.scale, created.rotationDegrees)
            }

            val page = repository.getPage(pageId)
            val pageUri = page?.let { repository.resolvePageUri(it) }
            // Modifier.aspectRatio wants width/height (unlike signatureAspect below, which is
            // height/width by convention and feeds .size(width, width*aspect) instead).
            val pageAspect = page?.let { if (it.height > 0) it.width.toFloat() / it.height else 1f } ?: 1f
            val signature = repository.getSignature(resolvedSignatureId)
            val signatureUri = signature?.let { resolveSignatureDisplayUri(it) }
            val signatureAspect = signature?.let { sig ->
                val bytes = repository.resolveSignatureBytesOrNull(sig) ?: blobFetcher.fetchSignatureIfNeeded(sig)
                bytes?.let {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(it, 0, it.size, opts)
                    if (opts.outWidth > 0) opts.outHeight.toFloat() / opts.outWidth else 1f
                }
            } ?: 1f

            _state.value = PlacementUiState.Ready(pageUri, pageAspect, signatureUri, signatureAspect, resolvedTransform)
        }
    }

    private suspend fun resolveSignatureDisplayUri(signature: SignatureEntity): Uri? {
        repository.resolveSignatureUri(signature)?.let { return it }
        blobFetcher.fetchSignatureIfNeeded(signature)
        return repository.resolveSignatureUri(signature)
    }

    fun updateTransform(transform: PlacementTransformUi) {
        val current = _state.value as? PlacementUiState.Ready ?: return
        _state.value = current.copy(transform = transform)
    }

    fun updateRotation(degrees: Float) {
        val current = _state.value as? PlacementUiState.Ready ?: return
        _state.value = current.copy(transform = current.transform.withSignatureRotation(degrees))
    }

    fun save(onDone: () -> Unit) {
        val id = placementId ?: return
        val transform = (_state.value as? PlacementUiState.Ready)?.transform ?: return
        viewModelScope.launch {
            repository.updatePlacement(id, transform.centerXNorm, transform.centerYNorm, transform.scale, transform.rotationDegrees)
            onDone()
        }
    }

    fun delete(onDone: () -> Unit) {
        val id = placementId ?: return
        viewModelScope.launch {
            repository.removePlacement(id)
            onDone()
        }
    }
}
