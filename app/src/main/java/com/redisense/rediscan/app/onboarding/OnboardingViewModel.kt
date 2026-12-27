package com.redisense.rediscan.app.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.CameraCompatibilityService
import com.redisense.rediscan.core.data.ImportPreview
import com.redisense.rediscan.core.data.LocalImportScanner
import com.redisense.rediscan.core.data.OnboardingPrefs
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class OnboardingStep { CONNECT, IMPORT, CAMERA_COMPATIBILITY }

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val importScanner: LocalImportScanner,
    private val onboardingPrefs: OnboardingPrefs,
    private val cameraCompatibilityService: CameraCompatibilityService,
) : ViewModel() {

    private val _step = MutableStateFlow(OnboardingStep.CONNECT)
    val step: StateFlow<OnboardingStep> = _step.asStateFlow()

    private val _importPreview = MutableStateFlow<ImportPreview?>(null)
    val importPreview: StateFlow<ImportPreview?> = _importPreview.asStateFlow()

    private val _finished = MutableSharedFlow<Unit>()
    val finished: SharedFlow<Unit> = _finished.asSharedFlow()

    val cameraCompatibilityState = cameraCompatibilityService.compatibilityTestState
    private val _cameraCompatibilityReady = MutableStateFlow(false)
    val cameraCompatibilityReady: StateFlow<Boolean> = _cameraCompatibilityReady.asStateFlow()
    private var cameraCompatibilityLoadJob: Job? = null
    private var cameraCompatibilityJob: Job? = null

    /** Reached via either "Connect" (after SyncViewModel completes) or "Skip · stay local". */
    fun onConnectStepDone() {
        _step.value = OnboardingStep.IMPORT
        viewModelScope.launch {
            val preview = importScanner.scanForImport()
            if (preview == null) {
                beginCameraCompatibilityStep()
            } else {
                _importPreview.value = preview
            }
        }
    }

    fun confirmImport() {
        val preview = _importPreview.value ?: return beginCameraCompatibilityStep()
        viewModelScope.launch {
            importScanner.commitImport(preview)
            beginCameraCompatibilityStep()
        }
    }

    fun skipImport() = beginCameraCompatibilityStep()

    private fun beginCameraCompatibilityStep() {
        _step.value = OnboardingStep.CAMERA_COMPATIBILITY
        _cameraCompatibilityReady.value = false
        cameraCompatibilityLoadJob?.cancel()
        cameraCompatibilityLoadJob = viewModelScope.launch {
            try {
                if (cameraCompatibilityState.value.report == null) {
                    cameraCompatibilityService.loadCompatibilityReport()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A saved-report read is best-effort. Readiness lets the screen request permission
                // and run a fresh hardware check instead of getting stuck on this step.
            }
            _cameraCompatibilityReady.value = true
        }
    }

    fun runCameraCompatibilityCheck() {
        if (!_cameraCompatibilityReady.value || cameraCompatibilityState.value.report != null ||
            cameraCompatibilityState.value.running || cameraCompatibilityJob?.isActive == true
        ) return
        cameraCompatibilityJob = viewModelScope.launch {
            cameraCompatibilityService.runCompatibilityTest()
        }
    }

    fun cancelCameraCompatibilityCheck() {
        cameraCompatibilityJob?.cancel()
    }

    fun skipCameraCompatibilityCheck() {
        cameraCompatibilityJob?.cancel()
        cameraCompatibilityLoadJob?.cancel()
        finish()
    }

    private fun finish() {
        onboardingPrefs.setCompleted()
        viewModelScope.launch { _finished.emit(Unit) }
    }
}
