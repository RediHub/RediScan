package com.redisense.rediscan.core.storage

import org.junit.Assert.*
import org.junit.Test

class StoredImageFormatTest {
    @Test fun oldNamesStayJpegAndHeicHasItsOwnExtension() {
        assertEquals("0010~page~abcd1234.jpg", buildPageFileName(10, "page", "abcd1234"))
        assertEquals("0010~page~abcd1234.heic", buildPageFileName(10, "page", "abcd1234", StoredImageFormat.HEIC))
        assertEquals(StoredImageFormat.JPEG, StoredImageFormat.fromName(null))
        assertEquals(StoredImageFormat.JPEG, StoredImageFormat.fromName("bad"))
    }
    @Test fun distinguishContainersNotJustExtensions() {
        assertEquals(StoredImageFormat.JPEG, StoredImageFormat.detect(byteArrayOf(-1, -40, -1, 0)))
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13)
        assertEquals(StoredImageFormat.PNG, StoredImageFormat.detect(png))
        assertNull(StoredImageFormat.detect(png.copyOf(7)))
        val heic = byteArrayOf(0, 0, 0, 20) + "ftypmif1".toByteArray() + byteArrayOf(0, 0, 0, 0) + "heic".toByteArray()
        assertEquals(StoredImageFormat.HEIC, StoredImageFormat.detect(heic))
        assertNull(StoredImageFormat.detect(heic.copyOf(15)))
        assertNull(StoredImageFormat.detect(byteArrayOf(0, 0, 0, 20) + "ftypavif".toByteArray() + byteArrayOf(0, 0, 0, 0) + "avif".toByteArray()))
        assertNull(StoredImageFormat.detect(byteArrayOf()))
    }
}
