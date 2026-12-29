package com.redisense.rediscan.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class PdfNativeDpiInspectorTest {

    @Test
    fun adaptiveModeUsesNativeImageDpiAndFallsBackTo300ForVector() {
        assertEquals(200f, PdfNativeDpiInspector.resolveEffectiveDpi(ImportSettingsPrefs.DPI_ADAPTIVE, 200f), 0.01f)
        assertEquals(600f, PdfNativeDpiInspector.resolveEffectiveDpi(ImportSettingsPrefs.DPI_ADAPTIVE, 600f), 0.01f)
        assertEquals(300f, PdfNativeDpiInspector.resolveEffectiveDpi(ImportSettingsPrefs.DPI_ADAPTIVE, null), 0.01f)
    }

    @Test
    fun fixedCapScalesDownHigherDpiAndPreservesLowerOriginalDpi() {
        // 600 DPI scan with 400 DPI cap -> scales down to 400 DPI
        assertEquals(400f, PdfNativeDpiInspector.resolveEffectiveDpi(400, 600f), 0.01f)
        // 300 DPI scan with 400 DPI cap -> keeps original 300 DPI (no upscaling)
        assertEquals(300f, PdfNativeDpiInspector.resolveEffectiveDpi(400, 300f), 0.01f)
        // 150 DPI scan with 400 DPI cap -> keeps original 150 DPI
        assertEquals(150f, PdfNativeDpiInspector.resolveEffectiveDpi(400, 150f), 0.01f)
        // Vector PDF (null native image DPI) with 400 DPI cap -> renders at 400 DPI
        assertEquals(400f, PdfNativeDpiInspector.resolveEffectiveDpi(400, null), 0.01f)
    }

    @Test
    fun inspectsSyntheticSingleImageScannedPdfAccurately() {
        val pdfFile = File.createTempFile("rediscan_dpi_test_", ".pdf")
        try {
            // Minimal valid PDF with 1 A4 page (595x842 pt) containing a 2480x3508 (300 DPI) image XObject.
            val sb = StringBuilder()
            sb.append("%PDF-1.4\n")
            val offsets = mutableListOf<Int>()
            fun addObj(num: Int, body: String) {
                offsets += sb.length
                sb.append("$num 0 obj\n$body\nendobj\n")
            }
            addObj(1, "<< /Type /Catalog /Pages 2 0 R >>")
            addObj(2, "<< /Type /Pages /Kids [ 3 0 R ] /Count 1 >>")
            addObj(3, "<< /Type /Page /Parent 2 0 R /MediaBox [ 0 0 595 842 ] /Resources << /XObject << /Im0 4 0 R >> >> >>")
            addObj(4, "<< /Type /XObject /Subtype /Image /Width 2480 /Height 3508 /ColorSpace /DeviceRGB /BitsPerComponent 8 /Length 4 >>\nstream\n1234\nendstream")
            val xrefOffset = sb.length
            sb.append("xref\n0 5\n0000000000 65535 f \n")
            for (off in offsets) {
                sb.append("%010d 00000 n \n".format(off))
            }
            sb.append("trailer\n<< /Size 5 /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
            pdfFile.writeText(sb.toString(), Charsets.ISO_8859_1)

            RandomAccessFile(pdfFile, "r").use { raf ->
                val dpis = PdfNativeDpiInspector.inspectNativePageDpis(raf.fd, listOf(595 to 842))
                assertTrue("Expected page 0 DPI to be detected", dpis.containsKey(0))
                assertEquals(300f, dpis[0]!!, 1.5f)
            }
        } finally {
            pdfFile.delete()
        }
    }
}
