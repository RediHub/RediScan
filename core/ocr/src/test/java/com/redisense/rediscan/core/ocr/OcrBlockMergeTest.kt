package com.redisense.rediscan.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrBlockMergeTest {

    @Test
    fun dropsDuplicateEnglishBlocksFromDevanagariPass() {
        val latin = listOf(
            OcrBlock("BARKHA MEDICALS", listOf(40, 20, 320, 40), 1f),
            OcrBlock("3.FRIENDS MARKET B.BLOCK.", listOf(40, 80, 420, 36), 1f),
        )
        val devanagari = listOf(
            OcrBlock("BARKHA MEDICALS", listOf(42, 22, 316, 38), 1f),
            OcrBlock("3.FRIENDS MARKET B.BLOCK.", listOf(40, 81, 418, 35), 1f),
        )

        val merged = mergeOcrBlocks(latin, devanagari)
        assertEquals(listOf("BARKHA MEDICALS", "3.FRIENDS MARKET B.BLOCK."), merged.map { it.text })
    }

    @Test
    fun preservesHindiBlocksAndReplacesOverlappingGarbledLatin() {
        val latin = listOf(
            OcrBlock("BARKHA MEDICALS", listOf(40, 20, 320, 40), 1f),
            OcrBlock("garbled latin text", listOf(40, 90, 280, 40), 1f),
        )
        val devanagari = listOf(
            OcrBlock("BARKHA MEDICALS", listOf(42, 21, 315, 38), 1f),
            OcrBlock("बरखा मेडिकल्स", listOf(42, 92, 276, 38), 1f),
        )

        val merged = mergeOcrBlocks(latin, devanagari)
        assertEquals(listOf("BARKHA MEDICALS", "बरखा मेडिकल्स"), merged.map { it.text })
    }

    @Test
    fun sortsMultiColumnBlocksInVisualRowReadingOrder() {
        val latin = listOf(
            OcrBlock("RightTop", listOf(400, 24, 150, 36), 1f),
            OcrBlock("LeftBottom", listOf(20, 120, 150, 36), 1f),
            OcrBlock("LeftTop", listOf(20, 20, 150, 36), 1f),
        )
        val devanagari = listOf(
            OcrBlock("दायाँ नीचे", listOf(400, 124, 150, 36), 1f),
        )

        val merged = mergeOcrBlocks(latin, devanagari)
        assertEquals(
            listOf("LeftTop", "RightTop", "LeftBottom", "दायाँ नीचे"),
            merged.map { it.text },
        )
    }

    @Test
    fun dropsExactSameRowNonOverlappingEnglishDuplicate() {
        val latin = listOf(
            OcrBlock("TOTAL 120.00", listOf(300, 200, 180, 30), 1f),
        )
        val devanagari = listOf(
            OcrBlock("total   120.00", listOf(10, 202, 180, 30), 1f),
        )

        val merged = mergeOcrBlocks(latin, devanagari)
        assertEquals(listOf("TOTAL 120.00"), merged.map { it.text })
    }

    @Test
    fun preservesMissingLatinDigitsOnMixedDevanagariLine() {
        val digitWord = OcrWord("2221/C", listOf(180, 20, 120, 36))
        val latin = listOf(
            OcrBlock("Patrank 2221/C", listOf(40, 20, 320, 40), 1f, words = listOf(digitWord)),
        )
        val devanagari = listOf(
            OcrBlock("पत्रांक— निर्माण", listOf(42, 21, 318, 38), 1f),
        )

        val merged = mergeOcrBlocks(latin, devanagari)
        assertEquals(listOf("पत्रांक— निर्माण 2221"), merged.map { it.text })
        assertEquals(listOf(digitWord), merged.single().words)
    }

    @Test
    fun doesNotDuplicateDigitsAlreadyPresentAsDevanagariNumerals() {
        val latin = listOf(
            OcrBlock("2221", listOf(40, 20, 200, 40), 1f),
        )
        val devanagari = listOf(
            OcrBlock("पत्रांक २२२१", listOf(40, 20, 200, 40), 1f),
        )

        val merged = mergeOcrBlocks(latin, devanagari)
        assertEquals(listOf("पत्रांक २२२१"), merged.map { it.text })
    }
}
