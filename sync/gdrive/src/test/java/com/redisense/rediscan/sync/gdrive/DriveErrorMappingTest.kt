package com.redisense.rediscan.sync.gdrive

import com.redisense.rediscan.core.sync.SyncError
import org.junit.Assert.assertTrue
import org.junit.Test

/** One case per SPEC §10.4's table row, Drive column. */
class DriveErrorMappingTest {

    @Test fun status401_authDead() = assertTrue(mapDriveError(401) is SyncError.AuthDead)

    @Test
    fun status403_storageQuotaExceeded_quotaFull() =
        assertTrue(mapDriveError(403, reason = "storageQuotaExceeded") is SyncError.QuotaFull)

    @Test
    fun status403_userRateLimitExceeded_rateLimited() =
        assertTrue(mapDriveError(403, reason = "userRateLimitExceeded") is SyncError.RateLimited)

    @Test
    fun status403_unknownReason_defaultsToRateLimited() =
        assertTrue(mapDriveError(403, reason = null) is SyncError.RateLimited)

    @Test fun status429_rateLimited() = assertTrue(mapDriveError(429) is SyncError.RateLimited)
    @Test fun status410_cursorDead() = assertTrue(mapDriveError(410) is SyncError.CursorDead)
    @Test fun status409_conflict() = assertTrue(mapDriveError(409) is SyncError.Conflict)
    @Test fun status404_gone() = assertTrue(mapDriveError(404) is SyncError.Gone)
    @Test fun status500_transient() = assertTrue(mapDriveError(500) is SyncError.Transient)
    @Test fun status503_transient() = assertTrue(mapDriveError(503) is SyncError.Transient)
    @Test fun unmappedStatus_defaultsTransient_neverSwallowed() = assertTrue(mapDriveError(999) is SyncError.Transient)
}
