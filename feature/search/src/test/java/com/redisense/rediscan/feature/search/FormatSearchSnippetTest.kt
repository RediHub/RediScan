package com.redisense.rediscan.feature.search

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatSearchSnippetTest {

    @Test
    fun deduplicatesBarkhaMedicalsAndTruncatedTrailingLine() {
        val raw = """
            …**BARKHA** MEDICALS
            **BARKHA** MEDICALS
            3.FRIENDS MARKET B.BLOCK.
            3…
        """.trimIndent()

        assertEquals(
            "**BARKHA** MEDICALS · 3.FRIENDS MARKET B.BLOCK.",
            formatSearchSnippet(raw),
        )
    }

    @Test
    fun formatsNormalMultiLineSnippetWithMiddleDotSeparator() {
        val raw = """
            Invoice #4821
            Date: 12 Dec 2026
            Total **450.00**
        """.trimIndent()

        assertEquals(
            "Invoice #4821 · Date: 12 Dec 2026 · Total **450.00**",
            formatSearchSnippet(raw),
        )
    }

    @Test
    fun cleansStrayLeadingEllipsisOnVeryShortSnippet() {
        val raw = "…**BARKHA** MEDICALS"
        assertEquals("**BARKHA** MEDICALS", formatSearchSnippet(raw))
    }
}
