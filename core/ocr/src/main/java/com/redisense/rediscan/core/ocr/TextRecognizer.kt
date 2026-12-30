package com.redisense.rediscan.core.ocr

import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

/** Interface seam so [com.redisense.rediscan.core.data.PageOcrQueue]'s JVM test can fake this — no Robolectric in this codebase. */
interface TextRecognizer {
    suspend fun recognize(input: OcrInput, onStage: (String, Long) -> Unit = { _, _ -> }): OcrResult
}

/**
 * ML Kit Text Recognition v2 — SPEC.md §9. Runs two on-device script models per page (Latin +
 * Devanagari) rather than one: this app's real documents mix English and Hindi on the same page,
 * and ML Kit has no single "detect script automatically" recognizer — each script is its own
 * model/client, so a mixed-language page genuinely needs both passes to get all of its text.
 * Both models are bundled in the APK (`TextRecognition.getClient` downloads nothing for either).
 * Additional scripts (Chinese/Japanese/Korean etc., SPEC.md's original "optional download" list)
 * are still out of scope — deliberately just the two this app's actual documents need for now.
 *
 * Both script passes run concurrently (`async`/`await`) inside a single shared CPU gate
 * (`processingWorkCoordinator.recognizeStage`), sharing independent read-only refs to the
 * same bitmap (`0` extra bitmap RAM) to cut wall time from `EN + HI` down to `max(EN, HI)`.
 * Waiting enhancement still gets priority between pages, and actual task completion controls
 * bitmap release and the next OCR slot.
 */
@Singleton
class MlKitTextRecognizer @Inject constructor(
    private val processingWorkCoordinator: ProcessingWorkCoordinator,
) : TextRecognizer {
    private val latinClient = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val devanagariClient = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())

    override suspend fun recognize(input: OcrInput, onStage: (String, Long) -> Unit): OcrResult {
        val image = InputImage.fromBitmap(input.bitmap, 0) // a plain wrapper around the bitmap ref — safe to feed to both clients
        coroutineContext.ensureActive()
        val cpuWaiting = SystemClock.elapsedRealtime()
        val (latin, devanagari) = processingWorkCoordinator.recognizeStage {
            onStage("OCR CPU wait", SystemClock.elapsedRealtime() - cpuWaiting)
            val wallStart = SystemClock.elapsedRealtime()
            val (latinPair, hindiPair) = coroutineScope {
                val latinDeferred = async {
                    val started = SystemClock.elapsedRealtime()
                    val res = awaitOcrTask(input.retain()) { latinClient.process(image) }
                    Pair(res, SystemClock.elapsedRealtime() - started)
                }
                val devanagariDeferred = async {
                    val started = SystemClock.elapsedRealtime()
                    val res = awaitOcrTask(input.retain()) { devanagariClient.process(image) }
                    Pair(res, SystemClock.elapsedRealtime() - started)
                }
                Pair(latinDeferred.await(), devanagariDeferred.await())
            }
            onStage("English", latinPair.second)
            onStage("Hindi", hindiPair.second)
            onStage("Parallel EN+HI", SystemClock.elapsedRealtime() - wallStart)
            Pair(latinPair.first, hindiPair.first)
        }

        // Reading-order approximation: two independent passes each return blocks in their own
        // internal order, so simply concatenating latin-then-devanagari would scatter Hindi text
        // to the end regardless of where it actually sits on the page. Sorting the combined list
        // by vertical position isn't a real layout engine, but it's a real improvement for the
        // common case (paragraphs stacked top-to-bottom) at near-zero cost.
        val latinBlocks = latin.textBlocks.flatMap { block ->
            if (block.lines.isEmpty()) listOf(block.toOcrBlock()) else block.lines.map { it.toOcrBlock() }
        }
        val devanagariBlocks = devanagari.textBlocks.flatMap { block ->
            if (block.lines.isEmpty()) listOf(block.toOcrBlock()) else block.lines.map { it.toOcrBlock() }
        }
        val blocks = mergeOcrBlocks(
            latinBlocks = latinBlocks,
            devanagariBlocks = devanagariBlocks,
        )
        return OcrResult(text = blocks.joinToString("\n") { it.text }, blocks = blocks)
    }

    private fun Text.TextBlock.toOcrBlock(): OcrBlock = toOcrBlock(text, boundingBox)

    private fun Text.Line.toOcrBlock(): OcrBlock = toOcrBlock(
        text = text,
        box = boundingBox,
        words = elements.mapNotNull { el ->
            el.boundingBox?.let { b -> OcrWord(el.text, listOf(b.left, b.top, b.width(), b.height())) }
        },
    )

    private fun toOcrBlock(text: String, box: android.graphics.Rect?, words: List<OcrWord> = emptyList()): OcrBlock = OcrBlock(
        text = text,
        rect = box?.let { listOf(it.left, it.top, it.width(), it.height()) } ?: listOf(0, 0, 0, 0),
        conf = 1f, // ML Kit exposes no confidence score — SPEC's sidecar field stays, just unpopulated here.
        words = words,
    )
}

private fun OcrBlock.hasDevanagari(): Boolean = text.any { it in '\u0900'..'\u097F' }

private val MULTI_DIGIT_RUN_REGEX = Regex("\\d{2,}")

private fun normalizeDevanagariDigits(text: String): String {
    var changed = false
    for (ch in text) {
        if (ch in '\u0966'..'\u096F') {
            changed = true
            break
        }
    }
    if (!changed) return text
    val sb = StringBuilder(text.length)
    for (ch in text) {
        sb.append(if (ch in '\u0966'..'\u096F') ('0' + (ch - '\u0966')) else ch)
    }
    return sb.toString()
}

private fun mergeMissingLatinDigits(devBlock: OcrBlock, overlappingLatin: List<OcrBlock>): OcrBlock {
    val devDigitsNormalized = normalizeDevanagariDigits(devBlock.text)
    val missingDigits = LinkedHashSet<String>()
    val extraWords = mutableListOf<OcrWord>()
    for (lat in overlappingLatin) {
        for (match in MULTI_DIGIT_RUN_REGEX.findAll(lat.text)) {
            val digits = match.value
            if (!devDigitsNormalized.contains(digits)) {
                missingDigits += digits
            }
        }
        for (word in lat.words) {
            val hasMissingDigit = MULTI_DIGIT_RUN_REGEX.findAll(word.text)
                .any { !devDigitsNormalized.contains(it.value) }
            if (hasMissingDigit) {
                extraWords += word
            }
        }
    }
    if (missingDigits.isEmpty()) return devBlock
    return devBlock.copy(
        text = "${devBlock.text} ${missingDigits.joinToString(" ")}".trim(),
        words = if (extraWords.isEmpty()) devBlock.words else devBlock.words + extraWords,
    )
}

private fun normalizeOcrBlockText(text: String): String =
    text.trim().replace(Regex("\\s+"), " ").lowercase()

private fun rectOverlapRatio(a: List<Int>, b: List<Int>): Float {
    val aw = a.getOrElse(2) { 0 }
    val ah = a.getOrElse(3) { 0 }
    val bw = b.getOrElse(2) { 0 }
    val bh = b.getOrElse(3) { 0 }
    val minArea = minOf(aw.toFloat() * ah, bw.toFloat() * bh)
    if (minArea <= 0f) return 0f
    val ax1 = a.getOrElse(0) { 0 }
    val ay1 = a.getOrElse(1) { 0 }
    val bx1 = b.getOrElse(0) { 0 }
    val by1 = b.getOrElse(1) { 0 }
    val iw = (minOf(ax1 + aw, bx1 + bw) - maxOf(ax1, bx1)).coerceAtLeast(0)
    val ih = (minOf(ay1 + ah, by1 + bh) - maxOf(ay1, by1)).coerceAtLeast(0)
    return (iw.toFloat() * ih.toFloat()) / minArea
}

private fun sameVisualRow(a: List<Int>, b: List<Int>): Boolean {
    val ay1 = a.getOrElse(1) { 0 }
    val ah = a.getOrElse(3) { 0 }
    val by1 = b.getOrElse(1) { 0 }
    val bh = b.getOrElse(3) { 0 }
    val verticalOverlap = minOf(ay1 + ah, by1 + bh) > maxOf(ay1, by1)
    if (verticalOverlap) return true
    val threshold = maxOf(12, minOf(ah, bh) / 2)
    return kotlin.math.abs(ay1 - by1) <= threshold
}

/**
 * Merges Latin and Devanagari OCR passes without duplicating English blocks.
 * Devanagari blocks that overlap a Latin block and contain no Devanagari script are dropped;
 * Devanagari blocks with Devanagari script replace overlapping (garbled) Latin blocks.
 */
internal fun mergeOcrBlocks(
    latinBlocks: List<OcrBlock>,
    devanagariBlocks: List<OcrBlock>,
): List<OcrBlock> {
    val suppressedLatin = BooleanArray(latinBlocks.size)
    val keptDevanagari = mutableListOf<OcrBlock>()

    for (devBlock in devanagariBlocks) {
        val overlappingLatinIndices = latinBlocks.indices.filter { idx ->
            rectOverlapRatio(devBlock.rect, latinBlocks[idx].rect) >= 0.45f
        }
        if (overlappingLatinIndices.isNotEmpty()) {
            if (devBlock.hasDevanagari()) {
                val overlappingLatin = overlappingLatinIndices.map { latinBlocks[it] }
                for (idx in overlappingLatinIndices) suppressedLatin[idx] = true
                keptDevanagari.add(mergeMissingLatinDigits(devBlock, overlappingLatin))
            }
        } else {
            val devNorm = normalizeOcrBlockText(devBlock.text)
            val sameRowExactDup = latinBlocks.any { lat ->
                sameVisualRow(devBlock.rect, lat.rect) && normalizeOcrBlockText(lat.text) == devNorm
            }
            if (!sameRowExactDup) keptDevanagari.add(devBlock)
        }
    }

    val combined = buildList {
        latinBlocks.forEachIndexed { idx, block -> if (!suppressedLatin[idx]) add(block) }
        addAll(keptDevanagari)
    }.sortedWith(compareBy({ it.rect.getOrElse(1) { 0 } }, { it.rect.getOrElse(0) { 0 } }))

    if (combined.size <= 1) return combined

    val rows = mutableListOf<MutableList<OcrBlock>>()
    for (block in combined) {
        val currentRow = rows.lastOrNull()
        if (currentRow != null && sameVisualRow(currentRow.first().rect, block.rect)) {
            currentRow.add(block)
        } else {
            rows.add(mutableListOf(block))
        }
    }
    return rows
        .sortedBy { row -> row.minOf { it.rect.getOrElse(1) { 0 } } }
        .flatMap { row -> row.sortedBy { it.rect.getOrElse(0) { 0 } } }
}

// Local copy of sync/gdrive's TaskAwait.kt — that file lives in a sibling
// module :core:ocr can't depend on. ponytail: duplicated here, promote to
// :core:storage if a third caller needs it.
// The await implementation now lives in OcrTaskAwait.kt. It handles canceled
// Tasks and releases readers on completion rather than coroutine cancellation.
