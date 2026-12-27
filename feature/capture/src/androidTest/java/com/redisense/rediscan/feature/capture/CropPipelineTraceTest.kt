package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.hypot
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Private local inputs are supplied at runtime; document photos never become fixtures. */
@RunWith(AndroidJUnit4::class)
class CropPipelineTraceTest {
    @Test fun traceSuppliedPhotoWithoutChangingSource() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val supplied = InstrumentationRegistry.getArguments().getString("cropInput")
        assumeTrue("Optional private-photo diagnosis", supplied != null && Build.VERSION.SDK_INT >= 28)
        val source = File(supplied!!)
        val originalBytes = source.readBytes()
        val context = instrumentation.targetContext
        val staged = File.createTempFile("private-crop-trace-", ".png", context.cacheDir)
        val report = JSONObject()
        fun record(name: String, values: FloatArray?) {
            report.put(name, values?.let { JSONArray(it.map(Float::toDouble)) } ?: JSONObject.NULL)
        }
        try {
            // Match import staging exactly: ImageDecoder software pixels, then lossless PNG.
            val upright = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
            }
            val width = upright.width
            val height = upright.height
            report.put("upright_dimensions", JSONArray(listOf(width, height)))
            report.put("upright_config", upright.config.toString())
            report.put("upright_color_space", upright.colorSpace.toString())
            try {
                staged.outputStream().use { check(upright.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { upright.recycle() }
            val detector = CornerModel(context)
            val final = detectStillDocumentWithMask(staged, width, trace = { step ->
                record("model_original_TL_TR_BR_BL", step.raw)
                record("native_original_TL_TR_BR_BL", step.native)
                record("mask_original_TL_TR_BR_BL", step.mask)
                record("selected_original_TL_TR_BR_BL", step.selected)
                report.put("selected_source", step.source)
                report.put("selection_reason", step.reason)
                report.put("raw_mask_score", step.rawScore ?: JSONObject.NULL)
                report.put("native_mask_score", step.nativeScore ?: JSONObject.NULL)
                report.put("mask_score", step.maskScore ?: JSONObject.NULL)
                report.put("refinement_accepted", step.refinementAccepted)
            }) { sampled ->
                report.put("sampled_dimensions", JSONArray(listOf(sampled.width, sampled.height)))
                detector.predictStill(sampled).also { assertNotNull("Joint768 inference failed", it) }
            }
            record("final_original_TL_TR_BR_BL", final?.toFloatArray())
            // Optional private regression labels use canonical TL,TR,BR,BL;
            // no document-specific pixels or coordinates are stored in assets.
            val arguments = InstrumentationRegistry.getArguments()
            arguments.getString("cropExpected")?.let { encoded ->
                val expected = encoded.split(',').map(String::toFloat)
                check(expected.size == 8)
                val actual = checkNotNull(final) { "No final crop" }.toFloatArray()
                val tolerance = arguments.getString("cropTolerancePixels")?.toFloat() ?: hypot(width.toFloat(), height.toFloat()) * .015f
                val errors = (0..3).map { corner ->
                    hypot(actual[corner*2]-expected[corner*2], actual[corner*2+1]-expected[corner*2+1])
                }
                report.put("corner_errors_pixels", JSONArray(errors.map(Float::toDouble)))
                errors.forEachIndexed { corner, error ->
                    check(error <= tolerance) { "Corner $corner error $error exceeds $tolerance pixels" }
                }
            }
            check(originalBytes.contentEquals(source.readBytes())) { "Source photo changed" }
            report.put("source_unchanged", true)
            File(context.cacheDir, "private-crop-trace-report.json").writeText(report.toString(2))
            instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n${report.toString(2)}\n") })
        } finally { staged.delete() }
    }
}
