package com.redisense.rediscan.core.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceNameHistoryTest {
    @Test
    fun mergeDeviceNames_preservesDeletedHistoryAndPrefersLive() {
        val history = mapOf(
            "old-device" to "Galaxy Z Fold8 Ultra",
            "active-device" to "Old Name",
        )
        val live = listOf(
            PeerDeviceEntity(
                deviceId = "active-device",
                displayName = "Galaxy S25 Ultra",
                isThisDevice = false,
                lastSeenAtMillis = 1234L,
            ),
        )
        val merged = mergeDeviceNames(history, live)
        assertEquals("Galaxy Z Fold8 Ultra", merged["old-device"])
        assertEquals("Galaxy S25 Ultra", merged["active-device"])
    }
}
