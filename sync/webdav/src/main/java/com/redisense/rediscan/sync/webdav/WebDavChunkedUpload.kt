package com.redisense.rediscan.sync.webdav

import com.redisense.rediscan.core.data.UploadSessionDao
import com.redisense.rediscan.core.data.UploadSessionEntity
import com.redisense.rediscan.core.sync.SyncError
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private const val CHUNK_SIZE = 5L * 1024 * 1024 // ponytail: fixed 5MB, no adaptive network-based sizing like Drive's — add if profiling shows it matters

/**
 * Nextcloud chunked upload v2's atomic-commit trick: `MKCOL` a per-upload
 * temp dir, `PUT` sequential numbered chunks into it, then `MOVE` the
 * dir's special `.file` entry to the real target path — the MOVE assembles
 * + commits atomically server-side; a crash before it leaves only an
 * orphan temp dir Nextcloud self-GCs. Session state ([UploadSessionEntity],
 * unchanged schema from Drive's resumable upload — `provider="nextcloud"`,
 * `sessionUri` = uploadId, `offset` = whole chunks already durably PUT)
 * persisted after every successful chunk, same crash-safety guarantee.
 */
@Singleton
class WebDavChunkedUpload @Inject constructor(
    private val restClient: WebDavRestClient,
    private val authRepository: NextcloudAuthRepository,
    private val uploadSessionDao: UploadSessionDao,
) {
    /** [cacheKey] is the `UploadSession`/`RemoteIndex` row key (the RediScanApp-relative path). Returns the server ETag if present. */
    suspend fun upload(cacheKey: String, targetPath: String, src: File, onProgress: (Long, Long) -> Unit): String? {
        val totalSize = src.length()
        val rawExisting = uploadSessionDao.getByPath(NEXTCLOUD_PROVIDER_ID, cacheKey)
        val existing = if (rawExisting != null && rawExisting.totalSize != totalSize) {
            uploadSessionDao.deleteByPath(NEXTCLOUD_PROVIDER_ID, cacheKey)
            null
        } else {
            rawExisting
        }
        val uploadId = existing?.sessionUri ?: UUID.randomUUID().toString()
        var offset = existing?.offset ?: 0L

        if (existing == null) {
            mkcolUploadDir(uploadId)
            uploadSessionDao.upsert(UploadSessionEntity(NEXTCLOUD_PROVIDER_ID, cacheKey, uploadId, totalSize, 0L))
        }

        try {
            RandomAccessFile(src, "r").use { raf ->
                var chunkIndex = (offset / CHUNK_SIZE).toInt()
                while (offset < totalSize) {
                    val thisChunkSize = minOf(CHUNK_SIZE, totalSize - offset).toInt()
                    val buffer = ByteArray(thisChunkSize)
                    raf.seek(offset)
                    raf.readFully(buffer)

                    putChunk(uploadId, chunkIndex, buffer)
                    offset += thisChunkSize
                    chunkIndex++
                    // Persist immediately — same crash-safety guarantee as the session's initial write.
                    uploadSessionDao.upsert(UploadSessionEntity(NEXTCLOUD_PROVIDER_ID, cacheKey, uploadId, totalSize, offset))
                    onProgress(offset, totalSize)
                }
            }
            val etag = moveAssemble(uploadId, targetPath, totalSize)
            uploadSessionDao.deleteByPath(NEXTCLOUD_PROVIDER_ID, cacheKey)
            onProgress(totalSize, totalSize)
            return etag
        } catch (e: SyncError.Gone) {
            // Upload dir expired/was GC'd server-side (session outlived Nextcloud's own
            // temp-upload TTL) — drop the stale session so the NEXT sync starts a fresh MKCOL
            // rather than retrying against a dir that no longer exists.
            uploadSessionDao.deleteByPath(NEXTCLOUD_PROVIDER_ID, cacheKey)
            throw e
        }
    }

    private suspend fun mkcolUploadDir(uploadId: String) {
        restClient.execute { credentials ->
            Request.Builder()
                .url("${credentials.serverUrl}${WebDavPaths.uploadsRoot(credentials.username)}/${WebDavPaths.encodeSegment(uploadId)}")
                .header("Authorization", restClient.basicAuthHeader(credentials))
                .method("MKCOL", null)
                .build()
        }.close()
    }

    private suspend fun putChunk(uploadId: String, chunkIndex: Int, bytes: ByteArray) {
        val chunkName = chunkIndex.toString().padStart(5, '0')
        restClient.execute { credentials ->
            Request.Builder()
                .url("${credentials.serverUrl}${WebDavPaths.uploadsRoot(credentials.username)}/${WebDavPaths.encodeSegment(uploadId)}/$chunkName")
                .header("Authorization", restClient.basicAuthHeader(credentials))
                .put(bytes.toRequestBody(null))
                .build()
        }.close()
    }

    private suspend fun moveAssemble(uploadId: String, targetPath: String, totalSize: Long): String? {
        val response = restClient.execute { credentials ->
            val destination = "${credentials.serverUrl}${WebDavPaths.href(credentials.username, targetPath)}"
            Request.Builder()
                .url("${credentials.serverUrl}${WebDavPaths.uploadsRoot(credentials.username)}/${WebDavPaths.encodeSegment(uploadId)}/.file")
                .header("Authorization", restClient.basicAuthHeader(credentials))
                .header("Destination", destination)
                .header("OC-Total-Length", totalSize.toString())
                .method("MOVE", null)
                .build()
        }
        return response.use { it.header("ETag")?.trim('"') }
    }
}
