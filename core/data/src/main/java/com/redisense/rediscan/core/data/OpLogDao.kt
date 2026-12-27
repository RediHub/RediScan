package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** SPEC.md §10.3 push step — local pending ops, flushed as an immutable segment then marked synced. */
@Dao
interface OpLogDao {
    @Query("SELECT * FROM OpLog WHERE synced = 0 ORDER BY seq")
    suspend fun getUnsynced(): List<OpLogEntity>

    @Query("SELECT COUNT(*) FROM OpLog WHERE synced = 0")
    fun observeUnsyncedCount(): Flow<Int>

    /** Per-row "does THIS document/folder/page have unsynced local changes" — Library's per-row sync/offline badges. */
    @Query("SELECT DISTINCT entityId FROM OpLog WHERE synced = 0")
    fun observePendingEntityIds(): Flow<List<String>>

    @Query("SELECT * FROM OpLog ORDER BY seq")
    suspend fun getAll(): List<OpLogEntity>

    @Query("SELECT * FROM OpLog WHERE entityId = :entityId ORDER BY seq ASC LIMIT 1")
    suspend fun earliestForEntity(entityId: String): OpLogEntity?

    @Insert
    suspend fun insert(entity: OpLogEntity): Long

    @Insert
    suspend fun insertAll(ops: List<OpLogEntity>)

    @Query("UPDATE OpLog SET synced = 1 WHERE seq IN (:seqs)")
    suspend fun markSynced(seqs: List<Long>)

    // Provider switch: this device's own ops, already pushed to the previous
    // provider, must be re-pushed to the newly-active one — see ProviderSwitchCoordinator.
    @Query("UPDATE OpLog SET synced = 0 WHERE seq IN (:seqs)")
    suspend fun markUnsynced(seqs: List<Long>)

    /**
     * Trash purge sweep — but SYNCED-only. Deleting an entity's UNSYNCED ops (the old, buggy
     * behavior of this query) silently destroyed them before [SyncEngine][com.redisense.rediscan.core.sync.SyncEngine]'s
     * push step ever got a chance to upload them: a delete-then-immediately-permanently-delete
     * (no sync in between — the exact sequence a fast trash-then-empty does) meant the soft-delete
     * op itself, and sometimes the very ops that created the entity, never reached the remote or
     * any peer at all. The remote file was left completely untouched (not even trashed) and every
     * peer kept the entity alive forever, because nothing ever told them otherwise. Only clearing
     * synced=1 rows here lets [OpLogPort.loadUnsyncedOps][com.redisense.rediscan.core.sync.OpLogPort.loadUnsyncedOps]
     * still find and push them normally — [TombstoneEntity] (inserted alongside this call, see
     * [OpLogApplier.purgeDocument]/`purgeFolder`/`purgePage`) is what stops those surviving ops
     * from re-materializing the purged row straight back into Room on the very next apply pass.
     */
    @Query("DELETE FROM OpLog WHERE entityId = :entityId AND synced = 1")
    suspend fun deleteSyncedByEntityId(entityId: String)
}
