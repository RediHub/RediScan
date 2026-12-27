package com.redisense.rediscan.sync.gdrive

import org.junit.Assert.assertEquals
import org.junit.Test

class DrivePathsTest {

    @Test
    fun segmentPath_matchesSpecConvention_zeroPaddedSixDigits() {
        assertEquals(".scandoc/log/dev-A/000001.jsonl", DrivePaths.segmentPath("dev-A", 1))
        assertEquals(".scandoc/log/dev-A/000042.jsonl", DrivePaths.segmentPath("dev-A", 42))
    }

    @Test
    fun deviceInfoPath_matchesSpecConvention() {
        assertEquals(".scandoc/devices/dev-A.json", DrivePaths.deviceInfoPath("dev-A"))
    }

    @Test
    fun splitSegments_dropsEmptyParts() {
        assertEquals(listOf("Work ~b41c", "Invoices ~d902", "file.jpg"), DrivePaths.splitSegments("/Work ~b41c/Invoices ~d902/file.jpg/"))
    }

    @Test
    fun splitSegments_singleSegment() {
        assertEquals(listOf("RediScanApp"), DrivePaths.splitSegments("RediScanApp"))
    }

    @Test
    fun escapeQueryValue_escapesSingleQuoteAndBackslash() {
        assertEquals("""O\'Brien""", DrivePaths.escapeQueryValue("O'Brien"))
        assertEquals("""a\\b""", DrivePaths.escapeQueryValue("""a\b"""))
    }

    @Test
    fun escapeQueryValue_plainNameUnchanged() {
        assertEquals("Taxes", DrivePaths.escapeQueryValue("Taxes"))
    }
}
