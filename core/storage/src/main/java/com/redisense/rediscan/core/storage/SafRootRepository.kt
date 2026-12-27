package com.redisense.rediscan.core.storage

import android.content.Context
import android.net.Uri
import android.os.Environment
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * App-owned storage under `/storage/emulated/0/Android/media/<package>`.
 *
 * `context.externalMediaDirs` asks the Android framework to create and own
 * `/Android/media/<package>` on API 30+ with no storage permission required.
 */
@Singleton
class SafRootRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val migrationMutex = Mutex()
    private val _migrationNotice = MutableStateFlow<String?>(null)
    val migrationNotice: StateFlow<String?> = _migrationNotice.asStateFlow()
    private val _location = MutableStateFlow<String?>(null)
    val location: StateFlow<String?> = _location.asStateFlow()

    @Suppress("DEPRECATION")
    private val defaultDirectory: File
        get() = context.externalMediaDirs.firstOrNull()
            ?: File(Environment.getExternalStorageDirectory(), "Android/media/${context.packageName}")

    fun hasPermission(): Boolean = true

    /**
     * Pure in-memory `file://` Uri for [defaultDirectory] without running `exists()`/`mkdirs()`.
     */
    val rootUri: Uri?
        get() = Uri.fromFile(defaultDirectory)

    /** The directory [rootUri] resolves to, as a plain path — shown as-is in settings. */
    val displayPath: String
        get() = defaultDirectory.absolutePath

    /** All real I/O must await this gate before resolving paths, including startup cleanup/sync. */
    suspend fun readyRootUri(): Uri? = withContext(Dispatchers.IO) {
        migrationMutex.withLock {
            val dir = defaultDirectory
            check(dir.isDirectory || dir.mkdirs()) { "Cannot create media storage folder" }
            _location.value = dir.absolutePath
            Uri.fromFile(dir)
        }
    }
}
