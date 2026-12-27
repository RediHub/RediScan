package com.redisense.rediscan.core.storage

import java.security.MessageDigest

/** First 8 hex chars of the MD5 of [bytes] — cheap content-addressing, not cryptographic. */
fun md5Hex8(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("MD5").digest(bytes)
    return digest.joinToString("") { "%02x".format(it) }.take(8)
}

private val SAFE_TOKEN_REGEX = Regex("^[A-Za-z0-9._-]+$")

private fun requireSafeToken(label: String, value: String): String {
    require(value.isNotBlank() && value != "." && value != ".." && SAFE_TOKEN_REGEX.matches(value)) {
        "Invalid $label token: '$value'"
    }
    return value
}

/** `<rank>~<pageId>~<blobHash8>.<format>`, rank zero-padded to 4 digits (cosmetic sort only). */
fun buildPageFileName(rank: Long, pageId: String, blobHash8: String, format: StoredImageFormat = StoredImageFormat.JPEG): String =
    "%04d~%s~%s.%s".format(rank, requireSafeToken("pageId", pageId), requireSafeToken("blobHash8", blobHash8), format.extension)

/** SPEC.md §3: `.scandoc/thumbs/<pageId>~<hash8>.jpg` — FLAT, no rank. */
fun buildThumbFileName(pageId: String, blobHash8: String): String =
    "${requireSafeToken("pageId", pageId)}~${requireSafeToken("blobHash8", blobHash8)}.jpg"

/** SPEC.md §9: `.scandoc/ocr/<hash8>.json` — content-addressed by hash of the sidecar JSON bytes, not blobHash. */
fun buildOcrSidecarFileName(ocrHash8: String): String = "${requireSafeToken("ocrHash8", ocrHash8)}.json"

/** `.scandoc/signatures/<signatureId>~<hash8>.png` — FLAT, no rank, no per-document folder (mirrors buildThumbFileName's shape). PNG (not JPEG) for alpha transparency. */
fun buildSignatureFileName(signatureId: String, blobHash8: String): String =
    "${requireSafeToken("signatureId", signatureId)}~${requireSafeToken("blobHash8", blobHash8)}.png"
