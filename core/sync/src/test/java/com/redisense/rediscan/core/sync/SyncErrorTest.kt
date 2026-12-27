package com.redisense.rediscan.core.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** One case per SPEC §10.4's table row. */
class SyncErrorTest {
    @Test fun authDead_stopsAndNotifies() = assertEquals(SyncErrorAction.STOP_AND_NOTIFY, SyncError.AuthDead().action)
    @Test fun quotaFull_stopsAndNotifies() = assertEquals(SyncErrorAction.STOP_AND_NOTIFY, SyncError.QuotaFull().action)
    @Test fun rateLimited_backoffRetry() = assertEquals(SyncErrorAction.BACKOFF_RETRY, SyncError.RateLimited().action)
    @Test fun transient_backoffRetry() = assertEquals(SyncErrorAction.BACKOFF_RETRY, SyncError.Transient().action)
    @Test fun cursorDead_resetCursor() = assertEquals(SyncErrorAction.RESET_CURSOR, SyncError.CursorDead().action)
    @Test fun conflict_refetchRetry() = assertEquals(SyncErrorAction.REFETCH_RETRY, SyncError.Conflict().action)
    @Test fun gone_invalidatesCache() = assertEquals(SyncErrorAction.INVALIDATE_CACHE, SyncError.Gone().action)

    @Test
    fun rateLimited_carriesRetryAfter() {
        val e = SyncError.RateLimited(retryAfterMillis = 5000L)
        assertEquals(5000L, e.retryAfterMillis)
    }
}
