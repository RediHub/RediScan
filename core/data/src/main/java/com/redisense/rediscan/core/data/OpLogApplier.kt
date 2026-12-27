package com.redisense.rediscan.core.data

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.redisense.rediscan.core.storage.SafRootRepository
import com.redisense.rediscan.core.sync.EntityType
import com.redisense.rediscan.core.sync.MaterializedEntity
import com.redisense.rediscan.core.sync.MaterializedState
import com.redisense.rediscan.core.sync.Materializer
import com.redisense.rediscan.core.sync.Op
import com.redisense.rediscan.core.sync.isPurged
import com.redisense.rediscan.core.sync.opJson
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The single write path from the op log into Room, for BOTH local mutations
 * and remote pulled ops — both route through `Materializer.materialize(all
 * ops)` then here, so a fresh device replaying full history converges to
 * the exact same rows as the device that originated them.
 *
 * Writes the WHOLE materialized state every pass, not just the entity ids
 * named by the triggering op — Materializer's own side effects (orphan
 * reparenting, conflict-copy synthesis) touch/create other ids that no
 * triggering op ever named.
 * // ponytail: full-map write every apply, revisit only if checkpoints
 * (a much later SPEC phase) ever make it measurably slow.
 */
class OpLogApplier @Inject constructor(
    private val opLogDao: OpLogDao,
    private val folderDao: FolderDao,
    private val documentDao: DocumentDao,
    private val pageDao: PageDao,
    private val signatureDao: SignatureDao,
    private val signaturePlacementDao: SignaturePlacementDao,
    private val database: RediScanDatabase,
    private val safRootRepository: SafRootRepository,
    private val pendingRemoteMoveDao: PendingRemoteMoveDao,
    private val remoteIndexDao: RemoteIndexDao,
    private val tombstoneDao: TombstoneDao,
    private val pageFtsDao: PageFtsDao,
) {
    suspend fun materializeAndApply() {
        val ops = opLogDao.getAll().map { opJson.decodeFromString(Op.serializer(), it.json) }
        applyState(Materializer.materialize(ops))
    }

    // useWriterConnection { immediateTransaction { } }, not withTransaction — a real, confirmed
    // on-device crash: withTransaction's coroutine path still falls through to the legacy
    // SupportSQLiteOpenHelper (getOpenHelper()/beginTransaction()), which DatabaseModule's
    // BundledSQLiteDriver (needed for guaranteed FTS5, SPEC.md §9) explicitly disables. This is
    // Room 2.7+'s own documented driver-native equivalent.
    suspend fun applyState(state: MaterializedState) {
        // Plain read, outside the write transaction below — a purged id's superseded ops can
        // still be sitting in [state] ([purgeRow] only clears the ALREADY-synced ones, see
        // OpLogDao.deleteSyncedByEntityId's kdoc for why), which would otherwise re-upsert the row
        // straight back into Room on the very next apply pass — this is what actually stops that,
        // not [purgeRow]'s hard-delete alone.
        val tombstoned = tombstoneDao.getAllIds().toSet()
        database.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                val existingFolders = folderDao.getAllRaw().associateByTo(HashMap()) { it.id }
                val existingDocs = documentDao.getAllRaw().associateByTo(HashMap()) { it.id }
                val existingPages = pageDao.getAllRaw().associateByTo(HashMap()) { it.id }
                val existingSignatures = signatureDao.getAllRaw().associateByTo(HashMap()) { it.id }
                val existingPlacements = signaturePlacementDao.getAllRaw().associateByTo(HashMap()) { it.id }

                // Upsert folders parent-before-child so newly-synced parents exist in Room
                // before any child folder/document resolves its directory path segments.
                val liveFolders = state.entities.values.filter {
                    it.id !in tombstoned && !it.isPurged && it.entityType == EntityType.folder
                }
                val orderedFolders = orderFoldersTopologically(liveFolders)
                for (entity in orderedFolders) {
                    val existing = existingFolders[entity.id]
                    val updated = buildFolderEntity(entity, existing)
                    if (existing != null) {
                        relocateDirIfMoved(existing.id, existing.name, existing.parentId, updated.name, updated.parentId)
                    }
                    if (updated != existing) {
                        folderDao.upsert(updated)
                        existingFolders[entity.id] = updated
                    }
                }

                val pageEditMaxHlcByDoc = HashMap<String, Long>()
                for (entity in state.entities.values) {
                    if (entity.id in tombstoned || entity.isPurged || entity.entityType != EntityType.page) continue
                    val docId = entity.fields["docId"].stringOrNull() ?: existingPages[entity.id]?.docId ?: continue
                    val pageMaxMillis = computePageEditMaxHlcMillis(entity)
                    if (pageMaxMillis > 0L) {
                        val prev = pageEditMaxHlcByDoc[docId] ?: 0L
                        if (pageMaxMillis > prev) pageEditMaxHlcByDoc[docId] = pageMaxMillis
                    }
                }
                val upsertedDocIds = HashSet<String>()

                for (entity in state.entities.values) {
                    if (entity.id in tombstoned) continue
                    if (entity.isPurged) {
                        purgeRow(entity)
                        continue
                    }
                    when (entity.entityType) {
                        EntityType.folder -> Unit // already applied above in parent-before-child order
                        EntityType.document -> {
                            upsertedDocIds += entity.id
                            val existing = existingDocs[entity.id]
                            val updated = buildDocumentEntity(entity, existing, pageEditMaxHlcByDoc[entity.id] ?: 0L)
                            if (existing != null) {
                                relocateDirIfMoved(existing.id, existing.name, existing.parentId, updated.name, updated.parentId)
                            }
                            if (updated != existing) {
                                documentDao.upsert(updated)
                                existingDocs[entity.id] = updated
                            }
                        }
                        EntityType.page -> {
                            val existing = existingPages[entity.id]
                            val updated = buildPageEntity(entity, existing)
                            if (updated != existing) {
                                pageDao.upsert(updated)
                                existingPages[entity.id] = updated
                            }
                        }
                        EntityType.signature -> {
                            val existing = existingSignatures[entity.id]
                            val updated = buildSignatureEntity(entity, existing)
                            if (updated != existing) {
                                signatureDao.upsert(updated)
                                existingSignatures[entity.id] = updated
                            }
                        }
                        EntityType.signaturePlacement -> {
                            val existing = existingPlacements[entity.id]
                            val updated = buildSignaturePlacementEntity(entity, existing)
                            if (updated != existing) {
                                signaturePlacementDao.upsert(updated)
                                existingPlacements[entity.id] = updated
                            }
                        }
                    }
                }

                // Fallback: if a page op arrived for a document not present in state.entities, still advance its modifiedAt.
                for ((docId, pageMaxMillis) in pageEditMaxHlcByDoc) {
                    if (docId in upsertedDocIds || docId in tombstoned) continue
                    val existing = existingDocs[docId] ?: continue
                    if (pageMaxMillis > existing.modifiedAt) {
                        val updated = existing.copy(modifiedAt = pageMaxMillis)
                        documentDao.upsert(updated)
                        existingDocs[docId] = updated
                    }
                }

                // Clean up an empty synthetic "Recovered" folder when no orphans reference it.
                if (com.redisense.rediscan.core.sync.RECOVERED_FOLDER_ID !in state.entities &&
                    existingFolders.containsKey(com.redisense.rediscan.core.sync.RECOVERED_FOLDER_ID)
                ) {
                    folderDao.hardDelete(com.redisense.rediscan.core.sync.RECOVERED_FOLDER_ID)
                }
            }
        }
    }

    private fun orderFoldersTopologically(folders: List<MaterializedEntity>): List<MaterializedEntity> {
        val byId = folders.associateBy { it.id }
        val result = ArrayList<MaterializedEntity>(folders.size)
        val visited = HashSet<String>(folders.size)
        val visiting = HashSet<String>()
        fun visit(folder: MaterializedEntity) {
            if (folder.id in visited || !visiting.add(folder.id)) return
            val parentId = folder.effectiveParentId ?: folder.fields["parentId"].stringOrNull()
            if (parentId != null) {
                byId[parentId]?.let(::visit)
            }
            visiting.remove(folder.id)
            visited.add(folder.id)
            result.add(folder)
        }
        for (folder in folders) visit(folder)
        return result
    }

    /**
     * A folder/document rename or move (reparent) only ever touches `name`/`parentId` columns —
     * nothing physically relocates the on-disk directory those changes imply, so the very next
     * path resolution (read OR write) recomputes a different segment string, finds nothing there,
     * and silently `mkdirs()`s a fresh empty directory while the real files stay stranded in the
     * old one. This is the single chokepoint both a local rename/move (`ScanLibraryRepository`)
     * and a remote-synced one (`SyncEngine` → here, via the exact same `applyState`) pass through,
     * so fixing it here covers both origins in one place.
     *
     * Guarded by "new dir doesn't exist yet" so a retry after a crash between the physical move
     * and the DB commit (transaction rolled back, old row still on disk-old values) is a no-op the
     * second time: the old dir is already gone (moved away), so `oldDir.exists()` is false.
     *
     * Also queues the identical move remotely ([PendingRemoteMoveEntity], drained by
     * [com.redisense.rediscan.core.sync.SyncEngine]'s `pushRemoteMoves`) — unconditionally, not
     * gated on whether the local dir existed here: a page already uploaded before this rename
     * needs its remote copy moved regardless of what this particular device's local SAF tree
     * currently looks like.
     */
    private suspend fun relocateDirIfMoved(id: String, oldName: String, oldParentId: String?, newName: String, newParentId: String?) {
        if (oldName == newName && oldParentId == newParentId) return
        val oldSegments = dirSegmentsForOrNull(folderDao, id, oldName, oldParentId) ?: return
        val newSegments = dirSegmentsForOrNull(folderDao, id, newName, newParentId) ?: return
        if (oldSegments == newSegments) return
        val oldRel = oldSegments.joinToString("/")
        val newRel = newSegments.joinToString("/")
        // Only rewrite RemoteIndex on peer-pulled renames; originating devices let provider.move()
        // rewrite RemoteIndex after the remote move executes so cached remoteIds stay resolvable.
        if (pendingRemoteMoveDao.getAll().none { it.fromPath == oldRel }) {
            val oldFull = "RediScanApp/$oldRel"
            val newFull = "RediScanApp/$newRel"
            remoteIndexDao.rewriteExactPath("gdrive", oldFull, newFull)
            remoteIndexDao.rewritePathPrefix("gdrive", "$oldFull/", "$newFull/")
            remoteIndexDao.rewriteWebDavExactPath("nextcloud", oldFull, newFull)
            remoteIndexDao.rewriteWebDavPathPrefix("nextcloud", "$oldFull/", "$newFull/")
        }
        val root = safRootRepository.readyRootUri() ?: return
        withContext(Dispatchers.IO) {
            val rootDir = File(requireNotNull(root.path) { "Not a file:// Uri: $root" })
            val canonicalRootPrefix = rootDir.canonicalFile.path + File.separator
            val oldDir = oldSegments.fold(rootDir) { d, s -> File(d, s) }
            val newDir = newSegments.fold(rootDir) { d, s -> File(d, s) }
            if (!oldDir.canonicalFile.path.startsWith(canonicalRootPrefix) ||
                !newDir.canonicalFile.path.startsWith(canonicalRootPrefix)
            ) {
                return@withContext
            }
            if (oldDir.exists() && !newDir.exists()) {
                newDir.parentFile?.mkdirs()
                oldDir.renameTo(newDir)
            }
        }
    }

    /**
     * Trash purge sweep, applied on EVERY device — permanently removes the entity's Room row. Runs
     * from [applyState], so it fires identically whether the purge was made here or pulled from a
     * peer's segment: purge used to be a purely local action, which is why an item permanently
     * deleted on one phone sat in every other phone's Trash until that phone's own retention
     * window expired. See [ScanLibraryRepository.emitPurge] for how the purge itself is expressed
     * as an ordinary op pair.
     *
     * The guard against a concurrent restore is [MaterializedEntity.isPurged]'s `deleted` half,
     * evaluated on merged CRDT state — strictly stronger than the `deleted = 1` SQL guard the
     * DAOs used to carry, which could only see this device's last-applied row and would leave a
     * peer's purge silently unapplied (row surviving with `deleted = 0`, i.e. the purged document
     * reappearing in the LIBRARY) whenever the purge and the delete arrived in the same pass.
     * Callers must delete the entity's on-disk blob files (if any) BEFORE the purge op is emitted
     * — same crash-safety ordering as everywhere else in this codebase that writes files then
     * rows. A peer's pulled purge has no such call site; its now-orphaned local files are swept by
     * [ScanLibraryRepository.cleanupOrphanedFiles]/`cleanupOrphanedFolders` on the next launch.
     *
     * Op-log cleanup only ever clears already-SYNCED rows ([OpLogDao.deleteSyncedByEntityId] —
     * NOT the old `deleteByEntityId`, see its kdoc for the exact data-loss this fixed: purging
     * right after a soft-delete, before that delete op ever synced, silently erased it, so the
     * remote and every peer never learned the entity was even deleted, let alone purged). Any
     * still-unsynced op for this id survives purge and reaches the remote via the NORMAL push
     * path on the next sync — including the purge op pair itself, which is exactly how peers
     * find out. [TombstoneEntity] is what stops this device from re-materializing the row back
     * into existence once those surviving ops get replayed by a later [applyState] pass.
     */
    private suspend fun purgeRow(entity: MaterializedEntity) {
        when (entity.entityType) {
            EntityType.folder -> folderDao.hardDelete(entity.id)
            EntityType.document -> {
                for (page in pageDao.allPagesAnyState(entity.id)) {
                    pageFtsDao.delete(page.id)
                }
                documentDao.hardDelete(entity.id)
            }
            EntityType.page -> {
                pageFtsDao.delete(entity.id)
                pageDao.hardDelete(entity.id)
            }
            // Signatures/placements have no Trash UI and so no purge path — nothing can set the
            // marker on them. Ignored rather than handled, so a hand-crafted op can't wipe one.
            EntityType.signature, EntityType.signaturePlacement -> return
        }
        purgeOpLogAndTombstone(entity.id, entity.entityType)
    }

    private suspend fun purgeOpLogAndTombstone(id: String, entityType: EntityType) {
        opLogDao.deleteSyncedByEntityId(id)
        tombstoneDao.insert(TombstoneEntity(entityId = id, entityType = entityType.name, hlc = "", deletedAt = System.currentTimeMillis()))
    }
}

private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.longOrNull(): Long? = (this as? JsonPrimitive)?.longOrNull
private fun JsonElement?.intOrNull(): Int? = (this as? JsonPrimitive)?.intOrNull
private fun JsonElement?.floatOrNull(): Float? = (this as? JsonPrimitive)?.floatOrNull

/** Absent key = never touched by any op, keep existing; present-but-null key = explicit unset (e.g. root). */
private fun MaterializedEntity.stringFieldOrExisting(key: String, existing: String?): String? =
    if (fields.containsKey(key)) fields[key].stringOrNull() else existing

fun buildFolderEntity(entity: MaterializedEntity, existing: FolderEntity?): FolderEntity = FolderEntity(
    id = entity.id,
    name = entity.fields["name"].stringOrNull() ?: existing?.name ?: "",
    // effectiveParentId (§8.7 orphan reparenting) takes precedence when set — see
    // MaterializedEntity's doc comment on why that's kept separate from `fields["parentId"]`.
    parentId = entity.effectiveParentId ?: entity.stringFieldOrExisting("parentId", existing?.parentId),
    // Defensive fallback: RECOVERED_FOLDER_ID's synthesized rank is the string "a0", not a Long.
    rank = entity.fields["rank"].longOrNull() ?: existing?.rank ?: 0L,
    deleted = entity.deleted,
    hlcName = entity.fieldHlcs["name"]?.toString() ?: existing?.hlcName,
    hlcParentId = entity.fieldHlcs["parentId"]?.toString() ?: existing?.hlcParentId,
    hlcRank = entity.fieldHlcs["rank"]?.toString() ?: existing?.hlcRank,
    hlcDeleted = entity.deletedHlc?.toString() ?: existing?.hlcDeleted,
)

fun computePageEditMaxHlcMillis(entity: MaterializedEntity): Long {
    val fieldMax = entity.fieldHlcs
        .filterKeys { it != "ocrHash" }
        .values
        .maxOfOrNull { it.millis }
    return listOfNotNull(fieldMax, entity.deletedHlc?.millis).maxOrNull() ?: 0L
}

fun buildDocumentEntity(
    entity: MaterializedEntity,
    existing: DocumentEntity?,
    pageEditMaxHlcMillis: Long = 0L,
): DocumentEntity {
    val docMaxHlcMillis = listOfNotNull(
        entity.fieldHlcs.values.maxOfOrNull { it.millis },
        entity.deletedHlc?.millis,
    ).maxOrNull() ?: 0L
    return DocumentEntity(
        id = entity.id,
        name = entity.fields["name"].stringOrNull() ?: existing?.name ?: "",
        parentId = entity.effectiveParentId ?: entity.stringFieldOrExisting("parentId", existing?.parentId),
        rank = entity.fields["rank"].longOrNull() ?: existing?.rank ?: 0L,
        deleted = entity.deleted,
        createdAt = existing?.createdAt ?: (entity.fieldHlcs.values.minOfOrNull { it.millis } ?: 0L),
        // Advance modifiedAt when remote document or page edits carry a newer HLC, while preserving newer direct local writes.
        modifiedAt = maxOf(existing?.modifiedAt ?: 0L, docMaxHlcMillis, pageEditMaxHlcMillis),
        hlcName = entity.fieldHlcs["name"]?.toString() ?: existing?.hlcName,
        hlcParentId = entity.fieldHlcs["parentId"]?.toString() ?: existing?.hlcParentId,
        hlcRank = entity.fieldHlcs["rank"]?.toString() ?: existing?.hlcRank,
        hlcDeleted = entity.deletedHlc?.toString() ?: existing?.hlcDeleted,
    )
}

fun buildPageEntity(entity: MaterializedEntity, existing: PageEntity?): PageEntity {
    val blobHash = entity.fields["blobHash"].stringOrNull() ?: existing?.blobHash ?: ""
    val ocrHash = entity.stringFieldOrExisting("ocrHash", existing?.ocrHash)
    // Format belongs to the winning blob, never to an older divergent edit. Legacy clients
    // don't send this field: a newer JPEG blob from one must not inherit stale HEIC metadata.
    val format = if (entity.fields["blobHash"] == null) existing?.imageFormat ?: "JPEG"
        else if (entity.fieldHlcs["imageFormat"] == entity.fieldHlcs["blobHash"])
            entity.fields["imageFormat"].stringOrNull() ?: "JPEG" else "JPEG"
    return PageEntity(
    id = entity.id,
    docId = entity.fields["docId"].stringOrNull() ?: existing?.docId ?: "",
    blobHash = blobHash,
    imageFormat = format,
    prevBlobHash = entity.stringFieldOrExisting("prevBlobHash", existing?.prevBlobHash),
    rank = entity.fields["rank"].longOrNull() ?: existing?.rank ?: 0L,
    // No separate hlc column for width/height — always co-written with blobHash, so whichever
    // op wins blobHash naturally wins these too.
    width = entity.fields["width"].intOrNull() ?: existing?.width ?: 0,
    height = entity.fields["height"].intOrNull() ?: existing?.height ?: 0,
    enhanceMode = entity.fields["mode"].intOrNull() ?: existing?.enhanceMode ?: 0,
    ocrHash = ocrHash,
    deleted = entity.deleted,
    // Local-only: the byte count of THIS device's own copy of the blob. A page synthesized
    // purely from a remote pull has no local bytes yet (I4 violation this batch — see plan §6),
    // so 0 here; ScanLibraryRepository sets the real value directly after a local commitPage.
    sizeBytes = existing?.sizeBytes ?: 0L,
    // Local-only. Carries forward only if blobHash didn't change this pass — a new hash (retake/
    // edit) needs a fresh upload. Existing row defaults to false on first materialize (schema
    // bump backfill IS the Batch 9 backlog sweep — see Batch 10 plan §1).
    blobUploaded = if (existing != null && existing.blobHash == blobHash) existing.blobUploaded else false,
    // Local-only, same reasoning as blobUploaded — a new ocrHash (re-OCR, or first OCR
    // landing) needs a fresh sidecar upload.
    ocrSidecarUploaded = if (existing != null && existing.ocrHash == ocrHash) existing.ocrSidecarUploaded else false,
    // Always fully re-derived by Materializer.synthesizeConflictCopies each pass — no HLC needed.
    conflictOf = entity.fields["conflictOf"].stringOrNull(),
    // Must carry forward unconditionally — every op anywhere rewrites every Page row.
    conflictAcknowledged = existing?.conflictAcknowledged ?: false,
    hlcDocId = entity.fieldHlcs["docId"]?.toString() ?: existing?.hlcDocId,
    hlcBlobHash = entity.fieldHlcs["blobHash"]?.toString() ?: existing?.hlcBlobHash,
    hlcRank = entity.fieldHlcs["rank"]?.toString() ?: existing?.hlcRank,
    hlcMode = entity.fieldHlcs["mode"]?.toString() ?: existing?.hlcMode,
    hlcOcrHash = entity.fieldHlcs["ocrHash"]?.toString() ?: existing?.hlcOcrHash,
    hlcDeleted = entity.deletedHlc?.toString() ?: existing?.hlcDeleted,
    )
}

fun buildSignatureEntity(entity: MaterializedEntity, existing: SignatureEntity?): SignatureEntity {
    val blobHash = entity.fields["blobHash"].stringOrNull() ?: existing?.blobHash ?: ""
    return SignatureEntity(
        id = entity.id,
        name = entity.fields["name"].stringOrNull() ?: existing?.name ?: "",
        blobHash = blobHash,
        deleted = entity.deleted,
        hlcName = entity.fieldHlcs["name"]?.toString() ?: existing?.hlcName,
        hlcBlobHash = entity.fieldHlcs["blobHash"]?.toString() ?: existing?.hlcBlobHash,
        hlcDeleted = entity.deletedHlc?.toString() ?: existing?.hlcDeleted,
        // Local-only, same reasoning as PageEntity.blobUploaded — a new hash needs a fresh upload.
        blobUploaded = if (existing != null && existing.blobHash == blobHash) existing.blobUploaded else false,
    )
}

fun buildSignaturePlacementEntity(entity: MaterializedEntity, existing: SignaturePlacementEntity?): SignaturePlacementEntity = SignaturePlacementEntity(
    id = entity.id,
    pageId = entity.fields["pageId"].stringOrNull() ?: existing?.pageId ?: "",
    signatureId = entity.fields["signatureId"].stringOrNull() ?: existing?.signatureId ?: "",
    centerXNorm = entity.fields["centerXNorm"].floatOrNull() ?: existing?.centerXNorm ?: 0.5f,
    centerYNorm = entity.fields["centerYNorm"].floatOrNull() ?: existing?.centerYNorm ?: 0.5f,
    scale = entity.fields["scale"].floatOrNull() ?: existing?.scale ?: 1f,
    rotationDegrees = entity.fields["rotationDegrees"].floatOrNull() ?: existing?.rotationDegrees ?: 0f,
    deleted = entity.deleted,
    hlcPageId = entity.fieldHlcs["pageId"]?.toString() ?: existing?.hlcPageId,
    hlcSignatureId = entity.fieldHlcs["signatureId"]?.toString() ?: existing?.hlcSignatureId,
    hlcCenterXNorm = entity.fieldHlcs["centerXNorm"]?.toString() ?: existing?.hlcCenterXNorm,
    hlcCenterYNorm = entity.fieldHlcs["centerYNorm"]?.toString() ?: existing?.hlcCenterYNorm,
    hlcScale = entity.fieldHlcs["scale"]?.toString() ?: existing?.hlcScale,
    hlcRotationDegrees = entity.fieldHlcs["rotationDegrees"]?.toString() ?: existing?.hlcRotationDegrees,
    hlcDeleted = entity.deletedHlc?.toString() ?: existing?.hlcDeleted,
)
