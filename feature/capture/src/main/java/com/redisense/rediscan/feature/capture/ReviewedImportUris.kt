package com.redisense.rediscan.feature.capture

/** Keeps the original batch order while replacing reviewed images and omitting deleted images. */
internal fun mergeReviewedImportUris(
    originalUris: List<String>,
    pdfIndexes: Set<Int>,
    approvedImageUris: Map<Int, String>,
): List<String> = buildList {
    originalUris.forEachIndexed { index, original ->
        if (index in pdfIndexes) add(original)
        else approvedImageUris[index]?.let { add(it) }
    }
}
