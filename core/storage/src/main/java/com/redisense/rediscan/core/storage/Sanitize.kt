package com.redisense.rediscan.core.storage

/**
 * SPEC.md §3 disk-rendering sanitizer for folder/document names. Security-
 * relevant: op-log entries (and thus names) arrive from a shared cloud
 * drive and must be treated as untrusted input. Stripping every path
 * separator and trimming trailing dots/spaces to empty is what makes `".."`
 * and absolute paths impossible to reconstruct from the output — there's
 * no separate "reject .. " branch because there's nothing left to reject.
 */
private val FORBIDDEN_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

private val RESERVED_NAMES = setOf("CON", "PRN", "AUX", "NUL") +
    (1..9).map { "COM$it" } +
    (1..9).map { "LPT$it" }

private const val MAX_COMPONENT_BYTES = 255

fun sanitize(name: String): String {
    val stripped = buildString {
        for (c in name) {
            if (c in FORBIDDEN_CHARS || c.isISOControl()) continue
            append(c)
        }
    }
    val trimmed = stripped.trimEnd('.', ' ')
    val capped = capToByteLength(trimmed, MAX_COMPONENT_BYTES)
    // ponytail: reserved/empty names get a "_" prefix rather than a
    // generated placeholder — cheap disambiguation, still legible.
    return if (capped.isEmpty() || capped.uppercase() in RESERVED_NAMES) "_$capped" else capped
}

private fun capToByteLength(s: String, maxBytes: Int): String {
    val bytes = s.toByteArray(Charsets.UTF_8)
    if (bytes.size <= maxBytes) return s
    var end = maxBytes
    while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
    return String(bytes, 0, end, Charsets.UTF_8)
}
