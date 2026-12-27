package com.redisense.rediscan.core.storage

import org.junit.Assert.assertEquals
import org.junit.Test

class PageFileNamingTest {

    @Test
    fun md5Hex8_knownVector() {
        // MD5("") = d41d8cd98f00b204e9800998ecf8427e -> first 8 hex chars
        assertEquals("d41d8cd9", md5Hex8(ByteArray(0)))
        // MD5("abc") = 900150983cd24fb0d6963f7d28e17f72
        assertEquals("90015098", md5Hex8("abc".toByteArray()))
    }

    @Test
    fun buildPageFileName_shape() {
        assertEquals("0010~page-1~abcd1234.jpg", buildPageFileName(10, "page-1", "abcd1234"))
        assertEquals("0000~page-1~abcd1234.jpg", buildPageFileName(0, "page-1", "abcd1234"))
    }

    @Test
    fun buildThumbFileName_shape() {
        assertEquals("page-1~abcd1234.jpg", buildThumbFileName("page-1", "abcd1234"))
    }

    @Test
    fun namingFunctions_rejectTraversalAndUnsafeTokens() {
        val badTokens = listOf("", " ", ".", "..", "../x", "a/b", "a\\b", "a~b", "a:b")
        for (bad in badTokens) {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { buildPageFileName(1, bad, "abcd1234") }
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { buildPageFileName(1, "page-1", bad) }
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { buildThumbFileName(bad, "abcd1234") }
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { buildOcrSidecarFileName(bad) }
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { buildSignatureFileName(bad, "abcd1234") }
        }
        // Standard UUID / dotted / underscored identifiers continue to pass.
        assertEquals(
            "0001~550e8400-e29b-41d4-a716-446655440000~a_b.c123.jpg",
            buildPageFileName(1, "550e8400-e29b-41d4-a716-446655440000", "a_b.c123"),
        )
    }
}
