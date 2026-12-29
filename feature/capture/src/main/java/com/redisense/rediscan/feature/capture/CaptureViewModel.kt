package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.SystemClock
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.data.CaptureMultiFrameMode
import com.redisense.rediscan.core.data.CapturePipelinePrefs
import com.redisense.rediscan.core.data.CaptureSettingsPrefs
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.imaging.EnhanceMode
import com.redisense.rediscan.core.imaging.NativeImaging
import com.redisense.rediscan.core.imaging.Quad
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject

sealed interface CaptureScreenState {
    data object Camera : CaptureScreenState

    /**
     * Multi-page review after "Done" — see [CaptureViewModel.pendingPages]/
     * [CaptureViewModel.activeReviewIndex] for the actual page data (this
     * state carries none of its own; [CaptureReviewScreen] reads those
     * StateFlows directly). Nothing is warped/committed until
     * [CaptureViewModel.onSaveAllPressed] — every page here is still its
     * untouched raw capture.
     */
    data object Review : CaptureScreenState
}

sealed interface CaptureEvent {
    data class Error(val message: String) : CaptureEvent
    data class OriginalReady(val original: OriginalCaptureExport) : CaptureEvent
    data class OriginalExportFailed(val message: String) : CaptureEvent

    /** Emitted only after a successful manual or automatic capture enters the pending tray. */
    data object Captured : CaptureEvent

    /** Emitted when single-page "Review after each scan" Save commits a page. */
    data class Saved(val documentId: String) : CaptureEvent
}

/** One captured-but-not-yet-committed page — lives only in this ViewModel until saved. */
data class PendingPage(
    val id: String,
    val file: File,
    val width: Int,
    val height: Int,
    val quad: Quad,
    val cropMode: CropMode = CropMode.FOUR_POINT,
    val rotationDegrees: Int = 0,
    val detectingQuad: Boolean = false,
)

/**
 * Shared across [CaptureScreen] and [CaptureReviewScreen] — a 2-state flow
 * doesn't need Navigation-Compose, [CaptureScreenState] hoisted here is
 * enough.
 */
@HiltViewModel
class CaptureViewModel @Inject constructor(
    private val cameraController: CameraController,
    private val gyroMonitor: GyroMonitor,
    private val pageQueue: PageProcessingQueue,
    private val scanLibraryRepository: ScanLibraryRepository,
    private val captureSettingsPrefs: CaptureSettingsPrefs,
    private val capturePipelinePrefs: CapturePipelinePrefs,
    private val originalCaptureExporter: OriginalCaptureExporter,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // Nav-arg-aware: non-null when arriving via "Continue scanning" from
    // Document Detail (SPEC.md's batch-capture flow appends to that
    // Document); null for a fresh session, in which case the first
    // "Save" silently mints one (see onSaveAllPressed()).
    private var currentDocumentId: String? = savedStateHandle.get<String>("documentId")

    // Which folder a freshly auto-created Document should land in — set
    // when "New Scan" is launched from inside a Library subfolder; null
    // (library root) otherwise. Irrelevant once currentDocumentId is set.
    private val targetFolderId: String? = savedStateHandle.get<String>("folderId")

    private val _screenState = MutableStateFlow<CaptureScreenState>(CaptureScreenState.Camera)
    val screenState: StateFlow<CaptureScreenState> = _screenState.asStateFlow()

    private val _events = MutableSharedFlow<CaptureEvent>()
    val events: SharedFlow<CaptureEvent> = _events.asSharedFlow()
    private val _exportingOriginal = MutableStateFlow(false)
    val exportingOriginal: StateFlow<Boolean> = _exportingOriginal.asStateFlow()

    val reviewAfterEachScan: StateFlow<Boolean> = captureSettingsPrefs.reviewAfterEachScan

    private val _maskRevision = MutableStateFlow(0)
    val maskRevision: StateFlow<Int> = _maskRevision.asStateFlow()

    /** Passthrough for [CaptureScreen]'s live overlay — see [CameraController.detectedQuad]. */
    val detectedQuad: StateFlow<DetectedFrameQuad?> = cameraController.detectedQuad

    val orientationQuat: StateFlow<FloatArray> = gyroMonitor.orientationQuat

    internal val levelGravity: StateFlow<LevelGravity?> = gyroMonitor.levelGravity

    // Captured-this-session, not-yet-saved pages — both the shooting-phase
    // tray's and the Review screen's source of truth. A plain removable/
    // insertable list (unlike PageProcessingQueue.trayItems, which only
    // ever upserts) so deleting one actually drops the count, and a retake
    // can reinsert at its original index instead of appending at the end.
    private val _pendingPages = MutableStateFlow<List<PendingPage>>(restorePendingPages(savedStateHandle))
    val pendingPages: StateFlow<List<PendingPage>> = _pendingPages.asStateFlow()

    private val _activeReviewIndex = MutableStateFlow(
        (savedStateHandle.get<Int>(KEY_ACTIVE_REVIEW_INDEX) ?: 0)
            .coerceIn(0, _pendingPages.value.lastIndex.coerceAtLeast(0)),
    )
    val activeReviewIndex: StateFlow<Int> = _activeReviewIndex.asStateFlow()

    init {
        if (savedStateHandle.get<Boolean>(KEY_IN_REVIEW) == true && _pendingPages.value.isNotEmpty()) {
            _screenState.value = CaptureScreenState.Review
        }
        viewModelScope.launch {
            combine(_pendingPages, _activeReviewIndex, _screenState) { pages, idx, screen -> Triple(pages, idx, screen) }
                .collect { (pages, idx, screen) ->
                    savedStateHandle[KEY_PENDING_PAGES] = encodePendingPages(pages)
                    savedStateHandle[KEY_ACTIVE_REVIEW_INDEX] = idx
                    savedStateHandle[KEY_IN_REVIEW] = (screen is CaptureScreenState.Review)
                    currentDocumentId?.let { savedStateHandle["documentId"] = it }
                }
        }
    }

    // `_cameraBound` records that the initial bind/resolution selection succeeded. The public
    // state also follows the live session, which closes on ON_STOP and reopens asynchronously.
    private val _cameraBound = MutableStateFlow(false)
    val cameraBound: StateFlow<Boolean> = combine(_cameraBound, cameraController.captureReady) { bound, ready ->
        bound && ready
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val _captureBusy = MutableStateFlow(false)
    val captureBusy: StateFlow<Boolean> = _captureBusy.asStateFlow()
    private val bindingMutex = Mutex()
    private val _cameraMessage = MutableStateFlow<String?>(null)
    val cameraMessage: StateFlow<String?> = combine(
        _cameraMessage,
        cameraController.sessionProblem,
    ) { localMessage, sessionProblem ->
        sessionProblem ?: localMessage
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val captureResolutions = cameraController.captureResolutions
    val captureResolution = cameraController.captureResolution
    val unavailableResolutions = cameraController.unavailableResolutions
    val yuvOnlyEnabled = cameraController.yuvOnlyEnabled
    val yuvCaptureActive = cameraController.yuvCaptureActive
    val multiFrameMode: StateFlow<CaptureMultiFrameMode> = capturePipelinePrefs.multiFrameMode

    fun setMultiFrameMode(mode: CaptureMultiFrameMode) = capturePipelinePrefs.setMultiFrameMode(mode)

    /**
     * UI mirror of the queue-depth throttle (SPEC.md §5: ">8 pending ->
     * briefly throttle the shutter") — the guard that actually matters
     * still lives inside [performCapture]/the auto-gate below, this is
     * just what [CaptureScreen] uses to visually dim/disable the shutter.
     */
    val canCapture: StateFlow<Boolean> = combine(
        _screenState, pageQueue.pendingCount, cameraBound, _captureBusy,
    ) { state, pending, ready, busy ->
        state is CaptureScreenState.Camera && ready && !busy &&
            !isQueueThrottled(pending, PageProcessingQueue.MAX_PENDING_BEFORE_THROTTLE)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    // ponytail: non-persisted placeholder until :feature:settings (SPEC §14)
    // exists to own this properly. In-memory only; defaults to off — auto
    // capture firing on a page the user wasn't ready for was more surprising
    // than convenient, so it's opt-in per session now.
    private val _autoShutterEnabled = MutableStateFlow(false)
    val autoShutterEnabled: StateFlow<Boolean> = _autoShutterEnabled.asStateFlow()

    // Manual flash control (DESIGN_PROMPT.md §3 lists it as a capture-screen
    // control). Camera2 control state is managed here and mirrored in StateFlow.
    // Seeded from the last persisted choice so it survives scans and app relaunches.
    private val _flashMode = MutableStateFlow(
        captureSettingsPrefs.getFlashModeName()?.let { name ->
            FlashMode.entries.find { it.name == name }
        } ?: FlashMode.OFF,
    )
    val flashMode: StateFlow<FlashMode> = _flashMode.asStateFlow()

    // Only known once bind() completes (camera binding is async, happens
    // after first composition) — plain Boolean would never trigger a
    // recomposition once it becomes true, so this has to be state.
    private val _hasFlashUnit = MutableStateFlow(false)
    val hasFlashUnit: StateFlow<Boolean> = _hasFlashUnit.asStateFlow()

    // Session-scoped default for the camera-screen enhance filmstrip —
    // every saved capture uses this mode.
    private val _defaultEnhanceMode = MutableStateFlow(EnhanceMode.CLEAN_DOCUMENT)
    val defaultEnhanceMode: StateFlow<EnhanceMode> = _defaultEnhanceMode.asStateFlow()
    private var capturedStatusJob: Job? = null

    fun setDefaultEnhanceMode(mode: EnhanceMode) {
        _defaultEnhanceMode.value = mode
    }

    fun setPreviewPaused(paused: Boolean) {
        viewModelScope.launch { cameraController.setPreviewPaused(paused) }
    }

    fun setFlashMode(mode: FlashMode) {
        val previous = _flashMode.value
        try {
            cameraController.setFlashMode(mode)
            _flashMode.value = mode
            captureSettingsPrefs.setFlashModeName(mode.name)
            if (_cameraMessage.value?.startsWith("Couldn't switch flash to ") == true) {
                _cameraMessage.value = null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            var previousRestored = false
            var offApplied = false
            val restored = try {
                cameraController.setFlashMode(previous)
                previousRestored = true
                previous
            } catch (restore: CancellationException) {
                throw restore
            } catch (_: Exception) {
                try {
                    cameraController.setFlashMode(FlashMode.OFF)
                    offApplied = true
                } catch (off: CancellationException) {
                    throw off
                } catch (_: Exception) {
                    // OFF remains the saved choice; the session can apply it after reopening.
                }
                FlashMode.OFF
            }
            _flashMode.value = restored
            captureSettingsPrefs.setFlashModeName(restored.name)
            _cameraMessage.value = if (previousRestored) {
                "Couldn't switch flash to ${mode.name.lowercase()}: $reason. Kept ${previous.name.lowercase()}."
            } else if (offApplied) {
                "Couldn't switch flash to ${mode.name.lowercase()}: $reason. The previous mode could not be restored; flash was set to Off."
            } else {
                "Couldn't switch flash to ${mode.name.lowercase()}: $reason. The previous mode could not be restored; the saved mode is Off. Reopen the camera and try again."
            }
        }
    }

    private val lateStillQuadGuard = LateStillQuadGuard()

    // Shared latch between manual and auto capture paths. Root-cause fix,
    // not a band-aid: performCapture() is async (takePicture+redetect span
    // several analysis frames), so screenState alone doesn't help here —
    // it never leaves Camera on a fresh capture. One flag, checked at the
    // top of performCapture(), covers both "auto-gate re-fires mid-capture"
    // and "manual press races an in-flight auto-fire."
    private var captureInFlight = false

    // Set by onRetakeActivePressed() so the NEXT successful performCapture()
    // reinserts at the discarded page's original position instead of
    // appending at the end — keeps page order stable across a retake.
    private var pendingRetakeSlotIndex: Int? = null

    // True while a retake-from-Review is in flight — the next successful
    // capture should return straight to Review (at the reinserted index)
    // instead of leaving the user stranded on Camera.
    private var returnToReviewAfterCapture = false

    // Perspective-rectified bitmap of the last KEPT page (see CameraController
    // .computeWarpedPageBitmap) — the authoritative duplicate check, run AFTER a capture
    // completes, via ORB feature matching (see isSamePageOrb). Several earlier attempts compared
    // pixel/intensity content straight off the live 640x480 analyzer stream and kept
    // false-triggering on ordinary camera pan/nudge — independently re-detecting the page's quad
    // on each shot isn't precise enough for pixel-level comparison to survive that registration
    // slop. ORB is built for "same scene, different viewpoint," so it tolerates it.
    private var lastCapturedPageBitmap: Bitmap? = null
    // Raw files remain session-owned until the processing queue accepts each one.
    private var saveHandoffPages: List<PendingPage> = emptyList()
    private var saveInFlight = false

    // Minimum gap between any two auto-fire attempts — this is now the ONLY thing throttling
    // repeat auto-fires while the same page sits under the camera (see performCapture(): the
    // live pre-capture gate no longer tries to predict same-page at all, since every attempt at
    // that proved too unreliable; the ORB check after each capture is the sole source of truth).
    // Stamped in performCapture()'s `finally`, not on entry — takePicture()+redetect can take
    // 2-4s on its own, which used to eat the entire cooldown before the capture had even finished.
    private var lastCaptureAtMs = 0L

    private val _sameAsLastCapture = MutableStateFlow(false)
    /** True right after an auto-fire was confirmed (via ORB, post-capture) to be a duplicate of the last kept page — drives the "Page Captured. Change page" pill. */
    val sameAsLastCapture: StateFlow<Boolean> = _sameAsLastCapture.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                cameraController.detectedQuad,
                cameraController.afAeState,
                gyroMonitor.gyroMagnitude,
                _autoShutterEnabled,
                _screenState,
                cameraBound,
                pageQueue.pendingCount,
            ) { values ->
                val quad = values[0] as DetectedFrameQuad?
                val afAe = values[1] as AfAeState
                val gyroMag = values[2] as Float
                val autoEnabled = values[3] as Boolean
                val screenState = values[4] as CaptureScreenState
                val ready = values[5] as Boolean
                val pending = values[6] as Int
                autoEnabled &&
                    screenState is CaptureScreenState.Camera &&
                    ready &&
                    !captureInFlight &&
                    !isQueueThrottled(pending, PageProcessingQueue.MAX_PENDING_BEFORE_THROTTLE) &&
                    quad != null &&
                    isLiveDetectionFresh(quad.analyzedAtElapsedMs, SystemClock.elapsedRealtime()) &&
                    quad.stable &&
                    quad.sharp &&
                    afAe.isAfLocked &&
                    afAe.isAeConverged &&
                    gyroMag < GYRO_STEADY_THRESHOLD_RAD_S &&
                    (System.currentTimeMillis() - lastCaptureAtMs) >= AUTO_CAPTURE_COOLDOWN_MS
            }.collect { shouldFire ->
                if (shouldFire) {
                    performCapture(auto = true)
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        // Saved jobs have already transferred ownership and cleared _pendingPages.
        // A cancelled ViewModel scope cannot run its own cleanup coroutine.
        cameraController.discardSessionFiles((_pendingPages.value + saveHandoffPages).map { it.file })
        lastCapturedPageBitmap?.recycle()
    }

    fun setAutoShutterEnabled(enabled: Boolean) {
        if (enabled && captureResolution.value?.vendorOnly == true) {
            _cameraMessage.value = "Experimental modes use manual shutter only. Select 12M for Auto Capture."
            return
        }
        _autoShutterEnabled.value = enabled
    }

    fun startGyroMonitor() = gyroMonitor.start()
    fun stopGyroMonitor() = gyroMonitor.stop()
    fun releaseCameraPreview(previewView: Camera2PreviewView) {
        _cameraBound.value = false
        cameraController.releasePreview(previewView)
    }

    // Camera binding is async (finishes after first composition) — the
    // 3-state overlay needs to know "bound but nothing detected yet"
    // (searching) apart from "not bound yet" (nothing drawn at all).
    suspend fun bindCamera(lifecycleOwner: LifecycleOwner, previewView: Camera2PreviewView) {
        bindingMutex.withLock {
            _cameraBound.value = false
            _cameraMessage.value = null
            try {
                val requested = captureResolution.value ?: captureSettingsPrefs.getCaptureResolutionSize()
                    ?.let { (width, height) -> CaptureResolution(width, height) }
                bindCameraInternal(lifecycleOwner, previewView, requested)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _cameraMessage.value = "Couldn't start the camera. Return to Library and try again."
            }
        }
    }

    private suspend fun bindCameraInternal(
        lifecycleOwner: LifecycleOwner,
        previewView: Camera2PreviewView,
        resolution: CaptureResolution?,
    ) {
        cameraController.bind(lifecycleOwner, previewView, resolution, initialFlashMode = _flashMode.value)
        // CameraController.bind already configured the session with _flashMode.value, avoiding
        // a redundant second setFlashMode / configureStreamsLocked pass on camera open.
        _hasFlashUnit.value = cameraController.hasFlashUnit
        _cameraMessage.value = cameraController.compatibilityMessage
        // Persist only a successfully opened mode, including a compatible fallback.
        captureResolution.value?.let { selected ->
            captureSettingsPrefs.setCaptureResolutionSize(selected.width, selected.height)
        }
        _cameraBound.value = true
    }

    fun setCaptureResolution(resolution: CaptureResolution, lifecycleOwner: LifecycleOwner, previewView: Camera2PreviewView) {
        if (captureInFlight || !cameraBound.value || resolution == captureResolution.value) return
        unavailableResolutions.value[resolution]?.let {
            _cameraMessage.value = it
            return
        }
        // Close the capture gate immediately, before launching the asynchronous rebind.
        _cameraBound.value = false
        viewModelScope.launch {
            bindingMutex.withLock {
                val previous = captureResolution.value
                _cameraMessage.value = null
                try {
                    bindCameraInternal(lifecycleOwner, previewView, resolution)
                    if (resolution.vendorOnly && !yuvOnlyEnabled.value) {
                        _autoShutterEnabled.value = false
                        _cameraMessage.value = "${resolution.label} is experimental. Capture may pause briefly; smaller images are rejected."
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is CaptureCapabilityFailure) {
                        cameraController.markResolutionUnavailable(resolution)
                    }
                    try {
                        bindCameraInternal(lifecycleOwner, previewView, previous)
                        _cameraMessage.value = "Couldn't switch to ${resolution.label}. Using ${captureResolution.value?.label}."
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _cameraMessage.value = "Couldn't restart the camera. Return to Library and try again."
                    }
                }
            }
        }
    }

    fun onShutterPressed() = performCapture(auto = false)

    /** Tray delete — drops the pending capture entirely (fixes the tray count never shrinking). */
    fun onDeletePendingPage(pageId: String) {
        if (_exportingOriginal.value) return
        val page = _pendingPages.value.find { it.id == pageId } ?: return
        lateStillQuadGuard.clearPage(pageId)
        _pendingPages.update { list -> list.filterNot { it.id == pageId } }
        // Otherwise Auto Capture keeps believing this now-deleted page is still "already
        // captured" and refuses to refire on it — the user just asked for exactly that.
        forgetLastCapture()
        viewModelScope.launch(Dispatchers.IO) { page.file.delete() }
    }

    /**
     * SPEC.md §5: "shutter never blocks" — the shutter stays fast and
     * fires straight into [_pendingPages] with no forced per-photo wait.
     * Nothing is warped/committed yet; that only happens once the user
     * reviews the whole batch after "Done" and taps Save (see
     * [onSaveAllPressed]). The quad comes from [CameraController
     * .takePicture]'s own fresh re-detection on the captured still
     * (already in that photo's own pixel space); falls back to the live-
     * detected quad (imperfectly cross-stream-mapped), then
     * the full frame if neither found anything.
     */
    private fun performCapture(auto: Boolean) {
        val requestedAtMs = SystemClock.elapsedRealtime()
        if (auto && captureResolution.value?.vendorOnly == true) return
        if (!cameraBound.value || captureInFlight || saveInFlight ||
            _screenState.value !is CaptureScreenState.Camera ||
            isQueueThrottled(pageQueue.pendingCount.value, PageProcessingQueue.MAX_PENDING_BEFORE_THROTTLE)) {
            return
        }
        captureInFlight = true
        capturedStatusJob?.cancel()
        capturedStatusJob = null
        _captureBusy.value = true
        _cameraMessage.value = if (captureResolution.value?.vendorOnly == true) {
            "Attempting ${captureResolution.value?.label} experimental capture…"
        } else "Capturing…"

        // Snapshot before takePicture() — closest read to the actual
        // shutter moment, since the analyzer keeps overwriting this in the
        // background. Only used as a fallback if the still-redetect finds
        // nothing.
        val detected = cameraController.detectedQuad.value
        val insertAt = pendingRetakeSlotIndex.also { pendingRetakeSlotIndex = null }
        val returnToReview = returnToReviewAfterCapture.also { returnToReviewAfterCapture = false }
        viewModelScope.launch {
            var capturedFile: File? = null
            var addedToReview = false
            val newPageId = UUID.randomUUID().toString()
            try {
                val photo = cameraController.takePicture(
                    requestedAtMs = requestedAtMs,
                    onPreparing = { _cameraMessage.value = "Preparing image…" },
                    onStaged = { file, width, height ->
                        capturedFile = file
                        val fallbackQuad = detected?.takeIf {
                            it.stable && isLiveDetectionFresh(it.analyzedAtElapsedMs, requestedAtMs)
                        }?.let {
                            sensorToImageQuad(it.quad, it.analysisWidth, it.analysisHeight, it.rotationDegrees, width, height)
                        } ?: Quad.fullFrame(width, height)

                        val newPage = PendingPage(newPageId, file, width, height, fallbackQuad, detectingQuad = true)
                        val reviewing = _screenState.value is CaptureScreenState.Review
                        val selectedId = if (reviewing) _pendingPages.value.getOrNull(_activeReviewIndex.value)?.id else null
                        _pendingPages.update { list ->
                            if (insertAt != null && insertAt <= list.size) {
                                list.toMutableList().apply { add(insertAt, newPage) }
                            } else {
                                list + newPage
                            }
                        }
                        addedToReview = true
                        _cameraMessage.value = "Captured"
                        capturedStatusJob = viewModelScope.launch {
                            delay(1_600)
                            if (_cameraMessage.value == "Captured") _cameraMessage.value = null
                            capturedStatusJob = null
                        }
                        if (reviewing && selectedId != null) {
                            _activeReviewIndex.value = _pendingPages.value.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
                        }
                        if ((returnToReview || captureSettingsPrefs.getReviewAfterEachScan()) && !reviewing) {
                            _activeReviewIndex.value = (insertAt ?: 0).coerceIn(0, _pendingPages.value.lastIndex)
                            _screenState.value = CaptureScreenState.Review
                        }
                        captureInFlight = false
                        _captureBusy.value = false
                        lastCaptureAtMs = System.currentTimeMillis()
                        viewModelScope.launch { _events.emit(CaptureEvent.Captured) }
                    },
                )

                val finalQuad = photo.quad
                    ?: detected?.takeIf {
                        it.stable && isLiveDetectionFresh(it.analyzedAtElapsedMs, requestedAtMs)
                    }?.let {
                        sensorToImageQuad(it.quad, it.analysisWidth, it.analysisHeight, it.rotationDegrees, photo.width, photo.height)
                    }
                    ?: Quad.fullFrame(photo.width, photo.height)

                val warped = if (captureResolution.value?.vendorOnly == true || !auto) null else
                    withContext(Dispatchers.IO) { cameraController.computeWarpedPageBitmap(photo.file, finalQuad) }
                if (auto && warped != null && isSamePageOrb(lastCapturedPageBitmap, warped)) {
                    _pendingPages.update { list -> list.filterNot { it.id == newPageId } }
                    withContext(Dispatchers.IO) { photo.file.delete() }
                    warped.recycle()
                    _sameAsLastCapture.value = true
                    _cameraMessage.value = null
                    return@launch
                }
                _sameAsLastCapture.value = false
                if (warped != null) {
                    lastCapturedPageBitmap?.recycle()
                    lastCapturedPageBitmap = warped
                }
                if (photo.quad != null) {
                    applyLateStillQuad(newPageId, photo.quad)
                } else {
                    clearDetectingQuad(newPageId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _cameraMessage.value = e.message ?: "Capture failed"
                _events.emit(CaptureEvent.Error(e.message ?: "Capture failed"))
            } finally {
                clearDetectingQuad(newPageId)
                if (!addedToReview) withContext(NonCancellable + Dispatchers.IO) { capturedFile?.delete() }
                if (!addedToReview && (
                    _cameraMessage.value == "Preparing image…" ||
                        _cameraMessage.value == "Capturing…" ||
                        _cameraMessage.value?.startsWith("Attempting ") == true
                    )
                ) {
                    _cameraMessage.value = null
                }
                captureInFlight = false
                _captureBusy.value = false
                if (lastCaptureAtMs == 0L) lastCaptureAtMs = System.currentTimeMillis()
            }
        }
    }

    // Which onExit callback to invoke once Save actually commits — set by
    // onDonePressed, consumed by onSaveAllPressed.
    private var reviewExit: (() -> Unit)? = null
    /** Open Review immediately; its host retains the camera only while capture owns its result. */
    fun onDonePressed(onExit: () -> Unit) {
        if (_screenState.value is CaptureScreenState.Review || saveInFlight) return
        if (_pendingPages.value.isEmpty() && !_captureBusy.value) {
            onExit()
            return
        }
        pendingRetakeSlotIndex = null
        returnToReviewAfterCapture = false
        reviewExit = onExit
        _activeReviewIndex.value = 0
        _screenState.value = CaptureScreenState.Review
    }

    internal fun clearDetectingQuad(pageId: String) {
        _pendingPages.update { list ->
            var changed = false
            val next = list.map { page ->
                if (page.id == pageId && page.detectingQuad) {
                    changed = true
                    page.copy(detectingQuad = false)
                } else page
            }
            if (changed) next else list
        }
    }

    internal fun applyLateStillQuad(pageId: String, rawQuad: Quad) {
        if (lateStillQuadGuard.isManuallyEdited(pageId)) {
            clearDetectingQuad(pageId)
            return
        }
        val rawCoords = rawQuad.toFloatArray()
        _pendingPages.update { list ->
            list.map { page ->
                if (page.id != pageId) {
                    page
                } else {
                    val rotated = lateStillQuadGuard.resolveLateQuadCoords(
                        pageId = pageId,
                        rawCoords = rawCoords,
                        width = page.width,
                        height = page.height,
                        rotationDegrees = page.rotationDegrees,
                    ) ?: return@map page.copy(detectingQuad = false)
                    page.copy(
                        quad = Quad(
                            topLeft = android.graphics.PointF(rotated[0], rotated[1]),
                            topRight = android.graphics.PointF(rotated[2], rotated[3]),
                            bottomRight = android.graphics.PointF(rotated[4], rotated[5]),
                            bottomLeft = android.graphics.PointF(rotated[6], rotated[7]),
                        ),
                        detectingQuad = false,
                    )
                }
            }
        }
    }

    /** Hardware back / on-screen back from Review — pure navigation, nothing is discarded. */
    fun onReviewBackToCamera() {
        _screenState.value = CaptureScreenState.Camera
    }

    fun setCropMode(mode: CropMode) {
        if (saveInFlight) return
        val index=_activeReviewIndex.value
        _pendingPages.update { pages -> pages.mapIndexed { i,p -> if(i==index) p.copy(cropMode=mode) else p } }
    }

    fun onReviewPageSelected(index: Int) {
        _activeReviewIndex.value = index.coerceIn(0, _pendingPages.value.lastIndex.coerceAtLeast(0))
    }

    /** Updates the quad of whichever page is currently active in Review. */
    fun updateActiveQuad(quad: Quad) {
        val idx = _activeReviewIndex.value
        _pendingPages.update { list ->
            if (idx !in list.indices) return@update list
            val page = list[idx]
            lateStillQuadGuard.markManuallyEdited(page.id)
            val bounded = constrainCropQuad(page.quad, quad, page.width, page.height)
            list.toMutableList().apply { this[idx] = page.copy(quad = bounded) }
        }
    }

    /** Discards the active page entirely — never committed, nothing to soft-delete. */
    fun onDeleteActivePressed() {
        if (_exportingOriginal.value) return
        val idx = _activeReviewIndex.value
        val page = _pendingPages.value.getOrNull(idx) ?: return
        lateStillQuadGuard.clearPage(page.id)
        _pendingPages.update { list -> list.filterNot { it.id == page.id } }
        forgetLastCapture()
        viewModelScope.launch(Dispatchers.IO) { page.file.delete() }
        val remaining = _pendingPages.value
        if (remaining.isEmpty() && !_captureBusy.value) {
            _screenState.value = CaptureScreenState.Camera
            reviewExit = null
        } else {
            _activeReviewIndex.value = idx.coerceAtMost(remaining.lastIndex.coerceAtLeast(0))
        }
    }

    /** Discards the active page and returns to Camera to reshoot it — the new capture reinserts at the same position. */
    fun onRetakeActivePressed() {
        if (_exportingOriginal.value || _captureBusy.value) return
        val idx = _activeReviewIndex.value
        val page = _pendingPages.value.getOrNull(idx) ?: return
        pendingRetakeSlotIndex = idx
        returnToReviewAfterCapture = true
        lateStillQuadGuard.clearPage(page.id)
        _pendingPages.update { list -> list.filterNot { it.id == page.id } }
        forgetLastCapture()
        viewModelScope.launch(Dispatchers.IO) { page.file.delete() }
        _screenState.value = CaptureScreenState.Camera
    }

    /** Re-runs quad detection against the active page's still-unmodified raw file — a way back after manual handles have been moved around. */
    fun onRedetectActivePressed() {
        val page = _pendingPages.value.getOrNull(_activeReviewIndex.value) ?: return
        viewModelScope.launch {
            val unrotatedW = if (page.rotationDegrees % 180 == 0) page.width else page.height
            val unrotatedH = if (page.rotationDegrees % 180 == 0) page.height else page.width
            val rawQuad = withContext(Dispatchers.IO) { cameraController.redetectQuadOnStill(page.file, unrotatedW) } ?: return@launch
            val quad = rotateQuadCw(rawQuad, unrotatedW, unrotatedH, page.rotationDegrees)
            lateStillQuadGuard.markManuallyEdited(page.id)
            _pendingPages.update { list ->
                val i = list.indexOfFirst { it.id == page.id }
                if (i < 0) return@update list
                val current = list[i]
                val bounded = constrainCropQuad(current.quad, quad, current.width, current.height)
                list.toMutableList().apply { this[i] = current.copy(quad = bounded) }
            }
        }
    }

    /** "Select all" — snaps the active page's crop to the full raw image bounds, disregarding detected page edges. */
    fun onSelectAllActivePressed() {
        val page = _pendingPages.value.getOrNull(_activeReviewIndex.value) ?: return
        updateActiveQuad(Quad.fullFrame(page.width, page.height))
    }

    /** Rotates the active page 90° clockwise in memory and remaps its quad into the new orientation. */
    fun onRotateActivePressed() = rotateActiveBy(90)

    /** Rotates the active page 90° counter-clockwise in memory and remaps its quad into the new orientation. */
    fun onRotateLeftActivePressed() = rotateActiveBy(-90)

    private fun rotateActiveBy(degrees: Int) {
        if (_exportingOriginal.value) return
        val idx = _activeReviewIndex.value
        _pendingPages.update { list ->
            val page = list.getOrNull(idx) ?: return@update list
            val step = if (degrees < 0) 270 else 90
            val nextRotation = (page.rotationDegrees + step) % 360
            val nextQuad = if (degrees < 0) rotateQuad90Ccw(page.quad, page.width) else rotateQuad90Cw(page.quad, page.height)
            list.toMutableList().apply {
                this[idx] = page.copy(
                    width = page.height,
                    height = page.width,
                    quad = nextQuad,
                    rotationDegrees = nextRotation,
                )
            }
        }
    }

    /** The screen's single Save action — commits every reviewed page at once (mints the session's Document on first use), then exits. */
    fun onSaveAllPressed() {
        if (saveInFlight || _exportingOriginal.value || _captureBusy.value) return
        val pages = _pendingPages.value
        if (pages.isEmpty()) return
        saveInFlight = true
        val enhanceMode = _defaultEnhanceMode.value
        saveHandoffPages = pages
        lateStillQuadGuard.clearAll()
        _pendingPages.value = emptyList()
        _screenState.value = CaptureScreenState.Camera
        val exit = reviewExit
        reviewExit = null
        viewModelScope.launch {
            val unqueuedMaskFiles = mutableListOf<File>()
            try {
                val docId = currentDocumentId ?: withContext(Dispatchers.IO) {
                    scanLibraryRepository.createDocument(parentId = targetFolderId, name = defaultSessionName()).id
                }.also { currentDocumentId = it }
                pageQueue.registerPendingBatch(docId, pages.map { it.id })
                for (page in pages) {
                    var deleteAfterHandoff: File? = null
                    if (page.cropMode == CropMode.MASK) {
                        val masked = withContext(Dispatchers.IO) {
                            val decoded = StagedImageIO.decodeStagedFull(page.file) ?: error("Could not decode capture")
                            val source = rotateBitmapByDegrees(decoded, page.rotationDegrees)
                            if (source !== decoded) decoded.recycle()
                            try {
                                val out = cameraController.cropVisibleMask(page.file, source, page.quad, page.rotationDegrees)
                                try {
                                    val target = File.createTempFile("rediscan_mask_", ".rgba", page.file.parentFile).also { unqueuedMaskFiles.add(it) }
                                    try { StagedImageIO.writeStagedRgba(out, target) }
                                    catch (e: Exception) { target.delete(); throw e }
                                } finally { out.recycle() }
                            } finally { source.recycle() }
                        }
                        try {
                            val (mw, mh) = StagedImageIO.readStagedDimensions(masked) ?: error("Could not read mask dimensions")
                            pageQueue.enqueue(PageJob(page.id, masked, Quad.fullFrame(mw, mh), enhanceMode, docId))
                            unqueuedMaskFiles.remove(masked)
                        } catch (e: Exception) { masked.delete(); throw e }
                        deleteAfterHandoff = page.file
                    } else pageQueue.enqueue(PageJob(page.id, page.file, page.quad, enhanceMode, docId, rotationDegrees = page.rotationDegrees))
                    // No suspension between enqueue and this ownership transfer.
                    saveHandoffPages = saveHandoffPages.drop(1)
                    deleteAfterHandoff?.let { withContext(NonCancellable + Dispatchers.IO) { it.delete() } }
                }
                if (exit != null) {
                    exit.invoke()
                } else if (captureSettingsPrefs.getReviewAfterEachScan()) {
                    _events.emit(CaptureEvent.Saved(docId))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val remaining = saveHandoffPages
                saveHandoffPages = emptyList()
                if (remaining.isNotEmpty()) {
                    _pendingPages.update { remaining + it }
                    _activeReviewIndex.value = 0
                    _screenState.value = CaptureScreenState.Review
                    reviewExit = exit
                }
                _cameraMessage.value = e.message ?: "Could not save captures"
                _events.emit(CaptureEvent.Error(e.message ?: "Could not save captures"))
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { unqueuedMaskFiles.forEach { it.delete() } }
                cameraController.discardSessionFiles(saveHandoffPages.map { it.file })
                saveHandoffPages = emptyList()
                saveInFlight = false
            }
        }
    }

    private fun defaultSessionName(): String =
        "Scan " + LocalDate.now().format(DateTimeFormatter.ofPattern("MMM d"))

    /** Deleting/retaking a page means its content no longer counts as "already captured." */
    private fun forgetLastCapture() {
        lastCapturedPageBitmap?.recycle()
        lastCapturedPageBitmap = null
        _sameAsLastCapture.value = false
    }

    /** ORB feature match between [prev] and [current] (both perspective-rectified page bitmaps — see [CameraController.computeWarpedPageBitmap]), robust to the registration slop that comes from independently re-detecting the page's quad on each shot (unlike pixel-level comparison, which several earlier attempts tried and which kept false-triggering on ordinary camera pan/nudge). */
    private fun isSamePageOrb(prev: Bitmap?, current: Bitmap): Boolean {
        if (prev == null) return false
        val inliers = NativeImaging.computeOrbInlierCount(prev, current)
        return inliers >= ORB_MIN_INLIERS
    }

    private companion object {
        const val GYRO_STEADY_THRESHOLD_RAD_S = 0.15f
        const val AUTO_CAPTURE_COOLDOWN_MS = 2000L // minimum gap between any two auto-fires
        const val ORB_MIN_INLIERS = 15 // RANSAC-agreeing ORB matches above which two page images count as the same page
    }
}

private const val KEY_PENDING_PAGES = "capture_pending_pages"
private const val KEY_ACTIVE_REVIEW_INDEX = "capture_active_review_index"
private const val KEY_IN_REVIEW = "capture_in_review"

private fun encodePendingPages(pages: List<PendingPage>): ArrayList<String> =
    ArrayList(pages.map { p ->
        val q = p.quad.toFloatArray().joinToString(",")
        listOf(
            p.id,
            p.file.absolutePath,
            p.width.toString(),
            p.height.toString(),
            q,
            p.cropMode.name,
            p.rotationDegrees.toString(),
        ).joinToString("\t")
    })

private fun restorePendingPages(savedStateHandle: SavedStateHandle): List<PendingPage> {
    val encoded = savedStateHandle.get<ArrayList<String>>(KEY_PENDING_PAGES) ?: return emptyList()
    return encoded.mapNotNull { row ->
        val parts = row.split('\t')
        if (parts.size != 7) return@mapNotNull null
        val file = File(parts[1])
        if (!file.isFile) return@mapNotNull null
        val w = parts[2].toIntOrNull() ?: return@mapNotNull null
        val h = parts[3].toIntOrNull() ?: return@mapNotNull null
        val qFloats = parts[4].split(',').mapNotNull { it.toFloatOrNull() }
        if (qFloats.size != 8) return@mapNotNull null
        val cropMode = CropMode.entries.firstOrNull { it.name == parts[5] } ?: CropMode.FOUR_POINT
        val rot = parts[6].toIntOrNull() ?: 0
        PendingPage(
            id = parts[0],
            file = file,
            width = w,
            height = h,
            quad = Quad(
                android.graphics.PointF(qFloats[0], qFloats[1]),
                android.graphics.PointF(qFloats[2], qFloats[3]),
                android.graphics.PointF(qFloats[4], qFloats[5]),
                android.graphics.PointF(qFloats[6], qFloats[7]),
            ),
            cropMode = cropMode,
            rotationDegrees = rot,
        )
    }
}
