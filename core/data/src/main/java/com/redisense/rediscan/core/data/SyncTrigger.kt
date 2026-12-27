package com.redisense.rediscan.core.data

/**
 * SPEC.md §7 sync triggers. Interface lives here (not `:sync:gdrive`) so
 * [ScanLibraryRepository] can call it without `:core:data` depending on
 * `:sync:gdrive` (which already depends on `:core:data` — would cycle).
 * Same port-in-core/impl-in-adapter pattern as [BlobPort]/[OpLogPort],
 * just the module direction reversed. Real impl (`WorkManagerSyncTrigger`)
 * lives in `:sync:gdrive`, bound via `@Binds`.
 */
interface SyncTrigger {
    /** Coalesced, near-immediate — SPEC.md §7's "seconds" row. */
    fun requestExpedited()

    /** Debounced local-op trigger so bulk imports don't enqueue dozens of syncs. */
    fun requestExpeditedDebounced(delayMs: Long = 2_500L) = requestExpedited()

    /** Idempotent — call on every app start, `ExistingPeriodicWorkPolicy.KEEP` avoids duplicating the schedule. */
    fun ensurePeriodicScheduled()
}
