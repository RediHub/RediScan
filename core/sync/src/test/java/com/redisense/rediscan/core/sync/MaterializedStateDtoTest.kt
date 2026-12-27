package com.redisense.rediscan.core.sync

import kotlin.random.Random
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** SPEC.md §11 checkpoint JSON round-trip — the wire format `SyncEngine` writes/reads. */
class MaterializedStateDtoTest {

    @Test
    fun toDto_toDomain_jsonRoundTrip_isLossless() {
        // Compared via toDto() on both sides, not raw domain equality — effectiveParentId is
        // deliberately not carried by the DTO (see its kdoc), so a state with an active orphan
        // verdict would otherwise show a spurious diff that isn't a real round-trip loss.
        val ops = generateRandomOps(Random(11L), 30)
        val state = Materializer.materialize(ops)

        val json = Json.encodeToString(MaterializedStateDto.serializer(), state.toDto())
        val decoded = Json.decodeFromString(MaterializedStateDto.serializer(), json).toDomain()

        assertEquals(state.toDto(), decoded.toDto())
    }

    @Test
    fun emptyState_roundTrips() {
        val state = MaterializedState(emptyMap())
        val json = Json.encodeToString(MaterializedStateDto.serializer(), state.toDto())
        assertEquals(state, Json.decodeFromString(MaterializedStateDto.serializer(), json).toDomain())
    }
}
