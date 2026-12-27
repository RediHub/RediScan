package com.redisense.rediscan.feature.capture

import java.io.File
import java.nio.file.Files
import java.util.UUID

internal fun importReviewDraftDirectory(cacheDir: File, sessionId: String): File {
    val safeSessionId = UUID.fromString(sessionId).toString()
    return File(File(cacheDir, "shared_imports"), "review_$safeSessionId")
}

/** Removes only this validated review session below the app-owned shared-import cache root. */
internal fun deleteImportReviewDraftDirectory(cacheDir: File, sessionId: String) {
    val root = File(cacheDir, "shared_imports")
    val draft = importReviewDraftDirectory(cacheDir, sessionId)
    if (!root.isDirectory || Files.isSymbolicLink(root.toPath()) || Files.isSymbolicLink(draft.toPath())) return
    val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return
    val canonicalDraft = runCatching { draft.canonicalFile }.getOrNull() ?: return
    if (canonicalDraft.parentFile == canonicalRoot && canonicalDraft.isDirectory) canonicalDraft.deleteRecursively()
}

/** After Save, keep only approved worker inputs; failed earlier Save attempts leave no orphans. */
internal fun pruneImportReviewDrafts(cacheDir: File, sessionId: String, approvedFiles: Collection<File>) {
    val draft = importReviewDraftDirectory(cacheDir, sessionId)
    val root = File(cacheDir, "shared_imports")
    if (!draft.isDirectory || Files.isSymbolicLink(root.toPath()) || Files.isSymbolicLink(draft.toPath())) return
    val canonical = draft.canonicalFile
    if (canonical.parentFile != root.canonicalFile) return
    val keep = approvedFiles.mapTo(mutableSetOf()) { it.canonicalFile }
    draft.walkBottomUp().onEnter { !Files.isSymbolicLink(it.toPath()) }.forEach { file ->
        if (file != draft && Files.isSymbolicLink(file.toPath())) file.delete()
        else if (file.isFile && file.canonicalFile !in keep) file.delete()
        else if (file.isDirectory && file.list()?.isEmpty() == true) file.delete()
    }
}
