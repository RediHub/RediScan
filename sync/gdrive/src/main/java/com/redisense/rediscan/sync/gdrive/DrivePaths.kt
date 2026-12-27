package com.redisense.rediscan.sync.gdrive

/**
 * Path helpers matching SPEC.md §3's exact on-disk layout ("the local tree
 * and the cloud tree are byte-for-byte identical. One layout, one code
 * path") — segment/device paths here must match the real convention, not
 * `FakeProvider`'s simplified stand-in.
 */
object DrivePaths {
    fun segmentPath(deviceId: String, seq: Long): String =
        ".scandoc/log/$deviceId/${seq.toString().padStart(6, '0')}.jsonl"

    fun deviceInfoPath(deviceId: String): String = ".scandoc/devices/$deviceId.json"

    /** Non-empty ancestor->leaf segments of a slash-separated path (leading/trailing/doubled slashes tolerated). */
    fun splitSegments(path: String): List<String> = path.split('/').filter { it.isNotEmpty() }

    /** Escapes `'` and `\` for Drive's `q=` query grammar (e.g. `name='<escaped>'`). */
    fun escapeQueryValue(value: String): String = value.replace("\\", "\\\\").replace("'", "\\'")
}
