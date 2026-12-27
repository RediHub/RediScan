package com.redisense.rediscan.core.sync

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/** SPEC §8.7's well-known reparent target — `.take(4) == "0000"` matches the literal `Recovered ~0000/`. */
const val RECOVERED_FOLDER_ID = "00000000-0000-0000-0000-000000000000"

/**
 * SPEC.md §8.4-§8.7 — replays a set of [Op]s into current state. Pure
 * function, no clock/IO dependency (poison-guard filtering happens in the
 * caller, see [isPoisoned]). Order-independent by construction: every step
 * below either looks at max-Hlc among a field's ops (order doesn't matter)
 * or explicitly sorts by Hlc where SPEC requires a sequential replay
 * (folder-move cycle rejection) — that's what makes shuffle-invariance
 * hold, proven by ReconcilerPropertyTest.
 *
 * [seed] — SPEC.md §11's checkpoint: a prior [MaterializedState] treated as
 * already-converged truth, with [ops] applied on top. Defaults to empty, in
 * which case behavior is identical to the pre-checkpoint, ops-only replay
 * (proven by MaterializerSeedPropertyTest's empty-seed identity case) — every
 * existing call site that never passes a seed is therefore unaffected.
 * Seeding is bootstrap-only (SyncEngine.bootstrapFromPeers); this device's own
 * steady-state local materialize passes never seed.
 * // ponytail: checkpoint seeding is bootstrap-only this batch — steady-state
 * // local replay still folds the full local OpLog every pass, unchanged;
 * // revisit only if that's ever measured slow on a real years-old library.
 *
 * CALLER CONTRACT — two things [seed] does NOT capture, both still needed
 * directly in [ops] in full even when seeding:
 *   1. Folder.parentId history. Cycle rejection (step 3) needs a true
 *      sequential replay of every historical parentId-touching folder op; a
 *      snapshot of "the currently resolved parent graph" is not enough. A
 *      genuinely-ordered but chronologically-early straggler op (an offline
 *      device's pending move, synced long after a checkpoint was written and
 *      a new device bootstrapped from it) can flip which of two interacting
 *      folders wins a cycle rejection versus a true full replay — confirmed
 *      by construction, not theoretical.
 *   2. Page blobHash/prevBlobHash history. Conflict-copy synthesis (step 4)
 *      walks a page's ancestor chain through the raw ops to tell "already-
 *      superseded ancestor" from "still-live divergent branch" — a one-hop
 *      snapshot of just the current winner cannot reconstruct a multi-hop
 *      chain split arbitrarily between the checkpoint and new ops.
 * Both are per-entity historical-replay dependencies a snapshot can't stand
 * in for. Whenever a caller passes a non-empty [seed], [ops] MUST include
 * the COMPLETE such history for every folder/page (not just ops newer than
 * the checkpoint) — SyncEngine's bootstrap fetches these two op categories
 * in full, separately from the checkpoint-truncated fetch used for
 * everything else. Every other seeded mechanism (per-field LWW, deleted,
 * orphan reparenting) has no such historical-replay dependency and is
 * safely snapshot-seeded — proven by MaterializerSeedPropertyTest.
 */
object Materializer {

    fun materialize(ops: List<Op>, seed: MaterializedState = MaterializedState(emptyMap())): MaterializedState {
        val opsById: Map<String, List<Op>> = ops.groupBy { it.id }
        val entityTypeById: Map<String, EntityType> = opsById.mapValues { (_, list) -> list.first().entity }

        // Step 3 precomputed first: Folder.parentId needs cycle-safe sequential
        // replay, not plain max-Hlc — its winners get spliced into step 2 below.
        // Never seeded — see the CALLER CONTRACT note above.
        val folderParentOps: Map<String, List<Op.Upsert>> = ops
            .filterIsInstance<Op.Upsert>()
            .filter { it.entity == EntityType.folder && "parentId" in it.fields }
            .groupBy { it.id }
        val folderParentWinners = resolveFolderParentIds(folderParentOps)

        val materialized = opsById.mapValues { (id, opsForId) ->
            val entityType = entityTypeById.getValue(id)
            val seedEntity = seed.entities[id]

            // Step 2: per-field LWW — max Hlc among ops naming that field wins.
            // Primed from the seed's own fields/fieldHlcs (1:1 by MaterializedEntity's
            // own invariant) so a new op is compared against the seed's Hlc, not nothing.
            // Folder parentId is deliberately excluded from this priming: it is exclusively
            // derived from folderParentWinners below, every pass, using the caller-supplied
            // complete history (CALLER CONTRACT). Priming it from seed would let a rejected
            // (cycle-forming, or simply superseded) move fall back to the seed's own — possibly
            // premature, incomplete-information — prior verdict, since a REJECTED move leaves
            // no folderParentWinners entry to override the priming with (absence, not an
            // explicit null) — confirmed by construction via MaterializerSeedPropertyTest.
            val fieldWinners = mutableMapOf<String, Pair<JsonElement, Hlc>>()
            seedEntity?.let {
                for ((key, value) in it.fields) {
                    if (entityType == EntityType.folder && key == "parentId") continue
                    fieldWinners[key] = value to it.fieldHlcs.getValue(key)
                }
            }
            for (op in opsForId.filterIsInstance<Op.Upsert>()) {
                val opHlc = Hlc.parse(op.hlc)
                for ((key, value) in op.fields) {
                    if (entityType == EntityType.folder && key == "parentId") continue // step 3 handles this
                    val current = fieldWinners[key]
                    if (current == null || opHlc > current.second) {
                        fieldWinners[key] = value to opHlc
                    }
                }
            }
            if (entityType == EntityType.folder) {
                folderParentWinners[id]?.let { (value, hlc) -> fieldWinners["parentId"] = value to hlc }
            }

            // `deleted` pseudo-field, same LWW mechanism: every Delete asserts
            // deleted=true, every Upsert (any op) implicitly asserts deleted=false
            // — the literal reading of §8.3's "undelete is just an upsert with a
            // fresh HLC," and what makes §8.4's resurrection rule true. Primed from
            // the seed the same way as fieldWinners above.
            var deletedWinner = seedEntity?.deleted ?: false
            var deletedWinnerHlc = seedEntity?.deletedHlc
            for (op in opsForId) {
                val (isDeleted, hlc) = when (op) {
                    is Op.Upsert -> false to Hlc.parse(op.hlc)
                    is Op.Delete -> true to Hlc.parse(op.hlc)
                }
                if (deletedWinnerHlc == null || hlc > deletedWinnerHlc) {
                    deletedWinner = isDeleted
                    deletedWinnerHlc = hlc
                }
            }

            MaterializedEntity(
                entityType = entityType,
                id = id,
                fields = fieldWinners.mapValues { it.value.first },
                fieldHlcs = fieldWinners.mapValues { it.value.second },
                deleted = deletedWinner,
                deletedHlc = deletedWinnerHlc,
            )
        }.toMutableMap()

        // Seed-only entities — nothing this pass touched them — pass through unchanged;
        // they're already the converged answer as of the checkpoint.
        for ((id, entity) in seed.entities) {
            if (id !in materialized) materialized[id] = entity
        }

        synthesizeConflictCopies(materialized, opsById)
        reparentOrphans(materialized)

        return MaterializedState(materialized)
    }

    // ---- step 3: Folder.parentId cycle rejection ----

    private fun resolveFolderParentIds(opsByFolder: Map<String, List<Op.Upsert>>): Map<String, Pair<JsonElement, Hlc>> {
        val workingParent = mutableMapOf<String, String?>()
        val winners = mutableMapOf<String, Pair<JsonElement, Hlc>>()

        val allOps = opsByFolder.entries
            .flatMap { (folderId, ops) -> ops.map { folderId to it } }
            .sortedBy { (_, op) -> Hlc.parse(op.hlc) }

        for ((folderId, op) in allOps) {
            val newParentValue = op.fields.getValue("parentId")
            val newParentId = newParentValue.asNullableString()
            val previous = workingParent[folderId]
            workingParent[folderId] = newParentId
            if (createsCycle(folderId, workingParent)) {
                workingParent[folderId] = previous // reject — as if this op never existed for parentId
                continue
            }
            winners[folderId] = newParentValue to Hlc.parse(op.hlc)
        }
        return winners
    }

    private fun createsCycle(start: String, parentOf: Map<String, String?>): Boolean {
        val seen = mutableSetOf(start)
        var current = parentOf[start]
        while (current != null) {
            if (!seen.add(current)) return true
            current = parentOf[current]
        }
        return false
    }

    // ---- step 4: same-page-both-edited conflict-copy synthesis (§8.5) ----

    // Never seeded — see the CALLER CONTRACT note on materialize(): the ancestor walk below
    // needs the complete blobHash/prevBlobHash-touching op history for a page to correctly
    // tell "already-superseded ancestor" from "still-live divergent branch," for the exact
    // same reason folder-move cycle rejection can't be snapshot-seeded. Per-page, not
    // cross-entity like folders, but the caller (SyncEngine's bootstrap) must supply full
    // history for every page just the same, alongside the checkpoint-truncated new ops.
    private fun synthesizeConflictCopies(materialized: MutableMap<String, MaterializedEntity>, opsById: Map<String, List<Op>>) {
        val pageIds = materialized.values.filter { it.entityType == EntityType.page }.map { it.id }
        for (pageId in pageIds) {
            val blobOps = opsById[pageId].orEmpty()
                .filterIsInstance<Op.Upsert>()
                .mapNotNull { op ->
                    val blobHash = op.fields["blobHash"].asNullableString() ?: return@mapNotNull null
                    val prevBlobHash = op.fields["prevBlobHash"].asNullableString()
                    Triple(op.hlc, blobHash, prevBlobHash)
                }
            if (blobOps.size < 2) continue

            val winnerEntity = materialized.getValue(pageId)
            val winnerBlobHash = winnerEntity.fields["blobHash"].asNullableString() ?: continue

            // Winner's ancestor set: walk its prevBlobHash chain backward.
            val ancestors = mutableSetOf(winnerBlobHash)
            var cursor = winnerEntity.fields["prevBlobHash"].asNullableString()
            while (cursor != null && ancestors.add(cursor)) {
                cursor = blobOps.firstOrNull { it.second == cursor }?.third
            }

            // A branch head = nothing else's prevBlobHash points at it.
            val pointedToAsAncestor = blobOps.mapNotNull { it.third }.toSet()
            for ((hlcStr, blobHash, prevBlobHash) in blobOps) {
                if (blobHash == winnerBlobHash) continue
                val isBranchHead = blobHash !in pointedToAsAncestor
                if (isBranchHead && blobHash !in ancestors) {
                    val loserHlc = Hlc.parse(hlcStr)
                    // Deterministic id: every device mints the identical id for
                    // the identical losing op with no coordination.
                    val newId = UUID.nameUUIDFromBytes("$pageId:$hlcStr".toByteArray()).toString()
                    // A real Delete op targeting this exact synthetic id (the user resolved
                    // this conflict via Keep this/Keep other) already computed deleted=true
                    // for it in the main per-entity loop above, using the delete's own HLC.
                    // Recreating it here unconditionally would silently resurrect a resolved
                    // conflict on the very next materialize pass — this id is always
                    // deterministically re-derivable, so skipping the recreation loses
                    // nothing; the delete verdict stands until an Undo emits its own fresh
                    // Upsert-driven undelete for this id.
                    if (materialized[newId]?.deleted == true) continue
                    val loserOp = opsById[pageId].orEmpty().filterIsInstance<Op.Upsert>()
                        .first { it.hlc == hlcStr && it.fields["blobHash"].asNullableString() == blobHash }
                    val newFields = winnerEntity.fields + mapOf(
                        "blobHash" to JsonPrimitive(blobHash),
                        "imageFormat" to (loserOp.fields["imageFormat"] ?: JsonPrimitive("JPEG")),
                        "prevBlobHash" to (prevBlobHash?.let { JsonPrimitive(it) } ?: JsonNull),
                        "conflictOf" to JsonPrimitive(pageId), // breadcrumb for Phase 4's conflict-badge UI
                    )
                    val newFieldHlcs = winnerEntity.fieldHlcs + mapOf(
                        "blobHash" to loserHlc, "imageFormat" to loserHlc, "prevBlobHash" to loserHlc, "conflictOf" to loserHlc,
                    )
                    materialized[newId] = MaterializedEntity(
                        entityType = EntityType.page, id = newId,
                        fields = newFields, fieldHlcs = newFieldHlcs,
                        deleted = false, deletedHlc = loserHlc,
                    )
                } else {
                    // No longer a genuine divergent branch — either something now builds on
                    // it (pointed-to-as-ancestor) or it's provably an ancestor of the current
                    // winner. A seed built from an earlier, incomplete view of this page's
                    // history can have synthesized this exact id as a live conflict-copy
                    // before that fuller information existed (e.g. a later op builds on the
                    // "loser," proving it wasn't really a rival branch) — that stale verdict
                    // must not linger just because nothing this pass explicitly touches its
                    // id. Only retract it if the user never explicitly resolved it — a real
                    // delete stands regardless of whether the branch classification changes.
                    val newId = UUID.nameUUIDFromBytes("$pageId:$hlcStr".toByteArray()).toString()
                    if (materialized[newId]?.deleted == false) materialized.remove(newId)
                }
            }
        }
    }

    // ---- step 5: orphan reparenting (§8.7, Folder/Document only — see plan) ----

    private fun reparentOrphans(materialized: MutableMap<String, MaterializedEntity>) {
        var recoveredNeeded = false
        for ((id, entity) in materialized.toMap()) {
            if (entity.entityType != EntityType.folder && entity.entityType != EntityType.document) continue
            if (entity.deleted) continue
            // Always re-derived from the TRUE (never-overwritten) parentId, and always
            // re-assigned either way — an entity carried in via a seed pass-through with a
            // stale RECOVERED verdict must be able to un-recover once this pass's fuller
            // knowledge shows its real parent now exists, not just gain new verdicts.
            val parentId = entity.fields["parentId"].asNullableString()
            val newEffectiveParentId = if (parentId == null) {
                null // no parent field, or explicit root — never orphaned
            } else {
                val parent = materialized[parentId]
                if (parent == null || parent.deleted) RECOVERED_FOLDER_ID else null
            }
            if (newEffectiveParentId == RECOVERED_FOLDER_ID) recoveredNeeded = true
            if (entity.effectiveParentId != newEffectiveParentId) {
                materialized[id] = entity.copy(effectiveParentId = newEffectiveParentId)
            }
        }
        if (recoveredNeeded) {
            materialized[RECOVERED_FOLDER_ID] = MaterializedEntity(
                entityType = EntityType.folder, id = RECOVERED_FOLDER_ID,
                fields = mapOf("name" to JsonPrimitive("Recovered"), "rank" to JsonPrimitive("a0")),
                fieldHlcs = emptyMap(), deleted = false, deletedHlc = null,
            )
        } else {
            materialized.remove(RECOVERED_FOLDER_ID)
        }
    }
}
