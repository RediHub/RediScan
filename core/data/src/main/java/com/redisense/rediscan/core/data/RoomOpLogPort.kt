package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.sync.MaterializedState
import com.redisense.rediscan.core.sync.Op
import com.redisense.rediscan.core.sync.OpLogPort
import com.redisense.rediscan.core.sync.opJson
import javax.inject.Inject

class RoomOpLogPort @Inject constructor(
    private val opLogDao: OpLogDao,
    private val applier: OpLogApplier,
    private val peerSegmentCursorDao: PeerSegmentCursorDao,
    private val peerDeviceDao: PeerDeviceDao,
    private val deviceNameHistory: DeviceNameHistory,
) : OpLogPort {
    override suspend fun loadUnsyncedOps(): List<Pair<Long, Op>> =
        opLogDao.getUnsynced().map { it.seq to opJson.decodeFromString(Op.serializer(), it.json) }

    override suspend fun markSynced(seqs: List<Long>) {
        if (seqs.isNotEmpty()) opLogDao.markSynced(seqs)
    }

    // ALWAYS synced=true — see OpLogPort's doc comment (I1 misattribution bug this guards against).
    override suspend fun recordIncomingOps(ops: List<Op>) {
        if (ops.isEmpty()) return
        opLogDao.insertAll(ops.map { op -> OpLogEntity(json = opJson.encodeToString(Op.serializer(), op), synced = true, entityId = op.id) })
    }

    override suspend fun loadAllOps(): List<Op> =
        opLogDao.getAll().map { opJson.decodeFromString(Op.serializer(), it.json) }

    override suspend fun apply(state: MaterializedState) = applier.applyState(state)

    override suspend fun recordSegmentSeq(deviceId: String, seq: Long) = peerSegmentCursorDao.upsertIfHigher(deviceId, seq)

    override suspend fun loadPeerSegmentSeqs(): Map<String, Long> =
        peerSegmentCursorDao.getAll().associate { it.deviceId to it.lastSeenSeq }

    override suspend fun recordDeviceInfo(deviceId: String, displayName: String, isThisDevice: Boolean, lastActiveAtMillis: Long) {
        deviceNameHistory.record(deviceId, displayName)
        peerDeviceDao.upsert(deviceId, displayName, isThisDevice, lastActiveAtMillis)
    }

    override suspend fun deleteDeviceInfo(deviceId: String) =
        peerDeviceDao.deleteById(deviceId)
}
