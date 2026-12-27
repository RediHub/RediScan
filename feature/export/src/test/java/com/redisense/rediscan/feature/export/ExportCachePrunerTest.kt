package com.redisense.rediscan.feature.export

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportCachePrunerTest {
    @Test
    fun removesOnlyExportsOlderThanRecipientAccessWindow() {
        val root = Files.createTempDirectory("export-pruner-test").toFile()
        try {
            val stale = File(root, "stale.pdf").apply { writeText("old") }
            val recent = File(root, "recent.pdf").apply { writeText("ready to share") }
            stale.setLastModified(System.currentTimeMillis() - MAX_EXPORT_AGE_MILLIS - 60_000)
            recent.setLastModified(System.currentTimeMillis() - MAX_EXPORT_AGE_MILLIS + 60_000)

            pruneStaleExports(root)

            assertFalse(stale.exists())
            assertTrue(recent.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}

private const val MAX_EXPORT_AGE_MILLIS = 24L * 60 * 60 * 1000
