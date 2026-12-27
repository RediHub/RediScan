package com.redisense.rediscan.sync.gdrive

import com.redisense.rediscan.core.sync.SyncError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DriveAuthResetTest {

    @Test
    fun resetPendingAuthCancelsStuckDeferredAndClearsTokenCache() = runBlocking {
        val state = PendingAuthState(InMemoryTokenCache(clockMs = { 1_000L }))
        state.tokenCache.put("stale-token")
        val (stuck, created) = state.getOrCreate(hasListener = true, emitConsent = { true })
        assertTrue(created)
        assertTrue(state.hasActivePendingAuth())
        assertTrue(state.tokenCache.get() != null)

        state.reset()

        assertTrue(stuck.isCancelled)
        assertFalse(state.hasActivePendingAuth())
        assertNull(state.tokenCache.get())
    }

    @Test
    fun failedEmitConsentThrowsAuthDeadImmediatelyAndLeavesNoPendingAuth() = runBlocking {
        val state = PendingAuthState(InMemoryTokenCache(clockMs = { 1_000L }))
        try {
            state.getOrCreate(hasListener = true, emitConsent = { false })
            fail("Expected SyncError.AuthDead when emitConsent returns false")
        } catch (_: SyncError.AuthDead) {
            // Expected.
        }
        assertFalse(state.hasActivePendingAuth())
    }
}
