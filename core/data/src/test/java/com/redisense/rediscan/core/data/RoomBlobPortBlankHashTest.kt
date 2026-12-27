package com.redisense.rediscan.core.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RoomBlobPortBlankHashTest {

    private fun page(blobHash: String, ocrHash: String? = null, sizeBytes: Long = 0L) = PageEntity(
        id = "p1",
        docId = "d1",
        rank = 0L,
        blobHash = blobHash,
        prevBlobHash = null,
        width = 1000,
        height = 1400,
        sizeBytes = sizeBytes,
        enhanceMode = 0,
        ocrHash = ocrHash,
        deleted = false,
        imageFormat = "JPEG",
    )

    @Test
    fun blankBlobHashAndBlankOcrHashAreSkippedWithoutCallingResolvers() = runBlocking {
        val missing = isPageMissingLocalArtifacts(
            page = page(blobHash = "", ocrHash = "", sizeBytes = 0L),
            hasThumb = { fail("hasThumb should not be called for blank blobHash"); false },
            hasOcrSidecar = { fail("hasOcrSidecar should not be called for blank ocrHash"); false },
        )
        assertFalse(missing)
    }

    @Test
    fun blankBlobHashWithValidMissingOcrHashStillFlagsMissingOcr() = runBlocking {
        val missing = isPageMissingLocalArtifacts(
            page = page(blobHash = "", ocrHash = "deadbeef", sizeBytes = 0L),
            hasThumb = { fail("hasThumb should not be called for blank blobHash"); false },
            hasOcrSidecar = { false },
        )
        assertTrue(missing)
    }

    @Test
    fun validBlobHashWithMissingThumbFlagsMissing() = runBlocking {
        val missing = isPageMissingLocalArtifacts(
            page = page(blobHash = "abcd1234", ocrHash = null, sizeBytes = 1234L),
            hasThumb = { false },
            hasOcrSidecar = { true },
        )
        assertTrue(missing)
    }

    @Test
    fun validBlobHashWithThumbAndSizePresentIsNotMissing() = runBlocking {
        val missing = isPageMissingLocalArtifacts(
            page = page(blobHash = "abcd1234", ocrHash = "deadbeef", sizeBytes = 1234L),
            hasThumb = { true },
            hasOcrSidecar = { true },
        )
        assertFalse(missing)
    }

    @Test
    fun computeLiveDocumentIdsExcludesTrashedDocsAndDocsUnderTrashedFolders() {
        val liveFolder = FolderEntity(id = "f-live", parentId = null, name = "Work", rank = 0L, deleted = false)
        val trashedFolder = FolderEntity(id = "f-trash", parentId = null, name = "Old", rank = 1L, deleted = true)
        val childUnderTrashed = FolderEntity(id = "f-child", parentId = "f-trash", name = "Sub", rank = 0L, deleted = false)
        val docRoot = DocumentEntity(id = "d-root", parentId = null, name = "Root", rank = 0L, deleted = false, createdAt = 1L, modifiedAt = 1L)
        val docLive = DocumentEntity(id = "d-live", parentId = "f-live", name = "Live", rank = 0L, deleted = false, createdAt = 1L, modifiedAt = 1L)
        val docTrashed = DocumentEntity(id = "d-trash", parentId = null, name = "Trashed", rank = 1L, deleted = true, createdAt = 1L, modifiedAt = 1L)
        val docInTrashedFolder = DocumentEntity(id = "d-in-trash", parentId = "f-child", name = "Nested", rank = 0L, deleted = false, createdAt = 1L, modifiedAt = 1L)

        val live = computeLiveDocumentIds(
            documents = listOf(docRoot, docLive, docTrashed, docInTrashedFolder),
            folders = listOf(liveFolder, trashedFolder, childUnderTrashed),
        )
        assertTrue("d-root" in live)
        assertTrue("d-live" in live)
        assertFalse("d-trash" in live)
        assertFalse("d-in-trash" in live)
    }
}
