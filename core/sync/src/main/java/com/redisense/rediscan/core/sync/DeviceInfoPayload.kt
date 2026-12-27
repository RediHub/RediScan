package com.redisense.rediscan.core.sync

import kotlinx.serialization.Serializable

/** [SyncProvider.putDeviceInfo]/[SyncProvider.listDevices] payload — Devices screen (design "sec-sync"). */
@Serializable
data class DeviceInfoPayload(
    val displayName: String,
    val lastActiveAtMillis: Long,
    val deviceType: String = "phone",
)
