package com.redisense.rediscan.core.data

import android.content.Context
import android.os.SystemClock
import com.redisense.rediscan.core.storage.DeviceIdRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import com.redisense.rediscan.core.sync.BlobPort
import com.redisense.rediscan.core.sync.HlcClock
import com.redisense.rediscan.core.sync.OpLogPort
import com.redisense.rediscan.core.sync.SyncError
import com.redisense.rediscan.core.sync.SyncEngine
import com.redisense.rediscan.core.sync.SyncErrorAction
import com.redisense.rediscan.core.sync.SyncMetaStore
import com.redisense.rediscan.core.sync.SyncProvider
import com.redisense.rediscan.core.sync.SyncState
import com.redisense.rediscan.core.sync.TrustedClock
import com.redisense.rediscan.core.sync.action
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Live "done of total" for the currently-running sync — [SyncRunner.progress] is null when idle. [phase] is a short debugging label, e.g. "Uploading". */
data class SyncProgress(val phase: String, val done: Int, val total: Int)

/**
 * Single shared sync body — every ViewModel's "Sync now"/"Connect" and every
 * WorkManager-triggered run inject this SAME `@Singleton` instance and call
 * [runOnce], so [mutex] actually serializes every caller. Without it, two
 * overlapping `SyncEngine.runOnce()` calls can both read the same
 * `lastPushedSeq`, clobber each other's remote segment (last write wins),
 * yet both mark their own ops `synced=true` locally — silent, permanent op
 * loss. Traced and confirmed during Batch 12 planning, not a hypothetical.
 *
 * Provider-generic since Batch 13 — resolves the currently-connected
 * provider via [ActiveSyncProviderResolver] instead of a hardcoded Drive
 * dependency. Periodic/foreground-poll/network-regained triggers fire
 * unconditionally (see `RediScanApp`), including before any provider is
 * ever connected — [runOnce] no-ops cleanly when nothing is connected
 * rather than throwing.
 */
@Singleton
class SyncRunner @Inject constructor(
    private val activeSyncProviderResolver: ActiveSyncProviderResolver,
    private val metaDao: MetaDao,
    private val deviceIdRepository: DeviceIdRepository,
    private val trustedClock: TrustedClock,
    private val hlcClock: HlcClock,
    private val opLogPort: OpLogPort,
    private val blobPort: BlobPort,
    @ApplicationContext private val context: Context,
) {
    private val mutex = Mutex()
    private val dirty = AtomicBoolean(false)
    private val runnerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var layoutVerifiedProvider: SyncProvider? = null

    private val _progress = MutableStateFlow<SyncProgress?>(null)

    /** "Syncing N of M" for the status line — null whenever no sync is actively running. */
    val progress: StateFlow<SyncProgress?> = _progress.asStateFlow()

    val isRunning: Boolean
        get() = _progress.value != null

    @Volatile
    var lastSyncFinishedAtElapsedMs: Long = 0L
        private set

    private val _docProgress = MutableStateFlow<Map<String, Float>>(emptyMap())

    /** Per-document upload/download fraction (`docId -> 0f..1f`) while transfers are active. */
    val docProgress: StateFlow<Map<String, Float>> = _docProgress.asStateFlow()

    /** Coalesces triggers arriving while [runOnce] is mid-flight so it runs at most once more. */
    fun markDirty() {
        dirty.set(true)
    }

    /**
     * Removes a peer device's remote `device.json` (never op-log segments) and deletes its local
     * `PeerDevice` row. Never removes the current device.
     */
    suspend fun deleteDevice(deviceId: String) = withContext(Dispatchers.IO) {
        if (deviceId == deviceIdRepository.deviceId) return@withContext
        try {
            activeSyncProviderResolver.current()?.deleteDeviceInfo(deviceId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best-effort remote deletion — still clear the local row so UI updates immediately.
        }
        opLogPort.deleteDeviceInfo(deviceId)
    }

    /**
     * Runs a manual sync on an application-scoped coroutine so swiping the app away from Recents
     * cannot cancel an in-flight manual sync via `viewModelScope` destruction, while callers that
     * remain alive still receive completion and errors.
     */
    suspend fun runManualSync() {
        runnerScope.async { runOnce(isManual = true) }.await()
    }

    suspend fun runOnce(isManual: Boolean = false) = mutex.withLock {
        withContext(Dispatchers.IO) {
            var remainingExtraPasses = 3
            while (true) {
                dirty.set(false)
                val provider = activeSyncProviderResolver.current() ?: return@withContext
                val deviceId = deviceIdRepository.deviceId
                val meta = metaDao.get(deviceId)

                val pausedUntil = meta?.pausedUntil
                if (pausedUntil != null) {
                    if (pausedUntil == Long.MAX_VALUE || pausedUntil > System.currentTimeMillis()) return@withContext
                    metaDao.setPausedUntil(deviceId, null) // pause window expired — clear it and proceed normally
                }

                if (!isManual && meta?.pausedReason != null) {
                    return@withContext
                }

                _progress.value = SyncProgress("Preparing", 0, 0)
                try {
                    if (layoutVerifiedProvider !== provider) {
                        provider.ensureLayout()
                        layoutVerifiedProvider = provider
                    }
                    val deviceDisplayName = resolveDeviceDisplayName(context)
                    val deviceType = resolveDeviceType(context, deviceDisplayName)
                    SyncEngine.runOnce(
                        provider, hlcClock, trustedClock, metaStore(deviceId), opLogPort, blobPort,
                        deviceId = deviceId,
                        deviceDisplayName = deviceDisplayName,
                        deviceType = deviceType,
                        isManual = isManual,
                        onProgress = { phase, done, total -> _progress.value = SyncProgress(phase, done, total) },
                        onDocProgress = { snapshot -> _docProgress.value = snapshot },
                    )
                    if (meta?.pausedReason != null) {
                        metaDao.setPausedReason(deviceId, null)
                    }
                } catch (e: SyncError) {
                    layoutVerifiedProvider = null
                    if (e.action == SyncErrorAction.STOP_AND_NOTIFY) {
                        metaDao.setPausedReason(deviceId, if (e is SyncError.AuthDead) "AUTH_DEAD" else "QUOTA_FULL")
                    }
                    throw e
                } catch (e: Exception) {
                    layoutVerifiedProvider = null
                    throw e
                } finally {
                    lastSyncFinishedAtElapsedMs = SystemClock.elapsedRealtime()
                    _progress.value = null
                    _docProgress.value = emptyMap()
                }

                // Fresh read AFTER SyncEngine.runOnce()'s own metaStore.save() — copying every
                // other column forward, not a blind second write from a stale pre-sync snapshot.
                metaDao.get(deviceId)?.let { fresh ->
                    metaDao.upsert(fresh.copy(lastSyncedAt = System.currentTimeMillis(), pausedReason = null))
                }

                if (dirty.getAndSet(false) && remainingExtraPasses > 0) {
                    remainingExtraPasses--
                    continue
                }
                break
            }
        }
    }

    private fun metaStore(deviceId: String) = object : SyncMetaStore {
        override suspend fun load(): SyncState {
            val meta = metaDao.get(deviceId)
            return SyncState(
                cursor = meta?.remoteCursor, lastHlc = meta?.lastHlc, lastPushedSeq = meta?.lastPushedSeq ?: 0,
                lastCheckpointAt = meta?.lastCheckpointAt,
            )
        }

        override suspend fun save(state: SyncState) {
            val existing = metaDao.get(deviceId)
            val updated = existing?.copy(
                remoteCursor = state.cursor,
                lastHlc = state.lastHlc,
                lastPushedSeq = state.lastPushedSeq,
                lastCheckpointAt = state.lastCheckpointAt,
            ) ?: MetaEntity(
                deviceId = deviceId,
                remoteCursor = state.cursor,
                lastHlc = state.lastHlc,
                rootUri = null,
                trustedClockAnchor = null,
                lastPushedSeq = state.lastPushedSeq,
                lastSyncedAt = null,
                pausedReason = null,
                oemBatteryCardDismissed = false,
                lastCheckpointAt = state.lastCheckpointAt,
                pausedUntil = null,
            )
            metaDao.upsert(updated)
        }
    }
}
