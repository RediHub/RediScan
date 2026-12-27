package com.redisense.rediscan.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * SPEC.md §9's "on first launch after adding OCR, queue every existing
 * page" — a one-shot enqueue-and-forget, unlike [SyncWorker]'s mutex-
 * guarded multi-trigger-site [SyncRunner]. Naturally idempotent: if the
 * app dies mid-backfill, [ScanLibraryRepository.enqueueOcrBackfill]
 * re-queries `pagesMissingOcr` on the next run and just re-enqueues
 * whatever's still missing — no progress-persistence table needed.
 */
@HiltWorker
class OcrBackfillWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repository: ScanLibraryRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        repository.enqueueOcrBackfill()
        return Result.success()
    }
}
