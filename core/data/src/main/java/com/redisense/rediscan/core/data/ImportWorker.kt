package com.redisense.rediscan.core.data

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import com.redisense.rediscan.core.imaging.EnhanceMode
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val manifestJson = Json

internal fun writeImportManifest(manifestFile: File, uris: List<String>) {
    manifestFile.writeText(manifestJson.encodeToString(ListSerializer(String.serializer()), uris))
}

internal fun readImportManifestUris(manifestPath: String?, fallbackUris: Array<String>?): List<String> {
    if (!manifestPath.isNullOrBlank()) {
        val file = File(manifestPath)
        if (file.isFile) {
            return manifestJson.decodeFromString(ListSerializer(String.serializer()), file.readText())
        }
    }
    return fallbackUris?.toList().orEmpty()
}

/**
 * Runs [MediaImporter] as a real background job (WorkManager), not tied to [ImportViewModel]'s
 * `viewModelScope` — the whole point being that navigating away (system back, or the app getting
 * backgrounded) does NOT cancel an in-flight import. Progress is published two ways: WorkManager's
 * own `setProgress` (for [ImportProgressTracker]'s Flow, read by the Import screen and Library's
 * banner) and a notification (visible when the app itself isn't in the foreground).
 *
 * Resumable: [ImportCheckpointDao] persists per-Uri progress (`UriImportState.pagesCommitted`)
 * keyed by [WORK_NAME] (see that entity's kdoc for why NOT this request's own `id`) — if the
 * process dies mid-import (screen timeout, low memory, etc.), WorkManager reschedules the same
 * request and [doWork] picks the checkpoint back up instead of restarting every Uri from page 0
 * (which previously also risked creating duplicate Document rows for a Uri that already got one).
 * A force-stop can wipe WorkManager's own scheduled job entirely — [RediScanApp] checks this same
 * checkpoint on every app launch and re-enqueues if it's still incomplete. A single Uri's own
 * failure (corrupt file, etc.) is still caught and skipped individually — same "don't fail the
 * whole batch for one bad Uri" tolerance the old implementation had — while an unexpected failure
 * elsewhere (e.g. a checkpoint write itself failing) returns [Result.retry] so WorkManager retries.
 */
@HiltWorker
class ImportWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val importer: MediaImporter,
    private val checkpointDao: ImportCheckpointDao,
    private val pageProcessingTracker: PageProcessingTracker,
) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo =
        createForegroundInfo(current = 0, total = 0)

    private fun createForegroundInfo(current: Int, total: Int): ForegroundInfo {
        val notification = ProgressNotifications.buildImportForegroundNotification(applicationContext, current, total)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                ProgressNotifications.IMPORT_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(ProgressNotifications.IMPORT_NOTIFICATION_ID, notification)
        }
    }

    private suspend fun promoteToForeground(current: Int, total: Int) {
        try {
            setForeground(createForegroundInfo(current, total))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                Log.w(TAG, "FGS promotion denied in background; falling back to progress notification: ${e.message}")
            } else {
                Log.w(TAG, "Could not promote ImportWorker to foreground: ${e.message}")
            }
            ProgressNotifications.notifyImportProgress(applicationContext, current, total, force = true)
        }
    }

    override suspend fun doWork(): Result {
        ProgressNotifications.ensureChannel(applicationContext)
        return try {
            val state = loadOrBuildState()
            val total = state.sumOf { it.totalPages }
            // Store target total = existing committed + remaining incoming per doc so Room's
            // commitPage() emission and placeholder subtraction stay 100% atomic (no N+1 flash).
            val targetTotalByDoc = state
                .groupBy { it.docId }
                .mapValuesTo(mutableMapOf()) { (docId, list) ->
                    val existingCommitted = importer.pageCountInDocument(docId)
                    val remaining = list.sumOf { (it.totalPages - it.pagesCommitted).coerceAtLeast(0) }
                    existingCommitted + remaining
                }
            pageProcessingTracker.setImportTargetTotals(targetTotalByDoc)
            // Post the resumed baseline immediately and promote to a dataSync Foreground Service
            // so minimizing or swiping RediScan from Recents never pauses or kills the import.
            val alreadyDone = state.sumOf { it.pagesCommitted }
            promoteToForeground(alreadyDone, total)
            setProgress(workDataOf(KEY_CURRENT to alreadyDone, KEY_TOTAL to total))
            ProgressNotifications.notifyImportProgress(applicationContext, alreadyDone, total, force = true)
            val committedDocs = state.filter { it.pagesCommitted > 0 }.mapTo(mutableSetOf()) { it.docId }
            for (s in state) {
                if (s.pagesCommitted >= s.totalPages) continue
                var lastCommittedForUri = s.pagesCommitted
                runCatching {
                    importer.importUriFromPage(
                        uri = Uri.parse(s.uri),
                        docId = s.docId,
                        startPageIndex = s.pagesCommitted,
                        enhanceMode = s.enhanceMode,
                        onStageProgress = { stage ->
                            pageProcessingTracker.updateImportActiveProgress(s.docId, stage)
                        },
                    ) { pagesCommittedSoFar ->
                        committedDocs += s.docId
                        lastCommittedForUri = pagesCommittedSoFar
                        val current = persistProgress(s.uri, pagesCommittedSoFar)
                        setProgress(workDataOf(KEY_CURRENT to current, KEY_TOTAL to total))
                        ProgressNotifications.notifyImportProgress(applicationContext, current, total)
                    }
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Import failed for ${s.uri}", e)
                    val skipped = (s.totalPages - lastCommittedForUri).coerceAtLeast(0)
                    if (skipped > 0) {
                        val nextTarget = ((targetTotalByDoc[s.docId] ?: 0) - skipped).coerceAtLeast(0)
                        targetTotalByDoc[s.docId] = nextTarget
                        pageProcessingTracker.setDocumentImportTargetTotal(s.docId, nextTarget)
                    }
                    // Mark it done (not "resumable") so this Uri's own failure doesn't block the rest
                    // of the batch or get retried forever — matches the old "skip failed Uris" tolerance.
                    persistProgress(s.uri, s.totalPages)
                }
            }
            val rawDocIds = state.map { it.docId }.distinct()
            val createdPerBatch = inputData.getString(KEY_DEST_DOC_ID) == null
            if (createdPerBatch) {
                for (docId in rawDocIds) {
                    if (docId !in committedDocs) {
                        runCatching { importer.deleteDocumentIfEmpty(docId) }
                    }
                }
            }
            val docIds = if (createdPerBatch) rawDocIds.filter { it in committedDocs } else rawDocIds
            checkpointDao.deleteById(WORK_NAME)
            cleanUpCachedSources(state)
            Result.success(workDataOf(KEY_DOC_IDS to docIds.toTypedArray()))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.retry() // checkpoint row is left in place — next attempt resumes instead of restarting
        } finally {
            pageProcessingTracker.clearImportPending()
            ProgressNotifications.cancel(applicationContext, ProgressNotifications.IMPORT_NOTIFICATION_ID)
        }
    }

    /** Loads a prior partial run's checkpoint, or builds+persists a fresh one (creating destination Documents up front). */
    private suspend fun loadOrBuildState(): List<UriImportState> {
        checkpointDao.getById(WORK_NAME)?.let { return decodeImportCheckpoint(it.stateJson) }
        val manifestPath = inputData.getString(KEY_MANIFEST_PATH)
        val uris = readImportManifestUris(manifestPath, inputData.getStringArray(KEY_URIS)).map(Uri::parse)
        val folderId = inputData.getString(KEY_FOLDER_ID)
        val destDocId = inputData.getString(KEY_DEST_DOC_ID)
        val enhanceMode = inputData.getInt(KEY_ENHANCE_MODE, EnhanceMode.ORIGINAL.nativeValue)
        var sharedImageDocId: String? = null
        val fresh = uris.map { uri ->
            val targetDocId = destDocId ?: if (importer.isPdf(uri)) {
                importer.createDestDocument(folderId, uri)
            } else {
                sharedImageDocId ?: importer.createDestDocument(folderId, uri).also { sharedImageDocId = it }
            }
            UriImportState(
                uri = uri.toString(),
                docId = targetDocId,
                totalPages = importer.pageCountOf(uri),
                pagesCommitted = 0,
                enhanceMode = importer.effectiveEnhanceMode(uri, enhanceMode),
            )
        }
        checkpointDao.upsert(ImportCheckpointEntity(WORK_NAME, encodeImportCheckpoint(fresh)))
        manifestPath?.let { runCatching { File(it).delete() } }
        return fresh
    }

    /** Updates one Uri's committed-page count in the checkpoint, returning the new total across all Uris in the batch. */
    private suspend fun persistProgress(uri: String, pagesCommitted: Int): Int {
        val updated = applyImportProgress(decodeImportCheckpoint(checkpointDao.getById(WORK_NAME)!!.stateJson), uri, pagesCommitted)
        checkpointDao.upsert(ImportCheckpointEntity(WORK_NAME, encodeImportCheckpoint(updated)))
        return updated.sumOf { it.pagesCommitted }
    }

    /** Deletes our own private copies of share-sheet Uris (see [MainActivity]'s `copySharedUriToLocalFile`) once the whole batch is durably committed — never touches a caller-owned SAF/picker Uri, only files under our own cache dir. */
    private fun cleanUpCachedSources(state: List<UriImportState>) {
        val cacheRoot = File(applicationContext.cacheDir, "shared_imports").canonicalFile
        val cachePrefix = cacheRoot.path + File.separator
        for (s in state) {
            val uri = Uri.parse(s.uri)
            if (uri.scheme == "file") {
                val file = uri.path?.let(::File) ?: continue
                val owned = runCatching { file.canonicalFile }.getOrNull() ?: continue
                if (!owned.path.startsWith(cachePrefix) || !owned.isFile ||
                    java.nio.file.Files.isSymbolicLink(file.toPath())) continue
                if (!owned.delete()) continue

                // Reviewed crop drafts live in isolated child directories so duplicate source
                // filenames remain collision-safe. Prune only empty descendants of our owned
                // cache root; direct share-sheet copies still stop at shared_imports itself.
                var parent = owned.parentFile
                while (parent != null && parent != cacheRoot && parent.path.startsWith(cachePrefix)) {
                    if (java.nio.file.Files.isSymbolicLink(parent.toPath()) ||
                        !parent.isDirectory || parent.list()?.isEmpty() != true || !parent.delete()) break
                    parent = parent.parentFile
                }
            }
        }
    }

    companion object {
        private const val TAG = "ImportWorker"
        const val WORK_NAME = "rediscan-import"
        const val KEY_MANIFEST_PATH = "manifestPath"
        const val KEY_URIS = "uris"
        const val KEY_FOLDER_ID = "folderId"
        const val KEY_DEST_DOC_ID = "destDocId"
        const val KEY_ENHANCE_MODE = "enhanceMode"
        const val KEY_CURRENT = "current"
        const val KEY_TOTAL = "total"
        const val KEY_DOC_IDS = "docIds"
    }
}
