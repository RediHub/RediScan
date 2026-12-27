package com.redisense.rediscan.feature.library

import com.redisense.rediscan.core.data.DocumentEntity
import com.redisense.rediscan.core.data.FolderEntity
import com.redisense.rediscan.core.data.LibraryRow
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySortingPolicyTest {
    private val rows = listOf(
        document("a", "Alpha", created = 100, modified = 300, bytes = 300, pages = 3),
        document("b", "Bravo", created = 300, modified = 100, bytes = 100, pages = 1),
        document("c", "Charlie", created = 200, modified = 200, bytes = 200, pages = 2),
    )

    @Test
    fun eachSortFieldUsesItsMatchingDocumentValueInEitherDirection() {
        assertOrder(LibrarySort.NAME, LibrarySortDirection.DESCENDING, "c", "b", "a")
        assertOrder(LibrarySort.CREATED, LibrarySortDirection.ASCENDING, "a", "c", "b")
        assertOrder(LibrarySort.CREATED, LibrarySortDirection.DESCENDING, "b", "c", "a")
        assertOrder(LibrarySort.MODIFIED, LibrarySortDirection.ASCENDING, "b", "c", "a")
        assertOrder(LibrarySort.SIZE, LibrarySortDirection.DESCENDING, "a", "c", "b")
        assertOrder(LibrarySort.PAGE_COUNT, LibrarySortDirection.ASCENDING, "b", "c", "a")
    }

    @Test
    fun fieldDefaultsPreserveExistingNameAscendingAndMetadataDescendingBehavior() {
        assertEquals(LibrarySortDirection.ASCENDING, LibrarySort.NAME.defaultDirection())
        for (sort in listOf(LibrarySort.CREATED, LibrarySort.MODIFIED, LibrarySort.SIZE, LibrarySort.PAGE_COUNT)) {
            assertEquals(LibrarySortDirection.DESCENDING, sort.defaultDirection())
        }
    }

    @Test
    fun foldersStayAboveDocumentsAndFollowNameDirectionWhenNameIsSelected() {
        val mixed = listOf(
            document("b", "Bravo", created = 1, modified = 1, bytes = 1, pages = 1),
            folder("fa", "Alpha folder"),
            document("a", "Alpha", created = 2, modified = 2, bytes = 2, pages = 2),
            folder("fz", "Zulu folder"),
        )

        assertEquals(
            listOf("fz", "fa", "b", "a"),
            sortLibraryRows(mixed, LibrarySort.NAME, LibrarySortDirection.DESCENDING).map(::rowId),
        )
    }

    @Test
    fun destinationDocWithHigherModifiedAtSortsAboveSourceDocAfterPageMove() {
        val srcNow = 1_000_000L
        val destNow = maxOf(srcNow + 1L, srcNow)
        val afterMove = listOf(
            document("src", "Source Doc", created = 500, modified = srcNow, bytes = 100, pages = 1),
            document("dest", "Dest Doc", created = 400, modified = destNow, bytes = 200, pages = 2),
        )
        assertEquals(
            listOf("dest", "src"),
            sortLibraryRows(afterMove, LibrarySort.MODIFIED, LibrarySortDirection.DESCENDING).map(::rowId),
        )
    }

    private fun assertOrder(sort: LibrarySort, direction: LibrarySortDirection, vararg ids: String) {
        assertEquals(ids.toList(), sortLibraryRows(rows, sort, direction).map(::rowId))
    }

    private fun document(id: String, name: String, created: Long, modified: Long, bytes: Long, pages: Int) =
        LibraryRow.Document(
            entity = DocumentEntity(id, name, parentId = null, rank = 0L, deleted = false,
                createdAt = created, modifiedAt = modified),
            thumbnailPage = null,
            pageCount = pages,
            sizeBytes = bytes,
        )

    private fun folder(id: String, name: String) = LibraryRow.Folder(
        entity = FolderEntity(id, name, parentId = null, rank = 0L, deleted = false),
        thumbnailPage = null,
        folderCount = 0,
        docCount = 0,
    )

    private fun rowId(row: LibraryRow): String = when (row) {
        is LibraryRow.Folder -> row.entity.id
        is LibraryRow.Document -> row.entity.id
    }
}
