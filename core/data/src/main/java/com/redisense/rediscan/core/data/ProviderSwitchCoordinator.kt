package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.storage.DeviceIdRepository
import com.redisense.rediscan.core.sync.Op
import com.redisense.rediscan.core.sync.opJson
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One active provider at a time (locked product decision) — switching
 * resets [MetaEntity.remoteCursor] to null so [SyncEngine.runOnce]'s
 * existing `cursor == null` -> bootstrap-from-peers branch does a clean
 * re-sync against the newly-connected provider. Both DriveAuthRepository's
 * and NextcloudAuthRepository's connect-success paths route through this
 * ONE class, not duplicated per auth repo.
 *
 * Stale RemoteIndex/UploadSession rows left under the old provider's key
 * are harmless (still namespaced by provider, sit inert) — no cleanup here.
 */
@Singleton
class ProviderSwitchCoordinator @Inject constructor(
    private val metaDao: MetaDao,
    private val opLogDao: OpLogDao,
    private val pageDao: PageDao,
    private val signatureDao: SignatureDao,
    private val pendingRemoteDeleteDao: PendingRemoteDeleteDao,
    private val pendingRemoteMoveDao: PendingRemoteMoveDao,
    private val pendingRemoteTrashDao: PendingRemoteTrashDao,
    private val deviceIdRepository: DeviceIdRepository,
    private val activeProviderStore: ActiveProviderStore,
    private val syncTrigger: SyncTrigger,
) {
    suspend fun activate(providerId: String) {
        val deviceId = deviceIdRepository.deviceId
        val existing = metaDao.get(deviceId)
        metaDao.upsert(
            MetaEntity(
                deviceId = deviceId,
                remoteCursor = null,
                lastHlc = existing?.lastHlc,
                rootUri = existing?.rootUri,
                trustedClockAnchor = existing?.trustedClockAnchor,
                // This device's own segment sequence restarts — segments 1..N were pushed to the
                // OLD provider only, they don't exist on the newly-active one.
                lastPushedSeq = 0,
                lastSyncedAt = existing?.lastSyncedAt,
                // A freshly connected provider has no earned "paused" state yet.
                pausedReason = null,
                oemBatteryCardDismissed = existing?.oemBatteryCardDismissed ?: false,
                // A checkpoint is a remote artifact under the OLD provider's own root — the
                // newly-active provider has no checkpoint history at all yet, same reasoning
                // as remoteCursor/lastPushedSeq above, not oemBatteryCardDismissed/lastHlc's
                // device-level (provider-independent) carry-forward.
                lastCheckpointAt = null,
            ),
        )
        // Clear stale offline/old-provider remote queues so a freshly connected provider never
        // wastes API calls deleting, moving, or trashing pre-connection history.
        pendingRemoteDeleteDao.deleteAll()
        pendingRemoteMoveDao.deleteAll()
        pendingRemoteTrashDao.deleteAll()
        republishOwnHistory(deviceId)
        activeProviderStore.setActiveProvider(providerId)
        syncTrigger.ensurePeriodicScheduled()
    }

    /**
     * [OpLogEntity.synced] and [PageEntity.blobUploaded] are both global
     * flags, not provider-scoped — an op/blob already pushed to the
     * PREVIOUS provider looks "done" and would otherwise never be pushed
     * to the newly-active one. Real bug, found via on-device Nextcloud
     * testing: after switching providers, `ensureLayout()` ran (folders
     * appeared) but zero files ever uploaded, because every op was already
     * marked synced from the old provider.
     *
     * Fix: mark this device's own ops unsynced again — filtered to `dev ==
     * deviceId` only, never a peer's op, which would misattribute
     * authorship under this device's own segment path (SPEC I1) — and
     * every locally-present blob un-uploaded again (safe unconditionally:
     * blob content is hash-addressed, a redundant upload of identical
     * bytes is harmless, SPEC's own reasoning already relied on elsewhere).
     */
    private suspend fun republishOwnHistory(deviceId: String) {
        val ownSeqs = opLogDao.getAll()
            .filter { opJson.decodeFromString(Op.serializer(), it.json).dev == deviceId }
            .map { it.seq }
        if (ownSeqs.isNotEmpty()) opLogDao.markUnsynced(ownSeqs)
        pageDao.resetBlobUploadedForAllLocal()
        pageDao.resetOcrSidecarUploadedForAllLocal()
        signatureDao.resetBlobUploadedForAllLocal()
    }
}
