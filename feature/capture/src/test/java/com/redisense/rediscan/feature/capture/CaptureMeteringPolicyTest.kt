package com.redisense.rediscan.feature.capture

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CaptureMeteringPolicyTest {
    private val fifty = CaptureResolution(8160, 6120, vendorOnly = true)

    @Test fun enabledVendorFiftyUsesContinuousMetering() {
        assertEquals(CaptureMeteringPolicy.CONTINUOUS_50M_DIAGNOSTIC,
            captureMeteringPolicy(fifty, samsungVendorStream = true, diagnosticEnabled = true))
    }

    @Test fun ordinaryBuildRetainsDrain() {
        assertEquals(CaptureMeteringPolicy.DRAIN_BEFORE_STILL,
            captureMeteringPolicy(fifty, samsungVendorStream = true, diagnosticEnabled = false))
    }

    @Test fun publicFiftyStreamRetainsDrain() {
        assertEquals(CaptureMeteringPolicy.DRAIN_BEFORE_STILL,
            captureMeteringPolicy(fifty, samsungVendorStream = false, diagnosticEnabled = true))
    }

    @Test fun vendorTwentyFourAndPublicTwelveRetainDrain() {
        for (resolution in listOf(CaptureResolution(5712, 4284, true), CaptureResolution(4080, 3060))) {
            assertEquals(CaptureMeteringPolicy.DRAIN_BEFORE_STILL,
                captureMeteringPolicy(resolution, samsungVendorStream = true, diagnosticEnabled = true))
        }
    }

    @Test fun invalidOversizedAndOtherNominalModesRetainDrain() {
        for (resolution in listOf(CaptureResolution(0, 6120), CaptureResolution(-8160, -6120),
            CaptureResolution(8250, 6250), CaptureResolution(8000, 6000), CaptureResolution(16320, 12240))) {
            assertEquals(CaptureMeteringPolicy.DRAIN_BEFORE_STILL,
                captureMeteringPolicy(resolution, samsungVendorStream = true, diagnosticEnabled = true))
        }
    }

    @Test fun diagnosticDoesNotDependOnHardcodedSizeOrVendorOnlyJpegAttribution() {
        assertEquals(CaptureMeteringPolicy.CONTINUOUS_50M_DIAGNOSTIC,
            captureMeteringPolicy(CaptureResolution(8192, 6144), true, true))
    }

    @Test fun diagnosticNeverStopsRepeatingOrWaitsForSequence() = runBlocking {
        val drain = CaptureMeteringDrain()
        var stillSubmitted = false
        prepareMeteringForStill(CaptureMeteringPolicy.CONTINUOUS_50M_DIAGNOSTIC, drain) {
            fail("The diagnostic must not stop metering")
        }
        stillSubmitted = true
        assertTrue(stillSubmitted)
        assertFalse(drain.isStopping)
    }

    @Test fun ordinaryPolicyStillWaitsBeforeSubmission() = runBlocking {
        val drain = CaptureMeteringDrain()
        val events = mutableListOf<String>()
        val capture = async(start = CoroutineStart.UNDISPATCHED) {
            prepareMeteringForStill(CaptureMeteringPolicy.DRAIN_BEFORE_STILL, drain) { events += "stop" }
            events += "still"
        }
        assertFalse(capture.isCompleted)
        assertEquals(listOf("stop"), events)
        drain.onSequenceFinished()
        capture.await()
        assertEquals(listOf("stop", "still"), events)
    }

    @Test fun cancellationBeforeDiagnosticPreparationDoesNotSubmitStill() = runBlocking {
        var stillSubmitted = false
        val capture = launch(start = CoroutineStart.UNDISPATCHED) {
            coroutineContext.cancel()
            prepareMeteringForStill(CaptureMeteringPolicy.CONTINUOUS_50M_DIAGNOSTIC, CaptureMeteringDrain()) {
                fail("Must not stop repeating")
            }
            stillSubmitted = true
        }
        capture.join()
        assertFalse(stillSubmitted)
    }

    @Test fun onlyDiagnosticReportsComparisonNotice() {
        assertNull(CaptureMeteringPolicy.DRAIN_BEFORE_STILL.diagnosticNotice)
        assertEquals("50M diagnostic: continuous vendor metering",
            CaptureMeteringPolicy.CONTINUOUS_50M_DIAGNOSTIC.diagnosticNotice)
    }
}
