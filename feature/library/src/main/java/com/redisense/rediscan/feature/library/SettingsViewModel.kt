package com.redisense.rediscan.feature.library

import android.content.Intent
import android.content.IntentSender
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.ActiveProviderStore
import com.redisense.rediscan.core.data.ActiveSyncProviderResolver
import com.redisense.rediscan.core.data.AppUpdatePort
import com.redisense.rediscan.core.data.AppUpdateUiState
import com.redisense.rediscan.core.data.ImportSettingsPrefs
import com.redisense.rediscan.core.data.ImageEncodingPrefs
import com.redisense.rediscan.core.data.ImageEncoder
import com.redisense.rediscan.core.data.CapturePipelinePrefs
import com.redisense.rediscan.core.data.CaptureSettingsPrefs
import com.redisense.rediscan.core.data.CaptureMultiFrameMode
import com.redisense.rediscan.core.data.CameraCompatibilityService
import com.redisense.rediscan.core.storage.StoredImageFormat
import com.redisense.rediscan.core.storage.SafRootRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.redisense.rediscan.core.data.MetaDao
import com.redisense.rediscan.core.data.ProviderSwitchCoordinator
import com.redisense.rediscan.core.data.SyncProgress
import com.redisense.rediscan.core.data.SyncRunner
import com.redisense.rediscan.core.storage.DeviceIdRepository
import com.redisense.rediscan.core.sync.AccountInfo
import com.redisense.rediscan.core.sync.Quota
import com.redisense.rediscan.sync.gdrive.DriveAuthRepository
import com.redisense.rediscan.sync.gdrive.GDRIVE_PROVIDER_ID
import com.redisense.rediscan.sync.webdav.CertTrustRequest
import com.redisense.rediscan.sync.webdav.NEXTCLOUD_PROVIDER_ID
import com.redisense.rediscan.sync.webdav.NextcloudAuthRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

/** [millis] null = indefinite ("until re-enabled") — mapped to the [Long.MAX_VALUE] sentinel when persisted. */
enum class PauseDuration(val label: String, val millis: Long?) {
    THIRTY_MIN("30 minutes", 30 * 60 * 1000L),
    TWO_HOURS("2 hours", 2 * 60 * 60 * 1000L),
    SIX_HOURS("6 hours", 6 * 60 * 60 * 1000L),
    ONE_DAY("1 day", 24 * 60 * 60 * 1000L),
    UNTIL_REENABLED("Until re-enabled", null),
}

/**
 * Own thin re-wiring of the same singletons [SyncViewModel] uses (activeProviderStore,
 * driveAuthRepository, nextcloudAuthRepository, syncRunner, providerSwitchCoordinator) — same
 * pattern as [DevicesViewModel] etc: a separate Hilt VM instance per nav destination, not a
 * shared instance across routes. Also now owns the connect/disconnect/sync-now flow itself
 * (moved out of the Library overflow menu, which is going away entirely) rather than delegating
 * to [SyncViewModel] — [SyncViewModel] is `hiltViewModel()`-scoped to the Library nav entry, and
 * `navigateToTab` tears down non-current-tab entries (see MainActivity's own doc comment on that
 * function), so Library's instance is recreated fresh from `activeProviderStore` every time the
 * user returns there anyway — no state-divergence risk from these being separate instances.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val activeProviderStore: ActiveProviderStore,
    private val activeSyncProviderResolver: ActiveSyncProviderResolver,
    private val driveAuthRepository: DriveAuthRepository,
    private val nextcloudAuthRepository: NextcloudAuthRepository,
    private val syncRunner: SyncRunner,
    private val providerSwitchCoordinator: ProviderSwitchCoordinator,
    private val metaDao: MetaDao,
    private val importSettingsPrefs: ImportSettingsPrefs,
    private val imageEncodingPrefs: ImageEncodingPrefs,
    private val imageEncoder: ImageEncoder,
    private val capturePipelinePrefs: CapturePipelinePrefs,
    private val captureSettingsPrefs: CaptureSettingsPrefs,
    private val cameraCompatibilityService: CameraCompatibilityService,
    private val safRootRepository: SafRootRepository,
    private val appUpdatePort: AppUpdatePort,
    deviceIdRepository: DeviceIdRepository,
) : ViewModel() {
    private val deviceId = deviceIdRepository.deviceId
    private val _imageFormat = MutableStateFlow(imageEncodingPrefs.getFormat())
    val imageFormat = _imageFormat.asStateFlow()
    private val _heicSupported = MutableStateFlow<Boolean?>(null)
    val heicSupported = _heicSupported.asStateFlow()
    val encodingNotice = imageEncoder.notice
    val jpegFreeEnabled = capturePipelinePrefs.jpegFreeEnabled
    val multiFrameMode = capturePipelinePrefs.multiFrameMode
    val reviewAfterEachScan: StateFlow<Boolean> = captureSettingsPrefs.reviewAfterEachScan
    val cameraCompatibility = capturePipelinePrefs.cameraCompatibility
    val compatibilityTestState = cameraCompatibilityService.compatibilityTestState
    private var compatibilityTestJob: Job? = null
    fun runCameraCompatibilityTest() {
        if (compatibilityTestJob?.isActive == true || compatibilityTestState.value.running) return
        compatibilityTestJob = viewModelScope.launch { cameraCompatibilityService.runCompatibilityTest() }
    }
    fun cancelCameraCompatibilityTest() { compatibilityTestJob?.cancel() }
    val lastCapture = capturePipelinePrefs.lastCapture
    val lastProcessing = capturePipelinePrefs.lastProcessing
    val lastOcr = capturePipelinePrefs.lastOcr
    val livePreview = capturePipelinePrefs.livePreview
    val mlBackend = capturePipelinePrefs.mlBackend
    val stillTrace = capturePipelinePrefs.stillTrace
    val cameraStartupEvents = capturePipelinePrefs.cameraStartupEvents
    val heicEncoderDescription: String by lazy { imageEncoder.describeHevcEncoder() }
    fun setJpegFreeEnabled(enabled: Boolean) = capturePipelinePrefs.setJpegFreeEnabled(enabled)
    fun setMultiFrameMode(mode: CaptureMultiFrameMode) = capturePipelinePrefs.setMultiFrameMode(mode)
    fun setReviewAfterEachScan(enabled: Boolean) = captureSettingsPrefs.setReviewAfterEachScan(enabled)
    val storageNotice = safRootRepository.migrationNotice
    val storagePath = safRootRepository.location
    val appUpdateState: StateFlow<AppUpdateUiState> = appUpdatePort.state
    fun checkForUpdates() = appUpdatePort.checkNow(manual = true)
    fun installStagedUpdateNow() = appUpdatePort.installStagedNow()
    fun refreshUpdatePermissionState() = appUpdatePort.refreshPermissionState()
    fun setImageFormat(format: StoredImageFormat) {
        imageEncodingPrefs.setFormat(format)
        _imageFormat.value = format
    }

    val activeProviderId: StateFlow<String?> = activeProviderStore.activeProviderIdFlow

    private val _quota = MutableStateFlow<Quota?>(null)
    val quota: StateFlow<Quota?> = _quota.asStateFlow()

    private val _accountInfo = MutableStateFlow<AccountInfo?>(null)
    val accountInfo: StateFlow<AccountInfo?> = _accountInfo.asStateFlow()

    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    val syncProgress: StateFlow<SyncProgress?> = syncRunner.progress

    /** UI collects and launches `ActivityResultContracts.StartIntentSenderForResult()` — Drive OAuth only. */
    val pendingConsent: SharedFlow<IntentSender> = driveAuthRepository.pendingConsent

    /** UI collects, shows the fingerprint, and calls [onCertTrustDecision] — Nextcloud self-signed-cert flow only. */
    val pendingCertTrust: SharedFlow<CertTrustRequest> = nextcloudAuthRepository.pendingCertTrust

    val pausedUntil: StateFlow<Long?> = metaDao.observe(deviceId).map { it?.pausedUntil }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val pausedReason: StateFlow<String?> = metaDao.observe(deviceId).map { it?.pausedReason }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _importDpi = MutableStateFlow(importSettingsPrefs.getDpi())
    val importDpi: StateFlow<Int> = _importDpi.asStateFlow()

    init {
        refreshProviderInfo()
        viewModelScope.launch {
            cameraCompatibilityService.loadCompatibilityReport()
            _heicSupported.value = withContext(Dispatchers.IO) { imageEncoder.supportsHeic }
            safRootRepository.readyRootUri()
        }
    }

    fun onConsentResult(data: Intent?) {
        viewModelScope.launch {
            driveAuthRepository.onConsentResult(data)
            if (driveAuthRepository.isConnected() && activeProviderStore.activeProviderId() != GDRIVE_PROVIDER_ID) {
                providerSwitchCoordinator.activate(GDRIVE_PROVIDER_ID)
                runSync()
            } else if (driveAuthRepository.isConnected()) {
                runSync()
            }
        }
    }

    fun onCertTrustDecision(accepted: Boolean) = nextcloudAuthRepository.onCertTrustDecision(accepted)

    fun onConnectDriveClicked() {
        viewModelScope.launch {
            driveAuthRepository.resetPendingAuth()
            activateOrClearPause(
                targetProviderId = GDRIVE_PROVIDER_ID,
                currentProviderId = activeProviderStore.activeProviderId(),
                onActivate = { providerSwitchCoordinator.activate(GDRIVE_PROVIDER_ID) },
                onClearPause = { metaDao.setPausedReason(deviceId, null) },
            )
            runSync()
        }
    }

    fun onConnectNextcloudClicked(serverUrl: String, username: String, appPassword: String) {
        _status.value = SyncStatus.Connecting
        viewModelScope.launch {
            try {
                nextcloudAuthRepository.connect(serverUrl, username, appPassword)
                activateOrClearPause(
                    targetProviderId = NEXTCLOUD_PROVIDER_ID,
                    currentProviderId = activeProviderStore.activeProviderId(),
                    onActivate = { providerSwitchCoordinator.activate(NEXTCLOUD_PROVIDER_ID) },
                    onClearPause = { metaDao.setPausedReason(deviceId, null) },
                )
                runSync()
            } catch (e: Exception) {
                _status.value = SyncStatus.Error(e.message ?: "Connect failed")
            }
        }
    }

    fun onSyncNowClicked() = runSync()

    private fun runSync() {
        if (_status.value is SyncStatus.Syncing && syncRunner.isRunning) return
        _status.value = SyncStatus.Syncing
        viewModelScope.launch {
            try {
                syncRunner.runOnce(isManual = true)
                _status.value = SyncStatus.Done
            } catch (e: Exception) {
                _status.value = SyncStatus.Error(e.message ?: "Sync failed")
            } finally {
                // Picks up quota/account/activeProviderId after a connect or a plain resync —
                // activate() above already updated activeProviderStore before this ran.
                refreshProviderInfo()
            }
        }
    }

    fun setDpi(dpi: Int) {
        importSettingsPrefs.setDpi(dpi)
        _importDpi.value = dpi
    }

    fun pauseSyncFor(duration: PauseDuration) {
        viewModelScope.launch {
            val until = duration.millis?.let { System.currentTimeMillis() + it } ?: Long.MAX_VALUE
            metaDao.setPausedUntil(deviceId, until)
        }
    }

    fun resumeSyncNow() {
        viewModelScope.launch { metaDao.setPausedUntil(deviceId, null) }
    }

    fun unlinkAccount() {
        viewModelScope.launch {
            when (activeProviderStore.activeProviderId()) {
                GDRIVE_PROVIDER_ID -> driveAuthRepository.disconnect()
                NEXTCLOUD_PROVIDER_ID -> nextcloudAuthRepository.disconnect()
            }
            activeProviderStore.clearActiveProvider()
            _quota.value = null
            _accountInfo.value = null
            _status.value = SyncStatus.Idle
        }
    }

    private fun refreshProviderInfo() {
        viewModelScope.launch {
            val provider = activeSyncProviderResolver.current()
            _quota.value = runCatching { provider?.quota() }.getOrNull()
            _accountInfo.value = runCatching { provider?.accountInfo() }.getOrNull()
        }
    }
}
