package com.redisense.rediscan.core.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PathReconcilerTest {

    @Test
    fun rootFolder_computesFlatPath() {
        val state = Materializer.materialize(
            listOf(upsert(EntityType.folder, "work1", h(1), "A", "name" to "Work", "parentId" to null)),
        )
        val paths = PathReconciler.computePaths(state)
        assertEquals("Work ~work", paths.getValue("work1"))
    }

    @Test
    fun nestedDocument_composesParentPath() {
        val state = Materializer.materialize(
            listOf(
                upsert(EntityType.folder, "work1", h(1), "A", "name" to "Work", "parentId" to null),
                upsert(EntityType.document, "doc1", h(1), "A", "name" to "Scan", "parentId" to "work1"),
            ),
        )
        val paths = PathReconciler.computePaths(state)
        assertEquals("Work ~work/Scan ~doc1", paths.getValue("doc1"))
    }

    @Test
    fun folderMove_recomputesPathFromNewParent() {
        val ops = listOf(
            upsert(EntityType.folder, "work1", h(1), "A", "name" to "Work", "parentId" to null),
            upsert(EntityType.folder, "arch1", h(1), "A", "name" to "Archive", "parentId" to null),
            upsert(EntityType.document, "doc1", h(1), "A", "name" to "Scan", "parentId" to "work1"),
            upsert(EntityType.document, "doc1", h(2), "A", "parentId" to "arch1"),
        )
        val paths = PathReconciler.computePaths(Materializer.materialize(ops))
        assertEquals("Archive ~arch/Scan ~doc1", paths.getValue("doc1"))
    }

    @Test
    fun deletedEntities_excludedFromOutput() {
        val ops = listOf(
            upsert(EntityType.folder, "work1", h(1), "A", "name" to "Work", "parentId" to null),
            delete(EntityType.folder, "work1", h(2), "A"),
        )
        val paths = PathReconciler.computePaths(Materializer.materialize(ops))
        assertFalse(paths.containsKey("work1"))
    }

    @Test
    fun maliciousName_neverEscapesItsOwnPathComponent() {
        // Proves PathReconciler actually routes the name through sanitize()
        // per component — not re-testing sanitize()'s own internals (already
        // covered by core/storage's SanitizeTest). No '/' survives, so the
        // composed multi-segment path can never grow an extra traversal
        // component from a malicious name — that's the real invariant.
        val ops = listOf(
            upsert(EntityType.folder, "work1", h(1), "A", "name" to "Work", "parentId" to null),
            upsert(EntityType.document, "evil1", h(1), "A", "name" to "../../../etc", "parentId" to "work1"),
        )
        val path = PathReconciler.computePaths(Materializer.materialize(ops)).getValue("evil1")
        assertEquals(2, path.split("/").size) // exactly "Work ~work" / "<sanitized evil name> ~evi1" — no extra segments smuggled in
        assertFalse(path.split("/").any { it.contains("/") })
    }

    @Test
    fun sameNameDifferentIds_distinctPaths_viaIdSuffix() {
        val ops = listOf(
            upsert(EntityType.folder, "aaaa1111", h(1), "A", "name" to "Work", "parentId" to null),
            upsert(EntityType.folder, "bbbb2222", h(1), "A", "name" to "Work", "parentId" to null),
        )
        val paths = PathReconciler.computePaths(Materializer.materialize(ops))
        assertFalse(paths.getValue("aaaa1111") == paths.getValue("bbbb2222"))
    }
}
