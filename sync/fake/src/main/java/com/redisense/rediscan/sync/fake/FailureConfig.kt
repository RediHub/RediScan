package com.redisense.rediscan.sync.fake

/** Injectable adversarial conditions for [FakeProvider] — SPEC.md §15. */
data class FailureConfig(
    val dropRatePercent: Int = 0,
    val rateLimitEveryNth: Int? = null,
    val duplicateNameOnPut: Boolean = false,
    val clockSkewMillis: Long = 0,
    val cursorExpiresAfterCalls: Int? = null,
)

class DroppedRequestException : java.io.IOException("simulated dropped request")
class Http429Exception : java.io.IOException("simulated 429 rate limit")
class CursorExpiredException : java.io.IOException("simulated cursor expiry")
