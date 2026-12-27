package com.redisense.rediscan.app

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class AppUpdateWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val appUpdateManager: AppUpdateManager,
) : CoroutineWorker(appContext, params) {

    companion object {
        const val WORK_NAME = "app_update_check"
    }

    override suspend fun doWork(): Result {
        val ok = appUpdateManager.checkAndStage(manual = false)
        return if (ok) Result.success() else Result.retry()
    }
}
