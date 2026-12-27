package com.redisense.rediscan.feature.capture

/** SPEC.md §5: "queue-depth guard: >8 pending -> briefly throttle the shutter." */
fun isQueueThrottled(pendingCount: Int, maxPendingBeforeThrottle: Int): Boolean = pendingCount > maxPendingBeforeThrottle
