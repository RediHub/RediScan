package com.redisense.rediscan.core.sync

private val PAGE_BLOB_NAME_REGEX = Regex("^\\d{4,}~[^/~]+~[0-9a-fA-F]{8}\\.(jpg|jpeg|heic|heif|png)$")
private val THUMB_NAME_REGEX = Regex("^[^/~]+~[0-9a-fA-F]{8}\\.jpg$")
private val OCR_NAME_REGEX = Regex("^[0-9a-fA-F]{8}\\.json$")
private val SIGNATURE_NAME_REGEX = Regex("^[^/~]+~[0-9a-fA-F]{8}\\.png$")

/** Returns true when [path] is an immutable content-addressed blob/thumb/OCR/signature artifact. */
fun isImmutableContentAddressedPath(path: String): Boolean {
    val normalized = path.trimStart('/')
    val leaf = normalized.substringAfterLast('/')
    return when {
        normalized.startsWith(".scandoc/thumbs/") -> THUMB_NAME_REGEX.matches(leaf)
        normalized.startsWith(".scandoc/ocr/") -> OCR_NAME_REGEX.matches(leaf)
        normalized.startsWith(".scandoc/signatures/") -> SIGNATURE_NAME_REGEX.matches(leaf)
        normalized.startsWith(".scandoc/") -> false
        else -> PAGE_BLOB_NAME_REGEX.matches(leaf)
    }
}

/** Returns true when an immutable content-addressed file is already indexed remotely with matching size. */
fun shouldSkipUploadFromIndex(path: String, expectedSize: Long, existingSize: Long?): Boolean =
    expectedSize > 0L && existingSize == expectedSize && isImmutableContentAddressedPath(path)
