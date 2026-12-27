package com.redisense.rediscan.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.BlobFetcher
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.SignatureEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SignatureLibraryViewModel @Inject constructor(
    private val repository: ScanLibraryRepository,
    private val signatureBlobFetcher: BlobFetcher,
) : ViewModel() {
    val signatures: StateFlow<List<SignatureEntity>> = repository.observeSignatures()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    suspend fun resolveBytes(signature: SignatureEntity): ByteArray? =
        repository.resolveSignatureBytesOrNull(signature) ?: signatureBlobFetcher.fetchSignatureIfNeeded(signature)

    fun createSignature(name: String, pngBytes: ByteArray, onCreated: (SignatureEntity) -> Unit) {
        viewModelScope.launch {
            onCreated(repository.createSignature(name, pngBytes))
        }
    }

    fun delete(id: String) {
        viewModelScope.launch { repository.softDeleteSignature(id) }
    }
}
