package com.redisense.rediscan.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceNameResolverTest {

    @Test
    fun lookupTableResolvesKnownModels() {
        assertEquals("Galaxy Z Fold8 Ultra", resolveProductNameFromModel("SM-F976B"))
        assertEquals("Galaxy Z Fold8 Ultra", resolveProductNameFromModel("SM-F976U1"))
        assertEquals("Galaxy A55 5G", resolveProductNameFromModel("SM-A556E"))
        assertEquals("Galaxy A55 5G", resolveProductNameFromModel("sm-a556b"))
        assertEquals("LG G8X ThinQ", resolveProductNameFromModel("LM-G850EMW"))
        assertEquals("LG G8X ThinQ", resolveProductNameFromModel("LM-G850"))
        assertNull(resolveProductNameFromModel("UNKNOWN-9999"))
    }

    @Test
    fun displayNamePriorityPrefersMarketNameThenModelLookupThenSettingsThenRawModel() {
        assertEquals(
            "Pixel 9 Pro",
            resolveDeviceDisplayName(
                marketName = "Pixel 9 Pro",
                model = "SM-F976B",
                settingsDeviceName = "My Phone",
            ),
        )
        assertEquals(
            "Galaxy Z Fold8 Ultra",
            resolveDeviceDisplayName(
                marketName = "   ",
                model = "SM-F976B",
                settingsDeviceName = "Tester's Fold",
            ),
        )
        assertEquals(
            "My Custom Phone",
            resolveDeviceDisplayName(
                marketName = null,
                model = "UNKNOWN-123",
                settingsDeviceName = "My Custom Phone",
            ),
        )
        assertEquals(
            "UNKNOWN-123",
            resolveDeviceDisplayName(
                marketName = null,
                model = "UNKNOWN-123",
                settingsDeviceName = "",
            ),
        )
    }

    @Test
    fun inferFormFactorHandlesFoldableTabletAndPhone() {
        assertEquals(DeviceFormFactor.FOLDABLE, inferDeviceFormFactor("Galaxy Z Fold8 Ultra"))
        assertEquals(DeviceFormFactor.FOLDABLE, inferDeviceFormFactor("SM-F976B"))
        assertEquals(DeviceFormFactor.FOLDABLE, inferDeviceFormFactor("Custom Name", "foldable"))
        assertEquals(DeviceFormFactor.TABLET, inferDeviceFormFactor("Galaxy Tab S10 Ultra"))
        assertEquals(DeviceFormFactor.TABLET, inferDeviceFormFactor("Custom Name", "tablet"))
        assertEquals(DeviceFormFactor.PHONE, inferDeviceFormFactor("Galaxy A55 5G"))
        assertEquals(DeviceFormFactor.PHONE, inferDeviceFormFactor("LG G8X ThinQ"))
    }
}
