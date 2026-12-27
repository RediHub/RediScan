package com.redisense.rediscan.sync.fake

import com.redisense.rediscan.core.sync.AccountInfo
import com.redisense.rediscan.core.sync.ChangeBatch
import com.redisense.rediscan.core.sync.DeviceInfo
import com.redisense.rediscan.core.sync.Quota
import com.redisense.rediscan.core.sync.RootRefs
import com.redisense.rediscan.core.sync.SegmentRef
import com.redisense.rediscan.core.sync.SyncProvider
import java.io.File
import java.io.FileNotFoundException
import kotlin.random.Random

data class ChangeEntry(val path: String, val remoteId: String)

/**
 * SPEC.md §15 — "in-memory map with injectable failures... the entire sync
 * engine becomes testable with zero network." Implements [SyncProvider]
 * directly — this is the "rename/retrofit later, not a rewrite" moment
 * Batch 6 flagged: proves the interface is actually implementable, not
 * just declared. Drive/WebDAV get their own concrete classes later.
 *
 * Segment/device paths use a fixed convention (`devices/<id>/segments/
 * <seq>.jsonl`, `devices/<id>/device.json`) over the same flat byte-map
 * backing store generic blobs use — a fake has no real directory structure
 * to maintain, just needs distinguishable keys.
 */
class FakeProvider(
    private val failures: FailureConfig = FailureConfig(),
    private val random: Random = Random.Default,
) : SyncProvider {
    override val id: String = "fake"

    private val storage = LinkedHashMap<String, ByteArray>() // insertion order == change order
    private val changeLog = mutableListOf<ChangeEntry>()
    private var callCount = 0
    private var listChangesCallCount = 0
    private var nextRemoteId = 1

    override suspend fun ensureLayout(): RootRefs = RootRefs("fake-root")

    override suspend fun exists(path: String): Boolean {
        maybeFail()
        return storage.containsKey(path)
    }

    override suspend fun put(path: String, src: File, onProgress: (Long, Long) -> Unit) {
        val bytes = src.readBytes()
        storeBytes(path, bytes)
        onProgress(bytes.size.toLong(), bytes.size.toLong())
    }

    override suspend fun get(path: String, dst: File) {
        val bytes = loadBytes(path) ?: throw FileNotFoundException(path)
        dst.writeBytes(bytes)
    }

    override suspend fun delete(path: String) {
        maybeFail()
        storage.remove(path)
    }

    override suspend fun move(from: String, to: String) {
        maybeFail()
        val bytes = storage.remove(from) ?: throw FileNotFoundException(from)
        storage[to] = bytes
    }

    override suspend fun putSegment(deviceId: String, seq: Long, jsonl: ByteArray) {
        storeBytes(segmentPath(deviceId, seq), jsonl)
    }

    override suspend fun listSegments(deviceId: String, afterSeq: Long): List<SegmentRef> {
        maybeFail()
        val prefix = "devices/$deviceId/segments/"
        return storage.keys
            .filter { it.startsWith(prefix) }
            .mapNotNull { path -> path.removePrefix(prefix).removeSuffix(".jsonl").toLongOrNull()?.let { it to path } }
            .filter { (seq, _) -> seq > afterSeq }
            .sortedBy { (seq, _) -> seq }
            .map { (seq, path) -> SegmentRef(deviceId, seq, path) }
    }

    override suspend fun getSegment(ref: SegmentRef): ByteArray =
        loadBytes(ref.path) ?: throw FileNotFoundException(ref.path)

    override suspend fun listPeers(): List<String> {
        maybeFail()
        val prefix = Regex("""^devices/([^/]+)/segments/""")
        return storage.keys.mapNotNull { prefix.find(it)?.groupValues?.get(1) }.distinct()
    }

    // Unlike segments/device-info (which have their own simplified path convention, see the
    // class kdoc), checkpoints go through the SAME generic put/get every real adapter uses —
    // no path translation here either, so the literal ".scandoc/checkpoint/<hlc>.json" the
    // caller passes to put() is exactly what's stored, and what this looks for.
    override suspend fun listCheckpoints(): List<String> {
        maybeFail()
        val prefix = ".scandoc/checkpoint/"
        return storage.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
    }

    override suspend fun putDeviceInfo(deviceId: String, json: ByteArray) {
        storeBytes("devices/$deviceId/device.json", json)
    }

    override suspend fun deleteDeviceInfo(deviceId: String) {
        maybeFail()
        storage.remove("devices/$deviceId/device.json")
    }

    override suspend fun listDevices(): List<DeviceInfo> {
        maybeFail()
        val prefix = Regex("""^devices/([^/]+)/device\.json$""")
        return storage.entries.mapNotNull { (path, bytes) -> prefix.find(path)?.groupValues?.get(1)?.let { DeviceInfo(it, bytes) } }
    }

    /** Mirrors Drive's `getStartPageToken()`: a device joining now sees no delta before this point via [pollChanges] — full history needs [listPeers]+[listSegments] separately (SPEC §11's new-device flow). */
    override suspend fun initialCursor(): String {
        maybeFail()
        return changeLog.size.toString()
    }

    override suspend fun pollChanges(cursor: String): ChangeBatch {
        maybeFail()
        listChangesCallCount++
        failures.cursorExpiresAfterCalls?.let {
            if (listChangesCallCount > it) throw CursorExpiredException()
        }
        val from = cursor.toIntOrNull() ?: 0
        val entries = if (from >= changeLog.size) emptyList() else changeLog.subList(from, changeLog.size).toList()
        return ChangeBatch(dirtyPaths = entries.map { it.path }, nextCursor = changeLog.size.toString())
    }

    override suspend fun quota(): Quota? = null // unknown/unlimited — a real adapter always returns a value

    override suspend fun accountInfo(): AccountInfo? = null

    /** Feeds [com.redisense.rediscan.core.sync.TrustedClock.observe] — real clock + configured skew. */
    override suspend fun serverTime(): Long = System.currentTimeMillis() + failures.clockSkewMillis

    private fun segmentPath(deviceId: String, seq: Long) = "devices/$deviceId/segments/${seq.toString().padStart(6, '0')}.jsonl"

    private fun storeBytes(path: String, bytes: ByteArray) {
        maybeFail()
        val finalPath = if (failures.duplicateNameOnPut && storage.containsKey(path)) uniqueSuffixedPath(path) else path
        val remoteId = "remote-${nextRemoteId++}"
        storage[finalPath] = bytes
        changeLog += ChangeEntry(finalPath, remoteId)
    }

    private fun loadBytes(path: String): ByteArray? {
        maybeFail()
        return storage[path]
    }

    private fun maybeFail() {
        callCount++
        failures.rateLimitEveryNth?.let { n ->
            if (n > 0 && callCount % n == 0) throw Http429Exception()
        }
        if (failures.dropRatePercent > 0 && random.nextInt(100) < failures.dropRatePercent) {
            throw DroppedRequestException()
        }
    }

    private fun uniqueSuffixedPath(path: String): String {
        var candidate = path
        var n = 1
        while (storage.containsKey(candidate)) {
            candidate = "$path ($n)"
            n++
        }
        return candidate
    }
}
