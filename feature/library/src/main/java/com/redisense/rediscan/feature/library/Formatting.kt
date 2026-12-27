package com.redisense.rediscan.feature.library

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/** "18.4 MB" / "2 KB" / "1.2 GB" — decimal (SI) units, matching what Files apps show, not binary KiB/MiB. */
fun formatSize(bytes: Long): String {
    if (bytes < 1000) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes / 1000.0
    var unitIndex = 0
    while (value >= 1000 && unitIndex < units.lastIndex) {
        value /= 1000.0
        unitIndex++
    }
    return "%.1f %s".format(value, units[unitIndex])
}

/** "3:45 PM, 25 Jul" — for a future timestamp (e.g. "paused until"), where "N ago" phrasing doesn't apply. */
fun formatClockTime(epochMillis: Long): String =
    DateTimeFormatter.ofPattern("h:mm a, d MMM").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epochMillis))

/** "3 minutes ago" close in, falls back to an absolute date past a week out (DESIGN_PROMPT.md §2's "ugly cases"). */
fun formatRelativeTime(epochMillis: Long, now: Long = System.currentTimeMillis()): String {
    val diffMs = (now - epochMillis).coerceAtLeast(0)
    val minutes = TimeUnit.MILLISECONDS.toMinutes(diffMs)
    val hours = TimeUnit.MILLISECONDS.toHours(diffMs)
    val days = TimeUnit.MILLISECONDS.toDays(diffMs)
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes minute${if (minutes == 1L) "" else "s"} ago"
        hours < 24 -> "$hours hour${if (hours == 1L) "" else "s"} ago"
        days < 7 -> "$days day${if (days == 1L) "" else "s"} ago"
        else -> DateTimeFormatter.ofPattern("d MMM yyyy").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epochMillis))
    }
}
