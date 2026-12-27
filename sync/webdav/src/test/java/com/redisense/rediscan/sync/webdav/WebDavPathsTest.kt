package com.redisense.rediscan.sync.webdav

import org.junit.Assert.assertEquals
import org.junit.Test

class WebDavPathsTest {

    @Test
    fun filesRoot_matchesNextcloudConvention() {
        assertEquals("/remote.php/dav/files/alice", WebDavPaths.filesRoot("alice"))
    }

    @Test
    fun uploadsRoot_matchesNextcloudConvention() {
        assertEquals("/remote.php/dav/uploads/alice", WebDavPaths.uploadsRoot("alice"))
    }

    @Test
    fun href_joinsRelativePathUnderFilesRoot() {
        assertEquals(
            "/remote.php/dav/files/alice/RediScanApp/.scandoc/log/dev-A/000001.jsonl",
            WebDavPaths.href("alice", "RediScanApp/.scandoc/log/dev-A/000001.jsonl"),
        )
    }

    @Test
    fun splitSegments_dropsEmptyParts() {
        assertEquals(listOf("Work ~b41c", "Invoices ~d902", "file.jpg"), WebDavPaths.splitSegments("/Work ~b41c/Invoices ~d902/file.jpg/"))
    }

    @Test
    fun encodeSegment_encodesSpaceAsPercent20NotPlus() {
        assertEquals("Work%20%7Eb41c", WebDavPaths.encodeSegment("Work ~b41c"))
    }

    @Test
    fun encodeSegment_plainNameUnchanged() {
        assertEquals("Taxes", WebDavPaths.encodeSegment("Taxes"))
    }

    @Test
    fun splitSegments_and_encodeSegment_rejectUnsafeInputs() {
        val badSegments = listOf(".", "..", "a\\b", "a?b", "a#b", "a\u0000b", "a\nb")
        for (bad in badSegments) {
            org.junit.Assert.assertThrows("Expected splitSegments rejection for '$bad'", IllegalArgumentException::class.java) {
                WebDavPaths.splitSegments("ok/$bad/file.jpg")
            }
            org.junit.Assert.assertThrows("Expected encodeSegment rejection for '$bad'", IllegalArgumentException::class.java) {
                WebDavPaths.encodeSegment(bad)
            }
        }
    }
}
