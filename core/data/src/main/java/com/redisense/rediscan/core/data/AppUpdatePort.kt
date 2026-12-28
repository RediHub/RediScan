package com.redisense.rediscan.core.data

import kotlinx.coroutines.flow.StateFlow

sealed interface AppUpdateStatus {
    data object Idle : AppUpdateStatus
    data object Checking : AppUpdateStatus
    data object UpToDate : AppUpdateStatus
    data class Downloading(val versionName: String, val progress: Float? = null) : AppUpdateStatus
    data class ReadyToInstall(val versionName: String) : AppUpdateStatus
    data class Installing(val versionName: String, val progress: Float? = null) : AppUpdateStatus
    data class Error(val message: String) : AppUpdateStatus
}

data class AppUpdateUiState(
    val status: AppUpdateStatus = AppUpdateStatus.Idle,
    val unknownSourcesAllowed: Boolean = false,
    val canInstallSilently: Boolean = false,
    val lastCheckedAtMs: Long? = null,
)

/**
 * Bridges `:app`'s self-updater into `:feature:library` Settings without adding a reverse
 * module dependency.
 */
interface AppUpdatePort {
    val state: StateFlow<AppUpdateUiState>
    fun checkNow(manual: Boolean)
    fun installStagedNow()
    fun refreshPermissionState()
}
