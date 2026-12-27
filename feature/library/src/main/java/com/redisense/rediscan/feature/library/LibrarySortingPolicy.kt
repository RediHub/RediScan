package com.redisense.rediscan.feature.library

import com.redisense.rediscan.core.data.LibraryRow
import java.util.Locale

enum class LibrarySort { NAME, CREATED, MODIFIED, SIZE, PAGE_COUNT }
enum class LibrarySortDirection { ASCENDING, DESCENDING }

/** Existing per-field defaults; an explicit direction chosen by the user overrides these defaults. */
internal fun LibrarySort.defaultDirection(): LibrarySortDirection = when (this) {
    LibrarySort.NAME -> LibrarySortDirection.ASCENDING
    LibrarySort.CREATED, LibrarySort.MODIFIED, LibrarySort.SIZE, LibrarySort.PAGE_COUNT ->
        LibrarySortDirection.DESCENDING
}

/** Folders remain above documents; their only sortable field is their name. */
internal fun sortLibraryRows(
    rows: List<LibraryRow>,
    sort: LibrarySort,
    direction: LibrarySortDirection,
): List<LibraryRow> {
    val nameComparator = compareBy<LibraryRow.Folder> { it.entity.name.lowercase(Locale.ROOT) }
    val folderDirection = if (sort == LibrarySort.NAME) direction else LibrarySortDirection.ASCENDING
    val folders = rows.filterIsInstance<LibraryRow.Folder>().let {
        if (folderDirection == LibrarySortDirection.ASCENDING) it.sortedWith(nameComparator)
        else it.sortedWith(nameComparator.reversed())
    }
    val documents = rows.filterIsInstance<LibraryRow.Document>()
    val documentComparator = when (sort) {
        LibrarySort.NAME -> compareBy<LibraryRow.Document> { it.entity.name.lowercase(Locale.ROOT) }
        LibrarySort.CREATED -> compareBy { it.entity.createdAt }
        LibrarySort.MODIFIED -> compareBy { it.entity.modifiedAt }
        LibrarySort.SIZE -> compareBy { it.sizeBytes }
        LibrarySort.PAGE_COUNT -> compareBy { it.pageCount }
    }
    val sortedDocuments = if (direction == LibrarySortDirection.ASCENDING) {
        documents.sortedWith(documentComparator)
    } else {
        documents.sortedWith(documentComparator.reversed())
    }
    return folders + sortedDocuments
}
