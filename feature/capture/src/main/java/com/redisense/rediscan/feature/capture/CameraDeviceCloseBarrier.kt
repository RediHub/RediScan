package com.redisense.rediscan.feature.capture

import java.util.IdentityHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Observes raw device callbacks only. Never closes or submits requests to CameraX's device. */
internal class CameraDeviceCloseBarrier<T : Any>(private val timeoutMillis: Long = 5_000) {
    private val lock = Any()
    private val firstOpened = CompletableDeferred<Unit>()
    private val devices = IdentityHashMap<T, CompletableDeferred<Unit>>()

    fun onOpened(device: T) = synchronized(lock) {
        if (!devices.containsKey(device)) devices[device] = CompletableDeferred()
        firstOpened.complete(Unit)
        Unit
    }

    fun onClosed(device: T) = synchronized(lock) {
        // An old/unknown device cannot confirm closure of a newer device with the same ID.
        // A controller-lifetime observer must not retain closed CameraDevice objects.
        devices.remove(device)?.complete(Unit)
        Unit
    }

    internal val trackedDeviceCount: Int get() = synchronized(lock) { devices.size }

    suspend fun releaseAndAwait(release: suspend () -> Unit) {
        currentCoroutineContext().ensureActive()
        if (withTimeoutOrNull(timeoutMillis) { firstOpened.await(); true } != true) {
            throw CaptureTransientFailure("CameraX raw onOpened was not observed; no experimental photo was submitted")
        }
        val pending = synchronized(lock) { devices.values.filterNot { it.isCompleted } }
        if (pending.isEmpty()) {
            throw CaptureTransientFailure("CameraX raw device was already closed before release; no experimental photo was submitted")
        }
        currentCoroutineContext().ensureActive()
        release()
        if (withTimeoutOrNull(timeoutMillis) { pending.forEach { it.await() }; true } != true) {
            throw CaptureTransientFailure("CameraX actual CameraDevice.onClosed was not observed after unbind; no experimental photo was submitted")
        }
        currentCoroutineContext().ensureActive()
        if (synchronized(lock) { devices.values.any { !it.isCompleted } }) {
            throw CaptureTransientFailure("CameraX opened another raw device during release; no experimental photo was submitted")
        }
    }
}

/** Passive observation starts at the first bind, including normal-resolution previews. */
internal fun observePreviewDeviceClosure(
    diagnosticEnabled: Boolean,
    samsungStreamsEnabled: Boolean,
    pixelCaptureEnabled: Boolean,
    isSamsung: Boolean,
    sdkInt: Int,
): Boolean = diagnosticEnabled && samsungStreamsEnabled && pixelCaptureEnabled && isSamsung && sdkInt >= 33

/** The caller supplies a mode already gated by Samsung manufacturer/API/build capability. */
internal fun verify50DeviceClosure(mode: CaptureResolution?, diagnosticEnabled: Boolean): Boolean =
    diagnosticEnabled && mode != null && mode.vendorOnly && mode.width > 0 && mode.height > 0 &&
        mode.label == "50M" && mode.pixelCount <= MAX_JPEG_FREE_CAPTURE_PIXELS
