package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.SkipQueryVerification

/** Plain result row — `PageFts` isn't a Room `@Entity` (Room has no `@Fts5`, only `@Fts3`/`@Fts4`; the table is raw-SQL-created, see DatabaseModule). */
data class PageFtsHit(val pageId: String, val docId: String, val snippet: String)

/**
 * Every query here touches the raw-SQL-created `PageFts` FTS5 table, which
 * Room's compile-time query verifier doesn't know about (it isn't an
 * `@Entity`) — `@SkipQueryVerification` on each one, not a codegen bug.
 */
@Dao
interface PageFtsDao {
    @SkipQueryVerification
    @Query("INSERT INTO PageFts(pageId, docId, text) VALUES (:pageId, :docId, :text)")
    suspend fun insertRow(pageId: String, docId: String, text: String)

    // FTS5 virtual tables do not support PRIMARY KEY / UNIQUE constraints, so
    // INSERT OR REPLACE would append duplicate rows on re-OCR. Always delete first.
    suspend fun upsert(pageId: String, docId: String, text: String) {
        delete(pageId)
        insertRow(pageId, docId, text)
    }

    @SkipQueryVerification
    @Query("DELETE FROM PageFts WHERE pageId = :pageId")
    suspend fun delete(pageId: String)

    @SkipQueryVerification
    @Query(
        """
        SELECT pageId, docId, snippet(PageFts, 2, '**', '**', '…', 24) AS snippet
        FROM PageFts
        WHERE PageFts MATCH :query
        ORDER BY bm25(PageFts)
        """,
    )
    suspend fun search(query: String): List<PageFtsHit>

    // Self-heals a page whose OCR already completed (ocrHash set, sidecar on disk) but whose
    // PageFts row never landed — e.g. every page recognized/pulled before PageFts itself existed
    // (see DatabaseModule's PageFtsCallback kdoc). pagesMissingOcr() wouldn't catch these: it
    // filters on ocrHash being NULL, and these pages already have one.
    @SkipQueryVerification
    @Query("SELECT * FROM Page WHERE ocrHash IS NOT NULL AND deleted = 0 AND id NOT IN (SELECT pageId FROM PageFts)")
    suspend fun pagesMissingFtsIndex(): List<PageEntity>
}
