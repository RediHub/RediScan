package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureTimingTest {
    @Test fun realtimeSensorTimestampSeparatesExposureFromBufferDelivery() {
        val timing = captureTiming(1_000L, 1_400L, 1_025_900_000L, true, false)
        assertEquals(1_025L, timing.exposureStartedAtMs)
        assertEquals(1_000L, timing.submittedAtMs)
        assertEquals(1_400L, timing.bufferReadyAtMs)
        assertEquals(false, timing.precaptureTriggered)
    }

    @Test fun unknownClockNeverReportsAnExposureTimeEvenIfNumbersLookPlausible() {
        assertNull(captureTiming(1_000L, 1_400L, 1_025_000_000L, false, true).exposureStartedAtMs)
    }

    @Test fun missingInvalidAndOutOfRequestSensorTimesAreRejected() {
        for (timestamp in listOf(null, 0L, -1L, 999_000_000L, 1_401_000_000L)) {
            assertNull(captureTiming(1_000L, 1_400L, timestamp, true, false).exposureStartedAtMs)
        }
    }
}
