package com.redisense.rediscan.core.data

import android.content.Context
import android.net.Uri
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.redisense.rediscan.core.imaging.EnhanceMode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Simplified progress snapshot — [Library]'s banner only needs "is one running, how far along," not the full [WorkInfo] shape. */
data class ImportProgress(val current: Int, val total: Int)

/**
 * Bridges [ImportWorker] (WorkManager) into plain Flows/ids the feature modules can observe
 * without taking a direct `androidx.work` dependency themselves — same reasoning as [SyncTrigger].
 * `APPEND_OR_REPLACE`: re-triggering import while one is already running queues the new batch
 * after it, rather than dropping either (same choice [WorkManagerSyncTrigger.requestExpedited]
 * already made, same rationale).
 */
@Singleton
class ImportProgressTracker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val checkpointDao: ImportCheckpointDao,
) {
    fun enqueue(
        uris: List<Uri>,
        folderId: String?,
        destDocId: String?,
        enhanceMode: EnhanceMode = EnhanceMode.ORIGINAL,
    ): OneTimeWorkRequest {
        val manifestDir = File(context.cacheDir, "shared_imports").apply { mkdirs() }
        val manifestFile = File(manifestDir, "import_manifest_${UUID.randomUUID()}.json")
        writeImportManifest(manifestFile, uris.map { it.toString() })
        val data = workDataOf(
            ImportWorker.KEY_MANIFEST_PATH to manifestFile.path,
            ImportWorker.KEY_FOLDER_ID to folderId,
            ImportWorker.KEY_DEST_DOC_ID to destDocId,
            ImportWorker.KEY_ENHANCE_MODE to enhanceMode.nativeValue,
        )
        val request = OneTimeWorkRequestBuilder<ImportWorker>().setInputData(data).build()
        WorkManager.getInstance(context).enqueueUniqueWork(ImportWorker.WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        return request
    }

    /** Precise per-request tracking for the Import screen itself — state + progress + eventual output data. */
    fun observeById(id: UUID): Flow<WorkInfo?> = WorkManager.getInstance(context).getWorkInfoByIdFlow(id)

    /**
     * Coarse "is anything running under this name, how far along" — for Library's banner, which
     * doesn't know/care about a specific request id. Prefers a non-finished entry that actually
     * has progress data over one that doesn't — normally there's only ever one live entry, but
     * this is a defensive tiebreaker in case a chained/blocked duplicate is ever sitting alongside
     * the real running one (e.g. a stale one left over from before a past `APPEND_OR_REPLACE` bug),
     * so the banner reads real numbers instead of a permanently-stuck 0/0 from the wrong entry.
     */
    fun observeAny(): Flow<ImportProgress?> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ImportWorker.WORK_NAME).map { infos ->
            infos.filter { !it.state.isFinished }
                .sortedByDescending { it.progress.getInt(ImportWorker.KEY_TOTAL, 0) }
                .firstOrNull()
                ?.let {
                    ImportProgress(current = it.progress.getInt(ImportWorker.KEY_CURRENT, 0), total = it.progress.getInt(ImportWorker.KEY_TOTAL, 0))
                }
        }

    /** Stops the running worker but leaves its checkpoint intact — WorkManager has no native "pause," this is a cancel that stays resumable via [resume] (or automatically, next app launch — see RediScanApp). */
    fun pause() {
        WorkManager.getInstance(context).cancelUniqueWork(ImportWorker.WORK_NAME)
    }

    /** Re-enqueues under the same unique name — no input data needed, [ImportWorker] finds the still-present checkpoint from [pause] and continues from there. */
    fun resume(): OneTimeWorkRequest {
        val request = OneTimeWorkRequestBuilder<ImportWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(ImportWorker.WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        return request
    }

    /** Stops the worker AND discards its checkpoint — unlike [pause], nothing will resume this later (not even RediScanApp's launch-time fallback). Already-imported pages stay; only the remainder is abandoned. */
    suspend fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(ImportWorker.WORK_NAME)
        checkpointDao.deleteById(ImportWorker.WORK_NAME)
    }
}
