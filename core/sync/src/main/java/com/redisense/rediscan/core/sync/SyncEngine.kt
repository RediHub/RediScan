package com.redisense.rediscan.core.sync

import android.util.Log
import com.redisense.rediscan.core.storage.buildOcrSidecarFileName
import com.redisense.rediscan.core.storage.buildPageFileName
import com.redisense.rediscan.core.storage.StoredImageFormat
import com.redisense.rediscan.core.storage.buildSignatureFileName
import com.redisense.rediscan.core.storage.buildThumbFileName
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Persisted sync state (SPEC.md §11's `Meta` table). `:core:sync` can't
 * depend on `:core:data` — `:core:data -> :core:sync` (repository emitting
 * ops) is the real direction, and the reverse edge would cycle — so
 * persistence is caller-supplied, the same lambda/interface-injection
 * pattern [TrustedClock] already uses for its own anchor.
 */
data class SyncState(
    val cursor: String?,
    val lastHlc: String?,
    val lastPushedSeq: Long = 0,
    // SPEC.md §11 checkpoint — last time THIS device wrote one, gating the write to roughly
    // daily rather than every sync. Trusted-clock millis, same clock the checkpoint's own HLC
    // embeds, not wall-clock.
    val lastCheckpointAt: Long? = null,
)

interface SyncMetaStore {
    suspend fun load(): SyncState
    suspend fun save(state: SyncState)
}

/**
 * Caller-supplied bridge into `:core:data`'s `OpLogDao`/Materializer-apply —
 * same reasoning as [SyncMetaStore]. `recordIncomingOps` MUST persist with
 * synced=true: `OpLogDao.getUnsynced()` has no `dev` filter, so inserting a
 * pulled remote op as unsynced would get it re-uploaded under THIS
 * device's segment path on the next push, silently misattributing a
 * peer's edit (violates SPEC §1 invariant I1, single-writer-per-device-log).
 */
interface OpLogPort {
    suspend fun loadUnsyncedOps(): List<Pair<Long, Op>>
    suspend fun markSynced(seqs: List<Long>)
    suspend fun recordIncomingOps(ops: List<Op>)
    suspend fun loadAllOps(): List<Op>
    suspend fun apply(state: MaterializedState)

    // SPEC.md §11 checkpoint — the highest remote segment seq seen per peer, durable across
    // syncs. [recordSegmentSeq] is a max-merge (never lowers an existing value); a checkpoint's
    // seqByDevice map is built from [loadPeerSegmentSeqs] at write time.
    suspend fun recordSegmentSeq(deviceId: String, seq: Long)
    suspend fun loadPeerSegmentSeqs(): Map<String, Long>

    /** Devices screen — one row per device seen via [SyncProvider.listDevices], including this device itself. */
    suspend fun recordDeviceInfo(deviceId: String, displayName: String, isThisDevice: Boolean, lastActiveAtMillis: Long)

    /** Removes a device row locally (e.g. stale 7-day cleanup or manual removal on Devices screen). */
    suspend fun deleteDeviceInfo(deviceId: String) {}
}

/** A page whose current [blobHash] hasn't been durably uploaded by this device yet (SPEC I4). */
data class PendingBlob(val pageId: String, val docId: String, val rank: Long, val blobHash: String,
    val imageFormat: StoredImageFormat = StoredImageFormat.JPEG)

/** What a peer-pulled page needs fetched for its thumbnail to render — [blobHash] names the remote thumb file. */
data class ThumbFetchTarget(val blobHash: String)

/** A page whose current [ocrHash] sidecar hasn't been durably uploaded by this device yet — SPEC.md §9. */
data class PendingOcrSidecar(val pageId: String, val ocrHash: String)

/** A signature asset whose PNG blob needs pushing (not yet uploaded) or fetching (not yet local). */
data class PendingSignatureBlob(val signatureId: String, val blobHash: String)

/** What a peer-pulled page needs fetched for its OCR sidecar to populate search locally — [ocrHash] names the remote sidecar file. */
data class OcrFetchTarget(val ocrHash: String)

/**
 * Caller-supplied bridge into `:core:data`'s Page bytes/flags — same
 * reasoning as [OpLogPort]. [loadPendingBlobs] returns lightweight
 * descriptors only (no bytes) so a large backlog sweep never holds many
 * multi-MB JPEGs in memory at once; bytes are read one page at a time via
 * [blobBytes]/[thumbBytes] inside the push loop.
 */
interface BlobPort {
    suspend fun loadPendingBlobs(): List<PendingBlob>
    suspend fun blobBytes(pageId: String): ByteArray?
    suspend fun thumbBytes(pageId: String): ByteArray?
    suspend fun markBlobUploaded(pageId: String, expectedBlobHash: String)
    suspend fun needsThumbFetch(pageId: String): ThumbFetchTarget?
    suspend fun recordFetchedThumb(pageId: String, bytes: ByteArray)
    /** Returns a descriptor if [pageId]'s full-res blob isn't on this device yet (peer-only page). */
    suspend fun needsBlobFetch(pageId: String): PendingBlob?
    suspend fun recordFetchedBlob(pageId: String, bytes: ByteArray)
    /** Returns IDs of live local pages still missing their thumb, full-res blob, or OCR sidecar. */
    suspend fun loadMissingPageIds(): List<String> = emptyList()

    // OCR sidecars — SPEC.md §9. Pushed eagerly (unlike the full-res blob's lazy-on-open
    // fallback): sidecars are KB-sized, and instant cross-device search depends on them
    // actually reaching peers, not sitting behind an open-this-page trigger.
    suspend fun loadPendingOcrSidecars(): List<PendingOcrSidecar>
    suspend fun ocrSidecarBytes(pageId: String): ByteArray?
    suspend fun markOcrSidecarUploaded(pageId: String, expectedOcrHash: String)
    suspend fun needsOcrSidecarFetch(pageId: String): OcrFetchTarget?
    suspend fun recordFetchedOcrSidecar(pageId: String, bytes: ByteArray)
    /** Clears a missing/404 OCR hash so on-device ML Kit re-OCRs the page and uploads a fresh sidecar. */
    suspend fun clearMissingOcrHash(pageId: String) {}

    // Signature library blobs — small, eager, unconditional, flat-path, same shape as the OCR
    // sidecar block above (not Page's I4-gated/path-resolved shape). Fetch is a full sweep, not
    // scoped to "touched" ids, since there's no equivalent "touched pages" signal for signatures
    // and a user's signature library is small.
    suspend fun loadPendingSignatureBlobs(): List<PendingSignatureBlob>
    suspend fun signatureBlobBytes(signatureId: String): ByteArray?
    suspend fun markSignatureBlobUploaded(signatureId: String, expectedBlobHash: String)
    suspend fun signaturesNeedingBlobFetch(): List<PendingSignatureBlob>
    suspend fun recordFetchedSignatureBlob(signatureId: String, bytes: ByteArray)

    // Remote cleanup for permanently-purged pages (blob/thumb/OCR sidecar) — queued at purge
    // time, drained by SyncEngine.pushRemoteDeletes each run. Paths are full remote-relative,
    // already resolved at enqueue time (see PendingRemoteDeleteEntity kdoc for why).
    suspend fun loadPendingRemoteDeletes(): List<PendingRemoteDelete>
    suspend fun clearRemoteDelete(path: String, createdAt: Long)

    // Remote rename/reparent queue — a folder/document rename only ever relocated the LOCAL SAF
    // dir until this batch; queued by ScanLibraryRepository on the originating device, drained by
    // SyncEngine's `pushRemoteMoves` each run, BEFORE any content push.
    suspend fun loadPendingRemoteMoves(): List<PendingRemoteMove>
    suspend fun clearRemoteMove(fromPath: String, createdAt: Long)

    // Remote trash/untrash queue — the app's own soft-delete and restore-from-Trash, reflected
    // onto the remote via SyncProvider.trash. Drained by SyncEngine's `pushRemoteTrash`.
    suspend fun loadPendingRemoteTrash(): List<PendingRemoteTrash>
    suspend fun clearRemoteTrash(path: String, createdAt: Long)
}

data class PendingRemoteDelete(val path: String, val createdAt: Long = 0L)

data class PendingRemoteMove(val fromPath: String, val toPath: String, val createdAt: Long = 0L)

data class PendingRemoteTrash(val path: String, val trashed: Boolean, val createdAt: Long = 0L)

/**
 * SPEC.md §10.3's provider-agnostic sync loop: seed HLC → calibrate
 * [TrustedClock] → bootstrap full history (first sync ever, cursor == null
 * — Drive's `pollChanges` is delta-only and structurally can't bootstrap a
 * fresh device, SPEC §11) → materialize (early, for path resolution) →
 * push pending blobs (best-effort per-page, I4) → push local unsynced ops
 * (I4-filtered — a page whose blob is still pending holds its op back) →
 * pull (routine, `CursorDead` retry, skip own-device segments, poison-
 * filter) → `Materializer.materialize` + apply into Room via [OpLogPort] →
 * eager thumbnail + full-blob fetch for pages touched by this run's pull →
 * persist cursor/lastHlc/lastPushedSeq.
 */
/**
 * "Done of total" for the status line — total only ever grows (each push/fetch stage adds its own
 * item count right before it starts), done increments per item regardless of hit/skip/failure, so
 * the bar always reaches 100% by the run's end instead of stalling on an item that turned out to
 * need no work. Single-coroutine use only (runOnce has no concurrent stages) — no synchronization.
 */
/** [phase] is a short human-readable label (e.g. "Uploading") — debugging aid, SyncStatusLine shows it verbatim. */
private class SyncProgressTracker(private val onProgress: suspend (phase: String, done: Int, total: Int) -> Unit) {
    @Volatile private var phase = "Connecting"
    private val done = AtomicInteger(0)
    private val total = AtomicInteger(0)
    // Counts are phase-scoped, not a running total across the whole sync — "Uploading 3 of 12"
    // reads better than a single counter spanning unrelated phases (upload count then download count).
    suspend fun setPhase(name: String) {
        phase = name
        done.set(0)
        total.set(0)
        onProgress(phase, 0, 0)
    }
    suspend fun addToTotal(n: Int) {
        val t = total.addAndGet(n)
        onProgress(phase, done.get(), t)
    }
    suspend fun tick() {
        val d = done.incrementAndGet()
        onProgress(phase, d, total.get())
    }
}

private class DocProgressTracker(private val onDocProgress: (Map<String, Float>) -> Unit) {
    private val lock = Any()
    private val doneByDoc = HashMap<String, Int>()
    private val totalByDoc = HashMap<String, Int>()

    fun registerBatch(docIds: List<String>) {
        if (docIds.isEmpty()) return
        val snapshot = synchronized(lock) {
            for (docId in docIds) {
                totalByDoc[docId] = (totalByDoc[docId] ?: 0) + 1
                doneByDoc.putIfAbsent(docId, 0)
            }
            snapshotLocked()
        }
        onDocProgress(snapshot)
    }

    fun tick(docId: String) {
        val snapshot = synchronized(lock) {
            doneByDoc[docId] = (doneByDoc[docId] ?: 0) + 1
            snapshotLocked()
        }
        onDocProgress(snapshot)
    }

    private fun snapshotLocked(): Map<String, Float> =
        totalByDoc.mapNotNull { (docId, total) ->
            if (total <= 0) null else docId to ((doneByDoc[docId] ?: 0).toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }.toMap()
}

object SyncEngine {
    suspend fun runOnce(
        provider: SyncProvider,
        hlcClock: HlcClock,
        trustedClock: TrustedClock,
        metaStore: SyncMetaStore,
        opLog: OpLogPort,
        blobPort: BlobPort,
        deviceId: String,
        deviceDisplayName: String = deviceId,
        deviceType: String = "phone",
        isManual: Boolean = false,
        onProgress: suspend (phase: String, done: Int, total: Int) -> Unit = { _, _, _ -> },
        onDocProgress: (Map<String, Float>) -> Unit = {},
    ) {
        val tracker = SyncProgressTracker(onProgress)
        val docTracker = DocProgressTracker(onDocProgress)
        tracker.setPhase("Connecting")
        logD("runOnce: start")
        val state = metaStore.load()
        hlcClock.ensureSeeded { state.lastHlc?.let(Hlc::parse) }
        val isFirstSyncEver = state.cursor == null
        val wallNow = System.currentTimeMillis()
        val lastServerTime = synchronized(lastServerTimeSync) { lastServerTimeSync[provider] }
        if (isFirstSyncEver || lastServerTime == null || wallNow - lastServerTime >= SERVER_TIME_TTL_MILLIS) {
            // ponytail: no real RTT measurement this batch — 0ms correction, tighten if drift matters in practice.
            provider.serverTime()?.let {
                trustedClock.observe(it, rttMillis = 0L)
                synchronized(lastServerTimeSync) { lastServerTimeSync[provider] = wallNow }
            }
        }

        syncDeviceRegistry(provider, opLog, tracker, deviceId, deviceDisplayName, deviceType, trustedClock.now(), force = isFirstSyncEver || isManual)
        logD("runOnce: device registry synced, cursor=${state.cursor}")

        val touchedPageIds = mutableSetOf<String>()

        val bootstrap = if (isFirstSyncEver) {
            tracker.setPhase("Setting up this device")
            logD("runOnce: bootstrapping (first sync ever)")
            bootstrapFromPeers(provider, hlcClock, trustedClock, opLog, deviceId, touchedPageIds).also {
                logD("runOnce: bootstrap done")
            }
        } else {
            BootstrapResult(checkpoint = null, neverSeededHistoryOps = emptyList())
        }
        // Empty when no checkpoint was involved this run — Materializer.materialize(ops, empty
        // seed) is definitionally identical to the unseeded call (MaterializerSeedPropertyTest's
        // empty-seed identity case), so routine syncs are byte-for-byte unaffected.
        val bootstrapSeed = bootstrap.checkpoint?.state ?: MaterializedState(emptyMap())

        // Early materialize — pure, side-effect-free — only needed when there are pending blobs
        // whose Folder/Document paths must be resolved before upload.
        val pendingBlobs = blobPort.loadPendingBlobs()
        val docPaths = if (pendingBlobs.isNotEmpty()) {
            PathReconciler.computePaths(
                Materializer.materialize(opLog.loadAllOps() + bootstrap.neverSeededHistoryOps, seed = bootstrapSeed),
            )
        } else {
            emptyMap()
        }
        tracker.setPhase("Uploading")
        // Before any content push — see pushRemoteMoves' kdoc for why the order matters.
        logD("runOnce: pushing remote moves")
        pushRemoteMoves(provider, blobPort, tracker)
        // Same "before any content push" reasoning as the moves above, for the untrash half in
        // particular: a restored document's remote folder must be live again before pushBlobs
        // resolves a path under it, or resolveOrCreate's trashed=false query sees nothing and
        // creates a duplicate live folder alongside the still-trashed original.
        logD("runOnce: pushing remote trash/untrash")
        pushRemoteTrash(provider, blobPort, tracker)
        logD("runOnce: pushing blobs")
        pushBlobs(provider, blobPort, pendingBlobs, docPaths, tracker, docTracker)
        logD("runOnce: pushing OCR sidecars")
        pushOcrSidecars(provider, blobPort, tracker)
        logD("runOnce: pushing signature blobs")
        pushSignatureBlobs(provider, blobPort, tracker)

        tracker.setPhase("Cleaning up")
        logD("runOnce: pushing pending remote deletes")
        pushRemoteDeletes(provider, blobPort, tracker)

        tracker.setPhase("Publishing changes")
        logD("runOnce: pushing op log segment")
        val lastPushedSeq = push(provider, opLog, blobPort, metaStore, state, deviceId, state.lastPushedSeq)

        tracker.setPhase("Checking for updates")
        logD("runOnce: polling changes")
        val cursor = state.cursor ?: provider.initialCursor()
        // RESET_CURSOR (SPEC §10.4): a 410 means the stored cursor is dead server-side —
        // catch up missed peer segments from durable per-peer seq watermarks before resetting
        // to a fresh initialCursor().
        val extraCursorDeadRefs = mutableListOf<SegmentRef>()
        val batch = try {
            provider.pollChanges(cursor)
        } catch (e: SyncError.CursorDead) {
            logW("runOnce: cursor dead, catching up peer segments then resetting")
            val peerSeqs = opLog.loadPeerSegmentSeqs()
            for (peer in provider.listPeers()) {
                if (peer == deviceId) continue
                extraCursorDeadRefs += provider.listSegments(peer, afterSeq = peerSeqs[peer] ?: 0L)
            }
            provider.pollChanges(provider.initialCursor())
        }
        logD("runOnce: pollChanges returned ${batch.dirtyPaths.size} dirty paths")
        val ownDevicePath = ".scandoc/devices/$deviceId.json"
        val peerDeviceChanged = batch.dirtyPaths.any {
            it.startsWith(".scandoc/devices/") && it != ownDevicePath
        }
        if (!isFirstSyncEver && !isManual && peerDeviceChanged) {
            syncDeviceRegistry(
                provider, opLog, tracker, deviceId, deviceDisplayName, deviceType,
                trustedClock.now(), force = true, publishOwn = false,
            )
        }

        tracker.setPhase("Downloading changes")
        val incomingRefs = (batch.dirtyPaths.mapNotNull { path ->
            parseSegmentRef(path)?.takeIf { it.deviceId != deviceId } // own ops are already in the log from origination
        } + extraCursorDeadRefs).distinctBy { it.deviceId to it.seq }
        tracker.addToTotal(incomingRefs.size)
        // Bytes fetched concurrently (network-bound, order-independent); HLC/op-log mutation
        // stays sequential in the original dirtyPaths order below — that ordering is load-bearing.
        // Per-ref best-effort, unlike a bare awaitAll(): one peer's segment throwing (transient
        // network blip, a 404 mid-flight) used to abort the whole run before metaStore.save() —
        // silently reprocessing the SAME cursor+batch forever, never making progress even on
        // segments that fetched fine. Any failure here holds the cursor back (see metaStore.save
        // below) so the failed segment is retried next run instead of being skipped past.
        var anySegmentFetchFailed = false
        val segmentSem = Semaphore(CONCURRENCY)
        val fetchedSegments = coroutineScope {
            incomingRefs.map { ref ->
                async {
                    segmentSem.withPermit {
                        try {
                            ref to provider.getSegment(ref)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Broader than SyncError on purpose — a raw network failure (no
                            // connectivity, DNS, timeout) surfaces as a bare IOException straight out
                            // of OkHttp, not a SyncError; either kind must stay best-effort here.
                            logW("runOnce: failed to fetch segment $ref: ${e.message}", e)
                            anySegmentFetchFailed = true
                            null
                        }
                    }
                }
            }.awaitAll()
        }.filterNotNull()
        for ((ref, bytes) in fetchedSegments) {
            recordSegment(trustedClock, hlcClock, opLog, ref, bytes, touchedPageIds)
            tracker.tick()
        }
        logD("runOnce: recorded segments, touchedPageIds=${touchedPageIds.size}")

        val now = trustedClock.now()
        val checkpointDue = now - (state.lastCheckpointAt ?: 0L) > CHECKPOINT_INTERVAL_MILLIS
        val finalState = if (isFirstSyncEver || fetchedSegments.isNotEmpty() || checkpointDue) {
            Materializer.materialize(opLog.loadAllOps() + bootstrap.neverSeededHistoryOps, seed = bootstrapSeed).also {
                opLog.apply(it)
                logD("runOnce: materialized + applied final state")
            }
        } else {
            null
        }

        // Persist nextCursor immediately once segments are recorded and materialized, before
        // potentially long thumb/blob/OCR downloads, so an interruption mid-transfer never forces
        // the next sync to re-poll the old cursor and re-download already-applied segments.
        if (!anySegmentFetchFailed) {
            metaStore.save(
                SyncState(
                    cursor = batch.nextCursor,
                    lastHlc = hlcClock.last.toString(),
                    lastPushedSeq = lastPushedSeq,
                    lastCheckpointAt = state.lastCheckpointAt,
                ),
            )
        }

        // SPEC §10.3 step 4 / §11 step 6 — "fetch thumbnails eagerly," named twice, not optional.
        // Full-res blobs fetched eagerly too (not just on open) so a restored/bootstrapped
        // device's library is immediately usable, not just its thumbnails.
        // Scoped to pages touched by THIS run's pull only — a new device's library must render
        // in seconds, not after a full-library sweep.
        val lastSweep = synchronized(lastMissingSweep) { lastMissingSweep[provider] }
        val ranMissingSweep = isFirstSyncEver || isManual || lastSweep == null || now - lastSweep >= MISSING_SWEEP_TTL_MILLIS
        if (ranMissingSweep) {
            touchedPageIds.addAll(blobPort.loadMissingPageIds())
        }
        var anyTransferFailed = false
        try {
            val thumbTargets = touchedPageIds.mapNotNull { pageId -> blobPort.needsThumbFetch(pageId)?.let { pageId to it } }
            if (thumbTargets.isNotEmpty()) {
                tracker.setPhase("Downloading thumbnails")
                if (fetchThumbsForTouchedPages(provider, blobPort, thumbTargets, tracker)) {
                    anyTransferFailed = true
                }
            }
            logD("runOnce: fetched thumbs")
            val blobTargets = touchedPageIds.mapNotNull { pageId -> blobPort.needsBlobFetch(pageId)?.let { pageId to it } }
            val fetchDocPaths = if (blobTargets.isNotEmpty()) {
                val fetchState = finalState
                    ?: Materializer.materialize(opLog.loadAllOps() + bootstrap.neverSeededHistoryOps, seed = bootstrapSeed)
                PathReconciler.computePaths(fetchState)
            } else {
                emptyMap()
            }
            val resolvableBlobTargets = blobTargets.filter { (_, pending) -> fetchDocPaths[pending.docId] != null }
            if (resolvableBlobTargets.isNotEmpty()) {
                tracker.setPhase("Downloading pages")
                if (fetchBlobsForTouchedPages(provider, blobPort, resolvableBlobTargets, fetchDocPaths, tracker, docTracker)) {
                    anyTransferFailed = true
                }
            }
            logD("runOnce: fetched blobs")
            val ocrTargets = touchedPageIds.mapNotNull { pageId -> blobPort.needsOcrSidecarFetch(pageId)?.let { pageId to it } }
            if (ocrTargets.isNotEmpty()) {
                tracker.setPhase("Downloading OCR")
                if (fetchOcrSidecarsForTouchedPages(provider, blobPort, ocrTargets, tracker)) {
                    anyTransferFailed = true
                }
            }
        } catch (e: CancellationException) {
            synchronized(lastMissingSweep) { lastMissingSweep.remove(provider) }
            throw e
        }
        if (anyTransferFailed) {
            synchronized(lastMissingSweep) { lastMissingSweep.remove(provider) }
        } else if (ranMissingSweep) {
            synchronized(lastMissingSweep) { lastMissingSweep[provider] = now }
        }
        val sigTargets = blobPort.signaturesNeedingBlobFetch()
        if (sigTargets.isNotEmpty()) {
            tracker.setPhase("Downloading signatures")
            fetchPendingSignatureBlobs(provider, blobPort, sigTargets, tracker)
        }
        logD("runOnce: fetched OCR sidecars + signature blobs")

        // SPEC.md §11 checkpoint — gated to roughly daily, piggybacked on whichever trigger
        // happens to run when it's due. Every device sweeps independently; see writeCheckpoint's
        // own kdoc for why that's safe.
        val lastCheckpointAt = if (checkpointDue && finalState != null) {
            tracker.setPhase("Finishing up")
            logD("runOnce: writing checkpoint + gc sweep")
            writeCheckpoint(provider, opLog, deviceId, lastPushedSeq, hlcClock, finalState)
            gcSweep(provider, now)
            now
        } else {
            state.lastCheckpointAt
        }

        // A failed segment fetch keeps the OLD cursor so the next run's pollChanges(cursor)
        // reports the same dirty paths again — re-applying the ones that already succeeded is
        // a harmless no-op (same ops, same HLC), and it's the only way the failed one ever gets
        // another shot, since pollChanges's Drive/WebDAV cursor is a one-way "since" pointer.
        metaStore.save(
            SyncState(
                cursor = if (anySegmentFetchFailed) state.cursor else batch.nextCursor,
                lastHlc = hlcClock.last.toString(), lastPushedSeq = lastPushedSeq,
                lastCheckpointAt = lastCheckpointAt,
            ),
        )
        logD("runOnce: done, nextCursor ${if (anySegmentFetchFailed) "held back (segment fetch failed)" else "saved"}")
    }

    private const val TAG = "SyncEngine"
    private const val CONCURRENCY = 8
    private const val SMALL_FILE_CONCURRENCY = 12
    private const val DEVICE_REGISTRY_TTL_MILLIS = 15L * 60 * 1000
    internal const val STALE_DEVICE_TTL_MILLIS = 7L * 24 * 60 * 60 * 1000L
    private const val SERVER_TIME_TTL_MILLIS = 30L * 60 * 1000
    private const val MISSING_SWEEP_TTL_MILLIS = 15L * 60 * 1000
    private val lastDeviceRegistrySync = WeakHashMap<SyncProvider, Long>()
    private val lastServerTimeSync = WeakHashMap<SyncProvider, Long>()
    private val lastMissingSweep = WeakHashMap<SyncProvider, Long>()

    private fun logD(msg: String) {
        try {
            Log.d(TAG, msg)
        } catch (_: RuntimeException) {
            // Pure JVM unit tests don't mock android.util.Log
        }
    }

    private fun logW(msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.w(TAG, msg, t) else Log.w(TAG, msg)
        } catch (_: RuntimeException) {
            // Pure JVM unit tests don't mock android.util.Log
        }
    }

    /**
     * Devices screen — publishes this device's own [DeviceInfoPayload] (name + freshness
     * timestamp) then reads every device's, throttled per provider instance to once per 15 min
     * (always runs on first sync or fresh provider instance).
     */
    private suspend fun syncDeviceRegistry(
        provider: SyncProvider, opLog: OpLogPort, tracker: SyncProgressTracker, deviceId: String, displayName: String, deviceType: String, now: Long, force: Boolean,
        publishOwn: Boolean = true,
    ) {
        val lastRun = synchronized(lastDeviceRegistrySync) { lastDeviceRegistrySync[provider] }
        if (!force && lastRun != null && now - lastRun < DEVICE_REGISTRY_TTL_MILLIS) return
        tracker.setPhase("Checking devices")
        if (publishOwn) {
            try {
                val json = checkpointJson.encodeToString(DeviceInfoPayload.serializer(), DeviceInfoPayload(displayName, now, deviceType))
                provider.putDeviceInfo(deviceId, json.toByteArray(Charsets.UTF_8))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logW("syncDeviceRegistry: failed to publish device info: ${e.message}", e)
            }
        }
        val devices = try {
            withTimeoutOrNull(DEVICE_REGISTRY_TIMEOUT_MILLIS) {
                provider.listDevices()
            } ?: run {
                logW("syncDeviceRegistry: listDevices timed out after ${DEVICE_REGISTRY_TIMEOUT_MILLIS}ms — continuing sync")
                return
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logW("syncDeviceRegistry: failed to list devices: ${e.message}", e)
            return
        }
        for (info in devices) {
            val payload = try {
                checkpointJson.decodeFromString(DeviceInfoPayload.serializer(), String(info.json, Charsets.UTF_8))
            } catch (e: Exception) {
                continue // malformed/foreign payload — skip, not fatal
            }
            val isThisDevice = info.deviceId == deviceId
            val isStale = !isThisDevice &&
                payload.lastActiveAtMillis > 0L &&
                (now - payload.lastActiveAtMillis) > STALE_DEVICE_TTL_MILLIS
            if (isStale) {
                try {
                    provider.deleteDeviceInfo(info.deviceId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logW("syncDeviceRegistry: failed to delete stale device ${info.deviceId}: ${e.message}", e)
                }
                opLog.deleteDeviceInfo(info.deviceId)
                continue
            }
            opLog.recordDeviceInfo(info.deviceId, payload.displayName, isThisDevice = isThisDevice, lastActiveAtMillis = payload.lastActiveAtMillis)
        }
        synchronized(lastDeviceRegistrySync) { lastDeviceRegistrySync[provider] = now }
    }

    private const val CHECKPOINT_INTERVAL_MILLIS = 24L * 60 * 60 * 1000
    private const val DEVICE_REGISTRY_TIMEOUT_MILLIS = 30_000L

    /**
     * SPEC.md §8.3/§11 — "segments older than checkpoint − 90 days can then be GC'd." Picks the
     * newest checkpoint that is itself already more than 90 days old as the GC basis — a
     * checkpoint younger than that is never used for GC, preserving a rolling 90-day raw-segment
     * safety margin ([SEGMENT_GC_FLOOR_MILLIS], no longer the Trash window it used to share —
     * see that constant's kdoc). Every device runs this on its own gate independently; deleting an
     * already-deleted segment/checkpoint is a harmless no-op — same idempotent tolerance already
     * established for `move`'s "already-done" handling — so redundant concurrent sweeps cost a
     * few wasted requests, not correctness.
     * // ponytail: no owner election between devices — see the paragraph above for why that's fine.
     */
    private suspend fun gcSweep(provider: SyncProvider, nowMillis: Long) {
        val validCheckpoints = provider.listCheckpoints().mapNotNull { name ->
            checkpointHlcMillis(name)?.let { millis -> name to millis }
        }.sortedBy { it.first }
        val basisEntry = validCheckpoints.lastOrNull { (_, millis) -> millis < nowMillis - SEGMENT_GC_FLOOR_MILLIS } ?: return
        val basisName = basisEntry.first
        val basis = runCatching { fetchCheckpoint(provider, basisName) }.getOrNull() ?: return

        for ((peerDeviceId, seq) in basis.seqByDevice) {
            provider.listSegments(peerDeviceId, afterSeq = 0)
                .filter { it.seq <= seq }
                .forEach { provider.delete(it.path) }
        }
        for ((name, _) in validCheckpoints) {
            if (name == basisName) break // sorted ascending — everything from here on is basis or newer
            provider.delete(".scandoc/checkpoint/$name")
        }
    }

    private fun checkpointHlcMillis(checkpointFilename: String): Long? =
        runCatching { Hlc.parse(checkpointFilename.removeSuffix(".json")).millis }.getOrNull()

    /**
     * SPEC.md §11 — a full materialized-state snapshot, named by its own max HLC (never
     * overwritten — multi-writer safe, I1). [seqByDevice] records exactly which segments this
     * snapshot already incorporates: this device's own contribution is [lastPushedSeq]
     * (everything it has ever pushed is, by construction, already reflected in [finalState]
     * since it authored those ops); every peer's contribution comes from
     * [OpLogPort.loadPeerSegmentSeqs], durably tracked every time a segment is recorded
     * (`recordSegment`, both from bootstrap and from routine pull).
     */
    private suspend fun writeCheckpoint(
        provider: SyncProvider, opLog: OpLogPort, deviceId: String, lastPushedSeq: Long, hlcClock: HlcClock, finalState: MaterializedState,
    ) {
        val seqByDevice = opLog.loadPeerSegmentSeqs() + (deviceId to lastPushedSeq)
        val hlc = hlcClock.last.toString()
        val checkpoint = CheckpointFile(hlc = hlc, seqByDevice = seqByDevice, state = finalState)
        val json = checkpointJson.encodeToString(CheckpointFileDto.serializer(), checkpoint.toDto())
        val tmp = File.createTempFile("checkpoint-", ".json")
        try {
            tmp.writeText(json)
            provider.put(".scandoc/checkpoint/$hlc.json", tmp) { _, _ -> }
        } finally {
            tmp.delete()
        }
    }

    /** [checkpoint] — the newest one found, if any. [neverSeededHistoryOps] — see [fetchNeverSeededHistory]; always empty when [checkpoint] is null. */
    private data class BootstrapResult(val checkpoint: CheckpointFile?, val neverSeededHistoryOps: List<Op>)

    /**
     * SPEC §11 — the only way a fresh/reset device catches up, since routine
     * [SyncProvider.pollChanges] is delta-only. When a checkpoint exists, each peer's segments
     * are fetched in two passes instead of one: the truncated pass (genuinely new since the
     * checkpoint, recorded normally) is the actual bandwidth/CPU saving; the never-seeded-history
     * pass re-fetches what the truncation just skipped, filtered down to only the op categories
     * Materializer's CALLER CONTRACT says can never be snapshot-seeded (folder-parentId moves,
     * page blobHash edits) — see Materializer's kdoc for why a resolved-state snapshot isn't
     * enough for those two specifically.
     */
    private suspend fun bootstrapFromPeers(
        provider: SyncProvider, hlcClock: HlcClock, trustedClock: TrustedClock, opLog: OpLogPort, deviceId: String,
        touchedPageIds: MutableSet<String>,
    ): BootstrapResult {
        val nowMillis = trustedClock.now()
        val checkpoint = provider.listCheckpoints()
            .sortedDescending()
            .firstNotNullOfOrNull { name ->
                val fileHlc = runCatching { Hlc.parse(name.removeSuffix(".json")) }.getOrNull()
                if (fileHlc != null && isPoisoned(fileHlc, nowMillis)) return@firstNotNullOfOrNull null
                val fetched = runCatching { fetchCheckpoint(provider, name) }.getOrNull() ?: return@firstNotNullOfOrNull null
                val bodyHlc = runCatching { Hlc.parse(fetched.hlc) }.getOrNull() ?: return@firstNotNullOfOrNull null
                if (isPoisoned(bodyHlc, nowMillis)) return@firstNotNullOfOrNull null
                fetched to bodyHlc
            }
        // SPEC §11 GOTCHA — seed the HLC. Segment ops seed it too (via recordSegment below), but
        // a checkpoint that covers everything with nothing new to fetch would otherwise leave it
        // seeded only from state.lastHlc (null, on a genuinely fresh device).
        checkpoint?.let { (cp, cpHlc) ->
            hlcClock.observe(cpHlc)
            cp.state.entities.values
                .filter { entity -> entity.entityType == EntityType.page && !entity.deleted }
                .forEach { entity -> touchedPageIds.add(entity.id) }
        }

        val neverSeededHistoryOps = mutableListOf<Op>()
        val sem = Semaphore(CONCURRENCY)
        for (peer in provider.listPeers()) {
            if (peer == deviceId) continue
            val afterSeq = checkpoint?.first?.seqByDevice?.get(peer) ?: 0
            if (afterSeq > 0) {
                neverSeededHistoryOps += fetchNeverSeededHistory(provider, peer, upToSeqInclusive = afterSeq)
            }
            val newRefs = provider.listSegments(peer, afterSeq = afterSeq)
            val downloaded = coroutineScope {
                newRefs.map { ref ->
                    async { sem.withPermit { ref to provider.getSegment(ref) } }
                }.awaitAll()
            }
            for ((ref, bytes) in downloaded) {
                recordSegment(trustedClock, hlcClock, opLog, ref, bytes, touchedPageIds)
            }
        }
        return BootstrapResult(checkpoint?.first, neverSeededHistoryOps)
    }

    private suspend fun fetchCheckpoint(provider: SyncProvider, name: String): CheckpointFile {
        val bytes = downloadBytes(provider, ".scandoc/checkpoint/$name")
        return checkpointJson.decodeFromString(CheckpointFileDto.serializer(), String(bytes, Charsets.UTF_8)).toDomain()
    }

    /**
     * The segments a checkpoint's truncated fetch is skipping for [peer] (`seq` 1..[upToSeqInclusive]),
     * decoded and filtered down to ONLY folder-parentId-touching and page-blobHash-touching
     * Upserts — everything else in those old segments is already correctly reflected in the
     * checkpoint's own state and is deliberately discarded here. Never fed to
     * [OpLogPort.recordIncomingOps]/the local OpLog — these ops exist purely to satisfy
     * Materializer's caller contract for this one bootstrap materialize call, not as "new" facts.
     */
    private suspend fun fetchNeverSeededHistory(provider: SyncProvider, peer: String, upToSeqInclusive: Long): List<Op> {
        val refs = provider.listSegments(peer, afterSeq = 0).filter { it.seq <= upToSeqInclusive }
        val sem = Semaphore(CONCURRENCY)
        val perRefOps = coroutineScope {
            refs.map { ref ->
                async {
                    sem.withPermit {
                        val decoded = runCatching { decodeJsonl(String(provider.getSegment(ref), Charsets.UTF_8)) }.getOrDefault(emptyList())
                        decoded.filterIsInstance<Op.Upsert>().filter {
                            (it.entity == EntityType.folder && "parentId" in it.fields) ||
                                (it.entity == EntityType.page && "blobHash" in it.fields)
                        }
                    }
                }
            }.awaitAll()
        }
        return perRefOps.flatten()
    }

    private suspend fun recordSegment(
        trustedClock: TrustedClock, hlcClock: HlcClock, opLog: OpLogPort, ref: SegmentRef, segmentBytes: ByteArray,
        touchedPageIds: MutableSet<String>,
    ) {
        // First batch letting untrusted remote Hlcs in — poison guard actually runs here.
        val nowMillis = trustedClock.now()
        val parsedOps = runCatching { decodeJsonl(String(segmentBytes, Charsets.UTF_8)) }.getOrDefault(emptyList())
        val ops = parsedOps.mapNotNull { op ->
            val hlc = runCatching { Hlc.parse(op.hlc) }.getOrNull() ?: return@mapNotNull null
            if (isPoisoned(hlc, nowMillis)) return@mapNotNull null
            op to hlc
        }
        for ((op, hlc) in ops) {
            hlcClock.observe(hlc)
            if (op.entity == EntityType.page) touchedPageIds.add(op.id)
        }
        opLog.recordIncomingOps(ops.map { it.first })
        // SPEC.md §11 checkpoint — covers both bootstrapFromPeers and the routine pull loop,
        // since both funnel every segment they process through this one function.
        opLog.recordSegmentSeq(ref.deviceId, ref.seq)
    }

    /**
     * Best-effort, per-page — one bad blob (corrupt file, transient network) must never stall
     * pull for every peer edit. I4 is enforced regardless by [push]'s op-level filter, not by
     * this loop completing or by upload-then-op ordering alone. No exists()-before-upload dedup:
     * a stale RemoteIndex cache hit would silently skip a real upload while still marking the
     * page uploaded — a durable I4 violation. Blob content is hash-addressed; a redundant
     * re-upload of identical bytes is harmless.
     */
    private suspend fun pushBlobs(
        provider: SyncProvider,
        blobPort: BlobPort,
        pendingBlobs: List<PendingBlob>,
        docPaths: Map<String, String>,
        tracker: SyncProgressTracker,
        docTracker: DocProgressTracker,
    ) {
        tracker.addToTotal(pendingBlobs.size)
        if (pendingBlobs.isEmpty()) return
        docTracker.registerBatch(pendingBlobs.map { it.docId })
        val sem = Semaphore(CONCURRENCY)
        coroutineScope {
            pendingBlobs.map { pending ->
                async {
                    sem.withPermit {
                        try {
                            val docPath = docPaths[pending.docId] ?: return@withPermit
                            val blobBytes = blobPort.blobBytes(pending.pageId) ?: return@withPermit
                            val thumbBytes = blobPort.thumbBytes(pending.pageId)
                            val pageJob = async {
                                uploadBytes(provider, "$docPath/${buildPageFileName(pending.rank, pending.pageId, pending.blobHash, pending.imageFormat)}", blobBytes)
                            }
                            val thumbJob = thumbBytes?.let { bytes ->
                                async { uploadBytes(provider, ".scandoc/thumbs/${buildThumbFileName(pending.pageId, pending.blobHash)}", bytes) }
                            }
                            pageJob.await()
                            thumbJob?.await()
                            blobPort.markBlobUploaded(pending.pageId, pending.blobHash)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logW("pushBlobs: failed for page ${pending.pageId}: ${e.message}", e)
                        } finally {
                            tracker.tick()
                            docTracker.tick(pending.docId)
                        }
                    }
                }
            }.awaitAll()
        }
    }

    /** Sibling of [pushBlobs] — same best-effort-per-item shape, but unconditional (SPEC.md §9: sidecars push eagerly, they're KB-sized). */
    private suspend fun pushOcrSidecars(provider: SyncProvider, blobPort: BlobPort, tracker: SyncProgressTracker) {
        val pendingSidecars = blobPort.loadPendingOcrSidecars()
        tracker.addToTotal(pendingSidecars.size)
        if (pendingSidecars.isEmpty()) return
        val sem = Semaphore(SMALL_FILE_CONCURRENCY)
        coroutineScope {
            pendingSidecars.map { pending ->
                async {
                    sem.withPermit {
                        try {
                            val bytes = blobPort.ocrSidecarBytes(pending.pageId) ?: return@withPermit
                            uploadBytes(provider, ".scandoc/ocr/${buildOcrSidecarFileName(pending.ocrHash)}", bytes)
                            blobPort.markOcrSidecarUploaded(pending.pageId, pending.ocrHash)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logW("pushOcrSidecars: failed for page ${pending.pageId}: ${e.message}", e)
                        } finally {
                            tracker.tick()
                        }
                    }
                }
            }.awaitAll()
        }
    }

    /** Sibling of [pushOcrSidecars] — signature blobs, unconditional, flat path (no per-document folder to resolve). */
    private suspend fun pushSignatureBlobs(provider: SyncProvider, blobPort: BlobPort, tracker: SyncProgressTracker) {
        val pendingSignatures = blobPort.loadPendingSignatureBlobs()
        tracker.addToTotal(pendingSignatures.size)
        if (pendingSignatures.isEmpty()) return
        val sem = Semaphore(SMALL_FILE_CONCURRENCY)
        coroutineScope {
            pendingSignatures.map { pending ->
                async {
                    sem.withPermit {
                        try {
                            val bytes = blobPort.signatureBlobBytes(pending.signatureId) ?: return@withPermit
                            uploadBytes(provider, ".scandoc/signatures/${buildSignatureFileName(pending.signatureId, pending.blobHash)}", bytes)
                            blobPort.markSignatureBlobUploaded(pending.signatureId, pending.blobHash)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logW("pushSignatureBlobs: failed for signature ${pending.signatureId}: ${e.message}", e)
                        } finally {
                            tracker.tick()
                        }
                    }
                }
            }.awaitAll()
        }
    }

    /**
     * Sibling of [pushRemoteDeletes] — same best-effort-per-item shape, opposite bug: a folder or
     * document renamed/moved AFTER its pages already uploaded had nothing to ever relocate the
     * remote copy, so it just stayed under the old name forever. Must run BEFORE [pushBlobs] et
     * al: a still-pending page upload needs to land in the already-renamed remote folder, not
     * have [DriveFolderResolver][com.redisense.rediscan.sync.gdrive.DriveFolderResolver]'s
     * resolveOrCreate silently create a fresh duplicate under the old name because this hadn't
     * moved it yet.
     */
    private suspend fun pushRemoteMoves(provider: SyncProvider, blobPort: BlobPort, tracker: SyncProgressTracker) {
        val pending = blobPort.loadPendingRemoteMoves()
        tracker.addToTotal(pending.size)
        for (move in pending) {
            try {
                provider.move(move.fromPath, move.toPath)
                blobPort.clearRemoteMove(move.fromPath, move.createdAt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // best-effort — see kdoc above. Left queued, retried next sync.
                logW("pushRemoteMoves: failed for ${move.fromPath} -> ${move.toPath}: ${e.message}", e)
            } finally {
                tracker.tick()
            }
        }
    }

    /**
     * Sibling of [pushRemoteMoves] — same best-effort-per-item shape, for the app's own Trash:
     * soft-deleting a Document/Folder/Page now trashes its remote counterpart immediately
     * ([SyncProvider.trash]) instead of leaving it in the user's live cloud folder until the
     * retention sweep finally purges it weeks later. Restore queues the exact same path back with
     * `trashed = false`, which is why this is one bidirectional queue rather than a second
     * fire-and-forget delete queue: a path can only ever have one pending verdict, the latest one.
     */
    private suspend fun pushRemoteTrash(provider: SyncProvider, blobPort: BlobPort, tracker: SyncProgressTracker) {
        val pending = blobPort.loadPendingRemoteTrash()
        if (pending.isEmpty()) return
        // Partition out any child path whose ancestor is also queued so parent/child trash/untrash
        // operations never race concurrently on the remote provider.
        val pendingPaths = pending.mapTo(HashSet(pending.size)) { it.path }
        val topLevel = ArrayList<PendingRemoteTrash>(pending.size)
        val nested = ArrayList<PendingRemoteTrash>()
        for (entry in pending) {
            var hasAncestor = false
            var slash = entry.path.lastIndexOf('/')
            while (slash > 0) {
                if (entry.path.substring(0, slash) in pendingPaths) {
                    hasAncestor = true
                    break
                }
                slash = entry.path.lastIndexOf('/', slash - 1)
            }
            if (hasAncestor) nested += entry else topLevel += entry
        }
        tracker.addToTotal(pending.size)
        val sem = Semaphore(CONCURRENCY)
        coroutineScope {
            topLevel.map { entry ->
                async {
                    sem.withPermit {
                        try {
                            provider.trash(entry.path, entry.trashed)
                            blobPort.clearRemoteTrash(entry.path, entry.createdAt)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // best-effort — see kdoc above. Left queued, retried next sync.
                            logW("pushRemoteTrash: failed for ${entry.path} (trashed=${entry.trashed}): ${e.message}", e)
                        } finally {
                            tracker.tick()
                        }
                    }
                }
            }.awaitAll()
        }
        for (entry in nested) {
            try {
                provider.trash(entry.path, entry.trashed)
                blobPort.clearRemoteTrash(entry.path, entry.createdAt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logW("pushRemoteTrash: failed for ${entry.path} (trashed=${entry.trashed}): ${e.message}", e)
            } finally {
                tracker.tick()
            }
        }
    }

    /**
     * Sibling of [pushBlobs] et al. — same best-effort-per-item shape, but the opposite
     * direction (delete, not upload), for pages/docs/folders permanently purged since the last
     * sync. Paths were pre-resolved at purge time (queued in [BlobPort.loadPendingRemoteDeletes]),
     * so this never needs the current [docPaths] map — a purged doc's path may no longer be
     * resolvable by the time this runs anyway.
     */
    private suspend fun pushRemoteDeletes(provider: SyncProvider, blobPort: BlobPort, tracker: SyncProgressTracker) {
        val pending = blobPort.loadPendingRemoteDeletes()
        if (pending.isEmpty()) return
        val pendingPaths = pending.mapTo(HashSet(pending.size)) { it.path }
        val coveredByAncestor = HashMap<String, MutableList<PendingRemoteDelete>>()
        val topLevel = ArrayList<PendingRemoteDelete>(pending.size)
        for (entry in pending) {
            var ancestor: String? = null
            var slash = entry.path.lastIndexOf('/')
            while (slash > 0) {
                val candidate = entry.path.substring(0, slash)
                if (candidate in pendingPaths) {
                    ancestor = candidate
                    break
                }
                slash = entry.path.lastIndexOf('/', slash - 1)
            }
            if (ancestor != null) {
                coveredByAncestor.getOrPut(ancestor) { ArrayList() }.add(entry)
            } else {
                topLevel += entry
            }
        }
        tracker.addToTotal(topLevel.size)
        val sem = Semaphore(SMALL_FILE_CONCURRENCY)
        coroutineScope {
            topLevel.map { entry ->
                async {
                    sem.withPermit {
                        try {
                            provider.delete(entry.path)
                            blobPort.clearRemoteDelete(entry.path, entry.createdAt)
                            coveredByAncestor[entry.path]?.forEach { child ->
                                blobPort.clearRemoteDelete(child.path, child.createdAt)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // best-effort — see kdoc above. Left queued, retried next sync.
                            logW("pushRemoteDeletes: failed for ${entry.path}: ${e.message}", e)
                        } finally {
                            tracker.tick()
                        }
                    }
                }
            }.awaitAll()
        }
    }

    /** Sibling of [fetchOcrSidecarsForTouchedPages] — full sweep instead of touched-scoped, since there's no "touched signatures" signal and a signature library is small. */
    private suspend fun fetchPendingSignatureBlobs(
        provider: SyncProvider,
        blobPort: BlobPort,
        targets: List<PendingSignatureBlob>,
        tracker: SyncProgressTracker,
    ) {
        tracker.addToTotal(targets.size)
        if (targets.isEmpty()) return
        val sem = Semaphore(SMALL_FILE_CONCURRENCY)
        coroutineScope {
            targets.map { target ->
                async {
                    sem.withPermit {
                        try {
                            val bytes = downloadBytes(provider, ".scandoc/signatures/${buildSignatureFileName(target.signatureId, target.blobHash)}")
                            blobPort.recordFetchedSignatureBlob(target.signatureId, bytes)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // best-effort, skip — this signature just stays unfetched until a future sync
                        } finally {
                            tracker.tick()
                        }
                    }
                }
            }.awaitAll()
        }
    }

    /** Sibling of [fetchThumbsForTouchedPages] — same touched-pages-only scope (SPEC.md §9's balance between "lazy like a blob" and instant search). */
    private suspend fun fetchOcrSidecarsForTouchedPages(
        provider: SyncProvider,
        blobPort: BlobPort,
        targets: List<Pair<String, OcrFetchTarget>>,
        tracker: SyncProgressTracker,
    ): Boolean {
        tracker.addToTotal(targets.size)
        if (targets.isEmpty()) return false
        val failed = java.util.concurrent.atomic.AtomicBoolean(false)
        val sem = Semaphore(SMALL_FILE_CONCURRENCY)
        coroutineScope {
            targets.map { (pageId, target) ->
                async {
                    sem.withPermit {
                        try {
                            val bytes = downloadBytes(provider, ".scandoc/ocr/${buildOcrSidecarFileName(target.ocrHash)}")
                            blobPort.recordFetchedOcrSidecar(pageId, bytes)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: SyncError.Gone) {
                            logW("fetchOcrSidecarsForTouchedPages: remote sidecar missing (404) for page $pageId; clearing ocrHash to re-OCR", e)
                            blobPort.clearMissingOcrHash(pageId)
                        } catch (e: Exception) {
                            // best-effort, skip — page just stays unsearchable until a future sync or an on-demand fetch
                            failed.set(true)
                            logW("fetchOcrSidecarsForTouchedPages: failed for page $pageId: ${e.message}", e)
                        } finally {
                            tracker.tick()
                        }
                    }
                }
            }.awaitAll()
        }
        return failed.get()
    }

    private suspend fun fetchThumbsForTouchedPages(
        provider: SyncProvider,
        blobPort: BlobPort,
        targets: List<Pair<String, ThumbFetchTarget>>,
        tracker: SyncProgressTracker,
    ): Boolean {
        tracker.addToTotal(targets.size)
        if (targets.isEmpty()) return false
        val failed = java.util.concurrent.atomic.AtomicBoolean(false)
        val sem = Semaphore(SMALL_FILE_CONCURRENCY)
        coroutineScope {
            targets.map { (pageId, target) ->
                async {
                    sem.withPermit {
                        try {
                            val bytes = downloadBytes(provider, ".scandoc/thumbs/${buildThumbFileName(pageId, target.blobHash)}")
                            blobPort.recordFetchedThumb(pageId, bytes)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // best-effort, skip — this page just stays blank until opened
                            failed.set(true)
                            logW("fetchThumbsForTouchedPages: failed for page $pageId: ${e.message}", e)
                        } finally {
                            tracker.tick()
                        }
                    }
                }
            }.awaitAll()
        }
        return failed.get()
    }

    private suspend fun fetchBlobsForTouchedPages(
        provider: SyncProvider,
        blobPort: BlobPort,
        targets: List<Pair<String, PendingBlob>>,
        docPaths: Map<String, String>,
        tracker: SyncProgressTracker,
        docTracker: DocProgressTracker,
    ): Boolean {
        tracker.addToTotal(targets.size)
        if (targets.isEmpty()) return false
        val failed = java.util.concurrent.atomic.AtomicBoolean(false)
        docTracker.registerBatch(targets.map { it.second.docId })
        val sem = Semaphore(CONCURRENCY)
        coroutineScope {
            targets.map { (pageId, pending) ->
                async {
                    sem.withPermit {
                        try {
                            val docPath = docPaths[pending.docId]
                            if (docPath == null) {
                                // doc path unresolvable — page stays fetchable on-demand later
                                logW("fetchBlobsForTouchedPages: doc path unresolved for page $pageId (docId=${pending.docId})")
                                return@withPermit
                            }
                            val bytes = downloadBytes(provider, "$docPath/${buildPageFileName(pending.rank, pending.pageId, pending.blobHash, pending.imageFormat)}")
                            blobPort.recordFetchedBlob(pageId, bytes)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // best-effort, skip — PageBlobFetcher's on-demand path covers it when the page is opened
                            failed.set(true)
                            logW("fetchBlobsForTouchedPages: failed for page $pageId: ${e.message}", e)
                        } finally {
                            tracker.tick()
                            docTracker.tick(pending.docId)
                        }
                    }
                }
            }.awaitAll()
        }
        return failed.get()
    }

    private suspend fun uploadBytes(provider: SyncProvider, path: String, bytes: ByteArray) {
        val tmp = File.createTempFile("blob-", ".jpg")
        try {
            tmp.writeBytes(bytes)
            provider.put(path, tmp) { _, _ -> }
        } finally {
            tmp.delete()
        }
    }

    private suspend fun downloadBytes(provider: SyncProvider, path: String): ByteArray {
        val tmp = File.createTempFile("thumb-", ".jpg")
        return try {
            provider.get(path, tmp)
            tmp.readBytes()
        } finally {
            tmp.delete()
        }
    }

    /**
     * I4-filtered: a Page-Upsert op naming `blobHash` is held back if that page's blob is still
     * pending — pushing the op first would publish a dangling reference. Checking `"blobHash" in
     * op.fields` (not just entity+id) precisely scopes the block — a reorder-only op for the same
     * pending page carries no dangling reference and is never held back. Blocked ops simply stay
     * unsynced (never markSynced'd), retried automatically next sync.
     */
    private suspend fun push(
        provider: SyncProvider,
        opLog: OpLogPort,
        blobPort: BlobPort,
        metaStore: SyncMetaStore,
        state: SyncState,
        deviceId: String,
        lastPushedSeq: Long,
    ): Long {
        val stillPendingPageIds = blobPort.loadPendingBlobs().map { it.pageId }.toSet()
        val stillPendingOcrPageIds = blobPort.loadPendingOcrSidecars().map { it.pageId }.toSet()
        val unsynced = opLog.loadUnsyncedOps()
        val ready = unsynced.filterNot { (_, op) ->
            op is Op.Upsert && op.entity == EntityType.page && (
                ("blobHash" in op.fields && op.id in stillPendingPageIds) ||
                    ("ocrHash" in op.fields && op.id in stillPendingOcrPageIds)
                )
        }
        if (ready.isEmpty()) return lastPushedSeq
        val nextSeq = lastPushedSeq + 1
        provider.putSegment(deviceId, nextSeq, encodeJsonl(ready.map { it.second }).toByteArray(Charsets.UTF_8))
        // Persist lastPushedSeq BEFORE markSynced so a crash or mid-sync error can never overwrite
        // this segment on the next sync and lose ops.
        metaStore.save(state.copy(lastPushedSeq = nextSeq))
        opLog.markSynced(ready.map { it.first })
        return nextSeq
    }

    /** SPEC.md §3's `.scandoc/log/<deviceId>/<seq>.jsonl` — the one dirty-path shape this batch understands. */
    private fun parseSegmentRef(path: String): SegmentRef? {
        val segments = path.split("/").filter { it.isNotEmpty() }
        val logIdx = segments.indexOf("log")
        if (logIdx < 0 || logIdx + 2 >= segments.size) return null
        val seq = segments[logIdx + 2].removeSuffix(".jsonl").toLongOrNull() ?: return null
        return SegmentRef(deviceId = segments[logIdx + 1], seq = seq, path = path)
    }
}
