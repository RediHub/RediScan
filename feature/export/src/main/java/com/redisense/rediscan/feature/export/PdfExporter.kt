package com.redisense.rediscan.feature.export

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import com.redisense.rediscan.core.data.BlobFetcher
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.ocrResultFromSidecarBytes
import com.redisense.rediscan.core.data.ocrSampleSize
import com.redisense.rediscan.core.imaging.EnhanceMode
import com.redisense.rediscan.core.ocr.OcrBlock
import com.redisense.rediscan.core.storage.sanitize
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.filter.FilterFactory
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.redisense.rediscan.core.storage.StoredImageFormat
import android.graphics.Bitmap
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject

/**
 * Builds PDFs on demand (SPEC.md §13: "export is a view, never the storage
 * format") — never written into the synced SAF tree, only into
 * [Context.getCacheDir] for the share sheet to hand off. JPEG pages embed
 * directly as DCTDecode (no decode/re-encode); Black & White pages go
 * through CCITT Group 4 via pdfbox-android's own proven encoder (see
 * [buildCcittImage]) rather than hand-rolled compression.
 *
 * Searchable text layer is automatic, not a user toggle: any page whose OCR
 * sidecar already exists gets an invisible (render mode 3) text layer drawn
 * over its image (see [drawInvisibleTextLayer]); a page whose OCR hasn't
 * finished yet just stays image-only, same as before this existed.
 */
class PdfExporter @Inject constructor(
    private val repository: ScanLibraryRepository,
    private val pageBlobFetcher: BlobFetcher,
    @ApplicationContext private val context: Context,
) {
    /**
     * One PDF file per document id. [pageIds], when non-null, restricts the
     * (single) document's export to just those pages, in the given order —
     * used for Document Detail's page-selection export; null means the
     * whole document, rank-ordered.
     */
    suspend fun export(documentIds: List<String>, pageIds: List<String>?): List<File> =
        withContext(Dispatchers.IO) {
            pruneStaleExports(File(context.cacheDir, "exports"))
            val usedNames = mutableSetOf<String>()
            documentIds.map { docId -> exportOne(docId, pageIds, usedNames) }
        }

    private suspend fun exportOne(docId: String, pageIdFilter: List<String>?, usedNames: MutableSet<String>): File {
        val allPages = repository.observeDocumentPages(docId).first()
        val pages = if (pageIdFilter == null) {
            allPages
        } else {
            val order = pageIdFilter.withIndex().associate { (i, id) -> id to i }
            allPages.filter { it.id in order }.sortedBy { order.getValue(it.id) }
        }
        val name = repository.getDocumentName(docId) ?: "Document"
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val fileName = uniquePdfFileName(name, usedNames)
        val outFile = File(outDir, fileName)
        require(outFile.canonicalFile.parentFile == outDir.canonicalFile) {
            "PDF export path escapes output directory"
        }

        PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            for (page in pages) {
                val rawBytes = repository.readPageBytesOrNull(page)
                    ?: pageBlobFetcher.fetchIfNeeded(page)
                    ?: error("Page file not found for ${page.id}")
                val flattenedBitmap = flattenSignaturesToBitmapOrNull(repository, pageBlobFetcher, page, rawBytes)
                val enhanceMode = EnhanceMode.entries.firstOrNull { it.nativeValue == page.enhanceMode } ?: EnhanceMode.ORIGINAL
                val isBw = enhanceMode == EnhanceMode.BLACK_AND_WHITE
                val encodedBytes = try {
                    if (flattenedBitmap != null) {
                        if (isBw) {
                            encodeCcittFromBitmap(flattenedBitmap)
                        } else {
                            ByteArrayOutputStream().use { out ->
                                check(flattenedBitmap.compress(Bitmap.CompressFormat.JPEG, 92, out))
                                out.toByteArray()
                            }
                        }
                    } else if (isBw) {
                        encodeCcittPayload(rawBytes)
                    } else if (StoredImageFormat.detect(rawBytes) == StoredImageFormat.JPEG) {
                        rawBytes
                    } else {
                        val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: error("Cannot decode HEIC page")
                        try {
                            ByteArrayOutputStream().use { out ->
                                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 86, out))
                                out.toByteArray()
                            }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                } finally {
                    if (flattenedBitmap != null && !flattenedBitmap.isRecycled) flattenedBitmap.recycle()
                }
                val ocrBlocks = repository.readOcrSidecarBytesOrNull(page)?.let {
                    ocrResultFromSidecarBytes(it).blocks
                }

                val image = if (isBw) {
                    val dict = COSDictionary().apply {
                        setInt(COSName.COLUMNS, page.width)
                        setInt(COSName.ROWS, page.height)
                        setInt(COSName.K, -1)
                    }
                    PDImageXObject(
                        doc,
                        ByteArrayInputStream(encodedBytes),
                        COSName.CCITTFAX_DECODE,
                        page.width,
                        page.height,
                        1,
                        PDDeviceGray.INSTANCE,
                    ).apply {
                        getCOSObject().setItem(COSName.DECODE_PARMS, dict)
                    }
                } else {
                    JPEGFactory.createFromByteArray(doc, encodedBytes)
                }
                val pdPage = PDPage(PDRectangle(page.width.toFloat(), page.height.toFloat()))
                doc.addPage(pdPage)
                PDPageContentStream(doc, pdPage).use {
                    it.drawImage(image, 0f, 0f, page.width.toFloat(), page.height.toFloat())
                }
                ocrBlocks?.let { blocks ->
                    PDPageContentStream(doc, pdPage, PDPageContentStream.AppendMode.APPEND, true).use {
                        drawInvisibleTextLayer(it, blocks, page.width, page.height)
                    }
                }
            }
            doc.save(outFile)
            return outFile
        }
    }

    /**
     * Invisible (render mode 3) text layer, positioned from OCR block rects.
     * ML Kit only gives block-level (not per-glyph) bounding boxes, so this
     * uses the standard OCR-PDF trick: pick a font size so the rendered
     * string's width roughly matches the block's own width, anchored at the
     * block's bottom edge as the text baseline — good enough for select/copy/
     * search, not pixel-perfect glyph alignment (no better data to place it
     * with). [rect] is `[left, top, width, height]` in the page image's own
     * top-left-origin pixel space (SPEC.md §9); PDF space is bottom-left-
     * origin, y-up, and the page was sized 1:1 to that same image, so
     * `pdfY = pageHeight - (top + height)`.
     *
     * One bad block (e.g. a character outside the standard font's encoding)
     * is skipped, not fatal to the rest of the document — same as this
     * codebase's other per-item isolation (e.g. `ProviderSwitchCoordinator`).
     */
    private fun drawInvisibleTextLayer(
        stream: PDPageContentStream,
        blocks: List<OcrBlock>,
        pageWidth: Int,
        pageHeight: Int,
    ) {
        val font = PDType1Font.HELVETICA
        val pageHeightF = pageHeight.toFloat()
        stream.setRenderingMode(RenderingMode.NEITHER)
        for (block in blocks) {
            if (block.text.isBlank() || block.rect.size != 4) continue
            val scaled = scaleOcrRectToPage(block.rect, pageWidth, pageHeight)
            val left = scaled[0]
            val top = scaled[1]
            val width = scaled[2]
            val height = scaled[3]
            try {
                val textWidth = font.getStringWidth(block.text) / 1000f
                if (textWidth <= 0f) continue
                val fontSize = width / textWidth
                stream.beginText()
                stream.setFont(font, fontSize)
                stream.setTextTranslation(left.toDouble(), (pageHeightF - (top + height)).toDouble())
                stream.showText(block.text)
                stream.endText()
            } catch (e: Exception) {
                Log.w("PdfExporter", "skipping unrenderable OCR block: ${block.text.take(20)}", e)
            }
        }
    }

    /**
     * Decodes+thresholds the page's JPEG to strict black/white, packs it
     * into the 1bpp row format pdfbox-android's CCITT encoder expects
     * (MSB-first, 1 = black — confirmed against the library's own
     * CCITTFaxEncoderStream source), and hands it to that encoder directly
     * instead of hand-rolling MMR/Huffman coding. Mirrors CCITTFactory's
     * private prepareImageXObject exactly (read from the library source).
     */
    private fun encodeCcittPayload(imageBytes: ByteArray): ByteArray {
        val bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
            ?: error("Could not decode page image for CCITT export")
        return try {
            encodeCcittFromBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun encodeCcittFromBitmap(bitmap: Bitmap): ByteArray {
        val width = bitmap.width
        val height = bitmap.height
        val rowBytes = (width + 7) / 8
        val packed = ByteArray(rowBytes * height)
        val rowPixels = IntArray(width)
        for (y in 0 until height) {
            bitmap.getPixels(rowPixels, 0, width, 0, y, width, 1)
            for (x in 0 until width) {
                val p = rowPixels[x]
                val luminance = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
                if (luminance < 128) {
                    val byteIndex = y * rowBytes + (x shr 3)
                    packed[byteIndex] = (packed[byteIndex].toInt() or (0x80 shr (x and 7))).toByte()
                }
            }
        }

        val dict = COSDictionary().apply {
            setInt(COSName.COLUMNS, width)
            setInt(COSName.ROWS, height)
        }
        val encodedOut = ByteArrayOutputStream()
        FilterFactory.INSTANCE.getFilter(COSName.CCITTFAX_DECODE)
            .encode(ByteArrayInputStream(packed), encodedOut, dict, 0)
        return encodedOut.toByteArray()
    }
}

private const val MAX_PDF_BASE_BYTES = 251

private fun truncateUtf8(value: String, maxBytes: Int): String {
    val bytes = value.toByteArray(Charsets.UTF_8)
    if (bytes.size <= maxBytes) return value
    var end = maxBytes.coerceAtLeast(0)
    while (end > 0 && (bytes[end - 1].toInt() and 0xC0) == 0x80) end--
    if (end > 0 && (bytes[end - 1].toInt() and 0xC0) == 0xC0) end--
    return String(bytes, 0, end.coerceAtLeast(0), Charsets.UTF_8)
}

internal fun uniquePdfFileName(rawName: String, usedNames: MutableSet<String>): String {
    val sanitized = truncateUtf8(sanitize(rawName).ifBlank { "Document" }, MAX_PDF_BASE_BYTES)
    var candidate = "$sanitized.pdf"
    if (usedNames.add(candidate)) return candidate
    var n = 2
    while (true) {
        val suffix = " ($n)"
        val base = truncateUtf8(sanitized, MAX_PDF_BASE_BYTES - suffix.toByteArray(Charsets.UTF_8).size)
        candidate = "$base$suffix.pdf"
        if (usedNames.add(candidate)) return candidate
        n++
    }
}

/**
 * Scales an OCR block rect `[left, top, width, height]` from downsampled OCR
 * bitmap pixel space back to full [pageWidth] x [pageHeight] coordinates.
 */
internal fun scaleOcrRectToPage(rect: List<Int>, pageWidth: Int, pageHeight: Int): FloatArray {
    val scale = ocrSampleSize(pageWidth, pageHeight).toFloat()
    return floatArrayOf(
        rect[0] * scale,
        rect[1] * scale,
        rect[2] * scale,
        rect[3] * scale,
    )
}
