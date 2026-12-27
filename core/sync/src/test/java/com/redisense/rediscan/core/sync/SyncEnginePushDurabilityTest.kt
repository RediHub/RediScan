package com.redisense.rediscan.core.sync

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncEnginePushDurabilityTest {

    @Test
    fun materializerRemovesEmptyRecoveredFolderAndResurrectsWhenOrphanExists() {
        val hlc = Hlc(1_000L, 0, "dev-a")
        // Stale delete on RECOVERED_FOLDER_ID with NO orphans -> must be removed.
        val noOrphans = Materializer.materialize(
            listOf(
                Op.Upsert(EntityType.folder, RECOVERED_FOLDER_ID, hlc.toString(), "dev-a", mapOf("name" to JsonPrimitive("Recovered"))),
                Op.Delete(EntityType.folder, RECOVERED_FOLDER_ID, Hlc(2_000L, 0, "dev-a").toString(), "dev-a"),
            ),
        )
        assertNull(noOrphans.entities[RECOVERED_FOLDER_ID])

        // Orphaned doc whose parent is deleted + stale delete on RECOVERED_FOLDER_ID -> must resurrect as live!
        val withOrphan = Materializer.materialize(
            listOf(
                Op.Delete(EntityType.folder, "parent-1", hlc.toString(), "dev-a"),
                Op.Upsert(EntityType.document, "doc-1", Hlc(1_500L, 0, "dev-a").toString(), "dev-a", mapOf("name" to JsonPrimitive("D"), "parentId" to JsonPrimitive("parent-1"))),
                Op.Delete(EntityType.folder, RECOVERED_FOLDER_ID, Hlc(2_000L, 0, "dev-a").toString(), "dev-a"),
            ),
        )
        val recovered = withOrphan.entities[RECOVERED_FOLDER_ID]
        assertTrue(recovered != null && !recovered.deleted)
        assertEquals(RECOVERED_FOLDER_ID, withOrphan.entities["doc-1"]?.effectiveParentId)
    }

    @Test
    fun pushPersistsLastPushedSeqBeforeMarkSyncedEvenIfLaterStageFails() = runBlocking {
        val events = mutableListOf<String>()
        var savedState = SyncState(cursor = "c0", lastHlc = null, lastPushedSeq = 5L)
        val metaStore = object : SyncMetaStore {
            override suspend fun load(): SyncState = savedState
            override suspend fun save(state: SyncState) {
                savedState = state
                events += "save:${state.lastPushedSeq}"
            }
        }
        val op = Op.Upsert(EntityType.folder, "f1", Hlc(1_000L, 0, "dev-a").toString(), "dev-a", mapOf("name" to JsonPrimitive("Work")))
        val opLog = object : OpLogPort {
            override suspend fun loadAllOps(): List<Op> = listOf(op)
            override suspend fun loadUnsyncedOps(): List<Pair<Long, Op>> = listOf(1L to op)
            override suspend fun markSynced(seqs: List<Long>) {
                events += "markSynced:$seqs"
            }
            override suspend fun recordIncomingOps(ops: List<Op>) = Unit
            override suspend fun loadPeerSegmentSeqs(): Map<String, Long> = emptyMap()
            override suspend fun recordSegmentSeq(deviceId: String, seq: Long) = Unit
            override suspend fun recordDeviceInfo(deviceId: String, displayName: String, isThisDevice: Boolean, lastActiveAtMillis: Long) = Unit
            override suspend fun apply(state: MaterializedState) = Unit
        }
        val provider = FakeSyncProviderForDurabilityTest()
        val blobs = FakeBlobPortForDurabilityTest()
        val trustedClock = TrustedClock(SystemClockSource { 2_000L })

        try {
            SyncEngine.runOnce(
                provider = provider,
                hlcClock = HlcClock(trustedClock = trustedClock, deviceId = "dev-a"),
                trustedClock = trustedClock,
                metaStore = metaStore,
                opLog = opLog,
                blobPort = blobs,
                deviceId = "dev-a",
            )
        } catch (_: SyncError.Transient) {
            // Expected failure in pollChanges AFTER push.
        }

        assertEquals(6L, savedState.lastPushedSeq)
        val saveIdx = events.indexOf("save:6")
        val markIdx = events.indexOf("markSynced:[1]")
        assertTrue("Expected save:6 before markSynced:[1], got $events", saveIdx >= 0 && markIdx > saveIdx)
    }

    private class FakeSyncProviderForDurabilityTest : SyncProvider {
        override val id: String = "fake"
        override suspend fun ensureLayout(): RootRefs = RootRefs("RediScan")
        override suspend fun exists(path: String): Boolean = false
        override suspend fun put(path: String, src: java.io.File, onProgress: (Long, Long) -> Unit) = Unit
        override suspend fun get(path: String, dst: java.io.File) = Unit
        override suspend fun delete(path: String) = Unit
        override suspend fun move(from: String, to: String) = Unit
        override suspend fun putSegment(deviceId: String, seq: Long, jsonl: ByteArray) = Unit
        override suspend fun listSegments(deviceId: String, afterSeq: Long): List<SegmentRef> = emptyList()
        override suspend fun getSegment(ref: SegmentRef): ByteArray = ByteArray(0)
        override suspend fun listPeers(): List<String> = emptyList()
        override suspend fun listCheckpoints(): List<String> = emptyList()
        override suspend fun putDeviceInfo(deviceId: String, json: ByteArray) = Unit
        override suspend fun deleteDeviceInfo(deviceId: String) = Unit
        override suspend fun listDevices(): List<DeviceInfo> = emptyList()
        override suspend fun initialCursor(): String = "c0"
        override suspend fun pollChanges(cursor: String): ChangeBatch = throw SyncError.Transient()
        override suspend fun quota(): Quota? = null
        override suspend fun accountInfo(): AccountInfo? = null
        override suspend fun serverTime(): Long? = null
    }

    private class FakeBlobPortForDurabilityTest : BlobPort {
        override suspend fun loadPendingBlobs(): List<PendingBlob> = emptyList()
        override suspend fun blobBytes(pageId: String): ByteArray? = null
        override suspend fun thumbBytes(pageId: String): ByteArray? = null
        override suspend fun markBlobUploaded(pageId: String, expectedBlobHash: String) = Unit
        override suspend fun needsThumbFetch(pageId: String): ThumbFetchTarget? = null
        override suspend fun recordFetchedThumb(pageId: String, bytes: ByteArray) = Unit
        override suspend fun needsBlobFetch(pageId: String): PendingBlob? = null
        override suspend fun recordFetchedBlob(pageId: String, bytes: ByteArray) = Unit
        override suspend fun loadPendingOcrSidecars(): List<PendingOcrSidecar> = emptyList()
        override suspend fun ocrSidecarBytes(pageId: String): ByteArray? = null
        override suspend fun markOcrSidecarUploaded(pageId: String, expectedOcrHash: String) = Unit
        override suspend fun needsOcrSidecarFetch(pageId: String): OcrFetchTarget? = null
        override suspend fun recordFetchedOcrSidecar(pageId: String, bytes: ByteArray) = Unit
        override suspend fun loadPendingSignatureBlobs(): List<PendingSignatureBlob> = emptyList()
        override suspend fun signatureBlobBytes(signatureId: String): ByteArray? = null
        override suspend fun markSignatureBlobUploaded(signatureId: String, expectedBlobHash: String) = Unit
        override suspend fun signaturesNeedingBlobFetch(): List<PendingSignatureBlob> = emptyList()
        override suspend fun recordFetchedSignatureBlob(signatureId: String, bytes: ByteArray) = Unit
        override suspend fun loadPendingRemoteDeletes(): List<PendingRemoteDelete> = emptyList()
        override suspend fun clearRemoteDelete(path: String, createdAt: Long) = Unit
        override suspend fun loadPendingRemoteMoves(): List<PendingRemoteMove> = emptyList()
        override suspend fun clearRemoteMove(fromPath: String, createdAt: Long) = Unit
        override suspend fun loadPendingRemoteTrash(): List<PendingRemoteTrash> = emptyList()
        override suspend fun clearRemoteTrash(path: String, createdAt: Long) = Unit
    }

    private class SystemClockSource(private val nowMs: () -> Long) : DeviceClock {
        override fun wallClockMillis(): Long = nowMs()
        override fun elapsedRealtimeMillis(): Long = nowMs()
    }
}
