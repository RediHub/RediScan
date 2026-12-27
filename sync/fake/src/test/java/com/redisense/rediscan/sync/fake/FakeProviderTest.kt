package com.redisense.rediscan.sync.fake

import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeProviderTest {

    private fun tempFile(bytes: ByteArray): File =
        File.createTempFile("fake-provider-", ".bin").apply { writeBytes(bytes) }

    // ---- generic blob put/get (File-based, matches SyncProvider) ----

    @Test
    fun putThenGet_roundTrips() = runBlocking {
        val provider = FakeProvider()
        provider.put("a/full.jpg", tempFile(byteArrayOf(1, 2, 3))) { _, _ -> }
        val dst = File.createTempFile("out-", ".bin")
        provider.get("a/full.jpg", dst)
        assertArrayEquals(byteArrayOf(1, 2, 3), dst.readBytes())
    }

    @Test
    fun get_missingPath_throws() {
        assertThrows(FileNotFoundException::class.java) {
            runBlocking { FakeProvider().get("nope", File.createTempFile("miss-", ".bin")) }
        }
    }

    @Test
    fun put_reportsFullProgress() = runBlocking {
        var reported: Pair<Long, Long>? = null
        FakeProvider().put("p", tempFile(byteArrayOf(1, 2, 3, 4))) { done, total -> reported = done to total }
        assertEquals(4L to 4L, reported)
    }

    @Test
    fun exists_reflectsPuts() = runBlocking {
        val provider = FakeProvider()
        assertFalse(provider.exists("p"))
        provider.put("p", tempFile(byteArrayOf(1))) { _, _ -> }
        assertTrue(provider.exists("p"))
    }

    @Test
    fun delete_removesEntry() = runBlocking {
        val provider = FakeProvider()
        provider.put("p", tempFile(byteArrayOf(1))) { _, _ -> }
        provider.delete("p")
        assertFalse(provider.exists("p"))
    }

    @Test
    fun move_relocatesUnderNewPath_oneCall() = runBlocking {
        val provider = FakeProvider()
        provider.put("old", tempFile(byteArrayOf(9))) { _, _ -> }
        provider.move("old", "new")
        assertFalse(provider.exists("old"))
        val dst = File.createTempFile("out-", ".bin")
        provider.get("new", dst)
        assertArrayEquals(byteArrayOf(9), dst.readBytes())
    }

    // ---- failure injection ----

    @Test
    fun dropRate100Percent_alwaysFails() {
        val provider = FakeProvider(FailureConfig(dropRatePercent = 100))
        assertThrows(DroppedRequestException::class.java) {
            runBlocking { provider.put("x", tempFile(byteArrayOf())) { _, _ -> } }
        }
    }

    @Test
    fun dropRate0Percent_neverFails() = runBlocking {
        val provider = FakeProvider(FailureConfig(dropRatePercent = 0))
        repeat(50) { provider.put("x$it", tempFile(byteArrayOf())) { _, _ -> } } // no throw
    }

    @Test
    fun rateLimitEveryNth_throwsOnThatCall() {
        val provider = FakeProvider(FailureConfig(rateLimitEveryNth = 3))
        assertThrows(Http429Exception::class.java) {
            runBlocking {
                provider.put("a", tempFile(byteArrayOf())) { _, _ -> }
                provider.put("b", tempFile(byteArrayOf())) { _, _ -> }
                provider.put("c", tempFile(byteArrayOf())) { _, _ -> }
            }
        }
    }

    @Test
    fun duplicateNameOnPut_secondPutDoesNotOverwriteFirst() = runBlocking {
        // put() has no return value on the real SyncProvider contract (the
        // caller dictates the exact path), so a colliding put's rename is
        // observable only as "the path I asked for still holds the FIRST
        // write" — the second write silently landed under a different key.
        val provider = FakeProvider(FailureConfig(duplicateNameOnPut = true))
        provider.put("name", tempFile(byteArrayOf(1))) { _, _ -> }
        provider.put("name", tempFile(byteArrayOf(2))) { _, _ -> }
        val dst = File.createTempFile("out-", ".bin")
        provider.get("name", dst)
        assertArrayEquals(byteArrayOf(1), dst.readBytes())
    }

    @Test
    fun duplicateNameOnPut_disabled_secondPutOverwritesFirst() = runBlocking {
        val provider = FakeProvider(FailureConfig(duplicateNameOnPut = false))
        provider.put("name", tempFile(byteArrayOf(1))) { _, _ -> }
        provider.put("name", tempFile(byteArrayOf(2))) { _, _ -> }
        val dst = File.createTempFile("out-", ".bin")
        provider.get("name", dst)
        assertArrayEquals(byteArrayOf(2), dst.readBytes())
    }

    @Test
    fun pollChanges_pagination_terminatesAndCoversEverything() = runBlocking {
        val provider = FakeProvider()
        provider.put("a", tempFile(byteArrayOf())) { _, _ -> }
        provider.put("b", tempFile(byteArrayOf())) { _, _ -> }
        val page1 = provider.pollChanges("0") // from the start
        assertEquals(2, page1.dirtyPaths.size)
        val page2 = provider.pollChanges(page1.nextCursor)
        assertEquals(0, page2.dirtyPaths.size) // nothing new since last cursor

        provider.put("c", tempFile(byteArrayOf())) { _, _ -> }
        val page3 = provider.pollChanges(page1.nextCursor)
        assertEquals(listOf("c"), page3.dirtyPaths)
    }

    @Test
    fun cursorExpiresAfterCalls_throwsPastLimit() {
        val provider = FakeProvider(FailureConfig(cursorExpiresAfterCalls = 1))
        assertThrows(CursorExpiredException::class.java) {
            runBlocking {
                provider.pollChanges("0") // call 1, ok
                provider.pollChanges("0") // call 2, expired
            }
        }
    }

    @Test
    fun clockSkew_offsetsServerTime() = runBlocking {
        val skewed = FakeProvider(FailureConfig(clockSkewMillis = 10_000_000L))
        val plain = FakeProvider()
        assertTrue(skewed.serverTime() - plain.serverTime() > 9_000_000L)
    }

    // ---- segments / devices / peers ----

    @Test
    fun listSegments_onlyAfterGivenSeq_sortedAscending() = runBlocking {
        val provider = FakeProvider()
        provider.putSegment("dev-A", 1, byteArrayOf(1))
        provider.putSegment("dev-A", 2, byteArrayOf(2))
        provider.putSegment("dev-A", 3, byteArrayOf(3))
        val refs = provider.listSegments("dev-A", afterSeq = 1)
        assertEquals(listOf(2L, 3L), refs.map { it.seq })
    }

    @Test
    fun listPeers_distinctDeviceIdsFromSegments() = runBlocking {
        val provider = FakeProvider()
        provider.putSegment("dev-A", 1, byteArrayOf())
        provider.putSegment("dev-A", 2, byteArrayOf())
        provider.putSegment("dev-B", 1, byteArrayOf())
        assertEquals(setOf("dev-A", "dev-B"), provider.listPeers().toSet())
    }

    @Test
    fun deviceInfo_putThenList() = runBlocking {
        val provider = FakeProvider()
        provider.putDeviceInfo("dev-A", byteArrayOf(9, 9))
        val devices = provider.listDevices()
        assertEquals(1, devices.size)
        assertEquals("dev-A", devices.single().deviceId)
        assertArrayEquals(byteArrayOf(9, 9), devices.single().json)
    }
}
