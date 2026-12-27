package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DocumentDao {
    @Query("SELECT * FROM Document WHERE parentId IS :parentId AND deleted = 0 ORDER BY name COLLATE NOCASE")
    fun observeInFolder(parentId: String?): Flow<List<DocumentEntity>>

    /** One-shot sibling of [observeInFolder] — folder-rename/move's recursive subtree walk (OpLogApplier) needs a plain list, not a Flow. */
    @Query("SELECT * FROM Document WHERE parentId IS :parentId AND deleted = 0")
    suspend fun listInFolder(parentId: String?): List<DocumentEntity>

    /** Library-wide (ignores folders) — Recents screen. */
    @Query("SELECT * FROM Document WHERE deleted = 0 ORDER BY modifiedAt DESC LIMIT :limit")
    fun observeRecentDocuments(limit: Int): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM Document WHERE id = :id")
    suspend fun getById(id: String): DocumentEntity?

    @Query("SELECT * FROM Document WHERE id = :id")
    fun observeById(id: String): Flow<DocumentEntity?>

    /** [pattern] is a caller-built SQL LIKE pattern, e.g. "%invoice%" — name search, SPEC.md §9's 3-source union. */
    @Query("SELECT * FROM Document WHERE deleted = 0 AND name LIKE :pattern COLLATE NOCASE")
    suspend fun searchByName(pattern: String): List<DocumentEntity>

    // hlcDeleted is zero-padded ("%013d|%06d|%s", Hlc.toString()) — plain string ORDER BY sorts newest-deleted-first correctly.
    @Query("SELECT * FROM Document WHERE deleted = 1 ORDER BY hlcDeleted DESC")
    fun observeDeleted(): Flow<List<DocumentEntity>>

    /** Every row, deleted or not — ScanLibraryRepository.cleanupOrphanedFiles needs every doc folder that still exists on disk, trashed docs included. */
    @Query("SELECT * FROM Document")
    suspend fun getAllRaw(): List<DocumentEntity>

    @Insert
    suspend fun insert(document: DocumentEntity)

    @Update
    suspend fun update(document: DocumentEntity)

    // Materializer apply path: pulled remote op for a locally-unknown id must insert; a known id must overwrite.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(document: DocumentEntity)

    // Non-cascading (SPEC.md §8.7) — a document's pages keep deleted = 0.
    @Query("UPDATE Document SET deleted = 1 WHERE id = :id")
    suspend fun softDelete(id: String)

    /** Trash purge sweep — unguarded on purpose: the "is it still deleted?" check against a concurrent restore happens on materialized state, see [OpLogApplier.purgeRow]. */
    @Query("DELETE FROM Document WHERE id = :id")
    suspend fun hardDelete(id: String)
}
