package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Bundle
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redisense.rediscan.core.imaging.Quad
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlin.math.hypot

/** Optional fixed validation ablation for the still-image main-page mask selector. */
@RunWith(AndroidJUnit4::class)
class MainPageMaskAblationTest {
    @Test fun reportMaskPipelineStagesAgainstNativeRefinementBaseline() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val manifestPath = InstrumentationRegistry.getArguments().getString("maskManifest")
        assumeTrue("Pass -e maskManifest <device-path-to-json-array>",
            manifestPath != null && Build.VERSION.SDK_INT >= 28)
        val manifestFile = File(manifestPath!!)
        assertTrue("Manifest does not exist on device: $manifestPath", manifestFile.isFile)
        val manifest = JSONArray(manifestFile.readText())
        assertTrue("Manifest must contain at least one row", manifest.length() > 0)

        val context = instrumentation.targetContext
        val report = JSONObject()
        val entries = JSONArray()
        val detector = CornerModel(context)
        var selectedErrorSum = 0.0
        var selectedErrorCount = 0
        var selectedWorst = 0.0
        var finalErrorSum = 0.0
        var finalErrorCount = 0
        var finalWorst = 0.0
        var baselineErrorSum = 0.0
        var baselineErrorCount = 0
        var baselineWorst = 0.0
        report.put("manifest", manifestPath)
        report.put("coordinate_order", "TL,TR,BR,BL; x,y pairs in upright source pixels")
        report.put("rows", entries)

        fun array(values: FloatArray?): Any = values?.let { JSONArray(it.map(Float::toDouble)) } ?: JSONObject.NULL
        fun errors(actual: FloatArray, expected: FloatArray): List<Double> = (0..3).map { i ->
            hypot((actual[2*i] - expected[2*i]).toDouble(), (actual[2*i+1] - expected[2*i+1]).toDouble())
        }
        fun recordErrors(row: JSONObject, label: String, actual: FloatArray?, expected: FloatArray?) {
            if (actual == null || expected == null) return
            val values = errors(actual, expected)
            row.put("${label}_corner_error_px", JSONArray(values))
            row.put("${label}_mean_corner_error_px", values.average())
            row.put("${label}_worst_corner_error_px", values.maxOrNull())
        }
        fun quad(values: FloatArray): Quad = Quad(
            topLeft = android.graphics.PointF(values[0], values[1]),
            topRight = android.graphics.PointF(values[2], values[3]),
            bottomRight = android.graphics.PointF(values[4], values[5]),
            bottomLeft = android.graphics.PointF(values[6], values[7]),
        )

        for (index in 0 until manifest.length()) {
            val item = manifest.getJSONObject(index)
            val name = item.getString("name")
            val source = File(item.getString("path"))
            assertTrue("Missing source image for $name: ${source.path}", source.isFile)
            val sourceHash = sha256(source)
            val staged = File.createTempFile("mask-ablation-", ".png", context.cacheDir)
            val row = JSONObject().put("name", name).put("source_path", source.path)
            try {
                val upright = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                }
                val width = upright.width
                val height = upright.height
                row.put("upright_dimensions", JSONArray(listOf(width, height)))
                try {
                    staged.outputStream().use { check(upright.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { upright.recycle() }

                val expected = item.optJSONArray("expected")?.let { encoded ->
                    require(encoded.length() == 8) { "$name expected must have 8 TL,TR,BR,BL coordinates" }
                    FloatArray(8) { encoded.getDouble(it).toFloat() }.also { values ->
                        require(values.all(Float::isFinite)) { "$name expected has nonfinite coordinates" }
                    }
                }
                row.put("expected", array(expected))
                var trace: StillDetectionTrace? = null
                val final = detectStillDocumentWithMask(staged, width, trace = { trace = it }) { sampled ->
                    row.put("sampled_dimensions", JSONArray(listOf(sampled.width, sampled.height)))
                    val prediction = detector.predictStill(sampled)
                    assertNotNull("Still model returned no prediction for $name", prediction)
                    val p = prediction!!
                    assertEquals("mask width for $name", 192, p.maskWidth)
                    assertEquals("mask height for $name", 192, p.maskHeight)
                    val probabilities = p.probabilities
                    assertNotNull("mask probabilities for $name", probabilities)
                    assertEquals("mask plane contract for $name", 3 * 192 * 192, probabilities!!.size)
                    assertTrue("nonfinite/out-of-range mask probability for $name",
                        probabilities.all { it.isFinite() && it in 0f..1f })
                    for (pixel in 0 until 192 * 192) {
                        val sum = probabilities[pixel] + probabilities[192*192 + pixel] + probabilities[2*192*192 + pixel]
                        assertTrue("class probabilities do not sum to one for $name at $pixel: $sum", kotlin.math.abs(sum - 1f) <= .001f)
                    }
                    p
                }
                val steps = checkNotNull(trace) { "Pipeline did not report stages for $name" }
                fun checked(values: FloatArray?): FloatArray? = values?.also { coords ->
                    assertEquals("coordinate contract for $name", 8, coords.size)
                    assertTrue("nonfinite coordinates for $name", coords.all(Float::isFinite))
                }
                val raw = checked(steps.raw)
                val native = checked(steps.native)
                val mask = checked(steps.mask)
                val selected = checked(steps.selected)
                val finalArray = checked(final?.toFloatArray())
                row.put("raw_model", array(raw))
                    .put("native", array(native))
                    .put("mask", array(mask))
                    .put("selected", array(selected))
                    .put("final", array(finalArray))
                    .put("selected_source", steps.source)
                    .put("selection_reason", steps.reason)
                    .put("raw_mask_score", steps.rawScore ?: JSONObject.NULL)
                    .put("native_mask_score", steps.nativeScore ?: JSONObject.NULL)
                    .put("mask_score", steps.maskScore ?: JSONObject.NULL)
                    .put("refinement_accepted", steps.refinementAccepted)

                val baseline = native
                row.put("native_refined_baseline", array(baseline))
                if (expected != null) {
                    recordErrors(row, "selected", selected, expected)
                    recordErrors(row, "final", finalArray, expected)
                    recordErrors(row, "baseline", baseline, expected)
                    for ((actual, bucket) in listOf(selected to 0, finalArray to 1, baseline to 2)) {
                        if (actual == null) continue
                        val es = errors(actual, expected)
                        when (bucket) {
                            0 -> { selectedErrorSum += es.sum(); selectedErrorCount += es.size; selectedWorst = maxOf(selectedWorst, es.max()) }
                            1 -> { finalErrorSum += es.sum(); finalErrorCount += es.size; finalWorst = maxOf(finalWorst, es.max()) }
                            2 -> { baselineErrorSum += es.sum(); baselineErrorCount += es.size; baselineWorst = maxOf(baselineWorst, es.max()) }
                        }
                    }
                }
                assertEquals("source changed during inference: $name", sourceHash, sha256(source))
                row.put("source_unchanged", true)
            } finally {
                staged.delete()
            }
            entries.put(row)
        }

        val summary = JSONObject()
            .put("samples", entries.length())
            .put("labeled_samples", (0 until entries.length()).count { entries.getJSONObject(it).optJSONArray("expected") != null })
            .put("selected_mean_corner_error_px", if (selectedErrorCount > 0) selectedErrorSum / selectedErrorCount else JSONObject.NULL)
            .put("selected_worst_corner_error_px", if (selectedErrorCount > 0) selectedWorst else JSONObject.NULL)
            .put("final_mean_corner_error_px", if (finalErrorCount > 0) finalErrorSum / finalErrorCount else JSONObject.NULL)
            .put("final_worst_corner_error_px", if (finalErrorCount > 0) finalWorst else JSONObject.NULL)
            .put("native_refined_baseline_mean_corner_error_px", if (baselineErrorCount > 0) baselineErrorSum / baselineErrorCount else JSONObject.NULL)
            .put("native_refined_baseline_worst_corner_error_px", if (baselineErrorCount > 0) baselineWorst else JSONObject.NULL)
        report.put("summary", summary)
            .put("accuracy_assertions", false)
            .put("source_images_copied_to_repo", false)
        val reportFile = File(context.cacheDir, "mask-ablation-report.json")
        reportFile.writeText(report.toString(2))
        instrumentation.sendStatus(0, Bundle().apply {
            putString("stream", "Main-page mask ablation: ${summary.toString()}\nreport=${reportFile.path}")
        })
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
