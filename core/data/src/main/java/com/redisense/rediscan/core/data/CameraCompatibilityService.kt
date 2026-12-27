package com.redisense.rediscan.core.data

import kotlinx.coroutines.flow.StateFlow

enum class YuvSupportStatus { SUPPORTED, UNSUPPORTED, NOT_TESTED }

data class CameraCompatibilityRow(
    val width: Int,
    val height: Int,
    val label: String,
    val status: YuvSupportStatus,
    val detail: String,
)

data class CameraCompatibilityReport(
    val cameraId: String,
    val deviceModel: String,
    val completedAtMs: Long,
    val rows: List<CameraCompatibilityRow>,
)

data class CameraCompatibilityTestState(
    val running: Boolean = false,
    val progress: String? = null,
    val report: CameraCompatibilityReport? = null,
    val error: String? = null,
)

/** Implemented by capture; Settings does not depend on CameraX or camera ownership details. */
interface CameraCompatibilityService {
    val compatibilityTestState: StateFlow<CameraCompatibilityTestState>
    suspend fun runCompatibilityTest()
    suspend fun loadCompatibilityReport()
}
