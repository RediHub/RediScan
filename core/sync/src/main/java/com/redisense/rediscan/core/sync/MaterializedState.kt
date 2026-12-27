package com.redisense.rediscan.core.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Reserved field name carrying SPEC §8.3's permanent purge across devices. Deliberately an
 * ordinary LWW field rather than a new [Op] subclass: it then needs nothing from [Op]'s codec,
 * [Materializer], or [MaterializedEntityDto] (so it survives a §11 checkpoint for free), and no
 * entity builder reads the key, so it cannot corrupt a row. Only ever set to `true`, and only by
 * `ScanLibraryRepository.emitPurge`.
 */
const val PURGED_FIELD = "purged"

/**
 * Both halves are required. The `deleted` half is the concurrency guard: a restore with a later
 * HLC than the purge wins the deleted-pseudo-field, so it un-purges too — ordinary LWW, no
 * special case, and the reason a purge emits a FRESH Delete alongside the marker so it beats any
 * EARLIER restore.
 */
val MaterializedEntity.isPurged: Boolean
    get() = deleted && (fields[PURGED_FIELD] as? JsonPrimitive)?.booleanOrNull == true

/**
 * One entity's current merged state — generic across Folder/Document/Page
 * (mirrors SPEC's own entity-agnostic Op JSON) rather than Room's column
 * layout. `fieldHlcs` mirrors [fields] 1:1: which op won each field.
 */
data class MaterializedEntity(
    val entityType: EntityType,
    val id: String,
    val fields: Map<String, JsonElement>,
    val fieldHlcs: Map<String, Hlc>,
    val deleted: Boolean,
    val deletedHlc: Hlc?,
    // §8.7 orphan reparenting's verdict, kept SEPARATE from `fields["parentId"]` (never
    // overwritten) — always re-derived fresh from the true parentId every materialize()
    // call, including seeded ones. Overwriting `fields["parentId"]` directly (the original
    // design) permanently destroys the real value: a checkpoint built before a parent
    // folder's creation op has arrived would bake "recovered" in forever, even after the
    // real parent later shows up, because the raw parentId needed to re-check would already
    // be gone. Non-null only ever means RECOVERED_FOLDER_ID — reparenting never targets
    // root, so there is no null-vs-"no override" ambiguity.
    val effectiveParentId: String? = null,
)

data class MaterializedState(val entities: Map<String, MaterializedEntity>)

/**
 * SPEC.md §11 checkpoint — `MaterializedState` as it goes over the wire. `Hlc` isn't
 * `@Serializable` itself (kept that way deliberately, see [Hlc]'s own file) so this stores
 * every Hlc as its own exact-round-trip [Hlc.toString]/[Hlc.parse] string instead of adding a
 * serializer to that file. `effectiveParentId` is deliberately NOT carried — it's a derived
 * orphan-reparenting verdict, always freshly recomputed from the true `parentId` on the very
 * next materialize() pass regardless (a checkpoint is only ever consumed as a `seed`, and
 * `reparentOrphans` unconditionally re-derives it every call) — persisting a stale copy would
 * be pointless at best.
 */
@Serializable
data class MaterializedEntityDto(
    val entityType: EntityType,
    val id: String,
    val fields: Map<String, JsonElement>,
    val fieldHlcs: Map<String, String>,
    val deleted: Boolean,
    val deletedHlc: String?,
)

@Serializable
data class MaterializedStateDto(val entities: Map<String, MaterializedEntityDto>)

fun MaterializedState.toDto(): MaterializedStateDto = MaterializedStateDto(
    entities.mapValues { (_, entity) ->
        MaterializedEntityDto(
            entityType = entity.entityType,
            id = entity.id,
            fields = entity.fields,
            fieldHlcs = entity.fieldHlcs.mapValues { it.value.toString() },
            deleted = entity.deleted,
            deletedHlc = entity.deletedHlc?.toString(),
        )
    },
)

fun MaterializedStateDto.toDomain(): MaterializedState = MaterializedState(
    entities.mapValues { (_, dto) ->
        MaterializedEntity(
            entityType = dto.entityType,
            id = dto.id,
            fields = dto.fields,
            fieldHlcs = dto.fieldHlcs.mapValues { Hlc.parse(it.value) },
            deleted = dto.deleted,
            deletedHlc = dto.deletedHlc?.let { Hlc.parse(it) },
        )
    },
)
