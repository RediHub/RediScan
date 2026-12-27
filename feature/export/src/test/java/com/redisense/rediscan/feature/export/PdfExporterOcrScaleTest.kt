package com.redisense.rediscan.feature.export

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class PdfExporterOcrScaleTest {

    @Test
    fun scalesOcrRectForHighResPage() {
        // 3000x4000 exceeds OCR_MAX_DIMENSION (2000): sampleSize = 2 (3000/2=1500, 4000/2=2000 <= 2000)
        val scaled = scaleOcrRectToPage(listOf(10, 20, 100, 30), pageWidth = 3000, pageHeight = 4000)
        assertArrayEquals(floatArrayOf(20f, 40f, 200f, 60f), scaled, 0.001f)
    }

    @Test
    fun leavesOcrRectUnscaledForSmallPage() {
        val scaled = scaleOcrRectToPage(listOf(15, 25, 80, 18), pageWidth = 1200, pageHeight = 1600)
        assertArrayEquals(floatArrayOf(15f, 25f, 80f, 18f), scaled, 0.001f)
    }
}
