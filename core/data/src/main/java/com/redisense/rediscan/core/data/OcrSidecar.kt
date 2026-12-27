package com.redisense.rediscan.core.data

import com.redisense.rediscan.core.ocr.OcrBlock
import com.redisense.rediscan.core.ocr.OcrResult
import com.redisense.rediscan.core.ocr.OcrWord
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * SPEC.md §9's sidecar JSON shape, `.scandoc/ocr/<hash8>.json`. Kept
 * separate from :core:ocr's plain [OcrResult]/[OcrBlock] so that module
 * stays free of a kotlinx.serialization dependency it otherwise wouldn't
 * need — JSON encoding lives here, next to the file write.
 */
@Serializable
private data class OcrSidecarDto(val text: String, val blocks: List<OcrBlockDto>)

@Serializable
private data class OcrWordDto(val text: String, val rect: List<Int>)

@Serializable
private data class OcrBlockDto(
    val text: String,
    val rect: List<Int>,
    val conf: Float,
    val words: List<OcrWordDto> = emptyList(),
)

private val ocrSidecarJson = Json { ignoreUnknownKeys = true }

fun OcrResult.toSidecarBytes(): ByteArray =
    ocrSidecarJson.encodeToString(
        OcrSidecarDto.serializer(),
        OcrSidecarDto(
            text = text,
            blocks = blocks.map { block ->
                OcrBlockDto(
                    text = block.text,
                    rect = block.rect,
                    conf = block.conf,
                    words = block.words.map { OcrWordDto(it.text, it.rect) },
                )
            },
        ),
    ).encodeToByteArray()

/** Only [OcrResult.text] is needed once a peer-fetched sidecar lands (FTS population) — blocks aren't consumed by any UI yet. */
fun sidecarTextFromBytes(bytes: ByteArray): String =
    ocrSidecarJson.decodeFromString(OcrSidecarDto.serializer(), bytes.decodeToString()).text

/** Full decode incl. [OcrBlock.rect]s — for the searchable-PDF text layer (SPEC.md §13). */
fun ocrResultFromSidecarBytes(bytes: ByteArray): OcrResult {
    val dto = ocrSidecarJson.decodeFromString(OcrSidecarDto.serializer(), bytes.decodeToString())
    return OcrResult(
        dto.text,
        dto.blocks.map { block ->
            OcrBlock(
                text = block.text,
                rect = block.rect,
                conf = block.conf,
                words = block.words.map { OcrWord(it.text, it.rect) },
            )
        },
    )
}
