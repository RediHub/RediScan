package com.redisense.rediscan.core.imaging

import org.junit.Assert.assertEquals
import org.junit.Test

class EnhanceModeTest {
    @Test
    fun nativeValuesRemainStable() {
        assertEquals(0, EnhanceMode.ORIGINAL.nativeValue)
        assertEquals(1, EnhanceMode.MAGIC_COLOR.nativeValue)
        assertEquals(2, EnhanceMode.GRAYSCALE.nativeValue)
        assertEquals(3, EnhanceMode.BLACK_AND_WHITE.nativeValue)
        assertEquals(4, EnhanceMode.CLEAN_DOCUMENT.nativeValue)
    }

    @Test
    fun displayOrderKeepsOriginalThenCleanDocumentWithoutChangingEnumValues() {
        assertEquals(
            listOf(EnhanceMode.ORIGINAL, EnhanceMode.CLEAN_DOCUMENT, EnhanceMode.MAGIC_COLOR, EnhanceMode.GRAYSCALE, EnhanceMode.BLACK_AND_WHITE),
            EnhanceMode.entries.sortedBy(EnhanceMode::displayOrder),
        )
    }
}
