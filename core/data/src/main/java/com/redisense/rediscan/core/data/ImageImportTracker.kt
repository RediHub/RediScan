package com.redisense.rediscan.core.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ImageImportBannerSnapshot {
    val sessionId: String

    data class Preparing(
        override val sessionId: String,
        val uris: List<String>,
        val folderId: String?,
        val destDocId: String?,
        val pdfIndexes: List<String>,
        val current: Int,
        val total: Int,
    ) : ImageImportBannerSnapshot

    data class Ready(
        override val sessionId: String,
        val uris: List<String>,
        val folderId: String?,
        val destDocId: String?,
        val pdfIndexes: List<String>,
        val pageCount: Int,
    ) : ImageImportBannerSnapshot

    data class Failed(
        override val sessionId: String,
        val uris: List<String>,
        val folderId: String?,
        val destDocId: String?,
        val pdfIndexes: List<String>,
        val message: String,
    ) : ImageImportBannerSnapshot
}

/**
 * App-scoped bridge for background image-import preparation so Library can display live
 * preparation/ready banners without depending on :feature:capture.
 */
@Singleton
class ImageImportTracker @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val _state = MutableStateFlow<ImageImportBannerSnapshot?>(null)
    val state: StateFlow<ImageImportBannerSnapshot?> = _state.asStateFlow()

    @Volatile
    var appInForeground: Boolean = true

    @Volatile
    private var cancelHandler: ((String) -> Unit)? = null

    fun registerCancelHandler(handler: (String) -> Unit) {
        cancelHandler = handler
    }

    fun update(snapshot: ImageImportBannerSnapshot?) {
        _state.value = snapshot
        if (snapshot == null) {
            ProgressNotifications.cancelImportPreparing(context)
            ProgressNotifications.cancelImportReadyForReview(context)
        }
    }

    fun cancelOrDiscard() {
        val sessionId = _state.value?.sessionId ?: return
        ProgressNotifications.cancelImportPreparing(context)
        ProgressNotifications.cancelImportReadyForReview(context)
        val handler = cancelHandler
        if (handler != null) {
            handler(sessionId)
        } else {
            _state.value = null
        }
    }
}
