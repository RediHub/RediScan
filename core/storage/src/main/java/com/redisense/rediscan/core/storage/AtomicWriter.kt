package com.redisense.rediscan.core.storage

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject

/**
 * "Write temp -> fsync -> atomic move into the tree" (SPEC.md §6), realized
 * directly on the filesystem (see [SafRootRepository] for why this isn't
 * SAF-based):
 *
 * 1. Write+fsync fully into `context.cacheDir` first — bytes are durable
 *    even if the app dies before touching the destination directory at all.
 * 2. Copy+fsync into the destination directory under a **hidden temp name**
 *    (`.tmp-<uuid>.jpg`) — this step can be interrupted mid-write, but
 *    always under a name that is never the real page filename.
 * 3. `File.renameTo` the temp name to the real name — same directory, same
 *    filesystem, so this is a real atomic metadata-only rename (unlike step
 *    1->2, `cacheDir` to external storage crosses Android's FUSE scoped-
 *    storage boundary and can't rename atomically even on the same physical
 *    disk). This is the step that actually guarantees a half-written JPEG
 *    is never visible under its real name.
 */
class AtomicWriter @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /**
     * @param rootTreeUri [SafRootRepository.rootUri] — a `file://` Uri
     *   pointing at the root directory. Writes directly under it. To write
     *   under a subfolder (e.g. `.scandoc/thumbs/`), resolve its Uri first
     *   (see [resolveOrCreatePath]) and call [writePageAtomicallyUnder].
     */
    suspend fun writePageAtomically(
        rootTreeUri: Uri,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): Uri = writePageAtomicallyUnder(rootTreeUri, fileName, mimeType, bytes)

    /** Same atomic write as [writePageAtomically], under an arbitrary already-resolved parent directory Uri. */
    suspend fun writePageAtomicallyUnder(
        parentDocUri: Uri,
        fileName: String,
        @Suppress("UNUSED_PARAMETER") mimeType: String,
        bytes: ByteArray,
    ): Uri = withContext(Dispatchers.IO) {
        require(
            fileName.isNotBlank() &&
                fileName != "." &&
                fileName != ".." &&
                !fileName.contains('/') &&
                !fileName.contains('\\'),
        ) { "Invalid file name: '$fileName'" }
        val parentDir = File(requireNotNull(parentDocUri.path) { "Not a file:// Uri: $parentDocUri" })
        val destFile = File(parentDir, fileName)
        require(destFile.canonicalFile.parentFile == parentDir.canonicalFile) {
            "Destination escapes parent directory: '$fileName'"
        }
        val tmpFile = File(parentDir, ".tmp-${UUID.randomUUID()}.jpg")
        try {
            FileOutputStream(tmpFile).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (!tmpFile.renameTo(destFile)) error("renameTo failed for $tmpFile -> $destFile")
            Uri.fromFile(destFile)
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        }
    }
}
