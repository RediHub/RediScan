package com.redisense.rediscan.app

import android.util.Log
import java.io.File

private const val TAG = "AppCachePruner"
private const val ORPHAN_MAX_AGE_MILLIS = 24L * 60 * 60 * 1000

private val ACTIVE_GPU_CACHE_TOKENS = setOf(
    "v5_3-live-mnv4-small-480x640-fp16",
    "v5_3-still-hybrid-med-768x1024-fp16",
)

private val OWNED_TEMP_PREFIXES = listOf(
    "rediscan_capture_",
    "rediscan_mask_",
    "rediscan_orientation_",
    "rediscan_camera_",
    "rediscan_encode_",
    "rediscan_page_",
    "capture-fused-",
    "capture-yuv-",
    "blob-",
    "thumb-",
    "segment-",
    "put-",
    "checkpoint-",
    "fetch-",
)

/**
 * Removes dead LiteRT OpenCL GPU serialization caches from superseded model versions and
 * orphaned >24h app-owned staging/temp files in root [cacheDir]. Preserves active GPU
 * caches, active import drafts (`import_review_drafts`), and queued `shared_imports`.
 */
internal fun pruneStaleAppCache(
    cacheDir: File,
    codeCacheDir: File? = null,
    nowMillis: Long = System.currentTimeMillis(),
) {
    val entries = cacheDir.listFiles()
    val cutoff = nowMillis - ORPHAN_MAX_AGE_MILLIS
    var reclaimedBytes = 0L
    var deletedCount = 0

    if (entries != null) {
        for (entry in entries) {
            if (!entry.isFile) continue
            val name = entry.name
            val isStaleGpuCache = name.endsWith(".bin") &&
                ACTIVE_GPU_CACHE_TOKENS.none { token -> name.contains(token) }
            val isOrphanedTemp = OWNED_TEMP_PREFIXES.any { prefix -> name.startsWith(prefix) } &&
                entry.lastModified() in 1 until cutoff

            if (isStaleGpuCache || isOrphanedTemp) {
                val size = entry.length()
                if (entry.delete()) {
                    reclaimedBytes += size
                    deletedCount++
                }
            }
        }
    }
    codeCacheDir?.listFiles { f ->
        f.isFile && f.name.startsWith("mdl_") && f.name.endsWith(".tflite")
    }?.forEach { orphan ->
        val size = orphan.length()
        if (orphan.delete()) {
            reclaimedBytes += size
            deletedCount++
        }
    }
    if (deletedCount > 0) {
        Log.i(TAG, "Pruned $deletedCount stale cache files (${reclaimedBytes / (1024 * 1024)} MB reclaimed)")
    }
}
