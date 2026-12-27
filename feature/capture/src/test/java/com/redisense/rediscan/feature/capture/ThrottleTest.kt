package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThrottleTest {

    @Test
    fun isQueueThrottled_boundary() {
        assertFalse(isQueueThrottled(pendingCount = 8, maxPendingBeforeThrottle = 8))
        assertTrue(isQueueThrottled(pendingCount = 9, maxPendingBeforeThrottle = 8))
        assertFalse(isQueueThrottled(pendingCount = 0, maxPendingBeforeThrottle = 8))
    }
}
