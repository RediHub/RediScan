package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.ocr.OcrBlock
import com.redisense.rediscan.core.ocr.OcrWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHighlightRectsTest {

    @Test
    fun multiLineBlockHighlightsOnlyMatchedWordOnMatchedLine() {
        val block = OcrBlock(
            text = "Pitch Deck\nBOARD013",
            rect = listOf(100, 100, 200, 100),
            conf = 1f,
        )
        val rects = computeSearchHighlightRects(
            blocks = listOf(block),
            query = "pit",
            sampledWidth = 1000,
            sampledHeight = 1000,
        )
        assertEquals(1, rects.size)
        val r = rects.single()
        // Line 0 top band: y in [0.10, 0.15] (not line 1 BOARD013 at [0.15, 0.20])
        assertEquals(0.10f, r.top, 0.001f)
        assertEquals(0.05f, r.height, 0.001f)
        // Word "Pitch" (indices 0..5 of 10 chars -> left ~0.10, width ~0.10)
        assertTrue(r.left in 0.09f..0.11f)
        assertTrue(r.width in 0.09f..0.12f)
    }

    @Test
    fun multiTokenQueryMatchesAllTokensAcrossLines() {
        val block = OcrBlock(
            text = "Pitch Deck\nBOARD013",
            rect = listOf(100, 100, 200, 100),
            conf = 1f,
        )
        val rects = computeSearchHighlightRects(
            blocks = listOf(block),
            query = "pitch board",
            sampledWidth = 1000,
            sampledHeight = 1000,
        )
        assertEquals(2, rects.size)
        assertEquals(0.10f, rects[0].top, 0.001f)
        assertEquals(0.15f, rects[1].top, 0.001f)
    }

    @Test
    fun diacriticInsensitiveMatchingWorks() {
        val block = OcrBlock(
            text = "Café Menu",
            rect = listOf(50, 200, 180, 40),
            conf = 1f,
        )
        val rects = computeSearchHighlightRects(
            blocks = listOf(block),
            query = "cafe",
            sampledWidth = 1000,
            sampledHeight = 1000,
        )
        assertEquals(1, rects.size)
        assertTrue(rects.single().width < 0.12f)
    }

    @Test
    fun collapsesDuplicateOverlappingRects() {
        val latin = OcrBlock("BARKHA MEDICALS", listOf(100, 200, 300, 40), 1f)
        val devDup = OcrBlock("BARKHA MEDICALS", listOf(102, 201, 298, 39), 1f)

        val rects = computeSearchHighlightRects(
            blocks = listOf(latin, devDup),
            query = "barkha",
            sampledWidth = 1000,
            sampledHeight = 1000,
        )
        assertEquals(1, rects.size)
    }

    @Test
    fun exactWordRectsReturnedUntouchedWhenWordsPresent() {
        val block = OcrBlock(
            text = "Let α = 123",
            rect = listOf(10, 20, 500, 40),
            conf = 1f,
            words = listOf(
                OcrWord("Let", listOf(12, 22, 48, 34)),
                OcrWord("α", listOf(70, 22, 22, 34)),
                OcrWord("=", listOf(100, 22, 20, 34)),
                OcrWord("123", listOf(130, 24, 65, 32)),
            ),
        )
        val rects = computeSearchHighlightRects(
            blocks = listOf(block),
            query = "123",
            sampledWidth = 1000,
            sampledHeight = 1000,
        )
        assertEquals(1, rects.size)
        val r = rects.single()
        assertEquals(0.130f, r.left, 0.0001f)
        assertEquals(0.024f, r.top, 0.0001f)
        assertEquals(0.065f, r.width, 0.0001f)
        assertEquals(0.032f, r.height, 0.0001f)
    }

    @Test
    fun legacyMultiLineParagraphNormalizesShortLineAgainstMaxLineLength() {
        val longLine = "A".repeat(60)
        val block = OcrBlock(
            text = "$longLine\nthe end.",
            rect = listOf(100, 100, 600, 100),
            conf = 1f,
        )
        val rects = computeSearchHighlightRects(
            blocks = listOf(block),
            query = "the",
            sampledWidth = 1000,
            sampledHeight = 1000,
        )
        assertEquals(1, rects.size)
        val r = rects.single()
        // "the" is 3 chars out of maxLineLen=60 -> width ~30px / 1000 = 0.030 (not stretched to ~0.225 across 600px)
        assertEquals(0.10f, r.left, 0.005f)
        assertTrue(r.width < 0.04f)
    }
}
