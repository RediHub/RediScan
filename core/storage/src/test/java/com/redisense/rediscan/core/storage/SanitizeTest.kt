package com.redisense.rediscan.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SanitizeTest {

    @Test
    fun sanitize_stripsForbiddenCharsAndControlChars() {
        assertEquals("Taxes 2024", sanitize("Taxes<>:\"/\\|?* 2024"))
        assertEquals("Report", sanitize("Report"))
    }

    @Test
    fun sanitize_trimsTrailingDotsAndSpaces() {
        assertEquals("Taxes", sanitize("Taxes... "))
    }

    @Test
    fun sanitize_rejectsWindowsReservedNames() {
        assertEquals("_CON", sanitize("CON"))
        assertEquals("_com3", sanitize("com3"))
        assertFalse(sanitize("CON") == "CON")
    }

    @Test
    fun sanitize_capsComponentAt255Bytes() {
        val emojiHeavy = "😀".repeat(200) // 4 bytes each in UTF-8, 800 bytes raw
        val result = sanitize(emojiHeavy)
        assertTrue(result.toByteArray(Charsets.UTF_8).size <= 255)
    }

    @Test
    fun sanitize_cannotEscapeRoot() {
        // No '/' or '\' survives, so the result can never be interpreted as
        // a multi-component path (a literal "...etc" is just one harmless
        // directory name, not a traversal).
        assertFalse(sanitize("../../../etc").contains("/"))
        assertFalse(sanitize("/etc/passwd").contains("/"))
        assertEquals("_", sanitize(".."))
    }
}
