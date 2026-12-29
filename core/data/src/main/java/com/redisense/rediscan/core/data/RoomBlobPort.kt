package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.sync.BlobPort
import com.redisense.rediscan.core.sync.OcrFetchTarget
import com.redisense.rediscan.core.sync.PendingBlob
import com.redisense.rediscan.core.sync.PendingOcrSidecar
import com.redisense.rediscan.core.sync.PendingRemoteDelete
import com.redisense.rediscan.core.sync.PendingRemoteMove
import com.redisense.rediscan.core.sync.PendingRemoteTrash
import com.redisense.rediscan.core.sync.PendingSignatureBlob
import com.redisense.rediscan.core.sync.ThumbFetchTarget
import dagger.Lazy
import javax.inject.Inject

class RoomBlobPort @Inject constructor(
    private val pageDao: PageDao,
    private val signatureDao: SignatureDao,
    private val repository: ScanLibraryRepository,
    private val pendingRemoteDeleteDao: PendingRemoteDeleteDao,
    private val pendingRemoteMoveDao: PendingRemoteMoveDao,
    private val pendingRemoteTrashDao: PendingRemoteTrashDao,
    private val pageOcrQueue: Lazy<PageOcrQueue>,
) : BlobPort {
    override suspend fun loadPendingBlobs(): List<PendingBlob> =
        pageDao.pendingBlobs()
            .filter { it.blobHash.isNotBlank() }
            .map { PendingBlob(it.id, it.docId, it.rank, it.blobHash, it.storageFormat) }

    override suspend fun blobBytes(pageId: String): ByteArray? =
        pageDao.getById(pageId)?.let { repository.readPageBytesOrNull(it) }

    override suspend fun thumbBytes(pageId: String): ByteArray? =
        pageDao.getById(pageId)?.let { repository.readThumbBytesOrNull(it) }

    override suspend fun markBlobUploaded(pageId: String, expectedBlobHash: String) =
        pageDao.markBlobUploaded(pageId, expectedBlobHash)

    override suspend fun needsThumbFetch(pageId: String): ThumbFetchTarget? {
        val page = pageDao.getById(pageId)?.takeIf { !it.deleted && it.blobHash.isNotBlank() } ?: return null
        if (!repository.isDocumentLive(page.docId)) return null
        return if (repository.resolveThumbUri(page) == null) ThumbFetchTarget(page.blobHash) else null
    }

    override suspend fun recordFetchedThumb(pageId: String, bytes: ByteArray) {
        val page = pageDao.getById(pageId) ?: return
        repository.writeFetchedThumb(page, bytes)
        // Thumb file writes never touch Room, so observeFolderContents' Flow (Page-table-driven)
        // has nothing to invalidate on — without this, the UI keeps showing the stale
        // pre-fetch (null) thumbnail Uri until some UNRELATED Room write happens to
        // incidentally re-trigger it. Re-upserting the unchanged row forces Room's own
        // invalidation tracker to fire, so the UI re-resolves and picks up the new file.
        pageDao.upsert(page)
    }

    // sizeBytes == 0 is the existing "no local bytes yet" signal (see buildPageEntity's own
    // comment) — a page materialized purely from a peer's op, never committed locally here.
    override suspend fun needsBlobFetch(pageId: String): PendingBlob? {
        val page = pageDao.getById(pageId)?.takeIf { !it.deleted && it.sizeBytes == 0L && it.blobHash.isNotBlank() } ?: return null
        if (!repository.isDocumentLive(page.docId)) return null
        val localSize = repository.localPageFileSizeOrZero(page)
        if (localSize > 0L) {
            pageDao.upsert(page.copy(sizeBytes = localSize))
            return null
        }
        return PendingBlob(page.id, page.docId, page.rank, page.blobHash, page.storageFormat)
    }

    override suspend fun recordFetchedBlob(pageId: String, bytes: ByteArray) {
        val page = pageDao.getById(pageId) ?: return
        // writeFetchedPageBytes sets real sizeBytes/blobUploaded values, a genuine Room write —
        // unlike the thumb case, no extra touch needed for Flow invalidation to fire.
        repository.writeFetchedPageBytes(page, bytes)
    }

    override suspend fun loadMissingPageIds(): List<String> {
        val liveDocIds = repository.liveDocumentIds()
        val thumbNames = repository.listThumbFileNames()
        val ocrNames = repository.listOcrFileNames()
        return pageDao.getAllRaw()
            .filter { !it.deleted && it.docId in liveDocIds }
            .filter { page ->
                isPageMissingLocalArtifacts(
                    page = page,
                    hasThumb = { p -> com.redisense.rediscan.core.storage.buildThumbFileName(p.id, p.blobHash) in thumbNames },
                    hasOcrSidecar = { p ->
                        val h = p.ocrHash
                        !h.isNullOrBlank() && com.redisense.rediscan.core.storage.buildOcrSidecarFileName(h) in ocrNames
                    },
                )
            }
            .map { it.id }
    }

    override suspend fun loadPendingOcrSidecars(): List<PendingOcrSidecar> =
        pageDao.pendingOcrSidecars().mapNotNull { page ->
            page.ocrHash?.takeIf { it.isNotBlank() }?.let { PendingOcrSidecar(page.id, it) }
        }

    override suspend fun ocrSidecarBytes(pageId: String): ByteArray? =
        pageDao.getById(pageId)?.let { repository.readOcrSidecarBytesOrNull(it) }

    override suspend fun markOcrSidecarUploaded(pageId: String, expectedOcrHash: String) =
        pageDao.markOcrSidecarUploaded(pageId, expectedOcrHash)

    // ocrHash != null but no local sidecar file yet — a peer's page whose op we've pulled but
    // whose sidecar we haven't fetched. Mirrors needsThumbFetch's "resolve the local file,
    // null means fetch" pattern.
    override suspend fun needsOcrSidecarFetch(pageId: String): OcrFetchTarget? {
        val page = pageDao.getById(pageId)?.takeIf { !it.deleted } ?: return null
        if (!repository.isDocumentLive(page.docId)) return null
        val hash = page.ocrHash?.takeIf { it.isNotBlank() } ?: return null
        return if (repository.readOcrSidecarBytesOrNull(page) == null) OcrFetchTarget(hash) else null
    }

    override suspend fun recordFetchedOcrSidecar(pageId: String, bytes: ByteArray) {
        val page = pageDao.getById(pageId) ?: return
        repository.writeFetchedOcrSidecar(page, bytes)
    }

    override suspend fun clearMissingOcrHash(pageId: String) {
        pageDao.clearOcrHash(pageId)
        val page = pageDao.getById(pageId)
        if (page != null && !page.deleted && page.sizeBytes > 0) {
            pageOcrQueue.get().enqueue(pageId)
        }
    }

    override suspend fun loadPendingSignatureBlobs(): List<PendingSignatureBlob> =
        signatureDao.pendingBlobs()
            .filter { it.blobHash.isNotBlank() }
            .map { PendingSignatureBlob(it.id, it.blobHash) }

    override suspend fun signatureBlobBytes(signatureId: String): ByteArray? =
        signatureDao.getById(signatureId)?.let { repository.resolveSignatureBytesOrNull(it) }

    override suspend fun markSignatureBlobUploaded(signatureId: String, expectedBlobHash: String) =
        signatureDao.markBlobUploaded(signatureId, expectedBlobHash)

    override suspend fun signaturesNeedingBlobFetch(): List<PendingSignatureBlob> =
        signatureDao.allNonDeleted()
            .filter { it.blobHash.isNotBlank() && repository.resolveSignatureBytesOrNull(it) == null }
            .map { PendingSignatureBlob(it.id, it.blobHash) }

    override suspend fun recordFetchedSignatureBlob(signatureId: String, bytes: ByteArray) {
        val signature = signatureDao.getById(signatureId) ?: return
        repository.writeFetchedSignatureBytes(signature, bytes)
        signatureDao.upsert(signature.copy(blobUploaded = true)) // force Flow invalidation without clearing blobUploaded
    }

    override suspend fun loadPendingRemoteDeletes(): List<PendingRemoteDelete> =
        pendingRemoteDeleteDao.getAll().map { PendingRemoteDelete(it.path, it.createdAt) }

    override suspend fun clearRemoteDelete(path: String, createdAt: Long) =
        pendingRemoteDeleteDao.deleteByPath(path, createdAt)

    override suspend fun loadPendingRemoteMoves(): List<PendingRemoteMove> =
        pendingRemoteMoveDao.getAll().map { PendingRemoteMove(it.fromPath, it.toPath, it.createdAt) }

    override suspend fun clearRemoteMove(fromPath: String, createdAt: Long) =
        pendingRemoteMoveDao.deleteByFromPath(fromPath, createdAt)

    override suspend fun loadPendingRemoteTrash(): List<PendingRemoteTrash> =
        pendingRemoteTrashDao.getAll().map { PendingRemoteTrash(it.path, it.trashed, it.createdAt) }

    override suspend fun clearRemoteTrash(path: String, createdAt: Long) =
        pendingRemoteTrashDao.deleteByPath(path, createdAt)
}

internal suspend fun isPageMissingLocalArtifacts(
    page: PageEntity,
    hasThumb: suspend (PageEntity) -> Boolean,
    hasOcrSidecar: suspend (PageEntity) -> Boolean,
): Boolean {
    if (page.blobHash.isNotBlank() && (!hasThumb(page) || page.sizeBytes == 0L)) return true
    if (!page.ocrHash.isNullOrBlank() && !hasOcrSidecar(page)) return true
    return false
}

internal fun computeLiveDocumentIds(
    documents: List<DocumentEntity>,
    folders: List<FolderEntity>,
): Set<String> {
    val foldersById = folders.associateBy { it.id }
    val folderLiveCache = HashMap<String, Boolean>(folders.size)
    fun isFolderLive(folderId: String?): Boolean {
        if (folderId == null) return true
        folderLiveCache[folderId]?.let { return it }
        var cur: String? = folderId
        val visited = HashSet<String>()
        while (cur != null) {
            if (!visited.add(cur)) return false
            val f = foldersById[cur] ?: return false
            if (f.deleted) {
                visited.forEach { folderLiveCache[it] = false }
                return false
            }
            cur = f.parentId
        }
        visited.forEach { folderLiveCache[it] = true }
        return true
    }
    return documents.asSequence()
        .filter { !it.deleted && isFolderLive(it.parentId) }
        .map { it.id }
        .toHashSet()
}
