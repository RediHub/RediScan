package com.redisense.rediscan.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewPageBadgeTrackerTest {

    @Test
    fun marksClearsOnViewAndClearsAll() {
        val tracker = NewPageBadgeTracker()
        assertTrue(tracker.newPageIds.value.isEmpty())
        assertTrue(tracker.newDocumentIds.value.isEmpty())
        assertTrue(tracker.newFolderIds.value.isEmpty())

        tracker.markNew("p1")
        tracker.markNew("p2")
        tracker.markNew("")
        assertEquals(setOf("p1", "p2"), tracker.newPageIds.value)

        tracker.clear("p1")
        assertFalse("p1" in tracker.newPageIds.value)
        assertTrue("p2" in tracker.newPageIds.value)

        tracker.markDocumentNew("d1")
        tracker.markDocumentNew("d2")
        tracker.markDocumentNew("")
        assertEquals(setOf("d1", "d2"), tracker.newDocumentIds.value)
        tracker.clearDocument("d1")
        assertFalse("d1" in tracker.newDocumentIds.value)
        assertTrue("d2" in tracker.newDocumentIds.value)

        tracker.markFolderNew("f1")
        tracker.markFolderNew("f2")
        tracker.markFolderNew("")
        assertEquals(setOf("f1", "f2"), tracker.newFolderIds.value)
        tracker.clearFolder("f1")
        assertFalse("f1" in tracker.newFolderIds.value)
        assertTrue("f2" in tracker.newFolderIds.value)

        tracker.markNew("p3")
        tracker.requestRevealDocument("d3")
        assertEquals("d3", tracker.pendingRevealDocumentId.value)
        tracker.clearAll()
        assertTrue(tracker.newPageIds.value.isEmpty())
        assertTrue(tracker.newDocumentIds.value.isEmpty())
        assertTrue(tracker.newFolderIds.value.isEmpty())
        assertEquals(null, tracker.pendingRevealDocumentId.value)
    }

    @Test
    fun revealDocumentOnlyConsumesMatchingId() {
        val tracker = NewPageBadgeTracker()
        assertEquals(null, tracker.pendingRevealDocumentId.value)

        tracker.requestRevealDocument("")
        assertEquals(null, tracker.pendingRevealDocumentId.value)

        tracker.requestRevealDocument("doc-1")
        assertEquals("doc-1", tracker.pendingRevealDocumentId.value)

        tracker.consumeRevealDocument("doc-other")
        assertEquals("doc-1", tracker.pendingRevealDocumentId.value)

        tracker.consumeRevealDocument("doc-1")
        assertEquals(null, tracker.pendingRevealDocumentId.value)
    }

    @Test
    fun clearPagesRemovesOnlySpecifiedIds() {
        val tracker = NewPageBadgeTracker()
        tracker.markNew("p1")
        tracker.markNew("p2")
        tracker.markNew("p3")
        tracker.markNew("other-doc-p1")

        tracker.clearPages(emptySet())
        assertEquals(setOf("p1", "p2", "p3", "other-doc-p1"), tracker.newPageIds.value)

        tracker.clearPages(setOf("p1", "p3", "non-existent"))
        assertEquals(setOf("p2", "other-doc-p1"), tracker.newPageIds.value)
    }
}
