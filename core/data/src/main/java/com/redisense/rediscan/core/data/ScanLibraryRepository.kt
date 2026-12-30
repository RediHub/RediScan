package com.redisense.rediscan.core.data

import android.content.Context
import android.net.Uri
import android.util.Log
import com.redisense.rediscan.core.imaging.EnhanceMode
import com.redisense.rediscan.core.ocr.OcrBlock
import com.redisense.rediscan.core.ocr.OcrResult
import com.redisense.rediscan.core.storage.AtomicWriter
import com.redisense.rediscan.core.storage.StoredImageFormat
import com.redisense.rediscan.core.storage.DeviceIdRepository
import com.redisense.rediscan.core.storage.ScandocPaths
import com.redisense.rediscan.core.storage.SafRootRepository
import com.redisense.rediscan.core.storage.buildOcrSidecarFileName
import com.redisense.rediscan.core.storage.buildPageFileName
import com.redisense.rediscan.core.storage.buildSignatureFileName
import com.redisense.rediscan.core.storage.buildThumbFileName
import com.redisense.rediscan.core.storage.ensureNomediaFile
import com.redisense.rediscan.core.storage.findChildDocumentUri
import com.redisense.rediscan.core.storage.findChildDocumentUriBySuffix
import com.redisense.rediscan.core.storage.md5Hex8
import com.redisense.rediscan.core.storage.resolveOrCreatePath
import com.redisense.rediscan.core.sync.EntityType
import com.redisense.rediscan.core.sync.Hlc
import com.redisense.rediscan.core.sync.HlcClock
import com.redisense.rediscan.core.sync.Op
import com.redisense.rediscan.core.sync.PURGED_FIELD
import com.redisense.rediscan.core.sync.opJson
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Shared coordinator between `:feature:capture` (writing) and
 * `:feature:library` (browsing/organizing) — lives in `:core:data` (not
 * `:feature:library`) so capture doesn't have to depend on the library
 * feature module (features depend on core, never on each other).
 *
 * Every Folder/Document/Page mutation (except the local-only columns
 * `Document.createdAt/modifiedAt`, `Page.sizeBytes`) goes through ONE path:
 * build an [Op] -> [OpLogDao] (unsynced) -> [OpLogApplier.materializeAndApply]
 * -> Room. Remote pulled ops route through the exact same apply function
 * ([RoomOpLogPort]/[SyncEngine]) — so a fresh device replaying full history
 * converges to identical rows, never a second, divergent merge path.
 */
@Singleton
class ScanLibraryRepository @Inject constructor(
    private val folderDao: FolderDao,
    private val documentDao: DocumentDao,
    private val pageDao: PageDao,
    private val signatureDao: SignatureDao,
    private val signaturePlacementDao: SignaturePlacementDao,
    private val opLogDao: OpLogDao,
    private val opLogApplier: OpLogApplier,
    private val metaDao: MetaDao,
    private val hlcClock: HlcClock,
    private val deviceIdRepository: DeviceIdRepository,
    private val safRootRepository: SafRootRepository,
    private val syncTrigger: SyncTrigger,
    private val atomicWriter: AtomicWriter,
    private val scandocPaths: ScandocPaths,
    // Lazy<T>, not PageOcrQueue directly — PageOcrQueue itself injects this
    // repository (to read committed page bytes), so a direct dependency
    // here would be a real Dagger cycle, not just a conceptual one.
    private val pageOcrQueue: Lazy<PageOcrQueue>,
    private val pageFtsDao: PageFtsDao,
    private val peerDeviceDao: PeerDeviceDao,
    private val pendingRemoteDeleteDao: PendingRemoteDeleteDao,
    private val pendingRemoteMoveDao: PendingRemoteMoveDao,
    private val pendingRemoteTrashDao: PendingRemoteTrashDao,
    private val activeProviderStore: ActiveProviderStore,
    private val newPageBadgeTracker: NewPageBadgeTracker,
    @ApplicationContext private val context: Context,
) {
    private fun isSyncActive(): Boolean = activeProviderStore.activeProviderId() != null

    private suspend fun enqueueRemoteDeleteIfActive(path: String, now: Long = System.currentTimeMillis()) {
        if (!isSyncActive()) return
        pendingRemoteDeleteDao.insert(PendingRemoteDeleteEntity(path, now))
    }
    fun observeDevices(): Flow<List<PeerDeviceEntity>> = peerDeviceDao.observeAll()
    fun localDeviceId(): String = deviceId
    fun observeDocument(docId: String): Flow<DocumentEntity?> = documentDao.observeById(docId)
    suspend fun getDocumentById(docId: String): DocumentEntity? = documentDao.getById(docId)
    suspend fun getDocumentPagesAnyState(docId: String): List<PageEntity> = pageDao.allPagesAnyState(docId)
    suspend fun getEarliestOpHlcForEntity(entityId: String): String? =
        opLogDao.earliestForEntity(entityId)?.let { row ->
            runCatching { opJson.decodeFromString(Op.serializer(), row.json).hlc }.getOrNull()
        }
    suspend fun getPageCountAndSize(docId: String): Pair<Int, Long> = pageDao.countInDocument(docId) to pageDao.totalSizeBytes(docId)
    private val deviceId get() = deviceIdRepository.deviceId

    suspend fun createFolder(parentId: String?, name: String): FolderEntity {
        ensureNomediaFile(context, rootUri())
        ensureHlcSeeded()
        val id = UUID.randomUUID().toString()
        val hlc = hlcClock.local()
        val rank = System.currentTimeMillis() // ponytail: not queried for order this batch (sort is by-field); see plan
        emitAndApply(Op.Upsert(EntityType.folder, id, hlc.toString(), deviceId, mapOf(
            "name" to JsonPrimitive(name),
            "parentId" to (parentId?.let(::JsonPrimitive) ?: JsonNull),
            "rank" to JsonPrimitive(rank),
        )))
        newPageBadgeTracker.markFolderNew(id)
        return folderDao.getById(id)!!
    }

    suspend fun createDocument(parentId: String?, name: String): DocumentEntity {
        ensureNomediaFile(context, rootUri())
        ensureHlcSeeded()
        val id = UUID.randomUUID().toString()
        val hlc = hlcClock.local()
        val rank = System.currentTimeMillis()
        emitAndApply(Op.Upsert(EntityType.document, id, hlc.toString(), deviceId, mapOf(
            "name" to JsonPrimitive(name),
            "parentId" to (parentId?.let(::JsonPrimitive) ?: JsonNull),
            "rank" to JsonPrimitive(rank),
        )))
        newPageBadgeTracker.markDocumentNew(id)
        newPageBadgeTracker.requestRevealDocument(id)
        return documentDao.getById(id)!!
    }

    /**
     * Resolves the Document's SAF folder (creating it and any ancestor
     * folders as needed), assigns/reuses the page's rank, writes the
     * full-res + thumb files with SPEC.md §3's real filenames, and
     * upserts the Page row — the single place a page becomes durable and
     * queryable together.
     *
     * Retake-in-place (same [pageId] recommitted) reuses the existing
     * row's rank and records the old hash as `prevBlobHash`, matching
     * SPEC.md §5 "keeps position, keeps the pageId, writes a new blob."
     */
    suspend fun commitPage(
        docId: String,
        pageId: String,
        jpegBytes: ByteArray,
        thumbBytes: ByteArray,
        width: Int,
        height: Int,
        enhanceMode: EnhanceMode,
        imageFormat: StoredImageFormat = StoredImageFormat.JPEG,
    ): PageEntity {
        val doc = documentDao.getById(docId) ?: error("Document $docId not found")
        val docFolderUri = resolveOrCreatePath(context, rootUri(), documentFolderSegments(doc))

        val blobHash8 = md5Hex8(jpegBytes)
        val existing = pageDao.getById(pageId)
        val rank = existing?.rank ?: ((pageDao.maxRank(docId) ?: -1) + 1)

        check(StoredImageFormat.detect(jpegBytes) == imageFormat) { "Image bytes do not match their declared format" }
        atomicWriter.writePageAtomicallyUnder(docFolderUri, buildPageFileName(rank, pageId, blobHash8, imageFormat), imageFormat.mime, jpegBytes)
        val thumbsDir = scandocPaths.getOrCreateThumbsDir(rootUri())
        atomicWriter.writePageAtomicallyUnder(thumbsDir, buildThumbFileName(pageId, blobHash8), "image/jpeg", thumbBytes)

        ensureHlcSeeded()
        val hlc = hlcClock.local()
        emitAndApply(Op.Upsert(EntityType.page, pageId, hlc.toString(), deviceId, mapOf(
            "docId" to JsonPrimitive(docId),
            "blobHash" to JsonPrimitive(blobHash8),
            "imageFormat" to JsonPrimitive(imageFormat.name),
            "prevBlobHash" to (existing?.blobHash?.let(::JsonPrimitive) ?: JsonNull),
            "rank" to JsonPrimitive(rank),
            "width" to JsonPrimitive(width),
            "height" to JsonPrimitive(height),
            "mode" to JsonPrimitive(enhanceMode.nativeValue),
            "ocrHash" to JsonNull,
        )))
        // Local-only columns, stay direct (see class doc) — the apply pass above never touches them.
        // blobUploaded=false belt-and-suspenders with buildPageEntity's own reset-on-hash-change
        // derivation — a fresh commit always needs a fresh upload.
        pageDao.upsert(pageDao.getById(pageId)!!.copy(sizeBytes = jpegBytes.size.toLong(), blobUploaded = false))
        if (existing == null) newPageBadgeTracker.markNew(pageId)
        documentDao.update(doc.copy(modifiedAt = System.currentTimeMillis()))
        pageOcrQueue.get().enqueue(pageId) // SPEC.md §9: OCR runs in the background, never blocks the shutter
        // Every rotate/re-enhance lands here with a new content-addressed hash, but nothing ever
        // deleted the file the OLD hash named — it just sat in the doc folder + thumbs dir
        // forever. Room already has this page's row pointed at the new hash by now, so the
        // refcount check below only ever sees "still in use" for a genuine collision, not this
        // page's own prior version.
        existing?.blobHash?.takeIf { it.isNotBlank() && it != blobHash8 && pageDao.countByBlobHash(it) == 0 }?.let { oldHash ->
            runCatching {
                File(docFolderUri.path!!, buildPageFileName(rank, pageId, oldHash, existing.storageFormat)).delete()
                File(thumbsDir.path!!, buildThumbFileName(pageId, oldHash)).delete()
            }.onFailure { Log.w("ScanLibraryRepository", "commitPage: failed to delete orphaned blob for $pageId: ${it.message}", it) }
            if (existing.blobUploaded) {
                resolveDocumentRemoteRelativePath(docId)?.let { docPath ->
                    val now = System.currentTimeMillis()
                    enqueueRemoteDeleteIfActive("$docPath/${buildPageFileName(rank, pageId, oldHash, existing.storageFormat)}", now)
                    enqueueRemoteDeleteIfActive(".scandoc/thumbs/${buildThumbFileName(pageId, oldHash)}", now)
                }
            }
        }
        return pageDao.getById(pageId)!!
    }

    /**
     * Soft-deletes [id] and cascades locally to all currently-known live descendant folders and
     * documents in one batch so deleting a folder puts its contents in Trash instead of sending
     * them to "Recovered". Concurrent offline additions from another device still land in
     * "Recovered" per CRDT design.
     */
    suspend fun softDeleteFolder(id: String) {
        ensureHlcSeeded()
        val ops = ArrayList<Op>()
        collectCascadeSoftDeleteOps(id, ops, HashSet())
        if (ops.isNotEmpty()) emitAndApply(ops)
        newPageBadgeTracker.clearFolder(id)
    }

    private suspend fun collectCascadeSoftDeleteOps(
        folderId: String,
        ops: MutableList<Op>,
        visited: MutableSet<String>,
    ) {
        if (!visited.add(folderId)) return
        for (childFolder in folderDao.listChildren(folderId)) {
            collectCascadeSoftDeleteOps(childFolder.id, ops, visited)
        }
        for (doc in documentDao.listInFolder(folderId)) {
            enqueueRemoteTrash(documentFolderSegments(doc).joinToString("/"), trashed = true)
            ops += Op.Delete(EntityType.document, doc.id, hlcClock.local().toString(), deviceId)
            newPageBadgeTracker.clearDocument(doc.id)
        }
        enqueueRemoteTrash(folderPathSegments(folderId).joinToString("/"), trashed = true)
        ops += Op.Delete(EntityType.folder, folderId, hlcClock.local().toString(), deviceId)
        newPageBadgeTracker.clearFolder(folderId)
    }

    /** Non-cascading (SPEC.md §8.7) — child Pages keep `deleted = 0`. */
    suspend fun softDeleteDocument(id: String) {
        ensureHlcSeeded()
        documentDao.getById(id)?.let { enqueueRemoteTrash(documentFolderSegments(it).joinToString("/"), trashed = true) }
        emitAndApply(Op.Delete(EntityType.document, id, hlcClock.local().toString(), deviceId))
        newPageBadgeTracker.clearDocument(id)
    }

    /** Local file bytes untouched (the Trash screen still renders the page) — only the remote copy is hidden, see [enqueueRemoteTrash]. */
    suspend fun softDeletePage(id: String) = softDeletePages(listOf(id))

    /** Batch soft-delete for multi-selected pages: emits one op-log batch and checks empty docs once. */
    suspend fun softDeletePages(ids: Collection<String>) {
        if (ids.isEmpty()) return
        ensureHlcSeeded()
        val affectedDocIds = LinkedHashSet<String>()
        val ops = ArrayList<Op>(ids.size)
        for (id in ids) {
            val page = pageDao.getById(id)
            if (page != null) {
                affectedDocIds += page.docId
                remotePageBlobPath(page)?.let { enqueueRemoteTrash(it, trashed = true) }
            }
            ops += Op.Delete(EntityType.page, id, hlcClock.local().toString(), deviceId)
            newPageBadgeTracker.clear(id)
        }
        emitAndApply(ops)
        for (docId in affectedDocIds) {
            deleteDocumentIfEmpty(docId)
        }
    }

    /**
     * Soft-delete/restore, reflected onto the remote so a trashed document stops sitting in the
     * user's live cloud folder the moment they delete it rather than [TRASH_RETENTION_MILLIS]
     * later. Queued here (the local-origin chokepoint), NOT in [OpLogApplier] like
     * [PendingRemoteMoveEntity]: one device touching the remote object is enough, and unlike a
     * rename there is no local-directory work every device has to do anyway.
     *
     * Deliberately scoped to the ONE object that holds the content — a Document/Folder's remote
     * directory, or a Page's own blob file. Thumbs and OCR sidecars are left alone on purpose:
     * the Trash screen renders thumbnails (hiding them would break the very screen the item now
     * lives on), and a sidecar's filename is its content hash, so it is legitimately SHARED
     * between pages with byte-identical OCR — hiding one page's sidecar could blank another live
     * page's search text. Permanent purge still deletes all three ([collectRemoteDeletesForPage]);
     * this is an additional earlier, reversible step, not a replacement.
     *
     * A no-op on providers whose backend has no reversible trash — see [SyncProvider.trash].
     */
    private suspend fun enqueueRemoteTrash(path: String, trashed: Boolean) {
        pendingRemoteTrashDao.insert(PendingRemoteTrashEntity(path, trashed, System.currentTimeMillis()))
    }

    /** The remote-relative path of [page]'s full-res blob, or null when its document's path can't be resolved (row already gone). */
    private suspend fun remotePageBlobPath(page: PageEntity): String? {
        if (page.blobHash.isBlank()) return null
        return resolveDocumentRemoteRelativePath(page.docId)?.let { "$it/${buildPageFileName(page.rank, page.id, page.blobHash, page.storageFormat)}" }
    }

    /** Permanently deletes a document only if it still has 0 pages (used to clean up failed empty imports without trashing). */
    suspend fun deleteDocumentIfEmptyPermanently(docId: String) {
        if (pageDao.countInDocument(docId) == 0) purgeDocumentCascading(docId)
    }

    /** A document that's had every page moved/deleted out of it is dead weight — auto soft-delete it. Folders are never auto-deleted (SPEC.md §8.7 non-cascading). */
    private suspend fun deleteDocumentIfEmpty(docId: String) {
        if (pageDao.countInDocument(docId) == 0) softDeleteDocument(docId)
    }

    /**
     * SPEC.md §8.3: "undelete is just an upsert with a fresh HLC." No fields
     * needed — Materializer's deleted-pseudo-field resolution reads every op
     * (Upsert or Delete) and picks the max-HLC one, so an empty-fields Upsert's
     * only job is winning that tiebreak. Same reasoning as genesisOpIfNeeded's
     * "Delete ops carry no fields to corrupt" — an empty Upsert carries nothing
     * either, so no genesis guard is needed here.
     *
     * The [enqueueRemoteTrash] line in each is the exact inverse of its softDelete* sibling's, and
     * has to be: the remote object was hidden on soft-delete, so restore is the only thing that
     * can ever bring it back. Keyed by path with REPLACE semantics, so a delete-then-restore where
     * neither has synced yet collapses to just the restore rather than racing itself.
     */
    suspend fun restoreFolder(id: String) {
        ensureHlcSeeded()
        enqueueRemoteTrash(folderPathSegments(id).joinToString("/"), trashed = false)
        emitAndApply(Op.Upsert(EntityType.folder, id, hlcClock.local().toString(), deviceId, emptyMap()))
    }

    suspend fun restoreDocument(id: String) {
        ensureHlcSeeded()
        documentDao.getById(id)?.let { enqueueRemoteTrash(documentFolderSegments(it).joinToString("/"), trashed = false) }
        emitAndApply(Op.Upsert(EntityType.document, id, hlcClock.local().toString(), deviceId, emptyMap()))
    }

    suspend fun restorePage(id: String) {
        ensureHlcSeeded()
        pageDao.getById(id)?.let { p -> remotePageBlobPath(p)?.let { enqueueRemoteTrash(it, trashed = false) } }
        emitAndApply(Op.Upsert(EntityType.page, id, hlcClock.local().toString(), deviceId, emptyMap()))
    }

    /** Folders, then Documents, then Pages — each already sorted newest-deleted-first by its DAO query. */
    fun observeTrash(): Flow<List<TrashRow>> = combine(
        folderDao.observeDeleted(),
        documentDao.observeDeleted(),
        pageDao.observeDeleted(),
    ) { folders, docs, pages ->
        val folderRows = folders.map { TrashRow.Folder(it) }
        val docRows = docs.map { TrashRow.Document(it) }
        val pageRows = pages.map { page ->
            TrashRow.Page(page, docName = documentDao.getById(page.docId)?.name ?: "")
        }
        folderRows + docRows + pageRows
    }

    /**
     * SPEC.md §8.3 — permanently removes every soft-deleted Folder/Document/Page older than
     * [TRASH_RETENTION_MILLIS]. The daily background sweep's entry point — [purgeTrashItems] does
     * the actual work, this just picks which ids are old enough.
     */
    suspend fun purgeExpiredTrash(nowMillis: Long = System.currentTimeMillis()) {
        purgeTrashItems(
            folderIds = folderDao.observeDeleted().first().filter { isPastTrashRetention(it.hlcDeleted, nowMillis) }.map { it.id },
            documentIds = documentDao.observeDeleted().first().filter { isPastTrashRetention(it.hlcDeleted, nowMillis) }.map { it.id },
            pageIds = pageDao.observeDeleted().first().filter { isPastTrashRetention(it.hlcDeleted, nowMillis) }.map { it.id },
        )
    }

    /** "Empty Trash" — user-triggered, ignores [TRASH_RETENTION_MILLIS] entirely, purges every currently-trashed item. */
    suspend fun purgeAllTrash() {
        purgeTrashItems(
            folderIds = folderDao.observeDeleted().first().map { it.id },
            documentIds = documentDao.observeDeleted().first().map { it.id },
            pageIds = pageDao.observeDeleted().first().map { it.id },
        )
    }

    /**
     * Shared by [purgeExpiredTrash] (age-gated), [purgeAllTrash] ("Empty Trash," unconditional),
     * and the Trash screen's selection-mode "Delete permanently" (an explicit, caller-chosen id
     * list) — all three ultimately just disagree on WHICH ids to purge, not how. Files deleted
     * (best-effort) BEFORE the row — see [OpLogApplier.purgePage]'s kdoc for the crash-safety
     * reasoning. Each entity type purged independently, matching the app's existing non-cascading
     * soft-delete model (SPEC.md §8.7) — a purged Document's still-active Pages, if any, are
     * untouched. Passing an id that's no longer actually soft-deleted (e.g. restored between the
     * caller's read and this call) is safe — [emitPurge]'s replicated purge only takes effect
     * while the entity is still `deleted` in materialized state, so a concurrent restore wins.
     */
    suspend fun purgeTrashItems(folderIds: List<String>, documentIds: List<String>, pageIds: List<String>) {
        val root = safRootRepository.readyRootUri()
        val thumbsDir = root?.let { runCatching { scandocPaths.getOrCreateThumbsDir(it).path?.let(::File) }.getOrNull() }
        val ocrDir = root?.let { runCatching { scandocPaths.getOrCreateOcrDir(it).path?.let(::File) }.getOrNull() }
        val syncActive = isSyncActive()
        val now = System.currentTimeMillis()
        val remoteDeletes = mutableListOf<PendingRemoteDeleteEntity>()
        val purgeTargets = mutableListOf<Pair<EntityType, String>>()

        if (pageIds.isNotEmpty()) {
            val docPathCache = mutableMapOf<String, String?>()
            for (id in pageIds) {
                pageDao.getById(id)?.let { page ->
                    if (syncActive) {
                        val docPath = docPathCache.getOrPut(page.docId) { resolveDocumentRemoteRelativePath(page.docId) }
                        if (docPath != null) {
                            collectRemoteDeletesForPage(page, docPath, includePageBlob = true, now = now, out = remoteDeletes)
                        }
                    }
                    runCatching {
                        resolvePageUri(page)?.path?.let { File(it).delete() }
                        if (thumbsDir != null && page.blobHash.isNotBlank()) {
                            File(thumbsDir, buildThumbFileName(page.id, page.blobHash)).delete()
                        }
                        if (ocrDir != null && !page.ocrHash.isNullOrBlank()) {
                            File(ocrDir, buildOcrSidecarFileName(page.ocrHash)).delete()
                        }
                    }.onFailure { Log.w("ScanLibraryRepository", "purge: failed to delete files for page ${page.id}: ${it.message}", it) }
                }
                purgeTargets += (EntityType.page to id)
            }
        }
        for (id in documentIds) {
            collectPurgeDocumentCascading(id, root, thumbsDir, ocrDir, syncActive, now, remoteDeletes, purgeTargets)
        }
        for (id in folderIds) {
            collectPurgeFolderCascading(id, root, thumbsDir, ocrDir, syncActive, now, remoteDeletes, purgeTargets)
        }
        if (remoteDeletes.isNotEmpty()) pendingRemoteDeleteDao.insertAll(remoteDeletes)
        emitPurgeBatch(purgeTargets)
    }

    private suspend fun emitPurgeBatch(targets: List<Pair<EntityType, String>>) {
        if (targets.isEmpty()) return
        ensureHlcSeeded()
        val ops = ArrayList<Op>(targets.size * 2)
        for ((entityType, id) in targets) {
            ops += Op.Upsert(entityType, id, hlcClock.local().toString(), deviceId, mapOf(PURGED_FIELD to JsonPrimitive(true)))
            ops += Op.Delete(entityType, id, hlcClock.local().toString(), deviceId)
        }
        emitAndApply(ops)
    }

    /**
     * Permanent delete, as a REPLICATED event — previously purge was purely local, so a peer that
     * had already pulled the soft-delete just kept the item sitting in its own Trash until its own
     * retention window expired (weeks later) or its user emptied Trash by hand. The exact,
     * repeatedly-reported bug: "deleted it forever on the other phone, it's still in Trash here."
     *
     * Deliberately expressed with the ops that already exist rather than a new [Op] subclass: a
     * plain Upsert carrying only the reserved [PURGED_FIELD] rides through [Op]'s codec,
     * [com.redisense.rediscan.core.sync.Materializer]'s generic per-field LWW, and the §11
     * checkpoint DTO with no change to any of them — no entity builder reads that key, so it can't
     * corrupt a row, and no genesis guard is needed (same reasoning as [restoreDocument]'s
     * empty Upsert). [OpLogApplier.applyState] is where it actually takes effect, on every device.
     *
     * Order is load-bearing: the marker Upsert goes FIRST and the Delete second, at a strictly
     * later HLC, because every Upsert implicitly asserts `deleted = false` at its own HLC (SPEC
     * §8.3's "undelete is just an upsert with a fresh HLC") — emitting them the other way round
     * would resurrect the very item being purged. Emitting a fresh Delete rather than relying on
     * the existing one also makes purge beat any earlier restore from a peer, while a LATER peer
     * restore still beats the purge: ordinary LWW, no special case.
     */
    private fun collectRemoteDeletesForPage(
        page: PageEntity,
        docPath: String,
        includePageBlob: Boolean,
        now: Long,
        out: MutableList<PendingRemoteDeleteEntity>,
    ) {
        if (page.blobUploaded && page.blobHash.isNotBlank()) {
            if (includePageBlob) {
                out += PendingRemoteDeleteEntity("$docPath/${buildPageFileName(page.rank, page.id, page.blobHash, page.storageFormat)}", now)
            }
            out += PendingRemoteDeleteEntity(".scandoc/thumbs/${buildThumbFileName(page.id, page.blobHash)}", now)
        }
        if (page.ocrSidecarUploaded) {
            page.ocrHash?.takeIf { it.isNotBlank() }?.let {
                out += PendingRemoteDeleteEntity(".scandoc/ocr/${buildOcrSidecarFileName(it)}", now)
            }
        }
    }

    private suspend fun purgeDocumentCascading(docId: String) {
        val root = safRootRepository.readyRootUri()
        val thumbsDir = root?.let { runCatching { scandocPaths.getOrCreateThumbsDir(it).path?.let(::File) }.getOrNull() }
        val ocrDir = root?.let { runCatching { scandocPaths.getOrCreateOcrDir(it).path?.let(::File) }.getOrNull() }
        val syncActive = isSyncActive()
        val now = System.currentTimeMillis()
        val remoteDeletes = mutableListOf<PendingRemoteDeleteEntity>()
        val purgeTargets = mutableListOf<Pair<EntityType, String>>()
        collectPurgeDocumentCascading(docId, root, thumbsDir, ocrDir, syncActive, now, remoteDeletes, purgeTargets)
        if (remoteDeletes.isNotEmpty()) pendingRemoteDeleteDao.insertAll(remoteDeletes)
        emitPurgeBatch(purgeTargets)
    }

    private suspend fun collectPurgeDocumentCascading(
        docId: String,
        root: Uri?,
        thumbsDir: File?,
        ocrDir: File?,
        syncActive: Boolean,
        now: Long,
        remoteDeletes: MutableList<PendingRemoteDeleteEntity>,
        purgeTargets: MutableList<Pair<EntityType, String>>,
    ) {
        val doc = documentDao.getById(docId) ?: return
        val docSegments = dirSegmentsForOrNull(folderDao, doc.id, doc.name, doc.parentId)
        val docPath = docSegments?.joinToString("/")
        val pages = pageDao.allPagesAnyState(docId)

        for (page in pages) {
            if (syncActive && docPath != null) {
                collectRemoteDeletesForPage(page, docPath, includePageBlob = false, now = now, out = remoteDeletes)
            }
            runCatching {
                if (thumbsDir != null && page.blobHash.isNotBlank()) {
                    File(thumbsDir, buildThumbFileName(page.id, page.blobHash)).delete()
                }
                if (ocrDir != null && !page.ocrHash.isNullOrBlank()) {
                    File(ocrDir, buildOcrSidecarFileName(page.ocrHash)).delete()
                }
            }.onFailure { Log.w("ScanLibraryRepository", "purge: failed to delete sidecars for page ${page.id}: ${it.message}", it) }
            purgeTargets += (EntityType.page to page.id)
        }
        if (syncActive && docPath != null) {
            remoteDeletes += PendingRemoteDeleteEntity(docPath, now)
        }
        if (docSegments != null) {
            runCatching {
                val safeRoot = root ?: return@runCatching
                val rootDir = File(requireNotNull(safeRoot.path) { "Not a file:// Uri: $safeRoot" })
                val canonicalRootPrefix = rootDir.canonicalFile.path + File.separator
                val target = docSegments.fold(rootDir) { d, s -> File(d, s) }
                if (target.exists() &&
                    !java.nio.file.Files.isSymbolicLink(target.toPath()) &&
                    target.canonicalFile.path.startsWith(canonicalRootPrefix)
                ) {
                    target.deleteRecursively()
                }
            }.onFailure { Log.w("ScanLibraryRepository", "purge: failed to delete folder for document $docId: ${it.message}", it) }
        }
        purgeTargets += (EntityType.document to docId)
    }

    private suspend fun collectPurgeFolderCascading(
        folderId: String,
        root: Uri?,
        thumbsDir: File?,
        ocrDir: File?,
        syncActive: Boolean,
        now: Long,
        remoteDeletes: MutableList<PendingRemoteDeleteEntity>,
        purgeTargets: MutableList<Pair<EntityType, String>>,
        visitedFolders: MutableSet<String> = mutableSetOf(),
    ) {
        if (!visitedFolders.add(folderId)) return
        val folder = folderDao.getById(folderId) ?: return
        val folderSegments = folderPathSegmentsOrNull(folderDao, folder.id)
        val folderPath = folderSegments?.joinToString("/")
        for (doc in documentDao.getAllRaw().filter { it.parentId == folderId }) {
            collectPurgeDocumentCascading(doc.id, root, thumbsDir, ocrDir, syncActive, now, remoteDeletes, purgeTargets)
        }
        for (child in folderDao.getAllRaw().filter { it.parentId == folderId }) {
            collectPurgeFolderCascading(child.id, root, thumbsDir, ocrDir, syncActive, now, remoteDeletes, purgeTargets, visitedFolders)
        }
        if (syncActive && folderPath != null) {
            remoteDeletes += PendingRemoteDeleteEntity(folderPath, now)
        }
        if (folderSegments != null) {
            runCatching {
                val safeRoot = root ?: return@runCatching
                val rootDir = File(requireNotNull(safeRoot.path) { "Not a file:// Uri: $safeRoot" })
                val canonicalRootPrefix = rootDir.canonicalFile.path + File.separator
                val target = folderSegments.fold(rootDir) { d, s -> File(d, s) }
                if (target.exists() &&
                    !java.nio.file.Files.isSymbolicLink(target.toPath()) &&
                    target.canonicalFile.path.startsWith(canonicalRootPrefix)
                ) {
                    target.deleteRecursively()
                }
            }.onFailure { Log.w("ScanLibraryRepository", "purge: failed to delete directory for folder $folderId: ${it.message}", it) }
        }
        purgeTargets += (EntityType.folder to folderId)
    }

    suspend fun reorderPages(orderedPageIds: List<String>) {
        ensureHlcSeeded()
        val hlc = hlcClock.local() // one Hlc reused across every page's rank op in this batch
        val ops = orderedPageIds.flatMapIndexed { index, id ->
            listOfNotNull(
                genesisOpIfNeeded(EntityType.page, id),
                Op.Upsert(EntityType.page, id, hlc.toString(), deviceId, mapOf("rank" to JsonPrimitive(index.toLong()))),
            )
        }
        emitAndApply(ops)
    }

    fun observeDocumentPages(docId: String): Flow<List<PageEntity>> = pageDao.observeInDocument(docId)

    /** Single-page lookup — used to resolve a full-res preview Uri (Document Detail's page viewer). */
    suspend fun getPage(pageId: String): PageEntity? = pageDao.getById(pageId)

    suspend fun getDocumentName(docId: String): String? = documentDao.getById(docId)?.name

    /** Root-to-leaf ancestry for the Library screen's breadcrumb — empty list at the library root. */
    suspend fun breadcrumbPath(folderId: String?): List<FolderEntity> {
        val path = mutableListOf<FolderEntity>()
        var currentId = folderId
        while (currentId != null) {
            val folder = folderDao.getById(currentId) ?: break
            path.add(0, folder)
            currentId = folder.parentId
        }
        return path
    }

    /**
     * Resolves an already-committed page's thumbnail file for display — null if the SAF root
     * isn't configured or the file can't be found. Builds the deterministic path directly
     * (`buildThumbFileName` already fully determines the filename) instead of going through
     * [findChildDocumentUri]'s `File.listFiles()` scan: `.scandoc/thumbs/` is one flat directory
     * shared by the *entire* library, so opening an N-page document previously cost N full
     * directory scans of every thumbnail in the whole library (confirmed the dominant cost of
     * opening a 400+ page document — each scan re-lists and linear-searches thousands of
     * filenames just to confirm one already-known name exists).
     */
    suspend fun resolveDocumentThumbUri(docId: String): Uri? {
        val pages = pageDao.allPagesAnyState(docId)
        for (page in pages) {
            resolveThumbUri(page)?.let { return it }
        }
        for (page in pages) {
            resolvePageUri(page)?.let { return it }
        }
        return null
    }

    suspend fun resolveThumbUri(page: PageEntity): Uri? = withContext(Dispatchers.IO) {
        val page = page.fileLookupEntity()
        if (page.blobHash.isBlank()) return@withContext null
        val root = safRootRepository.readyRootUri() ?: return@withContext null
        val thumbsDir = scandocPaths.getOrCreateThumbsDir(root)
        val file = File(requireNotNull(thumbsDir.path), buildThumbFileName(page.id, page.blobHash))
        if (file.exists()) Uri.fromFile(file) else null
    }

    /**
     * Bulk thumbnail URI resolution for a document's page list: lists `.scandoc/thumbs/` once
     * instead of doing N individual coroutine hops + `File.exists()` syscalls.
     */
    suspend fun resolveThumbUris(pages: List<PageEntity>): Map<String, Uri> = withContext(Dispatchers.IO) {
        if (pages.isEmpty()) return@withContext emptyMap()
        val root = safRootRepository.readyRootUri() ?: return@withContext emptyMap()
        val thumbsDirPath = requireNotNull(scandocPaths.getOrCreateThumbsDir(root).path)
        val thumbsDirFile = File(thumbsDirPath)
        val existingNames = thumbsDirFile.list().orEmpty().toHashSet()
        if (existingNames.isEmpty()) return@withContext emptyMap()
        buildMap(pages.size) {
            for (page in pages) {
                val lookup = page.fileLookupEntity()
                if (lookup.blobHash.isBlank()) continue
                val fileName = buildThumbFileName(lookup.id, lookup.blobHash)
                if (fileName in existingNames) {
                    put(page.id, Uri.fromFile(File(thumbsDirFile, fileName)))
                }
            }
        }
    }

    /** Resolves an already-committed page's full-res file for a full-screen preview — null if the SAF root isn't configured or the file can't be found. */
    suspend fun resolvePageUri(page: PageEntity): Uri? {
        val page = page.fileLookupEntity()
        val root = safRootRepository.readyRootUri() ?: return null
        val doc = documentDao.getById(page.docId) ?: return null
        val docFolderUri = resolveOrCreatePath(context, root, documentFolderSegments(doc))
        val suffix = "~${page.id}~${page.blobHash}.${page.storageFormat.extension}"
        return findChildDocumentUriBySuffix(context, root, docFolderUri, suffix)
    }

    suspend fun renameFolder(id: String, newName: String) {
        val existing = folderDao.getById(id) ?: return
        ensureHlcSeeded()
        val oldSegs = dirSegmentsForOrNull(folderDao, id, existing.name, existing.parentId)
        val newSegs = dirSegmentsForOrNull(folderDao, id, newName, existing.parentId)
        if (oldSegs != null && newSegs != null && oldSegs != newSegs) {
            pendingRemoteMoveDao.insert(
                PendingRemoteMoveEntity(oldSegs.joinToString("/"), newSegs.joinToString("/"), System.currentTimeMillis()),
            )
        }
        val hlc = hlcClock.local()
        emitAndApply(listOfNotNull(
            genesisOpIfNeeded(EntityType.folder, id),
            Op.Upsert(EntityType.folder, id, hlc.toString(), deviceId, mapOf("name" to JsonPrimitive(newName))),
        ))
    }

    suspend fun renameDocument(id: String, newName: String) {
        val existing = documentDao.getById(id) ?: return
        ensureHlcSeeded()
        val oldSegs = dirSegmentsForOrNull(folderDao, id, existing.name, existing.parentId)
        val newSegs = dirSegmentsForOrNull(folderDao, id, newName, existing.parentId)
        if (oldSegs != null && newSegs != null && oldSegs != newSegs) {
            pendingRemoteMoveDao.insert(
                PendingRemoteMoveEntity(oldSegs.joinToString("/"), newSegs.joinToString("/"), System.currentTimeMillis()),
            )
        }
        val hlc = hlcClock.local()
        emitAndApply(listOfNotNull(
            genesisOpIfNeeded(EntityType.document, id),
            Op.Upsert(EntityType.document, id, hlc.toString(), deviceId, mapOf("name" to JsonPrimitive(newName))),
        ))
        // Local-only, stays direct (see class doc).
        documentDao.getById(id)?.let { documentDao.update(it.copy(modifiedAt = System.currentTimeMillis())) }
    }

    /** [newParentId] null moves the folder to the library root. Cycle-safety (moving a folder into its own descendant) is enforced by Materializer's replay, not here. */
    suspend fun moveFolder(id: String, newParentId: String?) {
        val existing = folderDao.getById(id) ?: return
        ensureHlcSeeded()
        val oldSegs = dirSegmentsForOrNull(folderDao, id, existing.name, existing.parentId)
        val newSegs = dirSegmentsForOrNull(folderDao, id, existing.name, newParentId)
        if (oldSegs != null && newSegs != null && oldSegs != newSegs) {
            pendingRemoteMoveDao.insert(
                PendingRemoteMoveEntity(oldSegs.joinToString("/"), newSegs.joinToString("/"), System.currentTimeMillis()),
            )
        }
        val hlc = hlcClock.local()
        emitAndApply(listOfNotNull(
            genesisOpIfNeeded(EntityType.folder, id),
            Op.Upsert(EntityType.folder, id, hlc.toString(), deviceId, mapOf("parentId" to (newParentId?.let(::JsonPrimitive) ?: JsonNull))),
        ))
    }

    /** [newParentId] null moves the document to the library root. */
    suspend fun moveDocument(id: String, newParentId: String?) {
        val existing = documentDao.getById(id) ?: return
        ensureHlcSeeded()
        val oldSegs = dirSegmentsForOrNull(folderDao, id, existing.name, existing.parentId)
        val newSegs = dirSegmentsForOrNull(folderDao, id, existing.name, newParentId)
        if (oldSegs != null && newSegs != null && oldSegs != newSegs) {
            pendingRemoteMoveDao.insert(
                PendingRemoteMoveEntity(oldSegs.joinToString("/"), newSegs.joinToString("/"), System.currentTimeMillis()),
            )
        }
        val hlc = hlcClock.local()
        emitAndApply(listOfNotNull(
            genesisOpIfNeeded(EntityType.document, id),
            Op.Upsert(EntityType.document, id, hlc.toString(), deviceId, mapOf("parentId" to (newParentId?.let(::JsonPrimitive) ?: JsonNull))),
        ))
        documentDao.getById(id)?.let { documentDao.update(it.copy(modifiedAt = System.currentTimeMillis())) }
    }

    /** Batch soft-delete for multi-select — cascades folders and deduplicates selected ancestors. */
    suspend fun softDeleteItems(items: List<Pair<String, Boolean>>) {
        if (items.isEmpty()) return
        ensureHlcSeeded()
        val selectedFolderIds = items.filter { it.second }.map { it.first }.toSet()
        val filtered = filterOutCoveredDescendants(items, selectedFolderIds)
        val ops = ArrayList<Op>(filtered.size)
        val visited = HashSet<String>()
        for ((id, isFolder) in filtered) {
            if (isFolder) {
                collectCascadeSoftDeleteOps(id, ops, visited)
            } else {
                documentDao.getById(id)?.let { enqueueRemoteTrash(documentFolderSegments(it).joinToString("/"), trashed = true) }
                ops += Op.Delete(EntityType.document, id, hlcClock.local().toString(), deviceId)
                newPageBadgeTracker.clearDocument(id)
            }
        }
        if (ops.isNotEmpty()) emitAndApply(ops)
    }

    /** Batch move for multi-select — deduplicates selected ancestors and emits all ops in one pass. */
    suspend fun moveItems(items: List<Pair<String, Boolean>>, newParentId: String?) {
        if (items.isEmpty()) return
        ensureHlcSeeded()
        val selectedFolderIds = items.filter { it.second }.map { it.first }.toSet()
        val filtered = filterOutCoveredDescendants(items, selectedFolderIds)
        val ops = ArrayList<Op>(filtered.size * 2)
        val movedDocIds = ArrayList<String>()
        for ((id, isFolder) in filtered) {
            val type = if (isFolder) EntityType.folder else EntityType.document
            val (name, oldParentId) = if (isFolder) {
                val f = folderDao.getById(id) ?: continue
                f.name to f.parentId
            } else {
                val d = documentDao.getById(id) ?: continue
                movedDocIds += id
                d.name to d.parentId
            }
            val oldSegs = dirSegmentsForOrNull(folderDao, id, name, oldParentId)
            val newSegs = dirSegmentsForOrNull(folderDao, id, name, newParentId)
            if (oldSegs != null && newSegs != null && oldSegs != newSegs) {
                pendingRemoteMoveDao.insert(
                    PendingRemoteMoveEntity(oldSegs.joinToString("/"), newSegs.joinToString("/"), System.currentTimeMillis()),
                )
            }
            genesisOpIfNeeded(type, id)?.let(ops::add)
            ops += Op.Upsert(
                type,
                id,
                hlcClock.local().toString(),
                deviceId,
                mapOf("parentId" to (newParentId?.let(::JsonPrimitive) ?: JsonNull)),
            )
        }
        if (ops.isEmpty()) return
        emitAndApply(ops)
        val now = System.currentTimeMillis()
        for (docId in movedDocIds) {
            documentDao.getById(docId)?.let { documentDao.update(it.copy(modifiedAt = now)) }
        }
    }

    private suspend fun filterOutCoveredDescendants(
        items: List<Pair<String, Boolean>>,
        selectedFolderIds: Set<String>,
    ): List<Pair<String, Boolean>> {
        if (selectedFolderIds.isEmpty()) return items
        val foldersById = folderDao.getAllRaw().associateBy { it.id }
        val docsById = documentDao.getAllRaw().associateBy { it.id }
        return items.filterNot { (id, isFolder) ->
            var cur = if (isFolder) foldersById[id]?.parentId else docsById[id]?.parentId
            val seen = HashSet<String>()
            var covered = false
            while (cur != null && seen.add(cur)) {
                if (cur in selectedFolderIds) {
                    covered = true
                    break
                }
                cur = foldersById[cur]?.parentId
            }
            covered
        }
    }

    /**
     * Moves a page into [destDocId], appended to the end of its page list. Same content
     * (blobHash unchanged) — just relocates the physical file under the destination document's
     * SAF folder and re-upserts `docId`/`rank`. The old file at its old location is left behind,
     * same as [commitPage]'s retake-in-place leaves the previous blob behind — orphaned files are
     * an accepted pre-existing pattern here, not a new gap.
     *
     * [bytes] is resolved by the caller (falling back to [BlobFetcher] for a peer-only page not
     * yet pulled locally) — this repository can't depend on BlobFetcher itself, which already
     * depends on this repository.
     */
    suspend fun movePageToDocument(pageId: String, destDocId: String, bytes: ByteArray) {
        val page = pageDao.getById(pageId) ?: return
        val destDoc = documentDao.getById(destDocId) ?: error("Document $destDocId not found")
        val destFolderUri = resolveOrCreatePath(context, rootUri(), documentFolderSegments(destDoc))
        val newRank = (pageDao.maxRank(destDocId) ?: -1) + 1
        atomicWriter.writePageAtomicallyUnder(destFolderUri, buildPageFileName(newRank, pageId, page.blobHash, page.storageFormat), page.storageFormat.mime, bytes)

        ensureHlcSeeded()
        val hlc = hlcClock.local()
        emitAndApply(Op.Upsert(EntityType.page, pageId, hlc.toString(), deviceId, mapOf(
            "docId" to JsonPrimitive(destDocId),
            "rank" to JsonPrimitive(newRank),
        )))
        val srcDocId = page.docId
        val srcNow = System.currentTimeMillis()
        documentDao.getById(srcDocId)?.let { documentDao.update(it.copy(modifiedAt = srcNow)) }
        val destNow = maxOf(System.currentTimeMillis(), srcNow + 1L)
        documentDao.getById(destDocId)?.let { documentDao.update(it.copy(modifiedAt = destNow)) }
        if (srcDocId != destDocId) {
            newPageBadgeTracker.markNew(pageId)
            newPageBadgeTracker.markDocumentNew(destDocId)
            deleteDocumentIfEmpty(srcDocId)
        }
    }

    /** Moves a page out into a brand-new single-page document created in [destFolderId] (null = library root). Returns the new document's id. */
    suspend fun movePageToNewDocument(pageId: String, destFolderId: String?, bytes: ByteArray): String {
        val page = pageDao.getById(pageId) ?: error("Page $pageId not found")
        val srcDoc = documentDao.getById(page.docId)
        val newDoc = createDocument(destFolderId, srcDoc?.name ?: "Untitled")
        movePageToDocument(pageId, newDoc.id, bytes)
        return newDoc.id
    }

    /**
     * Copies a page into [destDocId] as a brand-new page (new id, same content) — the original
     * page is left untouched, unlike [movePageToDocument]. [bytes] is resolved by the caller, same
     * reasoning as the move methods above (BlobFetcher fallback lives one layer up).
     */
    suspend fun copyPageToDocument(pageId: String, destDocId: String, bytes: ByteArray): String {
        val page = pageDao.getById(pageId) ?: error("Page $pageId not found")
        val destDoc = documentDao.getById(destDocId) ?: error("Document $destDocId not found")
        val newPageId = copyPageBytesInto(page, destDoc, bytes)
        newPageBadgeTracker.markNew(newPageId)
        newPageBadgeTracker.markDocumentNew(destDocId)
        return newPageId
    }

    /** Copies a page into a brand-new single-page document created in [destFolderId] (null = library root). Returns the new document's id. */
    suspend fun copyPageToNewDocument(pageId: String, destFolderId: String?, bytes: ByteArray): String {
        val page = pageDao.getById(pageId) ?: error("Page $pageId not found")
        val srcDoc = documentDao.getById(page.docId)
        val newDoc = createDocument(destFolderId, srcDoc?.name ?: "Untitled")
        val newPageId = copyPageBytesInto(page, newDoc, bytes)
        newPageBadgeTracker.markNew(newPageId)
        return newDoc.id
    }

    /** Writes [bytes] as a new page row/file under [destDoc], returns the new page's id. Thumbnail is regenerated from the same bytes source the caller already resolved — no re-encode, [bytes] IS the full-res JPEG. */
    private suspend fun copyPageBytesInto(srcPage: PageEntity, destDoc: DocumentEntity, bytes: ByteArray): String {
        val newPageId = UUID.randomUUID().toString()
        val destFolderUri = resolveOrCreatePath(context, rootUri(), documentFolderSegments(destDoc))
        val newRank = (pageDao.maxRank(destDoc.id) ?: -1) + 1
        atomicWriter.writePageAtomicallyUnder(destFolderUri, buildPageFileName(newRank, newPageId, srcPage.blobHash, srcPage.storageFormat), srcPage.storageFormat.mime, bytes)
        readThumbBytesOrNull(srcPage)?.let { thumbBytes ->
            val thumbsDir = scandocPaths.getOrCreateThumbsDir(rootUri())
            atomicWriter.writePageAtomicallyUnder(thumbsDir, buildThumbFileName(newPageId, srcPage.blobHash), "image/jpeg", thumbBytes)
        }

        ensureHlcSeeded()
        val hlc = hlcClock.local()
        emitAndApply(Op.Upsert(EntityType.page, newPageId, hlc.toString(), deviceId, mapOf(
            "docId" to JsonPrimitive(destDoc.id),
            "blobHash" to JsonPrimitive(srcPage.blobHash),
            "imageFormat" to JsonPrimitive(srcPage.imageFormat),
            "rank" to JsonPrimitive(newRank),
            "width" to JsonPrimitive(srcPage.width),
            "height" to JsonPrimitive(srcPage.height),
            "mode" to JsonPrimitive(srcPage.enhanceMode),
            "ocrHash" to (srcPage.ocrHash?.let(::JsonPrimitive) ?: JsonNull), // OCR sidecar is hash-addressed/immutable — safe to share, no re-OCR needed
        )))
        pageDao.getById(newPageId)?.let { pageDao.upsert(it.copy(sizeBytes = bytes.size.toLong(), blobUploaded = false)) }
        documentDao.update(destDoc.copy(modifiedAt = System.currentTimeMillis()))
        return newPageId
    }

    /** Batched version of [movePageToDocument]: resolves destination folder/rank once and emits one op-log batch. */
    suspend fun movePagesToDocument(
        pageIds: Collection<String>,
        destDocId: String,
        resolveBytes: suspend (PageEntity) -> ByteArray?,
    ) {
        if (pageIds.isEmpty()) return
        val destDoc = documentDao.getById(destDocId) ?: error("Document $destDocId not found")
        val destFolderUri = resolveOrCreatePath(context, rootUri(), documentFolderSegments(destDoc))
        var nextRank = (pageDao.maxRank(destDocId) ?: -1) + 1
        ensureHlcSeeded()
        val ops = ArrayList<Op>(pageIds.size)
        val movedIds = ArrayList<String>(pageIds.size)
        val affectedSrcDocIds = LinkedHashSet<String>()
        for (pageId in pageIds) {
            val page = pageDao.getById(pageId) ?: continue
            val bytes = resolveBytes(page) ?: continue
            val rank = nextRank++
            atomicWriter.writePageAtomicallyUnder(
                destFolderUri,
                buildPageFileName(rank, pageId, page.blobHash, page.storageFormat),
                page.storageFormat.mime,
                bytes,
            )
            ops += Op.Upsert(
                EntityType.page,
                pageId,
                hlcClock.local().toString(),
                deviceId,
                mapOf("docId" to JsonPrimitive(destDocId), "rank" to JsonPrimitive(rank)),
            )
            movedIds += pageId
            affectedSrcDocIds += page.docId
        }
        if (ops.isEmpty()) return
        emitAndApply(ops)
        val srcNow = System.currentTimeMillis()
        for (srcDocId in affectedSrcDocIds) {
            documentDao.getById(srcDocId)?.let { documentDao.update(it.copy(modifiedAt = srcNow)) }
        }
        val destNow = maxOf(System.currentTimeMillis(), srcNow + 1L)
        documentDao.getById(destDocId)?.let { documentDao.update(it.copy(modifiedAt = destNow)) }
        val movedFromOtherDoc = affectedSrcDocIds.any { it != destDocId }
        if (movedFromOtherDoc) {
            for (pageId in movedIds) newPageBadgeTracker.markNew(pageId)
            newPageBadgeTracker.markDocumentNew(destDocId)
            for (srcDocId in affectedSrcDocIds) {
                if (srcDocId != destDocId) deleteDocumentIfEmpty(srcDocId)
            }
        }
    }

    /** Batched version of [copyPageToDocument]: resolves destination folder/thumbs/rank once and emits one op-log batch. */
    suspend fun copyPagesToDocument(
        pageIds: Collection<String>,
        destDocId: String,
        resolveBytes: suspend (PageEntity) -> ByteArray?,
    ): List<String> {
        if (pageIds.isEmpty()) return emptyList()
        val destDoc = documentDao.getById(destDocId) ?: error("Document $destDocId not found")
        val pages = pageIds.mapNotNull { pageDao.getById(it) }
        val newIds = copyPagesBatchInto(pages, destDoc, resolveBytes)
        if (newIds.isNotEmpty()) {
            for (id in newIds) newPageBadgeTracker.markNew(id)
            newPageBadgeTracker.markDocumentNew(destDocId)
        }
        return newIds
    }

    private suspend fun copyPagesBatchInto(
        srcPages: List<PageEntity>,
        destDoc: DocumentEntity,
        resolveBytes: suspend (PageEntity) -> ByteArray?,
    ): List<String> {
        if (srcPages.isEmpty()) return emptyList()
        val root = rootUri()
        val destFolderUri = resolveOrCreatePath(context, root, documentFolderSegments(destDoc))
        val thumbsDir = scandocPaths.getOrCreateThumbsDir(root)
        var nextRank = (pageDao.maxRank(destDoc.id) ?: -1) + 1
        ensureHlcSeeded()
        val ops = ArrayList<Op>(srcPages.size)
        val created = ArrayList<Pair<String, Long>>(srcPages.size)
        for (srcPage in srcPages) {
            val bytes = resolveBytes(srcPage) ?: continue
            val newPageId = UUID.randomUUID().toString()
            val rank = nextRank++
            atomicWriter.writePageAtomicallyUnder(
                destFolderUri,
                buildPageFileName(rank, newPageId, srcPage.blobHash, srcPage.storageFormat),
                srcPage.storageFormat.mime,
                bytes,
            )
            readThumbBytesOrNull(srcPage)?.let { thumbBytes ->
                atomicWriter.writePageAtomicallyUnder(
                    thumbsDir,
                    buildThumbFileName(newPageId, srcPage.blobHash),
                    "image/jpeg",
                    thumbBytes,
                )
            }
            ops += Op.Upsert(
                EntityType.page,
                newPageId,
                hlcClock.local().toString(),
                deviceId,
                mapOf(
                    "docId" to JsonPrimitive(destDoc.id),
                    "blobHash" to JsonPrimitive(srcPage.blobHash),
                    "imageFormat" to JsonPrimitive(srcPage.imageFormat),
                    "rank" to JsonPrimitive(rank),
                    "width" to JsonPrimitive(srcPage.width),
                    "height" to JsonPrimitive(srcPage.height),
                    "mode" to JsonPrimitive(srcPage.enhanceMode),
                    "ocrHash" to (srcPage.ocrHash?.let(::JsonPrimitive) ?: JsonNull),
                ),
            )
            created += (newPageId to bytes.size.toLong())
        }
        if (ops.isEmpty()) return emptyList()
        emitAndApply(ops)
        for ((newPageId, sizeBytes) in created) {
            pageDao.getById(newPageId)?.let { pageDao.upsert(it.copy(sizeBytes = sizeBytes, blobUploaded = false)) }
        }
        documentDao.update(destDoc.copy(modifiedAt = System.currentTimeMillis()))
        return created.map { it.first }
    }

    /**
     * Deep-copies a document (new id) with all its pages into [destParentId] (null = library
     * root) in one batched op-log commit.
     */
    suspend fun copyDocument(id: String, destParentId: String?, resolveBytes: suspend (PageEntity) -> ByteArray?): String {
        val doc = documentDao.getById(id) ?: error("Document $id not found")
        val newDoc = createDocument(destParentId, doc.name)
        val sortedPages = pageDao.observeInDocument(id).first().sortedBy { it.rank }
        copyPagesBatchInto(sortedPages, newDoc, resolveBytes)
        return newDoc.id
    }

    /** Deep-copies a folder (new id) and its entire subtree — subfolders and documents, recursively — into [destParentId]. */
    suspend fun copyFolder(id: String, destParentId: String?, resolveBytes: suspend (PageEntity) -> ByteArray?): String {
        val folder = folderDao.getById(id) ?: error("Folder $id not found")
        val newFolder = createFolder(destParentId, folder.name)
        for (doc in documentDao.observeInFolder(id).first()) {
            copyDocument(doc.id, newFolder.id, resolveBytes)
        }
        for (subfolder in folderDao.observeChildren(id).first()) {
            copyFolder(subfolder.id, newFolder.id, resolveBytes)
        }
        return newFolder.id
    }

    /**
     * Reads an already-committed page's full-res JPEG bytes — used by
     * :feature:export. Looked up by pageId+blobHash suffix, not the
     * `<rank>~` prefix baked into the filename at write time — rank can
     * drift after a reorder without the file being renamed, so trusting
     * the current DB rank to reconstruct the exact filename is unreliable.
     */
    suspend fun readPageBytes(page: PageEntity): ByteArray {
        val page = page.fileLookupEntity()
        val doc = documentDao.getById(page.docId) ?: error("Document ${page.docId} not found")
        val docFolderUri = resolveOrCreatePath(context, rootUri(), documentFolderSegments(doc))
        val suffix = "~${page.id}~${page.blobHash}.${page.storageFormat.extension}"
        val fileUri = findChildDocumentUriBySuffix(context, rootUri(), docFolderUri, suffix)
            ?: error("Page file not found for ${page.id}")
        return context.contentResolver.openInputStream(fileUri)?.use { it.readBytes() }
            ?: error("Could not open page file for ${page.id}")
    }

    /** Non-throwing sibling of [readPageBytes] — for blob push, where a missing local file is a skip, not a crash. */
    suspend fun readPageBytesOrNull(page: PageEntity): ByteArray? {
        if (page.blobHash.isBlank()) return null
        return runCatching { readPageBytes(page) }.getOrNull()
    }

    /** Non-throwing thumb read — for blob push, alongside [readPageBytesOrNull]. */
    suspend fun readThumbBytesOrNull(page: PageEntity): ByteArray? {
        if (page.blobHash.isBlank()) return null
        val uri = resolveThumbUri(page) ?: return null
        return runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
    }

    /** Writes a peer's thumbnail fetched from the remote — no DB write, thumb presence isn't tracked in Room. */
    suspend fun writeFetchedThumb(page: PageEntity, bytes: ByteArray) {
        if (page.blobHash.isBlank()) return
        val thumbsDir = scandocPaths.getOrCreateThumbsDir(rootUri())
        atomicWriter.writePageAtomicallyUnder(thumbsDir, buildThumbFileName(page.id, page.blobHash), "image/jpeg", bytes)
    }

    /** Non-throwing OCR sidecar read, for push — mirrors [readThumbBytesOrNull]. Null if the page has no ocrHash yet or the file can't be found. */
    suspend fun readOcrSidecarBytesOrNull(page: PageEntity): ByteArray? {
        val hash = page.ocrHash?.takeIf { it.isNotBlank() } ?: return null
        val root = safRootRepository.readyRootUri() ?: return null
        val ocrDir = scandocPaths.getOrCreateOcrDir(root)
        val uri = findChildDocumentUri(context, root, ocrDir, buildOcrSidecarFileName(hash)) ?: return null
        return runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
    }

    /**
     * Normalized (0..1, against the page's own width/height) boxes for every OCR block on [pageId]
     * whose text contains [query] (case-insensitive) — feature/library's full-screen preview
     * search-highlight overlay. Block-granularity (a paragraph/line as ML Kit segmented it), not
     * per-word — the sidecar doesn't carry word-level rects. Kept in core/data (not
     * feature/library, which has no dependency on :core:ocr) purely so callers never need
     * [com.redisense.rediscan.core.ocr.OcrBlock]/[com.redisense.rediscan.core.ocr.OcrResult] on
     * their own classpath — [NormalizedRect] is the only type that crosses that boundary.
     * ponytail: sidecar must already be on this device (local read only, no on-demand fetch like
     * [BlobFetcher.fetchIfNeeded] does for the image) — [BlobFetcher.reindexMissingOcrText]
     * self-heals any gap on the next app launch, so a missing sidecar here just means no box
     * yet, not a dead end.
     */
    suspend fun findSearchHighlights(pageId: String, query: String): List<NormalizedRect> {
        if (query.isBlank()) return emptyList()
        val page = pageDao.getById(pageId) ?: return emptyList()
        if (page.width <= 0 || page.height <= 0) return emptyList()
        val bytes = readOcrSidecarBytesOrNull(page) ?: return emptyList()
        // OcrBlock.rect is in the *downsampled* bitmap PageOcrQueue actually fed ML Kit, not
        // page.width/height's full-res pixels (see ocrSampleSize's kdoc) — normalizing against
        // the full-res dimensions directly put every box near the top-left corner, scaled down
        // by the same factor ML Kit's input was.
        val sampleSize = ocrSampleSize(page.width, page.height)
        val sampledWidth = page.width / sampleSize
        val sampledHeight = page.height / sampleSize
        if (sampledWidth <= 0 || sampledHeight <= 0) return emptyList()
        return computeSearchHighlightRects(
            blocks = ocrResultFromSidecarBytes(bytes).blocks,
            query = query,
            sampledWidth = sampledWidth,
            sampledHeight = sampledHeight,
        )
    }

    /** Writes a peer's OCR sidecar fetched from the remote and populates FTS after verifying content hash. */
    suspend fun writeFetchedOcrSidecar(page: PageEntity, bytes: ByteArray) {
        val ocrDir = scandocPaths.getOrCreateOcrDir(rootUri())
        val hash = page.ocrHash ?: return
        check(md5Hex8(bytes).equals(hash, ignoreCase = true)) { "Downloaded OCR sidecar hash mismatch for ${page.id}" }
        atomicWriter.writePageAtomicallyUnder(ocrDir, buildOcrSidecarFileName(hash), "application/json", bytes)
        pageFtsDao.upsert(page.id, page.docId, normalizeDevanagariDigits(sidecarTextFromBytes(bytes)))
        pageDao.markOcrSidecarUploaded(page.id, hash)
    }

    /** Writes a peer's full-res blob fetched on demand after verifying format and content hash. */
    suspend fun writeFetchedPageBytes(page: PageEntity, bytes: ByteArray) {
        val doc = documentDao.getById(page.docId) ?: error("Document ${page.docId} not found")
        val docFolderUri = resolveOrCreatePath(context, rootUri(), documentFolderSegments(doc))
        check(StoredImageFormat.detect(bytes) == page.storageFormat) { "Downloaded page format does not match metadata" }
        check(md5Hex8(bytes).equals(page.blobHash, ignoreCase = true)) { "Downloaded page hash mismatch for ${page.id}" }
        atomicWriter.writePageAtomicallyUnder(docFolderUri, buildPageFileName(page.rank, page.id, page.blobHash, page.storageFormat), page.storageFormat.mime, bytes)
        pageDao.upsert(page.copy(sizeBytes = bytes.size.toLong(), blobUploaded = true))
    }

    /** Returns the on-disk size (> 0) if [page]'s local blob already exists, or 0L otherwise. */
    suspend fun localPageFileSizeOrZero(page: PageEntity): Long = runCatching {
        val uri = resolvePageUri(page) ?: return@runCatching 0L
        val path = uri.path ?: return@runCatching 0L
        val file = File(path)
        if (file.isFile && file.length() > 0L) file.length() else 0L
    }.getOrDefault(0L)

    /** Lists `.scandoc/thumbs/` filenames once for O(N) missing-artifact checks. */
    suspend fun listThumbFileNames(): Set<String> = runCatching {
        val dir = File(requireNotNull(scandocPaths.getOrCreateThumbsDir(rootUri()).path))
        dir.list().orEmpty().toHashSet()
    }.getOrDefault(emptySet())

    /** Lists `.scandoc/ocr/` filenames once for O(N) missing-artifact checks. */
    suspend fun listOcrFileNames(): Set<String> = runCatching {
        val dir = File(requireNotNull(scandocPaths.getOrCreateOcrDir(rootUri()).path))
        dir.list().orEmpty().toHashSet()
    }.getOrDefault(emptySet())

    /** Doc's SAF-relative path, e.g. "Personal ~2bde/Scan Jul 18 ~dc7e" — for on-demand blob fetch (:sync:gdrive). */
    suspend fun resolveDocumentRemoteRelativePath(docId: String): String? {
        val doc = documentDao.getById(docId) ?: return null
        return documentFolderSegments(doc).joinToString("/")
    }

    /**
     * Local OCR (or a pulled-from-peer sidecar, see [com.redisense.rediscan.core.sync.BlobPort])
     * just produced [result] for [pageId] — SPEC.md §9: content-addressed
     * sidecar file, `ocrHash` on the op (never the text itself), FTS5
     * populated as the third, explicit step. Genesis-checked like
     * rename/reorder — this is a partial op on a possibly-legacy row.
     */
    suspend fun recordOcrResult(pageId: String, result: OcrResult) {
        val page = pageDao.getById(pageId) ?: return
        val sidecarBytes = result.toSidecarBytes()
        val ocrHash8 = md5Hex8(sidecarBytes)
        val ocrDir = scandocPaths.getOrCreateOcrDir(rootUri())
        atomicWriter.writePageAtomicallyUnder(ocrDir, buildOcrSidecarFileName(ocrHash8), "application/json", sidecarBytes)

        ensureHlcSeeded()
        val hlc = hlcClock.local()
        emitAndApply(listOfNotNull(
            genesisOpIfNeeded(EntityType.page, pageId),
            Op.Upsert(EntityType.page, pageId, hlc.toString(), deviceId, mapOf("ocrHash" to JsonPrimitive(ocrHash8))),
        ))
        pageFtsDao.upsert(pageId, page.docId, normalizeDevanagariDigits(result.text))
        // Same orphan as commitPage's blob cleanup, for the sidecar this re-OCR just superseded.
        // ocrHash isn't pageId-scoped in its filename (unlike blob/thumb) — two pages with
        // byte-identical sidecars (e.g. both blank) legitimately share one file, hence the
        // refcount guard actually doing something here, not just belt-and-suspenders.
        page.ocrHash?.takeIf { it.isNotBlank() && it != ocrHash8 && pageDao.countByOcrHash(it) == 0 }?.let { oldHash ->
            runCatching { File(ocrDir.path!!, buildOcrSidecarFileName(oldHash)).delete() }
                .onFailure { Log.w("ScanLibraryRepository", "recordOcrResult: failed to delete orphaned sidecar for $pageId: ${it.message}", it) }
            if (page.ocrSidecarUploaded) {
                enqueueRemoteDeleteIfActive(".scandoc/ocr/${buildOcrSidecarFileName(oldHash)}")
            }
        }
    }

    /**
     * One-off sweep for files [commitPage]/[recordOcrResult] should already have deleted as they
     * went, but didn't before this batch fixed that — every past rotate/enhance/re-OCR left its
     * superseded blob/thumb/sidecar behind, including for pages later purged entirely (only the
     * hash live *at purge time* ever got cleaned, never its earlier superseded ones). Matches
     * purely on filename SHAPE (this app's own content-addressed naming, see buildThumbFileName/
     * buildOcrSidecarFileName/buildPageFileName) rather than requiring the embedded pageId to
     * still exist as a row — deliberately looser than [commitPage]'s own guard, since "no row
     * references this hash at all anymore" is the safest case to delete, not the riskiest one.
     * Cheap to call on every launch (RediScanApp does) — the two leaks are fixed at the source
     * now, so a normal run after the first just lists three empty-of-orphans dirs.
     *
     * STRICTLY LOCAL — it used to queue a matching [PendingRemoteDeleteEntity] for everything it
     * removed, and that was the bug behind "thumbnails break when the other device fetches fresh
     * from the cloud." This sweep runs unconditionally on launch, concurrently with the sync it
     * races; "no local file references this" says nothing about whether a PEER still needs the
     * remote copy, and once `GoogleDriveProvider.delete` learned to resolve peer-authored files it
     * had never cached (previously a silent no-op), that unsound inference started actually
     * trashing other devices' thumbnails on Drive, permanently, for every device. Remote cleanup
     * belongs to the three call sites that genuinely know an object is dead — [commitPage],
     * [recordOcrResult], and purge — never to a local-disk sweep.
     *
     * Read order is also load-bearing: directory listings are taken BEFORE [PageDao.getAllRaw],
     * not after. A concurrently-syncing thumb/blob fetch always writes its Page row first
     * (`opLog.apply` precedes SyncEngine's fetch phase) and its file second, so a file that
     * appeared after the listing simply isn't considered, and one that was in the listing is
     * guaranteed to have its row in the later read. Snapshotting rows first inverted that and
     * deleted files a fetch had just landed.
     */
    suspend fun cleanupOrphanedFiles(): Int = runCatching {
        val root = safRootRepository.readyRootUri() ?: return@runCatching 0
        val rootDir = File(requireNotNull(root.path) { "Not a file:// Uri: $root" })
        val canonicalRootPrefix = rootDir.canonicalFile.path + File.separator
        var deletedCount = 0

        val thumbFiles = File(scandocPaths.getOrCreateThumbsDir(root).path!!).listFiles().orEmpty()
        val ocrFiles = File(scandocPaths.getOrCreateOcrDir(root).path!!).listFiles().orEmpty()
        val docFiles = documentDao.getAllRaw().mapNotNull { doc ->
            val segments = dirSegmentsForOrNull(folderDao, doc.id, doc.name, doc.parentId) ?: return@mapNotNull null
            val dir = segments.fold(rootDir) { d, s -> File(d, s) }
            if (!dir.isDirectory ||
                java.nio.file.Files.isSymbolicLink(dir.toPath()) ||
                !dir.canonicalFile.path.startsWith(canonicalRootPrefix)
            ) {
                return@mapNotNull null
            }
            doc to dir.listFiles().orEmpty()
        }

        val pages = pageDao.getAllRaw()
        val keepThumbNames = pages.filter { it.blobHash.isNotBlank() }.map { buildThumbFileName(it.id, it.blobHash) }.toSet()
        for (file in thumbFiles) {
            if (java.nio.file.Files.isSymbolicLink(file.toPath()) || !file.canonicalFile.path.startsWith(canonicalRootPrefix)) continue
            if (file.name.count { it == '~' } != 1 || !file.name.endsWith(".jpg")) continue // not our <pageId>~<hash>.jpg shape
            if (file.name !in keepThumbNames && file.delete()) deletedCount++
        }

        val liveOcrHashes = pages.mapNotNull { it.ocrHash }.toSet()
        for (file in ocrFiles) {
            if (java.nio.file.Files.isSymbolicLink(file.toPath()) || !file.canonicalFile.path.startsWith(canonicalRootPrefix)) continue
            if (!file.name.endsWith(".json")) continue
            if (file.name.removeSuffix(".json") !in liveOcrHashes && file.delete()) deletedCount++
        }

        for ((doc, files) in docFiles) {
            // Suffix, not the whole rank~pageId~hash.jpg name: `rank` is baked into the filename at
            // write time and NOTHING renames the file when a reorder changes it (resolvePageUri
            // matches by this same suffix for exactly that reason). Comparing full names here made
            // every page of a reordered document look orphaned — and deleted its only copy.
            val keepSuffixes = pages.filter { it.docId == doc.id }.map { "~${it.id}~${it.blobHash}.${it.storageFormat.extension}" }.toSet()
            for (file in files) {
                if (java.nio.file.Files.isSymbolicLink(file.toPath()) || !file.canonicalFile.path.startsWith(canonicalRootPrefix)) continue
                if (file.name.count { it == '~' } != 2 || StoredImageFormat.entries.none { file.name.endsWith(".${it.extension}") }) continue
                if (keepSuffixes.none { file.name.endsWith(it) } && file.delete()) deletedCount++
            }
        }
        deletedCount
    }.onFailure { Log.w("ScanLibraryRepository", "cleanupOrphanedFiles: sweep failed: ${it.message}", it) }.getOrDefault(0)

    /**
     * Sibling sweep to [cleanupOrphanedFiles], one level up: a whole document/folder's on-disk
     * directory with NO corresponding row at all — not even in Trash. Confirmed live: a
     * `fallbackToDestructiveMigration` wipe earlier this app's life reset the Room DB, but never
     * touched the SAF files already written under the root — 8 old document folders (~76MB) sat
     * there invisible to every screen, forever, until found by hand and diffed against the actual
     * folder tree on disk.
     *
     * Lists the real tree top-down first, then deletes the SHALLOWEST directory whose full
     * relative path (name+id, [folderSegment]'s convention) isn't the expected path of any current
     * Folder or Document row (live or trashed) — everything below an orphan is unreachable by
     * definition, so children of a directory already removed are skipped rather than re-checked.
     * Local-only, same reasoning as [cleanupOrphanedFiles]'s kdoc for why remote isn't addressed
     * here (a whole orphaned folder needs a Drive folder-delete, not the per-file
     * [PendingRemoteDeleteDao] queue).
     *
     * Listing strictly before reading the rows is the same race fix as [cleanupOrphanedFiles]' —
     * a concurrently-syncing blob fetch creates its document's directory only after that
     * Document row has landed, so a directory that appeared after the listing is simply not
     * considered, and one that was listed is guaranteed to be in the later [expected] set.
     */
    suspend fun cleanupOrphanedFolders(): Int = runCatching {
        val root = safRootRepository.readyRootUri() ?: return@runCatching 0
        val rootDir = File(requireNotNull(root.path) { "Not a file:// Uri: $root" })
        val canonicalRootPrefix = rootDir.canonicalFile.path + File.separator
        val listed = mutableListOf<Pair<File, String>>() // parents before their own children
        fun list(dir: File, relPath: String) {
            for (child in dir.listFiles().orEmpty()) {
                if (java.nio.file.Files.isSymbolicLink(child.toPath())) continue
                if (!child.isDirectory || child.name.startsWith(".")) continue // .scandoc, and defensively any future reserved dir
                if (!child.canonicalFile.path.startsWith(canonicalRootPrefix)) continue
                val childRelPath = if (relPath.isEmpty()) child.name else "$relPath/${child.name}"
                listed += child to childRelPath
                list(child, childRelPath)
            }
        }
        list(rootDir, "")

        val allDocs = documentDao.getAllRaw()
        val dbLooksEmpty = allDocs.isEmpty() && opLogDao.getAll().isEmpty()
        val expected = buildSet {
            for (folder in folderDao.getAllRaw()) {
                folderPathSegmentsOrNull(folderDao, folder.id)?.let { add(it.joinToString("/")) }
            }
            for (doc in allDocs) {
                dirSegmentsForOrNull(folderDao, doc.id, doc.name, doc.parentId)?.let { add(it.joinToString("/")) }
            }
        }
        var deletedCount = 0
        val removed = mutableListOf<String>()
        for ((dir, relPath) in listed) {
            if (relPath in expected || removed.any { relPath.startsWith("$it/") }) continue
            if (java.nio.file.Files.isSymbolicLink(dir.toPath()) || !dir.canonicalFile.path.startsWith(canonicalRootPrefix)) continue
            if (shouldSkipOrphanFolderDelete(dbLooksEmpty, dir)) {
                Log.w("ScanLibraryRepository", "cleanupOrphanedFolders: skipping non-empty '$relPath' while DB and opLog are empty")
                continue
            }
            if (dir.deleteRecursively()) {
                deletedCount++
                removed += relPath
            }
        }
        deletedCount
    }.onFailure { Log.w("ScanLibraryRepository", "cleanupOrphanedFolders: sweep failed: ${it.message}", it) }.getOrDefault(0)

    /** Queues every existing local page missing OCR — first-launch backfill (SPEC.md §9) and post-import reconciliation both call this. */
    suspend fun enqueueOcrBackfill() {
        for (page in pageDao.pagesMissingOcr()) pageOcrQueue.get().enqueue(page.id)
    }

    /** Pages whose OCR completed but whose FTS row never landed — see [BlobFetcher.reindexMissingOcrText], the actual entry point. */
    suspend fun pagesMissingFtsIndex(): List<PageEntity> = pageFtsDao.pagesMissingFtsIndex()

    /** Indexes already-fetched sidecar [bytes] for [page] — the local-file half of [BlobFetcher.reindexMissingOcrText]. */
    suspend fun indexOcrText(page: PageEntity, bytes: ByteArray) =
        pageFtsDao.upsert(page.id, page.docId, normalizeDevanagariDigits(sidecarTextFromBytes(bytes)))

    /**
     * SPEC.md §9: "N pages still being processed" — same predicate as the backfill query. A live
     * Flow (Room invalidates it as OCR results land), not a one-shot snapshot — Search's "Finishing
     * text recognition" progress previously only refreshed on screen re-entry because the old
     * suspend version was read once per query change, never re-observed while the query sat idle.
     */
    fun observePagesStillProcessingCount(): Flow<Int> = pageDao.observePagesMissingOcrCount()

    /** Denominator for "X of Y pages indexed" — same base predicate as [observePagesStillProcessingCount]. */
    fun observeOcrEligiblePageCount(): Flow<Int> = pageDao.observeOcrEligiblePageCount()

    /**
     * Soft-delete is deliberately non-cascading (SPEC.md §8.7) — a live (deleted=0) Page or
     * Document can still sit under a trashed Folder, invisible via Library's own listing queries
     * only because those always traverse down from a live ancestor. Search instead hits the FTS
     * index and name tables directly, bypassing that implicit traversal filter — so it's the one
     * place that has to walk the ancestor chain explicitly, or trashed content leaks into results.
     */
    private suspend fun isFolderChainLive(folderId: String?): Boolean {
        var currentId = folderId
        while (currentId != null) {
            val folder = folderDao.getById(currentId) ?: return false
            if (folder.deleted) return false
            currentId = folder.parentId
        }
        return true
    }

    private suspend fun isDocumentLive(doc: DocumentEntity): Boolean = !doc.deleted && isFolderChainLive(doc.parentId)

    /** True iff [docId] exists, is not trashed, and every ancestor folder is live (non-cascading Trash, SPEC.md §8.7). */
    suspend fun isDocumentLive(docId: String): Boolean {
        val doc = documentDao.getById(docId) ?: return false
        return isDocumentLive(doc)
    }

    /** Batch sibling of [isDocumentLive] for O(N) filtering in [RoomBlobPort.loadMissingPageIds]. */
    suspend fun liveDocumentIds(): Set<String> =
        computeLiveDocumentIds(documentDao.getAllRaw(), folderDao.getAllRaw())

    /** Folders whose name matches [query] — the Search screen's "Folder" filter picker and its distinct "Folders" results section (as opposed to [searchPages]'s folder-name-match-surfaces-its-pages behavior). */
    suspend fun searchFolders(query: String): List<FolderEntity> {
        val trimmed = query.trim().take(MAX_SEARCH_QUERY_CHARS)
        if (trimmed.isEmpty()) return emptyList()
        return runCatching {
            folderDao.searchByName("%$trimmed%").filter { isFolderChainLive(it.parentId) }
        }.getOrDefault(emptyList())
    }

    /**
     * Unifies SPEC.md §9's 3 search sources (page text via FTS5, document
     * names, folder names) into one hit list, grouped by document at the
     * UI layer. A blank [query] returns no hits (the empty state is the
     * caller's job, keyed off [pagesStillProcessingCount]).
     */
    suspend fun searchPages(query: String, filters: SearchFilters = SearchFilters()): List<SearchHit> {
        val trimmed = query.trim().take(MAX_SEARCH_QUERY_CHARS)
        if (trimmed.isEmpty()) return emptyList()
        val likePattern = "%$trimmed%"

        // Rank document name matches FIRST and collapse each matched document to a single result.
        val nameMatchedDocs = (documentDao.searchByName(likePattern) +
            folderDao.searchByName(likePattern).filter { isFolderChainLive(it.id) }.flatMap { documentDao.observeInFolder(it.id).first() })
            .filter { isDocumentLive(it) }
            .distinctBy { it.id }
        val nameMatchedDocIds = HashSet<String>(nameMatchedDocs.size)
        val filteredNameHits = mutableListOf<SearchHit>()
        for (doc in nameMatchedDocs) {
            val pages = pageDao.observeInDocument(doc.id).first()
            val firstMatchingPage = pages.firstOrNull { page ->
                matchesFilters(
                    SearchHit(page, doc.id, doc.name, snippet = doc.name, pageNumber = 1, isNameMatch = true, totalPageCount = pages.size),
                    filters,
                )
            } ?: continue
            nameMatchedDocIds += doc.id
            filteredNameHits += SearchHit(
                page = firstMatchingPage,
                docId = doc.id,
                docName = doc.name,
                snippet = doc.name,
                pageNumber = 1,
                isNameMatch = true,
                totalPageCount = pages.size,
            )
        }

        // pageFtsDao rows outlive a page's own soft-delete (only purge removes them, see
        // OpLogApplier.purgePage) — the FTS match alone says nothing about trash state.
        val docPageRanks = HashMap<String, Map<String, Int>>()
        val ftsQuery = buildFtsMatchQuery(trimmed)
        val rawFtsHits = if (ftsQuery.isEmpty()) emptyList() else try {
            pageFtsDao.search(ftsQuery)
        } catch (e: android.database.sqlite.SQLiteException) {
            Log.w("ScanLibraryRepository", "searchPages: FTS query failed: ${e.message}")
            emptyList()
        }
        val filteredTextHits = rawFtsHits.mapNotNull { hit ->
            if (hit.docId in nameMatchedDocIds) return@mapNotNull null
            val page = pageDao.getById(hit.pageId)?.takeIf { !it.deleted } ?: return@mapNotNull null
            val doc = documentDao.getById(hit.docId)?.takeIf { isDocumentLive(it) } ?: return@mapNotNull null
            val rankMap = docPageRanks.getOrPut(hit.docId) {
                pageDao.observeInDocument(hit.docId).first().mapIndexed { idx, p -> p.id to (idx + 1) }.toMap()
            }
            SearchHit(page, hit.docId, doc.name, hit.snippet, pageNumber = rankMap[page.id] ?: 1)
        }.distinctBy { it.page.id }
            .filter { hit -> matchesFilters(hit, filters) }

        return filteredNameHits + filteredTextHits
    }

    private suspend fun matchesFilters(hit: SearchHit, filters: SearchFilters): Boolean {
        if (filters.hasText != null && (hit.page.ocrHash != null) != filters.hasText) return false
        if (filters.enhanceMode != null && hit.page.enhanceMode != filters.enhanceMode.nativeValue) return false
        if (filters.folderId != null && documentDao.getById(hit.docId)?.parentId != filters.folderId) return false
        val doc = documentDao.getById(hit.docId) ?: return false
        if (filters.dateFrom != null && doc.createdAt < filters.dateFrom) return false
        if (filters.dateTo != null && doc.createdAt > filters.dateTo) return false
        return true
    }

    /** Prefix-matches every whitespace-separated token, ANDed together — safe against FTS5 MATCH syntax in raw user input (quoted tokens, no bareword operators). */
    // A conflict copy's on-disk JPEG is physically named under the ORIGINAL (winner) page's
    // id — it was written via commitPage before the conflict existed. Same fix LocalImportScanner
    // already applies at its own call site; centralized here so every caller gets it for free.
    private fun PageEntity.fileLookupEntity(): PageEntity = conflictOf?.let { copy(id = it) } ?: this

    suspend fun hasUnresolvedConflict(docId: String): Boolean = pageDao.hasUnresolvedConflict(docId)

    suspend fun docIdsWithUnresolvedConflicts(): Set<String> = pageDao.docIdsWithUnresolvedConflicts().toSet()

    /** Entity ids (folder/document/page) with unpushed local ops — Library's per-row sync/offline badges. */
    fun observePendingEntityIds(): Flow<Set<String>> = opLogDao.observePendingEntityIds().map { it.toSet() }

    suspend fun setConflictAcknowledged(copyId: String, acknowledged: Boolean) =
        pageDao.setConflictAcknowledged(copyId, acknowledged)

    private fun buildFtsMatchQuery(query: String): String =
        normalizeDevanagariDigits(query).take(MAX_SEARCH_QUERY_CHARS)
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .take(MAX_SEARCH_QUERY_TOKENS)
            .joinToString(" ") { "\"${it.replace("\"", "\"\"")}\"*" }

    private val MAX_SEARCH_QUERY_CHARS = 200
    private val MAX_SEARCH_QUERY_TOKENS = 20

    fun observeFolderContents(folderId: String?): Flow<List<LibraryRow>> =
        combine(
            folderDao.observeChildren(folderId),
            documentDao.observeInFolder(folderId),
            pageDao.observePageTableVersion(),
        ) { folders, docs, _ -> folders to docs }
            .map { (folders, docs) ->
                val folderRows = folders.map { folder ->
                    val thumbs = folderThumbnails(folder.id, limit = 3)
                    LibraryRow.Folder(
                        entity = folder,
                        thumbnailPage = thumbs.firstOrNull(),
                        folderCount = folderDao.observeChildren(folder.id).first().size,
                        docCount = documentDao.observeInFolder(folder.id).first().size,
                        thumbnailPages = thumbs,
                    )
                }
                val pagesByDocId = if (docs.isEmpty()) {
                    emptyMap()
                } else {
                    pageDao.allPagesForDocuments(docs.map { it.id }).groupBy { it.docId }
                }
                val docRows = docs.map { doc ->
                    val pages = pagesByDocId[doc.id].orEmpty()
                    val livePages = pages.filter { !it.deleted }
                    val latestHlc = latestHlcString(doc, pages)
                    val effectiveModifiedAt = maxOf(doc.modifiedAt, parseHlcMillisSafe(latestHlc) ?: 0L)
                    LibraryRow.Document(
                        entity = if (effectiveModifiedAt > doc.modifiedAt) doc.copy(modifiedAt = effectiveModifiedAt) else doc,
                        thumbnailPage = livePages.minByOrNull { it.rank },
                        pageCount = livePages.size,
                        sizeBytes = livePages.sumOf { it.sizeBytes },
                        latestHlc = latestHlc,
                    )
                }
                folderRows + docRows
            }

    /** Library-wide, ignores folder structure — Recents screen. */
    fun observeRecentDocuments(limit: Int = 50): Flow<List<LibraryRow.Document>> =
        combine(documentDao.observeRecentDocuments(limit), pageDao.observePageTableVersion()) { docs, _ -> docs }
            .map { docs ->
                val pagesByDocId = if (docs.isEmpty()) {
                    emptyMap()
                } else {
                    pageDao.allPagesForDocuments(docs.map { it.id }).groupBy { it.docId }
                }
                docs.map { doc ->
                    val pages = pagesByDocId[doc.id].orEmpty()
                    val livePages = pages.filter { !it.deleted }
                    val latestHlc = latestHlcString(doc, pages)
                    val effectiveModifiedAt = maxOf(doc.modifiedAt, parseHlcMillisSafe(latestHlc) ?: 0L)
                    LibraryRow.Document(
                        entity = if (effectiveModifiedAt > doc.modifiedAt) doc.copy(modifiedAt = effectiveModifiedAt) else doc,
                        thumbnailPage = livePages.minByOrNull { it.rank },
                        pageCount = livePages.size,
                        sizeBytes = livePages.sumOf { it.sizeBytes },
                        latestHlc = latestHlc,
                    )
                }
            }

    private fun parseHlcMillisSafe(raw: String?): Long? =
        raw?.let { runCatching { Hlc.parse(it).millis }.getOrNull() }

    private fun latestHlcString(doc: DocumentEntity, pages: List<PageEntity>): String? {
        val nonOcrCandidates = buildList {
            add(doc.hlcName)
            add(doc.hlcParentId)
            add(doc.hlcRank)
            add(doc.hlcDeleted)
            for (p in pages) {
                add(p.hlcDocId)
                add(p.hlcBlobHash)
                add(p.hlcRank)
                add(p.hlcMode)
                add(p.hlcDeleted)
            }
        }
        val latestNonOcr = nonOcrCandidates
            .mapNotNull { raw -> raw?.let { runCatching { Hlc.parse(it) }.getOrNull() } }
            .maxOrNull()
        if (latestNonOcr != null) return latestNonOcr.toString()
        return pages
            .mapNotNull { p -> p.hlcOcrHash?.let { runCatching { Hlc.parse(it) }.getOrNull() } }
            .maxOrNull()
            ?.toString()
    }

    // --- Signature library + placements ---

    /** Saves a new signature asset (drawn or imported) — PNG bytes written flat under `.scandoc/signatures/`, content-addressed. */
    suspend fun createSignature(name: String, pngBytes: ByteArray): SignatureEntity {
        ensureHlcSeeded()
        val id = UUID.randomUUID().toString()
        val blobHash8 = md5Hex8(pngBytes)
        val signaturesDir = scandocPaths.getOrCreateSignaturesDir(rootUri())
        atomicWriter.writePageAtomicallyUnder(signaturesDir, buildSignatureFileName(id, blobHash8), "image/png", pngBytes)
        val hlc = hlcClock.local()
        emitAndApply(Op.Upsert(EntityType.signature, id, hlc.toString(), deviceId, mapOf(
            "name" to JsonPrimitive(name),
            "blobHash" to JsonPrimitive(blobHash8),
        )))
        return signatureDao.getById(id)!!
    }

    /**
     * Deletes a saved signature asset AND cascades to every placement referencing it — a
     * deliberate exception to this file's usual non-cascading soft-delete convention (Folder/
     * Document/Page): there's no "undelete a signature" recovery flow, and a placement left
     * pointing at a gone signature would just render broken, which is strictly worse.
     */
    suspend fun softDeleteSignature(id: String) {
        ensureHlcSeeded()
        emitAndApply(Op.Delete(EntityType.signature, id, hlcClock.local().toString(), deviceId))
        for (placement in signaturePlacementDao.forSignature(id)) removePlacement(placement.id)
    }

    fun observeSignatures(): Flow<List<SignatureEntity>> = signatureDao.observeAll()

    suspend fun getSignature(id: String): SignatureEntity? = signatureDao.getById(id)

    /** Resolves a signature's PNG file for display (Coil/AsyncImage) — mirrors [resolvePageUri], null if not present locally yet. */
    suspend fun resolveSignatureUri(signature: SignatureEntity): Uri? {
        if (signature.blobHash.isBlank()) return null
        val root = safRootRepository.readyRootUri() ?: return null
        val signaturesDir = scandocPaths.getOrCreateSignaturesDir(root)
        return findChildDocumentUri(context, root, signaturesDir, buildSignatureFileName(signature.id, signature.blobHash))
    }

    /** Reads a signature's current PNG bytes (flat, content-addressed — no per-document folder involved). */
    suspend fun resolveSignatureBytesOrNull(signature: SignatureEntity): ByteArray? {
        if (signature.blobHash.isBlank()) return null
        return runCatching {
            val signaturesDir = scandocPaths.getOrCreateSignaturesDir(rootUri())
            val fileUri = findChildDocumentUri(context, rootUri(), signaturesDir, buildSignatureFileName(signature.id, signature.blobHash))
                ?: return@runCatching null
            context.contentResolver.openInputStream(fileUri)?.use { it.readBytes() }
        }.getOrNull()
    }

    /** Writes a peer's fetched signature PNG bytes after verifying content hash — mirrors [writeFetchedPageBytes]. */
    suspend fun writeFetchedSignatureBytes(signature: SignatureEntity, bytes: ByteArray) {
        if (signature.blobHash.isBlank()) return
        check(md5Hex8(bytes).equals(signature.blobHash, ignoreCase = true)) { "Downloaded signature hash mismatch for ${signature.id}" }
        val signaturesDir = scandocPaths.getOrCreateSignaturesDir(rootUri())
        atomicWriter.writePageAtomicallyUnder(signaturesDir, buildSignatureFileName(signature.id, signature.blobHash), "image/png", bytes)
        signatureDao.markBlobUploaded(signature.id, signature.blobHash)
    }

    suspend fun addPlacement(pageId: String, signatureId: String, centerXNorm: Float, centerYNorm: Float, scale: Float, rotationDegrees: Float): SignaturePlacementEntity {
        ensureHlcSeeded()
        val id = UUID.randomUUID().toString()
        val hlc = hlcClock.local()
        emitAndApply(Op.Upsert(EntityType.signaturePlacement, id, hlc.toString(), deviceId, mapOf(
            "pageId" to JsonPrimitive(pageId),
            "signatureId" to JsonPrimitive(signatureId),
            "centerXNorm" to JsonPrimitive(centerXNorm),
            "centerYNorm" to JsonPrimitive(centerYNorm),
            "scale" to JsonPrimitive(scale),
            "rotationDegrees" to JsonPrimitive(rotationDegrees),
        )))
        return signaturePlacementDao.getById(id)!!
    }

    suspend fun updatePlacement(id: String, centerXNorm: Float, centerYNorm: Float, scale: Float, rotationDegrees: Float) {
        signaturePlacementDao.getById(id) ?: return
        ensureHlcSeeded()
        val hlc = hlcClock.local()
        emitAndApply(listOfNotNull(
            genesisOpIfNeeded(EntityType.signaturePlacement, id),
            Op.Upsert(EntityType.signaturePlacement, id, hlc.toString(), deviceId, mapOf(
                "centerXNorm" to JsonPrimitive(centerXNorm),
                "centerYNorm" to JsonPrimitive(centerYNorm),
                "scale" to JsonPrimitive(scale),
                "rotationDegrees" to JsonPrimitive(rotationDegrees),
            )),
        ))
    }

    suspend fun removePlacement(id: String) {
        ensureHlcSeeded()
        emitAndApply(Op.Delete(EntityType.signaturePlacement, id, hlcClock.local().toString(), deviceId))
    }

    fun observePlacementsForPage(pageId: String): Flow<List<SignaturePlacementEntity>> = signaturePlacementDao.observeForPage(pageId)

    suspend fun getPlacement(id: String): SignaturePlacementEntity? = signaturePlacementDao.getById(id)

    private suspend fun rootUri() = safRootRepository.readyRootUri() ?: error("No SAF root configured")

    private suspend fun documentFolderSegments(doc: DocumentEntity): List<String> =
        documentFolderSegments(folderDao, doc)

    private suspend fun folderPathSegments(folderId: String?): List<String> =
        folderPathSegments(folderDao, folderId)

    /** Recursively collects up to [limit] Document cover pages (newest modified first) — bounded depth. */
    private suspend fun folderThumbnails(folderId: String, limit: Int = 3, depth: Int = 0): List<PageEntity> {
        if (depth > MAX_THUMBNAIL_RECURSION_DEPTH || limit <= 0) return emptyList()
        val out = mutableListOf<PageEntity>()
        val docs = documentDao.observeInFolder(folderId).first().sortedByDescending { it.modifiedAt }
        for (doc in docs) {
            pageDao.firstPage(doc.id)?.let {
                out += it
                if (out.size >= limit) return out
            }
        }
        for (subfolder in folderDao.observeChildren(folderId).first()) {
            out += folderThumbnails(subfolder.id, limit - out.size, depth + 1)
            if (out.size >= limit) return out.take(limit)
        }
        return out
    }

    private suspend fun ensureHlcSeeded() = hlcClock.ensureSeeded { metaDao.get(deviceId)?.lastHlc?.let(Hlc::parse) }

    private suspend fun emitAndApply(op: Op) = emitAndApply(listOf(op))

    private suspend fun emitAndApply(ops: List<Op>) {
        for (op in ops) opLogDao.insert(OpLogEntity(json = opJson.encodeToString(Op.serializer(), op), synced = false, entityId = op.id))
        opLogApplier.materializeAndApply()
        syncTrigger.requestExpeditedDebounced() // SPEC.md §7: page captured/edited/deleted -> expedited sync, debounced
    }

    /**
     * SPEC.md §8's per-field LWW means a PARTIAL op (rename, reorder) on a
     * row this device never emitted a full-field op for (every pre-Batch-9
     * dev/test row today) would materialize with the untouched fields
     * simply missing, corrupting the row on every device except this one.
     * Fix: synthesize a full-field baseline stamped `Hlc(0,0,dev)` — the
     * lowest possible Hlc, so any real op trivially outranks it — before
     * the real partial op. `createFolder`/`createDocument`/`commitPage`
     * never need this, they always emit full-field ops already. Delete ops
     * carry no fields to corrupt, so soft-deletes don't need this either.
     */
    private suspend fun genesisOpIfNeeded(entityType: EntityType, id: String): Op.Upsert? {
        val zeroHlc = Hlc(0, 0, deviceId).toString()
        return when (entityType) {
            EntityType.folder -> {
                val row = folderDao.getById(id) ?: return null
                if (listOfNotNull(row.hlcName, row.hlcParentId, row.hlcRank, row.hlcDeleted).isNotEmpty()) return null
                Op.Upsert(EntityType.folder, id, zeroHlc, deviceId, mapOf(
                    "name" to JsonPrimitive(row.name),
                    "parentId" to (row.parentId?.let(::JsonPrimitive) ?: JsonNull),
                    "rank" to JsonPrimitive(row.rank),
                ))
            }
            EntityType.document -> {
                val row = documentDao.getById(id) ?: return null
                if (listOfNotNull(row.hlcName, row.hlcParentId, row.hlcRank, row.hlcDeleted).isNotEmpty()) return null
                Op.Upsert(EntityType.document, id, zeroHlc, deviceId, mapOf(
                    "name" to JsonPrimitive(row.name),
                    "parentId" to (row.parentId?.let(::JsonPrimitive) ?: JsonNull),
                    "rank" to JsonPrimitive(row.rank),
                ))
            }
            EntityType.page -> {
                val row = pageDao.getById(id) ?: return null
                if (listOfNotNull(row.hlcDocId, row.hlcBlobHash, row.hlcRank, row.hlcMode, row.hlcOcrHash, row.hlcDeleted).isNotEmpty()) return null
                Op.Upsert(EntityType.page, id, zeroHlc, deviceId, mapOf(
                    "docId" to JsonPrimitive(row.docId),
                    "blobHash" to JsonPrimitive(row.blobHash),
                    "imageFormat" to JsonPrimitive(row.imageFormat),
                    "prevBlobHash" to (row.prevBlobHash?.let(::JsonPrimitive) ?: JsonNull),
                    "rank" to JsonPrimitive(row.rank),
                    "width" to JsonPrimitive(row.width),
                    "height" to JsonPrimitive(row.height),
                    "mode" to JsonPrimitive(row.enhanceMode),
                    "ocrHash" to (row.ocrHash?.let(::JsonPrimitive) ?: JsonNull),
                ))
            }
            EntityType.signature -> {
                val row = signatureDao.getById(id) ?: return null
                if (listOfNotNull(row.hlcName, row.hlcBlobHash, row.hlcDeleted).isNotEmpty()) return null
                Op.Upsert(EntityType.signature, id, zeroHlc, deviceId, mapOf(
                    "name" to JsonPrimitive(row.name),
                    "blobHash" to JsonPrimitive(row.blobHash),
                ))
            }
            EntityType.signaturePlacement -> {
                val row = signaturePlacementDao.getById(id) ?: return null
                if (listOfNotNull(
                        row.hlcPageId, row.hlcSignatureId, row.hlcCenterXNorm,
                        row.hlcCenterYNorm, row.hlcScale, row.hlcRotationDegrees, row.hlcDeleted,
                    ).isNotEmpty()
                ) {
                    return null
                }
                Op.Upsert(EntityType.signaturePlacement, id, zeroHlc, deviceId, mapOf(
                    "pageId" to JsonPrimitive(row.pageId),
                    "signatureId" to JsonPrimitive(row.signatureId),
                    "centerXNorm" to JsonPrimitive(row.centerXNorm),
                    "centerYNorm" to JsonPrimitive(row.centerYNorm),
                    "scale" to JsonPrimitive(row.scale),
                    "rotationDegrees" to JsonPrimitive(row.rotationDegrees),
                ))
            }
        }
    }

    private companion object {
        const val MAX_THUMBNAIL_RECURSION_DEPTH = 8
    }
}

private val SEARCH_DIACRITICS_REGEX = Regex("\\p{Mn}+")
private val SEARCH_WORD_REGEX = Regex("\\S+")

internal fun normalizeDevanagariDigits(s: String): String {
    var changed = false
    for (ch in s) {
        if (ch in '\u0966'..'\u096F') {
            changed = true
            break
        }
    }
    if (!changed) return s
    val sb = StringBuilder(s.length)
    for (ch in s) {
        sb.append(if (ch in '\u0966'..'\u096F') ('0' + (ch - '\u0966')) else ch)
    }
    return sb.toString()
}

private fun normalizeSearchToken(s: String): String =
    Normalizer.normalize(normalizeDevanagariDigits(s), Normalizer.Form.NFD)
        .replace(SEARCH_DIACRITICS_REGEX, "")
        .lowercase(Locale.ROOT)

private fun normalizedRectOverlapRatio(a: NormalizedRect, b: NormalizedRect): Float {
    val minArea = minOf(a.width * a.height, b.width * b.height)
    if (minArea <= 0f) return 0f
    val iw = (minOf(a.left + a.width, b.left + b.width) - maxOf(a.left, b.left)).coerceAtLeast(0f)
    val ih = (minOf(a.top + a.height, b.top + b.height) - maxOf(a.top, b.top)).coerceAtLeast(0f)
    return (iw * ih) / minArea
}

internal fun computeSearchHighlightRects(
    blocks: List<OcrBlock>,
    query: String,
    sampledWidth: Int,
    sampledHeight: Int,
): List<NormalizedRect> {
    if (sampledWidth <= 0 || sampledHeight <= 0) return emptyList()
    val tokens = query.trim()
        .split(Regex("\\s+"))
        .map { normalizeSearchToken(it) }
        .filter { it.isNotEmpty() }
        .distinct()
    if (tokens.isEmpty()) return emptyList()

    val candidates = mutableListOf<NormalizedRect>()
    for (block in blocks) {
        if (block.words.isNotEmpty()) {
            for (word in block.words) {
                val normWord = normalizeSearchToken(word.text)
                if (tokens.none { normWord.contains(it) }) continue
                val (wl, wt, ww, wh) = word.rect.takeIf { it.size == 4 } ?: continue
                if (ww <= 0 || wh <= 0) continue
                candidates.add(
                    NormalizedRect(
                        left = (wl / sampledWidth.toFloat()).coerceIn(0f, 1f),
                        top = (wt / sampledHeight.toFloat()).coerceIn(0f, 1f),
                        width = (ww / sampledWidth.toFloat()).coerceIn(0f, 1f),
                        height = (wh / sampledHeight.toFloat()).coerceIn(0f, 1f),
                    ),
                )
            }
            continue
        }
        val (left, top, w, h) = block.rect.takeIf { it.size == 4 } ?: continue
        if (w <= 0 || h <= 0) continue
        val lines = block.text.split(Regex("\\r?\\n"))
        if (lines.isEmpty()) continue
        val lineCount = lines.size
        val lineH = h / lineCount.toFloat()
        val maxLineLen = if (lineCount > 1) lines.maxOf { it.length }.coerceAtLeast(1) else 0
        for ((lineIdx, line) in lines.withIndex()) {
            if (line.isBlank()) continue
            val lineTop = top + (lineIdx.toFloat() / lineCount) * h
            val denomLen = if (lineCount > 1) maxLineLen else line.length.coerceAtLeast(1)
            val charW = w.toFloat() / denomLen
            val cushion = (charW * 0.15f).coerceAtMost(2f)
            for (wordMatch in SEARCH_WORD_REGEX.findAll(line)) {
                val normWord = normalizeSearchToken(wordMatch.value)
                if (tokens.none { normWord.contains(it) }) continue
                val wordStart = wordMatch.range.first
                val wordEnd = wordMatch.range.last + 1
                val rawLeft = (left + (wordStart.toFloat() / denomLen) * w - cushion)
                    .coerceIn(left.toFloat(), (left + w).toFloat())
                val rawRight = (left + (wordEnd.toFloat() / denomLen) * w + cushion)
                    .coerceIn(rawLeft, (left + w).toFloat())
                val rawW = (rawRight - rawLeft).coerceAtLeast(1f)
                candidates.add(
                    NormalizedRect(
                        left = (rawLeft / sampledWidth.toFloat()).coerceIn(0f, 1f),
                        top = (lineTop / sampledHeight.toFloat()).coerceIn(0f, 1f),
                        width = (rawW / sampledWidth.toFloat()).coerceIn(0f, 1f),
                        height = (lineH / sampledHeight.toFloat()).coerceIn(0f, 1f),
                    ),
                )
            }
        }
    }

    val kept = mutableListOf<NormalizedRect>()
    for (rect in candidates) {
        if (kept.none { normalizedRectOverlapRatio(it, rect) >= 0.50f }) {
            kept.add(rect)
        }
    }
    return kept
}

/**
 * Safety guard against mass-deleting user scan directories when Room DB and
 * op log are unexpectedly empty.
 */
internal fun shouldSkipOrphanFolderDelete(dbLooksEmpty: Boolean, dir: File): Boolean =
    dbLooksEmpty && dir.name.contains('~') && dir.listFiles().orEmpty().isNotEmpty()
