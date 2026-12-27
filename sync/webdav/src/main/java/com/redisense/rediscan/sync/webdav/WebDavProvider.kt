package com.redisense.rediscan.sync.webdav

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
import com.redisense.rediscan.core.sync.shouldSkipUploadFromIndex
import com.redisense.rediscan.core.sync.readBoundedBytes
import com.redisense.rediscan.core.sync.readBoundedUtf8
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody

private val XML_MEDIA_TYPE = "application/xml".toMediaType()
private val FIXED_SUBFOLDERS = listOf(".scandoc", ".scandoc/log", ".scandoc/devices", ".scandoc/checkpoint", ".scandoc/thumbs", ".scandoc/ocr", ".scandoc/signatures")
private const val SINGLE_PUT_THRESHOLD_BYTES = 5L * 1024 * 1024
private const val LOG_FOLDER = ".scandoc/log"
private const val DEVICES_FOLDER = ".scandoc/devices"
private const val CHECKPOINT_FOLDER = ".scandoc/checkpoint"

/**
 * SPEC.md §10.2. WebDAV has real paths — per SPEC's own text ("the WebDAV
 * adapter uses the same table with `remoteId == path`. Uniform"), there is
 * no Drive-style folder-id-walking/duplicate-name resolution here.
 * `exists/get/delete/move` operate directly on the real path; the one real
 * WebDAV constraint this still has to satisfy is that `PUT`/`MOVE` need
 * their parent collection to already exist — [ensureAncestorDirs] is a
 * plain idempotent `MKCOL` walk for that, not folder-id resolution.
 */
@Singleton
class WebDavProvider @Inject constructor(
    private val restClient: WebDavRestClient,
    private val chunkedUpload: WebDavChunkedUpload,
    private val deltaSync: WebDavDeltaSync,
    private val remoteIndexDao: RemoteIndexDao,
) : SyncProvider {
    override val id: String = NEXTCLOUD_PROVIDER_ID
    private val verifiedDirs = ConcurrentHashMap.newKeySet<String>()

    override suspend fun ensureLayout(): RootRefs {
        mkcol(WEBDAV_ROOT_FOLDER_NAME)
        for (sub in FIXED_SUBFOLDERS) mkcol("$WEBDAV_ROOT_FOLDER_NAME/$sub")
        return RootRefs(rootPath = WEBDAV_ROOT_FOLDER_NAME)
    }

    override suspend fun exists(path: String): Boolean = try {
        propfindDepth0(path)
        true
    } catch (e: SyncError.Gone) {
        false
    }

    override suspend fun put(path: String, src: File, onProgress: (Long, Long) -> Unit) {
        val target = fullPath(path)
        val totalSize = src.length()
        val existingEntry = remoteIndexDao.getByPath(NEXTCLOUD_PROVIDER_ID, target)
        if (existingEntry != null && shouldSkipUploadFromIndex(path, totalSize, existingEntry.size)) {
            onProgress(totalSize, totalSize)
            return
        }
        val headerEtag = try {
            ensureAncestorDirs(path)
            if (totalSize <= SINGLE_PUT_THRESHOLD_BYTES) {
                directPut(target, src, totalSize, onProgress)
            } else {
                chunkedUpload.upload(cacheKey = target, targetPath = target, src = src, onProgress = onProgress)
            }
        } catch (e: SyncError.Gone) {
            verifiedDirs.clear()
            throw e
        } catch (e: SyncError.Conflict) {
            verifiedDirs.clear()
            throw e
        }
        val etag = headerEtag ?: try {
            WebDavXml.parseMultistatus(propfindDepth0(path)).entries.firstOrNull()?.etag
        } catch (e: SyncError.Gone) {
            null
        }
        remoteIndexDao.upsert(RemoteIndexEntity(NEXTCLOUD_PROVIDER_ID, target, remoteId = target, etag = etag, size = totalSize, updatedAt = System.currentTimeMillis()))
    }

    private suspend fun directPut(target: String, src: File, totalSize: Long, onProgress: (Long, Long) -> Unit): String? {
        val response = restClient.execute { credentials ->
            Request.Builder()
                .url("${credentials.serverUrl}${WebDavPaths.href(credentials.username, target)}")
                .header("Authorization", restClient.basicAuthHeader(credentials))
                .put(src.asRequestBody(null))
                .build()
        }
        val etag = response.use { it.header("ETag")?.trim('"') }
        onProgress(totalSize, totalSize)
        return etag
    }

    override suspend fun get(path: String, dst: File) {
        val response = restClient.execute { credentials ->
            Request.Builder()
                .url("${credentials.serverUrl}${WebDavPaths.href(credentials.username, fullPath(path))}")
                .header("Authorization", restClient.basicAuthHeader(credentials))
                .get()
                .build()
        }
        response.use { r -> withContext(Dispatchers.IO) { dst.outputStream().use { out -> r.body.byteStream().copyTo(out) } } }
    }

    override suspend fun delete(path: String) {
        try {
            restClient.execute { credentials ->
                Request.Builder()
                    .url("${credentials.serverUrl}${WebDavPaths.href(credentials.username, fullPath(path))}")
                    .header("Authorization", restClient.basicAuthHeader(credentials))
                    .delete()
                    .build()
            }.close()
        } catch (_: SyncError.Gone) {
            // Already deleted remotely (404) — clean no-op.
        }
        remoteIndexDao.deleteByPath(NEXTCLOUD_PROVIDER_ID, fullPath(path))
    }

    override suspend fun move(from: String, to: String) {
        val fromFull = fullPath(from)
        val toFull = fullPath(to)
        try {
            ensureAncestorDirs(to)
            restClient.execute { credentials ->
                val destination = "${credentials.serverUrl}${WebDavPaths.href(credentials.username, toFull)}"
                Request.Builder()
                    .url("${credentials.serverUrl}${WebDavPaths.href(credentials.username, fromFull)}")
                    .header("Authorization", restClient.basicAuthHeader(credentials))
                    .header("Destination", destination)
                    .header("Overwrite", "F")
                    .method("MOVE", null)
                    .build()
            }.close()
        } catch (_: SyncError.Gone) {
            verifiedDirs.clear()
            // Source is gone (404): treat as completed no-op (matching GoogleDriveProvider.move).
        } catch (e: SyncError.Conflict) {
            verifiedDirs.clear()
            // Destination already exists (412 Precondition Failed): treat as already moved.
            if (!exists(to)) throw e
        }
        val cached = remoteIndexDao.getByPath(NEXTCLOUD_PROVIDER_ID, fromFull)
        remoteIndexDao.deleteByPath(NEXTCLOUD_PROVIDER_ID, fromFull)
        remoteIndexDao.upsert((cached ?: RemoteIndexEntity(NEXTCLOUD_PROVIDER_ID, toFull, toFull, null, null, System.currentTimeMillis())).copy(path = toFull, remoteId = toFull))
        remoteIndexDao.rewritePathPrefix(NEXTCLOUD_PROVIDER_ID, "$fromFull/", "$toFull/")
    }

    override suspend fun putSegment(deviceId: String, seq: Long, jsonl: ByteArray) =
        putBytes(segmentPath(deviceId, seq), jsonl)

    override suspend fun listSegments(deviceId: String, afterSeq: Long): List<SegmentRef> {
        requireSafeRemoteToken("deviceId", deviceId)
        return listDirectory("$LOG_FOLDER/$deviceId").mapNotNull { entry ->
            if (entry.isCollection) return@mapNotNull null
            val name = entry.href.substringAfterLast('/')
            val seq = name.removeSuffix(".jsonl").toLongOrNull() ?: return@mapNotNull null
            if (seq <= afterSeq || seq < 0) return@mapNotNull null
            val path = segmentPath(deviceId, seq)
            remoteIndexDao.upsert(RemoteIndexEntity(NEXTCLOUD_PROVIDER_ID, fullPath(path), fullPath(path), entry.etag, null, System.currentTimeMillis()))
            SegmentRef(deviceId, seq, path)
        }
    }

    override suspend fun getSegment(ref: SegmentRef): ByteArray {
        val response = restClient.execute { credentials ->
            Request.Builder()
                .url("${credentials.serverUrl}${WebDavPaths.href(credentials.username, fullPath(ref.path))}")
                .header("Authorization", restClient.basicAuthHeader(credentials))
                .get()
                .build()
        }
        return response.use { readBoundedBytes(it.body.byteStream(), MAX_SEGMENT_BODY_BYTES) }
    }

    override suspend fun listPeers(): List<String> =
        listDirectory(LOG_FOLDER)
            .filter { it.isCollection }
            .map { it.href.trimEnd('/').substringAfterLast('/') }
            .filter(::isSafeRemoteToken)

    override suspend fun listCheckpoints(): List<String> =
        listDirectory(CHECKPOINT_FOLDER)
            .filter { !it.isCollection }
            .map { it.href.substringAfterLast('/') }
            .filter(::isSafeRemoteToken)

    override suspend fun putDeviceInfo(deviceId: String, json: ByteArray) =
        putBytes(deviceInfoPath(deviceId), json)

    override suspend fun deleteDeviceInfo(deviceId: String) {
        try {
            delete(deviceInfoPath(deviceId))
        } catch (_: SyncError.Gone) {
            // Missing device-info file is already removed.
        }
    }

    override suspend fun listDevices(): List<DeviceInfo> = coroutineScope {
        val sem = Semaphore(6)
        listDirectory(DEVICES_FOLDER).mapNotNull { entry ->
            if (entry.isCollection) return@mapNotNull null
            entry.href.substringAfterLast('/').removeSuffix(".json").takeIf(::isSafeRemoteToken)
        }.map { deviceId ->
            async {
                sem.withPermit {
                    DeviceInfo(deviceId, getSegment(SegmentRef(deviceId, 0, deviceInfoPath(deviceId))))
                }
            }
        }.awaitAll()
    }

    override suspend fun initialCursor(): String = deltaSync.initialCursor()

    override suspend fun pollChanges(cursor: String): ChangeBatch = deltaSync.pollChanges(cursor)

    override suspend fun quota(): Quota? {
        val response = restClient.execute { credentials ->
            Request.Builder()
                .url("${credentials.serverUrl}${WebDavPaths.filesRoot(credentials.username)}")
                .header("Authorization", restClient.basicAuthHeader(credentials))
                .header("Depth", "0")
                .method("PROPFIND", quotaPropfindBody().toRequestBody(XML_MEDIA_TYPE))
                .build()
        }
        val body = response.use { readBoundedUtf8(it.body.byteStream(), MAX_METADATA_BODY_BYTES) }
        val used = Regex("""<d:quota-used-bytes>(\d+)</d:quota-used-bytes>""").find(body)?.groupValues?.get(1)?.toLongOrNull() ?: return null
        val available = Regex("""<d:quota-available-bytes>(-?\d+)</d:quota-available-bytes>""").find(body)?.groupValues?.get(1)?.toLongOrNull()
        return Quota(usedBytes = used, totalBytes = available?.takeIf { it >= 0 }?.plus(used))
    }

    /** WebDAV/Nextcloud has no email concept — the login username is the identity to show. */
    override suspend fun accountInfo(): AccountInfo? =
        restClient.credentials()?.let { AccountInfo(displayName = it.username, email = null) }

    override suspend fun serverTime(): Long? {
        val response = restClient.execute { credentials ->
            Request.Builder()
                .url("${credentials.serverUrl}${WebDavPaths.filesRoot(credentials.username)}")
                .header("Authorization", restClient.basicAuthHeader(credentials))
                .header("Depth", "0")
                .method("PROPFIND", WebDavXml.buildPropfindGetetagBody().toRequestBody(XML_MEDIA_TYPE))
                .build()
        }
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

    /** Idempotent MKCOL walk — every existing-segment MKCOL returns 405/409 (treated as success), never resolves/creates a "duplicate". */
    private suspend fun ensureAncestorDirs(path: String) {
        val segments = WebDavPaths.splitSegments(path).dropLast(1)
        var accumulated = WEBDAV_ROOT_FOLDER_NAME
        for (segment in segments) {
            accumulated = "$accumulated/$segment"
            mkcol(accumulated)
        }
    }

    private suspend fun mkcol(fullRelativePath: String) {
        val creds = restClient.credentials()
        val cacheKey = creds?.let { "${it.serverUrl}|${it.username}|$fullRelativePath" }
        if (cacheKey != null && cacheKey in verifiedDirs) return
        try {
            restClient.execute { credentials ->
                Request.Builder()
                    .url("${credentials.serverUrl}${WebDavPaths.href(credentials.username, fullRelativePath)}")
                    .header("Authorization", restClient.basicAuthHeader(credentials))
                    .method("MKCOL", null)
                    .build()
            }.close()
            if (cacheKey != null) verifiedDirs.add(cacheKey)
        } catch (e: SyncError.Conflict) {
            // already exists — MKCOL on an existing collection is a 405/409, treated as success.
            if (cacheKey != null) verifiedDirs.add(cacheKey)
        }
    }

    private suspend fun propfindDepth0(path: String): String {
        val response = restClient.execute { credentials ->
            Request.Builder()
                .url("${credentials.serverUrl}${WebDavPaths.href(credentials.username, fullPath(path))}")
                .header("Authorization", restClient.basicAuthHeader(credentials))
                .header("Depth", "0")
                .method("PROPFIND", WebDavXml.buildPropfindGetetagBody().toRequestBody(XML_MEDIA_TYPE))
                .build()
        }
        return response.use { readBoundedUtf8(it.body.byteStream(), MAX_METADATA_BODY_BYTES) }
    }

    private suspend fun listDirectory(relativePath: String): List<WebDavXml.MultistatusEntry> {
        val response = try {
            restClient.execute { credentials ->
                Request.Builder()
                    .url("${credentials.serverUrl}${WebDavPaths.href(credentials.username, "$WEBDAV_ROOT_FOLDER_NAME/$relativePath")}")
                    .header("Authorization", restClient.basicAuthHeader(credentials))
                    .header("Depth", "1")
                    .method("PROPFIND", WebDavXml.buildPropfindGetetagBody().toRequestBody(XML_MEDIA_TYPE))
                    .build()
            }
        } catch (e: SyncError.Gone) {
            return emptyList() // directory not created yet — lazily "empty," self-heals once a real write MKCOLs it
        }
        val result = response.use { WebDavXml.parseMultistatus(readBoundedUtf8(it.body.byteStream(), MAX_METADATA_BODY_BYTES)) }
        // First entry is always the directory itself (Depth:1 includes self) — drop it.
        return result.entries.drop(1)
    }

    private fun isSafeRemoteToken(value: String): Boolean =
        value.isNotBlank() && value != "." && value != ".." && SAFE_REMOTE_TOKEN.matches(value)

    private fun requireSafeRemoteToken(label: String, value: String) {
        require(isSafeRemoteToken(value)) { "Invalid $label: '$value'" }
    }

    private fun segmentPath(deviceId: String, seq: Long): String {
        requireSafeRemoteToken("deviceId", deviceId)
        require(seq >= 0) { "Invalid segment seq: $seq" }
        return ".scandoc/log/$deviceId/${seq.toString().padStart(6, '0')}.jsonl"
    }
    private fun deviceInfoPath(deviceId: String): String {
        requireSafeRemoteToken("deviceId", deviceId)
        return ".scandoc/devices/$deviceId.json"
    }
    private fun fullPath(path: String): String = "$WEBDAV_ROOT_FOLDER_NAME/$path"

    private companion object {
        val SAFE_REMOTE_TOKEN = Regex("^[A-Za-z0-9._-]+$")
    }
    private fun quotaPropfindBody(): String =
        """
        <?xml version="1.0" encoding="utf-8" ?>
        <d:propfind xmlns:d="DAV:">
          <d:prop>
            <d:quota-used-bytes/>
            <d:quota-available-bytes/>
          </d:prop>
        </d:propfind>
        """.trimIndent()
}
