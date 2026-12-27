package com.redisense.rediscan.core.storage

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Test

class OwnedCacheCopyTest {
    @Test
    fun nullInputCreatesNoFiles() = withTempDir { root ->
        assertNull(runBlocking { copyOwnedCacheFile(root, "source.pdf", null) })
        assertEquals(emptyList<String>(), root.list()?.toList())
    }

    @Test
    fun failureRemovesPartialAndDoesNotExposeDestination() = withTempDir { root ->
        val broken = object : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= 2) throw IllegalStateException("source read failed")
                return super.read(b, off, len)
            }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { copyOwnedCacheFile(root, "source.pdf", broken) }
        }
        assertEquals(emptyList<String>(), root.list()?.toList())
    }

    @Test
    fun cancellationRemovesPartialAndPropagates() = withTempDir { root ->
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            runBlocking {
                copyOwnedCacheFile(root, "source.pdf", ByteArrayInputStream(ByteArray(128 * 1024))) {
                    coroutineContext.cancel(kotlinx.coroutines.CancellationException("test cancellation"))
                }
            }
        }
        assertEquals(emptyList<String>(), root.list()?.toList())
    }

    @Test
    fun successKeepsFinalFileAndReportsProgress() = withTempDir { root ->
        val bytes = byteArrayOf(4, 5, 6)
        var copied = 0L
        val output = runBlocking {
            copyOwnedCacheFile(root, "source.pdf", ByteArrayInputStream(bytes)) { copied += it }
        }
        assertEquals(File(root, "source.pdf"), output)
        assertArrayEquals(bytes, requireNotNull(output).readBytes())
        assertEquals(bytes.size.toLong(), copied)
        assertEquals(listOf("source.pdf"), root.list()?.toList())
    }

    @Test
    fun deleteOwnedFilesRemovesOnlyDirectRegularChildren() = withTempDir { root ->
        val owned = File(root, "owned.pdf").apply { writeText("owned") }
        val directory = File(root, "directory").apply { mkdir() }
        val nested = File(directory, "nested.pdf").apply { writeText("nested") }
        val outside = Files.createTempFile("outside-owned-cache", ".pdf").toFile()
        try {
            assertEquals(1, deleteOwnedCacheFiles(root, listOf(owned, directory, nested, outside)))
            assertFalse(owned.exists())
            assertTrue(directory.exists())
            assertTrue(nested.exists())
            assertTrue(outside.exists())
        } finally {
            outside.delete()
        }
    }

    @Test
    fun deleteOwnedFilesSkipsSymlinks() = withTempDir { root ->
        val target = File(root, "target.pdf").apply { writeText("keep") }
        val link = File(root, "link.pdf")
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath())
        } catch (e: Exception) {
            assumeNoException(e)
        }
        assertEquals(0, deleteOwnedCacheFiles(root, listOf(link)))
        assertTrue(link.exists())
        assertTrue(target.exists())
    }

    @Test
    fun rejectsTraversalAndSeparatorDestinationNames() = withTempDir { root ->
        val invalid = listOf("", "   ", ".", "..", "../escape.pdf", "sub/file.pdf", "sub\\file.pdf")
        for (name in invalid) {
            assertThrows("Expected rejection for '$name'", IllegalArgumentException::class.java) {
                runBlocking { copyOwnedCacheFile(root, name, ByteArrayInputStream(byteArrayOf(1))) }
            }
        }
        assertEquals(emptyList<String>(), root.list()?.toList())
    }

    private fun withTempDir(block: (File) -> Unit) {
        val root = Files.createTempDirectory("owned-cache-copy-test").toFile()
        try { block(root) } finally { root.deleteRecursively() }
    }
}
