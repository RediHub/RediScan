package com.redisense.rediscan.core.storage

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Copies an owned temporary input into [root] and exposes it only after a complete copy. */
suspend fun copyOwnedCacheFile(
    root: File,
    destinationName: String,
    input: InputStream?,
    maxBytes: Long = Long.MAX_VALUE,
    onProgress: (bytesCopied: Long) -> Unit = {},
): File? {
    input ?: return null
    require(
        destinationName.isNotBlank() &&
            destinationName != "." &&
            destinationName != ".." &&
            !destinationName.contains('/') &&
            !destinationName.contains('\\'),
    ) { "Invalid cache destination name: '$destinationName'" }
    val canonicalRoot = root.canonicalFile
    val destination = File(root, destinationName)
    val staging = File(root, ".${destination.name}.${System.nanoTime()}.part")
    require(destination.canonicalFile.parentFile == canonicalRoot) { "Destination escapes cache root: $destinationName" }
    require(staging.canonicalFile.parentFile == canonicalRoot) { "Staging file escapes cache root: $destinationName" }
    var committed = false
    try {
        check(root.isDirectory || root.mkdirs()) { "Cannot create cache directory: $root" }
        input.use { source ->
            staging.outputStream().use { output ->
                val buffer = ByteArray(COPY_BUFFER_SIZE)
                var copiedTotal = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = source.read(buffer)
                    if (read < 0) break
                    copiedTotal += read
                    check(copiedTotal <= maxBytes) { "Copied file exceeds maximum allowed size ($maxBytes bytes)" }
                    output.write(buffer, 0, read)
                    onProgress(read.toLong())
                }
            }
        }
        currentCoroutineContext().ensureActive()
        check(staging.renameTo(destination)) { "Cannot commit cache file: $destination" }
        committed = true
        return destination
    } finally {
        if (!committed) {
            staging.delete()
            input.close()
        }
    }
}

private const val COPY_BUFFER_SIZE = 64 * 1024

/** Deletes only regular, non-symlink files that are direct children of [root]. */
fun deleteOwnedCacheFiles(root: File, files: List<File>): Int {
    if (Files.isSymbolicLink(root.toPath()) || !root.isDirectory) return 0
    val canonicalRoot = root.canonicalFile
    var deleted = 0
    for (file in files) {
        if (Files.isSymbolicLink(file.toPath())) continue
        val parent = file.parentFile ?: continue
        if (Files.isSymbolicLink(parent.toPath())) continue
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: continue
        if (parent.canonicalFile != canonicalRoot || canonical.parentFile != canonicalRoot || !file.isFile) continue
        if (file.delete()) deleted++
    }
    return deleted
}
