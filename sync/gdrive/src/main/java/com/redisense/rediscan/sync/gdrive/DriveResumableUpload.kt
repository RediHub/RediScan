package com.redisense.rediscan.sync.gdrive

import com.redisense.rediscan.core.data.UploadSessionDao
import com.redisense.rediscan.core.data.UploadSessionEntity
import com.redisense.rediscan.core.sync.MAX_ERROR_BODY_BYTES
import com.redisense.rediscan.core.sync.MAX_METADATA_BODY_BYTES
import com.redisense.rediscan.core.sync.SyncError
import com.redisense.rediscan.core.sync.SyncErrorAction
import com.redisense.rediscan.core.sync.action
import com.redisense.rediscan.core.sync.backoffDelayMillis
import com.redisense.rediscan.core.sync.readBoundedUtf8
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody

private val JSON_MEDIA_TYPE = "application/json".toMediaType()
private val MULTIPART_RELATED_TYPE = "multipart/related".toMediaType()
private val OCTET_STREAM_TYPE = "application/octet-stream".toMediaType()
private const val SINGLE_REQUEST_THRESHOLD_BYTES = 5L * 1024 * 1024
private const val MAX_BACKOFF_ATTEMPTS = 6

internal fun isValidDriveSessionUri(sessionUri: String): Boolean {
    val uri = runCatching { java.net.URI(sessionUri) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase() ?: return false
    return host == "googleapis.com" || host.endsWith(".googleapis.com")
}

private sealed interface ProbeResult {
    data class Incomplete(val offset: Long) : ProbeResult
    data class Complete(val fileId: String) : ProbeResult
    data object Invalid : ProbeResult
}

private sealed interface ChunkResult {
    data class Continue(val nextOffset: Long) : ChunkResult
    data class Done(val fileId: String) : ChunkResult
}

/**
 * SPEC.md §10.1's resumable-upload recipe, crash-safe: session URI +
 * offset persisted to Room IMMEDIATELY (before the first chunk PUT), so a
 * process death mid-upload resumes from the real offset instead of
 * restarting a multi-MB transfer from zero.
 *
 * 308 ("Resume Incomplete") is the EXPECTED per-chunk response, not an
 * error — that's why chunk/probe calls don't route through
 * [DriveRestClient.execute] (which treats any non-2xx as [SyncError]) and
 * instead do their own token-fetch + backoff loop, tailored to treat
 * 200/201/308 as non-error outcomes.
 */
@Singleton
class DriveResumableUpload @Inject constructor(
    private val httpClient: OkHttpClient,
    private val authRepository: DriveAuthRepository,
    private val restClient: DriveRestClient,
    private val uploadSessionDao: UploadSessionDao,
    private val networkTransportDetector: NetworkTransportDetector,
) {
    /** [cacheKey] is the `UploadSession`/`RemoteIndex` row key (the full Drive-relative path). Returns the uploaded file's remoteId. */
    suspend fun upload(
        parentId: String,
        name: String,
        cacheKey: String,
        src: File,
        existingRemoteId: String? = null,
        onProgress: (Long, Long) -> Unit,
    ): String {
        val totalSize = src.length()
        if (existingRemoteId != null && totalSize <= SINGLE_REQUEST_THRESHOLD_BYTES) {
            return patchMedia(existingRemoteId, src, totalSize, onProgress)
        }
        if (existingRemoteId == null && totalSize <= SINGLE_REQUEST_THRESHOLD_BYTES) {
            return postMultipart(parentId, name, src, totalSize, onProgress)
        }

        val existing = uploadSessionDao.getByPath(GDRIVE_PROVIDER_ID, cacheKey)
        android.util.Log.d("DriveUpload", "upload($cacheKey): existingSession=${existing != null} persistedOffset=${existing?.offset} totalSize=$totalSize")

        var sessionUri: String
        var offset: Long

        if (existing != null && existing.totalSize == totalSize && isValidDriveSessionUri(existing.sessionUri)) {
            when (val probeResult = probe(existing.sessionUri, existing.totalSize)) {
                is ProbeResult.Complete -> {
                    uploadSessionDao.deleteByPath(GDRIVE_PROVIDER_ID, cacheKey)
                    onProgress(totalSize, totalSize)
                    return probeResult.fileId
                }
                is ProbeResult.Incomplete -> {
                    sessionUri = existing.sessionUri
                    offset = probeResult.offset
                }
                ProbeResult.Invalid -> {
                    uploadSessionDao.deleteByPath(GDRIVE_PROVIDER_ID, cacheKey)
                    sessionUri = if (existingRemoteId != null) {
                        initiateUpdateSession(existingRemoteId, totalSize)
                    } else {
                        initiateSession(parentId, name, totalSize)
                    }
                    uploadSessionDao.upsert(UploadSessionEntity(GDRIVE_PROVIDER_ID, cacheKey, sessionUri, totalSize, 0L))
                    offset = 0L
                }
            }
        } else {
            if (existing != null) {
                uploadSessionDao.deleteByPath(GDRIVE_PROVIDER_ID, cacheKey)
            }
            sessionUri = if (existingRemoteId != null) {
                initiateUpdateSession(existingRemoteId, totalSize)
            } else {
                initiateSession(parentId, name, totalSize)
            }
            uploadSessionDao.upsert(UploadSessionEntity(GDRIVE_PROVIDER_ID, cacheKey, sessionUri, totalSize, 0L))
            offset = 0L
        }

        if (totalSize == 0L) {
            uploadSessionDao.deleteByPath(GDRIVE_PROVIDER_ID, cacheKey)
            onProgress(0L, 0L)
            return existingRemoteId ?: postMultipart(parentId, name, src, 0L, onProgress)
        }

        val chunkSize = chunkSizeBytes(networkTransportDetector.current())
        RandomAccessFile(src, "r").use { raf ->
            while (offset < totalSize) {
                val thisChunkSize = minOf(chunkSize, totalSize - offset).toInt()
                val buffer = ByteArray(thisChunkSize)
                raf.seek(offset)
                raf.readFully(buffer)

                val result = try {
                    putChunkWithRetry(sessionUri, offset, totalSize, buffer)
                } catch (e: SyncError.Gone) {
                    uploadSessionDao.deleteByPath(GDRIVE_PROVIDER_ID, cacheKey)
                    throw e
                }
                when (result) {
                    is ChunkResult.Done -> {
                        uploadSessionDao.deleteByPath(GDRIVE_PROVIDER_ID, cacheKey)
                        onProgress(totalSize, totalSize)
                        return result.fileId
                    }
                    is ChunkResult.Continue -> {
                        offset = result.nextOffset
                        // Persist immediately — same crash-safety guarantee as the session's initial write.
                        uploadSessionDao.upsert(UploadSessionEntity(GDRIVE_PROVIDER_ID, cacheKey, sessionUri, totalSize, offset))
                        onProgress(offset, totalSize)
                        android.util.Log.d("DriveUpload", "chunk committed, offset now $offset / $totalSize")
                    }
                }
            }
        }
        error("resumable upload loop exited without a Done result — unreachable given offset < totalSize invariant")
    }

    private suspend fun postMultipart(parentId: String, name: String, src: File, totalSize: Long, onProgress: (Long, Long) -> Unit): String {
        val metaJson = driveJson.encodeToString(
            DriveCreateFileRequest.serializer(),
            DriveCreateFileRequest(name = name, parents = listOf(parentId)),
        )
        val body = MultipartBody.Builder()
            .setType(MULTIPART_RELATED_TYPE)
            .addPart(metaJson.toRequestBody(JSON_MEDIA_TYPE))
            .addPart(src.asRequestBody(OCTET_STREAM_TYPE))
            .build()
        val url = DriveApiUrls.UPLOAD_FILES.toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", "id")
            .build()
        val response = restClient.execute { token ->
            Request.Builder().url(url).header("Authorization", "Bearer $token").post(body).build()
        }
        val fileId = response.use {
            requireNotNull(driveJson.decodeFromString(DriveFile.serializer(), readBoundedUtf8(it.body.byteStream(), MAX_METADATA_BODY_BYTES)).id)
        }
        onProgress(totalSize, totalSize)
        return fileId
    }

    private suspend fun patchMedia(remoteId: String, src: File, totalSize: Long, onProgress: (Long, Long) -> Unit): String {
        val url = "${DriveApiUrls.UPLOAD_FILES}/$remoteId".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "media")
            .addQueryParameter("fields", "id")
            .build()
        val body = src.asRequestBody(OCTET_STREAM_TYPE)
        val response = restClient.execute { token ->
            Request.Builder().url(url).header("Authorization", "Bearer $token").patch(body).build()
        }
        val fileId = response.use {
            requireNotNull(driveJson.decodeFromString(DriveFile.serializer(), readBoundedUtf8(it.body.byteStream(), MAX_METADATA_BODY_BYTES)).id)
        }
        onProgress(totalSize, totalSize)
        return fileId
    }

    private suspend fun initiateUpdateSession(remoteId: String, totalSize: Long): String {
        val url = "${DriveApiUrls.UPLOAD_FILES}/$remoteId".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "resumable")
            .build()
        val response = restClient.execute { token ->
            Request.Builder().url(url).header("Authorization", "Bearer $token")
                .header("X-Upload-Content-Length", totalSize.toString())
                .patch(ByteArray(0).toRequestBody(JSON_MEDIA_TYPE))
                .build()
        }
        return response.use { r ->
            val location = requireNotNull(r.header("Location")) { "Drive resumable update response had no Location header" }
            require(isValidDriveSessionUri(location)) { "Invalid Drive resumable session URI host" }
            location
        }
    }

    private suspend fun initiateSession(parentId: String, name: String, totalSize: Long): String {
        val requestBody = driveJson.encodeToString(
            DriveCreateFileRequest.serializer(),
            DriveCreateFileRequest(name = name, parents = listOf(parentId)),
        ).toRequestBody(JSON_MEDIA_TYPE)
        val url = DriveApiUrls.UPLOAD_FILES.toHttpUrl().newBuilder().addQueryParameter("uploadType", "resumable").build()
        val response = restClient.execute { token ->
            Request.Builder().url(url).header("Authorization", "Bearer $token")
                .header("X-Upload-Content-Length", totalSize.toString())
                .post(requestBody).build()
        }
        return response.use { r ->
            val location = requireNotNull(r.header("Location")) { "Drive resumable session response had no Location header" }
            require(isValidDriveSessionUri(location)) { "Invalid Drive resumable session URI host" }
            location
        }
    }

    private suspend fun probe(sessionUri: String, totalSize: Long): ProbeResult {
        val token = authRepository.ensureAuthorized()
        val request = Request.Builder().url(sessionUri)
            .header("Authorization", "Bearer $token")
            .header("Content-Range", "bytes */$totalSize")
            .put(ByteArray(0).toRequestBody(null))
            .build()
        val response = withContext(Dispatchers.IO) { httpClient.newCall(request).execute() }
        return response.use {
            when (it.code) {
                200, 201 -> ProbeResult.Complete(
                    requireNotNull(driveJson.decodeFromString(DriveFile.serializer(), readBoundedUtf8(it.body.byteStream(), MAX_METADATA_BODY_BYTES)).id),
                )
                // No Range header on the probe response means zero bytes received so far.
                308 -> ProbeResult.Incomplete(nextOffsetFromRangeHeader(it.header("Range")) ?: 0L)
                else -> ProbeResult.Invalid
            }
        }
    }

    private suspend fun putChunkWithRetry(sessionUri: String, offset: Long, totalSize: Long, chunk: ByteArray): ChunkResult {
        var attempt = 0
        while (true) {
            val token = authRepository.ensureAuthorized()
            val request = Request.Builder().url(sessionUri)
                .header("Authorization", "Bearer $token")
                .header("Content-Range", "bytes $offset-${offset + chunk.size - 1}/$totalSize")
                .put(chunk.toRequestBody(null))
                .build()
            val response = try {
                withContext(Dispatchers.IO) { httpClient.newCall(request).execute() }
            } catch (e: IOException) {
                if (attempt < MAX_BACKOFF_ATTEMPTS) {
                    delay(backoffDelayMillis(attempt++, retryAfterMillis = null))
                    continue
                }
                throw SyncError.Transient(e)
            }
            when (response.code) {
                // Missing Range header on a 308 is unusual but not impossible —
                // conservatively assume the whole chunk was accepted rather than
                // resetting to 0 (which would re-send already-received bytes).
                308 -> return response.use { ChunkResult.Continue(nextOffsetFromRangeHeader(it.header("Range")) ?: (offset + chunk.size)) }
                200, 201 -> return response.use {
                    ChunkResult.Done(requireNotNull(driveJson.decodeFromString(DriveFile.serializer(), readBoundedUtf8(it.body.byteStream(), MAX_METADATA_BODY_BYTES)).id))
                }
                else -> {
                    val (retryAfterMillis, body) = response.use { r ->
                        r.header("Retry-After")?.toLongOrNull()?.times(1000) to
                            readBoundedUtf8(r.body.byteStream(), MAX_ERROR_BODY_BYTES, truncateOnOverflow = true)
                    }
                    val error = mapDriveError(response.code, parseDriveErrorReason(body))
                    if (error.action == SyncErrorAction.BACKOFF_RETRY && attempt < MAX_BACKOFF_ATTEMPTS) {
                        delay(backoffDelayMillis(attempt++, retryAfterMillis))
                    } else {
                        throw error
                    }
                }
            }
        }
    }

    /** Drive's `Range: bytes=0-262143` header -> the offset of the next unsent byte, or null if the header is absent/unparseable. */
    private fun nextOffsetFromRangeHeader(range: String?): Long? =
        range?.substringAfter('-')?.toLongOrNull()?.plus(1)
}
