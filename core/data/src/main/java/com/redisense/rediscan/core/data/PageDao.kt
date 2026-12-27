package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PageDao {
    // Second sort key ensures a conflict copy renders immediately after its winner —
    // SQLite doesn't guarantee tie-break order on rank alone.
    @Query("SELECT * FROM Page WHERE docId = :docId AND deleted = 0 ORDER BY rank, (conflictOf IS NOT NULL)")
    fun observeInDocument(docId: String): Flow<List<PageEntity>>

    // Room invalidates this Flow on any Page-table write. The value itself is
    // unused — it exists purely so ScanLibraryRepository.observeFolderContents
    // can recombine its per-row page count/size/thumbnail whenever a page is
    // added/deleted/reordered, not just when the Folder/Document tables change.
    @Query("SELECT COUNT(*) FROM Page")
    fun observePageTableVersion(): Flow<Int>

    @Query("SELECT * FROM Page WHERE id = :id")
    suspend fun getById(id: String): PageEntity?

    @Query("SELECT * FROM Page WHERE docId = :docId AND deleted = 0 ORDER BY rank LIMIT 1")
    suspend fun firstPage(docId: String): PageEntity?

    @Query("SELECT * FROM Page WHERE docId = :docId ORDER BY deleted ASC, rank ASC LIMIT 1")
    suspend fun firstPageAnyState(docId: String): PageEntity?

    @Query("SELECT * FROM Page WHERE docId = :docId ORDER BY deleted ASC, rank ASC")
    suspend fun allPagesAnyState(docId: String): List<PageEntity>

    @Query("SELECT * FROM Page WHERE docId IN (:docIds) ORDER BY deleted ASC, rank ASC")
    suspend fun allPagesForDocuments(docIds: List<String>): List<PageEntity>

    @Query("SELECT COUNT(*) FROM Page WHERE docId = :docId AND deleted = 0")
    suspend fun countInDocument(docId: String): Int

    // Guards ScanLibraryRepository's orphan cleanup on rotate/re-OCR — a hash is only safe to
    // delete once no row (incl. trashed-but-not-purged, incl. conflict copies) still points at
    // it. blobHash is scoped per-pageId by filename already, so this only ever matters in
    // practice for ocrHash (content-addressed and NOT pageId-scoped — two blank/identical pages
    // can legitimately share one sidecar file), but checking both keeps the two call sites
    // symmetric and costs nothing.
    @Query("SELECT COUNT(*) FROM Page WHERE blobHash = :hash")
    suspend fun countByBlobHash(hash: String): Int

    @Query("SELECT COUNT(*) FROM Page WHERE ocrHash = :hash")
    suspend fun countByOcrHash(hash: String): Int

    // Every row, deleted or not (a trashed-but-not-yet-purged page's blob/thumb must survive
    // until purge) — ScanLibraryRepository.cleanupOrphanedFiles' only way to know which
    // content-addressed filenames are still legitimately in use.
    @Query("SELECT * FROM Page")
    suspend fun getAllRaw(): List<PageEntity>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM Page WHERE docId = :docId AND deleted = 0")
    suspend fun totalSizeBytes(docId: String): Long

    @Query("SELECT MAX(rank) FROM Page WHERE docId = :docId")
    suspend fun maxRank(docId: String): Long?

    // No `deleted = 0` filter, deliberately — a page deleted before its first
    // sync still needs its blob uploaded, or its (also-unfiltered) creating op
    // leaves a dangling blobHash reference (SPEC I4). See Batch 10 plan §2.
    @Query("SELECT * FROM Page WHERE sizeBytes > 0 AND blobUploaded = 0")
    suspend fun pendingBlobs(): List<PageEntity>

    @Query("SELECT DISTINCT docId FROM Page WHERE sizeBytes > 0 AND blobUploaded = 0")
    fun observeDocIdsWithPendingBlobs(): Flow<List<String>>

    // sizeBytes > 0 excludes peer-only pages with no local image bytes to
    // recognize against yet — same signal RoomBlobPort.needsBlobFetch uses.
    @Query("SELECT * FROM Page WHERE ocrHash IS NULL AND deleted = 0 AND sizeBytes > 0")
    suspend fun pagesMissingOcr(): List<PageEntity>

    @Query("SELECT COUNT(*) FROM Page WHERE ocrHash IS NULL AND deleted = 0 AND sizeBytes > 0")
    fun observePagesMissingOcrCount(): Flow<Int>

    // Same base predicate as observePagesMissingOcrCount minus the ocrHash check — the
    // denominator for "X of Y pages indexed" (Y = this, X = Y - missingCount).
    @Query("SELECT COUNT(*) FROM Page WHERE deleted = 0 AND sizeBytes > 0")
    fun observeOcrEligiblePageCount(): Flow<Int>

    @Query("UPDATE Page SET blobUploaded = 1 WHERE id = :id AND blobHash = :blobHash")
    suspend fun markBlobUploaded(id: String, blobHash: String)

    // Provider switch: blob content is hash-addressed, a redundant re-upload of identical
    // bytes to the newly-active provider is harmless (SPEC's own reasoning) — see ProviderSwitchCoordinator.
    @Query("UPDATE Page SET blobUploaded = 0 WHERE sizeBytes > 0")
    suspend fun resetBlobUploadedForAllLocal()

    // Folder/document rename or move: the remote path these pages upload under is name-derived
    // (see FolderDirPaths.kt), so a rename/move orphans whatever was already pushed to the OLD
    // path — same "harmless redundant re-upload" reasoning as resetBlobUploadedForAllLocal, just
    // scoped to one document instead of the whole library. See OpLogApplier.relocateDirIfMoved.
    @Query("UPDATE Page SET blobUploaded = 0 WHERE docId = :docId AND sizeBytes > 0")
    suspend fun resetBlobUploadedForDocument(docId: String)

    @Query("UPDATE Page SET ocrSidecarUploaded = 0 WHERE docId = :docId AND ocrHash IS NOT NULL")
    suspend fun resetOcrSidecarUploadedForDocument(docId: String)

    // No `deleted = 0` filter, same I1/I4 reasoning as pendingBlobs — the ocrHash was
    // published on the page's op unconditionally, so the sidecar it names must exist wherever
    // that op gets pulled from.
    @Query("SELECT * FROM Page WHERE ocrHash IS NOT NULL AND ocrSidecarUploaded = 0")
    suspend fun pendingOcrSidecars(): List<PageEntity>

    @Query("UPDATE Page SET ocrSidecarUploaded = 1 WHERE id = :id AND ocrHash = :ocrHash")
    suspend fun markOcrSidecarUploaded(id: String, ocrHash: String)

    @Query("UPDATE Page SET ocrHash = NULL, ocrSidecarUploaded = 0 WHERE id = :id")
    suspend fun clearOcrHash(id: String)

    // Provider switch, mirrors resetBlobUploadedForAllLocal — see ProviderSwitchCoordinator.
    @Query("UPDATE Page SET ocrSidecarUploaded = 0 WHERE ocrHash IS NOT NULL")
    suspend fun resetOcrSidecarUploadedForAllLocal()

    // REPLACE: retake-in-place re-commits the same pageId (SPEC.md §5 "keeps
    // the pageId") — this is what makes that an upsert instead of a conflict.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(page: PageEntity)

    @Query("UPDATE Page SET deleted = 1 WHERE id = :id")
    suspend fun softDelete(id: String)

    // hlcDeleted is zero-padded ("%013d|%06d|%s", Hlc.toString()) — plain string ORDER BY sorts newest-deleted-first correctly.
    @Query("SELECT * FROM Page WHERE deleted = 1 ORDER BY hlcDeleted DESC")
    fun observeDeleted(): Flow<List<PageEntity>>

    /** Trash purge sweep — unguarded on purpose: the "is it still deleted?" check against a concurrent restore happens on materialized state, see [OpLogApplier.purgeRow]. */
    @Query("DELETE FROM Page WHERE id = :id")
    suspend fun hardDelete(id: String)

    @Query("UPDATE Page SET rank = :rank WHERE id = :id")
    suspend fun updateRank(id: String, rank: Long)

    @Query("UPDATE Page SET conflictAcknowledged = :acknowledged WHERE id = :id")
    suspend fun setConflictAcknowledged(id: String, acknowledged: Boolean)

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM Page copy JOIN Page winner ON winner.id = copy.conflictOf
            WHERE copy.docId = :docId AND copy.deleted = 0 AND copy.conflictAcknowledged = 0 AND winner.deleted = 0
        )
        """,
    )
    suspend fun hasUnresolvedConflict(docId: String): Boolean

    @Query(
        """
        SELECT DISTINCT copy.docId FROM Page copy JOIN Page winner ON winner.id = copy.conflictOf
        WHERE copy.deleted = 0 AND copy.conflictAcknowledged = 0 AND winner.deleted = 0
        """,
    )
    suspend fun docIdsWithUnresolvedConflicts(): List<String>
}
