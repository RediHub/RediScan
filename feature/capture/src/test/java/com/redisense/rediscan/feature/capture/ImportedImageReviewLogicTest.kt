package com.redisense.rediscan.feature.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportedImageReviewLogicTest {
    private data class FakePage(val id: String, val fileExists: Boolean = true)

    @Test
    fun preparedSessionSeedsInitialPagesWithoutMissingDrafts() {
        val sessionPages = listOf(FakePage("0"), FakePage("2"))
        val initial = selectInitialImportPages(
            sessionPages = sessionPages,
            deletedPageIds = emptySet(),
            idOf = { it.id },
            isValidFile = { it.fileExists },
            restoredPages = { emptyList() },
        )

        assertEquals(sessionPages, initial)

        val missing = findMissingImportDraftIds(
            reviewPrepared = true,
            handoffPending = false,
            sourceIndices = 0..2,
            pdfIndexes = setOf(1),
            deletedPageIds = emptySet(),
            presentPageIds = initial.map { it.id }.toSet(),
        )
        assertTrue(missing.isEmpty())
    }

    @Test
    fun missingDraftsReconcileWhenPagesArriveOrAreDeleted() {
        val missingBefore = findMissingImportDraftIds(
            reviewPrepared = true,
            handoffPending = false,
            sourceIndices = 0..2,
            pdfIndexes = setOf(1),
            deletedPageIds = emptySet(),
            presentPageIds = emptySet(),
        )
        assertEquals(setOf("0", "2"), missingBefore)

        val missingAfter = findMissingImportDraftIds(
            reviewPrepared = true,
            handoffPending = false,
            sourceIndices = 0..2,
            pdfIndexes = setOf(1),
            deletedPageIds = setOf("2"),
            presentPageIds = setOf("0"),
        )
        assertTrue(missingAfter.isEmpty())
    }

    @Test
    fun skipCornerDetectionUsesFullFrameWithoutCallingDetector() {
        var detectorCalled = false
        val skipped = resolveImportQuad(
            skipCornerDetection = true,
            fullFrame = { "fullFrame" },
            detect = {
                detectorCalled = true
                "detected"
            },
        )
        assertEquals("fullFrame", skipped)
        assertFalse(detectorCalled)

        val detected = resolveImportQuad(
            skipCornerDetection = false,
            fullFrame = { "fullFrame" },
            detect = {
                detectorCalled = true
                "detected"
            },
        )
        assertEquals("detected", detected)
        assertTrue(detectorCalled)

        val fallback = resolveImportQuad(
            skipCornerDetection = false,
            fullFrame = { "fullFrame" },
            detect = { null },
        )
        assertEquals("fullFrame", fallback)
    }

    @Test
    fun isFullFrameQuadDetectsExactAndSlightlyJitteredFullFrameOnly() {
        assertTrue(isFullFrameQuad(0f, 0f, 1999f, 0f, 1999f, 2999f, 0f, 2999f, 2000, 3000))
        assertTrue(isFullFrameQuad(0.5f, 0.4f, 2000f, 0.2f, 1999.6f, 3000f, 0.3f, 2999.2f, 2000, 3000))
        assertFalse(isFullFrameQuad(12f, 0f, 1999f, 0f, 1999f, 2999f, 0f, 2999f, 2000, 3000))
        assertFalse(isFullFrameQuad(0f, 0f, 1950f, 0f, 1999f, 2999f, 0f, 2999f, 2000, 3000))
    }
}
