package com.redisense.rediscan.feature.capture

import android.annotation.SuppressLint
import android.hardware.camera2.*
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.util.Log
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Owns one public Camera2 device and a metering/still session for the visible Capture screen. */
@SuppressLint("MissingPermission", "NewApi")
internal class PersistentCameraSession private constructor(
    private val characteristics: CameraCharacteristics,
    @Volatile var frameHandler: (MeteringFrame) -> Boolean,
    @Volatile var resultHandler: (TotalCaptureResult) -> Unit,
    @Volatile var problemHandler: (String) -> Unit,
    private val onEvent: (String, String) -> Unit = { _, _ -> },
) {
    private val worker = HandlerThread("RediScanCamera2").apply { start() }
    private val handler = Handler(worker.looper)
    // RGB conversion and TextureView drawing must never queue ahead of AE or still callbacks.
    private val previewWorker = HandlerThread("RediScanPreview").apply { start() }
    private val previewHandler = Handler(previewWorker.looper)
    private val realtimeSensorClock = characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
        CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
    private val executor = Executor { handler.post(it) }
    private val alive = AtomicBoolean(true)
    private val deviceRef = AtomicReference<CameraDevice>()
    private val sessionRef = AtomicReference<CameraCaptureSession>()
    private val opened = CompletableDeferred<CameraDevice>()
    private val deviceClosed = CompletableDeferred<Unit>()
    private val failed = CompletableDeferred<Nothing>()
    private val captureMutex = Mutex()
    private val pendingLock = Any()
    private val controlledPreviewFrames = CapturePreviewFrameGate()
    private var pending: PendingStill? = null
    private var pendingBurst: PendingBurst? = null
    private var meteringReader: CaptureReaderLifetime<ImageReader>? = null
    private var pictureReader: CaptureReaderLifetime<ImageReader>? = null
    private var preallocatedPreviewSize: CapturePreviewSize? = null
    private var preallocatedPictureSize: CaptureResolution? = null
    private var preallocatedImageFormat: Int? = null
    private var resolution: CaptureResolution? = null
    private var format = CapturePixelFormat.JPEG
    private var physicalId: String? = null
    @Volatile private var lighting: CaptureFlashMetering? = null
    @Volatile private var previewPaused = false
    private val correction = CameraLensCorrection.forCamera(characteristics)
    private val ispQuality = CameraIspQuality.forCamera(characteristics)
    private var openSubmitted = false

    val device: CameraDevice get() = checkNotNull(deviceRef.get()) { "Camera is closed" }
    val isReady: Boolean get() = alive.get() && sessionRef.get() != null && !failed.isCompleted
    val exposureCapabilities: FrameExposureCapabilities
        get() {
            val available = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
            val requestKeys = characteristics.availableCaptureRequestKeys.orEmpty()
            val exposureRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val sensitivityRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val compensationRange = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            val compensationStep = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            return FrameExposureCapabilities(
                manualSensor = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in available &&
                    CaptureRequest.SENSOR_EXPOSURE_TIME in requestKeys &&
                    CaptureRequest.SENSOR_SENSITIVITY in requestKeys &&
                    CaptureRequest.SENSOR_FRAME_DURATION in requestKeys,
                aeLock = characteristics.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true &&
                    CaptureRequest.CONTROL_AE_LOCK in requestKeys,
                awbLock = characteristics.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true &&
                    CaptureRequest.CONTROL_AWB_LOCK in requestKeys,
                minExposureNs = exposureRange?.lower ?: 0L,
                maxExposureNs = exposureRange?.upper ?: 0L,
                minSensitivity = sensitivityRange?.lower ?: 0,
                maxSensitivity = sensitivityRange?.upper ?: 0,
                maxFrameDurationNs = characteristics.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION) ?: 0L,
                compensationMin = compensationRange?.takeIf { CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION in requestKeys }?.lower ?: 0,
                compensationMax = compensationRange?.takeIf { CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION in requestKeys }?.upper ?: 0,
                compensationStep = compensationStep?.takeIf { CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION in requestKeys }
                    ?.let { it.numerator.toDouble() / it.denominator }
                    ?.takeIf { it.isFinite() } ?: 0.0,
            )
        }

    private fun fail(message: String, cause: Throwable? = null) {
        if (!alive.get()) return
        failed.completeExceptionally(CaptureTransientFailure(message, cause))
        problemHandler(message)
    }

    private suspend fun <T> awaitOrFail(signal: CompletableDeferred<T>): T = select {
        signal.onAwait { it }
        failed.onAwait { it }
    }

    private val meteringCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
            if (!alive.get()) return
            // A light change can leave results from old queued requests. Tags keep their AE out of the new gate.
            val metering = (r.tag as? CaptureFlashMetering)?.takeIf { it === lighting } ?: return
            metering.onResult(r, result)
            resultHandler(result)
        }
        override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
            // A sensor-mode transition may discard an old metering frame. The still callback owns still failures.
        }
    }

    suspend fun configure(size: CaptureResolution, pixelFormat: CapturePixelFormat, wideId: String?, mode: FlashMode, jpegVendor: Boolean = false,
        previewSize: CapturePreviewSize = CapturePreviewSize(PIXEL_METERING_WIDTH, PIXEL_METERING_HEIGHT)) {
        require(pixelFormat.isYuv || pixelFormat == CapturePixelFormat.JPEG) { "Unsupported persistent input format" }
        check(alive.get() && sessionRef.get() == null) { "Camera session is already configured or closed" }
        require(wideId == null || (Build.VERSION.SDK_INT >= 28 && wideId in characteristics.physicalCameraIds)) { "Invalid member of the logical camera" }
        resolution = size
        format = pixelFormat
        physicalId = wideId
        val imageFormat = if (pixelFormat.isYuv) ImageFormat.YUV_420_888 else ImageFormat.JPEG
        val existingMeter = meteringReader
        val existingPicture = pictureReader
        val reuseReaders = existingMeter != null && existingPicture != null &&
            preallocatedPreviewSize == previewSize &&
            preallocatedPictureSize == size &&
            preallocatedImageFormat == imageFormat
        val (meter, picture) = if (reuseReaders) {
            existingMeter!! to existingPicture!!
        } else {
            runCatching { existingMeter?.close() }
            runCatching { existingPicture?.close() }
            meteringReader = null
            pictureReader = null
            preallocatedPreviewSize = null
            preallocatedPictureSize = null
            preallocatedImageFormat = null
            coroutineScope {
                val meterDeferred = async(Dispatchers.IO) {
                    CaptureReaderLifetime(ImageReader.newInstance(previewSize.width, previewSize.height,
                        ImageFormat.YUV_420_888, PIXEL_METERING_MAX_IMAGES))
                }
                val pictureDeferred = async(Dispatchers.IO) {
                    CaptureReaderLifetime(ImageReader.newInstance(size.width, size.height, imageFormat,
                        PIXEL_PICTURE_MAX_IMAGES))
                }
                meterDeferred.await() to pictureDeferred.await()
            }.also { (m, p) ->
                meteringReader = m
                pictureReader = p
                preallocatedPreviewSize = previewSize
                preallocatedPictureSize = size
                preallocatedImageFormat = imageFormat
            }
        }
        meter.resource.setOnImageAvailableListener({ reader ->
            var frame: MeteringFrame? = null
            try {
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                if (!alive.get()) { image.close(); return@setOnImageAvailableListener }
                val displayAllowed = controlledPreviewFrames.shouldDisplay(image.timestamp, SystemClock.elapsedRealtime())
                val lease = try { meter.retain() } catch (e: Exception) { image.close(); throw e }
                frame = MeteringFrame(image, lease, displayAllowed)
                if (frameHandler(frame)) frame = null
            } catch (e: Exception) {
                if (alive.get()) Log.w("RediScanCamera2", "Preview frame unavailable", e)
            } finally { frame?.close() }
        }, previewHandler)
        picture.resource.setOnImageAvailableListener({ reader ->
            var owned: LeasedImage? = null
            try {
                val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                if (!alive.get()) { image.close(); return@setOnImageAvailableListener }
                val lease = try { picture.retain() } catch (e: Exception) { image.close(); throw e }
                owned = LeasedImage(image, lease)
                synchronized(pendingLock) {
                    val current = pending
                    val currentBurst = pendingBurst
                    if (current != null) {
                        current.matcher.offer(image.timestamp, owned!!)
                        owned = null
                        current.completeIfMatched()
                    } else if (currentBurst != null) {
                        currentBurst.offerImage(image.timestamp, owned!!)
                        owned = null
                    }
                }
            } catch (e: Exception) {
                synchronized(pendingLock) {
                    val failure = CaptureTransientFailure("Could not receive the still image", e)
                    pending?.signal?.completeExceptionally(failure)
                    pendingBurst?.failAll(failure)
                }
            } finally { owned?.close() }
        }, handler)
        val initialMetering = CaptureFlashMetering(mode, characteristics)
        lighting = initialMetering
        val repeatingStarted = AtomicBoolean(false)
        val configured = CompletableDeferred<Unit>()
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                onEvent("onConfigured", "${size.width}x${size.height} fmt=$pixelFormat preview=${previewSize.width}x${previewSize.height}")
                if (!alive.get()) {
                    s.close()
                } else {
                    sessionRef.set(s)
                    if (!previewPaused) {
                        runCatching {
                            s.setRepeatingRequest(
                                request(still = false, metering = initialMetering),
                                meteringCallback,
                                handler,
                            )
                            repeatingStarted.set(true)
                        }.onFailure { error ->
                            Log.w("PersistentCameraSession", "Initial setRepeatingRequest in onConfigured failed", error)
                        }
                    }
                    configured.complete(Unit)
                }
            }
            override fun onConfigureFailed(s: CameraCaptureSession) {
                onEvent("onConfigureFailed", "${size.width}x${size.height} fmt=$pixelFormat preview=${previewSize.width}x${previewSize.height}")
                s.close()
                configured.completeExceptionally(CaptureTransientFailure("Camera could not configure this exact persistent capture layout"))
            }
        }
        onEvent("createSession", "${size.width}x${size.height} fmt=$pixelFormat preview=${previewSize.width}x${previewSize.height}")
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT >= 28) {
                val configuration = pixelSessionConfiguration(meter.resource, picture.resource, pixelFormat, executor, callback, wideId)
                if (jpegVendor) {
                    require(Build.VERSION.SDK_INT >= 33)
                    configuration.outputConfigurations.last().setStreamUseCase(2L shl 16)
                }
                if (characteristics.availableSessionKeys?.isNotEmpty() == true) {
                    runCatching {
                        val sessionParams = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            // No surface targets per Camera2 SessionConfiguration.setSessionParameters docs.
                            applyPreviewKeys(this, metering = initialMetering, still = false, trigger = false)
                        }.build()
                        configuration.sessionParameters = sessionParams
                    }.onFailure { error ->
                        Log.w("PersistentCameraSession", "Could not apply initial sessionParameters", error)
                    }
                }
                if (pixelFormat == CapturePixelFormat.SAMSUNG_YUV_SESSION_PROBE) {
                    configurePixelSession(pixelFormat, { device.isSessionConfigurationSupported(configuration) },
                        { device.createCaptureSession(configuration) })
                } else device.createCaptureSession(configuration)
            } else {
                // Public JPEG remains available on the app's Android 8/9 minimum API levels.
                @Suppress("DEPRECATION")
                device.createCaptureSession(listOf(meter.resource.surface, picture.resource.surface), callback, handler)
            }
        }
        withTimeout(8_000) { awaitOrFail(configured) }
        previewPaused = false
        if (!repeatingStarted.get()) {
            withContext(Dispatchers.IO) { setFlashMode(mode) }
        }
    }

    fun setFlashMode(mode: FlashMode) {
        val active = sessionRef.get() ?: return
        val metering = CaptureFlashMetering(mode, characteristics)
        val previous = lighting
        lighting = metering
        if (previewPaused) return
        try {
            active.setRepeatingRequest(request(still = false, metering = metering), meteringCallback, handler)
        } catch (e: Exception) {
            lighting = previous
            throw e
        }
    }

    suspend fun setPreviewPaused(paused: Boolean) {
        if (!alive.get() || previewPaused == paused) return
        val active = sessionRef.get() ?: return
        val done = CompletableDeferred<Unit>()
        handler.post {
            try {
                if (!alive.get() || sessionRef.get() !== active || previewPaused == paused) {
                    done.complete(Unit)
                    return@post
                }
                if (paused) {
                    active.stopRepeating()
                    previewPaused = true
                } else {
                    val latestLighting = lighting
                    if (latestLighting != null) {
                        active.setRepeatingRequest(
                            request(still = false, metering = latestLighting),
                            meteringCallback,
                            handler,
                        )
                    }
                    previewPaused = false
                }
                done.complete(Unit)
            } catch (e: Exception) {
                Log.w("PersistentCameraSession", "Failed to ${if (paused) "pause" else "resume"} preview", e)
                done.complete(Unit)
            }
        }
        withTimeoutOrNull(1_000) { done.await() }
    }

    private fun applyPreviewKeys(
        builder: CaptureRequest.Builder,
        metering: CaptureFlashMetering,
        still: Boolean = false,
        trigger: Boolean = false,
    ) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        correction.applyTo(builder)
        ispQuality.applyTo(builder, still)
        val autofocusModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
        builder.set(CaptureRequest.CONTROL_AF_MODE, when {
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in autofocusModes -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in autofocusModes -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            else -> CaptureRequest.CONTROL_AF_MODE_OFF
        })
        if (Build.VERSION.SDK_INT >= 30 && characteristics.availableCaptureRequestKeys?.contains(CaptureRequest.CONTROL_ZOOM_RATIO) == true) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f)
        }
        metering.applyTo(builder, trigger)
    }

    private fun request(
        still: Boolean,
        metering: CaptureFlashMetering,
        rotation: Int = 0,
        trigger: Boolean = false,
        control: FrameExposureControl? = null,
        tag: Any = metering,
    ): CaptureRequest =
        device.createCaptureRequest(if (still) CameraDevice.TEMPLATE_STILL_CAPTURE else CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(checkNotNull(if (still) pictureReader else meteringReader).resource.surface)
            applyPreviewKeys(this, metering = metering, still = still, trigger = trigger)
            if (control != null) {
                when {
                    control.manualExposureNs != null -> {
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME, control.manualExposureNs)
                        control.sensitivity?.let { set(CaptureRequest.SENSOR_SENSITIVITY, it) }
                        control.frameDurationNs?.let { set(CaptureRequest.SENSOR_FRAME_DURATION, it) }
                    }
                    control.compensation != 0 -> {
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, control.compensation)
                    }
                }
                if (control.lockAe) set(CaptureRequest.CONTROL_AE_LOCK, true)
                if (control.lockAwb) set(CaptureRequest.CONTROL_AWB_LOCK, true)
            }
            setTag(tag)
            if (still && format == CapturePixelFormat.JPEG) {
                set(CaptureRequest.JPEG_ORIENTATION, rotation)
                set(CaptureRequest.JPEG_QUALITY, 100.toByte())
            }
        }.build()

    suspend fun capture(
        rotation: Int,
        control: FrameExposureControl? = null,
        flashTargetEv: Double? = null,
    ): CapturedPixelFrame = captureMutex.withLock {
        check(isReady) { "Camera session is not ready" }
        val active = checkNotNull(sessionRef.get())
        val metering = checkNotNull(lighting)
        if (metering.autoFlash) metering.setShotTargetEv(flashTargetEv)
        if (control != null && metering.autoFlash) {
            throw CaptureTransientFailure("Controlled multi-frame capture is unavailable with Auto flash")
        }
        if (control != null) validateControl(control)
        val transaction = PendingStill()
        var delivered: LeasedImage? = null
        var prepared: CapturedPixelFrame? = null
        var returned = false
        var controlledRepeating = false
        var controlledPreviewGeneration: Long? = null
        var precaptureTriggered = false
        try {
            val frame = withTimeout(12_000) {
                if (control == null) {
                    metering.prepare(await = { awaitOrFail(it) }) {
                        precaptureTriggered = true
                        active.capture(request(still = false, metering = metering, trigger = true), meteringCallback, handler)
                    }
                } else {
                    controlledRepeating = true
                    controlledPreviewGeneration = controlledPreviewFrames.controlledExposureStarted()
                    awaitControlledExposure(active, metering, control)
                }
                check(metering === lighting) { "Flash mode changed during capture. Try again." }
                synchronized(pendingLock) { check(pending == null); pending = transaction }
                // Metering stays active. capture() prioritizes the still; no stopRepeating/reopen is needed.
                val stillRequest = request(still = true, metering = metering, rotation = rotation, control = control)
                val submittedAtMs = SystemClock.elapsedRealtime()
                active.capture(stillRequest,
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                            synchronized(pendingLock) {
                                if (pending !== transaction) return
                                val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP)
                                if (timestamp == null) {
                                    transaction.signal.completeExceptionally(CaptureTransientFailure("Still result has no sensor timestamp; image discarded"))
                                } else {
                                    val flashNote = metering.describeFlashStatus()?.let { "; $it" }.orEmpty()
                                    transaction.notice = correction.describe(result) + "; " + ispQuality.describe(result) + flashNote
                                    transaction.metadata = captureMetadata(result, timestamp)
                                    transaction.matcher.expect(timestamp)
                                    transaction.completeIfMatched()
                                }
                            }
                        }
                        override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) {
                            transaction.signal.completeExceptionally(CaptureTransientFailure("Camera rejected $format still (reason ${f.reason})"))
                        }
                        override fun onCaptureBufferLost(s: CameraCaptureSession, r: CaptureRequest, target: android.view.Surface, frame: Long) {
                            if (target == pictureReader?.resource?.surface) transaction.signal.completeExceptionally(
                                CaptureTransientFailure("Camera lost the $format capture buffer (frame $frame)"))
                        }
                    }, handler)
                val received = awaitOrFail(transaction.signal).also { delivered = it }
                currentCoroutineContext().ensureActive()
                val exact = checkNotNull(resolution)
                if (!exact.matchesExactDimensions(received.image.width, received.image.height)) {
                    throw CaptureCapabilityFailure("$format returned ${received.image.width}×${received.image.height}, not ${exact.width}×${exact.height}")
                }
                val expectedFormat = if (format.isYuv) ImageFormat.YUV_420_888 else ImageFormat.JPEG
                if (received.image.format != expectedFormat) throw CaptureCapabilityFailure("Camera returned an unexpected pixel format")
                CapturedPixelFrame(received.image, null, exact, format, rotation,
                    transaction.notice + (physicalId?.let { "; W lens pinned (physical camera $it)" } ?: ""),
                    received::releaseLease, transaction.metadata,
                    captureTiming(submittedAtMs, transaction.bufferReadyAtMs,
                        transaction.metadata?.timestampNs, realtimeSensorClock, precaptureTriggered)
                ).also { prepared = it; delivered = null; transaction.transferred = true }
            }
            currentCoroutineContext().ensureActive()
            returned = true
            frame
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw CaptureTransientFailure("Persistent $format capture timed out; image discarded", e)
        } finally {
            synchronized(pendingLock) {
                if (pending === transaction) pending = null
                transaction.matcher.close()
                if (!transaction.transferred) transaction.signal.getCompletedOrNull()?.close()
            }
            delivered?.close()
            if (!returned) prepared?.close()
            if (controlledRepeating && alive.get() && sessionRef.get() === active && !previewPaused) {
                val latestLighting = lighting
                if (latestLighting != null) runCatching {
                    val restoreTag = RestoredPreviewTag(latestLighting, checkNotNull(controlledPreviewGeneration))
                    active.setRepeatingRequest(
                        request(still = false, metering = latestLighting, tag = restoreTag),
                        object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                                if (!alive.get() || r.tag !== restoreTag || restoreTag.metering !== lighting) return
                                controlledPreviewFrames.previewRestored(
                                    restoreTag.generation,
                                    result.get(CaptureResult.SENSOR_TIMESTAMP),
                                    result.get(CaptureResult.CONTROL_AE_STATE),
                                    SystemClock.elapsedRealtime(),
                                )
                                latestLighting.onResult(r, result)
                                resultHandler(result)
                            }
                        }, handler)
                }.onFailure { error ->
                    Log.w("RediScanCamera2", "Could not restore ordinary repeating controls", error)
                    problemHandler("Camera controls could not be restored after multi-frame capture")
                }
            }
            // Cancel an internal Auto precapture AE lock after failure or shutter, without changing torch state.
            if (precaptureTriggered && metering.autoFlash && isReady) runCatching {
                val cancel = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(checkNotNull(meteringReader).resource.surface)
                    metering.applyTo(this)
                    correction.applyTo(this)
                    ispQuality.applyTo(this, still = false)
                    set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_CANCEL)
                    setTag(metering)
                }.build()
                active.capture(cancel, meteringCallback, handler)
            }
        }
    }

    private fun validateControl(control: FrameExposureControl) {
        val capabilities = exposureCapabilities
        if (control.manualExposureNs != null) {
            val exposure = control.manualExposureNs
            val sensitivity = control.sensitivity
            val frameDuration = control.frameDurationNs
            if (!capabilities.manualSensor || exposure !in capabilities.minExposureNs..capabilities.maxExposureNs ||
                sensitivity == null || sensitivity !in capabilities.minSensitivity..capabilities.maxSensitivity ||
                frameDuration == null || frameDuration < exposure || frameDuration > capabilities.maxFrameDurationNs
            ) {
                throw CaptureCapabilityFailure("Requested manual exposure is outside the camera's supported range")
            }
        }
        if (control.compensation != 0 && control.compensation !in capabilities.compensationMin..capabilities.compensationMax) {
            throw CaptureCapabilityFailure("Requested exposure compensation is outside the camera's supported range")
        }
        if (control.lockAe && !capabilities.aeLock) throw CaptureCapabilityFailure("Camera does not support AE lock")
        if (control.lockAwb && !capabilities.awbLock) throw CaptureCapabilityFailure("Camera does not support AWB lock")
    }

    private suspend fun awaitControlledExposure(
        active: CameraCaptureSession,
        metering: CaptureFlashMetering,
        control: FrameExposureControl,
    ) {
        val gate = ControlledExposureConvergenceGate(control)
        val settled = CompletableDeferred<Unit>()
        val requestTag = ControlledRequestTag(metering)
        val controlledRequest = request(
            still = false,
            metering = metering,
            control = control,
            tag = requestTag,
        )
        val callback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                if (!alive.get() || r.tag !== requestTag || requestTag.metering !== lighting) return
                resultHandler(result)
                val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
                val sample = ControlledExposureSample(
                    frameNumber = result.frameNumber,
                    exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                    sensitivity = result.get(CaptureResult.SENSOR_SENSITIVITY),
                    frameDurationNs = result.get(CaptureResult.SENSOR_FRAME_DURATION),
                    compensation = result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION),
                    aeLocked = result.get(CaptureResult.CONTROL_AE_LOCK),
                    awbLocked = result.get(CaptureResult.CONTROL_AWB_LOCK),
                    afScanning = when (result.get(CaptureResult.CONTROL_AF_STATE)) {
                        CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN,
                        CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN -> true
                        else -> false
                    },
                    aeConverged = when (aeState) {
                        null,
                        CaptureResult.CONTROL_AE_STATE_CONVERGED,
                        CaptureResult.CONTROL_AE_STATE_LOCKED,
                        CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED -> true
                        else -> false
                    },
                )
                if (gate.observe(sample)) settled.complete(Unit)
            }
        }
        active.setRepeatingRequest(controlledRequest, callback, handler)
        try {
            withTimeout(CONTROLLED_EXPOSURE_TIMEOUT_MS) { awaitOrFail(settled) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw CaptureTransientFailure("Requested exposure controls did not settle within 1.5 seconds", e)
        }
    }

    suspend fun captureBurst(
        rotation: Int,
        controls: List<FrameExposureControl>,
    ): List<CapturedPixelFrame> {
        if (controls.isEmpty()) return emptyList()
        if (controls.size == 1) return listOf(capture(rotation, controls[0]))
        return captureMutex.withLock {
            check(isReady) { "Camera session is not ready" }
            val active = checkNotNull(sessionRef.get())
            val metering = checkNotNull(lighting)
            val batchControls = controls.take(PIXEL_PICTURE_MAX_IMAGES)
            val burst = PendingBurst(batchControls.size)
            val prepared = mutableListOf<CapturedPixelFrame>()
            var returned = false
            try {
                val frameList = withTimeout(4_500L) {
                    val requests = batchControls.mapIndexed { idx, ctrl ->
                        request(still = true, metering = metering, rotation = rotation, control = ctrl, tag = BurstSlotTag(idx))
                    }
                    synchronized(pendingLock) {
                        check(pending == null && pendingBurst == null)
                        pendingBurst = burst
                    }
                    val submittedAtMs = SystemClock.elapsedRealtime()
                    active.captureBurst(requests,
                        object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                                val slotIdx = (r.tag as? BurstSlotTag)?.index ?: return
                                synchronized(pendingLock) {
                                    if (pendingBurst !== burst) return
                                    val slot = burst.slots[slotIdx]
                                    val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP)
                                    if (timestamp == null) {
                                        slot.signal.completeExceptionally(CaptureTransientFailure("Burst result has no sensor timestamp; image discarded"))
                                    } else {
                                        val flashNote = metering.describeFlashStatus()?.let { "; $it" }.orEmpty()
                                        slot.notice = correction.describe(result) + "; " + ispQuality.describe(result) + flashNote
                                        slot.metadata = captureMetadata(result, timestamp)
                                        burst.expect(slotIdx, timestamp)
                                    }
                                }
                            }
                            override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) {
                                val slotIdx = (r.tag as? BurstSlotTag)?.index ?: return
                                burst.slots[slotIdx].signal.completeExceptionally(
                                    CaptureTransientFailure("Camera rejected $format burst frame (reason ${f.reason})"),
                                )
                            }
                            override fun onCaptureBufferLost(s: CameraCaptureSession, r: CaptureRequest, target: android.view.Surface, frame: Long) {
                                val slotIdx = (r.tag as? BurstSlotTag)?.index ?: return
                                if (target == pictureReader?.resource?.surface) {
                                    burst.slots[slotIdx].signal.completeExceptionally(
                                        CaptureTransientFailure("Camera lost the $format burst buffer (frame $frame)"),
                                    )
                                }
                            }
                        }, handler)
                    val exact = checkNotNull(resolution)
                    val expectedFormat = if (format.isYuv) ImageFormat.YUV_420_888 else ImageFormat.JPEG
                    for (slot in burst.slots) {
                        val received = awaitOrFail(slot.signal)
                        currentCoroutineContext().ensureActive()
                        if (!exact.matchesExactDimensions(received.image.width, received.image.height)) {
                            received.close()
                            throw CaptureCapabilityFailure("$format returned ${received.image.width}×${received.image.height}, not ${exact.width}×${exact.height}")
                        }
                        if (received.image.format != expectedFormat) {
                            received.close()
                            throw CaptureCapabilityFailure("Camera returned an unexpected pixel format")
                        }
                        prepared += CapturedPixelFrame(
                            received.image, null, exact, format, rotation,
                            slot.notice + (physicalId?.let { "; W lens pinned (physical camera $it)" } ?: ""),
                            received::releaseLease, slot.metadata,
                            captureTiming(
                                submittedAtMs, slot.bufferReadyAtMs,
                                slot.metadata?.timestampNs, realtimeSensorClock, false,
                            ),
                        )
                        slot.transferred = true
                    }
                    prepared
                }
                currentCoroutineContext().ensureActive()
                returned = true
                frameList
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                throw CaptureTransientFailure("Persistent $format burst capture timed out; images discarded", e)
            } finally {
                synchronized(pendingLock) {
                    if (pendingBurst === burst) pendingBurst = null
                    burst.close()
                }
                if (!returned) prepared.forEach { it.close() }
            }
        }
    }

    private fun captureMetadata(result: TotalCaptureResult, timestampNs: Long): CaptureFrameMetadata = CaptureFrameMetadata(
        timestampNs = timestampNs,
        exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
        sensitivity = result.get(CaptureResult.SENSOR_SENSITIVITY),
        frameDurationNs = result.get(CaptureResult.SENSOR_FRAME_DURATION),
        physicalCameraId = if (Build.VERSION.SDK_INT >= 28) {
            result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: physicalId
        } else physicalId,
        focalLength = result.get(CaptureResult.LENS_FOCAL_LENGTH)
            ?: characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull(),
    )

    /** Initiate shutdown immediately; retained image leases keep readers alive through staging. */
    fun close() {
        if (!alive.compareAndSet(true, false)) return
        onEvent("sessionClosed", "${resolution?.width ?: 0}x${resolution?.height ?: 0}")
        previewPaused = false
        failed.completeExceptionally(CaptureTransientFailure("Camera session closed"))
        synchronized(pendingLock) {
            pending?.matcher?.close(); pending = null
            pendingBurst?.close(); pendingBurst = null
        }
        runCatching { sessionRef.getAndSet(null)?.close() }
        runCatching { deviceRef.getAndSet(null)?.close() }
        runCatching { meteringReader?.close() }
        runCatching { pictureReader?.close() }
        previewWorker.quitSafely()
        if (!openSubmitted || deviceClosed.isCompleted) {
            worker.quitSafely()
        }
    }

    suspend fun closeAndAwait() {
        close()
        withContext(NonCancellable) {
            try {
                if (openSubmitted) {
                    check(withTimeoutOrNull(5_000) { deviceClosed.await(); true } == true) {
                        "Camera did not close in time"
                    }
                }
            } finally {
                worker.quitSafely()
            }
            withContext(Dispatchers.IO) {
                worker.join(5_000)
                check(!worker.isAlive) { "Camera callback worker did not stop in time" }
                previewWorker.join(5_000)
                check(!previewWorker.isAlive) { "Camera preview worker did not stop in time" }
            }
        }
    }

    private class PendingStill {
        val matcher = StillFrameMatcher<LeasedImage>()
        val signal = CompletableDeferred<LeasedImage>()
        var notice = "Lens correction: result unavailable"
        var metadata: CaptureFrameMetadata? = null
        var bufferReadyAtMs = 0L
        var transferred = false
        fun completeIfMatched() {
            if (signal.isCompleted) return
            matcher.take()?.let {
                bufferReadyAtMs = SystemClock.elapsedRealtime()
                if (!signal.complete(it)) it.close()
            }
        }
    }

    private class BurstSlotTag(val index: Int)

    private class PendingBurst(count: Int) : AutoCloseable {
        class Slot {
            var expectedTimestamp: Long? = null
            val signal = CompletableDeferred<LeasedImage>()
            var notice = "Lens correction: result unavailable"
            var metadata: CaptureFrameMetadata? = null
            var bufferReadyAtMs = 0L
            var transferred = false
        }

        val slots = List(count) { Slot() }
        private val retained = LinkedHashMap<Long, LeasedImage>()
        private var closed = false

        fun offerImage(timestamp: Long, image: LeasedImage) {
            if (closed) {
                image.close()
                return
            }
            val matching = slots.firstOrNull { it.expectedTimestamp == timestamp && !it.signal.isCompleted }
            if (matching != null) {
                matching.bufferReadyAtMs = SystemClock.elapsedRealtime()
                if (!matching.signal.complete(image)) image.close()
                return
            }
            val prev = retained.put(timestamp, image)
            prev?.close()
            if (retained.size > countSlotsLimit()) {
                val oldest = retained.entries.iterator()
                if (oldest.hasNext()) {
                    oldest.next().value.close()
                    oldest.remove()
                }
            }
        }

        private fun countSlotsLimit(): Int = slots.size + 2

        fun expect(slotIndex: Int, timestamp: Long) {
            if (closed) return
            val slot = slots[slotIndex]
            slot.expectedTimestamp = timestamp
            val matched = retained.remove(timestamp)
            if (matched != null && !slot.signal.isCompleted) {
                slot.bufferReadyAtMs = SystemClock.elapsedRealtime()
                if (!slot.signal.complete(matched)) matched.close()
            }
        }

        fun failAll(error: Throwable) {
            slots.forEach { it.signal.completeExceptionally(error) }
        }

        override fun close() {
            if (closed) return
            closed = true
            retained.values.forEach { it.close() }
            retained.clear()
            slots.forEach { slot ->
                if (!slot.transferred) slot.signal.getCompletedOrNull()?.close()
            }
        }
    }

    private class ControlledRequestTag(val metering: CaptureFlashMetering)
    private class RestoredPreviewTag(val metering: CaptureFlashMetering, val generation: Long)

    private class LeasedImage(val image: Image, private val lease: AutoCloseable) : AutoCloseable {
        private val closed = AtomicBoolean(false)
        fun releaseLease() { if (closed.compareAndSet(false, true)) lease.close() }
        override fun close() { if (closed.compareAndSet(false, true)) try { image.close() } finally { lease.close() } }
    }

    class MeteringFrame(
        val image: Image,
        private val lease: AutoCloseable,
        val displayAllowed: Boolean,
    ) : AutoCloseable {
        private val closed = AtomicBoolean(false)
        override fun close() { if (closed.compareAndSet(false, true)) try { image.close() } finally { lease.close() } }
    }

    private class TransientCameraInUseException(message: String, cause: Throwable? = null) : Exception(message, cause)

    companion object {
        private const val CONTROLLED_EXPOSURE_TIMEOUT_MS = 1_500L
        private val CAMERA_IN_USE_BACKOFF_MS = longArrayOf(250L, 500L, 750L)

        suspend fun open(manager: CameraManager, id: String, onFrame: (MeteringFrame) -> Boolean,
            onResult: (TotalCaptureResult) -> Unit, onProblem: (String) -> Unit,
            onEvent: (String, String) -> Unit = { _, _ -> },
            initialPreviewSize: CapturePreviewSize? = null,
            initialPictureSize: CaptureResolution? = null,
            initialImageFormat: Int? = null): PersistentCameraSession {
            val characteristics = withContext(Dispatchers.IO) { manager.getCameraCharacteristics(id) }
            var attempt = 0
            while (true) {
                val engine = PersistentCameraSession(characteristics, onFrame, onResult, onProblem, onEvent)
                try {
                    coroutineScope {
                        val meterDeferred = if (initialPreviewSize != null && initialPictureSize != null && initialImageFormat != null) {
                            async(Dispatchers.IO) {
                                CaptureReaderLifetime(ImageReader.newInstance(
                                    initialPreviewSize.width, initialPreviewSize.height,
                                    ImageFormat.YUV_420_888, PIXEL_METERING_MAX_IMAGES,
                                ))
                            }
                        } else null
                        val pictureDeferred = if (initialPreviewSize != null && initialPictureSize != null && initialImageFormat != null) {
                            async(Dispatchers.IO) {
                                CaptureReaderLifetime(ImageReader.newInstance(
                                    initialPictureSize.width, initialPictureSize.height,
                                    initialImageFormat, PIXEL_PICTURE_MAX_IMAGES,
                                ))
                            }
                        } else null
                        try {
                            try {
                                onEvent("openCamera", "id=$id attempt=${attempt + 1}")
                                withContext(Dispatchers.IO) {
                                    manager.openCamera(id, object : CameraDevice.StateCallback() {
                                        override fun onOpened(camera: CameraDevice) {
                                            onEvent("onOpened", "id=$id")
                                            engine.deviceRef.set(camera)
                                            if (!engine.alive.get() || !engine.opened.complete(camera)) camera.close()
                                        }
                                        override fun onDisconnected(camera: CameraDevice) {
                                            onEvent("onDisconnected", "id=$id")
                                            camera.close()
                                            engine.fail("Camera disconnected")
                                        }
                                        override fun onError(camera: CameraDevice, error: Int) {
                                            onEvent("onError", "id=$id error=$error")
                                            camera.close()
                                            if (error == CameraDevice.StateCallback.ERROR_CAMERA_IN_USE ||
                                                error == CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE
                                            ) {
                                                engine.opened.completeExceptionally(TransientCameraInUseException("Camera error $error"))
                                                engine.alive.set(false)
                                            } else {
                                                engine.fail("Camera error $error")
                                            }
                                        }
                                        override fun onClosed(camera: CameraDevice) {
                                            engine.deviceClosed.complete(Unit)
                                            if (!engine.alive.get()) engine.worker.quitSafely()
                                        }
                                    }, engine.handler)
                                }
                            } catch (e: CameraAccessException) {
                                if (e.reason == CameraAccessException.CAMERA_IN_USE ||
                                    e.reason == CameraAccessException.MAX_CAMERAS_IN_USE
                                ) {
                                    throw TransientCameraInUseException(e.message ?: "Camera in use (${e.reason})", e)
                                }
                                throw e
                            }
                            engine.openSubmitted = true
                            withTimeout(6_000) { engine.awaitOrFail(engine.opened) }
                        } finally {
                            // Always collect/close preallocated readers whether open succeeded, failed, or timed out.
                            val m = meterDeferred?.let { d ->
                                d.getCompletedOrNull()
                                    ?: if (engine.alive.get()) runCatching { d.await() }.getOrNull()
                                    else { d.cancel(); null }
                            }
                            val p = pictureDeferred?.let { d ->
                                d.getCompletedOrNull()
                                    ?: if (engine.alive.get()) runCatching { d.await() }.getOrNull()
                                    else { d.cancel(); null }
                            }
                            if (engine.alive.get() && m != null && p != null) {
                                engine.meteringReader = m
                                engine.pictureReader = p
                                engine.preallocatedPreviewSize = initialPreviewSize
                                engine.preallocatedPictureSize = initialPictureSize
                                engine.preallocatedImageFormat = initialImageFormat
                            } else {
                                runCatching { m?.close() }
                                runCatching { p?.close() }
                            }
                        }
                    }
                    return engine
                } catch (e: CancellationException) {
                    try { engine.closeAndAwait() } catch (cleanup: Throwable) { e.addSuppressed(cleanup) }
                    throw e
                } catch (e: TransientCameraInUseException) {
                    try { engine.closeAndAwait() } catch (cleanup: Throwable) { e.addSuppressed(cleanup) }
                    if (attempt >= CAMERA_IN_USE_BACKOFF_MS.size) throw e
                    delay(CAMERA_IN_USE_BACKOFF_MS[attempt++])
                } catch (e: Throwable) {
                    try { engine.closeAndAwait() } catch (cleanup: Throwable) { e.addSuppressed(cleanup) }
                    throw e
                }
            }
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun <T> Deferred<T>.getCompletedOrNull(): T? =
    if (isCompleted && !isCancelled) runCatching { getCompleted() }.getOrNull() else null
