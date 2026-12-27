package com.redisense.rediscan.feature.export

import java.io.File

private const val MAX_EXPORT_AGE_MILLIS = 24L * 60 * 60 * 1000

/**
 * An exported file is a one-shot hand-off to a share/save Intent, never a store of record — safe
 * to prune anything older than a day at startup and before writing a new one, so exports don't
 * grow `context.cacheDir` without bound. The age allows recipient apps time to open shared files.
 */
fun pruneStaleExports(exportsRootDir: File) {
    if (!exportsRootDir.isDirectory) return
    val cutoff = System.currentTimeMillis() - MAX_EXPORT_AGE_MILLIS
    exportsRootDir.walkBottomUp().forEach { if (it.isFile && it.lastModified() < cutoff) it.delete() }
}
