package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class YuvPlaneLayoutTest {
    @Test fun paddedRowsNeedNoTrailingPadding() {
        assertEquals(14L, YuvPlaneLayout.requiredBytes(4, 3, 5, 1))
        YuvPlaneLayout.validate(4, 3, 5, 1, 14)
        assertThrows(IllegalArgumentException::class.java) { YuvPlaneLayout.validate(4, 3, 5, 1, 13) }
    }

    @Test fun interleavedChromaAllowsOnlyLastSampleOfLastRow() {
        assertEquals(11L, YuvPlaneLayout.requiredBytes(3, 2, 6, 2))
        YuvPlaneLayout.validate(3, 2, 6, 2, 11)
        assertThrows(IllegalArgumentException::class.java) { YuvPlaneLayout.validate(3, 2, 6, 2, 10) }
    }

    @Test fun nonUnitLumaPixelStrideIsSupported() {
        assertEquals(19L, YuvPlaneLayout.requiredBytes(4, 2, 12, 2))
    }

    @Test fun overlappingRowsOrEmptyPlanesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { YuvPlaneLayout.requiredBytes(4, 3, 5, 2) }
        assertThrows(IllegalArgumentException::class.java) { YuvPlaneLayout.requiredBytes(0, 3, 5, 1) }
        assertThrows(IllegalArgumentException::class.java) { YuvPlaneLayout.requiredBytes(4, 0, 5, 1) }
        assertThrows(IllegalArgumentException::class.java) { YuvPlaneLayout.requiredBytes(4, 3, 5, 0) }
    }

    @Test fun largeDimensionsUseLongBoundsWithoutOverflow() {
        assertEquals(4_611_686_014_132_420_609L, YuvPlaneLayout.requiredBytes(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, 1))
        assertThrows(IllegalArgumentException::class.java) {
            YuvPlaneLayout.validate(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, 1, Int.MAX_VALUE)
        }
    }

    @Test fun rotationsArePhysicalQuarterTurns() {
        assertEquals(4 to 3, YuvPlaneLayout.uprightSize(4, 3, 0))
        assertEquals(3 to 4, YuvPlaneLayout.uprightSize(4, 3, 90))
        assertEquals(4 to 3, YuvPlaneLayout.uprightSize(4, 3, 180))
        assertEquals(3 to 4, YuvPlaneLayout.uprightSize(4, 3, 270))
        assertThrows(IllegalArgumentException::class.java) { YuvPlaneLayout.uprightSize(4, 3, 45) }
    }
}
