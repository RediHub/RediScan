package com.redisense.rediscan.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * SPEC.md §8.3 — daily sweep that permanently removes Trash items past their [TRASH_RETENTION_MILLIS] retention.
 * Low-priority, no network/battery constraints needed (pure local DB+file work) — see
 * [ScanLibraryRepository.purgeExpiredTrash]'s kdoc for the actual deletion logic and its
 * crash-safety/concurrent-restore reasoning.
 */
@HiltWorker
class TrashPurgeWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repository: ScanLibraryRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        repository.purgeExpiredTrash()
        return Result.success()
    }
}
