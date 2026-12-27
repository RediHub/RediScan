package com.redisense.rediscan.core.storage

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryRootMigrationTest {
    @get:Rule val temporary = TemporaryFolder()
    @Test fun copiesNestedFilesAndHiddenMetadataWithoutRemovingOriginals() {
        val source = temporary.newFolder("old")
        val destination = temporary.newFolder("new")
        val page = File(source, "doc/page.heic").apply { parentFile.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        File(source, ".scandoc/thumbs/a.jpg").apply { parentFile.mkdirs(); writeText("thumb") }
        copyLibraryRootVerified(source, destination)
        assertArrayEquals(page.readBytes(), File(destination, "doc/page.heic").readBytes())
        assertEquals("thumb", File(destination, ".scandoc/thumbs/a.jpg").readText())
        assertTrue(page.exists())
        copyLibraryRootVerified(source, destination) // safe resumption/idempotence
    }
    @Test fun conflictingDestinationIsNotOverwritten() {
        val source = temporary.newFolder("old")
        val destination = temporary.newFolder("new")
        File(source, "page.jpg").writeText("old")
        File(destination, "page.jpg").writeText("new")
        assertThrows(IllegalStateException::class.java) { copyLibraryRootVerified(source, destination) }
        assertEquals("new", File(destination, "page.jpg").readText())
        assertEquals("old", File(source, "page.jpg").readText())
    }
    @Test fun rejectsNestedDestinationAndSymlinks() {
        val source = temporary.newFolder("old")
        assertThrows(IllegalArgumentException::class.java) { copyLibraryRootVerified(source, File(source, "new")) }
        Files.createSymbolicLink(File(source, "loop").toPath(), source.toPath())
        assertThrows(IllegalStateException::class.java) { copyLibraryRootVerified(source, temporary.newFolder("new")) }
    }
}
