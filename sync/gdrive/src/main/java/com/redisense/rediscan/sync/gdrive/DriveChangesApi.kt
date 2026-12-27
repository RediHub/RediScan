package com.redisense.rediscan.sync.gdrive

import com.redisense.rediscan.core.data.RemoteIndexDao
import com.redisense.rediscan.core.data.RemoteIndexEntity
import com.redisense.rediscan.core.sync.ChangeBatch
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/**
 * SPEC.md §8.2/§10.1 delta cursor. `410` is caught HERE (inside
 * [pollChanges], not left to bubble as a generic error) and re-thrown as
 * `SyncError.CursorDead` — [com.redisense.rediscan.core.sync.SyncErrorAction
 * .RESET_CURSOR] stays caller-owned (the caller discards the stored cursor
 * and calls [initialCursor] again, per SPEC §10.4).
 */
@Singleton
class DriveChangesApi @Inject constructor(
    private val restClient: DriveRestClient,
    private val remoteIndexDao: RemoteIndexDao,
) {
    suspend fun initialCursor(): String {
        val response = restClient.execute { token ->
            Request.Builder().url(DriveApiUrls.CHANGES_START_TOKEN).header("Authorization", "Bearer $token").build()
        }
        return response.use { driveJson.decodeFromString(DriveStartPageToken.serializer(), it.body.string()).startPageToken }
    }

    suspend fun pollChanges(cursor: String): ChangeBatch {
        val dirtyPaths = mutableListOf<String>()
        val parentPathCache = HashMap<String, String?>()
        var pageToken = cursor
        var newStartPageToken: String? = null

        while (true) {
            val url = DriveApiUrls.CHANGES.toHttpUrl().newBuilder()
                .addQueryParameter("pageToken", pageToken)
                .addQueryParameter("pageSize", "1000")
                .addQueryParameter("spaces", "drive")
                .addQueryParameter("restrictToMyDrive", "true")
                .addQueryParameter("fields", "nextPageToken,newStartPageToken,changes(fileId,removed,file(name,parents))")
                .build()

            // A 410 here is mapped by DriveRestClient/mapDriveError to SyncError.CursorDead
            // and propagates uncaught — RESET_CURSOR stays the caller's job (SPEC §10.4).
            val response = restClient.execute { token -> Request.Builder().url(url).header("Authorization", "Bearer $token").build() }
            val page = response.use { driveJson.decodeFromString(DriveChangeList.serializer(), it.body.string()) }

            for (change in page.changes) {
                val path = remoteIndexDao.getByRemoteId(GDRIVE_PROVIDER_ID, change.fileId)?.path
                    ?: resolvePathFromParent(change, parentPathCache)
                path?.let { dirtyPaths += it }
            }

            page.newStartPageToken?.let { newStartPageToken = it }
            pageToken = page.nextPageToken ?: break
        }

        return ChangeBatch(dirtyPaths = dirtyPaths, nextCursor = requireNotNull(newStartPageToken) { "changes.list never returned newStartPageToken" })
    }

    /**
     * Cache-miss fallback for a file this device has never `put()`/listed itself (a peer's
     * upload). If the immediate parent folder isn't in [RemoteIndexDao] yet (e.g. a newly-added
     * peer's `.scandoc/log/<peerId>` folder), walks up to 6 ancestor hops via `files.get`
     * (memoized for this [pollChanges] run) and caches every resolved ancestor in [RemoteIndexDao].
     */
    private suspend fun resolvePathFromParent(change: DriveChange, parentPathCache: MutableMap<String, String?>): String? {
        val name = change.file?.name ?: return null
        val parentId = change.file.parents?.firstOrNull() ?: return null
        val parentPath = resolveFolderPath(parentId, depth = 0, parentPathCache) ?: return null
        val path = "$parentPath/$name"
        remoteIndexDao.upsert(RemoteIndexEntity(GDRIVE_PROVIDER_ID, path, change.fileId, etag = null, size = null, updatedAt = System.currentTimeMillis()))
        return path
    }

    private suspend fun resolveFolderPath(folderId: String, depth: Int, cache: MutableMap<String, String?>): String? {
        if (depth >= 6) return null
        if (cache.containsKey(folderId)) return cache[folderId]
        remoteIndexDao.getByRemoteId(GDRIVE_PROVIDER_ID, folderId)?.path?.let {
            cache[folderId] = it
            return it
        }
        val url = "${DriveApiUrls.FILES}/$folderId".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "id,name,parents")
            .build()
        val meta = try {
            restClient.execute { token -> Request.Builder().url(url).header("Authorization", "Bearer $token").build() }
                .use { driveJson.decodeFromString(DriveFile.serializer(), it.body.string()) }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            cache[folderId] = null
            return null
        }
        val folderName = meta.name ?: run { cache[folderId] = null; return null }
        val grandParentId = meta.parents?.firstOrNull()
        val resolved = if (grandParentId == null) {
            folderName
        } else {
            val grandPath = resolveFolderPath(grandParentId, depth + 1, cache)
            if (grandPath != null) "$grandPath/$folderName" else folderName
        }
        remoteIndexDao.upsert(RemoteIndexEntity(GDRIVE_PROVIDER_ID, resolved, folderId, etag = null, size = null, updatedAt = System.currentTimeMillis()))
        cache[folderId] = resolved
        return resolved
    }
}
