package com.redisense.rediscan.core.sync

import java.io.ByteArrayOutputStream
import java.io.InputStream

const val MAX_ERROR_BODY_BYTES = 64L * 1024L
const val MAX_METADATA_BODY_BYTES = 16L * 1024L * 1024L
const val MAX_SEGMENT_BODY_BYTES = 32L * 1024L * 1024L

/** Reads at most [maxBytes] from [input]; throws if the stream exceeds the cap. */
fun readBoundedBytes(input: InputStream, maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) {
            throw IllegalStateException("Response body exceeds maximum allowed size ($maxBytes bytes)")
        }
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

/** Reads at most [maxBytes] UTF-8 bytes from [input] as a String. */
fun readBoundedUtf8(input: InputStream, maxBytes: Long, truncateOnOverflow: Boolean = false): String {
    if (!truncateOnOverflow) {
        return String(readBoundedBytes(input, maxBytes), Charsets.UTF_8)
    }
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    var total = 0L
    while (total < maxBytes) {
        val toRead = minOf(buffer.size.toLong(), maxBytes - total).toInt()
        val read = input.read(buffer, 0, toRead)
        if (read < 0) break
        out.write(buffer, 0, read)
        total += read
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}
