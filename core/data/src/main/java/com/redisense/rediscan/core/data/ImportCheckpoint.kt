package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** One input Uri's resume state within a batch — [pagesCommitted] is how many of its pages are already durably in Room. */
@Serializable
data class UriImportState(
    val uri: String,
    val docId: String,
    val totalPages: Int,
    val pagesCommitted: Int,
    /** Native EnhanceMode value; absent in older checkpoints, which safely means ORIGINAL. */
    val enhanceMode: Int = 0,
)

private val importCheckpointJson = Json { ignoreUnknownKeys = true }

fun decodeImportCheckpoint(json: String): List<UriImportState> =
    importCheckpointJson.decodeFromString(ListSerializer(UriImportState.serializer()), json)

fun encodeImportCheckpoint(state: List<UriImportState>): String =
    importCheckpointJson.encodeToString(ListSerializer(UriImportState.serializer()), state)

/** Pure state transition: updates [uri]'s committed-page count, leaving every other entry untouched. */
fun applyImportProgress(state: List<UriImportState>, uri: String, pagesCommitted: Int): List<UriImportState> =
    state.map { if (it.uri == uri) it.copy(pagesCommitted = pagesCommitted) else it }

/** True if any Uri in the batch still has unfinished pages — used to decide whether a stale checkpoint needs resuming. */
fun hasIncompleteImport(state: List<UriImportState>): Boolean = state.any { it.pagesCommitted < it.totalPages }

/**
 * Survives [ImportWorker] process death/retry/force-stop — keyed by [ImportWorker.WORK_NAME]
 * (there is at most one logical import in flight at a time, per `enqueueUniqueWork`'s own
 * uniqueness guarantee), NOT the WorkManager request's own per-enqueue id: a force-stopped app
 * can lose its scheduled job entirely, so [RediScanApp] falls back to explicitly re-enqueueing on
 * next launch if a checkpoint here is still incomplete — that only works if the checkpoint's key
 * is stable across enqueues, which a fresh random work-request id would not be.
 */
@Entity(tableName = "ImportCheckpoint")
data class ImportCheckpointEntity(@PrimaryKey val workId: String, val stateJson: String)

@Dao
interface ImportCheckpointDao {
    @Query("SELECT * FROM ImportCheckpoint WHERE workId = :workId")
    suspend fun getById(workId: String): ImportCheckpointEntity?

    @Upsert
    suspend fun upsert(entity: ImportCheckpointEntity)

    @Query("DELETE FROM ImportCheckpoint WHERE workId = :workId")
    suspend fun deleteById(workId: String)
}
