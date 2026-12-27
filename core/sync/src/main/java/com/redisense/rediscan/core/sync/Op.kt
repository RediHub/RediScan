package com.redisense.rediscan.core.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * SPEC.md §8 — "facts about changes," not state snapshots. Two verbs.
 * `fields` reuses kotlinx.serialization's own generic JSON tree type
 * instead of a `Map<String, Any>` value union — no precedent in this
 * codebase for that, and JsonElement already handles null/string/number/
 * boolean uniformly (e.g. `parentId: null` for a root move).
 */
@Serializable
sealed class Op {
    abstract val entity: EntityType
    abstract val id: String
    abstract val hlc: String
    abstract val dev: String

    /** `fields` is partial — only what changed. Essential for per-field merge, see Materializer. */
    @Serializable
    @SerialName("upsert")
    data class Upsert(
        override val entity: EntityType,
        override val id: String,
        override val hlc: String,
        override val dev: String,
        val fields: Map<String, JsonElement>,
    ) : Op()

    @Serializable
    @SerialName("delete")
    data class Delete(
        override val entity: EntityType,
        override val id: String,
        override val hlc: String,
        override val dev: String,
    ) : Op()
}

/** `classDiscriminator = "op"` matches SPEC's literal `"op":"upsert"` field name (not kotlinx's default "type"). */
val opJson: Json = Json {
    classDiscriminator = "op"
    ignoreUnknownKeys = true // op logs are cross-device/cross-version — never trust unknown fields to be absent
}
