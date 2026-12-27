package com.redisense.rediscan.core.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * SPEC.md §4 sync-support tables. Schema-only this batch — no DAOs, nothing
 * reads/writes these until Phase 2 (SPEC.md §16 steps 9+) wires up HLC
 * generation/OpLog population/Drive sync. Existing now so that work never
 * needs a migration.
 */
@Entity(tableName = "OpLog", indices = [Index("entityId"), Index("synced")])
data class OpLogEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val json: String,
    val synced: Boolean,
    // Denormalized from the op's own Op.id at insert time — lets a per-row "does THIS
    // document/folder/page have unsynced local changes" query skip decoding every op's json.
    val entityId: String,
)

/**
 * [lastSeq] = highest **locally-imported** segment seq from this peer's on-disk
 * `.scandoc/log/<deviceId>/` tree — see [LocalImportScanner]/[PeerCursorDao]. Distinct
 * from and unrelated to [MetaEntity.remoteCursor] (the active provider's remote delta cursor) and
 * from Drive bootstrap's peer-segment replay (`SyncEngine.bootstrapFromPeers`, which
 * reads from the remote `SyncProvider`, never local disk, and never touches this
 * table). A future remote-pull-cursor feature keyed by [deviceId] would need its own
 * column, not this one — documented here so it isn't silently repurposed twice.
 */
@Entity(tableName = "PeerCursor")
data class PeerCursorEntity(
    @PrimaryKey val deviceId: String,
    val lastSeq: Long,
)

/**
 * SPEC.md §11 checkpoint — highest remote segment `seq` seen so far per peer device, across
 * every sync (bootstrap and routine pull alike). Feeds a checkpoint's `seqByDevice` map at
 * write time. Distinct from [PeerCursorEntity] (local-import-only, see its own kdoc) and from
 * [RemoteIndexEntity] (path/etag cache) — three different trackers, none a stand-in for
 * either of the others; keeping this note here so a future reader doesn't conflate them.
 */
@Entity(tableName = "PeerSegmentCursor")
data class PeerSegmentCursorEntity(
    @PrimaryKey val deviceId: String,
    val lastSeenSeq: Long,
)

/**
 * Devices screen (SPEC design "sec-sync" — device list). Populated from
 * [com.redisense.rediscan.core.sync.SyncProvider.listDevices] each sync — every device publishes
 * its own `Build.MODEL` + a freshness timestamp via `putDeviceInfo`, so peer rows get real names,
 * not just a raw [deviceId].
 */
@Entity(tableName = "PeerDevice")
data class PeerDeviceEntity(
    @PrimaryKey val deviceId: String,
    val displayName: String,
    val isThisDevice: Boolean,
    val lastSeenAtMillis: Long,
)

@Entity(
    tableName = "RemoteIndex",
    primaryKeys = ["provider", "path"],
    indices = [Index(value = ["provider", "remoteId"])],
)
data class RemoteIndexEntity(
    val provider: String,
    val path: String,
    val remoteId: String?,
    val etag: String?,
    val size: Long?,
    val updatedAt: Long?,
)

@Entity(tableName = "Meta")
data class MetaEntity(
    @PrimaryKey val deviceId: String,
    val remoteCursor: String?, // active provider's delta cursor — reset to null on provider switch (ProviderSwitchCoordinator)
    val lastHlc: String?,
    val rootUri: String?,
    val trustedClockAnchor: Long?,
    val lastPushedSeq: Long = 0,
    val lastSyncedAt: Long? = null, // local-only, un-synced — feeds the "Last synced X ago" UI text (SPEC.md §7)
    // Local-only. "AUTH_DEAD" / "QUOTA_FULL" string literals — same raw-in-Room
    // convention as PageEntity.enhanceMode, no TypeConverter. Drives the persistent
    // "Sync paused" banner (SyncError.SyncErrorAction.STOP_AND_NOTIFY).
    val pausedReason: String? = null,
    val oemBatteryCardDismissed: Boolean = false,
    // SPEC.md §11 checkpoint — SyncEngine.SyncState.lastCheckpointAt, local-only (this device's
    // own gating clock, not synced).
    val lastCheckpointAt: Long? = null,
    // User-initiated pause (Settings > Sync & Backup), local-only. null = not paused; a future
    // epoch-millis = paused until then; Long.MAX_VALUE = paused indefinitely ("until re-enabled").
    // Distinct from pausedReason above, which is advisory-only (drives a banner) and isn't
    // actually checked before a sync attempt — this field IS checked, at the top of SyncRunner.runOnce().
    val pausedUntil: Long? = null,
)

@Entity(tableName = "Tombstone")
data class TombstoneEntity(
    @PrimaryKey val entityId: String,
    val entityType: String,
    val hlc: String,
    val deletedAt: Long,
)

/**
 * A remote-relative file path (page blob/thumb/OCR sidecar) whose local file was already deleted
 * by a permanent purge ([ScanLibraryRepository.purgeTrashItems]/`purgeDocumentCascading`) and now
 * needs the already-uploaded remote copy deleted too, next sync. Written at purge time — the doc's
 * path is still resolvable then; by the time [SyncEngine] runs, the purged doc/page's own op-log
 * rows are already gone, so the path can't be recomputed later. Cleared once the remote delete
 * actually succeeds ([SyncEngine]'s `pushRemoteDeletes`); left in place on failure to retry.
 */
@Entity(tableName = "PendingRemoteDelete")
data class PendingRemoteDeleteEntity(
    @PrimaryKey val path: String,
    val createdAt: Long,
)

/**
 * A folder/document rename or reparent whose remote counterpart still needs to move — written by
 * [OpLogApplier.relocateDirIfMoved] the instant it relocates the LOCAL directory (same chokepoint,
 * both origins). Nothing previously did this remotely at all: [SyncEngine]'s push step only ever
 * uploads NEW/pending content, so a page uploaded before its document got renamed just stayed
 * under the old remote name forever, with no further trigger to ever move it. Cleared once
 * [SyncEngine]'s `pushRemoteMoves` actually succeeds; left in place on failure to retry. A rapid
 * rename-then-rename-again before either syncs queues two hops (A->B, then B->C) rather than
 * collapsing to one A->C move — extra round-trips, not incorrect, since each hop's `from` is
 * exactly where the previous hop actually left it.
 */
@Entity(tableName = "PendingRemoteMove")
data class PendingRemoteMoveEntity(
    @PrimaryKey val fromPath: String,
    val toPath: String,
    val createdAt: Long,
)

/**
 * A remote-relative path whose remote counterpart needs hiding ([trashed] = true, the app's own
 * soft-delete/Trash) or un-hiding ([trashed] = false, restore-from-Trash), next sync. Queued by
 * [ScanLibraryRepository]'s soft-delete/restore chokepoints, drained by [SyncEngine]'s
 * `pushRemoteTrash` via [com.redisense.rediscan.core.sync.SyncProvider.trash].
 *
 * The one structural difference from its two fire-and-forget siblings above: this queue is
 * BIDIRECTIONAL, so it is keyed by path with `OnConflictStrategy.REPLACE` doing real work — a
 * delete-then-restore before either has synced collapses to the single latest verdict instead of
 * pushing both and depending on which happens to go first. Cleared once the push actually
 * succeeds; left in place on failure to retry.
 *
 * Deliberately NOT merged into [PendingRemoteDeleteEntity]: that one is the irreversible
 * purge-time queue whose entries mean "this remote object should stop existing," and conflating a
 * recoverable hide with a permanent delete is exactly the mistake that would make restore
 * unrecoverable on a provider whose delete is real.
 */
@Entity(tableName = "PendingRemoteTrash")
data class PendingRemoteTrashEntity(
    @PrimaryKey val path: String,
    val trashed: Boolean,
    val createdAt: Long,
)

/**
 * SPEC.md §10.1 — resumable Drive upload session state. "Session URI is
 * valid ~1 week... persist to SQLite IMMEDIATELY" — written right after the
 * `POST .../files?uploadType=resumable` response, before the first chunk,
 * so a crash mid-upload resumes from [offset] instead of restarting.
 */
@Entity(tableName = "UploadSession", primaryKeys = ["provider", "path"])
data class UploadSessionEntity(
    val provider: String,
    val path: String,
    val sessionUri: String,
    val totalSize: Long,
    val offset: Long,
)
