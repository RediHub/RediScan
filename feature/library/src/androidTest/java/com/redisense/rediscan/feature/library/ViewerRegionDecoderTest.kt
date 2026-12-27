package com.redisense.rediscan.feature.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redisense.rediscan.core.data.ImageEncoder
import com.redisense.rediscan.core.storage.StoredImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class ViewerRegionDecoderTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun losslessPngRegionMatchesNativeSourcePixelsAndDoesNotModifyFile() {
        val source = patternedBitmap()
        val file = File.createTempFile("viewer-region-", ".png", context.cacheDir)
        try {
            file.outputStream().use { check(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val before = sha256(file)
            val whole = BitmapFactory.decodeFile(file.absolutePath)
            val decoder = ViewerRegionDecoder.open(context, Uri.fromFile(file))
            assertNotNull(decoder)
            decoder!!
            assertEquals(source.width, decoder.width)
            assertEquals(source.height, decoder.height)

            val region = ViewerRegion(left = 113, top = 97, right = 587, bottom = 491, sampleSize = 1)
            val crop = decoder.decode(region)
            assertNotNull(crop)
            crop!!
            assertEquals(region.right - region.left, crop.width)
            assertEquals(region.bottom - region.top, crop.height)
            for ((x, y) in listOf(0 to 0, 17 to 31, 236 to 197, 473 to 393)) {
                assertEquals("pixel ($x,$y)", whole.getPixel(region.left + x, region.top + y), crop.getPixel(x, y))
            }

            decoder.close()
            assertNull("decode after close must fail safely", decoder.decode(region))
            assertEquals("decoder must leave the source untouched", before, sha256(file))
            crop.recycle()
            whole.recycle()
        } finally {
            source.recycle()
            file.delete()
        }
    }

    @Test
    fun jpegSupportsSampledRegionsAndPreservesSourceBytes() {
        val source = fineStripeBitmap()
        val file = File.createTempFile("viewer-region-", ".jpg", context.cacheDir)
        try {
            file.outputStream().use { check(source.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
            val before = sha256(file)
            val decoder = ViewerRegionDecoder.open(context, Uri.fromFile(file))
            assertNotNull(decoder)
            decoder!!
            val fineRegion = ViewerRegion(100, 80, 700, 520, sampleSize = 1)
            val fine = decoder.decode(fineRegion)
            val sampledRegion = fineRegion.copy(sampleSize = 4)
            val sampled = decoder.decode(sampledRegion)
            assertNotNull(fine)
            assertNotNull(sampled)
            fine!!
            sampled!!
            assertTrue("sampled decode should allocate substantially fewer pixels", sampled.width * sampled.height < fine.width * fine.height / 8)

            // Compare a whole scanline so sampling phase cannot make one chosen pair land on
            // matching stripe colors. Two-pixel bars collapse under 4x sampling while remaining
            // visible in the sampleSize=1 crop.
            val y = fine.height / 2
            val fineContrast = scanlineContrast(fine, y)
            val coarseContrast = scanlineContrast(sampled, sampled.height / 2)
            assertTrue(
                "coarse sampling should lose fine stripe contrast (fine=$fineContrast, coarse=$coarseContrast)",
                coarseContrast < fineContrast - 40,
            )
            assertEquals("decoder must leave the source untouched", before, sha256(file))
            decoder.close()
            fine.recycle()
            sampled.recycle()
        } finally {
            source.recycle()
            file.delete()
        }
    }

    @Test
    fun rotatedExifJpegIsRejectedForFallback() {
        val source = patternedBitmap()
        val file = File.createTempFile("viewer-region-rotated-", ".jpg", context.cacheDir)
        try {
            file.outputStream().use { check(source.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            assertNull(ViewerRegionDecoder.open(context, Uri.fromFile(file)))
        } finally {
            source.recycle()
            file.delete()
        }
    }

    @Test
    fun losslessWebpRegionMatchesNativePixelsWhenPlatformSupportsIt() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val source = patternedBitmap()
        val file = File.createTempFile("viewer-region-", ".webp", context.cacheDir)
        try {
            file.outputStream().use { check(source.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, it)) }
            val before = sha256(file)
            val whole = BitmapFactory.decodeFile(file.absolutePath)
            val decoder = ViewerRegionDecoder.open(context, Uri.fromFile(file))
            assertNotNull(decoder)
            decoder!!
            val region = ViewerRegion(89, 71, 611, 529, sampleSize = 1)
            val crop = decoder.decode(region)
            assertNotNull(crop)
            crop!!
            for ((x, y) in listOf(0 to 0, 21 to 35, 260 to 229, 521 to 457)) {
                assertEquals("pixel ($x,$y)", whole.getPixel(region.left + x, region.top + y), crop.getPixel(x, y))
            }
            assertEquals("decoder must leave the source untouched", before, sha256(file))
            decoder.close()
            crop.recycle()
            whole.recycle()
        } finally {
            source.recycle()
            file.delete()
        }
    }

    @Test
    fun heicRegionMatchesFullDecodeAndPreservesEncodedFile() {
        val source = patternedBitmap()
        val encoder = ImageEncoder(context)
        try {
            // Unsupported codecs are an environment limitation on secondary devices. On the
            // project phone this encoder is expected to be available and this test runs fully.
            assumeTrue("device has no usable HEIC encoder", encoder.supportsHeic)
            val encoded = encoder.encode(
                source,
                StoredImageFormat.HEIC,
                quality = 97,
                allowJpegFallback = false,
            )
            assertEquals(StoredImageFormat.HEIC, encoded.format)
            val file = File.createTempFile("viewer-region-", ".heic", context.cacheDir)
            try {
                file.writeBytes(encoded.bytes)
                val before = sha256(file)
                val whole = BitmapFactory.decodeFile(file.absolutePath)
                assertNotNull("platform full decoder should read generated HEIC", whole)
                whole!!
                val decoder = ViewerRegionDecoder.open(context, Uri.fromFile(file))
                assertNotNull("native region decoder should open generated HEIC", decoder)
                decoder!!
                assertEquals(whole.width, decoder.width)
                assertEquals(whole.height, decoder.height)

                val region = ViewerRegion(91, 73, 709, 527, sampleSize = 1)
                val crop = decoder.decode(region)
                assertNotNull("native region decoder should return the requested crop", crop)
                crop!!
                for ((x, y) in listOf(12 to 14, 164 to 129, 309 to 227, 601 to 441)) {
                    assertColorNear(
                        expected = whole.getPixel(region.left + x, region.top + y),
                        actual = crop.getPixel(x, y),
                        tolerance = 3,
                    )
                }
                assertEquals("decoder must leave the source untouched", before, sha256(file))
                decoder.close()
                crop.recycle()
                whole.recycle()
            } finally {
                file.delete()
            }
        } finally {
            source.recycle()
        }
    }

    private fun patternedBitmap(): Bitmap = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply {
        for (y in 0 until height) for (x in 0 until width) {
            // Five-pixel checker bands provide varied pixels for crop and lossless-format checks.
            val stripe = ((x / 5) + (y / 5)) % 2 == 0
            setPixel(x, y, if (stripe) 0xff101010.toInt() else 0xffeeeeee.toInt())
        }
    }

    private fun fineStripeBitmap(): Bitmap = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply {
        val row = IntArray(width) { x -> if ((x / 2) % 2 == 0) 0xff101010.toInt() else 0xffeeeeee.toInt() }
        for (y in 0 until height) setPixels(row, 0, width, 0, y, width, 1)
    }

    private fun scanlineContrast(bitmap: Bitmap, y: Int): Int {
        var minimum = 255
        var maximum = 0
        for (x in 8 until bitmap.width - 8) {
            val luminance = android.graphics.Color.red(bitmap.getPixel(x, y))
            minimum = minOf(minimum, luminance)
            maximum = maxOf(maximum, luminance)
        }
        return maximum - minimum
    }

    private fun assertColorNear(expected: Int, actual: Int, tolerance: Int) {
        assertTrue("red channel: $expected vs $actual", kotlin.math.abs(android.graphics.Color.red(expected) - android.graphics.Color.red(actual)) <= tolerance)
        assertTrue("green channel: $expected vs $actual", kotlin.math.abs(android.graphics.Color.green(expected) - android.graphics.Color.green(actual)) <= tolerance)
        assertTrue("blue channel: $expected vs $actual", kotlin.math.abs(android.graphics.Color.blue(expected) - android.graphics.Color.blue(actual)) <= tolerance)
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
