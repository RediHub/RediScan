package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.sync.EntityType
import com.redisense.rediscan.core.sync.Hlc
import com.redisense.rediscan.core.sync.MaterializedEntity
import com.redisense.rediscan.core.sync.RECOVERED_FOLDER_ID
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpLogApplierMappingTest {
    @Test fun imageFormatTracksWinningBlobAndLegacyEditsResetIt() {
        val newer = Hlc(3000, 0, "dev-a")
        val entity = MaterializedEntity(EntityType.page, "p", mapOf("blobHash" to JsonPrimitive("a"),
            "imageFormat" to JsonPrimitive("HEIC")), mapOf("blobHash" to newer, "imageFormat" to newer), false, null)
        assertEquals("HEIC", buildPageEntity(entity, null).imageFormat)
        assertEquals("JPEG", buildPageEntity(entity.copy(fieldHlcs = mapOf("blobHash" to newer, "imageFormat" to Hlc(2000, 0, "dev-a"))), null).imageFormat)
        assertEquals("JPEG", buildPageEntity(entity.copy(fields = mapOf("blobHash" to JsonPrimitive("b"))), null).imageFormat)
    }

    private val hlc1 = Hlc(1000L, 0, "dev-a")
    private val hlc2 = Hlc(2000L, 0, "dev-a")

    @Test
    fun buildFolderEntity_newRow_takesFieldsFromMaterializedEntity() {
        val entity = MaterializedEntity(
            entityType = EntityType.folder, id = "f1",
            fields = mapOf("name" to JsonPrimitive("Personal"), "parentId" to JsonNull, "rank" to JsonPrimitive(3L)),
            fieldHlcs = mapOf("name" to hlc1, "parentId" to hlc1, "rank" to hlc1),
            deleted = false, deletedHlc = null,
        )
        val result = buildFolderEntity(entity, existing = null)
        assertEquals("Personal", result.name)
        assertNull(result.parentId)
        assertEquals(3L, result.rank)
        assertEquals(hlc1.toString(), result.hlcName)
    }

    @Test
    fun buildFolderEntity_recoveredFolder_rankStringFallsBackToExisting() {
        val entity = MaterializedEntity(
            entityType = EntityType.folder, id = RECOVERED_FOLDER_ID,
            fields = mapOf("name" to JsonPrimitive("Recovered"), "rank" to JsonPrimitive("a0")),
            fieldHlcs = emptyMap(), deleted = false, deletedHlc = null,
        )
        val existing = FolderEntity(id = RECOVERED_FOLDER_ID, name = "Recovered", parentId = null, rank = 7L, deleted = false)
        val result = buildFolderEntity(entity, existing)
        assertEquals(7L, result.rank) // "a0" isn't a Long -> falls back to existing, never crashes
    }

    @Test
    fun buildFolderEntity_recoveredFolder_rankFallsBackToZeroWhenNoExisting() {
        val entity = MaterializedEntity(
            entityType = EntityType.folder, id = RECOVERED_FOLDER_ID,
            fields = mapOf("name" to JsonPrimitive("Recovered"), "rank" to JsonPrimitive("a0")),
            fieldHlcs = emptyMap(), deleted = false, deletedHlc = null,
        )
        val result = buildFolderEntity(entity, existing = null)
        assertEquals(0L, result.rank)
    }

    @Test
    fun buildFolderEntity_fieldAbsent_preservesExistingValue() {
        val entity = MaterializedEntity(
            entityType = EntityType.folder, id = "f1",
            fields = mapOf("rank" to JsonPrimitive(9L)), // name/parentId never touched this pass
            fieldHlcs = mapOf("rank" to hlc2), deleted = false, deletedHlc = null,
        )
        val existing = FolderEntity(id = "f1", name = "Old Name", parentId = "root", rank = 1L, deleted = false, hlcName = hlc1.toString())
        val result = buildFolderEntity(entity, existing)
        assertEquals("Old Name", result.name)
        assertEquals("root", result.parentId)
        assertEquals(9L, result.rank)
        assertEquals(hlc1.toString(), result.hlcName) // untouched field's hlc column also preserved
    }

    @Test
    fun buildDocumentEntity_newRow_derivesCreatedAndModifiedFromFieldHlcMillis() {
        val entity = MaterializedEntity(
            entityType = EntityType.document, id = "d1",
            fields = mapOf("name" to JsonPrimitive("Scan Jul 18"), "parentId" to JsonNull, "rank" to JsonPrimitive(0L)),
            fieldHlcs = mapOf("name" to hlc1, "parentId" to hlc1, "rank" to hlc2),
            deleted = false, deletedHlc = null,
        )
        val result = buildDocumentEntity(entity, existing = null)
        assertEquals(1000L, result.createdAt) // min hlc millis
        assertEquals(2000L, result.modifiedAt) // max hlc millis
    }

    @Test
    fun buildDocumentEntity_existingRow_keepsCreatedAtAndAdvancesModifiedAtFromRemoteHlc() {
        val entity = MaterializedEntity(
            entityType = EntityType.document, id = "d1",
            fields = mapOf("rank" to JsonPrimitive(5L)),
            fieldHlcs = mapOf("rank" to hlc2), deleted = false, deletedHlc = null,
        )
        val existing = DocumentEntity(id = "d1", name = "Doc", parentId = null, rank = 0L, deleted = false, createdAt = 500L, modifiedAt = 500L)
        val result = buildDocumentEntity(entity, existing)
        assertEquals(500L, result.createdAt)
        assertEquals(2000L, result.modifiedAt)
    }

    @Test
    fun buildDocumentEntity_advancesModifiedAtFromPageEditMaxHlcMillis() {
        val entity = MaterializedEntity(
            entityType = EntityType.document, id = "d1",
            fields = mapOf("name" to JsonPrimitive("Doc")),
            fieldHlcs = mapOf("name" to hlc1), deleted = false, deletedHlc = null,
        )
        val existing = DocumentEntity(id = "d1", name = "Doc", parentId = null, rank = 0L, deleted = false, createdAt = 500L, modifiedAt = 1200L)
        val result = buildDocumentEntity(entity, existing, pageEditMaxHlcMillis = 5000L)
        assertEquals(500L, result.createdAt)
        assertEquals(5000L, result.modifiedAt)
    }

    @Test
    fun buildDocumentEntity_preservesNewerLocalModifiedAt() {
        val entity = MaterializedEntity(
            entityType = EntityType.document, id = "d1",
            fields = mapOf("name" to JsonPrimitive("Doc")),
            fieldHlcs = mapOf("name" to hlc1), deleted = false, deletedHlc = null,
        )
        val existing = DocumentEntity(id = "d1", name = "Doc", parentId = null, rank = 0L, deleted = false, createdAt = 500L, modifiedAt = 9000L)
        val result = buildDocumentEntity(entity, existing, pageEditMaxHlcMillis = 2000L)
        assertEquals(9000L, result.modifiedAt)
    }

    @Test
    fun computePageEditMaxHlcMillis_ignoresBackgroundOcrHashOnlyUpdates() {
        val ocrOnlyPage = MaterializedEntity(
            entityType = EntityType.page, id = "p1",
            fields = mapOf("docId" to JsonPrimitive("d1"), "ocrHash" to JsonPrimitive("abc123")),
            fieldHlcs = mapOf("ocrHash" to Hlc(9999L, 0, "dev-b")),
            deleted = false, deletedHlc = null,
        )
        assertEquals(0L, computePageEditMaxHlcMillis(ocrOnlyPage))

        val editedPage = ocrOnlyPage.copy(
            fieldHlcs = mapOf(
                "ocrHash" to Hlc(9999L, 0, "dev-b"),
                "blobHash" to Hlc(4000L, 0, "dev-a"),
            ),
        )
        assertEquals(4000L, computePageEditMaxHlcMillis(editedPage))
    }

    @Test
    fun buildPageEntity_widthHeightHaveNoSeparateHlcColumn_takenFromFieldsDirectly() {
        val entity = MaterializedEntity(
            entityType = EntityType.page, id = "p1",
            fields = mapOf(
                "docId" to JsonPrimitive("d1"), "blobHash" to JsonPrimitive("hash1"),
                "prevBlobHash" to JsonNull, "rank" to JsonPrimitive(0L),
                "width" to JsonPrimitive(800), "height" to JsonPrimitive(600), "mode" to JsonPrimitive(2),
            ),
            fieldHlcs = mapOf("docId" to hlc1, "blobHash" to hlc1, "rank" to hlc1),
            deleted = false, deletedHlc = null,
        )
        val result = buildPageEntity(entity, existing = null)
        assertEquals(800, result.width)
        assertEquals(600, result.height)
        assertEquals(2, result.enhanceMode)
        assertEquals(0L, result.sizeBytes) // never fetched locally -> 0
    }

    @Test
    fun buildPageEntity_newRow_blobUploadedDefaultsFalse() {
        val entity = MaterializedEntity(
            entityType = EntityType.page, id = "p1",
            fields = mapOf("docId" to JsonPrimitive("d1"), "blobHash" to JsonPrimitive("hash1")),
            fieldHlcs = mapOf("docId" to hlc1, "blobHash" to hlc1),
            deleted = false, deletedHlc = null,
        )
        val result = buildPageEntity(entity, existing = null)
        assertEquals(false, result.blobUploaded)
    }

    @Test
    fun buildPageEntity_sameBlobHash_carriesForwardUploadedFlag() {
        val entity = MaterializedEntity(
            entityType = EntityType.page, id = "p1",
            fields = mapOf("docId" to JsonPrimitive("d1"), "rank" to JsonPrimitive(1L)), // blobHash untouched this pass
            fieldHlcs = mapOf("rank" to hlc2),
            deleted = false, deletedHlc = null,
        )
        val existing = PageEntity(
            id = "p1", docId = "d1", blobHash = "hash1", prevBlobHash = null, rank = 0L,
            width = 800, height = 600, enhanceMode = 0, ocrHash = null, deleted = false,
            sizeBytes = 1234L, blobUploaded = true,
        )
        val result = buildPageEntity(entity, existing)
        assertEquals(true, result.blobUploaded)
    }

    @Test
    fun buildPageEntity_changedBlobHash_resetsUploadedFlagToFalse() {
        val entity = MaterializedEntity(
            entityType = EntityType.page, id = "p1",
            fields = mapOf("docId" to JsonPrimitive("d1"), "blobHash" to JsonPrimitive("hash2")), // retake/edit
            fieldHlcs = mapOf("blobHash" to hlc2),
            deleted = false, deletedHlc = null,
        )
        val existing = PageEntity(
            id = "p1", docId = "d1", blobHash = "hash1", prevBlobHash = null, rank = 0L,
            width = 800, height = 600, enhanceMode = 0, ocrHash = null, deleted = false,
            sizeBytes = 1234L, blobUploaded = true,
        )
        val result = buildPageEntity(entity, existing)
        assertEquals(false, result.blobUploaded)
    }

    @Test
    fun buildPageEntity_ocrHashSet_takesFieldValueAndResetsSidecarUploadedFlag() {
        val entity = MaterializedEntity(
            entityType = EntityType.page, id = "p1",
            fields = mapOf("ocrHash" to JsonPrimitive("abc12345")), // partial op, blobHash untouched
            fieldHlcs = mapOf("ocrHash" to hlc2),
            deleted = false, deletedHlc = null,
        )
        val existing = PageEntity(
            id = "p1", docId = "d1", blobHash = "hash1", prevBlobHash = null, rank = 0L,
            width = 800, height = 600, enhanceMode = 0, ocrHash = null, deleted = false,
            sizeBytes = 1234L, blobUploaded = true, ocrSidecarUploaded = false,
        )
        val result = buildPageEntity(entity, existing)
        assertEquals("abc12345", result.ocrHash)
        assertEquals(false, result.ocrSidecarUploaded) // new ocrHash -> needs a fresh upload
        assertEquals(true, result.blobUploaded) // untouched field, preserved
    }

    @Test
    fun buildPageEntity_ocrHashAbsentFromOp_preservesExistingValue() {
        val entity = MaterializedEntity(
            entityType = EntityType.page, id = "p1",
            fields = mapOf("rank" to JsonPrimitive(2L)), // ocrHash never named by this op
            fieldHlcs = mapOf("rank" to hlc2),
            deleted = false, deletedHlc = null,
        )
        val existing = PageEntity(
            id = "p1", docId = "d1", blobHash = "hash1", prevBlobHash = null, rank = 0L,
            width = 800, height = 600, enhanceMode = 0, ocrHash = "existinghash", deleted = false,
            sizeBytes = 1234L, blobUploaded = true, ocrSidecarUploaded = true,
        )
        val result = buildPageEntity(entity, existing)
        assertEquals("existinghash", result.ocrHash)
        assertEquals(true, result.ocrSidecarUploaded) // ocrHash unchanged -> flag carries forward
    }

    @Test
    fun buildPageEntity_conflictAcknowledged_carriesForwardAcrossUnrelatedFieldChange() {
        val entity = MaterializedEntity(
            entityType = EntityType.page, id = "p1",
            fields = mapOf("docId" to JsonPrimitive("d1"), "rank" to JsonPrimitive(2L)), // unrelated field change
            fieldHlcs = mapOf("rank" to hlc2),
            deleted = false, deletedHlc = null,
        )
        val existing = PageEntity(
            id = "p1", docId = "d1", blobHash = "hash1", prevBlobHash = null, rank = 0L,
            width = 800, height = 600, enhanceMode = 0, ocrHash = null, deleted = false,
            sizeBytes = 1234L, conflictOf = "winner1", conflictAcknowledged = true,
        )
        val result = buildPageEntity(entity, existing)
        // Real bug this test guards: applyState rewrites EVERY Page row on EVERY op anywhere
        // in the app — a "Keep both" dismissal must not silently reset on an unrelated action.
        assertEquals(true, result.conflictAcknowledged)
    }

    @Test
    fun buildPageEntity_conflictOf_takenFromFields() {
        val entity = MaterializedEntity(
            entityType = EntityType.page, id = "p1",
            fields = mapOf("docId" to JsonPrimitive("d1"), "blobHash" to JsonPrimitive("hash1"), "conflictOf" to JsonPrimitive("winner1")),
            fieldHlcs = mapOf("docId" to hlc1, "blobHash" to hlc1),
            deleted = false, deletedHlc = null,
        )
        val result = buildPageEntity(entity, existing = null)
        assertEquals("winner1", result.conflictOf)
    }

    @Test
    fun buildPageEntity_deletedFlagAndHlcTracked() {
        val entity = MaterializedEntity(
            entityType = EntityType.page, id = "p1",
            fields = mapOf("docId" to JsonPrimitive("d1"), "blobHash" to JsonPrimitive("hash1")),
            fieldHlcs = mapOf("docId" to hlc1, "blobHash" to hlc1),
            deleted = true, deletedHlc = hlc2,
        )
        val result = buildPageEntity(entity, existing = null)
        assertEquals(true, result.deleted)
        assertEquals(hlc2.toString(), result.hlcDeleted)
    }
}
