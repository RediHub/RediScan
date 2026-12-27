package com.redisense.rediscan.core.sync

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpCodecTest {

    @Test
    fun encodeDecode_upsertRoundTrips_includingNullField() {
        val op = Op.Upsert(
            entity = EntityType.folder,
            id = "b41c",
            hlc = Hlc(1_700_000_000_000L, 0, "dev-a").toString(),
            dev = "dev-a",
            fields = mapOf(
                "name" to JsonPrimitive("Work"),
                "parentId" to JsonNull, // root move
                "rank" to JsonPrimitive("a0"),
            ),
        )
        val decoded = decodeJsonl(encodeJsonl(listOf(op)))
        assertEquals(listOf(op), decoded)
    }

    @Test
    fun encodeDecode_deleteRoundTrips() {
        val op = Op.Delete(EntityType.page, "019a3f2c", Hlc(1L, 0, "dev-a").toString(), "dev-a")
        assertEquals(listOf(op), decodeJsonl(encodeJsonl(listOf(op))))
    }

    @Test
    fun encode_usesOpAsDiscriminatorKey_matchingSpecLiteralShape() {
        val op = Op.Upsert(EntityType.page, "p1", "hlc", "dev-a", emptyMap())
        val line = encodeJsonl(listOf(op))
        assertTrue(line.contains("\"op\":\"upsert\""))
    }

    @Test
    fun decode_multipleLines_oneOpPerLine() {
        val ops = listOf(
            Op.Upsert(EntityType.page, "p1", "hlc1", "dev-a", emptyMap()),
            Op.Delete(EntityType.page, "p2", "hlc2", "dev-a"),
        )
        assertEquals(ops, decodeJsonl(encodeJsonl(ops)))
    }

    @Test
    fun decode_ignoresUnknownKeys_crossVersionTolerance() {
        val lenient = decodeJsonl(
            """{"op":"delete","entity":"page","id":"p1","hlc":"h","dev":"d","futureField":"x"}""",
        )
        assertEquals(1, lenient.size)
    }

    @Test
    fun decode_blankLinesIgnored() {
        val ops = listOf(Op.Delete(EntityType.folder, "f1", "h", "d"))
        val withBlankLines = encodeJsonl(ops) + "\n\n"
        assertEquals(ops, decodeJsonl(withBlankLines))
    }
}
