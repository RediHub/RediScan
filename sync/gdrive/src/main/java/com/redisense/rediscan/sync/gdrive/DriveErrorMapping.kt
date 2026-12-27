package com.redisense.rediscan.sync.gdrive

import com.redisense.rediscan.core.sync.SyncError

/**
 * SPEC.md §10.4's error-taxonomy table, Drive column. [reason] is Drive's
 * JSON error body `error.errors[0].reason` — needed specifically to split
 * the two distinct 403s (rate limit vs. quota).
 */
fun mapDriveError(httpStatus: Int, reason: String? = null, cause: Throwable? = null): SyncError = when (httpStatus) {
    401 -> SyncError.AuthDead(cause)
    403 -> if (reason == "storageQuotaExceeded") SyncError.QuotaFull(cause) else SyncError.RateLimited(cause = cause)
    429 -> SyncError.RateLimited(cause = cause)
    410 -> SyncError.CursorDead(cause)
    409 -> SyncError.Conflict(cause)
    404 -> SyncError.Gone(cause)
    in 500..599 -> SyncError.Transient(cause)
    else -> SyncError.Transient(cause) // unmapped codes -> transient/retry, never silently swallowed
}
