package com.redisense.rediscan.core.storage

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Stable per-install device id — SPEC.md §8's HLC `dev` tiebreak, `Meta` row key, Drive `devices/<id>` paths. */
@Singleton
class DeviceIdRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    // Lazy, not eager: this class is now resolved as part of Hilt's DeviceIdRepository ->
    // HlcClock/ScanLibraryRepository singleton chain, which happens earlier/more eagerly
    // in the object graph (often on the main thread) than a call to .deviceId itself.
    private val prefs by lazy { context.getSharedPreferences("device_id", Context.MODE_PRIVATE) }

    val deviceId: String by lazy {
        prefs.getString(KEY, null) ?: UUID.randomUUID().toString().also { prefs.edit { putString(KEY, it) } }
    }

    private companion object {
        const val KEY = "deviceId"
    }
}
