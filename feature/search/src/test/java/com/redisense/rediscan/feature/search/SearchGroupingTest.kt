package com.redisense.rediscan.feature.search

import com.redisense.rediscan.core.data.PageEntity
import com.redisense.rediscan.core.data.SearchHit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchGroupingTest {

    private fun fakePage(id: String, docId: String, rank: Long) = PageEntity(
        id = id,
        docId = docId,
        rank = rank,
        blobHash = "hash-$id",
        prevBlobHash = null,
        enhanceMode = 0,
        width = 100,
        height = 100,
        sizeBytes = 100L,
        ocrHash = null,
        deleted = false,
    )

    @Test
    fun groupSearchHitsPreservesNameMatchFirstAndCollapsedTotalPageCount() = runBlocking {
        val hits = listOf(
            SearchHit(
                page = fakePage("p-title-1", "doc-title", 0L),
                docId = "doc-title",
                docName = "Prescription",
                snippet = "Prescription",
                pageNumber = 1,
                isNameMatch = true,
                totalPageCount = 42,
            ),
            SearchHit(
                page = fakePage("p-ocr-2", "doc-ocr", 1L),
                docId = "doc-ocr",
                docName = "Clinic Notes",
                snippet = "take **prescription** daily",
                pageNumber = 2,
                isNameMatch = false,
            ),
            SearchHit(
                page = fakePage("p-ocr-5", "doc-ocr", 4L),
                docId = "doc-ocr",
                docName = "Clinic Notes",
                snippet = "refill **prescription**",
                pageNumber = 5,
                isNameMatch = false,
            ),
        )

        val grouped = groupSearchHits(hits) { null }

        assertEquals(2, grouped.size)
        assertEquals("doc-title", grouped[0].docId)
        assertTrue(grouped[0].isNameMatch)
        assertEquals(1, grouped[0].hits.size)
        assertEquals(42, grouped[0].totalPageCount)

        assertEquals("doc-ocr", grouped[1].docId)
        assertFalse(grouped[1].isNameMatch)
        assertEquals(2, grouped[1].hits.size)
        assertEquals(2, grouped[1].totalPageCount)
    }
}
