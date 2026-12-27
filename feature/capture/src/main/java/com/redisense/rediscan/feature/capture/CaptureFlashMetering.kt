package com.redisense.rediscan.feature.capture

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/** Shared by owned YUV/HEIC and vendor JPEG sessions; never fire a still through an unsettled flash gate. */
internal class CaptureFlashMetering(mode: FlashMode, characteristics: CameraCharacteristics) {
    private val plan = captureFlashPlan(mode, characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
        (characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: intArrayOf()))
    val torch = plan.torch
    val autoFlash = plan.autoFlash
    val alwaysFlash = plan.alwaysFlash
    private val maxFlashStrength: Int = if (Build.VERSION.SDK_INT >= 33) {
        characteristics.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
    } else 1
    private val defaultFlashStrength: Int = if (Build.VERSION.SDK_INT >= 33) {
        characteristics.get(CameraCharacteristics.FLASH_INFO_STRENGTH_DEFAULT_LEVEL) ?: maxFlashStrength
    } else 1
    private val supportsFlashStrengthKey: Boolean = Build.VERSION.SDK_INT >= 35 &&
        maxFlashStrength > 1 &&
        characteristics.availableCaptureRequestKeys.contains(CaptureRequest.FLASH_STRENGTH_LEVEL)
    private val aeCompStep = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
    private val aeCompRange = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
    @Volatile private var activeTargetEv: Double = DEFAULT_FLASH_PAPER_EV
    @Volatile private var activeExposureCompSteps: Int = stepsForEv(DEFAULT_FLASH_PAPER_EV)
    @Volatile private var activeFlashStrength: Int? = null
    private val lock = Any()
    private val gate = CaptureExposureGate(torch, autoFlash, SystemClock.elapsedRealtime())
    private var ready = CompletableDeferred<Unit>()
    private val realtimeSensorClock = characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
        CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
    private var latestSample: ExposureSample? = null
    private var latestSensorElapsedMs: Long? = null

    private fun stepsForEv(targetEv: Double): Int {
        if (!autoFlash) return 0
        val step = aeCompStep ?: return 0
        val range = aeCompRange ?: return 0
        return computeExposureCompensationSteps(
            targetEv = targetEv,
            stepNumerator = step.numerator,
            stepDenominator = step.denominator,
            minStep = range.lower,
            maxStep = range.upper,
        )
    }

    fun setShotTargetEv(targetEv: Double?) {
        val ev = (targetEv ?: DEFAULT_FLASH_PAPER_EV).coerceIn(0.0, 1.0)
        activeTargetEv = ev
        activeExposureCompSteps = stepsForEv(ev)
    }

    fun applyTo(builder: CaptureRequest.Builder, trigger: Boolean = false) {
        builder.set(CaptureRequest.CONTROL_AE_MODE, plan.aeMode)
        builder.set(CaptureRequest.FLASH_MODE, plan.flashMode)
        builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, if (autoFlash) activeExposureCompSteps else 0)
        builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, if (trigger)
            CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START else CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE)
        if (autoFlash && supportsFlashStrengthKey && Build.VERSION.SDK_INT >= 35) {
            val level = activeFlashStrength ?: computeCurrentFlashStrength()
            runCatching { builder.set(CaptureRequest.FLASH_STRENGTH_LEVEL, level) }
        }
    }

    private fun computeCurrentFlashStrength(): Int {
        val sample = synchronized(lock) { latestSample }
        return computeAdaptiveFlashStrength(
            exposureNs = sample?.exposureNs,
            sensitivity = sample?.sensitivity,
            maxLevel = maxFlashStrength,
            defaultLevel = defaultFlashStrength,
        )
    }

    fun describeFlashStatus(): String? {
        if (!autoFlash) return null
        val modeLabel = if (alwaysFlash) "always" else "auto"
        val evLabel = String.format(java.util.Locale.US, ", auto +%.1fEV", activeTargetEv)
        val lvl = activeFlashStrength
        return if (supportsFlashStrengthKey && lvl != null) {
            "Flash: $modeLabel (lvl $lvl/$maxFlashStrength$evLabel)"
        } else {
            "Flash: $modeLabel (HAL auto-level, max=$maxFlashStrength$evLabel)"
        }
    }

    fun onResult(request: CaptureRequest, result: TotalCaptureResult) = synchronized(lock) {
        val now = SystemClock.elapsedRealtime()
        if (request.get(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER) == CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START) {
            gate.precaptureSubmitted(result.frameNumber, now)
        }
        val sample = ExposureSample(result.frameNumber, now, result.get(CaptureResult.CONTROL_AE_STATE),
                result.get(CaptureResult.SENSOR_EXPOSURE_TIME), result.get(CaptureResult.SENSOR_SENSITIVITY),
                result.get(CaptureResult.FLASH_STATE), result.get(CaptureResult.CONTROL_AF_STATE))
        latestSample = sample
        // Callback arrival time can hide a backed-up result; use the sensor clock only when comparable.
        latestSensorElapsedMs = if (realtimeSensorClock) result.get(CaptureResult.SENSOR_TIMESTAMP)
            ?.takeIf { it > 0L }?.div(1_000_000L) else null
        if (gate.observe(sample)) {
            ready.complete(Unit)
        } else if (ready.isCompleted) {
            // A persistent session must not reuse convergence from a previous page or light state.
            ready = CompletableDeferred()
        }
    }

    suspend fun prepare(
        await: suspend (CompletableDeferred<Unit>) -> Unit,
        submitPrecapture: () -> Unit,
    ) {
        // No-flash warm-up remains bounded on cameras with incomplete AE metadata.
        awaitStable(await, required = torch || autoFlash)
        if (autoFlash) {
            // Snapshot ambient exposure BEFORE precapture fires so brightness adapts to room light.
            activeFlashStrength = if (supportsFlashStrengthKey) computeCurrentFlashStrength() else null
            val skipPrecapture = synchronized(lock) {
                (!alwaysFlash && canSkipAutoPrecapture(latestSample, latestSensorElapsedMs, SystemClock.elapsedRealtime(), ready.isCompleted))
                    .also { skip ->
                        if (!skip) {
                            ready = CompletableDeferred()
                            gate.expectPrecapture()
                        }
                    }
            }
            if (skipPrecapture) return
            submitPrecapture()
            awaitStable(await, required = true)
        }
    }

    private suspend fun awaitStable(await: suspend (CompletableDeferred<Unit>) -> Unit, required: Boolean) {
        try {
            withTimeout(if (required) 4_000L else 2_500L) {
                while (true) {
                    val signal = synchronized(lock) { ready }
                    await(signal)
                    if (synchronized(lock) { signal === ready && signal.isCompleted }) break
                }
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (required) throw CaptureTransientFailure("Flash exposure did not settle; no photo was taken. Try again or use Off.", e)
        }
    }

    private companion object {
        // Fallback offset when no live preview luminance sample is available yet.
        const val DEFAULT_FLASH_PAPER_EV = 0.7
    }
}
