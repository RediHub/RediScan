package com.redisense.rediscan.core.data

import org.junit.Assert.assertEquals
import org.junit.Test
import com.redisense.rediscan.core.imaging.EnhanceMode

class ImportCheckpointTest {
    private val twoUriState = listOf(
        UriImportState(uri = "content://a", docId = "docA", totalPages = 5, pagesCommitted = 2),
        UriImportState(uri = "content://b", docId = "docB", totalPages = 3, pagesCommitted = 0),
    )

    @Test
    fun `updates only the matching uri`() {
        val result = applyImportProgress(twoUriState, "content://a", 4)
        assertEquals(4, result.first { it.uri == "content://a" }.pagesCommitted)
        assertEquals(0, result.first { it.uri == "content://b" }.pagesCommitted)
    }

    @Test
    fun `leaves totalPages and docId untouched`() {
        val result = applyImportProgress(twoUriState, "content://a", 4)
        val updated = result.first { it.uri == "content://a" }
        assertEquals(5, updated.totalPages)
        assertEquals("docA", updated.docId)
    }

    @Test
    fun `unknown uri is a no-op`() {
        val result = applyImportProgress(twoUriState, "content://missing", 99)
        assertEquals(twoUriState, result)
    }

    @Test
    fun `sum across uris reflects the update`() {
        val result = applyImportProgress(twoUriState, "content://b", 3)
        assertEquals(2 + 3, result.sumOf { it.pagesCommitted })
    }

    @Test
    fun `selected image filter survives checkpoint encoding and progress updates`() {
        val state = listOf(twoUriState.first().copy(enhanceMode = EnhanceMode.CLEAN_DOCUMENT.nativeValue))
        val decoded = decodeImportCheckpoint(encodeImportCheckpoint(state))
        assertEquals(EnhanceMode.CLEAN_DOCUMENT.nativeValue, decoded.single().enhanceMode)
        val resumed = applyImportProgress(decoded, "content://a", 3).single()
        assertEquals(EnhanceMode.CLEAN_DOCUMENT.nativeValue, resumed.enhanceMode)
        assertEquals(3, resumed.pagesCommitted)
    }

    @Test
    fun `checkpoints written before filter field default to original`() {
        val oldJson = """[{"uri":"content://a","docId":"docA","totalPages":1,"pagesCommitted":0}]"""
        assertEquals(0, decodeImportCheckpoint(oldJson).single().enhanceMode)
    }

    @Test
    fun `PDF imports force original regardless of selected image filter`() {
        assertEquals(
            EnhanceMode.ORIGINAL.nativeValue,
            resolveImportedEnhanceMode(isPdf = true, requestedMode = EnhanceMode.CLEAN_DOCUMENT.nativeValue),
        )
        assertEquals(
            EnhanceMode.CLEAN_DOCUMENT.nativeValue,
            resolveImportedEnhanceMode(isPdf = false, requestedMode = EnhanceMode.CLEAN_DOCUMENT.nativeValue),
        )
    }
}
