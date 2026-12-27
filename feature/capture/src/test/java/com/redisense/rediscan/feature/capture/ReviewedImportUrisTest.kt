package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class ReviewedImportUrisTest {
    @Test
    fun replacesReviewedImagesWithoutChangingMixedBatchOrder() {
        val original = listOf("content://provider/a.jpg", "content://provider/book.pdf", "content://provider/b.png")

        val result = mergeReviewedImportUris(
            originalUris = original,
            pdfIndexes = setOf(1),
            approvedImageUris = mapOf(0 to "file:///cache/a.png", 2 to "file:///cache/b.png"),
        )

        assertEquals(listOf("file:///cache/a.png", original[1], "file:///cache/b.png"), result)
    }

    @Test
    fun deletedImageIsOmittedWhilePdfAndLaterPagesRemain() {
        val original = listOf("content://provider/a.jpg", "content://provider/book.pdf", "content://provider/b.jpg")

        val result = mergeReviewedImportUris(
            originalUris = original,
            pdfIndexes = setOf(1),
            approvedImageUris = mapOf(2 to "file:///cache/b.png"),
        )

        assertEquals(listOf(original[1], "file:///cache/b.png"), result)
    }
}
