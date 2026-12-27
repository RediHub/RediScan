package com.redisense.rediscan.sync.webdav

import com.redisense.rediscan.core.sync.SyncError

/**
 * SPEC.md §10.4's error-taxonomy table, Nextcloud column. [davError] is the
 * XML precondition name from a WebDAV error body (e.g.
 * `{DAV:}valid-sync-token`) — sabre.io/Nextcloud signal a dead sync-token
 * via `403` + that precondition, not a distinct HTTP status (unlike Drive's
 * `410`). Verified against SPEC's literal table; the exact precondition
 * string should be confirmed against a real server at on-device test time.
 *
 * `405` maps to [SyncError.Conflict], not the generic transient/retry
 * fallback — confirmed against a real Nextcloud server: RFC 4918 defines
 * `405 Method Not Allowed` as `MKCOL`'s standard response when the
 * collection already exists. Left unmapped (falling to `Transient`/
 * `BACKOFF_RETRY`), this was a real, confirmed infinite-retry-loop bug —
 * `WebDavProvider.ensureLayout()`'s idempotent MKCOL walk retried the
 * already-existing root folder forever on every sync after the first,
 * never reaching push/pull at all.
 *
 * `415` + `{DAV:}supported-report` maps to [SyncError.Gone], not
 * `Transient` — also confirmed against a real server: this is exactly how
 * a server signals "I don't support `sync-collection` REPORT at all" (RFC
 * 6578 §3.1's negotiation failure case), the literal trigger
 * [WebDavDeltaSync]'s PROPFIND fallback exists for. Left as `Transient`/
 * `BACKOFF_RETRY`, this retried forever too — a REPORT-unsupported server
 * says so on every attempt, retrying can never succeed.
 */
fun mapWebDavError(httpStatus: Int, davError: String? = null, cause: Throwable? = null): SyncError = when (httpStatus) {
    401 -> SyncError.AuthDead(cause)
    403 -> if (davError == "{DAV:}valid-sync-token") SyncError.CursorDead(cause) else SyncError.AuthDead(cause)
    405 -> SyncError.Conflict(cause)
    412 -> SyncError.Conflict(cause)
    404 -> SyncError.Gone(cause)
    415 -> SyncError.Gone(cause)
    429 -> SyncError.RateLimited(cause = cause)
    507 -> SyncError.QuotaFull(cause)
    in 500..599 -> SyncError.Transient(cause)
    else -> SyncError.Transient(cause) // unmapped codes -> transient/retry, never silently swallowed
}
