package com.redisense.rediscan.core.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory tracker for newly added page, document, and folder IDs within the current app process.
 * Zero Room schema changes: resets naturally on cold restart.
 */
@Singleton
class NewPageBadgeTracker @Inject constructor() {
    private val _newPageIds = MutableStateFlow<Set<String>>(emptySet())
    val newPageIds: StateFlow<Set<String>> = _newPageIds.asStateFlow()

    private val _newDocumentIds = MutableStateFlow<Set<String>>(emptySet())
    val newDocumentIds: StateFlow<Set<String>> = _newDocumentIds.asStateFlow()

    private val _newFolderIds = MutableStateFlow<Set<String>>(emptySet())
    val newFolderIds: StateFlow<Set<String>> = _newFolderIds.asStateFlow()

    private val _pendingRevealDocumentId = MutableStateFlow<String?>(null)
    val pendingRevealDocumentId: StateFlow<String?> = _pendingRevealDocumentId.asStateFlow()

    fun markNew(pageId: String) {
        if (pageId.isBlank()) return
        _newPageIds.update { it + pageId }
    }

    fun clear(pageId: String) {
        _newPageIds.update { it - pageId }
    }

    fun clearPages(pageIds: Set<String>) {
        if (pageIds.isEmpty()) return
        _newPageIds.update { it - pageIds }
    }

    fun markDocumentNew(docId: String) {
        if (docId.isBlank()) return
        _newDocumentIds.update { it + docId }
    }

    fun clearDocument(docId: String) {
        _newDocumentIds.update { it - docId }
    }

    fun markFolderNew(folderId: String) {
        if (folderId.isBlank()) return
        _newFolderIds.update { it + folderId }
    }

    fun clearFolder(folderId: String) {
        _newFolderIds.update { it - folderId }
    }

    fun requestRevealDocument(docId: String) {
        if (docId.isBlank()) return
        _pendingRevealDocumentId.value = docId
    }

    fun consumeRevealDocument(docId: String) {
        _pendingRevealDocumentId.update { current -> if (current == docId) null else current }
    }

    fun clearAll() {
        _newPageIds.value = emptySet()
        _newDocumentIds.value = emptySet()
        _newFolderIds.value = emptySet()
        _pendingRevealDocumentId.value = null
    }
}
