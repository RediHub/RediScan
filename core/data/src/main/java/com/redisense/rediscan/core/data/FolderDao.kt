package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderDao {
    @Query("SELECT * FROM Folder WHERE parentId IS :parentId AND deleted = 0 ORDER BY name COLLATE NOCASE")
    fun observeChildren(parentId: String?): Flow<List<FolderEntity>>

    /** One-shot sibling of [observeChildren] — folder-rename/move's recursive subtree walk (OpLogApplier) needs a plain list, not a Flow. */
    @Query("SELECT * FROM Folder WHERE parentId IS :parentId AND deleted = 0")
    suspend fun listChildren(parentId: String?): List<FolderEntity>

    @Query("SELECT * FROM Folder WHERE id = :id")
    suspend fun getById(id: String): FolderEntity?

    /** [pattern] is a caller-built SQL LIKE pattern, e.g. "%invoice%" — name search, SPEC.md §9's 3-source union. */
    @Query("SELECT * FROM Folder WHERE deleted = 0 AND name LIKE :pattern COLLATE NOCASE")
    suspend fun searchByName(pattern: String): List<FolderEntity>

    // hlcDeleted is zero-padded ("%013d|%06d|%s", Hlc.toString()) — plain string ORDER BY sorts newest-deleted-first correctly.
    @Query("SELECT * FROM Folder WHERE deleted = 1 ORDER BY hlcDeleted DESC")
    fun observeDeleted(): Flow<List<FolderEntity>>

    /** Every row, deleted or not — ScanLibraryRepository.cleanupOrphanedFolders needs every folder dir that still exists on disk, trashed ones included. */
    @Query("SELECT * FROM Folder")
    suspend fun getAllRaw(): List<FolderEntity>

    @Insert
    suspend fun insert(folder: FolderEntity)

    @Update
    suspend fun update(folder: FolderEntity)

    // Materializer apply path: pulled remote op for a locally-unknown id must insert; a known id must overwrite.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(folder: FolderEntity)

    // Non-cascading (SPEC.md §8.7) — a folder's children keep deleted = 0.
    @Query("UPDATE Folder SET deleted = 1 WHERE id = :id")
    suspend fun softDelete(id: String)

    /** Trash purge sweep — unguarded on purpose: the "is it still deleted?" check against a concurrent restore happens on materialized state, see [OpLogApplier.purgeRow]. */
    @Query("DELETE FROM Folder WHERE id = :id")
    suspend fun hardDelete(id: String)
}
