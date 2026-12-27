package com.redisense.rediscan.feature.capture

import android.annotation.SuppressLint
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Owns a temporary camera for queries/configuration only. No requests, preview or images are produced. */
@SuppressLint("MissingPermission", "NewApi") // User-triggered test requires CAMERA permission and API 33+.
internal object HeadlessYuvCameraTest {
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executor { handler.post(it) }

    suspend fun <T> withCamera(manager: CameraManager, cameraId: String, block: suspend (CameraDevice) -> T): T {
        val alive = AtomicBoolean(true)
        val device = AtomicReference<CameraDevice>()
        val opened = CompletableDeferred<CameraDevice>()
        val closed = CompletableDeferred<Unit>()
        val failed = CompletableDeferred<Nothing>()
        var openSubmitted = false
        try {
            currentCoroutineContext().ensureActive()
            manager.openCamera(cameraId, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    device.set(camera)
                    if (!alive.get() || !opened.complete(camera)) camera.close()
                }
                override fun onDisconnected(camera: CameraDevice) {
                    device.set(camera)
                    camera.close()
                    failed.completeExceptionally(CaptureTransientFailure("Camera disconnected during compatibility test"))
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    device.set(camera)
                    camera.close()
                    failed.completeExceptionally(CaptureTransientFailure("Camera unavailable during compatibility test (error $error)"))
                }
                override fun onClosed(camera: CameraDevice) { closed.complete(Unit) }
            })
            openSubmitted = true
            val active = withTimeout(6_000) { select<CameraDevice> { opened.onAwait { it }; failed.onAwait { it } } }
            return block(active)
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw CaptureTransientFailure("Camera open timed out during compatibility test", e)
        } finally {
            alive.set(false)
            withContext(NonCancellable) {
                device.get()?.close()
                if (openSubmitted && withTimeoutOrNull(5_000) { closed.await(); true } != true) {
                    throw CaptureTransientFailure("Camera closure did not finish after compatibility test. Reopen Settings to retry.")
                }
            }
        }
    }

    suspend fun configure(device: CameraDevice, route: YuvCaptureRoute) {
        val alive = AtomicBoolean(true)
        val session = AtomicReference<CameraCaptureSession>()
        val configured = CompletableDeferred<Unit>()
        val sessionClosed = CompletableDeferred<Unit>()
        val failed = CompletableDeferred<Nothing>()
        val metering = ImageReader.newInstance(PIXEL_METERING_WIDTH, PIXEL_METERING_HEIGHT, ImageFormat.YUV_420_888, PIXEL_METERING_MAX_IMAGES)
        var picture: ImageReader? = null
        try {
            picture = ImageReader.newInstance(route.resolution.width, route.resolution.height, ImageFormat.YUV_420_888, PIXEL_PICTURE_MAX_IMAGES)
            val configuration = pixelSessionConfiguration(metering, picture, route.format, executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session.set(s)
                        if (!alive.get()) s.close() else configured.complete(Unit)
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        session.set(s)
                        s.close()
                        failed.completeExceptionally(CaptureTransientFailure("Camera could not configure this YUV stream combination"))
                    }
                    override fun onClosed(s: CameraCaptureSession) { sessionClosed.complete(Unit) }
                }, route.physicalCameraId)
            currentCoroutineContext().ensureActive()
            device.createCaptureSession(configuration)
            withTimeout(8_000) { select<Unit> { configured.onAwait { it }; failed.onAwait { it } } }
        } catch (e: TimeoutCancellationException) {
            device.close()
            currentCoroutineContext().ensureActive()
            throw CaptureTransientFailure("YUV configuration test timed out", e)
        } catch (e: Exception) {
            // Closing the owned device also handles a late onConfigured after cancellation/timeout.
            device.close()
            throw e
        } finally {
            alive.set(false)
            withContext(NonCancellable) {
                try {
                    session.get()?.close()
                    if (session.get() != null && withTimeoutOrNull(3_000) { sessionClosed.await(); true } != true) {
                        device.close()
                        throw CaptureTransientFailure("YUV test session did not close in time")
                    }
                } finally {
                    picture?.close()
                    metering.close()
                }
            }
        }
    }
}
