package com.redisense.rediscan.core.sync

import java.io.File
import com.redisense.rediscan.core.storage.StoredImageFormat
import com.redisense.rediscan.core.storage.buildOcrSidecarFileName
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CHECKPOINT_PREFIX = ".scandoc/checkpoint/"
private const val DAY_MILLIS = 24L * 60 * 60 * 1000

/** In-memory [SyncProvider] test double — segments/peers/device-info kept in maps, cursor is call-count-based. */
private class FakeSyncProvider(
    private val cursorDeadOnFirstPoll: Boolean = false,
) : SyncProvider {
    override val id = "test"
    val putSegmentCalls = mutableListOf<Triple<String, Long, ByteArray>>()
    val putCalls = mutableListOf<Pair<String, ByteArray>>()
    var initialCursorCalls = 0
    private var pollCalls = 0

    val segments = mutableMapOf<SegmentRef, ByteArray>() // peer segments, pre-seeded by tests
    var dirtyPaths = emptyList<String>()
    var nextCursor = "cursor-1"

    /** path -> bytes, keyed exactly like a real adapter's generic put/get — pre-seedable by tests (e.g. a checkpoint fixture) and updated by [put]. */
    val files = mutableMapOf<String, ByteArray>()
    val deletedPaths = mutableListOf<String>()
    val gonePaths = mutableSetOf<String>()

    override suspend fun ensureLayout() = RootRefs("root")
    override suspend fun exists(path: String) = path in files
    override suspend fun put(path: String, src: File, onProgress: (Long, Long) -> Unit) {
        val bytes = src.readBytes()
        putCalls += path to bytes
        files[path] = bytes
    }
    // Unseeded reads stay a silent no-op (dst stays empty) — matching every existing test's
    // assumption for thumb/blob/ocr fetch paths that were never pre-seeded. Only paths a test
    // actually put in `files` (a real put(), or a pre-seeded checkpoint fixture) resolve.
    override suspend fun get(path: String, dst: File) {
        if (path in gonePaths) throw SyncError.Gone()
        files[path]?.let { dst.writeBytes(it) }
    }
    override suspend fun delete(path: String) {
        deletedPaths += path
        files.remove(path)
    }
    override suspend fun move(from: String, to: String) = Unit

    override suspend fun putSegment(deviceId: String, seq: Long, jsonl: ByteArray) {
        putSegmentCalls += Triple(deviceId, seq, jsonl)
    }

    override suspend fun listSegments(deviceId: String, afterSeq: Long): List<SegmentRef> =
        segments.keys.filter { it.deviceId == deviceId && it.seq > afterSeq }

    override suspend fun getSegment(ref: SegmentRef): ByteArray = segments.getValue(ref)
    override suspend fun listPeers(): List<String> = segments.keys.map { it.deviceId }.distinct()

    override suspend fun listCheckpoints(): List<String> =
        files.keys.filter { it.startsWith(CHECKPOINT_PREFIX) }.map { it.removePrefix(CHECKPOINT_PREFIX) }

    var putDeviceInfoCalls = 0
    var listDevicesCalls = 0
    val deletedDeviceInfoIds = mutableListOf<String>()
    var devices: List<DeviceInfo> = emptyList()

    override suspend fun putDeviceInfo(deviceId: String, json: ByteArray) {
        putDeviceInfoCalls++
    }
    override suspend fun listDevices(): List<DeviceInfo> {
        listDevicesCalls++
        return devices
    }
    override suspend fun deleteDeviceInfo(deviceId: String) {
        deletedDeviceInfoIds += deviceId
    }
    override suspend fun quota() = null
    override suspend fun accountInfo() = null
    override suspend fun serverTime(): Long? = null

    override suspend fun initialCursor(): String {
        initialCursorCalls++
        return "fresh-$initialCursorCalls"
    }

    override suspend fun pollChanges(cursor: String): ChangeBatch {
        pollCalls++
        if (cursorDeadOnFirstPoll && pollCalls == 1) throw SyncError.CursorDead()
        return ChangeBatch(dirtyPaths = dirtyPaths, nextCursor = nextCursor)
    }
}

/** In-memory [OpLogPort] test double — `recordIncomingOps` marks synced=true, matching the real bug fix. */
private class FakeOpLogPort : OpLogPort {
    private data class Row(val seq: Long, val op: Op, val synced: Boolean)
    private val rows = mutableListOf<Row>()
    private var nextSeq = 1L
    var appliedStates = mutableListOf<MaterializedState>()
    val peerSegmentSeqs = mutableMapOf<String, Long>()

    fun insertLocal(op: Op) {
        rows += Row(nextSeq++, op, synced = false)
    }

    override suspend fun loadUnsyncedOps(): List<Pair<Long, Op>> = rows.filter { !it.synced }.map { it.seq to it.op }

    override suspend fun markSynced(seqs: List<Long>) {
        for (i in rows.indices) if (rows[i].seq in seqs) rows[i] = rows[i].copy(synced = true)
    }

    override suspend fun recordIncomingOps(ops: List<Op>) {
        for (op in ops) rows += Row(nextSeq++, op, synced = true)
    }

    override suspend fun loadAllOps(): List<Op> = rows.map { it.op }

    override suspend fun apply(state: MaterializedState) {
        appliedStates += state
    }

    override suspend fun recordSegmentSeq(deviceId: String, seq: Long) {
        peerSegmentSeqs[deviceId] = maxOf(peerSegmentSeqs[deviceId] ?: 0, seq)
    }

    override suspend fun loadPeerSegmentSeqs(): Map<String, Long> = peerSegmentSeqs.toMap()

    data class DeviceInfoRow(val displayName: String, val isThisDevice: Boolean, val lastActiveAtMillis: Long)
    val devices = mutableMapOf<String, DeviceInfoRow>()

    override suspend fun recordDeviceInfo(deviceId: String, displayName: String, isThisDevice: Boolean, lastActiveAtMillis: Long) {
        devices[deviceId] = DeviceInfoRow(displayName, isThisDevice, lastActiveAtMillis)
    }

    override suspend fun deleteDeviceInfo(deviceId: String) {
        devices.remove(deviceId)
    }
}

/** In-memory [BlobPort] test double. */
private class FakeBlobPort : BlobPort {
    data class Blob(val pageId: String, val docId: String, val rank: Long, val blobHash: String, val bytes: ByteArray?, val thumb: ByteArray?, var uploaded: Boolean = false,
        val imageFormat: StoredImageFormat = StoredImageFormat.JPEG)

    val pages = mutableMapOf<String, Blob>()
    val uploadedCalls = mutableListOf<String>()
    var throwOnPageId: String? = null
    val thumbTargets = mutableMapOf<String, ThumbFetchTarget>()
    val fetchedThumbs = mutableListOf<Pair<String, ByteArray>>()
    val blobFetchTargets = mutableMapOf<String, PendingBlob>()
    val fetchedBlobs = mutableListOf<Pair<String, ByteArray>>()
    var missingPageIds = emptyList<String>()

    override suspend fun loadMissingPageIds(): List<String> = missingPageIds

    override suspend fun loadPendingBlobs(): List<PendingBlob> =
        pages.values.filter { !it.uploaded }.map { PendingBlob(it.pageId, it.docId, it.rank, it.blobHash, it.imageFormat) }

    override suspend fun blobBytes(pageId: String): ByteArray? {
        if (pageId == throwOnPageId) throw SyncError.Transient()
        return pages[pageId]?.bytes
    }

    override suspend fun thumbBytes(pageId: String): ByteArray? = pages[pageId]?.thumb

    override suspend fun markBlobUploaded(pageId: String, expectedBlobHash: String) {
        pages[pageId]?.let { if (it.blobHash == expectedBlobHash) it.uploaded = true }
        uploadedCalls += pageId
    }

    override suspend fun needsThumbFetch(pageId: String): ThumbFetchTarget? = thumbTargets[pageId]

    override suspend fun recordFetchedThumb(pageId: String, bytes: ByteArray) {
        fetchedThumbs += pageId to bytes
    }

    override suspend fun needsBlobFetch(pageId: String): PendingBlob? = blobFetchTargets[pageId]

    override suspend fun recordFetchedBlob(pageId: String, bytes: ByteArray) {
        fetchedBlobs += pageId to bytes
    }

    data class OcrSidecar(val pageId: String, val ocrHash: String, val bytes: ByteArray?, var uploaded: Boolean = false)
    val ocrSidecars = mutableMapOf<String, OcrSidecar>()
    val ocrUploadedCalls = mutableListOf<String>()
    val ocrFetchTargets = mutableMapOf<String, OcrFetchTarget>()
    val fetchedOcrSidecars = mutableListOf<Pair<String, ByteArray>>()
    val clearedMissingOcrHashes = mutableListOf<String>()

    override suspend fun loadPendingOcrSidecars(): List<PendingOcrSidecar> =
        ocrSidecars.values.filter { !it.uploaded }.map { PendingOcrSidecar(it.pageId, it.ocrHash) }

    override suspend fun ocrSidecarBytes(pageId: String): ByteArray? = ocrSidecars[pageId]?.bytes

    override suspend fun markOcrSidecarUploaded(pageId: String, expectedOcrHash: String) {
        ocrSidecars[pageId]?.let { if (it.ocrHash == expectedOcrHash) it.uploaded = true }
        ocrUploadedCalls += pageId
    }

    override suspend fun needsOcrSidecarFetch(pageId: String): OcrFetchTarget? = ocrFetchTargets[pageId]

    override suspend fun recordFetchedOcrSidecar(pageId: String, bytes: ByteArray) {
        fetchedOcrSidecars += pageId to bytes
    }

    override suspend fun clearMissingOcrHash(pageId: String) {
        clearedMissingOcrHashes += pageId
    }

    data class SignatureBlob(val signatureId: String, val blobHash: String, val bytes: ByteArray?, var uploaded: Boolean = false)
    val signatureBlobs = mutableMapOf<String, SignatureBlob>()
    val signatureUploadedCalls = mutableListOf<String>()
    val signatureFetchTargets = mutableMapOf<String, PendingSignatureBlob>()
    val fetchedSignatureBlobs = mutableListOf<Pair<String, ByteArray>>()

    override suspend fun loadPendingSignatureBlobs(): List<PendingSignatureBlob> =
        signatureBlobs.values.filter { !it.uploaded }.map { PendingSignatureBlob(it.signatureId, it.blobHash) }

    override suspend fun signatureBlobBytes(signatureId: String): ByteArray? = signatureBlobs[signatureId]?.bytes

    override suspend fun markSignatureBlobUploaded(signatureId: String, expectedBlobHash: String) {
        signatureBlobs[signatureId]?.let { if (it.blobHash == expectedBlobHash) it.uploaded = true }
        signatureUploadedCalls += signatureId
    }

    override suspend fun signaturesNeedingBlobFetch(): List<PendingSignatureBlob> = signatureFetchTargets.values.toList()

    override suspend fun recordFetchedSignatureBlob(signatureId: String, bytes: ByteArray) {
        fetchedSignatureBlobs += signatureId to bytes
    }

    val pendingRemoteDeletes = mutableListOf<PendingRemoteDelete>()

    override suspend fun loadPendingRemoteDeletes(): List<PendingRemoteDelete> = pendingRemoteDeletes.toList()

    override suspend fun clearRemoteDelete(path: String, createdAt: Long) {
        pendingRemoteDeletes.removeAll { it.path == path && it.createdAt == createdAt }
    }

    val pendingRemoteMoves = mutableListOf<PendingRemoteMove>()

    override suspend fun loadPendingRemoteMoves(): List<PendingRemoteMove> = pendingRemoteMoves.toList()

    override suspend fun clearRemoteMove(fromPath: String, createdAt: Long) {
        pendingRemoteMoves.removeAll { it.fromPath == fromPath && it.createdAt == createdAt }
    }

    val pendingRemoteTrash = mutableListOf<PendingRemoteTrash>()

    override suspend fun loadPendingRemoteTrash(): List<PendingRemoteTrash> = pendingRemoteTrash.toList()

    override suspend fun clearRemoteTrash(path: String, createdAt: Long) {
        pendingRemoteTrash.removeAll { it.path == path && it.createdAt == createdAt }
    }
}

private fun fakeUpsert(id: String, hlc: Hlc, dev: String, entity: EntityType = EntityType.folder): Op.Upsert =
    Op.Upsert(entity = entity, id = id, hlc = hlc.toString(), dev = dev, fields = mapOf("name" to JsonPrimitive("n-$id")))

class SyncEngineTest {

    private fun metaStore(initial: SyncState) = object : SyncMetaStore {
        var saved: SyncState? = null
        override suspend fun load() = saved ?: initial
        override suspend fun save(state: SyncState) {
            saved = state
        }
    }

    @Test
    fun checkpointGate_firesWhenDue_writesCheckpointAndAdvancesLastCheckpointAt() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 100 * DAY_MILLIS)) // no lastCheckpointAt -> always due
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c", lastHlc = null, lastCheckpointAt = null))
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        assertTrue(provider.putCalls.any { (path, _) -> path.startsWith(".scandoc/checkpoint/") })
        assertEquals(100 * DAY_MILLIS, store.saved?.lastCheckpointAt)
    }

    @Test
    fun checkpointGate_skippedWhenNotYetDue() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 100 * DAY_MILLIS))
        val hlcClock = HlcClock("dev1", trustedClock)
        // Checkpointed an hour ago (trusted-clock millis) -> well under the 24h gate.
        val store = metaStore(SyncState(cursor = "c", lastHlc = null, lastCheckpointAt = 100 * DAY_MILLIS - 60 * 60 * 1000))
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        assertTrue(provider.putCalls.none { (path, _) -> path.startsWith(".scandoc/checkpoint/") })
        assertEquals(100 * DAY_MILLIS - 60 * 60 * 1000, store.saved?.lastCheckpointAt) // carried forward unchanged
    }

    @Test
    fun gcSweep_deletesSegmentsAtOrBelowOldEnoughBasis_prunesOlderCheckpointsOnly() = runBlocking {
        val provider = FakeSyncProvider()
        val now = 200 * DAY_MILLIS

        // Three checkpoints: 150d old (well past the 90-day floor -> eligible basis), 10d old
        // (too young to use, but old enough that an even-older one exists behind it), and a
        // fresh one this run itself writes. Only the 150d-old one should end up as the basis.
        fun checkpointAt(ageDaysAgo: Long, seqCovered: Long): CheckpointFile {
            val hlc = Hlc(now - ageDaysAgo * DAY_MILLIS, 0, "dev1").toString()
            return CheckpointFile(hlc = hlc, seqByDevice = mapOf("dev2" to seqCovered), state = MaterializedState(emptyMap()))
        }
        val oldEnough = checkpointAt(ageDaysAgo = 150, seqCovered = 3)
        val tooYoung = checkpointAt(ageDaysAgo = 10, seqCovered = 5)
        for (checkpoint in listOf(oldEnough, tooYoung)) {
            provider.files[".scandoc/checkpoint/${checkpoint.hlc}.json"] =
                checkpointJson.encodeToString(CheckpointFileDto.serializer(), checkpoint.toDto()).toByteArray()
        }

        // dev2 segments 1..5 — basis (seqCovered=3) should delete 1..3, keep 4..5.
        for (seq in 1L..5L) provider.segments[SegmentRef("dev2", seq, "seg-$seq")] = ByteArray(0)

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = now))
        val hlcClock = HlcClock("dev1", trustedClock)
        // Realistic hlcClock state (matching how a real device's clock only ever advances) —
        // otherwise the checkpoint THIS run writes would mint hlc=0 and get immediately GC'd by
        // its own sweep for sorting before the fixture checkpoints, which is a test artifact,
        // not a real scenario (a device's own HLC is never behind checkpoints already on disk).
        val store = metaStore(SyncState(cursor = "c", lastHlc = Hlc(now, 0, "dev1").toString(), lastCheckpointAt = null))
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        assertEquals(setOf("seg-1", "seg-2", "seg-3"), provider.deletedPaths.filter { it.startsWith("seg-") }.toSet())
        assertTrue(".scandoc/checkpoint/${tooYoung.hlc}.json" !in provider.deletedPaths) // basis and newer survive
        assertTrue(".scandoc/checkpoint/${oldEnough.hlc}.json" !in provider.deletedPaths) // basis itself is never deleted by its own sweep
    }

    @Test
    fun cursorDead_resetsCursorAndRetriesOnce() = runBlocking {
        val provider = FakeSyncProvider(cursorDeadOnFirstPoll = true)
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "stale-cursor", lastHlc = null))
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        assertEquals(1, provider.initialCursorCalls) // reset happened exactly once, not looped
        assertEquals("cursor-1", store.saved?.cursor)
    }

    @Test
    fun push_encodesUnsyncedOpsAndMarksSyncedAndAdvancesLastPushedSeq() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null, lastPushedSeq = 5))
        val opLog = FakeOpLogPort()
        opLog.insertLocal(fakeUpsert("f1", Hlc(1000, 0, "dev1"), "dev1"))

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        assertEquals(1, provider.putSegmentCalls.size)
        val (dev, seq, bytes) = provider.putSegmentCalls.single()
        assertEquals("dev1", dev)
        assertEquals(6L, seq) // lastPushedSeq + 1
        assertTrue(String(bytes).contains("\"f1\""))
        assertEquals(6L, store.saved?.lastPushedSeq)
        assertTrue(opLog.loadUnsyncedOps().isEmpty()) // markSynced ran
    }

    @Test
    fun push_noOpWhenNothingUnsynced() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null, lastPushedSeq = 3))
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        assertTrue(provider.putSegmentCalls.isEmpty())
        assertEquals(3L, store.saved?.lastPushedSeq) // unchanged
    }

    @Test
    fun bootstrap_whenCursorNull_replaysAllPeerHistoryAndSeedsHlc() = runBlocking {
        val provider = FakeSyncProvider()
        val peerHlc = Hlc(3_000_000L, 2, "dev2") // ahead of trusted now (1000) but well within the 1hr poison window
        val ref = SegmentRef(deviceId = "dev2", seq = 1, path = "devices/dev2/segments/000001.jsonl")
        provider.segments[ref] = encodeJsonl(listOf(fakeUpsert("f1", peerHlc, "dev2"))).toByteArray()

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = null, lastHlc = null)) // first sync ever
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        assertTrue(opLog.loadAllOps().any { it.id == "f1" && it.dev == "dev2" })
        assertTrue(hlcClock.last.millis >= peerHlc.millis) // HLC seeded from replayed history, not near-zero
    }

    @Test
    fun bootstrap_skipsOwnDeviceIdAmongPeers() = runBlocking {
        val provider = FakeSyncProvider()
        val ownRef = SegmentRef(deviceId = "dev1", seq = 1, path = "devices/dev1/segments/000001.jsonl")
        provider.segments[ownRef] = encodeJsonl(listOf(fakeUpsert("f-own", Hlc(1000, 0, "dev1"), "dev1"))).toByteArray()

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = null, lastHlc = null))
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        assertTrue(opLog.loadAllOps().none { it.id == "f-own" }) // never re-pulls its own segment during bootstrap
    }

    @Test
    fun bootstrap_withCheckpoint_truncatesPerPeerSegmentsButStillResolvesCorrectly() = runBlocking {
        // dev2's seq=1 established p1's blobHash=v1 — already covered by the checkpoint below.
        // seq=2 is the genuinely new part: an edit building ON v1 (prevBlobHash=v1) that should
        // become the winner, WITHOUT a spurious conflict-copy for v1 — only possible if the
        // never-seeded-history fetch supplies v1's own op back as an ancestor link.
        val v1Op = fakeUpsert("p1", Hlc(1_000, 0, "dev2"), "dev2", EntityType.page).let {
            it.copy(fields = it.fields + ("docId" to JsonPrimitive("d1")) + ("rank" to JsonPrimitive("a1")) + ("blobHash" to JsonPrimitive("v1")))
        }
        val v2Op = Op.Upsert(
            entity = EntityType.page, id = "p1", hlc = Hlc(2_000, 0, "dev2").toString(), dev = "dev2",
            fields = mapOf("blobHash" to JsonPrimitive("v2"), "prevBlobHash" to JsonPrimitive("v1")),
        )
        val provider = FakeSyncProvider()
        provider.segments[SegmentRef("dev2", 1, "x")] = encodeJsonl(listOf(v1Op)).toByteArray()
        provider.segments[SegmentRef("dev2", 2, "x")] = encodeJsonl(listOf(v2Op)).toByteArray()

        val checkpointState = Materializer.materialize(listOf(v1Op))
        val checkpoint = CheckpointFile(hlc = Hlc(1_000, 0, "dev2").toString(), seqByDevice = mapOf("dev2" to 1L), state = checkpointState)
        provider.files[".scandoc/checkpoint/${checkpoint.hlc}.json"] =
            checkpointJson.encodeToString(CheckpointFileDto.serializer(), checkpoint.toDto()).toByteArray()

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = null, lastHlc = null))
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        // Truncation actually happened: seq=1 (already covered) never got locally recorded.
        assertTrue(opLog.loadAllOps().none { it.hlc == v1Op.hlc })
        assertTrue(opLog.loadAllOps().any { it.hlc == v2Op.hlc })

        // Correctly resolved despite the truncation: v2 wins, and v1 is NOT a spurious conflict.
        val finalPageEntities = opLog.appliedStates.last().entities.values.filter { it.entityType == EntityType.page }
        val winner = finalPageEntities.single { it.id == "p1" }
        assertEquals("v2", (winner.fields["blobHash"] as JsonPrimitive).content)
        assertTrue("v1 must not appear as a spurious conflict-copy", finalPageEntities.none { it.fields["conflictOf"] != null })
    }

    @Test
    fun bootstrap_withNoCheckpoint_behavesExactlyAsBeforeCheckpointsExisted() = runBlocking {
        val provider = FakeSyncProvider()
        val peerHlc = Hlc(3_000_000L, 2, "dev2")
        provider.segments[SegmentRef("dev2", 1, "x")] = encodeJsonl(listOf(fakeUpsert("f1", peerHlc, "dev2"))).toByteArray()

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = null, lastHlc = null))
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        // No checkpoint present -> afterSeq=0 for every peer, same as bootstrap_whenCursorNull_replaysAllPeerHistoryAndSeedsHlc.
        assertTrue(opLog.loadAllOps().any { it.id == "f1" && it.dev == "dev2" })
        assertTrue(hlcClock.last.millis >= peerHlc.millis)
    }

    @Test
    fun pull_skipsOwnDeviceSegmentsInDirtyPaths() = runBlocking {
        val provider = FakeSyncProvider()
        val ownRef = SegmentRef(deviceId = "dev1", seq = 1, path = ".scandoc/log/dev1/000001.jsonl")
        provider.segments[ownRef] = encodeJsonl(listOf(fakeUpsert("f-own", Hlc(1000, 0, "dev1"), "dev1"))).toByteArray()
        provider.dirtyPaths = listOf(ownRef.path)

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null)) // not first sync -> routine pull path
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        assertTrue(opLog.loadAllOps().none { it.id == "f-own" })
    }

    @Test
    fun pull_filtersPoisonedOpsBeforeRecording() = runBlocking {
        val provider = FakeSyncProvider()
        val poisonedHlc = Hlc(1000L + 60L * 60L * 1000L + 5000L, 0, "dev2") // >1hr ahead of trusted now (1000)
        val ref = SegmentRef(deviceId = "dev2", seq = 1, path = ".scandoc/log/dev2/000001.jsonl")
        provider.segments[ref] = encodeJsonl(listOf(fakeUpsert("poisoned", poisonedHlc, "dev2"))).toByteArray()
        provider.dirtyPaths = listOf(ref.path)

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null))
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        assertTrue(opLog.loadAllOps().none { it.id == "poisoned" })
    }

    @Test
    fun recordIncomingOps_marksSyncedTrue_soNextPushNeverReUploadsAPeersOp() = runBlocking {
        val provider = FakeSyncProvider()
        val peerHlc = Hlc(3_000_000L, 0, "dev2") // ahead of trusted now (1000) but well within the 1hr poison window
        val ref = SegmentRef(deviceId = "dev2", seq = 1, path = ".scandoc/log/dev2/000001.jsonl")
        provider.segments[ref] = encodeJsonl(listOf(fakeUpsert("f-peer", peerHlc, "dev2"))).toByteArray()
        provider.dirtyPaths = listOf(ref.path)

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null))
        val opLog = FakeOpLogPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, FakeBlobPort(), "dev1")

        // The peer's op made it into the log, but as synced — never appears in what this device would push.
        assertTrue(opLog.loadAllOps().any { it.id == "f-peer" })
        assertTrue(opLog.loadUnsyncedOps().none { (_, op) -> op.dev != "dev1" })
    }

    @Test
    fun pushBlobs_uploadsPendingBlobAndThumb_marksUploaded_thenItsOpIsPushed() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null))
        val opLog = FakeOpLogPort()
        opLog.insertLocal(Op.Upsert(EntityType.document, "d1", Hlc(1000, 0, "dev1").toString(), "dev1",
            mapOf("name" to JsonPrimitive("Doc"), "parentId" to JsonNull, "rank" to JsonPrimitive(0L))))
        opLog.insertLocal(Op.Upsert(EntityType.page, "p1", Hlc(1001, 0, "dev1").toString(), "dev1",
            mapOf("docId" to JsonPrimitive("d1"), "blobHash" to JsonPrimitive("hash1"), "rank" to JsonPrimitive(0L))))
        val blobPort = FakeBlobPort()
        blobPort.pages["p1"] = FakeBlobPort.Blob("p1", "d1", 0L, "hash1", bytes = byteArrayOf(1, 2, 3), thumb = byteArrayOf(9))

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1")

        assertTrue(provider.putCalls.any { it.first.contains("hash1") }) // full-res blob uploaded
        assertTrue(provider.putCalls.any { it.first.contains(".scandoc/thumbs/") }) // thumb uploaded
        assertTrue(blobPort.uploadedCalls.contains("p1"))
        assertEquals(1, provider.putSegmentCalls.size) // blob upload cleared the way, op pushed this same run
        assertTrue(String(provider.putSegmentCalls.single().third).contains("\"p1\""))
    }

    @Test
    fun heicBlobUploadAndDownloadUseHeicExtensionWhileThumbStaysJpeg() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val opLog = FakeOpLogPort()
        opLog.insertLocal(Op.Upsert(EntityType.document, "d1", Hlc(1000, 0, "dev1").toString(), "dev1",
            mapOf("name" to JsonPrimitive("Doc"), "parentId" to JsonNull, "rank" to JsonPrimitive(0L))))
        opLog.insertLocal(Op.Upsert(EntityType.page, "p1", Hlc(1001, 0, "dev1").toString(), "dev1",
            mapOf("docId" to JsonPrimitive("d1"), "blobHash" to JsonPrimitive("hash1"),
                "imageFormat" to JsonPrimitive("HEIC"), "rank" to JsonPrimitive(0L))))
        val blobPort = FakeBlobPort()
        blobPort.pages["p1"] = FakeBlobPort.Blob("p1", "d1", 0L, "hash1", byteArrayOf(1, 2, 3), byteArrayOf(9),
            imageFormat = StoredImageFormat.HEIC)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null))
        SyncEngine.runOnce(provider, HlcClock("dev1", trustedClock), trustedClock, store, opLog, blobPort, "dev1")
        assertTrue(provider.putCalls.any { it.first.endsWith("0000~p1~hash1.heic") })
        assertTrue(provider.putCalls.any { it.first == ".scandoc/thumbs/p1~hash1.jpg" })

        // A peer's touch fetches the same HEIC path, not a guessed JPEG path.
        val peerOp = Op.Upsert(EntityType.page, "p1", Hlc(1002, 0, "dev2").toString(), "dev2",
            mapOf("rank" to JsonPrimitive(0L)))
        val ref = SegmentRef("dev2", 1, ".scandoc/log/dev2/000001.jsonl")
        provider.segments[ref] = encodeJsonl(listOf(peerOp)).toByteArray()
        provider.dirtyPaths = listOf(ref.path)
        blobPort.blobFetchTargets["p1"] = PendingBlob("p1", "d1", 0L, "hash1", StoredImageFormat.HEIC)
        SyncEngine.runOnce(provider, HlcClock("dev1", trustedClock), trustedClock, store, opLog, blobPort, "dev1")
        assertTrue(blobPort.fetchedBlobs.any { it.first == "p1" && it.second.contentEquals(byteArrayOf(1, 2, 3)) })
    }

    @Test
    fun pushBlobs_singleBlobFailureDoesNotAbortPull() = runBlocking {
        val provider = FakeSyncProvider()
        val peerRef = SegmentRef(deviceId = "dev2", seq = 1, path = ".scandoc/log/dev2/000001.jsonl")
        provider.segments[peerRef] = encodeJsonl(listOf(fakeUpsert("f-peer", Hlc(3_000_000L, 0, "dev2"), "dev2"))).toByteArray()
        provider.dirtyPaths = listOf(peerRef.path)

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null))
        val opLog = FakeOpLogPort()
        val blobPort = FakeBlobPort()
        blobPort.pages["p1"] = FakeBlobPort.Blob("p1", "d1", 0L, "hash1", bytes = null, thumb = null)
        blobPort.throwOnPageId = "p1" // blobBytes() throws mid-loop

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1")

        assertTrue(opLog.loadAllOps().any { it.id == "f-peer" }) // pull still completed despite the blob failure
        assertTrue(blobPort.uploadedCalls.isEmpty())
    }

    @Test
    fun push_blocksPageOpUntilItsBlobIsUploaded() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null))
        val opLog = FakeOpLogPort()
        // No Document op -> docPaths can't resolve "d1" -> pushBlobs skips it -> stays pending.
        opLog.insertLocal(Op.Upsert(EntityType.page, "p1", Hlc(1000, 0, "dev1").toString(), "dev1",
            mapOf("docId" to JsonPrimitive("d1"), "blobHash" to JsonPrimitive("hash1"))))
        val blobPort = FakeBlobPort()
        blobPort.pages["p1"] = FakeBlobPort.Blob("p1", "d1", 0L, "hash1", bytes = null, thumb = null)

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1")

        assertTrue(provider.putSegmentCalls.isEmpty()) // op held back, nothing pushed this run
        assertEquals(1, opLog.loadUnsyncedOps().size) // stays unsynced, retried automatically next sync
    }

    @Test
    fun push_reorderOnlyOpForStillPendingPageIsNotBlocked() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null))
        val opLog = FakeOpLogPort()
        opLog.insertLocal(Op.Upsert(EntityType.page, "p1", Hlc(1000, 0, "dev1").toString(), "dev1", mapOf("rank" to JsonPrimitive(2L))))
        val blobPort = FakeBlobPort()
        blobPort.pages["p1"] = FakeBlobPort.Blob("p1", "d1", 2L, "hash1", bytes = null, thumb = null) // still pending, but this op carries no blobHash

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1")

        assertEquals(1, provider.putSegmentCalls.size)
        assertTrue(String(provider.putSegmentCalls.single().third).contains("\"p1\""))
    }

    @Test
    fun pull_fetchesThumbOnlyForPagesTouchedThisRun() = runBlocking {
        val provider = FakeSyncProvider()
        val ref = SegmentRef(deviceId = "dev2", seq = 1, path = ".scandoc/log/dev2/000001.jsonl")
        provider.segments[ref] = encodeJsonl(listOf(fakeUpsert("p-touched", Hlc(3_000_000L, 0, "dev2"), "dev2", entity = EntityType.page))).toByteArray()
        provider.dirtyPaths = listOf(ref.path)

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null))
        val opLog = FakeOpLogPort()
        val blobPort = FakeBlobPort()
        blobPort.thumbTargets["p-touched"] = ThumbFetchTarget("hash-touched")
        blobPort.thumbTargets["p-not-touched"] = ThumbFetchTarget("hash-other") // never named by any op this run

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1")

        assertTrue(blobPort.fetchedThumbs.any { it.first == "p-touched" })
        assertFalse(blobPort.fetchedThumbs.any { it.first == "p-not-touched" })
    }

    @Test
    fun pull_fetchesFullBlobEagerlyForTouchedPageUsingPostApplyDocPaths() = runBlocking {
        val provider = FakeSyncProvider()
        val ref = SegmentRef(deviceId = "dev2", seq = 1, path = ".scandoc/log/dev2/000001.jsonl")
        // Document op arrives in the SAME segment as the page op — proves docPaths must be
        // recomputed AFTER apply, not reused from the pre-pull materialize.
        val docOp = Op.Upsert(EntityType.document, "d1", Hlc(1000, 0, "dev2").toString(), "dev2",
            mapOf("name" to JsonPrimitive("Doc"), "parentId" to JsonNull, "rank" to JsonPrimitive(0L)))
        val pageOp = fakeUpsert("p-touched", Hlc(3_000_000L, 0, "dev2"), "dev2", entity = EntityType.page)
        provider.segments[ref] = encodeJsonl(listOf(docOp, pageOp)).toByteArray()
        provider.dirtyPaths = listOf(ref.path)

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null))
        val opLog = FakeOpLogPort()
        val blobPort = FakeBlobPort()
        blobPort.blobFetchTargets["p-touched"] = PendingBlob("p-touched", "d1", 0L, "hash-touched")
        blobPort.blobFetchTargets["p-not-touched"] = PendingBlob("p-not-touched", "d1", 0L, "hash-other")

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1")

        assertTrue(blobPort.fetchedBlobs.any { it.first == "p-touched" })
        assertFalse(blobPort.fetchedBlobs.any { it.first == "p-not-touched" })
    }

    @Test
    fun pushOcrSidecars_uploadsPendingSidecarAndMarksUploaded_unconditionally() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null))
        val opLog = FakeOpLogPort()
        val blobPort = FakeBlobPort()
        blobPort.ocrSidecars["p1"] = FakeBlobPort.OcrSidecar("p1", "ocrhash1", bytes = byteArrayOf(1, 2, 3))

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1")

        assertTrue(provider.putCalls.any { it.first.contains(".scandoc/ocr/ocrhash1.json") })
        assertTrue(blobPort.ocrUploadedCalls.contains("p1"))
    }

    @Test
    fun pull_fetchesOcrSidecarOnlyForPagesTouchedThisRun() = runBlocking {
        val provider = FakeSyncProvider()
        val ref = SegmentRef(deviceId = "dev2", seq = 1, path = ".scandoc/log/dev2/000001.jsonl")
        provider.segments[ref] = encodeJsonl(listOf(fakeUpsert("p-touched", Hlc(3_000_000L, 0, "dev2"), "dev2", entity = EntityType.page))).toByteArray()
        provider.dirtyPaths = listOf(ref.path)

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null))
        val opLog = FakeOpLogPort()
        val blobPort = FakeBlobPort()
        blobPort.ocrFetchTargets["p-touched"] = OcrFetchTarget("ocrhash-touched")
        blobPort.ocrFetchTargets["p-not-touched"] = OcrFetchTarget("ocrhash-other")

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1")

        assertTrue(blobPort.fetchedOcrSidecars.any { it.first == "p-touched" })
        assertFalse(blobPort.fetchedOcrSidecars.any { it.first == "p-not-touched" })
    }

    @Test
    fun bootstrapFromCheckpoint_addsCheckpointedPagesToTouchedAndFetchesThumbsAndBlobs() = runBlocking {
        val provider = FakeSyncProvider()
        val state = MaterializedState(
            entities = mapOf(
                "d1" to MaterializedEntity(
                    entityType = EntityType.document,
                    id = "d1",
                    fields = mapOf("name" to JsonPrimitive("Doc"), "parentId" to JsonNull, "rank" to JsonPrimitive(0L)),
                    fieldHlcs = emptyMap(),
                    deleted = false,
                    deletedHlc = null,
                ),
                "p-ckpt" to MaterializedEntity(
                    entityType = EntityType.page,
                    id = "p-ckpt",
                    fields = mapOf("docId" to JsonPrimitive("d1"), "rank" to JsonPrimitive(0L), "blobHash" to JsonPrimitive("hash-ckpt")),
                    fieldHlcs = emptyMap(),
                    deleted = false,
                    deletedHlc = null,
                ),
            ),
        )
        val checkpoint = CheckpointFile(
            hlc = Hlc(1000, 0, "dev2").toString(),
            seqByDevice = mapOf("dev2" to 1L),
            state = state,
        )
        val checkpointBytes = kotlinx.serialization.json.Json.encodeToString(CheckpointFileDto.serializer(), checkpoint.toDto()).toByteArray()
        provider.files["${CHECKPOINT_PREFIX}0000000001000-0000-dev2.json"] = checkpointBytes
        provider.files[".scandoc/thumbs/hash-ckpt.jpg"] = byteArrayOf(1, 2)
        provider.files["Doc/p0001.jpg"] = byteArrayOf(3, 4)

        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = null, lastHlc = null))
        val opLog = FakeOpLogPort()
        val blobPort = FakeBlobPort()
        blobPort.thumbTargets["p-ckpt"] = ThumbFetchTarget("hash-ckpt")
        blobPort.blobFetchTargets["p-ckpt"] = PendingBlob("p-ckpt", "d1", 0L, "hash-ckpt")

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1")

        assertTrue(blobPort.fetchedThumbs.any { it.first == "p-ckpt" })
        assertTrue(blobPort.fetchedBlobs.any { it.first == "p-ckpt" })
    }

    @Test
    fun routineSyncWithNoNewSegments_fetchesMissingThumbsAndBlobsViaLoadMissingPageIds() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null, lastCheckpointAt = 999L))
        val opLog = FakeOpLogPort()
        opLog.recordIncomingOps(
            listOf(
                Op.Upsert(
                    EntityType.document,
                    "d1",
                    Hlc(500, 0, "dev2").toString(),
                    "dev2",
                    mapOf("name" to JsonPrimitive("Doc"), "parentId" to JsonNull, "rank" to JsonPrimitive(0L)),
                ),
                Op.Upsert(
                    EntityType.page,
                    "p-missing",
                    Hlc(600, 0, "dev2").toString(),
                    "dev2",
                    mapOf("docId" to JsonPrimitive("d1"), "rank" to JsonPrimitive(0L), "blobHash" to JsonPrimitive("hash-missing")),
                ),
            ),
        )
        provider.files[".scandoc/thumbs/hash-missing.jpg"] = byteArrayOf(5, 6)
        provider.files["Doc/p0001.jpg"] = byteArrayOf(7, 8)

        val blobPort = FakeBlobPort()
        blobPort.missingPageIds = listOf("p-missing")
        blobPort.thumbTargets["p-missing"] = ThumbFetchTarget("hash-missing")
        blobPort.blobFetchTargets["p-missing"] = PendingBlob("p-missing", "d1", 0L, "hash-missing")

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1")

        assertTrue(blobPort.fetchedThumbs.any { it.first == "p-missing" })
        assertTrue(blobPort.fetchedBlobs.any { it.first == "p-missing" })
    }

    @Test
    fun push_holdsBackOcrHashOpWhenOcrSidecarPending() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null, lastCheckpointAt = 999L))
        val opLog = FakeOpLogPort()
        opLog.insertLocal(
            Op.Upsert(
                EntityType.page,
                "p1",
                Hlc(100, 0, "dev1").toString(),
                "dev1",
                mapOf("ocrHash" to JsonPrimitive("ocr-abc")),
            ),
        )
        opLog.insertLocal(
            Op.Upsert(
                EntityType.page,
                "p2",
                Hlc(101, 0, "dev1").toString(),
                "dev1",
                mapOf("rank" to JsonPrimitive(2L)),
            ),
        )
        val blobPort = FakeBlobPort()
        blobPort.ocrSidecars["p1"] = FakeBlobPort.OcrSidecar("p1", "ocr-abc", bytes = null)
        // Leave ocrSidecarBytes null so pushOcrSidecars skips marking p1 uploaded.

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1")

        assertEquals(1, provider.putSegmentCalls.size)
        val pushedOps = decodeJsonl(String(provider.putSegmentCalls.single().third, Charsets.UTF_8))
        assertEquals(listOf("p2"), pushedOps.map { it.id })
        assertEquals(listOf("p1"), opLog.loadUnsyncedOps().map { it.second.id })
    }

    @Test
    fun runOnce_reportsPerDocProgressAndSubPhaseDownloadCounts() = runBlocking {
        val provider = FakeSyncProvider()
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null, lastCheckpointAt = 999L))
        val opLog = FakeOpLogPort()
        opLog.recordIncomingOps(
            listOf(
                Op.Upsert(
                    EntityType.document,
                    "d1",
                    Hlc(500, 0, "dev2").toString(),
                    "dev2",
                    mapOf("name" to JsonPrimitive("Doc"), "parentId" to JsonNull, "rank" to JsonPrimitive(0L)),
                ),
                Op.Upsert(
                    EntityType.page,
                    "p1",
                    Hlc(600, 0, "dev2").toString(),
                    "dev2",
                    mapOf("docId" to JsonPrimitive("d1"), "rank" to JsonPrimitive(0L), "blobHash" to JsonPrimitive("h1")),
                ),
            ),
        )
        val blobPort = FakeBlobPort()
        blobPort.missingPageIds = listOf("p1")
        blobPort.thumbTargets["p1"] = ThumbFetchTarget("h1")
        blobPort.blobFetchTargets["p1"] = PendingBlob("p1", "d1", 0L, "h1")
        val phases = mutableListOf<Triple<String, Int, Int>>()
        val docSnapshots = mutableListOf<Map<String, Float>>()

        SyncEngine.runOnce(
            provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1",
            isManual = true,
            onProgress = { phase, done, total -> phases += Triple(phase, done, total) },
            onDocProgress = { docSnapshots += it },
        )

        assertTrue(phases.any { it.first == "Downloading thumbnails" && it.third == 1 })
        assertTrue(phases.any { it.first == "Downloading pages" && it.third == 1 })
        assertTrue(docSnapshots.any { it["d1"] == 1f })
    }

    @Test
    fun fetchOcrSidecars_clearsMissingOcrHashOn404Gone() = runBlocking {
        val provider = FakeSyncProvider()
        provider.gonePaths += ".scandoc/ocr/${buildOcrSidecarFileName("deadbeef")}"
        val trustedClock = TrustedClock(FakeDeviceClock(wallClockMillis = 1000L))
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null, lastCheckpointAt = 999L))
        val opLog = FakeOpLogPort()
        opLog.recordIncomingOps(
            listOf(
                Op.Upsert(
                    EntityType.document,
                    "d1",
                    Hlc(500, 0, "dev2").toString(),
                    "dev2",
                    mapOf("name" to JsonPrimitive("Doc"), "parentId" to JsonNull, "rank" to JsonPrimitive(0L)),
                ),
                Op.Upsert(
                    EntityType.page,
                    "p-missing-ocr",
                    Hlc(600, 0, "dev2").toString(),
                    "dev2",
                    mapOf("docId" to JsonPrimitive("d1"), "rank" to JsonPrimitive(0L), "blobHash" to JsonPrimitive("h1"), "ocrHash" to JsonPrimitive("deadbeef")),
                ),
            ),
        )
        val blobPort = FakeBlobPort()
        blobPort.missingPageIds = listOf("p-missing-ocr")
        blobPort.ocrFetchTargets["p-missing-ocr"] = OcrFetchTarget("deadbeef")

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1", isManual = true)

        assertEquals(listOf("p-missing-ocr"), blobPort.clearedMissingOcrHashes)
        assertTrue(blobPort.fetchedOcrSidecars.isEmpty())
    }

    @Test
    fun manualSync_refreshesDeviceRegistryWithinTtl() = runBlocking {
        val provider = FakeSyncProvider()
        val clock = FakeDeviceClock(wallClockMillis = 10_000L)
        val trustedClock = TrustedClock(clock)
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null, lastCheckpointAt = 10_000L))
        val opLog = FakeOpLogPort()
        val blobPort = FakeBlobPort()

        // First auto sync seeds lastDeviceRegistrySync[provider] = 10_000L.
        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1", isManual = false)
        assertEquals(1, provider.putDeviceInfoCalls)
        assertEquals(1, provider.listDevicesCalls)

        // Second auto sync 60s later (within 15 min TTL) skips device registry.
        clock.wallClockMillis = 70_000L
        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1", isManual = false)
        assertEquals(1, provider.putDeviceInfoCalls)
        assertEquals(1, provider.listDevicesCalls)

        // Manual sync 60s later (still within 15 min TTL) forces refresh.
        clock.wallClockMillis = 130_000L
        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1", isManual = true)
        assertEquals(2, provider.putDeviceInfoCalls)
        assertEquals(2, provider.listDevicesCalls)
    }

    @Test
    fun autoSync_refreshesDeviceRegistryWhenDevicesDirtyPathArrives() = runBlocking {
        val provider = FakeSyncProvider()
        val clock = FakeDeviceClock(wallClockMillis = 10_000L)
        val trustedClock = TrustedClock(clock)
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null, lastCheckpointAt = 10_000L))
        val opLog = FakeOpLogPort()
        val blobPort = FakeBlobPort()

        // Seed lastDeviceRegistrySync[provider] = 10_000L.
        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1", isManual = false)
        assertEquals(1, provider.listDevicesCalls)

        // Auto sync within 15 min TTL with a peer device.json dirty path refreshes read-only (does not re-publish own device info).
        clock.wallClockMillis = 70_000L
        provider.dirtyPaths = listOf(".scandoc/devices/peer-2.json")
        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1", isManual = false)
        assertEquals(2, provider.listDevicesCalls)
        assertEquals(1, provider.putDeviceInfoCalls)

        // Dirty path for this device's own device.json must NOT trigger a refresh loop.
        clock.wallClockMillis = 130_000L
        provider.dirtyPaths = listOf(".scandoc/devices/dev1.json")
        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1", isManual = false)
        assertEquals(2, provider.listDevicesCalls)
        assertEquals(1, provider.putDeviceInfoCalls)
    }

    @Test
    fun syncDeviceRegistry_autoDeletesStalePeersAndKeepsRecentAndSelf() = runBlocking {
        val now = 20L * DAY_MILLIS
        val staleAt = now - 8L * DAY_MILLIS
        val recentAt = now - 2L * DAY_MILLIS
        val provider = FakeSyncProvider()
        provider.devices = listOf(
            DeviceInfo("dev1", """{"displayName":"This Phone","lastActiveAtMillis":$staleAt}""".toByteArray()),
            DeviceInfo("peer-stale", """{"displayName":"Old Phone","lastActiveAtMillis":$staleAt}""".toByteArray()),
            DeviceInfo("peer-recent", """{"displayName":"Active Tablet","lastActiveAtMillis":$recentAt}""".toByteArray()),
        )
        val clock = FakeDeviceClock(wallClockMillis = now)
        val trustedClock = TrustedClock(clock)
        val hlcClock = HlcClock("dev1", trustedClock)
        val store = metaStore(SyncState(cursor = "c0", lastHlc = null, lastCheckpointAt = now))
        val opLog = FakeOpLogPort()
        opLog.recordDeviceInfo("peer-stale", "Old Phone", isThisDevice = false, lastActiveAtMillis = staleAt)
        val blobPort = FakeBlobPort()

        SyncEngine.runOnce(provider, hlcClock, trustedClock, store, opLog, blobPort, "dev1", isManual = true)

        assertEquals(listOf("peer-stale"), provider.deletedDeviceInfoIds)
        assertFalse("peer-stale" in opLog.devices)
        assertTrue("peer-recent" in opLog.devices)
        assertTrue("dev1" in opLog.devices)
    }
}
