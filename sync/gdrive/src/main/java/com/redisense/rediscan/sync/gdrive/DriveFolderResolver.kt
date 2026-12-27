package com.redisense.rediscan.sync.gdrive

import com.redisense.rediscan.core.data.RemoteIndexDao
import com.redisense.rediscan.core.data.RemoteIndexEntity
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val JSON_MEDIA_TYPE = "application/json".toMediaType()

/**
 * SPEC.md §10.1's "Drive is not a filesystem" trap — Drive allows duplicate
 * names in the same folder, so `get(path)` can't be a live lookup
 * ([RemoteIndexDao] is the fix, populated here and trusted on cache hit).
 */
@Singleton
class DriveFolderResolver @Inject constructor(
    private val restClient: DriveRestClient,
    private val remoteIndexDao: RemoteIndexDao,
) {
    private val pathLocks = ConcurrentHashMap<String, Mutex>()

    /** [fullPath] is the RemoteIndex cache key; [parentId] is the Drive parent's remoteId ("root" for the top level); [name] is this segment's own name. */
    suspend fun resolveOrCreate(parentId: String, name: String, fullPath: String): String {
        val lock = pathLocks.computeIfAbsent(fullPath) { Mutex() }
        return lock.withLock {
            remoteIndexDao.getByPath(GDRIVE_PROVIDER_ID, fullPath)?.remoteId?.let { return@withLock it }

            val files = queryByNameUnderParent(parentId, name)
            val remoteId = when {
                files.isEmpty() -> createFolder(parentId, name)
                files.size == 1 -> requireNotNull(files.single().id)
                else -> resolveDuplicates(files) // the TRAP — same name, same parent, legal on Drive
            }
            remoteIndexDao.upsert(RemoteIndexEntity(GDRIVE_PROVIDER_ID, fullPath, remoteId, etag = null, size = null, updatedAt = System.currentTimeMillis()))
            remoteId
        }
    }

    /**
     * Strictly read-only sibling of [resolveOrCreate] — returns null instead
     * of creating when nothing is found. Used by [GoogleDriveProvider.get]'s
     * cache-miss fallback: reusing the creating [resolveOrCreate] there would
     * silently create phantom Drive folders for a stale local path guess
     * (e.g. a peer renamed a folder this device hasn't pulled yet).
     */
    suspend fun resolveExisting(parentId: String, name: String, fullPath: String): String? {
        remoteIndexDao.getByPath(GDRIVE_PROVIDER_ID, fullPath)?.remoteId?.let { return it }
        // Trashed objects included as a LAST resort only. Soft-delete now trashes the remote
        // counterpart immediately (SyncProvider.trash), and a peer that has never cached this
        // object's Drive id would otherwise be unable to see it at all: not to untrash it on
        // restore, and not to fetch its bytes for a page sitting in Trash that the user is about
        // to restore or export. Strictly a fallback — a live object always wins, so this can never
        // resurrect a trashed duplicate over the real one.
        val files = queryByNameUnderParent(parentId, name).ifEmpty { queryByNameUnderParent(parentId, name, includeTrashed = true) }
        if (files.isEmpty()) return null
        // Same oldest-wins/trash-losers policy as resolveOrCreate — a read-only lookup
        // finding duplicates is still the SPEC §10.1 trap, not a different situation.
        val remoteId = if (files.size == 1) requireNotNull(files.single().id) else resolveDuplicates(files)
        remoteIndexDao.upsert(RemoteIndexEntity(GDRIVE_PROVIDER_ID, fullPath, remoteId, etag = null, size = null, updatedAt = System.currentTimeMillis()))
        return remoteId
    }

    private suspend fun queryByNameUnderParent(parentId: String, name: String, includeTrashed: Boolean = false): List<DriveFile> {
        val query = "name='${DrivePaths.escapeQueryValue(name)}' and '$parentId' in parents" +
            if (includeTrashed) "" else " and trashed=false"
        val listUrl = DriveApiUrls.FILES.toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("fields", "files(id,createdTime)")
            .build()
        return restClient.execute { token ->
            Request.Builder().url(listUrl).header("Authorization", "Bearer $token").build()
        }.use { driveJson.decodeFromString(DriveFileList.serializer(), it.body.string()) }.files
    }

    private suspend fun createFolder(parentId: String, name: String): String {
        val requestBody = driveJson.encodeToString(
            DriveCreateFileRequest.serializer(),
            DriveCreateFileRequest(name = name, mimeType = FOLDER_MIME_TYPE, parents = listOf(parentId)),
        ).toRequestBody(JSON_MEDIA_TYPE)
        val fileUrl = DriveApiUrls.FILES.toHttpUrl().newBuilder().addQueryParameter("fields", "id").build()
        return restClient.execute { token ->
            Request.Builder().url(fileUrl).header("Authorization", "Bearer $token").post(requestBody).build()
        }.use { requireNotNull(driveJson.decodeFromString(DriveFile.serializer(), it.body.string()).id) }
    }

    /** Sort by createdTime ascending, keep the oldest (deterministic on every device), trash the rest — content is identical, filenames embed the hash. */
    private suspend fun resolveDuplicates(files: List<DriveFile>): String {
        val sorted = files.sortedBy { it.createdTime.orEmpty() }
        val survivor = requireNotNull(sorted.first().id)
        for (loser in sorted.drop(1)) {
            loser.id?.let { setTrashed(it, trashed = true) }
        }
        return survivor
    }

    /** Also called directly by [GoogleDriveProvider.delete] (purge, one-way) and `trash` (soft-delete/restore, both ways) — trashing isn't dedup-specific. */
    internal suspend fun setTrashed(fileId: String, trashed: Boolean) {
        val requestBody = driveJson.encodeToString(DriveTrashRequest.serializer(), DriveTrashRequest(trashed = trashed)).toRequestBody(JSON_MEDIA_TYPE)
        val url = "${DriveApiUrls.FILES}/$fileId".toHttpUrl()
        restClient.execute { token ->
            Request.Builder().url(url).header("Authorization", "Bearer $token").patch(requestBody).build()
        }.close()
    }
}
