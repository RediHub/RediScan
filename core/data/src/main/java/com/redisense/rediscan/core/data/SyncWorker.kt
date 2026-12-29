package com.redisense.rediscan.core.data

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

    private companion object {
        const val TAG = "SyncWorker"
        const val PROMOTE_DELAY_MS = 1_500L
        val ACTIVE_TRANSFER_PHASES = setOf(
            "Uploading",
            "Downloading changes",
            "Downloading thumbnails",
            "Downloading pages",
            "Downloading OCR",
            "Downloading signatures",
            "Setting up this device",
        )
    }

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
    override suspend fun getForegroundInfo(): ForegroundInfo = buildForegroundInfo("Syncing", 0, 0)

    private fun buildForegroundInfo(phase: String, done: Int, total: Int): ForegroundInfo {
        val notification = ProgressNotifications.buildSyncForegroundNotification(context, phase, done, total)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(ProgressNotifications.SYNC_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(ProgressNotifications.SYNC_NOTIFICATION_ID, notification)
        }
    }

    override suspend fun doWork(): Result = coroutineScope {
        val startElapsedMs = SystemClock.elapsedRealtime()
        var promoted = false
        var fgsDenied = false

        suspend fun ensurePromotedOrNotify(p: SyncProgress) {
            if (!promoted && !fgsDenied) {
                try {
                    setForeground(buildForegroundInfo(p.phase, p.done, p.total))
                    promoted = true
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val isStartNotAllowed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        e is ForegroundServiceStartNotAllowedException
                    if (isStartNotAllowed || e is IllegalStateException) {
                        Log.w(TAG, "FGS promotion denied; falling back to progress notification: ${e.message}")
                        fgsDenied = true
                    } else {
                        Log.w(TAG, "FGS promotion failed: ${e.message}")
                        fgsDenied = true
                    }
                }
            }
            ProgressNotifications.notifySyncProgress(context, p.phase, p.done, p.total)
        }

        val progressJob = launch {
            syncRunner.progress.collect { p ->
                if (p == null) return@collect
                val activeTransfer = p.total > 0 && p.phase in ACTIVE_TRANSFER_PHASES
                val elapsedLongEnough = SystemClock.elapsedRealtime() - startElapsedMs > PROMOTE_DELAY_MS
                if (promoted || fgsDenied || activeTransfer || elapsedLongEnough) {
                    ensurePromotedOrNotify(p)
                }
            }
        }
        val timerJob = launch {
            delay(PROMOTE_DELAY_MS)
            val p = syncRunner.progress.value
            if (p != null && !promoted && !fgsDenied) {
                ensurePromotedOrNotify(p)
            }
        }

        try {
            syncRunner.runOnce()
            Result.success()
        } catch (e: SyncError) {
            Log.w(TAG, "runOnce failed: ${e.message}", e)
            when (e.action) {
                SyncErrorAction.BACKOFF_RETRY, SyncErrorAction.REFETCH_RETRY,
                SyncErrorAction.RESET_CURSOR, SyncErrorAction.INVALIDATE_CACHE -> Result.retry()
                SyncErrorAction.STOP_AND_NOTIFY -> Result.failure()
            }
        } catch (e: Exception) {
            // network hiccups, etc — unknown failure mode, safe default
            Log.w(TAG, "runOnce failed with unexpected exception: ${e.message}", e)
            Result.retry()
        } finally {
            timerJob.cancel()
            progressJob.cancel()
            ProgressNotifications.cancel(context, ProgressNotifications.SYNC_NOTIFICATION_ID)
        }
    }
}
