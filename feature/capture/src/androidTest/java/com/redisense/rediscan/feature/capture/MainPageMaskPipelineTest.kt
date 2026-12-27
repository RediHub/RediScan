package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redisense.rediscan.core.imaging.Quad
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the actual native/refinement handoff using synthetic image and mask evidence. */
@RunWith(AndroidJUnit4::class)
class MainPageMaskPipelineTest {
    private fun prediction(): StillPrediction {
        val size = 192
        val probabilities = FloatArray(3 * size * size)
        for (y in 0 until size) for (x in 0 until size) {
            val main = x in 38..153 && y in 29..162
            val i = y * size + x
            probabilities[i] = if (main) .02f else .96f
            probabilities[size * size + i] = .02f
            probabilities[2 * size * size + i] = if (main) .96f else .02f
        }
        return StillPrediction(Quad(PointF(128f, 120f), PointF(512f, 120f),
            PointF(512f, 680f), PointF(128f, 680f)), probabilities)
    }

    @Test fun uniformPhotoCannotBeRescuedByHallucinatedJointPrediction() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("mask-blank-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(640, 800, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GRAY)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        try {
            var source = "unreported"
            assertNull(detectStillDocumentWithMask(file, 640, trace = { source = it.source }) { prediction() })
            assertEquals("NONE", source)
        } finally { file.delete() }
    }

    @Test fun texturedForegroundKeepsBoundedCropAndReportsEveryStage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("mask-page-", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(640, 800, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.rgb(180, 180, 180))
            drawRect(128f, 120f, 512f, 680f, Paint().apply { color = Color.rgb(220, 220, 220) })
            val ink = Paint().apply { color = Color.DKGRAY; strokeWidth = 3f }
            for (y in 155..640 step 25) drawLine(155f, y.toFloat(), 480f, y.toFloat(), ink)
        }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val bytes = file.readBytes()
        try {
            var trace: StillDetectionTrace? = null
            val result = detectStillDocumentWithMask(file, 640, trace = { trace = it }) { prediction() }
            assertNotNull(result)
            assertNotNull(trace)
            assertNotNull(trace!!.raw)
            assertNotNull(trace!!.mask)
            assertNotNull(trace!!.selected)
            for ((i, value) in result!!.toFloatArray().withIndex()) {
                assertTrue(value.isFinite() && value in 0f..if (i % 2 == 0) 639f else 799f)
            }
            assertArrayEquals(bytes, file.readBytes())
        } finally { file.delete() }
    }
}
