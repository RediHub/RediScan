package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.ocr.OcrBlock
import com.redisense.rediscan.core.ocr.OcrResult
import com.redisense.rediscan.core.ocr.OcrWord
import com.redisense.rediscan.core.storage.md5Hex8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrSidecarTest {

    @Test
    fun toSidecarBytes_roundTripsTextThroughSidecarTextFromBytes() {
        val result = OcrResult(
            text = "INVOICE\nTotal: $42.00",
            blocks = listOf(OcrBlock(text = "INVOICE", rect = listOf(10, 20, 100, 30), conf = 1f)),
        )
        val bytes = result.toSidecarBytes()
        assertEquals(result.text, sidecarTextFromBytes(bytes))
    }

    @Test
    fun toSidecarBytes_isDeterministic_sameContentSameHash() {
        val result = OcrResult(text = "same text", blocks = emptyList())
        val hash1 = md5Hex8(result.toSidecarBytes())
        val hash2 = md5Hex8(result.toSidecarBytes())
        assertEquals(hash1, hash2)
        assertTrue(hash1.length == 8)
    }

    @Test
    fun ocrResultFromSidecarBytes_roundTripsWordsAndReadsLegacyJsonWithoutWords() {
        val withWords = OcrResult(
            text = "Hello World",
            blocks = listOf(
                OcrBlock(
                    text = "Hello World",
                    rect = listOf(10, 20, 200, 30),
                    conf = 1f,
                    words = listOf(
                        OcrWord("Hello", listOf(10, 20, 90, 30)),
                        OcrWord("World", listOf(110, 20, 100, 30)),
                    ),
                ),
            ),
        )
        val decodedWithWords = ocrResultFromSidecarBytes(withWords.toSidecarBytes())
        assertEquals(withWords, decodedWithWords)

        val legacyJson = """{"text":"Old","blocks":[{"text":"Old","rect":[1,2,30,10],"conf":1.0}]}"""
        val decodedLegacy = ocrResultFromSidecarBytes(legacyJson.encodeToByteArray())
        assertEquals(1, decodedLegacy.blocks.size)
        assertEquals(emptyList<OcrWord>(), decodedLegacy.blocks.single().words)
    }
}
