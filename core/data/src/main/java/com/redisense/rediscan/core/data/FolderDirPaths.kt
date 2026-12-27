package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.storage.sanitize

/**
 * Physical on-disk directory segment for a Folder/Document: `"<sanitized name> ~<first 4 hex of
 * id>"`. The name portion is NOT stable across rename — [OpLogApplier]'s directory-relocation
 * step is what keeps the actual files from being orphaned when it changes.
 */
fun folderSegment(name: String, id: String): String {
    val safeIdPrefix = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(4).ifEmpty { "0000" }
    return "${sanitize(name)} ~$safeIdPrefix"
}

/** Ancestor chain segments, root-to-leaf, ending with [folderId] itself; returns null if an ancestor is missing or cyclic. */
suspend fun folderPathSegmentsOrNull(folderDao: FolderDao, folderId: String?): List<String>? {
    val segments = mutableListOf<String>()
    val visited = HashSet<String>()
    var currentId = folderId
    while (currentId != null) {
        if (!visited.add(currentId)) return null
        val folder = folderDao.getById(currentId) ?: return null
        segments.add(0, folderSegment(folder.name, folder.id))
        currentId = folder.parentId
    }
    return segments
}

/** Ancestor chain segments, root-to-leaf, ending with [folderId] itself (not just its ancestors). */
suspend fun folderPathSegments(folderDao: FolderDao, folderId: String?): List<String> =
    folderPathSegmentsOrNull(folderDao, folderId) ?: error("Folder $folderId not found")

suspend fun documentFolderSegments(folderDao: FolderDao, doc: DocumentEntity): List<String> =
    folderPathSegments(folderDao, doc.parentId) + folderSegment(doc.name, doc.id)

/**
 * Same shape as [documentFolderSegments] / a folder's own path, but takes an explicit name +
 * parentId instead of reading them off an already-committed row — lets a caller diff a
 * not-yet-applied rename or move's old on-disk path against its new one before the DB write lands.
 */
suspend fun dirSegmentsFor(folderDao: FolderDao, id: String, name: String, parentId: String?): List<String> =
    folderPathSegments(folderDao, parentId) + folderSegment(name, id)

suspend fun dirSegmentsForOrNull(folderDao: FolderDao, id: String, name: String, parentId: String?): List<String>? =
    folderPathSegmentsOrNull(folderDao, parentId)?.plus(folderSegment(name, id))
