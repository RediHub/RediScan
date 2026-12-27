package com.redisense.rediscan.feature.library

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.ActiveProviderStore
import com.redisense.rediscan.core.data.ConnectivityObserver
import com.redisense.rediscan.core.data.MetaDao
import com.redisense.rediscan.core.data.OpLogDao
import com.redisense.rediscan.core.data.PageDao
import com.redisense.rediscan.core.data.ProviderSwitchCoordinator
import com.redisense.rediscan.core.data.SyncProgress
import com.redisense.rediscan.core.data.SyncRunner
import com.redisense.rediscan.core.storage.DeviceIdRepository
import com.redisense.rediscan.sync.gdrive.DriveAuthRepository
import com.redisense.rediscan.sync.gdrive.GDRIVE_PROVIDER_ID
import com.redisense.rediscan.sync.webdav.CertTrustRequest
import com.redisense.rediscan.sync.webdav.NEXTCLOUD_PROVIDER_ID
import com.redisense.rediscan.sync.webdav.NextcloudAuthRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface SyncStatus {
    data object Idle : SyncStatus
    data object Connecting : SyncStatus
    data object Syncing : SyncStatus
    data object Done : SyncStatus
    data class Error(val message: String) : SyncStatus
}

/**
 * Knows about both concrete providers deliberately — not behind a shared
 * `AuthRepository` interface (their connect flows are shape-incompatible:
 * Drive's OAuth `IntentSender` consent vs. Nextcloud's synchronous
 * app-password form + cert-trust dance; an interface here would be the
 * "barely-shared behavior" ponytail warns against). One active provider at
 * a time (locked product decision) — connecting one while the other is
 * active switches via [ProviderSwitchCoordinator].
 *
 * `syncRunner` is a Hilt `@Singleton` shared with `SyncWorker` — its
 * internal mutex serializes a manual "Sync now" tap against any
 * WorkManager-triggered run happening concurrently. `status` here reflects
 * ONLY manually-triggered syncs — background-triggered syncs don't update
 * it (see Batch 12 plan's "Explicitly deferred" section).
 */
@HiltViewModel
class SyncViewModel @Inject constructor(
    private val driveAuthRepository: DriveAuthRepository,
    private val nextcloudAuthRepository: NextcloudAuthRepository,
    private val syncRunner: SyncRunner,
    private val activeProviderStore: ActiveProviderStore,
    private val providerSwitchCoordinator: ProviderSwitchCoordinator,
    private val metaDao: MetaDao,
    connectivityObserver: ConnectivityObserver,
    opLogDao: OpLogDao,
    pageDao: PageDao,
    deviceIdRepository: DeviceIdRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val deviceId = deviceIdRepository.deviceId
    private val powerManager = context.getSystemService(PowerManager::class.java)

    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    val activeProviderId: StateFlow<String?> = activeProviderStore.activeProviderIdFlow

    val connected: StateFlow<Boolean> = combine(
        activeProviderStore.activeProviderIdFlow,
        driveAuthRepository.connectedFlow,
        nextcloudAuthRepository.connectedFlow,
    ) { providerId, driveConnected, nextcloudConnected ->
        when (providerId) {
            GDRIVE_PROVIDER_ID -> driveConnected
            NEXTCLOUD_PROVIDER_ID -> nextcloudConnected
            else -> false
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, computeConnected())

    private val meta = metaDao.observe(deviceId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val lastSyncedAt: StateFlow<Long?> = meta.map { it?.lastSyncedAt }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val isOnline: StateFlow<Boolean> = connectivityObserver.isOnline

    val pendingCount: StateFlow<Int> = opLogDao.observeUnsyncedCount()
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Library's per-row sync/offline badges: which entities have unpushed local ops. */
    val pendingEntityIds: StateFlow<Set<String>> = opLogDao.observePendingEntityIds()
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Document IDs with pages whose full-res blobs have not yet finished uploading. */
    val pendingUploadDocIds: StateFlow<Set<String>> = pageDao.observeDocIdsWithPendingBlobs()
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val pausedReason: StateFlow<String?> = meta.map { it?.pausedReason }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Live "N of M" while a sync is running (null otherwise) — SyncEngine's push/fetch loops now emit real per-item progress. */
    val syncProgress: StateFlow<SyncProgress?> = syncRunner.progress

    /** Per-document upload/download fraction (`docId -> 0f..1f`) while transfers are active. */
    val docProgress: StateFlow<Map<String, Float>> = syncRunner.docProgress

    /**
     * SPEC.md "OEM battery killers" — only shown when the OS actually restricted or put RediScan
     * to sleep (hidden on normal Optimized mode or when battery exemption is already granted).
     */
    val showBatteryCard: StateFlow<Boolean> = combine(connected, meta, lastSyncedAt) { isConnected, m, _ ->
        isConnected &&
            m?.oemBatteryCardDismissed == false &&
            isAppRestrictedOrSleeping(context)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun dismissBatteryCard() {
        viewModelScope.launch { metaDao.setOemBatteryCardDismissed(deviceId) }
    }

    /** UI collects and launches `ActivityResultContracts.StartIntentSenderForResult()` — Drive OAuth only. */
    val pendingConsent: SharedFlow<IntentSender> = driveAuthRepository.pendingConsent

    /** UI collects, shows the fingerprint, and calls [onCertTrustDecision] — Nextcloud self-signed-cert flow only. */
    val pendingCertTrust: SharedFlow<CertTrustRequest> = nextcloudAuthRepository.pendingCertTrust

    fun onConsentResult(data: Intent?) {
        viewModelScope.launch {
            driveAuthRepository.onConsentResult(data)
            if (driveAuthRepository.isConnected() && activeProviderStore.activeProviderId() != GDRIVE_PROVIDER_ID) {
                providerSwitchCoordinator.activate(GDRIVE_PROVIDER_ID)
            }
            if (driveAuthRepository.isConnected()) runSync()
        }
    }

    fun onCertTrustDecision(accepted: Boolean) = nextcloudAuthRepository.onCertTrustDecision(accepted)

    /**
     * Sets the active provider to Drive BEFORE the first sync attempt, not
     * after — [SyncRunner.runOnce] resolves the provider via
     * [ActiveSyncProviderResolver], which would otherwise stay null (no-op
     * silently) on a genuinely first-ever connect, since [onConsentResult]
     * only activates the provider on a successful outcome. The OAuth
     * consent screen itself is triggered lazily, inside this same
     * [runSync] call, by [DriveAuthRepository.ensureAuthorized] the moment
     * [com.redisense.rediscan.sync.gdrive.GoogleDriveProvider] makes its
     * first REST call.
     */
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
            }
        }
    }

    private fun computeConnected(): Boolean = when (activeProviderStore.activeProviderId()) {
        GDRIVE_PROVIDER_ID -> driveAuthRepository.isConnected()
        NEXTCLOUD_PROVIDER_ID -> nextcloudAuthRepository.isConnected()
        else -> false
    }
}

/**
 * Only run full provider activation (which wipes cursors and marks all local history unsynced)
 * when connecting for the first time or switching providers. Same-provider re-auth ("Fix now")
 * only clears pausedReason so already-synced files are never re-uploaded.
 */
internal suspend fun activateOrClearPause(
    targetProviderId: String,
    currentProviderId: String?,
    onActivate: suspend () -> Unit,
    onClearPause: suspend () -> Unit,
) {
    if (currentProviderId != targetProviderId) {
        onActivate()
    } else {
        onClearPause()
    }
}
