package com.redisense.rediscan.core.sync

/**
 * SPEC.md §10.4 — every provider error maps to one of these; the core
 * handles the class, never the provider (the actual HTTP-status mapping,
 * e.g. Drive's 403/429 vs Nextcloud's 429/507, is adapter-specific and
 * lives in each adapter, not here).
 */
sealed class SyncError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class AuthDead(cause: Throwable? = null) : SyncError("authentication expired or revoked", cause)
    class RateLimited(val retryAfterMillis: Long? = null, cause: Throwable? = null) : SyncError("rate limited", cause)
    class QuotaFull(cause: Throwable? = null) : SyncError("storage quota exceeded", cause)
    class CursorDead(cause: Throwable? = null) : SyncError("sync cursor expired", cause)
    class Conflict(cause: Throwable? = null) : SyncError("remote conflict (409/412)", cause)
    class Transient(cause: Throwable? = null) : SyncError("transient server error", cause)
    class Gone(cause: Throwable? = null) : SyncError("remote resource no longer exists", cause)
}

/** What SPEC §10.4's "Action" column means to do, independent of any specific caller (WorkManager, sync loop, ...). */
enum class SyncErrorAction { STOP_AND_NOTIFY, BACKOFF_RETRY, RESET_CURSOR, REFETCH_RETRY, INVALIDATE_CACHE }

val SyncError.action: SyncErrorAction
    get() = when (this) {
        is SyncError.AuthDead -> SyncErrorAction.STOP_AND_NOTIFY
        is SyncError.QuotaFull -> SyncErrorAction.STOP_AND_NOTIFY
        is SyncError.RateLimited -> SyncErrorAction.BACKOFF_RETRY
        is SyncError.Transient -> SyncErrorAction.BACKOFF_RETRY
        is SyncError.CursorDead -> SyncErrorAction.RESET_CURSOR
        is SyncError.Conflict -> SyncErrorAction.REFETCH_RETRY
        is SyncError.Gone -> SyncErrorAction.INVALIDATE_CACHE
    }
