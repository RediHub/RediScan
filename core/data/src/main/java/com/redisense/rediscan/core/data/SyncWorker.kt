package com.redisense.rediscan.core.data

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.redisense.rediscan.core.sync.SyncError
import com.redisense.rediscan.core.sync.SyncErrorAction
import com.redisense.rediscan.core.sync.action
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Constructed by [HiltWorkerFactory][androidx.hilt.work.HiltWorkerFactory]
 * — requires `RediScanApp` to implement `Configuration.Provider` AND the
 * manifest to suppress WorkManager's default (non-Hilt) auto-init, or this
 * crashes at execution time with a worker-instantiation failure the first
 * time any trigger fires. Every actual sync logic lives in [SyncRunner]
 * (shared `@Singleton`, mutex-guarded) — this class is purely the
 * WorkManager entry point.
 */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted params: WorkerParameters,
    private val syncRunner: SyncRunner,
) : CoroutineWorker(context, params) {
    /**
     * Confirmed root cause of "manual/pull-to-refresh sync silently never runs" (logcat: `Work
     * ... failed because it threw an exception/error` / `IllegalStateException: Not implemented`
     * at `CoroutineWorker.getForegroundInfo`): [WorkManagerSyncTrigger.requestExpedited] marks
     * its request `setExpedited(...)`, and WorkManager calls this for ANY expedited work — even
     * with `RUN_AS_NON_EXPEDITED_WORK_REQUEST` as the quota fallback — before falling back,
     * unconditionally requiring an override. Without one, the whole run fails before `doWork()`
     * ever starts: no pull, no push, no thumb/blob fetch — which is why synced content only
     * appeared via whatever run happened to be the (unexpedited) periodic trigger instead.
     */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        ProgressNotifications.ensureChannel(context)
        val notification = androidx.core.app.NotificationCompat.Builder(context, ProgressNotifications.CHANNEL_ID)
            .setContentTitle("Syncing")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(ProgressNotifications.SYNC_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(ProgressNotifications.SYNC_NOTIFICATION_ID, notification)
        }
    }

    override suspend fun doWork(): Result = try {
        syncRunner.runOnce()
        Result.success()
    } catch (e: SyncError) {
        Log.w("SyncWorker", "runOnce failed: ${e.message}", e)
        when (e.action) {
            SyncErrorAction.BACKOFF_RETRY, SyncErrorAction.REFETCH_RETRY,
            SyncErrorAction.RESET_CURSOR, SyncErrorAction.INVALIDATE_CACHE -> Result.retry()
            SyncErrorAction.STOP_AND_NOTIFY -> Result.failure()
        }
    } catch (e: Exception) {
        // network hiccups, etc — unknown failure mode, safe default
        Log.w("SyncWorker", "runOnce failed with unexpected exception: ${e.message}", e)
        Result.retry()
    }
}
