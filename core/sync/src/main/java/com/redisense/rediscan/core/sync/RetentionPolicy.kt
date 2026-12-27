package com.redisense.rediscan.core.sync

/**
 * SPEC.md §8.3's trash retention — how long a soft-deleted Folder/Document/Page survives in Trash
 * before `ScanLibraryRepository.purgeExpiredTrash` removes it for good. 30 days, not SPEC's
 * original 90: a scanner's Trash is mostly mis-scans and duplicates, and three months of them is
 * three months of the user's Drive quota held hostage for something they already threw away.
 */
const val TRASH_RETENTION_MILLIS = 30L * 24 * 60 * 60 * 1000

/**
 * Deliberately NOT [TRASH_RETENTION_MILLIS], though it used to be. [SyncEngine]'s `gcSweep` uses
 * this as the floor for how old a checkpoint must be before its covered raw segments can be
 * deleted — a durability margin for a device that has been offline a long time, not a
 * user-visible retention promise. Shortening the Trash window (above) is a product decision;
 * shortening the window in which an offline device can still catch up from raw segments is a
 * data-loss decision, so the two are separate constants now that they disagree.
 */
const val SEGMENT_GC_FLOOR_MILLIS = 90L * 24 * 60 * 60 * 1000
