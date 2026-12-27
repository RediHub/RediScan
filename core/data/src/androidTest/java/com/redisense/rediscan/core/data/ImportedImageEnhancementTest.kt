package com.redisense.rediscan.core.data

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.redisense.rediscan.core.imaging.EnhanceMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportedImageEnhancementTest {
    @Test
    fun decodedNonArgbPixelsAreConvertedToMutableSoftwareBitmap() {
        val decoded = Bitmap.createBitmap(8, 8, Bitmap.Config.RGB_565)
        val mutable = ensureMutableSoftwareArgb8888(decoded)
        try {
            assertEquals(Bitmap.Config.ARGB_8888, mutable.config)
            assertTrue(mutable.isMutable)
            assertTrue(decoded.isRecycled)
        } finally {
            mutable.recycle()
        }
    }

    @Test
    fun originalPreservesPixelsAndCleanDocumentUsesNativeImageProcessing() {
        val original = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888)
        for (y in 0 until original.height) for (x in 0 until original.width) {
            val paper = 90 + x * 130 / (original.width - 1)
            val ink = x in 30..32 && y in 20..140
            val value = if (ink) 18 else paper
            original.setPixel(x, y, Color.rgb(value, value, value))
        }
        val clean = original.copy(Bitmap.Config.ARGB_8888, true)
        try {
            val before = original.getPixel(120, 80)
            assertTrue(applyImportedImageEnhancement(original, EnhanceMode.ORIGINAL))
            assertEquals(before, original.getPixel(120, 80))

            assertTrue(applyImportedImageEnhancement(clean, EnhanceMode.CLEAN_DOCUMENT))
            var changed = false
            for (y in 0 until clean.height step 4) for (x in 0 until clean.width step 4) {
                if (clean.getPixel(x, y) != original.getPixel(x, y)) changed = true
            }
            assertTrue("Clean Document must change the imported image pixels", changed)
        } finally {
            original.recycle()
            clean.recycle()
        }
    }
}
