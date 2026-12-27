package com.redisense.rediscan.core.ocr

/** Pure result of OCR on one page — mirrors SPEC.md §9's sidecar JSON shape exactly. No ML Kit types leak past this file. */
data class OcrResult(val text: String, val blocks: List<OcrBlock>)

/** Word-level token inside an [OcrBlock] — [rect] = [left, top, width, height] in source bitmap pixel space. */
data class OcrWord(val text: String, val rect: List<Int>)

/** [rect] = [left, top, width, height] in the source bitmap's pixel space. List, not IntArray — avoids data class's reference-equality-on-arrays footgun. */
data class OcrBlock(val text: String, val rect: List<Int>, val conf: Float, val words: List<OcrWord> = emptyList())
