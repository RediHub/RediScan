package com.redisense.rediscan.core.data

import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrphanFolderGuardTest {

    @Test
    fun skipsNonEmptyDocFolderWhenDbLooksEmpty() {
        val dir = Files.createTempDirectory("rediscan_guard_").toFile()
        try {
            val docDir = dir.resolve("Invoice~ab12").apply { mkdirs() }
            docDir.resolve("0001~p1~deadbeef.jpg").writeBytes(byteArrayOf(1, 2, 3))

            assertTrue(shouldSkipOrphanFolderDelete(dbLooksEmpty = true, dir = docDir))
            assertFalse(shouldSkipOrphanFolderDelete(dbLooksEmpty = false, dir = docDir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun allowsEmptyOrUnmarkedFolderWhenDbLooksEmpty() {
        val dir = Files.createTempDirectory("rediscan_guard_empty_").toFile()
        try {
            val emptyDocDir = dir.resolve("Empty~cd34").apply { mkdirs() }
            val plainDir = dir.resolve("scratch").apply { mkdirs() }
            plainDir.resolve("tmp.bin").writeBytes(byteArrayOf(1))

            assertFalse(shouldSkipOrphanFolderDelete(dbLooksEmpty = true, dir = emptyDocDir))
            assertFalse(shouldSkipOrphanFolderDelete(dbLooksEmpty = true, dir = plainDir))
        } finally {
            dir.deleteRecursively()
        }
    }
}
