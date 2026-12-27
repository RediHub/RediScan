package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.storage.buildOcrSidecarFileName
import com.redisense.rediscan.core.storage.buildPageFileName
import com.redisense.rediscan.core.storage.buildSignatureFileName
import com.redisense.rediscan.core.sync.SyncError
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * On-demand full-blob fetch for a peer's page (SPEC's "page opened" / "doc
 * exported" trigger) — resolves the currently-connected provider via
 * [ActiveSyncProviderResolver] rather than a hardcoded Drive dependency.
 * `get()`'s cache-miss fallback is strictly read-only on every adapter, so a
 * stale local path guess just fails cleanly here rather than corrupting anything.
 */
@Singleton
class BlobFetcher @Inject constructor(
    private val activeSyncProviderResolver: ActiveSyncProviderResolver,
    private val repository: ScanLibraryRepository,
) {
    suspend fun fetchIfNeeded(page: PageEntity): ByteArray? {
        if (page.blobHash.isBlank()) return null
        repository.readPageBytesOrNull(page)?.let { return it }
        val provider = activeSyncProviderResolver.current() ?: return null
        val docPath = repository.resolveDocumentRemoteRelativePath(page.docId) ?: return null
        val path = "$docPath/${buildPageFileName(page.rank, page.id, page.blobHash, page.storageFormat)}"
        val tmp = File.createTempFile("fetch-", ".${page.storageFormat.extension}")
        return try {
            provider.get(path, tmp)
            val bytes = tmp.readBytes()
            repository.writeFetchedPageBytes(page, bytes)
            bytes
        } catch (e: SyncError) {
            null
        } finally {
            tmp.delete()
        }
    }

    suspend fun fetchOcrSidecarIfNeeded(page: PageEntity): ByteArray? {
        repository.readOcrSidecarBytesOrNull(page)?.let { return it }
        val hash = page.ocrHash?.takeIf { it.isNotBlank() } ?: return null
        val provider = activeSyncProviderResolver.current() ?: return null
        val tmp = File.createTempFile("fetch-ocr-", ".json")
        return try {
            provider.get(".scandoc/ocr/${buildOcrSidecarFileName(hash)}", tmp)
            val bytes = tmp.readBytes()
            repository.writeFetchedOcrSidecar(page, bytes)
            bytes
        } catch (e: SyncError) {
            null
        } finally {
            tmp.delete()
        }
    }

    /**
     * Self-heal for [ScanLibraryRepository.pagesMissingFtsIndex] — a page whose OCR already
     * completed (ocrHash set) but whose search index row never landed. Tries the already-on-disk
     * sidecar first (the common case: a page fetched before `PageFts` itself existed, see
     * `DatabaseModule.PageFtsCallback`'s kdoc); falls back to fetching the sidecar fresh from the
     * connected provider for a page whose sidecar was never pulled down at all (best-effort, same
     * shape as [fetchIfNeeded] — a miss here just retries again next launch). Called unconditionally
     * on every app start (see `RediScanApp`), cheap once caught up since the query returns empty.
     */
    suspend fun reindexMissingOcrText() {
        for (page in repository.pagesMissingFtsIndex()) {
            repository.readOcrSidecarBytesOrNull(page)?.let { repository.indexOcrText(page, it); continue }
            val provider = activeSyncProviderResolver.current() ?: continue
            val hash = page.ocrHash?.takeIf { it.isNotBlank() } ?: continue
            val tmp = File.createTempFile("fetch-ocr-", ".json")
            try {
                provider.get(".scandoc/ocr/${buildOcrSidecarFileName(hash)}", tmp)
                repository.writeFetchedOcrSidecar(page, tmp.readBytes()) // writes file + indexes FTS
            } catch (e: SyncError) {
                // best-effort — retried again next launch
            } finally {
                tmp.delete()
            }
        }
    }

    /** Sibling of [fetchIfNeeded] for a signature asset — flat `.scandoc/signatures/` path, no per-document folder to resolve. */
    suspend fun fetchSignatureIfNeeded(signature: SignatureEntity): ByteArray? {
        if (signature.blobHash.isBlank()) return null
        repository.resolveSignatureBytesOrNull(signature)?.let { return it }
        val provider = activeSyncProviderResolver.current() ?: return null
        val path = ".scandoc/signatures/${buildSignatureFileName(signature.id, signature.blobHash)}"
        val tmp = File.createTempFile("fetch-sig-", ".png")
        return try {
            provider.get(path, tmp)
            val bytes = tmp.readBytes()
            repository.writeFetchedSignatureBytes(signature, bytes)
            bytes
        } catch (e: SyncError) {
            null
        } finally {
            tmp.delete()
        }
    }
}
