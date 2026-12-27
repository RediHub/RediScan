package com.redisense.rediscan.app

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.StrictMode
import android.os.SystemClock
import androidx.hilt.work.HiltWorkerFactory
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.redisense.rediscan.core.data.ActiveProviderStore
import com.redisense.rediscan.core.data.ImportCheckpointDao
import com.redisense.rediscan.core.data.OpLogDao
import com.redisense.rediscan.core.data.ImportWorker
import com.redisense.rediscan.core.data.OcrBackfillWorker
import com.redisense.rediscan.core.data.OcrProgressObserver
import com.redisense.rediscan.core.data.BlobFetcher
import com.redisense.rediscan.core.data.ImageImportTracker
import com.redisense.rediscan.core.data.ProgressNotifications
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.SyncRunner
import com.redisense.rediscan.core.data.SyncTrigger
import com.redisense.rediscan.core.data.TrashPurgeWorker
import com.redisense.rediscan.core.data.decodeImportCheckpoint
import com.redisense.rediscan.core.data.hasIncompleteImport
import com.redisense.rediscan.core.storage.DeviceIdRepository
import com.redisense.rediscan.sync.gdrive.DriveWarmup
import com.redisense.rediscan.sync.webdav.NextcloudWarmup
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import dagger.hilt.android.HiltAndroidApp
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@HiltAndroidApp
class RediScanApp : Application(), Configuration.Provider {
    @Inject lateinit var deviceIdRepository: DeviceIdRepository
    @Inject lateinit var syncTrigger: SyncTrigger
    @Inject lateinit var syncRunner: SyncRunner
    @Inject lateinit var hiltWorkerFactory: HiltWorkerFactory
    @Inject lateinit var activeProviderStore: ActiveProviderStore
    @Inject lateinit var importCheckpointDao: ImportCheckpointDao
    @Inject lateinit var opLogDao: OpLogDao
    @Inject lateinit var blobFetcher: BlobFetcher
    @Inject lateinit var scanLibraryRepository: ScanLibraryRepository
    @Inject lateinit var imageImportTracker: ImageImportTracker
    @Inject lateinit var appUpdateManager: AppUpdateManager

    // Field injection alone constructs this (runs its init{} block) — no explicit touch needed,
    // same reasoning as every other Application-scoped singleton wired here.
    @Inject lateinit var ocrProgressObserver: OcrProgressObserver

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(hiltWorkerFactory).build()

    override fun onCreate() {
        super.onCreate()

        // pdfbox-android's required one-time resource init (copies font
        // resources) — disk I/O, same background-thread treatment as above.
        Thread { PDFBoxResourceLoader.init(applicationContext) }.start()

        ProgressNotifications.ensureChannel(this)

        // Pre-warm the SharedPreferences-backed device id off Main — it's now resolved as
        // part of Hilt's HlcClock/ScanLibraryRepository singleton chain, which construction
        // order can reach from a Main-thread coroutine before this app ever explicitly needs it.
        Thread { deviceIdRepository.deviceId }.start()

        // Same reasoning, new this batch: ActiveProviderStore.prefs is also resolved as part
        // of SyncViewModel's Main-thread constructor field init (activeProviderStore.activeProviderId()).
        Thread { activeProviderStore.activeProviderId() }.start()

        // Pre-warm OkHttp's Platform/SSLContext init (~1s one-time cost) off Main — otherwise
        // it fires on Main the moment SyncViewModel first constructs (Hilt ViewModel
        // factory runs on Main). See rediscan_okhttp_strictmode memory for the full trace.
        DriveWarmup.prewarm(applicationContext)
        // Same reasoning for Nextcloud's Tink AEAD SharedPreferences first-touch — the unused
        // provider's warmup only costs one harmless background-thread init either way (§1).
        NextcloudWarmup.prewarm(applicationContext)

        // SPEC.md §7 sync triggers — only schedule periodic polling when a provider is connected.
        CoroutineScope(Dispatchers.IO).launch {
            if (activeProviderStore.activeProviderId() != null) {
                syncTrigger.ensurePeriodicScheduled()
            }
        }

        // SPEC.md §9 backfill — KEEP (not APPEND_OR_REPLACE): only needs to run once per
        // install, and pagesMissingOcr() is naturally idempotent, so every later launch's
        // enqueue is just a no-op against the already-completed/in-flight unique work.
        WorkManager.getInstance(this).enqueueUniqueWork(
            "ocr_backfill",
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<OcrBackfillWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .build(),
        )

        // Safety net for the ONE OcrBackfillWorker run above — a page whose OCR attempt
        // times out or fails (PageOcrQueue.processOne, best-effort, no retry of its own) has
        // no other trigger to ever pick it back up: fresh captures/imports/synced pages are
        // enqueued once, directly, by their own call site, not through this backfill sweep.
        // enqueueOcrBackfill() re-queuing every page still missing OCR is safe to repeat
        // (idempotent, cheap query) — periodic here is what actually makes that retry happen.
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "ocr_backfill_periodic",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<OcrBackfillWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .build(),
        )

        // Defer self-heal sweeps so cold start doesn't contend with Library UI / camera I/O.
        val startupIoScope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        startupIoScope.launch {
            delay(8_000L)
            blobFetcher.reindexMissingOcrText()
            scanLibraryRepository.cleanupOrphanedFiles()
            scanLibraryRepository.cleanupOrphanedFolders()
        }

        // Force-stop (or an aggressive OEM killer) can wipe WorkManager's own scheduled job for an
        // in-flight import without WorkManager's own recovery reliably catching it on every OEM —
        // checking our own checkpoint (durable, app-owned) on every launch is a stronger guarantee.
        // KEEP, not APPEND_OR_REPLACE: WorkManager's own auto-init (its ContentProvider, which runs
        // before this Application.onCreate body even starts) has typically already rescheduled an
        // interrupted job by the time this line runs — APPEND_OR_REPLACE would then CHAIN a second,
        // redundant continuation behind the already-running one (real bug hit on-device: the
        // chained request sits ENQUEUED with no progress data of its own, and observeAny() could
        // pick it over the real running one, showing a permanently-stuck indeterminate bar even
        // while the actual import kept working fine underneath). KEEP is a true no-op against an
        // already-live worker; it only starts one when nothing is currently scheduled at all.
        CoroutineScope(Dispatchers.IO).launch {
            val checkpoint = importCheckpointDao.getById(ImportWorker.WORK_NAME)
            if (checkpoint != null && hasIncompleteImport(decodeImportCheckpoint(checkpoint.stateJson))) {
                WorkManager.getInstance(this@RediScanApp).enqueueUniqueWork(
                    ImportWorker.WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<ImportWorker>().build(),
                )
            } else {
                ProgressNotifications.cancel(this@RediScanApp, ProgressNotifications.IMPORT_NOTIFICATION_ID)
                ProgressNotifications.cancelImportPreparing(this@RediScanApp)
            }
        }

        // SPEC.md §8.3 — daily purge of Trash items past their TRASH_RETENTION_MILLIS window. UPDATE, not
        // KEEP: same reasoning as syncTrigger.ensurePeriodicScheduled — a future rename/move of
        // this worker class must replace the persisted spec, not leave a permanently-failing zombie.
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "trash_purge",
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<TrashPurgeWorker>(1, TimeUnit.DAYS).build(),
        )

        // Periodic self-update check (release builds only; Wi-Fi or mobile data, battery not low).
        if (!BuildConfig.DEBUG) {
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                AppUpdateWorker.WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<AppUpdateWorker>(3, TimeUnit.HOURS)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .setRequiresBatteryNotLow(true)
                            .build(),
                    )
                    .build(),
            )
        }

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            private var pollJob: Job? = null

            // onStart/onStop fire on every background<->foreground cycle, not once —
            // the loop's Job must be tracked and cancelled per-cycle, not fire-and-forget.
            override fun onStart(owner: LifecycleOwner) {
                imageImportTracker.appInForeground = true
                appUpdateManager.onAppForegrounded()
                syncTrigger.requestExpedited() // app opened/resumed -> immediate sync
                pollJob = CoroutineScope(Dispatchers.IO).launch {
                    while (isActive) {
                        delay(30_000)
                        val recentlyFinished = syncRunner.lastSyncFinishedAtElapsedMs > 0L &&
                            (SystemClock.elapsedRealtime() - syncRunner.lastSyncFinishedAtElapsedMs) < 30_000L
                        if (!syncRunner.isRunning && !recentlyFinished) {
                            runCatching { syncRunner.runOnce(isManual = false) }
                        }
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                imageImportTracker.appInForeground = false
                appUpdateManager.onAppBackgrounded()
                pollJob?.cancel()
                pollJob = null
            }
        })

        getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (imageImportTracker.appInForeground) {
                        syncTrigger.requestExpedited()
                    } else {
                        startupIoScope.launch {
                            if (opLogDao.getUnsynced().isNotEmpty()) syncTrigger.requestExpedited()
                        }
                    }
                }
            })

        if (BuildConfig.DEBUG) {
            // SPEC.md §4/§6: DB and decode/warp I/O must never touch main —
            // StrictMode is how a violation gets caught instead of shipped.
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build(),
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder().detectAll().penaltyLog().build(),
            )
        }
    }
}
