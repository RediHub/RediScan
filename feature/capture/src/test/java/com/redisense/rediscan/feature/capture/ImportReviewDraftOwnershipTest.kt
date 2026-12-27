package com.redisense.rediscan.feature.capture

import java.nio.file.Files
import java.io.File
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportReviewDraftOwnershipTest {
    @Test
    fun cancellationCleanupRemovesOnlyItsReviewSession() {
        val cache = Files.createTempDirectory("import-review-test").toFile()
        try {
            val sessionId = UUID.randomUUID().toString()
            val owned = importReviewDraftDirectory(cache, sessionId).apply { mkdirs() }
            val sibling = importReviewDraftDirectory(cache, UUID.randomUUID().toString()).apply { mkdirs() }
            File(owned, "draft.png").writeBytes(byteArrayOf(1, 2, 3))

            deleteImportReviewDraftDirectory(cache, sessionId)

            assertFalse(owned.exists())
            assertTrue(sibling.isDirectory)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun sessionDirectoryRejectsPathTraversalIds() {
        importReviewDraftDirectory(java.io.File("/tmp/cache"), "../../other")
    }

    @Test
    fun successfulSaveKeepsApprovedInputsAndRemovesFailedAttemptFiles() {
        val cache = Files.createTempDirectory("import-review-prune").toFile()
        try {
            val id = UUID.randomUUID().toString()
            val draft = importReviewDraftDirectory(cache, id).apply { mkdirs() }
            val approved = File(File(draft, "image_1").apply { mkdirs() }, "kept.png").apply { writeText("kept") }
            val failed = File(File(draft, "image_0").apply { mkdirs() }, "deleted.png").apply { writeText("failed") }
            val raw = File(draft, "upright_1.png").apply { writeText("raw") }
            val other = importReviewDraftDirectory(cache, UUID.randomUUID().toString()).apply { mkdirs() }
            pruneImportReviewDrafts(cache, id, listOf(approved))
            assertTrue(approved.exists())
            assertFalse(failed.exists())
            assertFalse(raw.exists())
            assertTrue(other.exists())
        } finally { cache.deleteRecursively() }
    }
}
