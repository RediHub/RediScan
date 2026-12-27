package com.redisense.rediscan.core.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Singleton
class WorkManagerSyncTrigger @Inject constructor(
    @ApplicationContext private val context: Context,
    private val activeProviderStore: ActiveProviderStore,
    private val syncRunner: Lazy<SyncRunner>,
) : SyncTrigger {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var debounceJob: Job? = null

    override fun requestExpedited() {
        if (activeProviderStore.activeProviderId() == null) return
        syncRunner.get().markDirty()
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) // avoids needing a foreground notification on API <31
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        // KEEP + SyncRunner.markDirty(): never chains dozens of duplicate SyncWorker runs
        // while still guaranteeing at most one follow-up pass if ops arrived mid-flight.
        WorkManager.getInstance(context).enqueueUniqueWork(SYNC_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    override fun requestExpeditedDebounced(delayMs: Long) {
        if (activeProviderStore.activeProviderId() == null) return
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(delayMs)
            requestExpedited()
        }
    }

    override fun ensurePeriodicScheduled() {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        // UPDATE, not KEEP: KEEP left a real, permanently-failing zombie work item on-device —
        // WorkManager persists enqueued work across app updates, so when Batch 13 moved
        // SyncWorker from sync.gdrive to core.data, the already-enqueued periodic work still
        // pointed at the old (now nonexistent) class and retried-and-failed with
        // ClassNotFoundException every 15 minutes forever. UPDATE replaces the persisted spec
        // (including the worker class) while preserving the schedule, covering this same
        // situation for any future Worker rename/move too, not just this one.
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    private companion object {
        const val SYNC_WORK_NAME = "rediscan-expedited-sync"
        const val PERIODIC_WORK_NAME = "rediscan-periodic-sync"
    }
}
