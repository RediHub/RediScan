package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.sync.Hlc
import com.redisense.rediscan.core.sync.TRASH_RETENTION_MILLIS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 1_700_000_000_000L

private fun hlcAt(millisAgo: Long) = Hlc(NOW - millisAgo, 0, "dev").toString()

class TrashRetentionTest {
    @Test
    fun `null hlcDeleted is never past retention`() {
        assertFalse(isPastTrashRetention(null, NOW))
    }

    @Test
    fun `just under the window is not yet eligible`() {
        assertFalse(isPastTrashRetention(hlcAt(TRASH_RETENTION_MILLIS - 1), NOW))
    }

    @Test
    fun `just over the window is eligible`() {
        assertTrue(isPastTrashRetention(hlcAt(TRASH_RETENTION_MILLIS + 1), NOW))
    }

    @Test
    fun `days left counts down and floors at zero`() {
        assertEquals(30, trashDaysLeft(hlcAt(0), NOW))
        assertEquals(27, trashDaysLeft(hlcAt(3L * 24 * 60 * 60 * 1000), NOW))
        assertEquals(0, trashDaysLeft(hlcAt(TRASH_RETENTION_MILLIS + 999_999), NOW))
        assertEquals(0, trashDaysLeft(null, NOW))
    }
}
