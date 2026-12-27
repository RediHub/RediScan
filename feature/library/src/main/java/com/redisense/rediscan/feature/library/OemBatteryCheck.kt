package com.redisense.rediscan.feature.library

import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.PowerManager

/** SPEC.md "OEM battery killers" — manufacturers known to aggressively kill background work. */
private val AGGRESSIVE_OEMS = setOf("xiaomi", "oppo", "vivo", "huawei", "samsung")

/** Takes the manufacturer string explicitly (not Build.MANUFACTURER internally) so this is plain-JVM testable. */
fun isAggressiveOem(manufacturer: String): Boolean = manufacturer.trim().lowercase() in AGGRESSIVE_OEMS

/**
 * Returns true only when the OS actually restricted or put RediScan to sleep (background-restricted
 * or standby bucket RARE/RESTRICTED — e.g., Samsung One UI Sleeping/Deep Sleeping apps).
 * Returns false on normal Optimized mode or when battery-optimization exemption is already granted.
 */
fun isAppRestrictedOrSleeping(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
    val powerManager = context.getSystemService(PowerManager::class.java)
    if (powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true) return false
    val activityManager = context.getSystemService(ActivityManager::class.java)
    if (activityManager?.isBackgroundRestricted == true) return true
    val usageStatsManager = context.getSystemService(UsageStatsManager::class.java)
    val bucket = runCatching { usageStatsManager?.appStandbyBucket }.getOrNull() ?: return false
    return bucket >= UsageStatsManager.STANDBY_BUCKET_RARE
}
