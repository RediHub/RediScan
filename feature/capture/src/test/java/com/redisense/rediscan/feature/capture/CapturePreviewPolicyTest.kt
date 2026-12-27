package com.redisense.rediscan.feature.capture

import org.junit.Assert.*
import org.junit.Test

class CapturePreviewPolicyTest {
    private val fifty = CaptureResolution(8160, 6120, vendorOnly = true)

    @Test fun optedInVendorFiftyUsesPlainPreview() {
        assertTrue(usePlain50Preview(fifty, diagnosticEnabled = true))
    }

    @Test fun ordinaryBuildKeepsExistingExtensionPolicy() {
        assertFalse(usePlain50Preview(fifty, diagnosticEnabled = false))
    }

    @Test fun unavailableOrUnselectedExperimentKeepsExtensions() {
        assertFalse(usePlain50Preview(null, diagnosticEnabled = true))
    }

    @Test fun publicFiftyIsOutsideVendorComparison() {
        assertFalse(usePlain50Preview(fifty.copy(vendorOnly = false), diagnosticEnabled = true))
    }

    @Test fun twelveAndTwentyFourKeepExtensions() {
        assertFalse(usePlain50Preview(CaptureResolution(4080, 3060, true), true))
        assertFalse(usePlain50Preview(CaptureResolution(5712, 4284, true), true))
    }

    @Test fun invalidOversizedAndOtherModesKeepExtensions() {
        for (mode in listOf(CaptureResolution(0, 6120, true), CaptureResolution(-8160, -6120, true),
            CaptureResolution(8250, 6250, true), CaptureResolution(8000, 6000, true),
            CaptureResolution(16320, 12240, true))) {
            assertFalse(usePlain50Preview(mode, true))
        }
    }

    @Test fun anotherExactFiftySizeDoesNotNeedDeviceSpecificDimensions() {
        assertTrue(usePlain50Preview(CaptureResolution(8192, 6144, true), true))
    }
}
