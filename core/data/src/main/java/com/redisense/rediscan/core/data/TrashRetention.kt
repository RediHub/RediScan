package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.sync.Hlc
import com.redisense.rediscan.core.sync.TRASH_RETENTION_MILLIS

/**
 * True once [hlcDeleted]'s embedded delete time is more than [TRASH_RETENTION_MILLIS] in the
 * past — the Trash purge sweep's eligibility check. `null` (never soft-deleted) is never eligible.
 */
fun isPastTrashRetention(hlcDeleted: String?, nowMillis: Long): Boolean =
    hlcDeleted != null && nowMillis - Hlc.parse(hlcDeleted).millis > TRASH_RETENTION_MILLIS

/** Whole days remaining before [hlcDeleted] becomes purge-eligible — clamped to >= 0, for the Trash row's countdown. */
fun trashDaysLeft(hlcDeleted: String?, nowMillis: Long): Int {
    if (hlcDeleted == null) return 0
    val remaining = TRASH_RETENTION_MILLIS - (nowMillis - Hlc.parse(hlcDeleted).millis)
    return (remaining / (24L * 60 * 60 * 1000)).toInt().coerceAtLeast(0)
}
