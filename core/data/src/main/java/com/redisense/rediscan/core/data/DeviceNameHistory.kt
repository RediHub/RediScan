package com.redisense.rediscan.core.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Lightweight SharedPreferences-backed history mapping `deviceId -> displayName` for every device
 * ever seen via sync. Zero Room schema changes: lets Library/Recents keep attributing old scans
 * even after a stale peer is auto-removed or manually deleted from `DevicesScreen`.
 */
@Singleton
class DeviceNameHistory @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val PREFS_NAME = "device_name_history"
        private const val KEY_MAP_JSON = "names_json"
        private val serializer = MapSerializer(String.serializer(), String.serializer())
    }

    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val _namesById = MutableStateFlow(loadInitial())
    val namesById: StateFlow<Map<String, String>> = _namesById.asStateFlow()

    private fun loadInitial(): Map<String, String> {
        val raw = prefs.getString(KEY_MAP_JSON, null) ?: return emptyMap()
        return runCatching { Json.decodeFromString(serializer, raw) }.getOrDefault(emptyMap())
    }

    fun record(deviceId: String, displayName: String) {
        if (deviceId.isBlank() || displayName.isBlank()) return
        var changed = false
        _namesById.update { current ->
            if (current[deviceId] == displayName) {
                current
            } else {
                changed = true
                current + (deviceId to displayName)
            }
        }
        if (changed) {
            val encoded = Json.encodeToString(serializer, _namesById.value)
            prefs.edit().putString(KEY_MAP_JSON, encoded).apply()
        }
    }
}

/** Merges historical device names with live `PeerDevice` rows; live rows always take precedence. */
fun mergeDeviceNames(
    history: Map<String, String>,
    live: List<PeerDeviceEntity>,
): Map<String, String> = buildMap {
    putAll(history)
    for (device in live) {
        if (device.deviceId.isNotBlank() && device.displayName.isNotBlank()) {
            put(device.deviceId, device.displayName)
        }
    }
}
