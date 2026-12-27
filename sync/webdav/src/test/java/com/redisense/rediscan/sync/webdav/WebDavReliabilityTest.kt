package com.redisense.rediscan.sync.webdav

import com.redisense.rediscan.core.sync.SyncError
import com.redisense.rediscan.core.sync.shouldSkipUploadFromIndex
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavReliabilityTest {

    @Test
    fun maps404ToGoneAnd412ToConflict() {
        assertTrue(mapWebDavError(404) is SyncError.Gone)
        assertTrue(mapWebDavError(412) is SyncError.Conflict)
    }

    @Test
    fun skipsUploadOnlyForImmutablePathWithMatchingPositiveSize() {
        assertTrue(shouldSkipUploadFromIndex("Doc/0001~p1~a1b2c3d4.jpg", 4096L, 4096L))
        assertFalse(shouldSkipUploadFromIndex("Doc/0001~p1~a1b2c3d4.jpg", 4096L, 2048L))
        assertFalse(shouldSkipUploadFromIndex(".scandoc/devices/dev-1.json", 128L, 128L))
    }
}
