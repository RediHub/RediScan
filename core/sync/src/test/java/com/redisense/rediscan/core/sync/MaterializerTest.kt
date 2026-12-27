package com.redisense.rediscan.core.sync

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaterializerTest {

    // ---- SPEC §8.4 table ----

    @Test
    fun onlyATouchedIt_aValueWins() {
        val state = Materializer.materialize(listOf(upsert(EntityType.folder, "f1", h(1), "A", "name" to "Work")))
        assertEquals("Work", (state.entities.getValue("f1").fields["name"] as JsonPrimitive).content)
    }

    @Test
    fun bothSetSameField_higherHlcWins() {
        val ops = listOf(
            upsert(EntityType.folder, "f1", h(1), "A", "name" to "Old"),
            upsert(EntityType.folder, "f1", h(2), "B", "name" to "New"),
        )
        val state = Materializer.materialize(ops)
        assertEquals("New", (state.entities.getValue("f1").fields["name"] as JsonPrimitive).content)
    }

    @Test
    fun differentFieldsBothApply_renameOnA_reorderOnB_notAConflict() {
        val ops = listOf(
            upsert(EntityType.document, "d1", h(1), "A", "name" to "Renamed"),
            upsert(EntityType.document, "d1", h(2), "B", "rank" to "a1"),
        )
        val state = Materializer.materialize(ops)
        val e = state.entities.getValue("d1")
        assertEquals("Renamed", (e.fields["name"] as JsonPrimitive).content)
        assertEquals("a1", (e.fields["rank"] as JsonPrimitive).content)
    }

    @Test
    fun bothOfflineDevicesAddAPage_bothSurvive_differentIds() {
        val ops = listOf(
            upsert(EntityType.page, "p-from-A", h(1), "A", "docId" to "d1", "rank" to "a1"),
            upsert(EntityType.page, "p-from-B", h(1), "B", "docId" to "d1", "rank" to "a1"),
        )
        val state = Materializer.materialize(ops)
        assertTrue(state.entities.getValue("p-from-A").deleted.not())
        assertTrue(state.entities.getValue("p-from-B").deleted.not())
    }

    @Test
    fun deleteVsEdit_editHlcHigher_pageLivesResurrection() {
        val ops = listOf(
            delete(EntityType.page, "p1", h(1), "A"),
            upsert(EntityType.page, "p1", h(2), "B", "docId" to "d1", "rank" to "a1"),
        )
        val state = Materializer.materialize(ops)
        assertTrue(state.entities.getValue("p1").deleted.not())
    }

    @Test
    fun deleteVsEdit_deleteHlcHigher_staysDeleted() {
        val ops = listOf(
            upsert(EntityType.page, "p1", h(1), "B", "docId" to "d1", "rank" to "a1"),
            delete(EntityType.page, "p1", h(2), "A"),
        )
        val state = Materializer.materialize(ops)
        assertTrue(state.entities.getValue("p1").deleted)
    }

    @Test
    fun deleteVsEdit_orderInListDoesNotMatter() {
        val opsA = listOf(
            delete(EntityType.page, "p1", h(1), "A"),
            upsert(EntityType.page, "p1", h(2), "B", "rank" to "a1"),
        )
        val opsB = opsA.reversed()
        assertEquals(Materializer.materialize(opsA).entities.getValue("p1").deleted, Materializer.materialize(opsB).entities.getValue("p1").deleted)
    }

    @Test
    fun bothCreatedPagesSameRank_bothExist() {
        val ops = listOf(
            upsert(EntityType.page, "pA", h(1), "A", "docId" to "d1", "rank" to "a1"),
            upsert(EntityType.page, "pB", h(1), "B", "docId" to "d1", "rank" to "a1"),
        )
        val state = Materializer.materialize(ops)
        assertEquals("a1", (state.entities.getValue("pA").fields["rank"] as JsonPrimitive).content)
        assertEquals("a1", (state.entities.getValue("pB").fields["rank"] as JsonPrimitive).content)
    }

    // ---- SPEC §8.5 conflict copy ----

    @Test
    fun divergentBlobHash_bothEditedFromV1_createsConflictedCopy() {
        val ops = listOf(
            upsert(EntityType.page, "p1", h(1), "A", "docId" to "d1", "rank" to "a1", "blobHash" to "v1"),
            upsert(EntityType.page, "p1", h(3), "A", "blobHash" to "v2", "prevBlobHash" to "v1"), // higher hlc -> winner
            upsert(EntityType.page, "p1", h(2), "B", "blobHash" to "v3", "prevBlobHash" to "v1"), // lower hlc -> loser
        )
        val state = Materializer.materialize(ops)
        val winner = state.entities.getValue("p1")
        assertEquals("v2", (winner.fields["blobHash"] as JsonPrimitive).content)

        // exactly one synthesized conflict copy for the loser (v3)
        val copies = state.entities.values.filter { it.fields["conflictOf"]?.let { j -> (j as JsonPrimitive).content } == "p1" }
        assertEquals(1, copies.size)
        assertEquals("v3", (copies.single().fields["blobHash"] as JsonPrimitive).content)
    }

    @Test
    fun conflictCopyKeepsItsOwnImageFormatIncludingLegacyJpeg() {
        for (loserFormat in listOf("HEIC", null)) {
            val loserFields = mutableListOf<Pair<String, String?>>("blobHash" to "loser", "prevBlobHash" to "v1")
            loserFormat?.let { loserFields += "imageFormat" to it }
            val ops = listOf(
                upsert(EntityType.page, "p1", h(1), "A", "docId" to "d1", "rank" to "a1", "blobHash" to "v1"),
                upsert(EntityType.page, "p1", h(3), "A", "blobHash" to "winner", "prevBlobHash" to "v1", "imageFormat" to "JPEG"),
                upsert(EntityType.page, "p1", h(2), "B", *loserFields.toTypedArray()),
            )
            for (ordering in listOf(ops, ops.reversed())) {
                val state = Materializer.materialize(ordering)
                val copy = state.entities.values.single { it.fields.containsKey("conflictOf") }
                assertEquals(loserFormat ?: "JPEG", (copy.fields.getValue("imageFormat") as JsonPrimitive).content)
                assertEquals(copy.fieldHlcs["blobHash"], copy.fieldHlcs["imageFormat"])
            }
        }
    }

    @Test
    fun sequentialEdits_notAConflict_noCopyCreated() {
        // B built ON TOP of A's edit (prevBlobHash chains) -> not divergent.
        val ops = listOf(
            upsert(EntityType.page, "p1", h(1), "A", "docId" to "d1", "rank" to "a1", "blobHash" to "v1"),
            upsert(EntityType.page, "p1", h(2), "A", "blobHash" to "v2", "prevBlobHash" to "v1"),
            upsert(EntityType.page, "p1", h(3), "B", "blobHash" to "v3", "prevBlobHash" to "v2"),
        )
        val state = Materializer.materialize(ops)
        val copies = state.entities.values.filter { it.fields.containsKey("conflictOf") }
        assertTrue(copies.isEmpty())
        assertEquals("v3", (state.entities.getValue("p1").fields["blobHash"] as JsonPrimitive).content)
    }

    @Test
    fun conflictCopyId_isDeterministic_sameAcrossDevices() {
        val ops = listOf(
            upsert(EntityType.page, "p1", h(1), "A", "docId" to "d1", "rank" to "a1", "blobHash" to "v1"),
            upsert(EntityType.page, "p1", h(3), "A", "blobHash" to "v2", "prevBlobHash" to "v1"),
            upsert(EntityType.page, "p1", h(2), "B", "blobHash" to "v3", "prevBlobHash" to "v1"),
        )
        val id1 = Materializer.materialize(ops).entities.keys.minus(setOf("p1")).single()
        val id2 = Materializer.materialize(ops.shuffled(kotlin.random.Random(7))).entities.keys.minus(setOf("p1")).single()
        assertEquals(id1, id2)
    }

    // ---- SPEC §8.7 cycles + orphans ----

    @Test
    fun folderMoveCycle_rejected_bothOrderings() {
        // A moves Work into Personal; B (offline) moves Personal into Work.
        val opsAB = listOf(
            upsert(EntityType.folder, "work", h(1), "A", "name" to "Work", "parentId" to null),
            upsert(EntityType.folder, "personal", h(1), "A", "name" to "Personal", "parentId" to null),
            upsert(EntityType.folder, "work", h(2), "A", "parentId" to "personal"),
            upsert(EntityType.folder, "personal", h(3), "B", "parentId" to "work"),
        )
        val state = Materializer.materialize(opsAB)
        val work = state.entities.getValue("work")
        val personal = state.entities.getValue("personal")
        // second move rejected -> no cycle: work's parent is personal, personal's parent stays null (not work)
        assertEquals("personal", work.fields["parentId"].let { (it as JsonPrimitive).content })
        assertTrue(personal.fields["parentId"] == null || personal.fields["parentId"] is JsonNull)
    }

    @Test
    fun folderMoveCycle_sameResultRegardlessOfListOrder() {
        val ops = listOf(
            upsert(EntityType.folder, "work", h(1), "A", "name" to "Work", "parentId" to null),
            upsert(EntityType.folder, "personal", h(1), "A", "name" to "Personal", "parentId" to null),
            upsert(EntityType.folder, "work", h(2), "A", "parentId" to "personal"),
            upsert(EntityType.folder, "personal", h(3), "B", "parentId" to "work"),
        )
        val a = Materializer.materialize(ops).entities
        val b = Materializer.materialize(ops.reversed()).entities
        assertEquals(a.getValue("work").fields["parentId"], b.getValue("work").fields["parentId"])
        assertEquals(a.getValue("personal").fields["parentId"], b.getValue("personal").fields["parentId"])
    }

    @Test
    fun deletedFolderParent_childReparentsToRecovered() {
        val ops = listOf(
            upsert(EntityType.folder, "work", h(1), "A", "name" to "Work", "parentId" to null),
            delete(EntityType.folder, "work", h(2), "A"),
            upsert(EntityType.document, "doc1", h(1), "B", "name" to "Doc", "parentId" to "work"),
        )
        val state = Materializer.materialize(ops)
        val doc = state.entities.getValue("doc1")
        assertEquals(RECOVERED_FOLDER_ID, doc.effectiveParentId)
        assertTrue(state.entities.containsKey(RECOVERED_FOLDER_ID))
    }

    @Test
    fun noOrphans_recoveredFolderNeverSynthesized() {
        val ops = listOf(upsert(EntityType.folder, "work", h(1), "A", "name" to "Work", "parentId" to null))
        val state = Materializer.materialize(ops)
        assertTrue(!state.entities.containsKey(RECOVERED_FOLDER_ID))
    }

    // ---- idempotence ----

    @Test
    fun duplicateOpsInList_noDoubleApply() {
        val op = upsert(EntityType.folder, "f1", h(1), "A", "name" to "Work")
        val state = Materializer.materialize(listOf(op, op, op))
        assertEquals("Work", (state.entities.getValue("f1").fields["name"] as JsonPrimitive).content)
    }

    @Test
    fun pageWithNoUpsert_bareDelete_staysDeletedNoCrash() {
        val state = Materializer.materialize(listOf(delete(EntityType.page, "p1", h(1), "A")))
        assertTrue(state.entities.getValue("p1").deleted)
    }

    // ---- conflict-copy resolution (Batch 16 regression: real bug, unrelated to seeding) ----

    @Test
    fun conflictCopyResolvedViaExplicitDelete_isNotResurrectedByNextMaterialize() {
        // "Keep this"/"Keep other" soft-deletes the losing conflict-copy with a normal
        // Op.Delete targeting its deterministic id. Before this fix, synthesizeConflictCopies
        // unconditionally recreated the copy as deleted=false on every pass — the very next
        // materialize (which fires on essentially every subsequent op) silently undid the
        // user's resolution.
        val ops = mutableListOf<Op>(
            upsert(EntityType.page, "p1", h(1), "A", "docId" to "d1", "rank" to "a1", "blobHash" to "v1"),
            upsert(EntityType.page, "p1", h(3), "A", "blobHash" to "v2", "prevBlobHash" to "v1"),
            upsert(EntityType.page, "p1", h(2), "B", "blobHash" to "v3", "prevBlobHash" to "v1"),
        )
        val copyId = Materializer.materialize(ops).entities.keys.minus(setOf("p1")).single()

        ops.add(delete(EntityType.page, copyId, h(5), "A"))
        assertTrue("resolution must survive the very next materialize pass", Materializer.materialize(ops).entities.getValue(copyId).deleted)
    }
}
