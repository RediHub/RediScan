package com.redisense.rediscan.feature.capture

/** Only a demonstrated stream/format incompatibility belongs in the support cache. */
internal class CaptureCapabilityFailure(message: String?, cause: Throwable? = null) : IllegalStateException(message, cause)

/** Buffer loss, device contention, timeout, and shutdown are not capability evidence. */
internal class CaptureTransientFailure(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
