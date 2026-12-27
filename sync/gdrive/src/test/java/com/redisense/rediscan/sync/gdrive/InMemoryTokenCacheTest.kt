package com.redisense.rediscan.sync.gdrive

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InMemoryTokenCacheTest {
    @Test
    fun returnsCachedTokenUntilTtlExpires() = runBlocking {
        var now = 1_000L
        val cache = InMemoryTokenCache(ttlMs = 45L * 60 * 1000L, clockMs = { now })

        cache.put("tok-1")
        assertEquals("tok-1", cache.get())

        now += 44L * 60 * 1000L
        assertEquals("tok-1", cache.get())

        now += 60 * 1000L
        assertNull(cache.get())
    }

    @Test
    fun invalidateClearsCachedTokenImmediately() = runBlocking {
        val now = 1_000L
        val cache = InMemoryTokenCache(ttlMs = 45L * 60 * 1000L, clockMs = { now })

        cache.put("tok-secret")
        assertEquals("tok-secret", cache.get())

        cache.invalidate()
        assertNull(cache.get())
    }
}
