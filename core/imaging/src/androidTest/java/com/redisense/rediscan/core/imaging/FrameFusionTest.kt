package com.redisense.rediscan.core.imaging

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FrameFusionTest {
    private class YuvFrame(val width: Int, val height: Int, val handle: Long) : AutoCloseable {
        val planes: Array<ByteBuffer> = requireNotNull(NativeImaging.yuvFramePlanes(handle))

        override fun close() = NativeImaging.releaseYuvFrame(handle)
    }

    private fun frame(width: Int, height: Int, luma: (Int, Int) -> Int): YuvFrame {
        val handle = NativeImaging.allocateYuvFrame(width, height)
        check(handle != 0L) { "native YUV frame allocation failed" }
        val result = YuvFrame(width, height, handle)
        val uvWidth = (width + 1) / 2
        val uvHeight = (height + 1) / 2
        for (y in 0 until height) for (x in 0 until width) {
            result.planes[0].put(y * width + x, luma(x, y).coerceIn(0, 255).toByte())
        }
        for (plane in 1..2) {
            for (i in 0 until uvWidth * uvHeight) result.planes[plane].put(i, 128.toByte())
        }
        return result
    }

    private fun fuse(
        frames: List<YuvFrame>,
        rotation: Int = 0,
        hdr: Boolean = false,
    ): Pair<IntArray, Bitmap> {
        val width = frames.first().width
        val height = frames.first().height
        val swapped = rotation == 90 || rotation == 270
        val dst = Bitmap.createBitmap(
            if (swapped) height else width,
            if (swapped) width else height,
            Bitmap.Config.ARGB_8888,
        )
        val result = NativeImaging.fuseYuvFrames(
            frames.flatMap { it.planes.asList() }.toTypedArray(),
            width,
            height,
            IntArray(frames.size) { 601 },
            BooleanArray(frames.size) { true },
            hdr,
            rotation,
            dst,
        )
        return requireNotNull(result) to dst
    }

    private fun documentPixel(x: Int, y: Int): Int {
        if (x < 8 || y < 8 || x >= 632 || y >= 472) return 220
        if (x == 16 || x == 623 || y == 16 || y == 463) return 35
        // A broad, irregular arrangement of small glyph-like marks gives ORB stable
        // correspondences across the whole page instead of one repeated texture.
        val row = (y - 28) / 31
        val rowY = (y - 28) % 31
        if (rowY !in 4..22) return 224
        val col = (x - 24) / 11
        val cellX = (x - 24) % 11
        if (col < 0 || cellX !in 1..7) return 224
        var bits = (row * 0x45d9f3b) xor (col * 0x119de1f3) xor 0x2a6f31
        bits = (bits xor (bits ushr 16)) * 0x45d9f3b
        bits = bits xor (bits ushr 16)
        val glyphY = rowY - 4
        val bit = ((glyphY * 7 + cellX) and 31)
        val stroke = ((bits ushr bit) and 1) != 0 ||
            (cellX == 1 && glyphY % 5 != 4) ||
            (glyphY == 16 && ((col + row) % 3 != 0))
        return if (stroke) 28 else 224
    }

    private fun inHighlightRegion(x: Int, y: Int) = x in 64..320 && y in 64..224

    private fun inShadowRegion(x: Int, y: Int) = x in 344..576 && y in 256..432

    private fun isHighlightText(x: Int, y: Int) =
        x in 80..300 && ((y in 100..101 && x % 24 in 4..20) || (y in 124..125 && x % 31 in 7..25))

    private fun isShadowText(x: Int, y: Int) =
        x in 360..560 && ((y in 300..301 && x % 23 in 3..18) || (y in 326..327 && x % 29 in 6..23))

    private fun isMovingDarkPatch(x: Int, y: Int) = x in 292..339 && y in 148..205

    private fun bracketReference(x: Int, y: Int): Int = when {
        inHighlightRegion(x, y) -> 255
        inShadowRegion(x, y) -> 5
        documentPixel(x, y) < 100 -> 60
        else -> 128
    }

    private fun meanSquaredError(actual: Bitmap, expected: IntArray): Double {
        var error = 0L
        for (y in 0 until actual.height) for (x in 0 until actual.width) {
            val delta = Color.red(actual.getPixel(x, y)) - expected[y * actual.width + x]
            error += delta * delta
        }
        return error.toDouble() / (actual.width * actual.height)
    }

    private fun meanSquaredError(actual: Bitmap, expected: (Int, Int) -> Int): Double {
        var error = 0L
        for (y in 0 until actual.height) for (x in 0 until actual.width) {
            val delta = Color.red(actual.getPixel(x, y)) - expected(x, y)
            error += delta * delta
        }
        return error.toDouble() / (actual.width * actual.height)
    }

    @Test
    fun malformedBuffersAndMetadataReturnNullWithoutCrashing() {
        val dst = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            val shortDirect = ByteBuffer.allocateDirect(1)
            val chroma = ByteBuffer.allocateDirect(1)
            val undersized = arrayOf(shortDirect, chroma, chroma)
            assertNull(NativeImaging.fuseYuvFrames(
                undersized, 2, 2, intArrayOf(601), booleanArrayOf(true), false, 0, dst,
            ))

            @Suppress("UNCHECKED_CAST")
            val missingPlane = arrayOfNulls<ByteBuffer>(3) as Array<ByteBuffer>
            assertNull(NativeImaging.fuseYuvFrames(
                missingPlane, 2, 2, intArrayOf(601), booleanArrayOf(true), false, 0, dst,
            ))
            assertNull(NativeImaging.fuseYuvFrames(
                arrayOf(ByteBuffer.allocateDirect(4), chroma, chroma),
                2, 2, intArrayOf(700), booleanArrayOf(true), false, 0, dst,
            ))
        } finally {
            dst.recycle()
        }
    }

    @Test
    fun oneFrameFallbackPreservesOddSizedPixelsAtEveryRotation() {
        val width = 5
        val height = 3
        val source = IntArray(width * height) { index -> 35 + index * 13 }
        val input = frame(width, height) { x, y -> source[y * width + x] }
        try {
            for (rotation in listOf(0, 90, 180, 270)) {
                val (report, dst) = fuse(listOf(input), rotation)
                try {
                    assertEquals(4, report.size)
                    assertEquals(1, report[0])
                    assertEquals(0, report[1])
                    assertEquals(0, report[2])
                    assertEquals("single-frame fallback is not HDR", 0, report[3])
                    for (sy in 0 until height) for (sx in 0 until width) {
                        val (dx, dy) = when (rotation) {
                            90 -> height - 1 - sy to sx
                            180 -> width - 1 - sx to height - 1 - sy
                            270 -> sy to width - 1 - sx
                            else -> sx to sy
                        }
                        val expected = source[sy * width + sx]
                        assertEquals("rotation=$rotation source=($sx,$sy)", expected, Color.red(dst.getPixel(dx, dy)))
                        assertEquals(expected, Color.green(dst.getPixel(dx, dy)))
                        assertEquals(expected, Color.blue(dst.getPixel(dx, dy)))
                    }
                } finally {
                    dst.recycle()
                }
            }
        } finally {
            input.close()
        }
    }

    @Test
    fun alignedNoisyDocumentFramesReducePixelError() {
        val width = 640
        val height = 480
        fun noisy(seed: Long, x: Int, y: Int): Int {
            val random = Random(seed xor (y.toLong() * width + x))
            return (documentPixel(x, y) + random.nextInt(13) - 6).coerceIn(0, 255)
        }
        val pixelsA = IntArray(width * height) { index -> noisy(0x51a7, index % width, index / width) }
        val pixelsB = IntArray(width * height) { index -> noisy(0x7c31, index % width, index / width) }
        val a = frame(width, height) { x, y -> pixelsA[y * width + x] }
        val b = frame(width, height) { x, y -> pixelsB[y * width + x] }
        try {
            val (report, output) = fuse(listOf(a, b))
            try {
                assertEquals("both registered frames should contribute", 2, report[0])
                assertEquals("ordinary denoising is not HDR", 0, report[3])
                val outputError = meanSquaredError(output, ::documentPixel)
                val referencePixels = if (report[1] == 0) pixelsA else pixelsB
                val referenceError = referencePixels.indices.sumOf { index ->
                    val delta = referencePixels[index] - documentPixel(index % width, index / width)
                    delta * delta
                }.toDouble() / referencePixels.size
                assertTrue("fusion error $outputError should improve on reference error $referenceError", outputError < referenceError)
            } finally {
                output.recycle()
            }
        } finally {
            a.close()
            b.close()
        }
    }

    @Test
    fun hdrRecoversClippedTextAndShadowDetailWithoutBlendingMovingDarkPatch() {
        val width = 640
        val height = 480
        val reference = frame(width, height, ::bracketReference)
        // One stop darker: common midtones are half the reference. In the clipped
        // highlight, nearby 128/119 samples normalize to 255/238, preserving a
        // small printed-text difference while both still match the clipped pixel.
        val darker = frame(width, height) { x, y ->
            when {
                isMovingDarkPatch(x, y) -> 50
                inHighlightRegion(x, y) -> if (isHighlightText(x, y)) 119 else 128
                inShadowRegion(x, y) -> 2
                else -> bracketReference(x, y) / 2
            }
        }
        // One stop brighter: highlights clip, while the 5/10 shadow samples remain
        // comparable after the estimated 0.5 gain and reveal the darker text marks.
        val brighter = frame(width, height) { x, y ->
            when {
                isMovingDarkPatch(x, y) -> 25
                inHighlightRegion(x, y) -> 255
                inShadowRegion(x, y) -> if (isShadowText(x, y)) 20 else 10
                else -> (bracketReference(x, y) * 2).coerceAtMost(255)
            }
        }
        try {
            val (report, output) = fuse(listOf(reference, darker, brighter), hdr = true)
            try {
                assertEquals("both bracket exposures should contribute", 3, report[0])
                assertEquals(0, report[1])
                assertEquals(0, report[2])
                assertEquals("a bracket frame contributed HDR information", 1, report[3])

                val highlightPaper = Color.red(output.getPixel(108, 110))
                val highlightInk = Color.red(output.getPixel(108, 100))
                assertTrue("clipped highlight should retain recovered text contrast: paper=$highlightPaper ink=$highlightInk",
                    highlightPaper - highlightInk >= 5)

                val shadowPaper = Color.red(output.getPixel(372, 310))
                val shadowInk = Color.red(output.getPixel(372, 300))
                assertTrue("clipped shadow should retain recovered text contrast: paper=$shadowPaper ink=$shadowInk",
                    shadowInk - shadowPaper >= 4)

                // This area is clipped white in the reference. The dark object only
                // appears in the alternate exposures, so it must not contaminate it.
                // All HDR outputs share the global shoulder; the motion contract is
                // equality with tone-mapped reference white, not raw 255.
                val toneMappedWhite = 248 // round(fusionHdrToneMap(255) == 247.5)
                for (y in 158..195 step 7) for (x in 300..320 step 7) {
                    assertEquals("fixture must be clipped white at ($x,$y)", 255, bracketReference(x, y))
                    val pixel = output.getPixel(x, y)
                    assertEquals("moving dark patch leaked at ($x,$y)", toneMappedWhite, Color.red(pixel))
                    assertEquals(toneMappedWhite, Color.green(pixel))
                    assertEquals(toneMappedWhite, Color.blue(pixel))
                }
            } finally {
                output.recycle()
            }
        } finally {
            reference.close()
            darker.close()
            brighter.close()
        }
    }

    @Test
    fun movingPatchIsPreservedAndOutOfRangeScaleFrameIsRejected() {
        val width = 640
        val height = 480
        val reference = frame(width, height, ::documentPixel)
        val moving = frame(width, height) { x, y ->
            if (x in 270..369 && y in 180..299) 40 else documentPixel(x, y)
        }
        val scaled = frame(width, height) { x, y ->
            val sx = ((x - width * 0.09) / 0.82).toInt().coerceIn(0, width - 1)
            val sy = ((y - height * 0.09) / 0.82).toInt().coerceIn(0, height - 1)
            if (x !in (width * 0.09).toInt() until (width * 0.91).toInt() ||
                y !in (height * 0.09).toInt() until (height * 0.91).toInt()) 220
            else documentPixel(sx, sy)
        }
        try {
            val (report, output) = fuse(listOf(reference, moving, scaled))
            try {
                assertEquals("the moving frame is useful outside its moving patch", 2, report[0])
                assertEquals("reference should stay on the first frame", 0, report[1])
                assertEquals("the scaled view exceeds the registration geometry limit", 1, report[2])
                assertEquals("ordinary motion rejection is not HDR", 0, report[3])
                for (y in 195..284 step 7) for (x in 285..354 step 7) {
                    val expected = documentPixel(x, y)
                    val pixel = output.getPixel(x, y)
                    assertEquals("moving object changed reference at ($x,$y)", expected, Color.red(pixel))
                    assertEquals(expected, Color.green(pixel))
                    assertEquals(expected, Color.blue(pixel))
                }
            } finally {
                output.recycle()
            }
        } finally {
            reference.close()
            moving.close()
            scaled.close()
        }
    }

    @Test
    fun translatedFullResolutionFramesKeepReferenceTextEdgesCrisp() {
        val width = 1280
        val height = 960
        fun referenceLuma(x: Int, y: Int) = documentPixel(x / 2, y / 2)
        fun translatedLuma(x: Int, y: Int): Int {
            val sourceX = x - 6
            val sourceY = y - 4
            return if (sourceX < 0 || sourceY < 0) 220 else documentPixel(sourceX / 2, sourceY / 2)
        }
        val reference = frame(width, height, ::referenceLuma)
        val translated = frame(width, height, ::translatedLuma)
        try {
            val (report, output) = fuse(listOf(reference, translated))
            try {
                assertEquals("translated frame should register and contribute", 2, report[0])
                assertEquals("well-exposed translated frame should not be rejected", 0, report[2])
                assertEquals("ordinary alignment is not HDR", 0, report[3])
                val expected = if (report[1] == 0) ::referenceLuma else ::translatedLuma
                var sampledEdges = 0
                for (y in 20 until height - 20 step 4) for (x in 20 until width - 20 step 4) {
                    val value = expected(x, y)
                    // The border (35) can meet a glyph (28). That seven-level junction
                    // is a denoising region, not a sharp ink-to-paper text edge.
                    val contrast = maxOf(
                        kotlin.math.abs(value - expected(x - 1, y)),
                        kotlin.math.abs(value - expected(x + 1, y)),
                        kotlin.math.abs(value - expected(x, y - 1)),
                        kotlin.math.abs(value - expected(x, y + 1)),
                    )
                    if (contrast <= 32) continue
                    val pixel = output.getPixel(x, y)
                    assertEquals("gray/red fringe at text edge ($x,$y)", value, Color.red(pixel))
                    assertEquals("green fringe at text edge ($x,$y)", value, Color.green(pixel))
                    assertEquals("blue fringe at text edge ($x,$y)", value, Color.blue(pixel))
                    sampledEdges++
                }
                assertTrue("fixture should sample many text edges", sampledEdges > 100)
            } finally {
                output.recycle()
            }
        } finally {
            reference.close()
            translated.close()
        }
    }


    @Test
    fun requestedHdrWithoutAnAlignedBracketKeepsUntoneMappedReference() {
        val width = 640
        val height = 480
        val reference = frame(width, height, ::bracketReference)
        val validRepeat = frame(width, height, ::bracketReference)
        val unregistrableBracket = frame(width, height) { x, y ->
            val sx = ((x - width * 0.09) / 0.82).toInt().coerceIn(0, width - 1)
            val sy = ((y - height * 0.09) / 0.82).toInt().coerceIn(0, height - 1)
            if (x !in (width * 0.09).toInt() until (width * 0.91).toInt() ||
                y !in (height * 0.09).toInt() until (height * 0.91).toInt()) 220
            else (bracketReference(sx, sy) * 2).coerceAtMost(255)
        }
        try {
            val (report, output) = fuse(listOf(reference, validRepeat, unregistrableBracket), hdr = true)
            try {
                assertEquals("the repeated exposure remains usable", 2, report[0])
                assertEquals(0, report[1])
                assertEquals("the scaled bracket must fail registration", 1, report[2])
                assertEquals("no out-of-range exposure contributed", 0, report[3])
                assertEquals("without a contributing bracket, reference white stays untone-mapped", 255,
                    Color.red(output.getPixel(120, 120)))
                assertEquals(255, Color.green(output.getPixel(120, 120)))
                assertEquals(255, Color.blue(output.getPixel(120, 120)))
            } finally {
                output.recycle()
            }
        } finally {
            reference.close()
            validRepeat.close()
            unregistrableBracket.close()
        }
    }

    @Test
    fun fourExposureHdrKeepsPaperTransitionSmoothTextClearAndClippedMotionWhite() {
        val width = 1280
        val height = 960
        fun highlightRegion(x: Int, y: Int) = x in 100..360 && y in 120..300
        fun highlightInk(x: Int, y: Int) =
            (y in 180..183 && x in 130..340 && x % 29 in 5..24) ||
                (y in 222..225 && x in 130..340 && x % 37 in 8..30)
        fun paperBand(x: Int, y: Int) = x in 240..1120 && y in 600..760
        fun bandInk(x: Int, y: Int) =
            (y in 666..669 && x in 320..1080 && x % 37 in 5..31) ||
                (y in 695..697 && x in 320..1080 && x % 43 in 7..36)
        fun movingPatch(x: Int, y: Int) = x in 292..339 && y in 148..205
        fun basePixel(x: Int, y: Int): Int = when {
            highlightRegion(x, y) -> 255
            paperBand(x, y) -> if (bandInk(x, y)) 50 else 180
            else -> if (documentPixel(x / 2, y / 2) < 100) 60 else 128
        }
        fun darkPixel(x: Int, y: Int): Int = when {
            movingPatch(x, y) -> 50
            highlightRegion(x, y) -> if (highlightInk(x, y)) 119 else 128
            paperBand(x, y) -> {
                val base = basePixel(x, y)
                val t = ((x - 240).toFloat() / 880f).coerceIn(0f, 1f)
                val tent = 48f * minOf(t, 1f - t)
                base / 2 + if (base > 100) tent.toInt() else 0
            }
            else -> basePixel(x, y) / 2
        }
        fun brightPixel(x: Int, y: Int): Int = when {
            movingPatch(x, y) -> 25
            highlightRegion(x, y) -> 255
            else -> (basePixel(x, y) * 2).coerceAtMost(255)
        }
        fun mediumPixel(x: Int, y: Int): Int = when {
            movingPatch(x, y) -> 50
            highlightRegion(x, y) -> if (highlightInk(x, y)) 179 else 191
            else -> (basePixel(x, y) * 0.75f).toInt()
        }

        val reference = frame(width, height, ::basePixel)
        val darker = frame(width, height, ::darkPixel)
        val brighter = frame(width, height, ::brightPixel)
        val medium = frame(width, height, ::mediumPixel)
        try {
            val (report, output) = fuse(listOf(reference, darker, brighter, medium), hdr = true)
            try {
                assertEquals("all aligned bracket frames should contribute", 4, report[0])
                assertEquals("reference exposure remains the HDR base", 0, report[1])
                assertEquals(0, report[2])
                assertEquals("bracketed exposures activate the HDR tone curve", 1, report[3])

                // The smooth local exposure drift crosses the old hard confidence
                // boundary in this flat paper strip. Neither the rescaled mask nor
                // handwriting should leave tile-sized brightness steps behind.
                var largestPaperStep = 0
                for (x in 250 until 1110) {
                    val left = Color.red(output.getPixel(x, 620))
                    val right = Color.red(output.getPixel(x + 1, 620))
                    largestPaperStep = maxOf(largestPaperStep, kotlin.math.abs(right - left))
                }
                assertTrue("flat-paper transition contains a block seam of $largestPaperStep levels", largestPaperStep <= 3)
                for (x in 250..1110 step 4) {
                    val above = Color.red(output.getPixel(x, 620))
                    val below = Color.red(output.getPixel(x, 621))
                    assertTrue("paper varies vertically at x=$x: $above/$below", kotlin.math.abs(above - below) <= 1)
                }

                val ink = Color.red(output.getPixel(400, 667))
                val paper = Color.red(output.getPixel(400, 680))
                assertTrue("handwriting lost contrast across the soft transition: paper=$paper ink=$ink", paper - ink >= 50)

                // The output uses a global shoulder for bracketed HDR, so clipped
                // white is slightly below 255; alternate-only motion must remain white.
                for (y in 158..195 step 7) for (x in 300..320 step 7) {
                    assertEquals("fixture should be clipped white at ($x,$y)", 255, basePixel(x, y))
                    val toneMappedWhite = 248 // round(fusionHdrToneMap(255) == 247.5)
                    assertEquals("moving dark patch leaked at ($x,$y)", toneMappedWhite, Color.red(output.getPixel(x, y)))
                }
            } finally {
                output.recycle()
            }
        } finally {
            reference.close()
            darker.close()
            brighter.close()
            medium.close()
        }
    }

}
