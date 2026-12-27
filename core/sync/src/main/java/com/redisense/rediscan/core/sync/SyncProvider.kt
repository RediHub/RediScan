package com.redisense.rediscan.core.sync

import java.io.File

/** Result of [SyncProvider.ensureLayout] — marker only; a real adapter's own concern is what it needs to remember internally. */
data class RootRefs(val rootPath: String)

/** One op-log segment on the remote — [SyncProvider.listSegments]/[SyncProvider.getSegment]. */
data class SegmentRef(val deviceId: String, val seq: Long, val path: String)

data class DeviceInfo(val deviceId: String, val json: ByteArray) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is DeviceInfo && deviceId == other.deviceId && json.contentEquals(other.json))
    override fun hashCode(): Int = 31 * deviceId.hashCode() + json.contentHashCode()
}

/** [SyncProvider.pollChanges] result — SPEC §8.2's drive cursor. */
data class ChangeBatch(val dirtyPaths: List<String>, val nextCursor: String)

data class Quota(val usedBytes: Long, val totalBytes: Long?)

/** Settings > Sync & Backup's "connected account" line — either field may be unavailable per-provider. */
data class AccountInfo(val displayName: String?, val email: String?)

/**
 * SPEC.md §10 — the sync core must never know Drive from Nextcloud. Adding
 * a third provider = write an adapter, touch nothing else. Everything is
 * path-addressed; no provider file IDs leak upward (that's `RemoteIndex`'s
 * job, internal to an adapter — see §10.1's Drive trap).
 */
interface SyncProvider {
    val id: String // "gdrive" | "nextcloud"

    suspend fun ensureLayout(): RootRefs

    suspend fun exists(path: String): Boolean
    suspend fun put(path: String, src: File, onProgress: (Long, Long) -> Unit)
    suspend fun get(path: String, dst: File)
    suspend fun delete(path: String)
    suspend fun move(from: String, to: String) // folders too — one request

    /**
     * Reversibly hide/unhide [path] — the app's own Trash (soft-delete, SPEC §8.3) reflected onto
     * the remote, so a trashed document stops cluttering the user's live cloud folder the moment
     * they delete it, not 30 days later when retention finally purges it. Distinct from [delete],
     * which is the irreversible purge-time call: this one MUST be undoable, because restore-from-
     * Trash calls it again with `trashed = false`.
     *
     * Default no-op, and that is the correct behavior for most backends — a plain WebDAV/Nextcloud
     * server has no client-reversible trash state (its own trash bin only catches a real DELETE,
     * which is exactly the thing restore couldn't undo), so leaving the file live is strictly safer
     * there than faking it. Only Drive overrides it, where `trashed` is a real, flippable file
     * property. Folders included: every adapter acts on ONE object id and lets the backend's own
     * parent-by-id model carry it to descendants, same as [move] already does.
     */
    suspend fun trash(path: String, trashed: Boolean) {}

    suspend fun putSegment(deviceId: String, seq: Long, jsonl: ByteArray)
    suspend fun listSegments(deviceId: String, afterSeq: Long): List<SegmentRef>
    suspend fun getSegment(ref: SegmentRef): ByteArray
    suspend fun listPeers(): List<String>

    /** SPEC.md §11 — bare `<hlc>.json` filenames under `.scandoc/checkpoint/`, lexicographically sortable (newest = `maxOrNull()`). Writing/fetching a checkpoint reuses [put]/[get] directly at that path. */
    suspend fun listCheckpoints(): List<String>

    suspend fun putDeviceInfo(deviceId: String, json: ByteArray)
    suspend fun listDevices(): List<DeviceInfo>

    /** Deletes only the device-info JSON file (never op-log segments). Missing/404 must be a clean no-op. */
    suspend fun deleteDeviceInfo(deviceId: String)

    suspend fun initialCursor(): String
    suspend fun pollChanges(cursor: String): ChangeBatch

    suspend fun quota(): Quota?
    suspend fun accountInfo(): AccountInfo?
    suspend fun serverTime(): Long? // Date header -> TrustedClock
}
