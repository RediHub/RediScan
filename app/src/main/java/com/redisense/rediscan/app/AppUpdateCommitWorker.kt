package com.redisense.rediscan.app

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class AppUpdateCommitWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val appUpdateManager: AppUpdateManager,
) : CoroutineWorker(appContext, params) {

    companion object {
        const val WORK_NAME = "app_update_commit"
    }

    override suspend fun doWork(): Result {
        val outcome = appUpdateManager.tryCommitIfIdle(forceImmediate = false)
        return if (outcome == AppUpdateManager.CommitOutcome.DEFERRED_BUSY) Result.retry() else Result.success()
    }
}
