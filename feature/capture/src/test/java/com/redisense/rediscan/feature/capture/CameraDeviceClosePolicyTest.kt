package com.redisense.rediscan.feature.capture

import org.junit.Assert.*
import org.junit.Test

class CameraDeviceClosePolicyTest {
    private val fifty = CaptureResolution(8160, 6120, vendorOnly = true)

    @Test fun optedInVendorFiftyRequiresActualClosure() { assertTrue(verify50DeviceClosure(fifty, true)) }
    @Test fun ordinaryBuildKeepsExistingHandoff() { assertFalse(verify50DeviceClosure(fifty, false)) }
    @Test fun unselectedExperimentKeepsExistingHandoff() { assertFalse(verify50DeviceClosure(null, true)) }
    @Test fun publicFiftyIsOutsideComparison() { assertFalse(verify50DeviceClosure(fifty.copy(vendorOnly = false), true)) }
    @Test fun twelveAndTwentyFourStayUnchanged() {
        assertFalse(verify50DeviceClosure(CaptureResolution(4080, 3060, true), true))
        assertFalse(verify50DeviceClosure(CaptureResolution(5712, 4284, true), true))
    }
    @Test fun invalidOversizedAndOtherModesAreExcluded() {
        for (mode in listOf(CaptureResolution(0, 6120, true), CaptureResolution(-8160, -6120, true),
            CaptureResolution(8250, 6250, true), CaptureResolution(8000, 6000, true),
            CaptureResolution(16320, 12240, true))) assertFalse(verify50DeviceClosure(mode, true))
    }
    @Test fun anotherFiftySizeDoesNotNeedDeviceSpecificDimensions() {
        assertTrue(verify50DeviceClosure(CaptureResolution(8192, 6144, true), true))
    }

    @Test fun optedInSamsungStartsObservingBeforeResolutionIsKnown() {
        assertTrue(observePreviewDeviceClosure(true, true, true, true, 33))
    }
    @Test fun observationIsAbsentInOrdinaryBuilds() {
        assertFalse(observePreviewDeviceClosure(false, true, true, true, 37))
    }
    @Test fun observationRequiresSamsungStreamFlag() {
        assertFalse(observePreviewDeviceClosure(true, false, true, true, 37))
    }
    @Test fun observationRequiresPixelCaptureFlag() {
        assertFalse(observePreviewDeviceClosure(true, true, false, true, 37))
    }
    @Test fun observationIsAbsentOnOtherManufacturers() {
        assertFalse(observePreviewDeviceClosure(true, true, true, false, 37))
    }
    @Test fun observationRespectsApiBoundary() {
        assertFalse(observePreviewDeviceClosure(true, true, true, true, 32))
        assertTrue(observePreviewDeviceClosure(true, true, true, true, 37))
    }
}
