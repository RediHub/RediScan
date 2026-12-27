package com.redisense.rediscan.core.imaging

/** Must match EnhanceMode in enhance.h exactly — [nativeValue] crosses the JNI boundary as a raw int. */
enum class EnhanceMode(val nativeValue: Int, val displayOrder: Int) {
    ORIGINAL(0, 0),
    MAGIC_COLOR(1, 2),
    GRAYSCALE(2, 3),
    BLACK_AND_WHITE(3, 4),
    CLEAN_DOCUMENT(4, 1),
}
