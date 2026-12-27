package com.redisense.rediscan.sync.gdrive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChunkSizeTest {
    @Test
    fun wifi_is8MB() = assertEquals(8L * 1024 * 1024, chunkSizeBytes(NetworkTransport.WIFI))

    @Test
    fun cellular_is1MB() = assertEquals(1L * 1024 * 1024, chunkSizeBytes(NetworkTransport.CELLULAR))

    @Test
    fun other_fallsBackTo1MB() = assertEquals(1L * 1024 * 1024, chunkSizeBytes(NetworkTransport.OTHER))

    @Test
    fun allSizes_areMultiplesOf256KB() {
        val required = 256L * 1024
        NetworkTransport.entries.forEach { assertTrue(chunkSizeBytes(it) % required == 0L) }
    }
}
