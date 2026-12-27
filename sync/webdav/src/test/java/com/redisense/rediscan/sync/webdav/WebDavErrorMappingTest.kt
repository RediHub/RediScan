package com.redisense.rediscan.sync.webdav

import com.redisense.rediscan.core.sync.SyncError
import org.junit.Assert.assertTrue
import org.junit.Test

/** One case per SPEC §10.4's table row, Nextcloud column. */
class WebDavErrorMappingTest {

    @Test fun status401_authDead() = assertTrue(mapWebDavError(401) is SyncError.AuthDead)

    @Test
    fun status403_validSyncTokenPrecondition_cursorDead() =
        assertTrue(mapWebDavError(403, davError = "{DAV:}valid-sync-token") is SyncError.CursorDead)

    @Test
    fun status403_otherPrecondition_authDead() =
        assertTrue(mapWebDavError(403, davError = null) is SyncError.AuthDead)

    @Test fun status405_mkcolAlreadyExists_conflict() = assertTrue(mapWebDavError(405) is SyncError.Conflict)
    @Test fun status412_conflict() = assertTrue(mapWebDavError(412) is SyncError.Conflict)
    @Test fun status404_gone() = assertTrue(mapWebDavError(404) is SyncError.Gone)
    @Test fun status415_reportUnsupported_gone() = assertTrue(mapWebDavError(415) is SyncError.Gone)
    @Test fun status429_rateLimited() = assertTrue(mapWebDavError(429) is SyncError.RateLimited)
    @Test fun status507_quotaFull() = assertTrue(mapWebDavError(507) is SyncError.QuotaFull)
    @Test fun status500_transient() = assertTrue(mapWebDavError(500) is SyncError.Transient)
    @Test fun status503_transient() = assertTrue(mapWebDavError(503) is SyncError.Transient)
    @Test fun unmappedStatus_defaultsTransient_neverSwallowed() = assertTrue(mapWebDavError(999) is SyncError.Transient)
}
