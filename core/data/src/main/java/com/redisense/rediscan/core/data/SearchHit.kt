package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.imaging.EnhanceMode

/** One matching page — SPEC.md §9's search UX groups these by [docId]/[docName]. */
data class SearchHit(
    val page: PageEntity,
    val docId: String,
    val docName: String,
    val snippet: String,
    val pageNumber: Int = 1,
    val isNameMatch: Boolean = false,
    val totalPageCount: Int = 1,
)

/** null = no constraint on that dimension. */
data class SearchFilters(
    val folderId: String? = null,
    val enhanceMode: EnhanceMode? = null,
    val hasText: Boolean? = null,
    val dateFrom: Long? = null,
    val dateTo: Long? = null,
)

/** A search-hit highlight box, normalized (0..1) against the page's own width/height — see [ScanLibraryRepository.findSearchHighlights]. */
data class NormalizedRect(val left: Float, val top: Float, val width: Float, val height: Float)
