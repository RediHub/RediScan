package com.redisense.rediscan.feature.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentAttributionTest {

    @Test
    fun hlcDeviceIdParsesPipeAndColonFormats() {
        assertEquals("dev-fold8", hlcDeviceId("0001700000000|000002|dev-fold8"))
        assertEquals("dev-g8x", hlcDeviceId("1700000000:3:dev-g8x"))
        assertNull(hlcDeviceId(null))
        assertNull(hlcDeviceId("   "))
        assertNull(hlcDeviceId("malformed"))
    }

    @Test
    fun resolveAttributionDeviceNameHandlesLocalPeerAndUnknown() {
        val peers = mapOf("peer-1" to "LG G8X ThinQ", "peer-2" to "Galaxy A55 5G")
        assertEquals(
            "Galaxy Z Fold8 Ultra",
            resolveAttributionDeviceName("local-id", peers, "local-id", "Galaxy Z Fold8 Ultra"),
        )
        assertEquals(
            "LG G8X ThinQ",
            resolveAttributionDeviceName("peer-1", peers, "local-id", "Galaxy Z Fold8 Ultra"),
        )
        assertNull(
            resolveAttributionDeviceName("unknown-id", peers, "local-id", "Galaxy Z Fold8 Ultra"),
        )
        assertNull(
            resolveAttributionDeviceName(null, peers, "local-id", "Galaxy Z Fold8 Ultra"),
        )
    }

    @Test
    fun formatDeviceTimeLineAppendsDeviceOnlyWhenPresent() {
        assertEquals("Modified 2 days ago · Galaxy Z Fold8 Ultra", formatDeviceTimeLine("Modified 2 days ago", "Galaxy Z Fold8 Ultra"))
        assertEquals("Deleted 2h ago · LG G8X ThinQ", formatDeviceTimeLine("Deleted 2h ago", "LG G8X ThinQ"))
        assertEquals("Modified 2 days ago", formatDeviceTimeLine("Modified 2 days ago", null))
        assertEquals("Modified 2 days ago", formatDeviceTimeLine("Modified 2 days ago", "   "))
    }
}
