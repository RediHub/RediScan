package com.redisense.rediscan.feature.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OemBatteryCheckTest {
    @Test
    fun isAggressiveOem_knownOem_lowercase_matches() {
        assertTrue(isAggressiveOem("xiaomi"))
    }

    @Test
    fun isAggressiveOem_knownOem_mixedCase_matches() {
        assertTrue(isAggressiveOem("Samsung"))
    }

    @Test
    fun isAggressiveOem_unknownOem_noMatch() {
        assertFalse(isAggressiveOem("Google"))
    }

    @Test
    fun isAggressiveOem_blank_noMatch() {
        assertFalse(isAggressiveOem(""))
    }
}
