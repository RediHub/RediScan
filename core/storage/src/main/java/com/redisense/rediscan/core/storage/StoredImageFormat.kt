package com.redisense.rediscan.core.storage

/** Durable image format; old rows/ops without this field remain JPEG. Thumbnails stay JPEG. */
enum class StoredImageFormat(val extension: String, val mime: String) {
    JPEG("jpg", "image/jpeg"),
    HEIC("heic", "image/heic"),
    PNG("png", "image/png");

    companion object {
        fun fromName(name: String?): StoredImageFormat = entries.firstOrNull { it.name == name } ?: JPEG
        fun detect(bytes: ByteArray): StoredImageFormat? {
            if (bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte()) return JPEG
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() &&
                bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
                bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
            ) return PNG
            if (bytes.size < 16 || String(bytes, 4, 4, Charsets.US_ASCII) != "ftyp") return null
            val size = bytes.take(4).fold(0L) { value, byte -> (value shl 8) or (byte.toLong() and 255) }
            if (size < 16 || size > bytes.size) return null
            return (8 until minOf(size.toInt(), 128) step 4).filterNot { it == 12 }.any {
                it + 4 <= bytes.size && String(bytes, it, 4, Charsets.US_ASCII) in setOf("heic", "heix", "hevc", "hevx")
            }.let { if (it) HEIC else null }
        }
    }
}
