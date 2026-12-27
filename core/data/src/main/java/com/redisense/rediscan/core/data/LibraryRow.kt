package com.redisense.rediscan.core.data

/** One row of a Library listing — a Folder or a Document, both carrying enough to render DESIGN_PROMPT.md §2's two-line hierarchy. */
sealed interface LibraryRow {
    data class Folder(
        val entity: FolderEntity,
        val thumbnailPage: PageEntity?,
        val folderCount: Int,
        val docCount: Int,
        val thumbnailPages: List<PageEntity> = listOfNotNull(thumbnailPage),
    ) : LibraryRow

    data class Document(
        val entity: DocumentEntity,
        val thumbnailPage: PageEntity?,
        val pageCount: Int,
        val sizeBytes: Long,
        val latestHlc: String? = null,
    ) : LibraryRow
}
