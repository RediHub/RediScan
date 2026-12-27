package com.redisense.rediscan.feature.capture

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.camera2.*
import android.media.Image
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import com.redisense.rediscan.core.imaging.NativeImaging
import com.redisense.rediscan.core.imaging.Quad
import com.redisense.rediscan.core.data.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/** A live detection in unrotated sensor pixels; rotation maps it into the preview. */
data class DetectedFrameQuad(
    val quad: Quad,
    val analysisWidth: Int,
    val analysisHeight: Int,
    val rotationDegrees: Int,
    val stable: Boolean,
    val sharp: Boolean,
    val analyzedAtElapsedMs: Long,
    val anchorQuat: FloatArray? = null,
)
data class AfAeState(val isAfLocked: Boolean = false, val isAeConverged: Boolean = false)
/** ON is continuous torch; CAPTURE runs Auto flash precapture metering. */
enum class FlashMode { OFF, ON, CAPTURE }

/** One lifecycle-owned Camera2 session shares its metering stream with preview and analysis. */
@Singleton
class CameraController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cornerModel: CornerModel,
    private val stillDocumentDetector: StillDocumentDetector,
    private val capturePipelinePrefs: CapturePipelinePrefs,
    private val pageProcessingTracker: PageProcessingTracker,
    private val gyroMonitor: GyroMonitor,
) : CameraCompatibilityService {
    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val hardwareMutex = Mutex()
    private val photoMutex = Mutex()
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val liveAnalysisLock = Any()
    private var detectContextSession: LiveAnalysisSession? = null
    private var lastAnalysisStartedAtMs: Long? = null
    private val liveQuadSmoother = LiveQuadSmoother()
    @Volatile private var liveAnalysisPaused = false
    private val stillDetectionsInFlight = AtomicInteger(0)
    private val extensionsProbeInFlight = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var latestCompatBaseSummary: String? = null
    @Volatile private var liveAnalysisSession: LiveAnalysisSession? = null
    @Volatile private var latestSceneAutoEv: Double? = null
    private class LiveAnalysisSession(val owner: LifecycleOwner) {
        val scheduler = LiveAnalysisScheduler()
        val inFlight = AtomicBoolean(false)
        // Accessed exclusively on the session's camera callback thread.
        var previewBitmap: Bitmap? = null
        // Reused only while the single analysis job owns it; never shared with rendering.
        var modelBitmap: Bitmap? = null
        val modelPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        @Volatile var firstPreviewLogged = false
    }
    private data class MainCamera(val logicalId: String, val characteristics: CameraCharacteristics)
    private data class CachedCameraMeta(val widePhysicalId: String?, val inventory: CameraResolutionInventory)
    private val cameraMetaCache = ConcurrentHashMap<String, CachedCameraMeta>()
    private val prewarmLock = Any()
    private var prewarmSession: PersistentCameraSession? = null
    private var prewarmCameraId: String? = null
    private var prewarmGeneration = 0L
    private var prewarmJob: Job? = null
    private var prewarmTimeoutJob: Job? = null
    private var secondaryYuvProbeJob: Job? = null
    @Volatile private var firstPreviewSignal: CompletableDeferred<Unit>? = null
    private class PreviewBinding(val owner: LifecycleOwner, val view: Camera2PreviewView,
        var requestedResolution: CaptureResolution?) {
        var analysis = LiveAnalysisSession(owner)
        var observer: LifecycleEventObserver? = null
        var transition: Job? = null
    }
    @Volatile private var previewBinding: PreviewBinding? = null
    @Volatile private var previewPaused = false
    @Volatile private var activeSession: PersistentCameraSession? = null
    private var activeCaptureJob: Job? = null
    private var mainCamera: MainCamera? = null
    private var wideCapturePhysicalId: String? = null
    private var normalResolution: CaptureResolution? = null
    private var flashMode = FlashMode.OFF
    private data class FramePerformance(val captureMs: Long, val captureAtMs: Long,
        val mergeMs: Long?, val mergeAtMs: Long?)
    // Resolution-specific samples expire, so a slow 50MP shot cannot restrict 12MP
    // or permanently prevent another multi-frame attempt after transient pressure.
    private val framePerformance = mutableMapOf<String, FramePerformance>()
    private var pixelCapabilities = CapturePixelCapabilities()
    private var activeFormat = CapturePixelFormat.JPEG
    private val yuvCompatibilityChecker = YuvCompatibilityChecker(context)
    private var compatibilityCacheRoutes = emptyList<YuvCaptureRoute>()
    private var supportedYuvRoutes = emptyList<YuvCaptureRoute>()
    private var yuvOnlyActive = false
    private val _compatibilityTestState = MutableStateFlow(CameraCompatibilityTestState())
    override val compatibilityTestState = _compatibilityTestState.asStateFlow()
    private val _captureReady = MutableStateFlow(false)
    val captureReady = _captureReady.asStateFlow()
    private val _yuvCaptureActive = MutableStateFlow(false)
    val yuvCaptureActive: StateFlow<Boolean> = _yuvCaptureActive.asStateFlow()
    val yuvOnlyEnabled: StateFlow<Boolean> = if (BuildConfig.EXPERIMENTAL_PIXEL_CAPTURE)
        capturePipelinePrefs.jpegFreeEnabled else MutableStateFlow(false).asStateFlow()
    private val _sessionProblem = MutableStateFlow<String?>(null)
    val sessionProblem = _sessionProblem.asStateFlow()
    var compatibilityMessage: String? = null
        private set
    private val _detectedQuad = MutableStateFlow<DetectedFrameQuad?>(null)
    val detectedQuad = _detectedQuad.asStateFlow()
    private val _afAeState = MutableStateFlow(AfAeState())
    val afAeState = _afAeState.asStateFlow()
    private val _captureResolutions = MutableStateFlow<List<CaptureResolution>>(emptyList())
    val captureResolutions = _captureResolutions.asStateFlow()
    private val _captureResolution = MutableStateFlow<CaptureResolution?>(null)
    val captureResolution = _captureResolution.asStateFlow()
    private val _unavailableResolutions = MutableStateFlow<Map<CaptureResolution, String>>(emptyMap())
    val unavailableResolutions = _unavailableResolutions.asStateFlow()
    val hasFlashUnit: Boolean get() = mainCamera?.characteristics?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    val isBound: Boolean get() = activeSession?.isReady == true && _captureReady.value

    /** Read-only idle check for silent self-updates: true while any camera session, binding, capture, or still detection is active. */
    fun isActiveForUpdate(): Boolean =
        previewBinding != null ||
            activeSession != null ||
            activeCaptureJob?.isActive == true ||
            stillDetectionsInFlight.get() > 0

    private fun estimateAutoFlashEvFromYPlane(
        yPlane: android.media.Image.Plane,
        width: Int,
        height: Int,
    ): Double? {
        if (width < 16 || height < 16) return null
        val buf = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride
        val cap = buf.capacity()
        val samples = IntArray(256)
        var count = 0
        for (gy in 0 until 16) {
            val y = ((gy + 0.5) * height / 16.0).toInt().coerceIn(0, height - 1)
            val rowOff = y * rowStride
            for (gx in 0 until 16) {
                val x = ((gx + 0.5) * width / 16.0).toInt().coerceIn(0, width - 1)
                val idx = rowOff + x * pixelStride
                if (idx in 0 until cap) {
                    samples[count++] = buf.get(idx).toInt() and 0xFF
                }
            }
        }
        if (count < 32) return null
        samples.sort(0, count)
        val p90 = samples[((count - 1) * 0.90).toInt()]
        val threshold = (p90 * 0.78f).toInt().coerceAtLeast(100)
        var bright = 0
        for (i in 0 until count) {
            if (samples[i] >= threshold) bright++
        }
        return computeAutoFlashTargetEv(bright.toFloat() / count.toFloat(), p90)
    }

    private fun resetLiveDetectContext() {
        detectContextSession = null
        lastAnalysisStartedAtMs = null
        liveQuadSmoother.reset()
    }

    private fun canExperiment(mode: CaptureResolution): Boolean = mode.canAttemptSamsungStream(
        BuildConfig.EXPERIMENTAL_SAMSUNG_STREAMS && Build.MANUFACTURER.equals("samsung", true),
        Build.VERSION.SDK_INT, mainCamera != null)

    private fun selectMainCamera(): MainCamera {
        val cameras = cameraManager.cameraIdList.map { MainCamera(it, cameraManager.getCameraCharacteristics(it)) }
            .filter { it.characteristics.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
        return cameras.firstOrNull { Build.VERSION.SDK_INT >= 28 &&
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in
                (it.characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()) }
            ?: cameras.firstOrNull() ?: error("No public rear camera is available")
    }

    private fun getOrLoadCameraMeta(main: MainCamera, isPublic: Boolean = true): CachedCameraMeta {
        val key = "${main.logicalId}:$isPublic"
        cameraMetaCache[key]?.let {
            wideCapturePhysicalId = it.widePhysicalId
            return it
        }
        val wideId = mainWidePhysicalCameraId(cameraManager, main.characteristics)
        val inventory = cameraResolutionInventory(main.characteristics, isPublic, wideId)
        val meta = CachedCameraMeta(wideId, inventory)
        cameraMetaCache[key] = meta
        wideCapturePhysicalId = wideId
        return meta
    }

    /** Pre-warms immutable Camera2 metadata and compatibility prefs off the main thread. */
    suspend fun prewarmMetadata() {
        withContext(Dispatchers.IO) {
            runCatching {
                yuvCompatibilityChecker.warmPrefs()
                val main = mainCamera ?: selectMainCamera().also { mainCamera = it }
                getOrLoadCameraMeta(main, isPublic = true)
            }
        }
    }

    /**
     * Speculatively opens the rear CameraDevice when the user taps Scan / Continue scanning,
     * with a 3-second auto-close timeout if navigation is cancelled or [bind] never adopts it.
     */
    fun prewarmOpen() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        synchronized(prewarmLock) {
            if (previewBinding != null || activeSession != null || prewarmSession != null || prewarmJob?.isActive == true) return
            val gen = ++prewarmGeneration
            prewarmJob = scope.launch {
                var opened: PersistentCameraSession? = null
                try {
                    val main = mainCamera ?: withContext(Dispatchers.IO) { selectMainCamera() }.also { mainCamera = it }
                    withContext(Dispatchers.IO) { getOrLoadCameraMeta(main, isPublic = true) }
                    val aborted = synchronized(prewarmLock) { activeSession != null || prewarmGeneration != gen }
                    if (aborted) return@launch
                    opened = PersistentCameraSession.open(
                        cameraManager,
                        main.logicalId,
                        onFrame = { false },
                        onResult = {},
                        onProblem = {},
                        onEvent = capturePipelinePrefs::recordCameraEvent,
                    )
                    val shouldKeep = synchronized(prewarmLock) {
                        if (activeSession == null && prewarmGeneration == gen) {
                            prewarmSession = opened
                            prewarmCameraId = main.logicalId
                            prewarmTimeoutJob?.cancel()
                            prewarmTimeoutJob = scope.launch {
                                delay(PREWARM_AUTO_CLOSE_MS)
                                val stale = synchronized(prewarmLock) {
                                    if (prewarmSession === opened && prewarmGeneration == gen) {
                                        prewarmSession = null
                                        prewarmCameraId = null
                                        opened
                                    } else null
                                }
                                if (stale != null) {
                                    withContext(NonCancellable + Dispatchers.IO) {
                                        runCatching { stale.closeAndAwait() }
                                            .onFailure { Log.w(TAG, "Prewarm timeout close failed: ${it.message}") }
                                    }
                                }
                            }
                            true
                        } else {
                            false
                        }
                    }
                    if (!shouldKeep) {
                        withContext(NonCancellable + Dispatchers.IO) {
                            runCatching { opened.closeAndAwait() }
                                .onFailure { Log.w(TAG, "Discarded prewarm close failed: ${it.message}") }
                        }
                    }
                } catch (_: CancellationException) {
                    if (opened != null) {
                        val isStored = synchronized(prewarmLock) { prewarmSession === opened }
                        if (!isStored) withContext(NonCancellable + Dispatchers.IO) {
                            runCatching { opened.closeAndAwait() }
                                .onFailure { Log.w(TAG, "Canceled prewarm close failed: ${it.message}") }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Camera prewarm open skipped: ${e.message}")
                    if (opened != null) {
                        val isStored = synchronized(prewarmLock) { prewarmSession === opened }
                        if (!isStored) withContext(NonCancellable + Dispatchers.IO) {
                            runCatching { opened.closeAndAwait() }
                                .onFailure { Log.w(TAG, "Failed prewarm close failed: ${it.message}") }
                        }
                    }
                } finally {
                    val thisJob = currentCoroutineContext()[Job]
                    synchronized(prewarmLock) {
                        if (prewarmJob === thisJob) prewarmJob = null
                    }
                }
            }
        }
    }

    private suspend fun adoptPrewarmedSession(cameraId: String): PersistentCameraSession? {
        val inFlight = synchronized(prewarmLock) {
            prewarmTimeoutJob?.cancel()
            prewarmTimeoutJob = null
            prewarmJob?.takeIf { it.isActive }
        }
        if (inFlight != null) {
            withTimeoutOrNull(6_000L) { inFlight.join() }
        }
        val (adopted, matches) = synchronized(prewarmLock) {
            prewarmTimeoutJob?.cancel()
            prewarmTimeoutJob = null
            val s = prewarmSession
            val id = prewarmCameraId
            prewarmSession = null
            prewarmCameraId = null
            s to (s != null && id == cameraId)
        }
        if (adopted == null) return null
        if (!matches) {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { adopted.closeAndAwait() }
                    .onFailure { Log.w(TAG, "Mismatched prewarm close failed: ${it.message}") }
            }
            return null
        }
        return adopted
    }

    /** Close promptly on disposal/background; a new device waits for actual onClosed. */
    private fun stopBinding(binding: PreviewBinding) {
        binding.transition?.cancel()
        secondaryYuvProbeJob?.cancel()
        secondaryYuvProbeJob = null
        activeCaptureJob?.cancel()
        _captureReady.value = false
        cornerModel.setLiveCameraActive(false)
        synchronized(liveAnalysisLock) { liveAnalysisSession = null; _detectedQuad.value = null }
        _afAeState.value = AfAeState()
        val stalePrewarm = synchronized(prewarmLock) {
            prewarmGeneration++
            prewarmTimeoutJob?.cancel()
            prewarmTimeoutJob = null
            val s = prewarmSession
            prewarmSession = null
            prewarmCameraId = null
            s
        }
        if (stalePrewarm != null) {
            stalePrewarm.close()
            scope.launch(Dispatchers.IO) {
                runCatching { stalePrewarm.closeAndAwait() }
                    .onFailure { Log.w(TAG, "Stale prewarm close failed: ${it.message}") }
            }
        }
        val closing = activeSession
        closing?.close()
        scope.launch {
            hardwareMutex.withLock {
                if (activeSession === closing) closeActiveSession()
            }
        }
    }

    fun releasePreview(view: Camera2PreviewView) {
        val binding = previewBinding?.takeIf { it.view === view } ?: return
        binding.observer?.let { binding.owner.lifecycle.removeObserver(it) }
        previewBinding = null
        stopBinding(binding)
        view.releaseGlRenderer()
        analysisExecutor.execute {
            if (detectContextSession === binding.analysis) resetLiveDetectContext()
        }
    }

    private suspend fun closeActiveSession() {
        _captureReady.value = false
        val old = activeSession ?: return
        // Leave the identity installed until onClosed: even a canceled bind must not race a new open.
        withContext(NonCancellable + Dispatchers.IO) {
            old.closeAndAwait()
        }
        if (activeSession === old) activeSession = null
    }

    private fun reportCompatibilityWithExtensions(baseSummary: String?, cameraId: String) {
        if (baseSummary != null) latestCompatBaseSummary = baseSummary
        val cached = CameraIspQuality.cachedExtensionsSummary(cameraId)
        val initial = listOfNotNull(baseSummary, cached).joinToString(" ")
        if (initial.isNotEmpty()) capturePipelinePrefs.reportCameraCompatibility(initial)
        if (cached != null || Build.VERSION.SDK_INT < 31) return
        if (!extensionsProbeInFlight.add(cameraId)) return
        scope.launch(Dispatchers.IO) {
            try {
                val ext = CameraIspQuality.probeAndDescribeExtensions(cameraManager, cameraId)
                if (ext != null) {
                    val base = latestCompatBaseSummary
                    val updated = listOfNotNull(base, ext).joinToString(" ")
                    capturePipelinePrefs.reportCameraCompatibility(updated)
                }
            } finally {
                extensionsProbeInFlight.remove(cameraId)
            }
        }
    }

    fun markResolutionUnavailable(resolution: CaptureResolution) {
        if (_captureResolution.value == resolution) _captureReady.value = false
    }

    suspend fun bind(lifecycleOwner: LifecycleOwner, previewView: Camera2PreviewView,
        requestedResolution: CaptureResolution? = null,
        initialFlashMode: FlashMode? = null) {
        if (initialFlashMode != null) flashMode = initialFlashMode
        previewBinding?.let { existing ->
            if (existing.view === previewView) {
                existing.observer?.let { existing.owner.lifecycle.removeObserver(it) }
                previewBinding = null
                stopBinding(existing)
                analysisExecutor.execute {
                    if (detectContextSession === existing.analysis) resetLiveDetectContext()
                }
            } else {
                releasePreview(existing.view)
            }
        }
        val binding = PreviewBinding(lifecycleOwner, previewView, requestedResolution)
        previewBinding = binding
        var suppressInitialReplay = true
        binding.observer = LifecycleEventObserver { _, event ->
            if (previewBinding !== binding) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> stopBinding(binding)
                Lifecycle.Event.ON_START -> {
                    if (suppressInitialReplay) return@LifecycleEventObserver
                    binding.transition?.cancel()
                    binding.transition = scope.launch {
                        try { startBinding(binding) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            if (previewBinding === binding) {
                                compatibilityMessage = e.message ?: "Couldn't reopen camera"
                                _sessionProblem.value = compatibilityMessage
                                capturePipelinePrefs.reportCameraCompatibility(compatibilityMessage!!)
                            }
                        }
                    }
                }
                else -> Unit
            }
        }
        // Adding an observer replays ON_START. Initial bind owns that first open and error result.
        lifecycleOwner.lifecycle.addObserver(binding.observer!!)
        suppressInitialReplay = false
        binding.transition?.cancelAndJoin()
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) coroutineScope {
            val startup = async { startBinding(binding) }
            binding.transition = startup
            try { startup.await() } finally { if (binding.transition === startup) binding.transition = null }
        }
    }

    private suspend fun startBinding(binding: PreviewBinding) = hardwareMutex.withLock {
        if (previewBinding !== binding || !binding.owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@withLock
        capturePipelinePrefs.recordCameraEvent("openRequested", "surfaceReady=${binding.view.isSurfaceReady}")
        binding.view.onSurfaceReadyChanged = { ready, w, h ->
            capturePipelinePrefs.recordCameraEvent("surfaceReady", "ready=$ready ${w}x$h")
        }
        if (binding.view.isSurfaceReady) {
            capturePipelinePrefs.recordCameraEvent("surfaceReady", "ready=true ${binding.view.width}x${binding.view.height}")
        }
        closeActiveSession()
        secondaryYuvProbeJob?.cancel()
        secondaryYuvProbeJob = null
        val currentPreviewSignal = CompletableDeferred<Unit>()
        firstPreviewSignal = currentPreviewSignal
        synchronized(liveAnalysisLock) { liveAnalysisSession = null; _detectedQuad.value = null }
        _afAeState.value = AfAeState()
        compatibilityMessage = null
        _sessionProblem.value = null
        val main = mainCamera ?: withContext(Dispatchers.IO) { selectMainCamera() }.also { mainCamera = it }
        val inventory = withContext(Dispatchers.IO) {
            getOrLoadCameraMeta(main, isPublic = true).inventory
        }
        pixelCapabilities = inventory.pixels
        compatibilityCacheRoutes = inventory.testRoutes
        yuvOnlyActive = yuvOnlyEnabled.value && Build.VERSION.SDK_INT >= 33
        if (yuvOnlyEnabled.value && Build.VERSION.SDK_INT < 33) {
            capturePipelinePrefs.reportCameraCompatibility(
                "Uncompressed capture requires Android 13+; using JPEG capture.",
            )
        }
        binding.analysis = LiveAnalysisSession(binding.owner)
        liveAnalysisSession = binding.analysis
        cornerModel.setLiveCameraActive(true)
        var configured = false
        fun populateJpegModes(notice: String? = null) {
            val publicModes = inventory.jpegSizes.filter {
                abs(it.width.toDouble() / it.height - 4.0 / 3.0) < 0.02
            }.ifEmpty { inventory.jpegSizes }.sortedByDescending { it.pixelCount }
            normalResolution = publicModes.firstOrNull { it.pixelCount <= 13_000_000 } ?: publicModes.lastOrNull()
            val modes = (publicModes.filter { it.pixelCount >= 8_000_000L || it == publicModes.firstOrNull() }
                .distinctBy { it.label } + inventory.vendorJpegModes.filter { canExperiment(it) }).distinct()
            _captureResolutions.value = modes.filterNot { it in _unavailableResolutions.value }
            _captureResolution.value = chooseYuvResolution(_captureResolutions.value,
                binding.requestedResolution ?: normalResolution)
            val cachedExt = CameraIspQuality.cachedExtensionsSummary(main.logicalId)
            val baseSummary = notice ?: if (cachedExt != null) "JPEG capture active." else null
            reportCompatibilityWithExtensions(baseSummary, main.logicalId)
        }
        try {
            val advertisedPreview = main.characteristics
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
                .map { CapturePreviewSize(it.width, it.height) }
            val predictedPicSize = if (!yuvOnlyActive) {
                val publicModes = inventory.jpegSizes.filter {
                    abs(it.width.toDouble() / it.height - 4.0 / 3.0) < 0.02
                }.ifEmpty { inventory.jpegSizes }.sortedByDescending { it.pixelCount }
                val fallbackNormal = publicModes.firstOrNull { it.pixelCount <= 13_000_000 } ?: publicModes.lastOrNull()
                val modes = (publicModes.filter { it.pixelCount >= 8_000_000L || it == publicModes.firstOrNull() }
                    .distinctBy { it.label } + inventory.vendorJpegModes.filter { canExperiment(it) }).distinct()
                    .filterNot { it in _unavailableResolutions.value }
                chooseYuvResolution(modes, binding.requestedResolution ?: fallbackNormal)
            } else {
                null
            }
            val predictedPreviewSize = predictedPicSize?.let {
                capturePreviewCandidates(advertisedPreview, it.width, it.height).firstOrNull()
            }
            openSession(
                binding,
                main,
                initialPreviewSize = predictedPreviewSize,
                initialPictureSize = predictedPicSize,
                initialImageFormat = if (predictedPicSize != null && !yuvOnlyActive) ImageFormat.JPEG else null,
            )
            var pendingSecondaryRoutes: List<YuvCaptureRoute> = emptyList()
            if (yuvOnlyActive) {
                var queryUnsupported = false
                try {
                    pendingSecondaryRoutes = refreshYuvCompatibility(main, binding.requestedResolution)
                } catch (_: UnsupportedOperationException) {
                    queryUnsupported = true
                }
                if (queryUnsupported || (_captureResolution.value == null &&
                        compatibilityMessage == "This camera cannot check uncompressed capture support.")) {
                    val publicYuvRoutes = compatibilityCacheRoutes.filter {
                        it.format == CapturePixelFormat.YUV && !it.resolution.vendorOnly
                    }
                    supportedYuvRoutes = publicYuvRoutes
                    val choices = yuvResolutionChoices(publicYuvRoutes).filterNot { it in _unavailableResolutions.value }
                    _captureResolutions.value = choices
                    _captureResolution.value = chooseYuvResolution(choices, binding.requestedResolution)
                    compatibilityMessage = null
                    if (choices.isNotEmpty()) {
                        capturePipelinePrefs.reportCameraCompatibility(
                            "Legacy HAL: trying public YUV capture without session pre-check.",
                        )
                    }
                }
                if (_captureResolution.value == null) {
                    yuvOnlyActive = false
                    compatibilityMessage = null
                    populateJpegModes("Uncompressed YUV unavailable on this camera; using JPEG capture.")
                }
            } else {
                populateJpegModes()
            }
            var attempted = false
            suspend fun tryConfigure(
                selected: CaptureResolution,
                formats: List<CapturePixelFormat>,
            ): Pair<Boolean, Exception?> {
                val previews = capturePreviewCandidates(advertisedPreview, selected.width, selected.height)
                var failure: Exception? = null
                var fullHdRejected = false
                for (format in formats) {
                    for (preview in previews) {
                        currentCoroutineContext().ensureActive()
                        if (attempted) { closeActiveSession(); openSession(binding, main) }
                        attempted = true
                        try {
                            checkNotNull(activeSession).configure(selected, format,
                                wideLensForResolution(selected, wideCapturePhysicalId), flashMode,
                                jpegVendor = !yuvOnlyActive && selected.vendorOnly && canExperiment(selected),
                                previewSize = preview)
                            if (previewPaused) checkNotNull(activeSession).setPreviewPaused(true)
                            activeFormat = format
                            compatibilityMessage = null
                            _sessionProblem.value = null
                            val fallback = when {
                                !preview.fullHd && fullHdRejected -> "; camera rejected the HD capture layout"
                                !preview.fullHd && previews.none { it.fullHd } && minOf(preview.width, preview.height) < 1080 -> "; HD YUV preview not advertised"
                                else -> ""
                            }
                            val previewNotice = "${preview.width}×${preview.height} YUV; native camera output$fallback"
                            capturePipelinePrefs.reportPreview(previewNotice)
                            Log.i("RediScanCamera2", "Live preview: $previewNotice")
                            return true to null
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            if (preview.fullHd) fullHdRejected = true
                            failure = e
                        }
                    }
                }
                return false to failure
            }

            var selected = _captureResolution.value ?: error(compatibilityMessage ?: "No compatible capture resolution found")
            val yuvFormats = if (yuvOnlyActive) supportedYuvRoutes.filter {
                it.resolution.width == selected.width && it.resolution.height == selected.height
            }.map { it.format }.distinct() else listOf(CapturePixelFormat.JPEG)
            var (ok, failure) = tryConfigure(selected, yuvFormats)
            if (!ok && yuvOnlyActive) {
                capturePipelinePrefs.recordCameraEvent("fallback", "YUV configure failed -> JPEG")
                yuvOnlyActive = false
                compatibilityMessage = null
                populateJpegModes("YUV stream configuration failed; using JPEG capture.")
                selected = _captureResolution.value ?: error("No compatible capture resolution found")
                val fallbackResult = tryConfigure(selected, listOf(CapturePixelFormat.JPEG))
                ok = fallbackResult.first
                failure = fallbackResult.second
            }
            if (!ok) {
                // Clean 1-time retry on transient HAL configure failure (e.g. Exynos session teardown race).
                capturePipelinePrefs.recordCameraEvent("retryConfigure", "reopening after transient failure")
                delay(150L)
                val retryResult = tryConfigure(selected, if (yuvOnlyActive) yuvFormats else listOf(CapturePixelFormat.JPEG))
                ok = retryResult.first
                failure = retryResult.second
            }
            configured = ok
            if (!configured) throw failure ?: IllegalStateException("No compatible stream configured")
            _yuvCaptureActive.value = yuvOnlyActive && activeFormat.isYuv
            currentCoroutineContext().ensureActive()
            check(previewBinding === binding && binding.owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                "Capture screen closed during camera setup"
            }
            binding.requestedResolution = selected
            _captureReady.value = true
            val sessionForProbe = activeSession
            if (yuvOnlyActive && pendingSecondaryRoutes.isNotEmpty() && sessionForProbe != null) {
                secondaryYuvProbeJob = scope.launch(Dispatchers.IO) {
                    withTimeoutOrNull(4_000L) { currentPreviewSignal.await() }
                    if (previewBinding !== binding || activeSession !== sessionForProbe) return@launch
                    val extra = runCatching {
                        yuvCompatibilityChecker.check(
                            main.logicalId,
                            pendingSecondaryRoutes,
                            compatibilityCacheRoutes,
                        ) { sessionForProbe.device }
                    }.getOrNull() ?: return@launch
                    if (previewBinding !== binding || activeSession !== sessionForProbe) return@launch
                    val merged = (supportedYuvRoutes + extra.supported).distinct()
                    supportedYuvRoutes = merged
                    val choices = yuvResolutionChoices(merged).filterNot { it in _unavailableResolutions.value }
                    _captureResolutions.value = choices
                    val baseCompat = "Uncompressed capture available: " +
                        choices.joinToString { "${it.label} (${it.width}×${it.height})" } + "."
                    reportCompatibilityWithExtensions(baseCompat, main.logicalId)
                }
            }
        } finally {
            if (!configured || !binding.owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || previewBinding !== binding) {
                _yuvCaptureActive.value = false
                cornerModel.setLiveCameraActive(false)
                closeActiveSession()
                synchronized(liveAnalysisLock) { if (liveAnalysisSession === binding.analysis) liveAnalysisSession = null }
            }
        }
    }

    private suspend fun openSession(
        binding: PreviewBinding,
        main: MainCamera,
        initialPreviewSize: CapturePreviewSize? = null,
        initialPictureSize: CaptureResolution? = null,
        initialImageFormat: Int? = null,
    ) {
        // Capture this owner in callbacks so a closing session cannot borrow new buffers.
        val analysis = LiveAnalysisSession(binding.owner)
        binding.analysis = analysis
        liveAnalysisSession = analysis
        val frameCb: (PersistentCameraSession.MeteringFrame) -> Boolean = { frame ->
            previewAndAnalyze(frame, binding, analysis)
        }
        val resultCb: (TotalCaptureResult) -> Unit = { result ->
            if (previewBinding === binding && liveAnalysisSession === analysis && binding.owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                val af = result.get(CaptureResult.CONTROL_AF_STATE)
                val ae = result.get(CaptureResult.CONTROL_AE_STATE)
                _afAeState.value = AfAeState(
                    af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED || af == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED,
                    ae == CaptureResult.CONTROL_AE_STATE_CONVERGED || ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED || ae == CaptureResult.CONTROL_AE_STATE_LOCKED)
            }
        }
        val problemCb: (String) -> Unit = { message ->
            if (previewBinding === binding && liveAnalysisSession === analysis) {
                _captureReady.value = false
                compatibilityMessage = message
                _sessionProblem.value = message
                capturePipelinePrefs.reportCameraCompatibility(message)
            }
        }
        val adopted = adoptPrewarmedSession(main.logicalId)
        if (adopted != null) {
            adopted.frameHandler = frameCb
            adopted.resultHandler = resultCb
            adopted.problemHandler = problemCb
            activeSession = adopted
            capturePipelinePrefs.recordCameraEvent("adoptPrewarmed", "id=${main.logicalId}")
            return
        }
        activeSession = PersistentCameraSession.open(
            cameraManager,
            main.logicalId,
            onFrame = frameCb,
            onResult = resultCb,
            onProblem = problemCb,
            onEvent = capturePipelinePrefs::recordCameraEvent,
            initialPreviewSize = initialPreviewSize,
            initialPictureSize = initialPictureSize,
            initialImageFormat = initialImageFormat,
        )
    }

    private suspend fun refreshYuvCompatibility(main: MainCamera, requested: CaptureResolution?): List<YuvCaptureRoute> {
        val candidates = yuvCompatibilityCandidates(pixelCapabilities, wideCapturePhysicalId)
        if (!BuildConfig.EXPERIMENTAL_PIXEL_CAPTURE || Build.VERSION.SDK_INT < 33) {
            val result = YuvCompatibilityResult(
                emptyMap(),
                "Uncompressed capture requires Android 13 or later. Turn off YUV-only capture in Settings to use JPEG.",
            )
            supportedYuvRoutes = result.supported
            _captureResolutions.value = emptyList()
            _captureResolution.value = null
            compatibilityMessage = result.problem
            reportCompatibilityWithExtensions(result.problem, main.logicalId)
            return emptyList()
        }
        val cached = yuvCompatibilityChecker.cachedSnapshot(main.logicalId, compatibilityCacheRoutes)
        val uncached = candidates.filterNot { it in cached }
        val (primaryCandidates, deferredCandidates) = if (uncached.isEmpty()) {
            candidates to emptyList()
        } else {
            val targetRes = requested
                ?: candidates.map { it.resolution }.firstOrNull { it.label == "12M" }
                ?: candidates.firstOrNull()?.resolution
            val primary = candidates.filter { route ->
                route in cached || (targetRes != null && (
                    (route.resolution.width == targetRes.width && route.resolution.height == targetRes.height) ||
                        route.resolution.label == targetRes.label
                    ))
            }.ifEmpty { listOf(uncached.first()) }
            val deferred = candidates.filter { it !in primary && it !in cached }
            primary to deferred
        }
        val result = yuvCompatibilityChecker.check(
            main.logicalId,
            primaryCandidates,
            compatibilityCacheRoutes,
        ) { checkNotNull(activeSession).device }
        supportedYuvRoutes = result.supported
        val choices = yuvResolutionChoices(supportedYuvRoutes).filterNot { it in _unavailableResolutions.value }
        _captureResolutions.value = choices
        _captureResolution.value = chooseYuvResolution(choices, requested)
        compatibilityMessage = result.problem ?: if (choices.isEmpty())
            "No compatible uncompressed capture resolution found. Run the compatibility test in Settings or turn off YUV-only capture to use JPEG." else null
        val baseCompat = compatibilityMessage ?: ("Uncompressed capture available: " +
            choices.joinToString { "${it.label} (${it.width}×${it.height})" } + ".")
        reportCompatibilityWithExtensions(baseCompat, main.logicalId)
        return deferredCandidates
    }

    override suspend fun loadCompatibilityReport() {
        val report = yuvCompatibilityChecker.loadReport()
        if (!_compatibilityTestState.value.running && _compatibilityTestState.value.report == null)
            _compatibilityTestState.value = _compatibilityTestState.value.copy(report = report)
    }
    override suspend fun runCompatibilityTest() = hardwareMutex.withLock {
        val previousReport = _compatibilityTestState.value.report
        _compatibilityTestState.value = CameraCompatibilityTestState(running = true,
            progress = "Preparing camera…", report = previousReport)
        try {
            check(BuildConfig.EXPERIMENTAL_PIXEL_CAPTURE && Build.VERSION.SDK_INT >= 33) {
                "The YUV compatibility test requires Android 13 or later."
            }
            check(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                "Camera permission is needed to run the compatibility test."
            }
            check(previewBinding == null && activeCaptureJob == null) {
                "Close Capture before running the compatibility test."
            }
            closeActiveSession()
            val main = mainCamera ?: withContext(Dispatchers.IO) { selectMainCamera() }.also { mainCamera = it }
            val inventory = withContext(Dispatchers.IO) {
                getOrLoadCameraMeta(main, isPublic = main.logicalId in cameraManager.cameraIdList).inventory
            }
            val testRoutes = inventory.testRoutes.filter { isCompatibilityTestSize(it.resolution) }
            val queried = testRoutes.filter { it.format != CapturePixelFormat.SAMSUNG_YUV_PICTURE &&
                it.format != CapturePixelFormat.SAMSUNG_YUV_HIGHRES }
            val configured = testRoutes.filter { it !in queried }
            val total = queried.size + configured.size
            fun progress(index: Int, route: YuvCaptureRoute) {
                _compatibilityTestState.value = _compatibilityTestState.value.copy(
                    progress = "Checking $index/$total: ${route.resolution.label} (${route.resolution.width}×${route.resolution.height})…")
            }
            val result = withContext(Dispatchers.IO) {
                val publicResults = if (queried.isEmpty()) YuvManualTestResult(emptyMap()) else
                    HeadlessYuvCameraTest.withCamera(cameraManager, main.logicalId) { device ->
                        runYuvRouteTests(queried, { index, _, route -> progress(index, route) }) { route ->
                            testYuvRoute(route, { yuvCompatibilityChecker.querySession(device, route) },
                                { error("Undeclared diagnostic routes cannot configure without a positive query") })
                        }
                    }
                val vendorResults = runYuvRouteTests(configured, { index, _, route -> progress(queried.size + index, route) }) { route ->
                    // Each independently declared vendor route gets a fresh owned device. A
                    // failed option-2 configuration cannot poison a later option-0x202 test.
                    try {
                        HeadlessYuvCameraTest.withCamera(cameraManager, main.logicalId) { device ->
                            testYuvRoute(route, { yuvCompatibilityChecker.querySession(device, route) },
                                { HeadlessYuvCameraTest.configure(device, route) })
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        YuvRouteTestResult(null, "Camera test could not finish: ${e.message ?: e.javaClass.simpleName}")
                    }
                }
                YuvManualTestResult(publicResults.routes + vendorResults.routes)
            }
            val report = CameraCompatibilityReport(main.logicalId, Build.MODEL, System.currentTimeMillis(),
                yuvCompatibilityRows(inventory.detectedSizes, testRoutes, result))
            currentCoroutineContext().ensureActive()
            yuvCompatibilityChecker.rememberTest(main.logicalId, inventory.testRoutes, result, report)
            capturePipelinePrefs.reportCameraCompatibility("Compatibility test complete. " +
                "${report.rows.count { it.status == com.redisense.rediscan.core.data.YuvSupportStatus.SUPPORTED }} YUV resolutions available.")
            _compatibilityTestState.value = CameraCompatibilityTestState(report = report)
        } catch (e: CancellationException) {
            _compatibilityTestState.value = CameraCompatibilityTestState(report = previousReport, error = "Compatibility test canceled.")
            throw e
        } catch (e: Exception) {
            _compatibilityTestState.value = CameraCompatibilityTestState(report = previousReport,
                error = e.message ?: "Couldn't run the camera compatibility test.")
        }
    }


    fun setFlashMode(mode: FlashMode) {
        activeSession?.setFlashMode(mode)
        flashMode = mode
    }

    suspend fun setPreviewPaused(paused: Boolean) {
        previewPaused = paused
        cornerModel.setPreviewPaused(paused)
        activeSession?.setPreviewPaused(paused)
    }

    private fun captureRotation(binding: PreviewBinding): Int {
        val displayDegrees = when (binding.view.displayRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return rearCameraRotationDegrees(mainCamera?.characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0, displayDegrees)
    }

    @SuppressLint("NewApi")
    private fun convertPreview(image: Image, bitmap: Bitmap) {
        val planes = image.planes
        require(planes.size == 3)
        val colour = if (Build.VERSION.SDK_INT >= 33) YuvCaptureStager.colourModel(image.dataSpace)
            else YuvCaptureStager.ColourModel(601, false)
        check(NativeImaging.yuv420ToBitmap(planes[0].buffer.slice(), planes[1].buffer.slice(), planes[2].buffer.slice(),
            image.width, image.height, planes[0].rowStride, planes[0].pixelStride,
            planes[1].rowStride, planes[1].pixelStride, planes[2].rowStride, planes[2].pixelStride,
            0, colour.matrix, colour.fullRange, bitmap)) { "Could not convert the preview YUV buffer" }
    }

    @SuppressLint("NewApi")
    private fun previewAndAnalyze(frame: PersistentCameraSession.MeteringFrame, binding: PreviewBinding,
        analysis: LiveAnalysisSession): Boolean {
        if (previewBinding !== binding || liveAnalysisSession !== analysis ||
            !binding.owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return false
        val image = frame.image
        val fw = image.width
        val fh = image.height
        val rotation = captureRotation(binding)
        val colour = if (Build.VERSION.SDK_INT >= 33) YuvCaptureStager.colourModel(image.dataSpace)
            else YuvCaptureStager.ColourModel(601, false)
        var previewConverted = false
        if (frame.displayAllowed) {
            val glDrawn = binding.view.setYuvFrame(image, rotation, colour.matrix, colour.fullRange)
            if (!glDrawn) {
                val bitmap = analysis.previewBitmap ?: Bitmap.createBitmap(fw, fh,
                    Bitmap.Config.ARGB_8888).also { analysis.previewBitmap = it }
                convertPreview(image, bitmap)
                previewConverted = true
                binding.view.setFrame(bitmap, rotation)
            }
            if (!analysis.firstPreviewLogged) {
                analysis.firstPreviewLogged = true
                capturePipelinePrefs.recordCameraEvent(
                    "firstPreviewFrame",
                    "${fw}x${fh} gl=$glDrawn surfaceReady=${binding.view.isSurfaceReady}",
                )
                firstPreviewSignal?.complete(Unit)
                // Skip Live ML CPU yuv420ToBitmap on Frame #1 so the first preview paints immediately.
                return false
            }
        }
        val currentQuad = _detectedQuad.value
        if (currentQuad != null && !isLiveDetectionFresh(currentQuad.analyzedAtElapsedMs, SystemClock.elapsedRealtime())) {
            synchronized(liveAnalysisLock) {
                if (liveAnalysisSession === analysis && _detectedQuad.value === currentQuad) {
                    _detectedQuad.value = null
                }
            }
        }
        if (!canAnalyzeLive(analysis) || !analysis.inFlight.compareAndSet(false, true)) return false
        try {
            image.planes.getOrNull(0)?.let { plane ->
                latestSceneAutoEv = estimateAutoFlashEvFromYPlane(plane, fw, fh)
            }
            val bitmap = analysis.previewBitmap ?: Bitmap.createBitmap(fw, fh,
                Bitmap.Config.ARGB_8888).also { analysis.previewBitmap = it }
            if (!previewConverted) {
                convertPreview(image, bitmap)
            }
            // Keep model RGB input bounded and close the MeteringFrame immediately so the
            // ImageReader buffer returns to the HAL before GPU inference runs.
            val factor = minOf(1f, 640f / maxOf(bitmap.width, bitmap.height))
            val width = (bitmap.width * factor).toInt().coerceAtLeast(1)
            val height = (bitmap.height * factor).toInt().coerceAtLeast(1)
            val thumbnail = analysis.modelBitmap ?: Bitmap.createBitmap(width, height,
                Bitmap.Config.ARGB_8888).also { analysis.modelBitmap = it }
            Canvas(thumbnail).drawBitmap(bitmap, null, Rect(0, 0, width, height), analysis.modelPaint)
            analysisExecutor.execute {
                try { analyzeFrame(fw, fh, rotation, analysis, thumbnail) }
                finally { analysis.inFlight.set(false) }
            }
        } catch (e: Exception) {
            analysis.inFlight.set(false)
            throw e
        }
        return false
    }
    private fun canAnalyzeLive(session: LiveAnalysisSession): Boolean = isLiveAnalysisAllowed(
        currentSession = liveAnalysisSession === session,
        lifecycleStarted = session.owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
        captureInProgress = liveAnalysisPaused || stillDetectionsInFlight.get() > 0 || cornerModel.isStillInFlight(),
    )

    private fun analyzeFrame(fw: Int, fh: Int, rotation: Int, session: LiveAnalysisSession, modelBitmap: Bitmap) {
        // Never let old queued frames republish an overlay after a rebind/disposal.
        // Skips happen before reading planes, RGB conversion, native detection or inference.
        synchronized(liveAnalysisLock) {
            if (liveAnalysisSession === session && _detectedQuad.value?.let {
                    !isLiveDetectionFresh(it.analyzedAtElapsedMs, SystemClock.elapsedRealtime())
                } == true) _detectedQuad.value = null
        }
        analyzeLiveFrame(session.scheduler, SystemClock::elapsedRealtimeNanos,
            { canAnalyzeLive(session) }, {}) { startedAtNs ->
            val startedAtMs = startedAtNs / 1_000_000L
            // A long suspension must not inherit stable/sharp history from an old page.
            // Ordinary adaptive intervals can exceed the overlay freshness window.
            if (detectContextSession !== session || lastAnalysisStartedAtMs?.let {
                    startedAtMs - it !in 0..LIVE_DETECT_CONTEXT_MAX_GAP_MS
                } == true) resetLiveDetectContext()
            detectContextSession = session
            lastAnalysisStartedAtMs = startedAtMs
            val rot = ((rotation % 360) + 360) % 360
            val uprightBitmap = if (rot == 0) modelBitmap else {
                val m = android.graphics.Matrix().apply { postRotate(rot.toFloat()) }
                Bitmap.createBitmap(modelBitmap, 0, 0, modelBitmap.width, modelBitmap.height, m, true)
            }
            val frameAnchorQuat = gyroMonitor.currentOrientation()
            val livePred = try {
                cornerModel.predictLive(uprightBitmap)
            } catch (error: Exception) { null }
            val mw = modelBitmap.width
            val mh = modelBitmap.height
            val uw = uprightBitmap.width
            val uh = uprightBitmap.height
            fun uprightToSensor(ux: Float, uy: Float): PointF {
                val (mx, my) = when (rot) {
                    90 -> uy to (mh - 1f - ux)
                    180 -> (mw - 1f - ux) to (mh - 1f - uy)
                    270 -> (mw - 1f - uy) to ux
                    else -> ux to uy
                }
                return PointF(mx * fw / mw, my * fh / mh)
            }
            fun sensorToUpright(fx: Float, fy: Float): PointF {
                val mx = fx * mw / fw
                val my = fy * mh / fh
                return when (rot) {
                    90 -> PointF(mh - 1f - my, mx)
                    180 -> PointF(mw - 1f - mx, mh - 1f - my)
                    270 -> PointF(my, mw - 1f - mx)
                    else -> PointF(mx, my)
                }
            }
            val chosenQuad: Quad? = try {
                val probs = livePred?.probabilities
                val maskW = livePred?.maskWidth ?: 0
                val maskH = livePred?.maskHeight ?: 0
                if (probs != null && maskW in 8..192 && maskH in 8..192) {
                    val graySamples = IntArray(maskW * maskH)
                    val upPixels = IntArray(uw * uh)
                    uprightBitmap.getPixels(upPixels, 0, uw, 0, 0, uw, uh)
                    for (my in 0 until maskH) {
                        val sy = (my * (uh - 1) / (maskH - 1).coerceAtLeast(1)).coerceIn(0, uh - 1)
                        val rowOff = sy * uw
                        val dstOff = my * maskW
                        for (mx in 0 until maskW) {
                            val sx = (mx * (uw - 1) / (maskW - 1).coerceAtLeast(1)).coerceIn(0, uw - 1)
                            val c = upPixels[rowOff + sx]
                            graySamples[dstOff + mx] = (((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000).coerceIn(0, 255)
                        }
                    }
                    val rawNorm = livePred.quad?.toFloatArray()?.let { arr ->
                        FloatArray(8) { i -> arr[i] / if (i % 2 == 0) (uw - 1f).coerceAtLeast(1f) else (uh - 1f).coerceAtLeast(1f) }
                    }
                    val sel = MainPageMaskSelector.select(rawNorm, null, graySamples, probs, maskW, maskH)
                    val rm = sel.rawMetrics?.score ?: -1f
                    val mm = sel.maskMetrics?.score ?: -1f
                    val learnedCand = when {
                        rawNorm != null && rm >= 0.80f -> rawNorm
                        sel.maskQuad != null && mm >= 0.88f && mm > rm + 0.12f -> sel.maskQuad
                        sel.candidate != null -> sel.candidate
                        else -> null
                    }
                    learnedCand?.let { cand ->
                        val dx = (uw - 1f).coerceAtLeast(1f); val dy = (uh - 1f).coerceAtLeast(1f)
                        Quad(
                            uprightToSensor(cand[0] * dx, cand[1] * dy),
                            uprightToSensor(cand[2] * dx, cand[3] * dy),
                            uprightToSensor(cand[4] * dx, cand[5] * dy),
                            uprightToSensor(cand[6] * dx, cand[7] * dy),
                        )
                    }
                } else {
                    livePred?.quad?.let { q ->
                        Quad(
                            uprightToSensor(q.topLeft.x, q.topLeft.y),
                            uprightToSensor(q.topRight.x, q.topRight.y),
                            uprightToSensor(q.bottomRight.x, q.bottomRight.y),
                            uprightToSensor(q.bottomLeft.x, q.bottomLeft.y),
                        )
                    }
                }
            } finally {
                if (uprightBitmap !== modelBitmap) uprightBitmap.recycle()
            }
            val quadUpdate = liveQuadSmoother.update(
                chosenCoords = chosenQuad?.let {
                    floatArrayOf(
                        it.topLeft.x, it.topLeft.y,
                        it.topRight.x, it.topRight.y,
                        it.bottomRight.x, it.bottomRight.y,
                        it.bottomLeft.x, it.bottomLeft.y,
                    )
                },
                width = fw,
                height = fh,
                nowMs = SystemClock.elapsedRealtime(),
            )
            val isStable = quadUpdate.isStable
            val finalQuad = quadUpdate.coords?.let { c ->
                Quad(
                    PointF(c[0], c[1]),
                    PointF(c[2], c[3]),
                    PointF(c[4], c[5]),
                    PointF(c[6], c[7]),
                )
            }
            if (!canAnalyzeLive(session)) return
            val detected = finalQuad?.let { q ->
                DetectedFrameQuad(
                    quad = q,
                    analysisWidth = fw,
                    analysisHeight = fh,
                    rotationDegrees = rotation,
                    stable = isStable,
                    sharp = isStable,
                    analyzedAtElapsedMs = startedAtMs,
                    anchorQuat = frameAnchorQuat,
                )
            }
            synchronized(liveAnalysisLock) {
                if (canAnalyzeLive(session)) {
                    _detectedQuad.value = detected?.takeIf {
                        isLiveDetectionFresh(it.analyzedAtElapsedMs, SystemClock.elapsedRealtime())
                    }
                }
            }
        }
    }


    data class CapturedPhoto(val file: File, val width: Int, val height: Int, val quad: Quad?, val captureNotice: String? = null)

    suspend fun takePicture(
        requestedAtMs: Long = SystemClock.elapsedRealtime(),
        onPreparing: () -> Unit = {},
        onStaged: (File, Int, Int) -> Unit = { _, _, _ -> },
    ): CapturedPhoto {
        val selected: CaptureResolution
        val format: CapturePixelFormat
        val captureFlashMode: FlashMode
        val multiFrameMode: CaptureMultiFrameMode
        val performanceKey: String
        val startedAt: Long
        var acquiredAt: Long
        var baseCaptureMs: Long
        var firstFrameTiming: CaptureTiming? = null
        var multiFrameReport: MultiFrameCaptureReport? = null
        var limit: FrameLimitDecision
        var correctionNotice: String
        var normalized: File
        var width: Int
        var height: Int
        var stagedAt: Long
        var detectorBitmap: Bitmap? = null
        var stillDetectionCounted = false

        try {
            photoMutex.withLock {
                check(isBound) { compatibilityMessage ?: "Camera session is not ready" }
                val session = checkNotNull(activeSession)
                val binding = checkNotNull(previewBinding)
                selected = checkNotNull(_captureResolution.value)
                format = activeFormat
                captureFlashMode = flashMode
                multiFrameMode = capturePipelinePrefs.getMultiFrameMode()
                performanceKey = "${selected.width}x${selected.height}:$format:$captureFlashMode"
                val job = currentCoroutineContext()[Job]
                activeCaptureJob = job
                startedAt = SystemClock.elapsedRealtime()
                var frame: CapturedPixelFrame? = null
                var ownedFile: File? = null
                val sceneStable = _detectedQuad.value?.let { it.stable && it.sharp } == true
                synchronized(liveAnalysisLock) { liveAnalysisPaused = true; _detectedQuad.value = null }
                try {
                    frame = session.capture(captureRotation(binding), flashTargetEv = latestSceneAutoEv)
                    onPreparing()
                    acquiredAt = SystemClock.elapsedRealtime()
                    baseCaptureMs = acquiredAt - startedAt
                    firstFrameTiming = frame.timing
                    correctionNotice = frame.correctionNotice
                    limit = frameLimit(selected, format, captureFlashMode, multiFrameMode, performanceKey)
                    val file = withContext(Dispatchers.IO) {
                        File(context.cacheDir, "rediscan_capture_${UUID.randomUUID()}.${if (format.isYuv) "rgba" else "jpg"}")
                    }.also { ownedFile = it }
                    if (format.isYuv) {
                        if (limit.frameCount > 1) {
                            multiFrameReport = MultiFrameCapture.stage(session, frame, limit.frameCount,
                                multiFrameMode.hdrEnabled, multiFrameMode.fusionEnabled, baseCaptureMs, file,
                                canCaptureExtra = { flashMode == captureFlashMode && activeSession === session && session.isReady },
                                sceneStable = sceneStable)
                            detectorBitmap = multiFrameReport?.detectorBitmap
                            acquiredAt = multiFrameReport!!.acquiredAtMs
                        } else {
                            prepareOwnedCapture(frame) { ExperimentalPixelCapture.stage(it, file) }
                        }
                    } else {
                        withContext(Dispatchers.IO) {
                            val bytes = frame.image.planes[0].buffer
                            file.outputStream().use { output ->
                                val chunk = ByteArray(64 * 1024)
                                while (bytes.hasRemaining()) {
                                    currentCoroutineContext().ensureActive()
                                    val count = minOf(bytes.remaining(), chunk.size)
                                    bytes.get(chunk, 0, count)
                                    output.write(chunk, 0, count)
                                }
                            }
                        }
                        frame.close()
                    }
                    stagedAt = SystemClock.elapsedRealtime()
                    val prior = framePerformance[performanceKey]
                    framePerformance[performanceKey] = FramePerformance(
                        multiFrameReport?.capturePerFrameMs ?: baseCaptureMs, stagedAt,
                        multiFrameReport?.mergeMs ?: prior?.mergeMs,
                        if (multiFrameReport != null) stagedAt else prior?.mergeAtMs)
                    val (norm, dims) = withContext(Dispatchers.IO) {
                        val normFile = if (format.isYuv) file else normalizeOrientation(file)
                        normFile to decodeBounds(normFile)
                    }
                    normalized = norm
                    width = dims.first
                    height = dims.second
                    check(selected.matchesExactDimensions(width, height)) { "Capture dimensions changed; image discarded" }
                    // Mark still detection in flight BEFORE photoMutex's finally clears
                    // liveAnalysisPaused so live frames cannot sneak in between shutter and detect.
                    stillDetectionsInFlight.incrementAndGet()
                    stillDetectionCounted = true
                } catch (e: Throwable) {
                    if (e !is Exception && e !is OutOfMemoryError) throw e
                    withContext(NonCancellable + Dispatchers.IO) { ownedFile?.delete() }
                    if (e is CancellationException) throw e
                    if (e is CaptureCapabilityFailure && format.isYuv) {
                        yuvCompatibilityChecker.reject(supportedYuvRoutes.filter { it.resolution.width == selected.width && it.resolution.height == selected.height && it.format == format })
                    }
                    val message = "${selected.label} capture failed: ${e.message ?: e.javaClass.simpleName}" +
                        (if (yuvOnlyActive) ". No JPEG photo was taken." else "")
                    capturePipelinePrefs.reportCapture(message)
                    throw IllegalStateException(message, e)
                } finally {
                    frame?.close()
                    if (activeCaptureJob === job) activeCaptureJob = null
                    synchronized(liveAnalysisLock) { liveAnalysisPaused = false }
                }
            }

            // Camera2 session & photoMutex are now released; notify caller immediately and run
            // still-document quad detection asynchronously without blocking the next capture.
            onStaged(normalized, width, height)

            return withContext(Dispatchers.IO) {
                val quad = try {
                    redetectQuadOnStill(normalized, width, detectorBitmap)
                } finally {
                    if (stillDetectionCounted) {
                        stillDetectionsInFlight.decrementAndGet()
                        stillDetectionCounted = false
                    }
                }
            val path = when (format) {
                CapturePixelFormat.YUV -> "YUV input"
                CapturePixelFormat.SAMSUNG_YUV_PICTURE -> "Samsung YUV input (option 2)"
                CapturePixelFormat.SAMSUNG_YUV_HIGHRES -> "Samsung YUV input (option 0x202)"
                CapturePixelFormat.SAMSUNG_YUV_SESSION_PROBE -> "Samsung YUV input (option 2; session query passed)"
                else -> "JPEG input"
            }
            val details = "Captured ${width}×${height}. $path" +
                (if (format.isYuv) "; lossless .rgba staging; no intermediate JPEG." else ".") +
                " $correctionNotice. Capture ${acquiredAt - startedAt} ms; " +
                "${if (format.isYuv) "lossless preparation" else "preparation"} ${stagedAt - acquiredAt} ms; " +
                "detection ${SystemClock.elapsedRealtime() - stagedAt} ms. Persistent Camera2 session; no shutter rebind." +
                (firstFrameTiming?.let { timing ->
                    " Shutter→request ${timing.submittedAtMs - requestedAtMs} ms; " +
                        "shutter→first exposure ${timing.exposureStartedAtMs?.let { "${it - requestedAtMs} ms" } ?: "unavailable (sensor clock)"}; " +
                        "request→buffer ${timing.bufferReadyAtMs - timing.submittedAtMs} ms." +
                        (if (captureFlashMode == FlashMode.CAPTURE) " Auto precapture ${if (timing.precaptureTriggered) "used" else "not needed"}." else "")
                } ?: "") +
                (multiFrameReport?.notice?.let { " $it" } ?: "") + (limit.reason?.let { " $it" } ?: "")
            capturePipelinePrefs.reportCapture(details)
            currentCoroutineContext().ensureActive()
            CapturedPhoto(normalized, width, height, quad, details)
        }
        } finally {
            if (stillDetectionCounted) {
                stillDetectionsInFlight.decrementAndGet()
                stillDetectionCounted = false
            }
            detectorBitmap?.recycle()
        }
    }

    private fun frameLimit(selected: CaptureResolution, format: CapturePixelFormat,
        flash: FlashMode, mode: CaptureMultiFrameMode, key: String): FrameLimitDecision {
        if (mode == CaptureMultiFrameMode.OFF) return FrameLimitDecision(1, null)
        if (!format.isYuv) return FrameLimitDecision(1, "Multi-frame capture requires YUV; using one frame.")
        if (flash == FlashMode.CAPTURE) return FrameLimitDecision(1, "Auto flash uses one frame; continuous torch supports fusion.")
        val memory = ActivityManager.MemoryInfo()
        val manager = context.getSystemService(ActivityManager::class.java)
            ?: return FrameLimitDecision(1, "Memory information unavailable; using one frame.")
        manager.getMemoryInfo(memory)
        val runtime = Runtime.getRuntime()
        val freeHeap = (runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())).coerceAtLeast(0)
        val now = SystemClock.elapsedRealtime()
        val prior = framePerformance[key]
        return adaptiveFrameLimits(FrameLimitInput(selected.width, selected.height, memory.availMem,
            minOf(runtime.maxMemory(), freeHeap * 2), manager.isLowRamDevice || memory.lowMemory,
            prior?.captureMs?.takeIf { now - prior.captureAtMs < FRAME_PERFORMANCE_TTL_MS },
            prior?.mergeMs?.takeIf { prior.mergeAtMs != null && now - prior.mergeAtMs < FRAME_PERFORMANCE_TTL_MS },
            pageProcessingTracker.items.value.count { it.status == PageProcessingStatus.PENDING },
            mode.maximumFrames))
    }

    fun discardSessionFiles(files: List<File>) { files.forEach { it.delete() } }

    private fun decodeBounds(file: File): Pair<Int, Int> =
        StagedImageIO.readStagedDimensions(file) ?: (0 to 0)

    /**
     * Re-runs quad detection directly on the just-captured JPEG (Fable-5
     * advisory finding: shutter-to-JPEG-ready is ~100-300ms of real hand
     * motion the live EMA-smoothed quad can't account for, and the live
     * analysis stream can have a different FOV crop than the capture
     * stream entirely — re-detecting on the still sidesteps both by
     * construction, no cross-stream coordinate mapping needed). Decodes at
     * a reduced size (matching the live path's [STILL_DETECT_LONG_EDGE]
     * working resolution, not the full multi-megapixel capture) purely for
     * detection cost; returned corners are scaled back into [origWidth]'s
     * full-resolution pixel space. A one-shot detect context — no EMA/
     * stability history to build, so the returned stable/sharp flags are
     * ignored, only the corners matter.
     *
     * Not private: also called directly by [CaptureViewModel] for the
     * Review screen's "Re-detect" action (re-running this on demand against
     * a page's still-unmodified raw file, after the user has moved handles
     * around and wants to snap back to the auto-detected edges).
     */
    fun redetectQuadOnStill(file: File, origWidth: Int, predecodedBitmap: Bitmap? = null): Quad? =
        stillDocumentDetector.detect(file, origWidth, predecodedBitmap)


    /**
     * Perspective-rectified, top-down view of [quad]'s region in an already-captured JPEG, for
     * [CaptureViewModel] to run ORB feature matching against the previous capture and
     * authoritatively catch a duplicate auto-capture of the same page AFTER the fact. Earlier
     * attempts compared raw pixel content (mean-diff, then shift-searched normalized cross-
     * correlation) straight off this same warp and still false-triggered on ordinary camera pan/
     * nudge — pixel-level comparison needs near-identical registration between the two shots to
     * work at all, and quad detection (re-run independently per shot, no cross-shot tracking)
     * isn't that precise. ORB is built for exactly this — matching the same physical scene under a
     * different viewpoint — so it tolerates the registration slop pixel comparison couldn't.
     */
    internal fun cropVisibleMask(file: File, bitmap: Bitmap, quad: Quad? = null, rotationDegrees: Int = 0): Bitmap =
        V2Masks.crop(context, file, bitmap, quad, rotationDegrees)

    fun computeWarpedPageBitmap(file: File, quad: Quad): Bitmap? {
        val (fullWidth, fullHeight) = StagedImageIO.readStagedDimensions(file) ?: return null
        if (fullWidth <= 0 || fullHeight <= 0) return null

        val decoded = StagedImageIO.decodeStagedSampled(file, FINGERPRINT_DECODE_LONG_EDGE)
            ?: return null

        // quad is in fullWidth's own pixel space; the decode above is smaller by sampleSize.
        val scale = decoded.width.toFloat() / fullWidth
        val scaledQuad = Quad(
            topLeft = PointF(quad.topLeft.x * scale, quad.topLeft.y * scale),
            topRight = PointF(quad.topRight.x * scale, quad.topRight.y * scale),
            bottomRight = PointF(quad.bottomRight.x * scale, quad.bottomRight.y * scale),
            bottomLeft = PointF(quad.bottomLeft.x * scale, quad.bottomLeft.y * scale),
        )

        val dst = Bitmap.createBitmap(WARPED_PAGE_SIZE, WARPED_PAGE_SIZE, Bitmap.Config.ARGB_8888)
        val ok = NativeImaging.warpBitmap(decoded, dst, scaledQuad.toFloatArray())
        decoded.recycle()
        if (!ok) {
            dst.recycle()
            return null
        }
        return dst
    }

    private fun normalizeOrientation(file: File): File {
        val rotationDegrees = when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
        if (rotationDegrees == 0) return file

        if (Build.VERSION.SDK_INT >= 28) {
            // ImageDecoder applies EXIF rotation while decoding: one full-size allocation, not two.
            val upright = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val staging = File.createTempFile("rediscan_orientation_", ".jpg", file.parentFile)
            try {
                FileOutputStream(staging).use { check(upright.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
                check(staging.renameTo(file)) { "Couldn't save upright capture" }
                return file
            } finally {
                upright.recycle()
                staging.delete()
            }
        }

        val original = BitmapFactory.decodeFile(file.path) ?: return file
        val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        val rotated = Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
        FileOutputStream(file).use { out -> rotated.compress(Bitmap.CompressFormat.JPEG, 100, out) }
        original.recycle()
        rotated.recycle()
        return file
    }

    private companion object {
        const val TAG = "CameraController"
        const val PREWARM_AUTO_CLOSE_MS = 3_000L
        const val FRAME_PERFORMANCE_TTL_MS = 60_000L
        // Live analysis is now sampled by its workload budget; working resolution is unchanged.
        const val LIVE_DETECT_LONG_EDGE = 480 // matches the 640x480 analysis stream — cheap, every frame
        const val LIVE_DETECT_CONTEXT_MAX_GAP_MS = 2_000L
        const val STILL_DETECT_LONG_EDGE = 960 // one-shot on the captured JPEG — accuracy over speed
        const val FINGERPRINT_DECODE_LONG_EDGE = 960 // px — matches STILL_DETECT_LONG_EDGE, plenty of detail for a duplicate check without a full multi-MP decode
        const val WARPED_PAGE_SIZE = 400 // px — big enough for ORB to find plenty of real keypoints (text/rules/logos), not a tiny pixel-diff thumbnail
    }
}
