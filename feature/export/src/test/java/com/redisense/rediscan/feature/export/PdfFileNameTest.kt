package com.redisense.rediscan.feature.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfFileNameTest {

    @Test
    fun disambiguatesCollisionsAndCapsUtf8Bytes() {
        val used = mutableSetOf<String>()
        assertEquals("Invoice.pdf", uniquePdfFileName("Invoice", used))
        assertEquals("Invoice (2).pdf", uniquePdfFileName("Invoice", used))
        assertEquals("Invoice (3).pdf", uniquePdfFileName("Invoice", used))

        val longName = "a".repeat(300)
        val firstLong = uniquePdfFileName(longName, used)
        val secondLong = uniquePdfFileName(longName, used)
        assertTrue(firstLong.endsWith(".pdf"))
        assertTrue(secondLong.endsWith(" (2).pdf"))
        assertTrue(firstLong.toByteArray(Charsets.UTF_8).size <= 255)
        assertTrue(secondLong.toByteArray(Charsets.UTF_8).size <= 255)

        val multiByte = "📄".repeat(100)
        val mbName = uniquePdfFileName(multiByte, used)
        assertTrue(mbName.endsWith(".pdf"))
        assertTrue(mbName.toByteArray(Charsets.UTF_8).size <= 255)
    }
}
