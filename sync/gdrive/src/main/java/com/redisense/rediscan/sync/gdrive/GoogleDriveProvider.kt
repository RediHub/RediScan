package com.redisense.rediscan.sync.gdrive

import android.util.Log
import com.redisense.rediscan.core.data.RemoteIndexDao
import com.redisense.rediscan.core.data.RemoteIndexEntity
import com.redisense.rediscan.core.sync.AccountInfo
import com.redisense.rediscan.core.sync.ChangeBatch
import com.redisense.rediscan.core.sync.DeviceInfo
import com.redisense.rediscan.core.sync.MAX_METADATA_BODY_BYTES
import com.redisense.rediscan.core.sync.MAX_SEGMENT_BODY_BYTES
import com.redisense.rediscan.core.sync.Quota
import com.redisense.rediscan.core.sync.RootRefs
import com.redisense.rediscan.core.sync.SegmentRef
import com.redisense.rediscan.core.sync.SyncError
import com.redisense.rediscan.core.sync.SyncProvider
import com.redisense.rediscan.core.sync.isImmutableContentAddressedPath
import com.redisense.rediscan.core.sync.shouldSkipUploadFromIndex
import com.redisense.rediscan.core.sync.readBoundedUtf8
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val JSON_MEDIA_TYPE = "application/json".toMediaType()

/** Fixed subtree SPEC.md §3 requires under the root — created once by [ensureLayout], cached after. */
private val FIXED_SUBFOLDERS = listOf(".scandoc", ".scandoc/log", ".scandoc/devices", ".scandoc/checkpoint", ".scandoc/thumbs", ".scandoc/ocr", ".scandoc/signatures")
private const val ROOT_FOLDER_NAME = "RediScanApp"
private const val LOG_FOLDER = ".scandoc/log"
private const val DEVICES_FOLDER = ".scandoc/devices"
private const val CHECKPOINT_FOLDER = ".scandoc/checkpoint"

/**
 * SPEC.md §10.1. `drive.file` scope means this app only ever sees files it
 * created — no folder picker, [ensureLayout] just resolves-or-creates a
 * fixed `RediScanApp` root by name (SPEC §11's "existing install detected"
 * flow: a second device finds the same folder by name).
 *
 * All [SyncProvider] paths are relative to that root; [fullPath] is the
 * [RemoteIndexDao] cache key ("RediScanApp/<path>") — the only place a
 * Drive file id ever gets attached to a path, per §10.1's "Drive is not a
 * filesystem" trap.
 */
@Singleton
class GoogleDriveProvider @Inject constructor(
    private val restClient: DriveRestClient,
    private val folderResolver: DriveFolderResolver,
    private val resumableUpload: DriveResumableUpload,
    private val changesApi: DriveChangesApi,
    private val remoteIndexDao: RemoteIndexDao,
) : SyncProvider {
    override val id: String = GDRIVE_PROVIDER_ID

    override suspend fun ensureLayout(): RootRefs {
        resolveFolderId("")
        for (sub in FIXED_SUBFOLDERS) resolveFolderId(sub)
        return RootRefs(rootPath = ROOT_FOLDER_NAME)
    }

    override suspend fun exists(path: String): Boolean =
        remoteIndexDao.getByPath(GDRIVE_PROVIDER_ID, fullPath(path)) != null

    override suspend fun put(path: String, src: File, onProgress: (Long, Long) -> Unit) {
        val cacheKey = fullPath(path)
        val existingEntry = remoteIndexDao.getByPath(GDRIVE_PROVIDER_ID, cacheKey)
        val expectedSize = src.length()
        if (existingEntry != null && shouldSkipUploadFromIndex(path, expectedSize, existingEntry.size)) {
            onProgress(expectedSize, expectedSize)
            return
        }
        val parentId = resolveFolderId(ancestorPath(path))
        val existingRemoteId = existingEntry?.remoteId
        val remoteId = if (existingRemoteId != null) {
            try {
                resumableUpload.upload(parentId, leafName(path), cacheKey, src, existingRemoteId = existingRemoteId, onProgress = onProgress)
            } catch (e: SyncError.Gone) {
                remoteIndexDao.deleteByPath(GDRIVE_PROVIDER_ID, cacheKey)
                resumableUpload.upload(parentId, leafName(path), cacheKey, src, existingRemoteId = null, onProgress = onProgress)
            }
        } else {
            resumableUpload.upload(parentId, leafName(path), cacheKey, src, existingRemoteId = null, onProgress = onProgress)
        }
        remoteIndexDao.upsert(RemoteIndexEntity(GDRIVE_PROVIDER_ID, cacheKey, remoteId, etag = null, size = expectedSize, updatedAt = System.currentTimeMillis()))
    }

    /**
     * Cache-miss fallback (a peer's blob this device never `put()`/listed
     * itself) is strictly READ-ONLY — [resolveFolderIdExisting] +
     * [DriveFolderResolver.resolveExisting] never create anything. Reusing
     * the creating [resolveFolderId] here would silently create phantom
     * Drive folders whenever the local path guess is stale (e.g. a peer
     * renamed a folder this device hasn't pulled yet).
     */
    override suspend fun get(path: String, dst: File) {
        val full = fullPath(path)
        val cached = remoteIndexDao.getByPath(GDRIVE_PROVIDER_ID, full)
        val cachedRemoteId = cached?.remoteId
        if (cachedRemoteId != null) {
            try {
                downloadTo(cachedRemoteId, dst)
                return
            } catch (_: SyncError.Gone) {
                remoteIndexDao.deleteByPath(GDRIVE_PROVIDER_ID, full)
            }
        }
        val parentId = resolveFolderIdExisting(ancestorPath(path)) ?: throw SyncError.Gone()
        val remoteId = folderResolver.resolveExisting(parentId, leafName(path), full) ?: throw SyncError.Gone()
        downloadTo(remoteId, dst)
    }

    /**
     * Cache-miss fallback, same shape as [get]'s — a file this device only ever learned about via
     * a peer's synced op (never `put()`/`listFiles()`'d itself, so [remoteIndexDao] has no entry
     * for it) used to just `return` here with nothing sent to Drive: the local purge went ahead,
     * [PendingRemoteDeleteDao]'s row got cleared as "handled" regardless, and the file sat
     * orphaned (not even trashed) in Drive forever, with no retry ever attempted again. Resolving
     * by walking the folder tree + querying by name — [DriveFolderResolver.resolveExisting], never
     * the creating [resolveFolderId]/[DriveFolderResolver.resolveOrCreate] — finds it the same way
     * a peer-authored blob fetch already does.
     */
    override suspend fun delete(path: String) {
        val fullPath = fullPath(path)
        val cached = remoteIndexDao.getByPath(GDRIVE_PROVIDER_ID, fullPath)
        val remoteId = cached?.remoteId ?: run {
            val parentId = resolveFolderIdExisting(ancestorPath(path)) ?: run {
                Log.w("GoogleDriveProvider", "delete: no cache, and ancestor $path unresolvable — treating as already gone")
                return
            }
            folderResolver.resolveExisting(parentId, leafName(path), fullPath) ?: run {
                Log.w("GoogleDriveProvider", "delete: no cache, ancestor resolved, but $path not found by name — treating as already gone")
                return
            }
        }
        folderResolver.setTrashed(remoteId, trashed = true)
        remoteIndexDao.deleteByPath(GDRIVE_PROVIDER_ID, fullPath)
        Log.d("GoogleDriveProvider", "delete: trashed $path (fileId=$remoteId)")
    }

    /**
     * SPEC.md §8.3's Trash, reflected onto Drive — see [SyncProvider.trash]. Same cache-miss
     * fallback as [delete]/[get], and the same single-object-id model: [path] may name a document
     * or folder directory, and Drive's `trashed` property propagates to everything under that id
     * without a per-child call, exactly like [move]'s parent-by-id reparent already relies on.
     *
     * Unlike [delete], the [RemoteIndexDao] entry is KEPT — the object still exists, just hidden,
     * and its cached id is the only thing that makes the untrash half cheap (and reliable: a
     * name lookup would otherwise have to fall back to a trashed-inclusive query, see
     * [DriveFolderResolver.resolveExisting]). Missing entirely is a silent no-op, not an error:
     * a soft-delete of content this device never uploaded (or a peer already trashed) is normal.
     */
    override suspend fun trash(path: String, trashed: Boolean) {
        val fullPath = fullPath(path)
        val cached = remoteIndexDao.getByPath(GDRIVE_PROVIDER_ID, fullPath)
        val cachedRemoteId = cached?.remoteId
        if (cachedRemoteId != null) {
            try {
                folderResolver.setTrashed(cachedRemoteId, trashed)
                Log.d("GoogleDriveProvider", "trash($trashed): applied to $path (fileId=$cachedRemoteId)")
                return
            } catch (_: SyncError.Gone) {
                remoteIndexDao.deleteByPath(GDRIVE_PROVIDER_ID, fullPath)
            }
        }
        val parentId = resolveFolderIdExisting(ancestorPath(path)) ?: run {
            Log.w("GoogleDriveProvider", "trash($trashed): no cache, and ancestor $path unresolvable — no-op")
            return
        }
        val remoteId = folderResolver.resolveExisting(parentId, leafName(path), fullPath) ?: run {
            Log.w("GoogleDriveProvider", "trash($trashed): no cache, ancestor resolved, but $path not found by name — no-op")
            return
        }
        folderResolver.setTrashed(remoteId, trashed)
        Log.d("GoogleDriveProvider", "trash($trashed): applied to $path (fileId=$remoteId)")
    }

    /**
     * Cache-miss fallback, same shape as [get]/[delete]'s — needed here for a reason those don't
     * have: [OpLogApplier][com.redisense.rediscan.core.data.OpLogApplier] queues this move on
     * EVERY device that applies the rename, including the peer that only pulled it (never
     * uploaded anything under [from] itself). By the time that peer's own queued move runs, the
     * originating device has usually already moved it — nothing left under [from] anywhere is a
     * legitimate, silent no-op (already correct), not an error.
     */
    override suspend fun move(from: String, to: String) {
        val fromFull = fullPath(from)
        val toFull = fullPath(to)
        val oldParentId = resolveFolderId(ancestorPath(from))
        val newParentId = resolveFolderId(ancestorPath(to))
        val body = driveJson.encodeToString(DriveRenameRequest.serializer(), DriveRenameRequest(name = leafName(to))).toRequestBody(JSON_MEDIA_TYPE)
        suspend fun patchMove(remoteId: String) {
            val url = "${DriveApiUrls.FILES}/$remoteId".toHttpUrl().newBuilder()
                .addQueryParameter("addParents", newParentId)
                .addQueryParameter("removeParents", oldParentId)
                .build()
            restClient.execute { token -> Request.Builder().url(url).header("Authorization", "Bearer $token").patch(body).build() }.close()
        }

        val cached = remoteIndexDao.getByPath(GDRIVE_PROVIDER_ID, fromFull)
        val cachedRemoteId = cached?.remoteId
        var entry = cached
        if (cachedRemoteId != null) {
            try {
                patchMove(cachedRemoteId)
            } catch (_: SyncError.Gone) {
                remoteIndexDao.deleteByPath(GDRIVE_PROVIDER_ID, fromFull)
                entry = null
            }
        }
        if (entry?.remoteId == null) {
            val parentId = resolveFolderIdExisting(ancestorPath(from)) ?: return
            val remoteId = folderResolver.resolveExisting(parentId, leafName(from), fromFull) ?: return
            entry = RemoteIndexEntity(GDRIVE_PROVIDER_ID, fromFull, remoteId, etag = null, size = null, updatedAt = System.currentTimeMillis())
            patchMove(remoteId)
        }
        remoteIndexDao.deleteByPath(GDRIVE_PROVIDER_ID, fromFull)
        remoteIndexDao.upsert(entry.copy(path = toFull))
        remoteIndexDao.rewritePathPrefix(GDRIVE_PROVIDER_ID, "$fromFull/", "$toFull/")
    }

    override suspend fun putSegment(deviceId: String, seq: Long, jsonl: ByteArray) =
        putBytes(DrivePaths.segmentPath(deviceId, seq), jsonl)

    override suspend fun listSegments(deviceId: String, afterSeq: Long): List<SegmentRef> {
        // ponytail: resolving the peer's log folder can lazily create it if this is the
        // first time we've ever looked (harmless — self-heals once that peer writes for real).
        val parentId = resolveFolderId("$LOG_FOLDER/$deviceId")
        return listFiles(parentId).mapNotNull { file ->
            val name = file.name ?: return@mapNotNull null
            val seq = name.removeSuffix(".jsonl").toLongOrNull() ?: return@mapNotNull null
            if (seq <= afterSeq) return@mapNotNull null
            val path = DrivePaths.segmentPath(deviceId, seq)
            remoteIndexDao.upsert(RemoteIndexEntity(GDRIVE_PROVIDER_ID, fullPath(path), file.id, etag = null, size = null, updatedAt = System.currentTimeMillis()))
            SegmentRef(deviceId, seq, path)
        }
    }

    override suspend fun getSegment(ref: SegmentRef): ByteArray {
        val full = fullPath(ref.path)
        val cachedRemoteId = remoteIndexDao.getByPath(GDRIVE_PROVIDER_ID, full)?.remoteId
        val remoteId = cachedRemoteId ?: run {
            val parentId = resolveFolderIdExisting(ancestorPath(ref.path)) ?: throw SyncError.Gone()
            folderResolver.resolveExisting(parentId, leafName(ref.path), full) ?: throw SyncError.Gone()
        }
        return downloadSegmentById(remoteId)
    }

    private suspend fun downloadSegmentById(remoteId: String): ByteArray {
        val url = "${DriveApiUrls.FILES}/$remoteId".toHttpUrl().newBuilder().addQueryParameter("alt", "media").build()
        val response = restClient.execute { token -> Request.Builder().url(url).header("Authorization", "Bearer $token").build() }
        return response.use { com.redisense.rediscan.core.sync.readBoundedBytes(it.body.byteStream(), MAX_SEGMENT_BODY_BYTES) }
    }

    override suspend fun listPeers(): List<String> {
        val parentId = resolveFolderId(LOG_FOLDER)
        return listFiles(parentId, foldersOnly = true).mapNotNull { it.name }
    }

    override suspend fun listCheckpoints(): List<String> {
        val parentId = resolveFolderId(CHECKPOINT_FOLDER)
        val now = System.currentTimeMillis()
        return listFiles(parentId).mapNotNull { file ->
            val name = file.name ?: return@mapNotNull null
            remoteIndexDao.upsert(
                RemoteIndexEntity(
                    GDRIVE_PROVIDER_ID,
                    fullPath("$CHECKPOINT_FOLDER/$name"),
                    file.id,
                    etag = null,
                    size = null,
                    updatedAt = now,
                ),
            )
            name
        }
    }

    override suspend fun putDeviceInfo(deviceId: String, json: ByteArray) =
        putBytes(DrivePaths.deviceInfoPath(deviceId), json)

    override suspend fun deleteDeviceInfo(deviceId: String) =
        delete(DrivePaths.deviceInfoPath(deviceId))

    /**
     * Confirmed live (SyncEngine breadcrumb logging): with ~100 device-info files accumulated
     * in `.scandoc/devices/` (this app's own heavy multi-device test history), a sequential
     * one-file-at-a-time fetch here took ~2 minutes on its own — every sync's fixed overhead,
     * BEFORE the actual push/pull work even starts — easily read as "sync doesn't complete" by
     * anyone not waiting that long. Same shape n scales with real device count over time too,
     * not just test data. Fetched concurrently instead — same `async`/`awaitAll` pattern already
     * used for MlKitTextRecognizer's two parallel recognizer passes.
     */
    override suspend fun listDevices(): List<DeviceInfo> = coroutineScope {
        val parentId = resolveFolderId(DEVICES_FOLDER)
        val sem = Semaphore(8)
        val now = System.currentTimeMillis()
        listFiles(parentId)
            .filter { it.id != null && it.name?.endsWith(".json") == true }
            .distinctBy { it.name }
            .map { file ->
                val name = file.name!!
                val deviceId = name.removeSuffix(".json")
                val fileId = file.id!!
                async {
                    sem.withPermit {
                        try {
                            remoteIndexDao.upsert(
                                RemoteIndexEntity(
                                    GDRIVE_PROVIDER_ID,
                                    fullPath(DrivePaths.deviceInfoPath(deviceId)),
                                    fileId,
                                    etag = null,
                                    size = null,
                                    updatedAt = now,
                                ),
                            )
                            DeviceInfo(deviceId, downloadSegmentById(fileId))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w("GoogleDriveProvider", "listDevices: skipping $name ($fileId): ${e.message}")
                            null
                        }
                    }
                }
            }
            .awaitAll()
            .filterNotNull()
    }

    override suspend fun initialCursor(): String = changesApi.initialCursor()

    // changesApi's dirty paths come straight off RemoteIndexDao.path, which is always keyed by
    // fullPath() (root-prefixed) — every other SyncProvider path (SegmentRef.path from
    // listSegments, thumb/blob/checkpoint paths) is root-RELATIVE per this class's own kdoc.
    // Without stripping here, a path this device only ever learned about via a peer's change
    // (never resolved locally before) round-trips through get()'s fullPath() a second time,
    // walks a nonexistent "RediScanApp/RediScanApp/..." folder chain, and fails with
    // SyncError.Gone — permanently, since every retry hits the exact same double-prefixed
    // lookup. Confirmed live: cross-device pulls of a peer's op-log segments 404'd this way on
    // every manual sync, while same-account bootstrap (which builds root-relative refs itself)
    // never hit it.
    override suspend fun pollChanges(cursor: String): ChangeBatch =
        changesApi.pollChanges(cursor).let { batch -> batch.copy(dirtyPaths = batch.dirtyPaths.map { it.removePrefix("$ROOT_FOLDER_NAME/") }) }

    override suspend fun quota(): Quota? {
        val about = fetchAbout()
        val used = about.storageQuota?.usage?.toLongOrNull() ?: return null
        return Quota(usedBytes = used, totalBytes = about.storageQuota.limit?.toLongOrNull())
    }

    /** Drive's About "user" field is the authenticated user's own Drive identity — available with the existing `drive.file` scope, no extra OAuth consent needed. */
    override suspend fun accountInfo(): AccountInfo? {
        val user = fetchAbout().user ?: return null
        return AccountInfo(displayName = user.displayName, email = user.emailAddress)
    }

    private suspend fun fetchAbout(): DriveAbout {
        val url = DriveApiUrls.ABOUT.toHttpUrl().newBuilder().addQueryParameter("fields", "storageQuota,user").build()
        return restClient.execute { token -> Request.Builder().url(url).header("Authorization", "Bearer $token").build() }
            .use { driveJson.decodeFromString(DriveAbout.serializer(), readBoundedUtf8(it.body.byteStream(), MAX_METADATA_BODY_BYTES)) }
    }

    override suspend fun serverTime(): Long? {
        val url = DriveApiUrls.ABOUT.toHttpUrl().newBuilder().addQueryParameter("fields", "user").build()
        val response = restClient.execute { token -> Request.Builder().url(url).header("Authorization", "Bearer $token").build() }
        return response.use { it.headers.getDate("Date")?.time }
    }

    private suspend fun putBytes(path: String, bytes: ByteArray) {
        var tmp: File? = null
        try {
            tmp = withContext(Dispatchers.IO) { File.createTempFile("put-", ".bin").apply { writeBytes(bytes) } }
            put(path, tmp) { _, _ -> }
        } finally {
            tmp?.let { f -> withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { f.delete() } }
        }
    }

    private suspend fun downloadTo(remoteId: String, dst: File) {
        val url = "${DriveApiUrls.FILES}/$remoteId".toHttpUrl().newBuilder().addQueryParameter("alt", "media").build()
        val response = restClient.execute { token -> Request.Builder().url(url).header("Authorization", "Bearer $token").build() }
        response.use { r -> dst.outputStream().use { out -> r.body.byteStream().copyTo(out) } }
    }

    private suspend fun listFiles(parentId: String, foldersOnly: Boolean = false): List<DriveFile> {
        var query = "'$parentId' in parents and trashed=false"
        if (foldersOnly) query += " and mimeType='$FOLDER_MIME_TYPE'"
        val out = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val urlBuilder = DriveApiUrls.FILES.toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("pageSize", "1000")
                .addQueryParameter("fields", "nextPageToken,files(id,name)")
            if (pageToken != null) urlBuilder.addQueryParameter("pageToken", pageToken)
            val url = urlBuilder.build()
            val page = restClient.execute { token -> Request.Builder().url(url).header("Authorization", "Bearer $token").build() }
                .use { driveJson.decodeFromString(DriveFileList.serializer(), readBoundedUtf8(it.body.byteStream(), MAX_METADATA_BODY_BYTES)) }
            out += page.files
            pageToken = page.nextPageToken
        } while (pageToken != null)
        return out
    }

    /** Walks `RediScanApp/<relativePath>` segment by segment, resolving-or-creating each folder. */
    private suspend fun resolveFolderId(relativePath: String): String {
        var parentId = "root"
        var accumulated = ""
        for (segment in listOf(ROOT_FOLDER_NAME) + DrivePaths.splitSegments(relativePath)) {
            accumulated = if (accumulated.isEmpty()) segment else "$accumulated/$segment"
            parentId = folderResolver.resolveOrCreate(parentId, segment, accumulated)
        }
        return parentId
    }

    /** Read-only sibling of [resolveFolderId] — returns null (never creates) the moment any segment is missing. */
    private suspend fun resolveFolderIdExisting(relativePath: String): String? {
        var parentId = "root"
        var accumulated = ""
        for (segment in listOf(ROOT_FOLDER_NAME) + DrivePaths.splitSegments(relativePath)) {
            accumulated = if (accumulated.isEmpty()) segment else "$accumulated/$segment"
            parentId = folderResolver.resolveExisting(parentId, segment, accumulated) ?: return null
        }
        return parentId
    }

    private fun fullPath(path: String): String = "$ROOT_FOLDER_NAME/$path"
    private fun ancestorPath(path: String): String = DrivePaths.splitSegments(path).dropLast(1).joinToString("/")
    private fun leafName(path: String): String = DrivePaths.splitSegments(path).last()
}
