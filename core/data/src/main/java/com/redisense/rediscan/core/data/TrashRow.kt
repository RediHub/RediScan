package com.redisense.rediscan.core.data

/** One row of the Trash listing (SPEC.md §8.3 — tombstones ARE the Trash). */
sealed interface TrashRow {
    data class Folder(val entity: FolderEntity) : TrashRow
    data class Document(val entity: DocumentEntity) : TrashRow
    data class Page(val entity: PageEntity, val docName: String) : TrashRow
}
