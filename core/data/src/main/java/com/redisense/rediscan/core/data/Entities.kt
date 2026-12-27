package com.redisense.rediscan.core.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.ColumnInfo
import com.redisense.rediscan.core.storage.StoredImageFormat

/**
 * SPEC.md §4 schema. `hlc*` columns exist now (unpopulated) so Phase 2
 * (SPEC.md §16 steps 9+) never needs a data-carrying migration on shipped
 * user data — see the Batch 5 plan's "full target schema now" decision.
 * `deleted` soft-delete is non-cascading for Folder/Document (SPEC §8.7):
 * deleting a folder never touches its children's `deleted` flag.
 */
@Entity(tableName = "Folder", indices = [Index("parentId", "rank"), Index("deleted")])
data class FolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val parentId: String?,
    val rank: Long,
    val deleted: Boolean,
    val hlcName: String? = null,
    val hlcParentId: String? = null,
    val hlcRank: String? = null,
    val hlcDeleted: String? = null,
)

@Entity(tableName = "Document", indices = [Index("parentId", "rank"), Index("deleted")])
data class DocumentEntity(
    @PrimaryKey val id: String,
    val name: String,
    val parentId: String?, // Folder id, null = library root
    val rank: Long,
    val deleted: Boolean,
    // Local-only display cache, never HLC-tracked/synced — see Batch 5 plan Context.
    val createdAt: Long,
    val modifiedAt: Long,
    val hlcName: String? = null,
    val hlcParentId: String? = null,
    val hlcRank: String? = null,
    val hlcDeleted: String? = null,
)

@Entity(tableName = "Page", indices = [Index("docId", "rank"), Index("blobHash"), Index("deleted")])
data class PageEntity(
    @PrimaryKey val id: String,
    val docId: String,
    val blobHash: String,
    val prevBlobHash: String?,
    val rank: Long,
    val width: Int,
    val height: Int,
    val enhanceMode: Int, // EnhanceMode.nativeValue
    val ocrHash: String?,
    val deleted: Boolean,
    // Local-only display cache, never HLC-tracked/synced — see Batch 5 plan Context.
    val sizeBytes: Long,
    // Local-only, never HLC-tracked — same category as sizeBytes. Whether THIS
    // device has durably uploaded the current blobHash yet (SPEC I4).
    val blobUploaded: Boolean = false,
    // Local-only, same category as blobUploaded — whether THIS device has
    // durably uploaded the current ocrHash's sidecar yet (SPEC.md §9).
    val ocrSidecarUploaded: Boolean = false,
    // Always re-derived whole from Materializer.synthesizeConflictCopies on every
    // materialize() pass — no HLC column needed, unlike ocrHash which can arrive partial.
    val conflictOf: String? = null,
    // Local-only "Keep both" dismissal flag. Must carry forward unconditionally in
    // OpLogApplier.buildPageEntity (every op rewrites every Page row) or it silently
    // resets on the next unrelated action anywhere in the app.
    val conflictAcknowledged: Boolean = false,
    val hlcDocId: String? = null,
    val hlcBlobHash: String? = null,
    val hlcRank: String? = null,
    val hlcMode: String? = null,
    val hlcOcrHash: String? = null,
    val hlcDeleted: String? = null,
    @ColumnInfo(defaultValue = "'JPEG'") val imageFormat: String = "JPEG",
)

val PageEntity.storageFormat: StoredImageFormat get() = StoredImageFormat.fromName(imageFormat)

/** A reusable signature image asset (the user's signature "library") — content-addressed PNG blob, flat under `.scandoc/signatures/` (no per-document folder, unlike Page). */
@Entity(tableName = "Signature", indices = [Index("deleted")])
data class SignatureEntity(
    @PrimaryKey val id: String,
    val name: String,
    val blobHash: String,
    val deleted: Boolean,
    val hlcName: String? = null,
    val hlcBlobHash: String? = null,
    val hlcDeleted: String? = null,
    // Local-only, same role as PageEntity.blobUploaded (SPEC I4-style push gate).
    val blobUploaded: Boolean = false,
)

/** One placed instance of a [SignatureEntity] on a [PageEntity] — position/scale/rotation only, normalized to the page's current dimensions. Flattening into pixels happens only at export time. */
@Entity(tableName = "SignaturePlacement", indices = [Index("pageId"), Index("deleted")])
data class SignaturePlacementEntity(
    @PrimaryKey val id: String,
    val pageId: String,
    val signatureId: String,
    val centerXNorm: Float,
    val centerYNorm: Float,
    val scale: Float,
    val rotationDegrees: Float,
    val deleted: Boolean,
    val hlcPageId: String? = null,
    val hlcSignatureId: String? = null,
    val hlcCenterXNorm: String? = null,
    val hlcCenterYNorm: String? = null,
    val hlcScale: String? = null,
    val hlcRotationDegrees: String? = null,
    val hlcDeleted: String? = null,
)
