package com.redisense.rediscan.core.data

import java.io.FileDescriptor
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight, zero-dependency random-access PDF XObject inspector.
 *
 * Reads only the xref table, `/Pages` tree, and `/Image` XObject dictionaries via [FileChannel]
 * (never loading image streams or the full PDF into RAM — safe on 300 MB+ scanned PDFs).
 *
 * For each page `i`, returns the effective native DPI of its full-page scanned image, or `null`
 * if the page is vector/text-driven, multi-image, encrypted, or uses compressed object streams
 * (in which case callers fall back safely to the configured/adaptive vector DPI).
 */
internal object PdfNativeDpiInspector {

    private const val MAX_XREF_HOPS = 8
    private const val MAX_PAGES_TO_INSPECT = 2000
    private const val MAX_DICT_BYTES = 16 * 1024
    private const val MIN_SCAN_IMAGE_PX = 400
    private const val MIN_DPI_WHEN_FONTS_PRESENT = 200f
    private const val ASPECT_TOLERANCE = 0.28f

    /**
     * Resolves the effective render DPI for one PDF page given the user's [configuredDpi] setting
     * (`DPI_ADAPTIVE` = match native image DPI, or `300`/`400`/`500`/`600` = smart cap that scales
     * down higher-DPI scans without upscaling lower-DPI scans).
     */
    fun resolveEffectiveDpi(
        configuredDpi: Int,
        nativeImageDpi: Float?,
        adaptiveVectorFallbackDpi: Int = ImportSettingsPrefs.ADAPTIVE_VECTOR_FALLBACK_DPI,
    ): Float {
        if (configuredDpi == ImportSettingsPrefs.DPI_ADAPTIVE) {
            return nativeImageDpi?.coerceAtLeast(72f) ?: adaptiveVectorFallbackDpi.toFloat()
        }
        val cap = configuredDpi.coerceAtLeast(72).toFloat()
        return if (nativeImageDpi != null && nativeImageDpi >= 72f) {
            min(cap, nativeImageDpi)
        } else {
            cap
        }
    }

    /**
     * Inspects a PDF via its [FileDescriptor] and returns per-page native image DPIs (or `null`
     * entries for vector/text/unknown pages). Never throws — returns an empty map on any unsupported
     * PDF structure so callers fall back cleanly.
     */
    fun inspectNativePageDpis(
        fd: FileDescriptor,
        pageSizesPt: List<Pair<Int, Int>>,
    ): Map<Int, Float> = runCatching {
        if (pageSizesPt.isEmpty() || pageSizesPt.size > MAX_PAGES_TO_INSPECT) return emptyMap()
        val channel = FileInputStream(fd).channel
        val fileSize = channel.size()
        if (fileSize < 64L) return emptyMap()

        val reader = PdfChannelReader(channel, fileSize)
        val (xref, rootObjNum) = reader.parseXrefAndRoot() ?: return emptyMap()
        val rootDict = reader.readObjectDict(xref, rootObjNum) ?: return emptyMap()
        val pagesRef = extractRef(rootDict, "/Pages") ?: return emptyMap()

        val pageObjNums = ArrayList<Int>(pageSizesPt.size)
        reader.collectPageObjectNumbers(xref, pagesRef, pageObjNums, HashSet(), pageSizesPt.size)
        if (pageObjNums.isEmpty()) return emptyMap()

        val result = HashMap<Int, Float>(pageObjNums.size)
        val count = min(pageObjNums.size, pageSizesPt.size)
        for (i in 0 until count) {
            val (pw, ph) = pageSizesPt[i]
            if (pw <= 0 || ph <= 0) continue
            val dpi = reader.inspectSinglePageNativeDpi(xref, pageObjNums[i], pw, ph)
            if (dpi != null) {
                result[i] = dpi
            }
        }
        result
    }.getOrDefault(emptyMap())

    private class PdfChannelReader(
        private val channel: FileChannel,
        private val fileSize: Long,
    ) {
        private val dictCache = HashMap<Int, String>()

        private fun readAscii(offset: Long, length: Int): String {
            if (offset < 0L || offset >= fileSize || length <= 0) return ""
            val clamped = min(length.toLong(), fileSize - offset).toInt()
            val buf = ByteBuffer.allocate(clamped)
            var read = 0
            while (read < clamped) {
                val n = channel.read(buf, offset + read)
                if (n <= 0) break
                read += n
            }
            return String(buf.array(), 0, read, StandardCharsets.ISO_8859_1)
        }

        fun parseXrefAndRoot(): Pair<Map<Int, Long>, Int>? {
            val tailLen = min(4096L, fileSize).toInt()
            val tail = readAscii(fileSize - tailLen, tailLen)
            val startXrefIdx = tail.lastIndexOf("startxref")
            if (startXrefIdx < 0) return null
            val offsetStr = Regex("""startxref\s+(\d+)""").find(tail, startXrefIdx)?.groupValues?.get(1)
                ?: return null
            var xrefOffset = offsetStr.toLongOrNull() ?: return null

            val xref = HashMap<Int, Long>(1024)
            var rootObj: Int? = null
            var hops = 0
            while (hops < MAX_XREF_HOPS && xrefOffset in 0 until fileSize) {
                hops++
                val header = readAscii(xrefOffset, 32).trimStart()
                if (!header.startsWith("xref")) {
                    // XRef stream (PDF 1.5+) — fall back cleanly.
                    return null
                }
                // Read xref table + trailer in chunks until "startxref" or "%%EOF".
                val sb = StringBuilder()
                var pos = xrefOffset
                var trailerPos = -1
                while (pos < fileSize && sb.length < 4 * 1024 * 1024) {
                    val chunk = readAscii(pos, 65536)
                    if (chunk.isEmpty()) break
                    val prevLen = sb.length
                    sb.append(chunk)
                    pos += chunk.length
                    val tIdx = sb.indexOf("trailer", max(0, prevLen - 16))
                    if (tIdx >= 0) {
                        trailerPos = tIdx
                        // Make sure we have the trailer dict too.
                        if (sb.indexOf(">>", tIdx) < 0 && pos < fileSize) {
                            sb.append(readAscii(pos, 4096))
                        }
                        break
                    }
                }
                if (trailerPos < 0) break

                parseXrefSection(sb.substring(0, trailerPos), xref)
                val trailerText = sb.substring(trailerPos)
                if (trailerText.contains("/Encrypt")) return null
                if (rootObj == null) {
                    rootObj = extractRef(trailerText, "/Root")
                }
                val prevOffset = extractInt(trailerText, "/Prev")?.toLong()
                if (prevOffset != null && prevOffset != xrefOffset) {
                    xrefOffset = prevOffset
                } else {
                    break
                }
            }
            val root = rootObj ?: return null
            return if (xref.isNotEmpty()) xref to root else null
        }

        private fun parseXrefSection(text: String, out: MutableMap<Int, Long>) {
            val lines = text.lineSequence().iterator()
            var currentObj = -1
            var remaining = 0
            while (lines.hasNext()) {
                val line = lines.next().trim()
                if (line.isEmpty() || line == "xref") continue
                if (remaining == 0) {
                    val parts = line.split(Regex("""\s+"""))
                    if (parts.size == 2) {
                        val start = parts[0].toIntOrNull()
                        val count = parts[1].toIntOrNull()
                        if (start != null && count != null && count >= 0) {
                            currentObj = start
                            remaining = count
                        }
                    }
                } else {
                    if (line.length >= 18 && line[17] == 'n') {
                        val byteOffset = line.substring(0, 10).trim().toLongOrNull()
                        if (byteOffset != null && byteOffset > 0L && currentObj !in out) {
                            out[currentObj] = byteOffset
                        }
                    }
                    currentObj++
                    remaining--
                }
            }
        }

        fun readObjectDict(xref: Map<Int, Long>, objNum: Int): String? {
            dictCache[objNum]?.let { return it }
            val offset = xref[objNum] ?: return null
            val raw = readAscii(offset, MAX_DICT_BYTES)
            val streamIdx = raw.indexOf("stream")
            val endObjIdx = raw.indexOf("endobj")
            val limit = listOf(streamIdx, endObjIdx).filter { it >= 0 }.minOrNull() ?: raw.length
            val header = raw.substring(0, limit)
            dictCache[objNum] = header
            return header
        }

        fun collectPageObjectNumbers(
            xref: Map<Int, Long>,
            nodeObjNum: Int,
            out: MutableList<Int>,
            visited: MutableSet<Int>,
            maxPages: Int,
        ) {
            if (out.size >= maxPages || !visited.add(nodeObjNum)) return
            val dict = readObjectDict(xref, nodeObjNum) ?: return
            if (TYPE_PAGE_REGEX.containsMatchIn(dict)) {
                out += nodeObjNum
                return
            }
            val kidsBlock = extractBracketArray(dict, "/Kids") ?: return
            for (match in REF_REGEX.findAll(kidsBlock)) {
                val childObj = match.groupValues[1].toIntOrNull() ?: continue
                collectPageObjectNumbers(xref, childObj, out, visited, maxPages)
                if (out.size >= maxPages) return
            }
        }

        fun inspectSinglePageNativeDpi(
            xref: Map<Int, Long>,
            pageObjNum: Int,
            pageWidthPt: Int,
            pageHeightPt: Int,
        ): Float? {
            val pageDict = readObjectDict(xref, pageObjNum) ?: return null
            val resourcesText = resolveSubDict(xref, pageDict, "/Resources") ?: return null
            val hasFonts = resourcesText.contains("/Font")
            val xObjectText = resolveSubDict(xref, resourcesText, "/XObject") ?: return null

            // Collect all indirect XObject references on this page.
            val xObjRefs = REF_REGEX.findAll(xObjectText)
                .mapNotNull { it.groupValues[1].toIntOrNull() }
                .distinct()
                .toList()
            if (xObjRefs.isEmpty()) return null

            val imageDims = ArrayList<Pair<Int, Int>>(xObjRefs.size)
            for (ref in xObjRefs) {
                val objDict = readObjectDict(xref, ref) ?: continue
                if (!SUBTYPE_IMAGE_REGEX.containsMatchIn(objDict)) continue
                if (objDict.contains("/ImageMask true")) continue
                val w = extractInt(objDict, "/Width") ?: continue
                val h = extractInt(objDict, "/Height") ?: continue
                if (w >= MIN_SCAN_IMAGE_PX && h >= MIN_SCAN_IMAGE_PX) {
                    imageDims += (w to h)
                }
            }
            // Only treat as a scanned/image page when there is exactly 1 full-page image XObject.
            if (imageDims.size != 1) return null
            val (imgW, imgH) = imageDims[0]

            val pageAspect = pageWidthPt.toFloat() / pageHeightPt.toFloat()
            val imgAspectNormal = imgW.toFloat() / imgH.toFloat()
            val imgAspectRotated = imgH.toFloat() / imgW.toFloat()

            val normalDiff = abs(imgAspectNormal - pageAspect) / pageAspect
            val rotatedDiff = abs(imgAspectRotated - pageAspect) / pageAspect
            val bestDiff = min(normalDiff, rotatedDiff)
            if (bestDiff > ASPECT_TOLERANCE) return null

            val effectiveDpi = if (normalDiff <= rotatedDiff) {
                max(imgW / (pageWidthPt / 72f), imgH / (pageHeightPt / 72f))
            } else {
                max(imgH / (pageWidthPt / 72f), imgW / (pageHeightPt / 72f))
            }

            // If the page also declares fonts (could be vector text on top of a low-res background
            // image, OR an OCR-layered scan), only accept native image DPI when >= 200 DPI so
            // vector text is never degraded by a low-res backdrop.
            if (hasFonts && effectiveDpi < MIN_DPI_WHEN_FONTS_PRESENT) return null
            return effectiveDpi
        }

        private fun resolveSubDict(xref: Map<Int, Long>, parentDict: String, key: String): String? {
            extractRef(parentDict, key)?.let { ref ->
                return readObjectDict(xref, ref)
            }
            return extractInlineDict(parentDict, key)
        }
    }

    private val REF_REGEX = Regex("""(\d+)\s+\d+\s+R""")
    private val TYPE_PAGE_REGEX = Regex("""/Type\s*/Page(?![a-zA-Z])""")
    private val SUBTYPE_IMAGE_REGEX = Regex("""/Subtype\s*/Image(?![a-zA-Z])""")

    private fun extractRef(text: String, key: String): Int? =
        Regex("""${Regex.escape(key)}\s+(\d+)\s+\d+\s+R""").find(text)?.groupValues?.get(1)?.toIntOrNull()

    private fun extractInt(text: String, key: String): Int? =
        Regex("""${Regex.escape(key)}\s+(\d+)""").find(text)?.groupValues?.get(1)?.toIntOrNull()

    private fun extractBracketArray(text: String, key: String): String? {
        val m = Regex("""${Regex.escape(key)}\s*\[""").find(text) ?: return null
        val start = m.range.last + 1
        val end = text.indexOf(']', start)
        return if (end > start) text.substring(start, end) else null
    }

    private fun extractInlineDict(text: String, key: String): String? {
        val m = Regex("""${Regex.escape(key)}\s*<<""").find(text) ?: return null
        var depth = 0
        var i = m.range.last - 1
        val start = i
        while (i + 1 < text.length) {
            if (text[i] == '<' && text[i + 1] == '<') {
                depth++
                i += 2
            } else if (text[i] == '>' && text[i + 1] == '>') {
                depth--
                i += 2
                if (depth == 0) return text.substring(start, i)
            } else {
                i++
            }
        }
        return null
    }
}
