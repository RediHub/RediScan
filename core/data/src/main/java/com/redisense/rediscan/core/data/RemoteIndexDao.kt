package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * SPEC.md §10.1 — the "Drive is not a filesystem" fix: `get(path)` cannot
 * be a per-call `files.list` lookup (slow, rate-limited), so an adapter
 * populates this on write and refreshes it from `pollChanges` deltas.
 * WebDAV adapters use the same table with `remoteId == path` (uniform).
 */
@Dao
interface RemoteIndexDao {
    @Query("SELECT * FROM RemoteIndex WHERE provider = :provider AND path = :path")
    suspend fun getByPath(provider: String, path: String): RemoteIndexEntity?

    // Reverse lookup for pollChanges (Drive's changes.list reports fileId, not path).
    @Query("SELECT * FROM RemoteIndex WHERE provider = :provider AND remoteId = :remoteId LIMIT 1")
    suspend fun getByRemoteId(provider: String, remoteId: String): RemoteIndexEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: RemoteIndexEntity)

    @Query("DELETE FROM RemoteIndex WHERE provider = :provider AND path = :path")
    suspend fun deleteByPath(provider: String, path: String)

    // Path-prefix rewrite for a subtree MOVE — exact case-sensitive prefix match.
    @Query("UPDATE RemoteIndex SET path = :newPrefix || SUBSTR(path, LENGTH(:oldPrefix) + 1) WHERE provider = :provider AND SUBSTR(path, 1, LENGTH(:oldPrefix)) = :oldPrefix")
    suspend fun rewritePathPrefix(provider: String, oldPrefix: String, newPrefix: String)

    @Query("UPDATE RemoteIndex SET path = :newPath WHERE provider = :provider AND path = :oldPath")
    suspend fun rewriteExactPath(provider: String, oldPath: String, newPath: String)

    @Query("UPDATE RemoteIndex SET path = :newPath, remoteId = :newPath WHERE provider = :provider AND path = :oldPath")
    suspend fun rewriteWebDavExactPath(provider: String, oldPath: String, newPath: String)

    @Query("UPDATE RemoteIndex SET path = :newPrefix || SUBSTR(path, LENGTH(:oldPrefix) + 1), remoteId = :newPrefix || SUBSTR(path, LENGTH(:oldPrefix) + 1) WHERE provider = :provider AND SUBSTR(path, 1, LENGTH(:oldPrefix)) = :oldPrefix")
    suspend fun rewriteWebDavPathPrefix(provider: String, oldPrefix: String, newPrefix: String)
}
