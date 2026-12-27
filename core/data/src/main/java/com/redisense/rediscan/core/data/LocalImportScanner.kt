package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.storage.SafRootRepository
import com.redisense.rediscan.core.sync.EntityType
import com.redisense.rediscan.core.sync.MaterializedState
import com.redisense.rediscan.core.sync.Materializer
import com.redisense.rediscan.core.sync.Op
import com.redisense.rediscan.core.sync.decodeJsonl
import com.redisense.rediscan.core.sync.opJson
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class ImportPreview(
    val ops: List<Op>,
    val cursorAdvances: Map<String, Long>,
    val newDocumentCount: Int,
    val newPageCount: Int,
)

/**
 * SPEC.md §11 "the pasted folder — must work" / build-order step 16. The
 * device never writes local `.scandoc/log/` segment files itself (see
 * [SyncEngine][com.redisense.rediscan.core.sync.SyncEngine].push — segments
 * only ever get pushed straight to the remote provider) — so any segment
 * file found under the local root arrived from an external source: a cloud
 * download, a USB copy off an old phone, a file-level backup restore. Zero
 * network needed to import it; every blob it references is already
 * physically present in the document folders (zero download).
 */
class LocalImportScanner @Inject constructor(
    private val safRootRepository: SafRootRepository,
    private val opLogDao: OpLogDao,
    private val opLogApplier: OpLogApplier,
    private val peerCursorDao: PeerCursorDao,
    private val pageDao: PageDao,
    private val repository: ScanLibraryRepository,
) {
    suspend fun scanForImport(): ImportPreview? = withContext(Dispatchers.IO) {
        val root = safRootRepository.readyRootUri() ?: return@withContext null
        val rootDir = File(requireNotNull(root.path))
        val canonicalRootPrefix = rootDir.canonicalFile.path + File.separator
        val logDir = File(rootDir, ".scandoc/log")
        if (java.nio.file.Files.isSymbolicLink(logDir.toPath()) || !logDir.isDirectory) return@withContext null
        if (!logDir.canonicalFile.path.startsWith(canonicalRootPrefix)) return@withContext null

        val candidateOps = mutableListOf<Op>()
        val cursorAdvances = mutableMapOf<String, Long>()
        for (deviceDir in logDir.listFiles { f -> f.isDirectory && !java.nio.file.Files.isSymbolicLink(f.toPath()) }.orEmpty()) {
            if (!deviceDir.canonicalFile.path.startsWith(canonicalRootPrefix)) continue
            val deviceId = deviceDir.name
            val lastSeq = peerCursorDao.getLastSeq(deviceId) ?: 0L
            val files = deviceDir.listFiles { f -> f.isFile && !java.nio.file.Files.isSymbolicLink(f.toPath()) && f.extension == "jsonl" }.orEmpty()
                .filter { it.canonicalFile.path.startsWith(canonicalRootPrefix) }
                .mapNotNull { f -> f.nameWithoutExtension.toLongOrNull()?.let { it to f } }
                .sortedBy { it.first }
            // CONTIGUOUS only, starting at lastSeq+1 — a gap (files 1,2,5 present) must stop
            // at the gap and retry the tail on a later scan, never skip past it permanently.
            // Advancing straight to 5 would make a later paste containing the missing 3,4
            // silently, permanently unimportable (seq > lastSeq would filter them out forever).
            var expected = lastSeq + 1
            val contiguous = mutableListOf<File>()
            for ((seq, file) in files) {
                if (seq < expected) continue
                if (seq != expected) break
                contiguous += file
                expected++
            }
            if (contiguous.isEmpty()) continue
            for (file in contiguous) candidateOps += decodeJsonl(file.readText())
            cursorAdvances[deviceId] = expected - 1
        }
        if (candidateOps.isEmpty()) return@withContext null

        val existingOps = opLogDao.getAll().map { opJson.decodeFromString(Op.serializer(), it.json) }
        val existingIds = nonDeletedIds(Materializer.materialize(existingOps))
        val mergedIds = nonDeletedIds(Materializer.materialize(existingOps + candidateOps))
        ImportPreview(
            ops = candidateOps,
            cursorAdvances = cursorAdvances,
            newDocumentCount = (mergedIds.first - existingIds.first).size,
            newPageCount = (mergedIds.second - existingIds.second).size,
        )
    }

    suspend fun commitImport(preview: ImportPreview) = withContext(Dispatchers.IO) {
        // synced = true — same I1 reasoning as RoomOpLogPort.recordIncomingOps: this device
        // didn't originate these ops, must never claim authorship by re-pushing them under its
        // own segment path. Accepted limitation: if the pasted folder's origin never itself
        // reached Drive (pure-offline USB/backup), these ops stay local-only forever — only the
        // raw blob bytes propagate to Drive later (via the reconciliation below + pushBlobs'
        // sweep), not the op-log facts describing what they are.
        // ponytail: sneakernet-ops-to-Drive propagation under a synthesized identity is a real
        // generalization, deliberately left for a future batch, not silently assumed to work.
        for (op in preview.ops) {
            opLogDao.insert(OpLogEntity(json = opJson.encodeToString(Op.serializer(), op), synced = true, entityId = op.id))
        }
        opLogApplier.materializeAndApply()
        for ((deviceId, seq) in preview.cursorAdvances) peerCursorDao.upsert(PeerCursorEntity(deviceId, seq))

        // Reconcile sizeBytes/blobUploaded — iterate the MERGED MATERIALIZED STATE's page ids,
        // not preview.ops' ids: synthesizeConflictCopies (Materializer) can mint a NEW page id
        // for a losing branch that never appears in preview.ops directly. A conflict-copy row's
        // on-disk file is still named with the ORIGINAL page's id (fields["conflictOf"]), not
        // the synthesized id, so the lookup must use that original id.
        val finalState = Materializer.materialize(opLogDao.getAll().map { opJson.decodeFromString(Op.serializer(), it.json) })
        for (entity in finalState.entities.values) {
            if (entity.entityType != EntityType.page || entity.deleted) continue
            val page = pageDao.getById(entity.id) ?: continue
            if (page.sizeBytes > 0) continue
            val lookupId = (entity.fields["conflictOf"] as? JsonPrimitive)?.contentOrNull ?: page.id
            // op exists but blob genuinely absent — stays peer-only/fetchable-on-demand
            val bytes = repository.readPageBytesOrNull(page.copy(id = lookupId)) ?: continue
            pageDao.upsert(page.copy(sizeBytes = bytes.size.toLong(), blobUploaded = false))
        }
    }

    private fun nonDeletedIds(state: MaterializedState): Pair<Set<String>, Set<String>> {
        val docs = state.entities.values.filter { it.entityType == EntityType.document && !it.deleted }.map { it.id }.toSet()
        val pages = state.entities.values.filter { it.entityType == EntityType.page && !it.deleted }.map { it.id }.toSet()
        return docs to pages
    }
}
