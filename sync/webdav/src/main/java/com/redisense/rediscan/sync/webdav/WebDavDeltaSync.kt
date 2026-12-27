package com.redisense.rediscan.sync.webdav

import com.redisense.rediscan.core.data.RemoteIndexDao
import com.redisense.rediscan.core.sync.ChangeBatch
import com.redisense.rediscan.core.sync.MAX_METADATA_BODY_BYTES
import com.redisense.rediscan.core.sync.SyncError
import com.redisense.rediscan.core.sync.readBoundedUtf8
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val XML_MEDIA_TYPE = "application/xml".toMediaType()

/**
 * SPEC.md §10.2 delta cursor: `REPORT sync-collection` first (RFC 6578) —
 * falls back to `PROPFIND Depth:1` on the fixed `.scandoc` subtree this
 * app owns if the server rejects sync-collection entirely (never crawls
 * the whole Nextcloud). Once in fallback mode, the returned cursor stays
 * fallback-tagged so later polls don't keep re-probing REPORT support.
 * `{DAV:}valid-sync-token` (mapped to [SyncError.CursorDead] by
 * [mapWebDavError]) stays caller-owned per SPEC §10.4 — RESET_CURSOR is
 * NOT the same thing as "REPORT unsupported."
 */
@Singleton
class WebDavDeltaSync @Inject constructor(
    private val restClient: WebDavRestClient,
    private val remoteIndexDao: RemoteIndexDao,
) {
    suspend fun initialCursor(): String =
        syncCollectionReport(syncToken = null)?.syncToken ?: fallbackCursor()

    suspend fun pollChanges(cursor: String): ChangeBatch {
        if (cursor.startsWith(FALLBACK_CURSOR_PREFIX)) return pollViaPropfindFallback()

        val result = syncCollectionReport(syncToken = cursor) ?: return pollViaPropfindFallback()
        val dirtyPaths = result.entries.mapNotNull { hrefToRelativePathSafe(it.href) }
        return ChangeBatch(dirtyPaths = dirtyPaths, nextCursor = result.syncToken ?: fallbackCursor())
    }

    /** Null return means "server doesn't support sync-collection at all" — distinct from [SyncError.CursorDead], which propagates uncaught. */
    private suspend fun syncCollectionReport(syncToken: String?): WebDavXml.SyncCollectionResult? {
        val body = WebDavXml.buildSyncCollectionRequestBody(syncToken).toRequestBody(XML_MEDIA_TYPE)
        val response = try {
            restClient.execute { credentials ->
                Request.Builder()
                    .url("${credentials.serverUrl}${WebDavPaths.href(credentials.username, WEBDAV_ROOT_FOLDER_NAME)}")
                    .header("Authorization", restClient.basicAuthHeader(credentials))
                    .header("Depth", "0")
                    .method("REPORT", body)
                    .build()
            }
        } catch (e: SyncError.CursorDead) {
            throw e
        } catch (e: SyncError) {
            return null
        }
        return response.use { WebDavXml.parseMultistatus(readBoundedUtf8(it.body.byteStream(), MAX_METADATA_BODY_BYTES)) }
    }

    /**
     * ponytail: scans only the directories this device itself writes
     * (`.scandoc/log`, `.scandoc/devices`) — doesn't discover a peer's
     * document/page folders created purely via op replay. Degraded-but-safe
     * last resort for servers that reject REPORT entirely, not full parity
     * with sync-collection; add broader scanning if a real server needs it.
     */
    private suspend fun pollViaPropfindFallback(): ChangeBatch {
        val dirty = mutableListOf<String>()
        for (dir in FALLBACK_SCAN_DIRS) {
            val response = restClient.execute { credentials ->
                Request.Builder()
                    .url("${credentials.serverUrl}${WebDavPaths.href(credentials.username, "$WEBDAV_ROOT_FOLDER_NAME/$dir")}")
                    .header("Authorization", restClient.basicAuthHeader(credentials))
                    .header("Depth", "1")
                    .method("PROPFIND", WebDavXml.buildPropfindGetetagBody().toRequestBody(XML_MEDIA_TYPE))
                    .build()
            }
            val result = response.use { WebDavXml.parseMultistatus(readBoundedUtf8(it.body.byteStream(), MAX_METADATA_BODY_BYTES)) }
            for (entry in result.entries) {
                val relativePath = hrefToRelativePathSafe(entry.href) ?: continue
                val cached = remoteIndexDao.getByPath(NEXTCLOUD_PROVIDER_ID, "$WEBDAV_ROOT_FOLDER_NAME/$relativePath")
                if (cached?.etag != entry.etag) dirty += relativePath
            }
        }
        return ChangeBatch(dirtyPaths = dirty, nextCursor = fallbackCursor())
    }

    private fun fallbackCursor(): String = FALLBACK_CURSOR_PREFIX + System.currentTimeMillis()

    private companion object {
        const val FALLBACK_CURSOR_PREFIX = "propfind:"
        val FALLBACK_SCAN_DIRS = listOf(".scandoc/log", ".scandoc/devices")
    }
}

internal fun hrefToRelativePathSafe(href: String): String? {
    val marker = "/$WEBDAV_ROOT_FOLDER_NAME/"
    val idx = href.indexOf(marker)
    if (idx == -1) return null
    val decoded = percentDecodeRfc3986(href.substring(idx + marker.length)) ?: return null
    val segments = decoded.split('/').filter { it.isNotEmpty() }
    if (segments.any { it == "." || it == ".." || it.contains('\\') || it.any(Char::isISOControl) }) return null
    return segments.joinToString("/")
}

/** RFC 3986 percent-decoder that preserves literal `+` and rejects malformed `%` sequences. */
internal fun percentDecodeRfc3986(raw: String): String? {
    val out = ByteArrayOutputStream(raw.length)
    var i = 0
    while (i < raw.length) {
        val ch = raw[i]
        if (ch == '%') {
            if (i + 2 >= raw.length) return null
            val hi = raw[i + 1].digitToIntOrNull(16) ?: return null
            val lo = raw[i + 2].digitToIntOrNull(16) ?: return null
            out.write((hi shl 4) or lo)
            i += 3
        } else {
            out.write(ch.toString().toByteArray(Charsets.UTF_8))
            i++
        }
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}
