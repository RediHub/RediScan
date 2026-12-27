package com.redisense.rediscan.core.storage

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Walks (creating as needed) an arbitrary-depth chain of directories under
 * [rootTreeUri] — a `file://` Uri (see [SafRootRepository]), one
 * `File.mkdir` per segment.
 *
 * Each segment must already be sanitize()'d by the caller — a defensive
 * check here rejects any segment containing a path separator, since that's
 * the one thing that could let a single path escape its intended parent
 * (SPEC.md §3's "verify the resolved path still lies inside the root").
 */
suspend fun resolveOrCreatePath(context: Context, rootTreeUri: Uri, segments: List<String>): Uri = withContext(Dispatchers.IO) {
    require(segments.size <= MAX_TREE_DEPTH) { "Path depth ${segments.size} exceeds cap of $MAX_TREE_DEPTH" }
    val rootDir = File(requireNotNull(rootTreeUri.path) { "Not a file:// Uri: $rootTreeUri" })
    val canonicalRoot = rootDir.canonicalFile
    var dir = rootDir
    for (segment in segments) {
        require(
            segment.isNotEmpty() &&
                segment != "." &&
                segment != ".." &&
                !segment.contains('/') &&
                !segment.contains('\\'),
        ) { "Segment '$segment' must be a safe single path segment" }
        dir = File(dir, segment)
        require(dir.canonicalFile.path.startsWith(canonicalRoot.path + File.separator)) {
            "Resolved path escapes root directory: '$segment'"
        }
        if (!dir.exists() && !dir.mkdirs()) error("Failed to create $dir")
    }
    Uri.fromFile(dir)
}

private const val MAX_TREE_DEPTH = 8 // SPEC.md §3

/**
 * Finds (never creates) a child file by exact name under [parentDocUri] —
 * used to resolve an already-written file's Uri (e.g. a page's thumbnail)
 * for display, where creating a same-named file on a miss would be a real
 * bug, not a fallback.
 */
suspend fun findChildDocumentUri(context: Context, treeUri: Uri, parentDocUri: Uri, name: String): Uri? =
    findChildDocument(parentDocUri) { it == name }

/**
 * Finds (never creates) a child file whose name *ends with* [suffix] — for
 * full-res page files, whose name is `<rank>~<pageId>~<blobHash>.jpg`
 * (SPEC.md §3). `rank` can change after the file is written (drag-reorder
 * updates the DB row without renaming the file), so reconstructing the
 * exact expected filename from the *current* rank is unreliable —
 * pageId+blobHash alone already uniquely identify the file, the same way
 * thumbnail filenames never included rank at all.
 */
suspend fun findChildDocumentUriBySuffix(context: Context, treeUri: Uri, parentDocUri: Uri, suffix: String): Uri? =
    findChildDocument(parentDocUri) { it.endsWith(suffix) }

private suspend fun findChildDocument(parentDocUri: Uri, matches: (String) -> Boolean): Uri? = withContext(Dispatchers.IO) {
    val parentDir = File(requireNotNull(parentDocUri.path) { "Not a file:// Uri: $parentDocUri" })
    parentDir.listFiles()?.firstOrNull { matches(it.name) }?.let { Uri.fromFile(it) }
}

/** Creates the empty `.nomedia` marker file at the root if absent (SPEC.md §3: "keeps scans out of Google Photos / Gallery"). Idempotent. */
suspend fun ensureNomediaFile(context: Context, rootTreeUri: Uri) {
    withContext(Dispatchers.IO) {
        val rootDir = File(requireNotNull(rootTreeUri.path) { "Not a file:// Uri: $rootTreeUri" })
        // rootUri no longer pre-creates this directory (it's a pure, disk-
        // I/O-free property read now — see SafRootRepository) — this can be
        // the very first write to it, e.g. a fresh install's first "New
        // folder" with no Document/page ever written yet.
        if (!rootDir.exists()) rootDir.mkdirs()
        val marker = File(rootDir, ".nomedia")
        if (!marker.exists()) marker.createNewFile()
    }
}
