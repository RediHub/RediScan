package com.redisense.rediscan.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import com.redisense.rediscan.core.data.AppUpdatePort
import com.redisense.rediscan.core.data.AppUpdateStatus
import com.redisense.rediscan.core.data.AppUpdateUiState
import com.redisense.rediscan.core.data.ImageImportBannerSnapshot
import com.redisense.rediscan.core.data.ImageImportTracker
import com.redisense.rediscan.core.data.ImportCheckpointDao
import com.redisense.rediscan.core.data.ImportWorker
import com.redisense.rediscan.core.data.PageOcrQueue
import com.redisense.rediscan.core.data.PageProcessingTracker
import com.redisense.rediscan.core.data.ProgressNotifications
import com.redisense.rediscan.core.data.SyncRunner
import com.redisense.rediscan.core.data.decodeImportCheckpoint
import com.redisense.rediscan.core.data.hasIncompleteImport
import com.redisense.rediscan.feature.capture.CameraController
import dagger.hilt.android.qualifiers.ApplicationContext
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Singleton
class AppUpdateManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val imageImportTracker: ImageImportTracker,
    private val cameraController: CameraController,
    private val syncRunner: SyncRunner,
    private val importCheckpointDao: ImportCheckpointDao,
    private val pageProcessingTracker: PageProcessingTracker,
    private val pageOcrQueue: PageOcrQueue,
) : AppUpdatePort {

    enum class CommitOutcome {
        COMMITTED_OR_NO_WORK,
        DEFERRED_BUSY,
    }

    companion object {
        private const val TAG = "AppUpdateManager"
        private const val IMMEDIATE_CHECK_WORK_NAME = "app_update_check_now"
        internal const val PREFS_NAME = "app_update"
        internal const val KEY_STAGED_SESSION_ID = "staged_session_id"
        internal const val KEY_STAGED_VERSION_CODE = "staged_version_code"
        internal const val KEY_STAGED_VERSION_NAME = "staged_version_name"
        internal const val KEY_LAST_CHECKED_AT_MS = "last_checked_at_ms"
        private const val KEY_MANUAL_INSTALL_AT_MS = "manual_install_at_ms"
        private const val MANUAL_INSTALL_REOPEN_WINDOW_MS = 2L * 60 * 1000L
        private const val KEY_LAST_COMMIT_ATTEMPT_ELAPSED = "last_commit_attempt_elapsed"
        private const val BACKGROUND_COMMIT_DELAY_MS = 35_000L
        private const val LAUNCH_CHECK_THROTTLE_MS = 15L * 60 * 1000L
        private const val MAX_REDIRECTS = 5
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 60_000
        private const val MAX_MANIFEST_BYTES = 64 * 1024
        private const val MAX_APK_BYTES = 250L * 1024L * 1024L
        internal const val UPDATES_CACHE_SUBDIR = "updates"

        internal fun cleanupUpdateCacheFiles(context: Context) {
            val dir = File(context.cacheDir, UPDATES_CACHE_SUBDIR)
            if (!dir.isDirectory) return
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".apk")) {
                    runCatching { file.delete() }
                }
            }
        }

        internal fun consumeRecentManualInstall(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val ts = prefs.getLong(KEY_MANUAL_INSTALL_AT_MS, 0L)
            prefs.edit().remove(KEY_MANUAL_INSTALL_AT_MS).apply()
            return ts > 0L && (System.currentTimeMillis() - ts) in 0L..MANUAL_INSTALL_REOPEN_WINDOW_MS
        }

        internal fun clearPersistedStagedState(context: Context) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .remove(KEY_STAGED_SESSION_ID)
                .remove(KEY_STAGED_VERSION_CODE)
                .remove(KEY_STAGED_VERSION_NAME)
                .remove(KEY_MANUAL_INSTALL_AT_MS)
                .apply()
        }
    }

    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    @Volatile private var backgroundedAtElapsedMs: Long = 0L
    @Volatile private var wasEverForegrounded: Boolean = false
    private var delayedCommitJob: Job? = null

    private val _state = MutableStateFlow(buildInitialState())
    override val state: StateFlow<AppUpdateUiState> = _state.asStateFlow()

    val isAppInForeground: Boolean
        get() = imageImportTracker.appInForeground

    private fun buildInitialState(): AppUpdateUiState {
        val allowed = canRequestPackageInstalls()
        val stagedName = prefs.getString(KEY_STAGED_VERSION_NAME, null)
        val stagedCode = prefs.getLong(KEY_STAGED_VERSION_CODE, -1L)
        val currentCode = currentVersionCode()
        val lastChecked = prefs.getLong(KEY_LAST_CHECKED_AT_MS, 0L).takeIf { it > 0L }
        val status = if (stagedName != null && stagedCode > currentCode) {
            AppUpdateStatus.ReadyToInstall(stagedName)
        } else {
            AppUpdateStatus.Idle
        }
        return AppUpdateUiState(
            status = status,
            unknownSourcesAllowed = allowed,
            canInstallSilently = allowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ownsInstall(),
            lastCheckedAtMs = lastChecked,
        )
    }

    override fun refreshPermissionState() {
        val allowed = canRequestPackageInstalls()
        _state.update {
            it.copy(
                unknownSourcesAllowed = allowed,
                canInstallSilently = allowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ownsInstall(),
            )
        }
    }

    override fun checkNow(manual: Boolean) {
        scope.launch { checkAndStage(manual = manual) }
    }

    override fun installStagedNow() {
        scope.launch { tryCommitIfIdle(forceImmediate = true) }
    }

    fun onAppForegrounded() {
        wasEverForegrounded = true
        delayedCommitJob?.cancel()
        delayedCommitJob = null
        backgroundedAtElapsedMs = 0L
        runCatching { WorkManager.getInstance(context).cancelUniqueWork(AppUpdateCommitWorker.WORK_NAME) }
        ProgressNotifications.cancelAppUpdated(context)
        refreshPermissionState()
        // If we just came back after a successful install of a newer version, clean up stale state.
        val stagedCode = prefs.getLong(KEY_STAGED_VERSION_CODE, -1L)
        if (stagedCode > 0L && stagedCode <= currentVersionCode()) {
            clearStagedState(abandonSession = true)
            cleanupUpdateCacheFiles(context)
            ProgressNotifications.cancelAppUpdate(context)
            _state.update { it.copy(status = AppUpdateStatus.UpToDate) }
        } else if (_state.value.status is AppUpdateStatus.Installing) {
            val stagedSessionId = prefs.getInt(KEY_STAGED_SESSION_ID, -1)
            val stagedName = prefs.getString(KEY_STAGED_VERSION_NAME, null)
            if (stagedSessionId < 0 || stagedName.isNullOrBlank() || !hasActiveSession(stagedSessionId)) {
                clearStagedState(abandonSession = false)
                _state.update { it.copy(status = AppUpdateStatus.Idle) }
            } else {
                // If the OS had silently installed this session, the old process would already have been replaced.
                _state.update { it.copy(status = AppUpdateStatus.ReadyToInstall(stagedName)) }
            }
        }
        val lastChecked = prefs.getLong(KEY_LAST_CHECKED_AT_MS, 0L)
        val status = _state.value.status
        val inFlight = status is AppUpdateStatus.Checking ||
            status is AppUpdateStatus.Downloading ||
            status is AppUpdateStatus.Installing
        if (!BuildConfig.DEBUG && !inFlight && System.currentTimeMillis() - lastChecked >= LAUNCH_CHECK_THROTTLE_MS) {
            runCatching {
                val request = OneTimeWorkRequestBuilder<AppUpdateWorker>()
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build(),
                    )
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(
                    IMMEDIATE_CHECK_WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    request,
                )
            }
        }
    }

    fun onAppBackgrounded() {
        backgroundedAtElapsedMs = SystemClock.elapsedRealtime()
        scheduleBackgroundCommitIfNeeded()
    }

    private fun scheduleBackgroundCommitIfNeeded() {
        delayedCommitJob?.cancel()
        val stagedSessionId = prefs.getInt(KEY_STAGED_SESSION_ID, -1)
        if (stagedSessionId < 0 || imageImportTracker.appInForeground) return
        val elapsedBg = if (backgroundedAtElapsedMs > 0L) {
            (SystemClock.elapsedRealtime() - backgroundedAtElapsedMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val remainingDelayMs = (BACKGROUND_COMMIT_DELAY_MS - elapsedBg).coerceAtLeast(1_000L)
        // Swipe-proof background wake: WorkManager fires even if the user swipes RediScan from Recents.
        runCatching {
            val request = OneTimeWorkRequestBuilder<AppUpdateCommitWorker>()
                .setInitialDelay(remainingDelayMs, TimeUnit.MILLISECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                AppUpdateCommitWorker.WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
        delayedCommitJob = scope.launch {
            delay(remainingDelayMs)
            tryCommitIfIdle(forceImmediate = false)
        }
    }

    suspend fun checkAndStage(manual: Boolean): Boolean = mutex.withLock {
        if (!manual && BuildConfig.DEBUG) {
            return@withLock false
        }
        withContext(Dispatchers.IO) {
            refreshPermissionState()
            _state.update { it.copy(status = AppUpdateStatus.Checking) }

            val nowMs = System.currentTimeMillis()
            val manifestBody = try {
                fetchManifestText(UPDATE_MANIFEST_URL)
            } catch (e: Exception) {
                Log.w(TAG, "Manifest fetch failed", e)
                _state.update {
                    it.copy(
                        status = AppUpdateStatus.Error("Update check failed: ${e.message ?: "network error"}"),
                        lastCheckedAtMs = nowMs,
                    )
                }
                prefs.edit().putLong(KEY_LAST_CHECKED_AT_MS, nowMs).apply()
                return@withContext false
            }

            prefs.edit().putLong(KEY_LAST_CHECKED_AT_MS, nowMs).apply()
            val currentCode = currentVersionCode()
            val validation = parseAndValidateManifest(
                rawJson = manifestBody,
                currentVersionCode = currentCode,
                sdkInt = Build.VERSION.SDK_INT,
            )

            val manifest = when (validation) {
                is ManifestValidationResult.UpToDate -> {
                    clearStagedState(abandonSession = true)
                    cleanupUpdateCacheFiles(context)
                    ProgressNotifications.cancelAppUpdate(context)
                    _state.update { it.copy(status = AppUpdateStatus.UpToDate, lastCheckedAtMs = nowMs) }
                    return@withContext true
                }
                is ManifestValidationResult.Rejected -> {
                    Log.w(TAG, "Manifest rejected: ${validation.reason}")
                    _state.update { it.copy(status = AppUpdateStatus.Error(validation.reason), lastCheckedAtMs = nowMs) }
                    return@withContext false
                }
                is ManifestValidationResult.UpdateAvailable -> validation.manifest
            }

            val existingSessionId = prefs.getInt(KEY_STAGED_SESSION_ID, -1)
            val existingVersionCode = prefs.getLong(KEY_STAGED_VERSION_CODE, -1L)
            if (existingSessionId >= 0 && existingVersionCode == manifest.versionCode.toLong() && hasActiveSession(existingSessionId)) {
                _state.update {
                    it.copy(status = AppUpdateStatus.ReadyToInstall(manifest.versionName), lastCheckedAtMs = nowMs)
                }
                if (!manual) {
                    tryCommitIfIdleLocked(forceImmediate = false)
                }
                return@withContext true
            }

            _state.update {
                it.copy(status = AppUpdateStatus.Downloading(manifest.versionName, null), lastCheckedAtMs = nowMs)
            }
            ProgressNotifications.notifyAppUpdateDownloading(context, manifest.versionName, null)

            val updatesDir = File(context.cacheDir, UPDATES_CACHE_SUBDIR).apply { mkdirs() }
            val apkFile = File(updatesDir, "rediscan-${manifest.versionCode}.apk")
            try {
                val actualSha256 = downloadApkWithSha256(manifest.apkUrl, apkFile) { progress ->
                    _state.update {
                        it.copy(status = AppUpdateStatus.Downloading(manifest.versionName, progress), lastCheckedAtMs = nowMs)
                    }
                    ProgressNotifications.notifyAppUpdateDownloading(context, manifest.versionName, progress)
                }
                if (!isSha256Match(actualSha256, manifest.sha256)) {
                    apkFile.delete()
                    error("SHA-256 mismatch (expected ${manifest.sha256.take(12)}…, got ${actualSha256.take(12)}…)")
                }
                verifyArchiveMatchesInstalledApp(apkFile, currentCode)
                _state.update {
                    it.copy(status = AppUpdateStatus.Downloading(manifest.versionName, 1f), lastCheckedAtMs = nowMs)
                }
                ProgressNotifications.notifyAppUpdateDownloading(context, manifest.versionName, 1f)
                val sessionId = stageIntoPackageInstaller(apkFile)

                // Clean up older staged session + raw APK once written into PackageInstaller.
                if (existingSessionId >= 0 && existingSessionId != sessionId) {
                    abandonSessionSafely(existingSessionId)
                }
                apkFile.delete()
                cleanupUpdateCacheFiles(context)

                prefs.edit()
                    .putInt(KEY_STAGED_SESSION_ID, sessionId)
                    .putLong(KEY_STAGED_VERSION_CODE, manifest.versionCode.toLong())
                    .putString(KEY_STAGED_VERSION_NAME, manifest.versionName)
                    .apply()

                _state.update {
                    it.copy(status = AppUpdateStatus.ReadyToInstall(manifest.versionName), lastCheckedAtMs = nowMs)
                }
                Log.i(TAG, "Staged update ${manifest.versionName} (code=${manifest.versionCode}, session=$sessionId)")
                if (!imageImportTracker.appInForeground) {
                    scheduleBackgroundCommitIfNeeded()
                }
                if (!manual) {
                    tryCommitIfIdleLocked(forceImmediate = false)
                }
                true
            } catch (e: Exception) {
                apkFile.delete()
                Log.w(TAG, "Failed to download/verify/stage update ${manifest.versionName}", e)
                _state.update {
                    it.copy(
                        status = AppUpdateStatus.Error("Update failed: ${e.message ?: "unknown error"}"),
                        lastCheckedAtMs = nowMs,
                    )
                }
                false
            } finally {
                ProgressNotifications.cancelAppUpdateDownloading(context)
            }
        }
    }

    suspend fun tryCommitIfIdle(forceImmediate: Boolean = false): CommitOutcome = mutex.withLock {
        withContext(Dispatchers.IO) {
            tryCommitIfIdleLocked(forceImmediate)
        }
    }

    private suspend fun tryCommitIfIdleLocked(forceImmediate: Boolean): CommitOutcome {
        if (_state.value.status is AppUpdateStatus.Installing) return CommitOutcome.COMMITTED_OR_NO_WORK
        val sessionId = prefs.getInt(KEY_STAGED_SESSION_ID, -1)
        val versionCode = prefs.getLong(KEY_STAGED_VERSION_CODE, -1L)
        val versionName = prefs.getString(KEY_STAGED_VERSION_NAME, null)
        if (sessionId < 0 || versionName.isNullOrBlank()) return CommitOutcome.COMMITTED_OR_NO_WORK

        if (versionCode <= currentVersionCode() || !hasActiveSession(sessionId)) {
            clearStagedState(abandonSession = false)
            cleanupUpdateCacheFiles(context)
            ProgressNotifications.cancelAppUpdate(context)
            _state.update { it.copy(status = AppUpdateStatus.UpToDate) }
            return CommitOutcome.COMMITTED_OR_NO_WORK
        }

        val allowed = canRequestPackageInstalls()
        refreshPermissionState()
        if (!allowed) {
            Log.i(TAG, "Staged update $versionName waiting for unknown-app install permission")
            ProgressNotifications.notifyAppUpdatePermissionNeeded(context, versionName)
            _state.update { it.copy(status = AppUpdateStatus.ReadyToInstall(versionName)) }
            return CommitOutcome.COMMITTED_OR_NO_WORK
        }

        if (!forceImmediate) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !ownsInstall()) {
                Log.i(TAG, "Skipping background commit for $versionName; silent update unavailable (manual install required)")
                _state.update { it.copy(status = AppUpdateStatus.ReadyToInstall(versionName)) }
                return CommitOutcome.COMMITTED_OR_NO_WORK
            }
            val nowElapsed = SystemClock.elapsedRealtime()
            val bgDuration = if (!imageImportTracker.appInForeground) {
                if (!wasEverForegrounded) {
                    MIN_BACKGROUND_IDLE_MS
                } else if (backgroundedAtElapsedMs > 0L) {
                    (nowElapsed - backgroundedAtElapsedMs).coerceAtLeast(0L)
                } else {
                    0L
                }
            } else {
                0L
            }
            val lastCommit = prefs.getLong(KEY_LAST_COMMIT_ATTEMPT_ELAPSED, 0L)
            val msSinceLast = if (lastCommit > 0L && nowElapsed >= lastCommit) nowElapsed - lastCommit else null
            val importIncomplete = runCatching {
                val cp = importCheckpointDao.getById(ImportWorker.WORK_NAME)
                cp != null && hasIncompleteImport(decodeImportCheckpoint(cp.stateJson))
            }.getOrDefault(true)
            val snapshot = UpdateIdleSnapshot(
                appInForeground = imageImportTracker.appInForeground,
                backgroundedDurationMs = bgDuration,
                cameraActive = cameraController.isActiveForUpdate(),
                syncRunning = syncRunner.isRunning,
                importIncomplete = importIncomplete,
                pageProcessingActive = pageProcessingTracker.batchProgress.value != null,
                imageImportPreparing = imageImportTracker.state.value is ImageImportBannerSnapshot.Preparing,
                ocrActive = pageOcrQueue.isActive,
                msSinceLastCommitAttempt = msSinceLast,
            )
            if (!canCommitSilently(snapshot)) {
                Log.d(TAG, "Deferring update $versionName commit; app not idle: $snapshot")
                return CommitOutcome.DEFERRED_BUSY
            }
        }

        if (forceImmediate) {
            prefs.edit().putLong(KEY_MANUAL_INSTALL_AT_MS, System.currentTimeMillis()).commit()
        } else {
            prefs.edit().remove(KEY_MANUAL_INSTALL_AT_MS).commit()
        }
        _state.update { it.copy(status = AppUpdateStatus.Installing(versionName)) }
        commitSession(sessionId, versionName)
        return CommitOutcome.COMMITTED_OR_NO_WORK
    }

    fun onPendingUserAction(versionName: String) {
        _state.update { it.copy(status = AppUpdateStatus.ReadyToInstall(versionName)) }
    }

    private fun commitSession(sessionId: Int, versionName: String) {
        val installer = context.packageManager.packageInstaller
        val statusIntent = Intent(context, UpdateStatusReceiver::class.java).apply {
            setPackage(context.packageName)
            putExtra(UpdateStatusReceiver.EXTRA_VERSION_NAME, versionName)
            putExtra(UpdateStatusReceiver.EXTRA_SESSION_ID, sessionId)
        }
        // API 35+ requires FLAG_MUTABLE for PackageInstaller.Session.commit() callbacks.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            sessionId,
            statusIntent,
            flags,
        )
        prefs.edit().putLong(KEY_LAST_COMMIT_ATTEMPT_ELAPSED, SystemClock.elapsedRealtime()).apply()
        try {
            installer.openSession(sessionId).use { session ->
                Log.i(TAG, "Committing update session=$sessionId ($versionName)")
                session.commit(pendingIntent.intentSender)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to commit update session=$sessionId", e)
            clearStagedState(abandonSession = true)
            _state.update { it.copy(status = AppUpdateStatus.Error("Install failed: ${e.message ?: "session error"}")) }
        }
    }

    fun onInstallSuccess() {
        clearStagedState(abandonSession = false)
        cleanupUpdateCacheFiles(context)
        ProgressNotifications.cancelAppUpdate(context)
        _state.update { it.copy(status = AppUpdateStatus.UpToDate) }
    }

    fun onInstallFailure(sessionId: Int, status: Int, message: String?) {
        Log.w(TAG, "Update install failed: session=$sessionId status=$status message=$message")
        if (sessionId >= 0) abandonSessionSafely(sessionId)
        clearStagedState(abandonSession = false)
        cleanupUpdateCacheFiles(context)
        ProgressNotifications.cancelAppUpdate(context)
        _state.update {
            it.copy(status = AppUpdateStatus.Error(message?.takeIf { m -> m.isNotBlank() } ?: "Update failed (code $status)"))
        }
    }

    private fun stageIntoPackageInstaller(apkFile: File): Int {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apkFile.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("rediscan.apk", 0L, apkFile.length()).use { out ->
                    FileInputStream(apkFile).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                    session.fsync(out)
                }
            }
            return sessionId
        } catch (e: Exception) {
            abandonSessionSafely(sessionId)
            throw e
        }
    }

    private fun verifyArchiveMatchesInstalledApp(apkFile: File, currentCode: Long) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archiveInfo = pm.getPackageArchiveInfo(apkFile.path, flags)
            ?: error("Downloaded APK could not be parsed")
        if (archiveInfo.packageName != context.packageName) {
            error("Package name mismatch: ${archiveInfo.packageName}")
        }
        val archiveVersionCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        if (archiveVersionCode <= currentCode) {
            error("APK versionCode ($archiveVersionCode) is not newer than installed ($currentCode)")
        }
        val installedInfo = pm.getPackageInfo(context.packageName, flags)
        val installedDigests = signingCertSha256Set(installedInfo)
        val archiveDigests = signingCertSha256Set(archiveInfo)
        if (installedDigests.isEmpty() || archiveDigests.isEmpty() || installedDigests != archiveDigests) {
            error("APK signing certificate does not match installed app")
        }
    }

    private fun signingCertSha256Set(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners else signingInfo.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        } ?: return emptySet()
        return signatures.map { sig ->
            MessageDigest.getInstance("SHA-256")
                .digest(sig.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun openHttpsFollowingRedirects(initialUrl: String): HttpsURLConnection {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) {
            check(isHttpsUrl(currentUrl)) { "Refusing non-HTTPS URL: $currentUrl" }
            val conn = (URL(currentUrl).openConnection() as? HttpsURLConnection)
                ?: error("Expected HTTPS connection for $currentUrl")
            conn.instanceFollowRedirects = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("Accept", "*/*")
            conn.setRequestProperty("User-Agent", "RediScan/${BuildConfig.VERSION_NAME}")
            val code = conn.responseCode
            if (code in listOf(
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_SEE_OTHER,
                    307,
                    308,
                )
            ) {
                val location = conn.getHeaderField("Location")
                    ?: error("Redirect HTTP $code missing Location header")
                val nextUrl = URL(URL(currentUrl), location).toString()
                conn.disconnect()
                check(isHttpsUrl(nextUrl)) { "Refusing redirect to non-HTTPS URL: $nextUrl" }
                currentUrl = nextUrl
                return@repeat
            }
            if (code !in 200..299) {
                conn.disconnect()
                error("HTTP $code from $currentUrl")
            }
            return conn
        }
        error("Too many redirects fetching $initialUrl")
    }

    private fun fetchManifestText(url: String): String {
        val conn = openHttpsFollowingRedirects(url)
        return try {
            val out = java.io.ByteArrayOutputStream()
            BufferedInputStream(conn.inputStream).use { input ->
                val buf = ByteArray(8 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    if (out.size() + read > MAX_MANIFEST_BYTES) {
                        error("Manifest exceeds $MAX_MANIFEST_BYTES bytes")
                    }
                    out.write(buf, 0, read)
                }
            }
            out.toString(Charsets.UTF_8.name())
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadApkWithSha256(
        url: String,
        destFile: File,
        onProgress: (Float?) -> Unit,
    ): String {
        val conn = openHttpsFollowingRedirects(url)
        return try {
            val contentLength = conn.contentLengthLong
            onProgress(if (contentLength > 0L) 0f else null)
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var lastEmitElapsedMs = SystemClock.elapsedRealtime()
            var lastEmittedProgress = 0f
            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(destFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_APK_BYTES) error("APK exceeds $MAX_APK_BYTES bytes")
                        digest.update(buf, 0, read)
                        output.write(buf, 0, read)
                        if (contentLength > 0L) {
                            val fraction = ((total.toDouble() / contentLength.toDouble()).toFloat() * 0.95f)
                                .coerceIn(0f, 0.95f)
                            val nowElapsed = SystemClock.elapsedRealtime()
                            if (nowElapsed - lastEmitElapsedMs >= 80L || fraction - lastEmittedProgress >= 0.01f) {
                                lastEmitElapsedMs = nowElapsed
                                lastEmittedProgress = fraction
                                onProgress(fraction)
                            }
                        }
                    }
                }
            }
            if (contentLength > 0L) onProgress(0.95f)
            digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            conn.disconnect()
        }
    }

    private fun canRequestPackageInstalls(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
        } else {
            true
        }

    private fun ownsInstall(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName == context.packageName
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getInstallerPackageName(context.packageName) == context.packageName
        }
    }.getOrDefault(false)

    private fun currentVersionCode(): Long =
        PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))

    private fun hasActiveSession(sessionId: Int): Boolean =
        runCatching { context.packageManager.packageInstaller.getSessionInfo(sessionId) != null }.getOrDefault(false)

    private fun abandonSessionSafely(sessionId: Int) {
        runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
    }

    private fun clearStagedState(abandonSession: Boolean) {
        if (abandonSession) {
            val oldId = prefs.getInt(KEY_STAGED_SESSION_ID, -1)
            if (oldId >= 0) abandonSessionSafely(oldId)
        }
        clearPersistedStagedState(context)
    }
}
