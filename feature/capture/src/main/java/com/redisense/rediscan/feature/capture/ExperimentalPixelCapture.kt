package com.redisense.rediscan.feature.capture

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * JPEG-free one-shot experiment. Public sizes or separately gated Samsung YUV
 * declarations determine eligibility; a declaration is not a successful capture.
 * The caller releases/restores CameraX and owns fallback policy. Acquisition returns
 * an owned image/reader pair after closing the camera. Processing and lossless staging
 * run only after preview restoration; PNG is temporary, never the saved-page format.
 */
internal object ExperimentalPixelCapture {
    @SuppressLint("MissingPermission", "NewApi") // Caller gates API33+, permission, build and user opt-in.
    suspend fun acquire(
        manager: CameraManager,
        logicalId: String,
        resolution: CaptureResolution,
        format: CapturePixelFormat,
        rotationDegrees: Int,
        flashMode: FlashMode,
        physicalCameraId: String? = null,
    ): CapturedPixelFrame {
        check(BuildConfig.EXPERIMENTAL_PIXEL_CAPTURE && Build.VERSION.SDK_INT >= 33)
        check(format != CapturePixelFormat.JPEG && resolution.pixelCount <= MAX_JPEG_FREE_CAPTURE_PIXELS)
        if (format.samsungStreamUseCase != 0L) {
            check(BuildConfig.EXPERIMENTAL_SAMSUNG_STREAMS && Build.MANUFACTURER.equals("samsung", true) &&
                resolution.label in listOf("24M", "50M")) { "Samsung YUV experiment is not enabled" }
        }
        if (format == CapturePixelFormat.SAMSUNG_YUV_SESSION_PROBE) {
            check(BuildConfig.DIAGNOSTIC_A55_YUV_SESSION_PROBE && Build.MODEL == "SM-A556E" &&
                resolution.width == 8160 && resolution.height == 6120 && logicalId in manager.cameraIdList) {
                "A55 public-camera YUV session probe is not enabled"
            }
        }
        require(physicalCameraId == null || physicalCameraId in manager.getCameraCharacteristics(logicalId).physicalCameraIds) {
            "The capture lens must belong to the selected public logical camera"
        }
        val imageFormat = if (format.isYuv) ImageFormat.YUV_420_888 else ImageFormat.HEIC
        val correction = CameraLensCorrection.forCamera(manager.getCameraCharacteristics(logicalId))
        val flashMetering = CaptureFlashMetering(flashMode, manager.getCameraCharacteristics(logicalId))
        val thread = HandlerThread("RediScanPixelCapture").apply { start() }
        val handler = Handler(thread.looper)
        val stateHandler = Handler(Looper.getMainLooper())
        val executor = Executor { task -> stateHandler.post(task) }
        val alive = AtomicBoolean(true)
        val failure = CompletableDeferred<Nothing>()
        val opened = CompletableDeferred<CameraDevice>()
        val closed = CompletableDeferred<Unit>()
        val everOpened = AtomicBoolean(false)
        val configured = CompletableDeferred<CameraCaptureSession>()
        val available = CompletableDeferred<Image>()
        val captured = CompletableDeferred<Unit>()
        val meteringDrain = CaptureMeteringDrain()
        val device = AtomicReference<CameraDevice>()
        val session = AtomicReference<CameraCaptureSession>()
        val retainedImage = AtomicReference<Image>()
        var pictureReader: ImageReader? = null
        var meteringReader: ImageReader? = null
        var transferred = false
        var correctionNotice = "Lens correction: result unavailable"
        fun fail(message: String, cause: Throwable? = null, capability: Boolean = false) {
            if (alive.get()) failure.completeExceptionally(
                if (capability) CaptureCapabilityFailure(message, cause) else CaptureTransientFailure(message, cause))
        }
        suspend fun <T> awaitOrFail(result: CompletableDeferred<T>): T = select {
            result.onAwait { it }
            failure.onAwait { it }
        }
        try {
            val image = withTimeout(18_000) {
                val picture = ImageReader.newInstance(resolution.width, resolution.height, imageFormat, PIXEL_PICTURE_MAX_IMAGES)
                    .also { pictureReader = it }
                val metering = ImageReader.newInstance(PIXEL_METERING_WIDTH, PIXEL_METERING_HEIGHT, ImageFormat.YUV_420_888, PIXEL_METERING_MAX_IMAGES)
                    .also { meteringReader = it }
                metering.setOnImageAvailableListener({ reader ->
                    runCatching { reader.acquireLatestImage()?.close() }
                }, handler)
                picture.setOnImageAvailableListener({ reader ->
                    if (!alive.get()) return@setOnImageAvailableListener
                    try {
                        val received = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                        if (!retainedImage.compareAndSet(null, received)) {
                            received.close()
                            return@setOnImageAvailableListener
                        }
                        if (!resolution.matchesExactDimensions(received.width, received.height)) throw CaptureCapabilityFailure(
                            "$format returned ${received.width}×${received.height}, not ${resolution.width}×${resolution.height}")
                        if (received.format != imageFormat) throw CaptureCapabilityFailure("Camera returned an unexpected pixel format")
                        if (!available.complete(received)) retainedImage.getAndSet(null)?.close()
                    } catch (e: Exception) { fail("Could not receive $format capture: ${e.message}", e, e is CaptureCapabilityFailure) }
                }, handler)
                manager.openCamera(logicalId, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        everOpened.set(true)
                        device.set(camera)
                        if (!alive.get() || !opened.complete(camera)) camera.close()
                    }
                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        fail("Camera disconnected during $format capture")
                    }
                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        fail("Camera rejected $format capture (error $error)")
                    }
                    override fun onClosed(camera: CameraDevice) { closed.complete(Unit) }
                }, stateHandler)
                val activeDevice = awaitOrFail(opened)
                // High-resolution outputs use the same declared W member as compatibility
                // and framing. The logical device remains the only camera opened.
                // Public YUV/HEIC sizes do not establish support for Samsung's
                // proprietary JPEG picture-use-case flag. Do not transfer that flag.
                // Only independently declared Samsung YUV candidates use the
                // options observed on Samsung Camera's uncompressed streams.
                // The separate A55 diagnostic is query-only until the selected
                // public camera confirms support for this exact combination.
                val sessionConfiguration = pixelSessionConfiguration(metering, picture, format, executor,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            session.set(s)
                            if (!alive.get() || !configured.complete(s)) s.close()
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) {
                            s.close()
                            // Configuration can fail from resource pressure or device state,
                            // not just unsupported formats. Do not permanently cache it.
                            fail("Camera could not configure the exact-size $format stream combination")
                        }
                    }, physicalCameraId,
                )
                if (format == CapturePixelFormat.SAMSUNG_YUV_SESSION_PROBE) {
                    withContext(Dispatchers.IO) {
                        val probeContext = currentCoroutineContext()
                        configurePixelSession(format,
                            querySupported = { activeDevice.isSessionConfigurationSupported(sessionConfiguration) },
                            configure = {
                                probeContext.ensureActive()
                                activeDevice.createCaptureSession(sessionConfiguration)
                            })
                    }
                } else {
                    activeDevice.createCaptureSession(sessionConfiguration)
                }
                val activeSession = awaitOrFail(configured)
                fun request(template: Int, still: Boolean, precapture: Boolean = false) = activeDevice.createCaptureRequest(template).apply {
                    addTarget(if (still) picture.surface else metering.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    correction.applyTo(this)
                    set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    flashMetering.applyTo(this, precapture)
                    if (still && format == CapturePixelFormat.HEIC) {
                        set(CaptureRequest.JPEG_ORIENTATION, rotationDegrees)
                        set(CaptureRequest.JPEG_QUALITY, 100.toByte())
                    }
                }.build()
                val meteringCallback = object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                        flashMetering.onResult(r, result)
                    }
                    override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) {
                        // Draining preview requests may fail during sensor-mode changes;
                        // those old requests are not the high-resolution still.
                        if (!meteringDrain.isStopping) fail("$format metering failed (reason ${f.reason})")
                    }
                    override fun onCaptureSequenceCompleted(s: CameraCaptureSession, sequenceId: Int, frameNumber: Long) {
                        meteringDrain.onSequenceFinished()
                    }
                    override fun onCaptureSequenceAborted(s: CameraCaptureSession, sequenceId: Int) {
                        meteringDrain.onSequenceFinished()
                    }
                }
                activeSession.setRepeatingRequest(request(CameraDevice.TEMPLATE_PREVIEW, false), meteringCallback, handler)
                flashMetering.prepare(await = { awaitOrFail(it) }) {
                    activeSession.capture(request(CameraDevice.TEMPLATE_PREVIEW, false, precapture = true),
                        meteringCallback, handler)
                }
                prepareMeteringForStill(meteringWithFlash(captureMeteringPolicy(resolution,
                    samsungVendorStream = format.samsungStreamUseCase != 0L,
                    diagnosticEnabled = BuildConfig.DIAGNOSTIC_CONTINUOUS_50_METERING), flashMetering.torch || flashMetering.autoFlash),
                    meteringDrain) { activeSession.stopRepeating() }
                if (failure.isCompleted) awaitOrFail(failure)
                activeSession.capture(request(CameraDevice.TEMPLATE_STILL_CAPTURE, true),
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                            correctionNotice = correction.describe(result)
                            captured.complete(Unit)
                        }
                        override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) {
                            fail("Camera rejected $format capture (reason ${f.reason})")
                        }
                        override fun onCaptureBufferLost(s: CameraCaptureSession, r: CaptureRequest, target: android.view.Surface, frameNumber: Long) {
                            if (target == picture.surface) fail("Camera lost the $format capture buffer (frame $frameNumber)")
                        }
                    }, handler)
                val received = awaitOrFail(available)
                awaitOrFail(captured)
                if (failure.isCompleted) awaitOrFail(failure)
                received
            }
            // Only the image and its reader cross the stage boundary. Closing the camera
            // does not invalidate an acquired Image, but closing its ImageReader does.
            // No full-resolution RGB allocation or PNG compression happens while preview
            // is suspended. The caller must close this frame, including on cancellation.
            val frame = CapturedPixelFrame(image, checkNotNull(pictureReader), resolution,
                format, rotationDegrees, correctionNotice +
                    (physicalCameraId?.let { "; W lens pinned (physical camera $it)" } ?: ""))
            transferred = true
            return frame
        } catch (e: OutOfMemoryError) {
            throw IllegalStateException("Insufficient memory for full-resolution $format capture", e)
        } catch (e: TimeoutCancellationException) {
            // Only our bounded experiment is recoverable. Caller lifecycle/navigation
            // cancellation must propagate rather than taking a fallback photo.
            currentCoroutineContext().ensureActive()
            throw CaptureTransientFailure("$format acquisition timed out; trying the existing capture path", e)
        } finally {
            alive.set(false)
            runCatching { session.getAndSet(null)?.close() }
            configured.cancel()
            runCatching { device.getAndSet(null)?.close() }
            opened.cancel()
            available.cancel()
            if (!transferred) {
                runCatching { retainedImage.getAndSet(null)?.close() }
                runCatching { pictureReader?.close() }
            }
            runCatching { meteringReader?.close() }
            thread.quitSafely()
            if (everOpened.get()) withContext(NonCancellable) {
                withTimeoutOrNull(2_500) { closed.await() }
            }
        }
    }

    suspend fun stage(frame: CapturedPixelFrame, outputFile: File): File {
        try {
            return withTimeout(90_000) {
                if (frame.format.isYuv) YuvCaptureStager.stage(frame.image, frame.rotationDegrees, outputFile)
                else stageHeic(frame.image, frame.resolution, frame.rotationDegrees, outputFile)
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            // A shutter already succeeded. Processing failure must not trigger a second
            // photo or poison the format-support cache.
            throw IllegalStateException("Captured image preparation timed out; no second photo was taken", e)
        } catch (e: OutOfMemoryError) {
            throw IllegalStateException("Insufficient memory to prepare the captured image; no second photo was taken", e)
        }
    }

    private suspend fun stageHeic(image: Image, resolution: CaptureResolution, rotation: Int, output: File): File =
        withContext(Dispatchers.IO) {
            val source = File.createTempFile("rediscan_camera_", ".heic", output.parentFile)
            var bitmap: Bitmap? = null
            try {
                val buffer = image.planes.single().buffer
                check(buffer.remaining() in 1..64 * 1024 * 1024) { "Invalid camera HEIC size" }
                val chunk = ByteArray(64 * 1024)
                source.outputStream().use { stream ->
                    while (buffer.hasRemaining()) {
                        currentCoroutineContext().ensureActive()
                        val size = minOf(buffer.remaining(), chunk.size)
                        buffer.get(chunk, 0, size)
                        stream.write(chunk, 0, size)
                    }
                }
                val upright = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                }.also { bitmap = it }
                val swapped = rotation == 90 || rotation == 270
                check(upright.width == (if (swapped) resolution.height else resolution.width) &&
                    upright.height == (if (swapped) resolution.width else resolution.height)) {
                    "Camera HEIC orientation/dimensions do not match the requested capture"
                }
                currentCoroutineContext().ensureActive()
                if (output.extension.equals("rgba", ignoreCase = true)) {
                    StagedImageIO.writeStagedRgba(upright, output)
                } else {
                    output.outputStream().use { check(upright.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    currentCoroutineContext().ensureActive()
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(output.path, bounds)
                    check(bounds.outWidth == upright.width && bounds.outHeight == upright.height && bounds.outMimeType == "image/png")
                }
                output
            } finally {
                bitmap?.recycle()
                source.delete()
            }
        }
}

/** Single full-resolution buffer owner; no concurrent captures retain unbounded images. */
internal class CapturedPixelFrame(
    val image: Image,
    private val reader: ImageReader?,
    val resolution: CaptureResolution,
    val format: CapturePixelFormat,
    val rotationDegrees: Int,
    val correctionNotice: String,
    private val releaseReaderLease: () -> Unit = {},
    val metadata: CaptureFrameMetadata? = null,
    val timing: CaptureTiming? = null,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            try { image.close() } finally {
                try { reader?.close() } finally { releaseReaderLease() }
            }
        }
    }
}
