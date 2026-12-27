package com.redisense.rediscan.core.storage

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Locates (creating if absent) the `.scandoc/` metadata directory tree
 * under the user's SAF root (SPEC.md §3's on-disk layout). Batch 4 only
 * needs `.scandoc/thumbs/`; other `.scandoc/` subpaths (op-log, etc.) are a
 * later batch's concern.
 */
@Singleton
class ScandocPaths @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /** Returns the document Uri for `.scandoc/thumbs/` under [rootTreeUri], creating it if needed. */
    suspend fun getOrCreateThumbsDir(rootTreeUri: Uri): Uri =
        resolveOrCreatePath(context, rootTreeUri, listOf(".scandoc", "thumbs"))

    /** Returns the document Uri for `.scandoc/ocr/` under [rootTreeUri], creating it if needed — SPEC.md §9's OCR sidecar directory. */
    suspend fun getOrCreateOcrDir(rootTreeUri: Uri): Uri =
        resolveOrCreatePath(context, rootTreeUri, listOf(".scandoc", "ocr"))

    /** Returns the document Uri for `.scandoc/signatures/` under [rootTreeUri], creating it if needed — the signature asset library's flat blob store. */
    suspend fun getOrCreateSignaturesDir(rootTreeUri: Uri): Uri =
        resolveOrCreatePath(context, rootTreeUri, listOf(".scandoc", "signatures"))
}
