package com.redisense.rediscan.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.DeviceFormFactor
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.SyncRunner
import com.redisense.rediscan.core.data.inferDeviceFormFactor
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DeviceUiRow(
    val id: String,
    val displayName: String,
    val isThisDevice: Boolean,
    val statusLine: String,
    val formFactor: DeviceFormFactor = DeviceFormFactor.PHONE,
)

@HiltViewModel
class DevicesViewModel @Inject constructor(
    repository: ScanLibraryRepository,
    private val syncRunner: SyncRunner,
) : ViewModel() {

    val rows: StateFlow<List<DeviceUiRow>> = repository.observeDevices()
        .map { devices ->
            devices.map { device ->
                DeviceUiRow(
                    id = device.deviceId,
                    displayName = if (device.isThisDevice) "${device.displayName} · this device" else device.displayName,
                    isThisDevice = device.isThisDevice,
                    statusLine = if (device.isThisDevice) "Active now" else "Last seen ${formatRelativeTime(device.lastSeenAtMillis)}",
                    formFactor = inferDeviceFormFactor(device.displayName),
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun deleteDevice(deviceId: String) {
        viewModelScope.launch { syncRunner.deleteDevice(deviceId) }
    }
}
