package com.redisense.rediscan.sync.gdrive

import com.redisense.rediscan.core.sync.isImmutableContentAddressedPath
import com.redisense.rediscan.core.sync.shouldSkipUploadFromIndex
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleDriveImmutablePathTest {

    @Test
    fun matchesImmutableContentAddressedPaths() {
        assertTrue(isImmutableContentAddressedPath("Receipts/0001~page-1~a1b2c3d4.jpg"))
        assertTrue(isImmutableContentAddressedPath("Receipts/0012~abc_123~DEADBEEF.heic"))
        assertTrue(isImmutableContentAddressedPath("Doc/0000~p9~01234567.png"))
        assertTrue(isImmutableContentAddressedPath(".scandoc/thumbs/page-1~a1b2c3d4.jpg"))
        assertTrue(isImmutableContentAddressedPath(".scandoc/ocr/0123abcd.json"))
        assertTrue(isImmutableContentAddressedPath(".scandoc/signatures/sig-1~feedface.png"))
    }

    @Test
    fun rejectsMutableAndNonContentAddressedPaths() {
        assertFalse(isImmutableContentAddressedPath(".scandoc/devices/dev-1.json"))
        assertFalse(isImmutableContentAddressedPath(".scandoc/segments/dev-1/000001.jsonl"))
        assertFalse(isImmutableContentAddressedPath(".scandoc/checkpoint/latest.json"))
        assertFalse(isImmutableContentAddressedPath(".scandoc/ocr/nothex!!.json"))
        assertFalse(isImmutableContentAddressedPath(".scandoc/thumbs/page-1~zzzzzzzz.jpg"))
        assertFalse(isImmutableContentAddressedPath("Doc/0001~page-1~1234.jpg"))
        assertFalse(isImmutableContentAddressedPath("Doc/notes.txt"))
    }

    @Test
    fun shouldSkipUploadOnlyWhenHashAddressedAndExactPositiveSizeMatches() {
        val pagePath = "Doc/0001~p1~a1b2c3d4.jpg"
        assertTrue(shouldSkipUploadFromIndex(pagePath, expectedSize = 2048L, existingSize = 2048L))
        assertFalse(shouldSkipUploadFromIndex(pagePath, expectedSize = 2048L, existingSize = 1024L))
        assertFalse(shouldSkipUploadFromIndex(pagePath, expectedSize = 2048L, existingSize = null))
        assertFalse(shouldSkipUploadFromIndex(pagePath, expectedSize = 0L, existingSize = 0L))
        assertFalse(shouldSkipUploadFromIndex(".scandoc/devices/dev-1.json", expectedSize = 120L, existingSize = 120L))
    }
}
