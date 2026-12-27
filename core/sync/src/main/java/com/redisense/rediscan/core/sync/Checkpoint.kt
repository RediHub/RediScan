package com.redisense.rediscan.core.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * SPEC.md §11 — `.scandoc/checkpoint/<hlc>.json`. [hlc] is [Hlc.toString] of the max Hlc this
 * state reflects (used both as the remote filename and to seed a bootstrapping device's
 * clock — see SyncEngine's "GOTCHA — seed the HLC"). [seqByDevice] is the per-peer segment
 * cutoff this checkpoint incorporates — see [Materializer]'s kdoc for why this must be a
 * segment `seq`, not an Hlc threshold.
 */
data class CheckpointFile(
    val hlc: String,
    val seqByDevice: Map<String, Long>,
    val state: MaterializedState,
)

@Serializable
data class CheckpointFileDto(
    val hlc: String,
    val seqByDevice: Map<String, Long>,
    val state: MaterializedStateDto,
)

/** `ignoreUnknownKeys` — same cross-device/cross-version reasoning as [opJson]. */
val checkpointJson: Json = Json { ignoreUnknownKeys = true }

fun CheckpointFile.toDto(): CheckpointFileDto = CheckpointFileDto(hlc, seqByDevice, state.toDto())
fun CheckpointFileDto.toDomain(): CheckpointFile = CheckpointFile(hlc, seqByDevice, state.toDomain())
