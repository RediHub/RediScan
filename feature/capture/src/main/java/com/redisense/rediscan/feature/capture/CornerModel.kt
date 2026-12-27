package com.redisense.rediscan.feature.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.opengl.EGL14
import android.opengl.GLES20
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import com.redisense.rediscan.core.data.CapturePipelinePrefs
import com.redisense.rediscan.core.imaging.NativeImaging
import com.redisense.rediscan.core.imaging.NativeModelVault
import com.redisense.rediscan.core.imaging.Quad
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * On-device document-corner detector interface.
 *
 * Proprietary trained neural network weights are not distributed in this
 * source-available repository. When no model asset is present, detection
 * returns null and crop review falls back to manual adjustment.
 *
 * Only the weights ship, never the ID-containing training images. The model
 * has no generative path. Model weights are still learned artifacts; this
 * is not a guarantee against training-data extraction attacks.
 *
 * Inference uses LiteRT 2.x with OpenCL GPU FP16 (falling back to 4-thread
 * CPU when GPU initialization fails). Detection returns null when no model
 * asset is loaded so crop review falls back to manual adjustment.
 */
@Singleton
class CornerModel {
    private val context: Context
    private val pipelinePrefs: CapturePipelinePrefs?

    @Inject
    constructor(
        @ApplicationContext context: Context,
        pipelinePrefs: CapturePipelinePrefs,
    ) {
        this.context = context
        this.pipelinePrefs = pipelinePrefs
    }

    constructor(context: Context) {
        this.context = context
        this.pipelinePrefs = null
    }

    private class CompiledSession(
        val model: CompiledModel,
        val inputBuffers: List<TensorBuffer>,
        val outputBuffers: List<TensorBuffer>,
        val inputArray: FloatArray,
        val cornerOutIdx: Int,
        val maskOutIdx: Int,
    )

    private fun getOrCreateEnvironmentOnGpuThread(): Environment =
        sharedEnvironment ?: Environment.create(context.applicationContext).also { sharedEnvironment = it }

    private fun getOrCreateLiveSessionOnGpuThread(): CompiledSession? =
        sharedLiveSession ?: createCompiledSessionOnGpuThread(
            asset = LIVE_MODEL_ASSET,
            cacheToken = "v5_3-live-mnv4-small-480x640-fp16",
            isLive = true,
            inW = LIVE_W,
            inH = LIVE_H,
            cornerW = LIVE_W / 4,
            cornerH = LIVE_H / 4,
            maskW = LIVE_MASK_W,
            maskH = LIVE_MASK_H,
            gpuPrecision = CompiledModel.GpuOptions.Precision.FP16,
            labelPrefix = "V5.3 ",
        )?.also { sharedLiveSession = it }

    private fun getOrCreateStillSessionOnGpuThread(): CompiledSession? =
        sharedStillSession ?: createCompiledSessionOnGpuThread(
            asset = STILL_MODEL_ASSET,
            cacheToken = "v5_3-still-hybrid-med-768x1024-fp16",
            isLive = false,
            inW = STILL_W,
            inH = STILL_H,
            cornerW = STILL_W / 4,
            cornerH = STILL_H / 4,
            maskW = STILL_MASK_W,
            maskH = STILL_MASK_H,
            gpuPrecision = CompiledModel.GpuOptions.Precision.FP16,
            labelPrefix = "V5.3 ",
        )?.also { sharedStillSession = it }

    /** Thread-safe idempotent background preload of the live-preview model on the dedicated LiteRT GPU thread. */
    fun preloadLive(skipIfLiveCameraActive: Boolean = false) {
        if (StillPreloadGuard.shouldSkip(skipIfLiveCameraActive)) return
        runCatching {
            runOnLiteRtThread {
                StillPreloadGuard.executeIfAllowed(skipIfLiveCameraActive) {
                    val priorPriority = Process.getThreadPriority(Process.myTid())
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                        val wasCold = sharedLiveSession == null
                        val session = getOrCreateLiveSessionOnGpuThread()
                        if (wasCold && session != null) {
                            if (StillPreloadGuard.shouldSkip(skipIfLiveCameraActive)) return@executeIfAllowed
                            session.inputBuffers[0].writeFloat(session.inputArray)
                            session.model.run(session.inputBuffers, session.outputBuffers)
                            session.outputBuffers[session.cornerOutIdx].readFloat()
                        }
                    } finally {
                        runCatching { Process.setThreadPriority(priorPriority) }
                    }
                }
            }
        }
    }

    /** Thread-safe idempotent background preload of the still-image model on the dedicated LiteRT GPU thread. */
    fun preloadStill(skipIfLiveCameraActive: Boolean = false) {
        if (StillPreloadGuard.shouldSkip(skipIfLiveCameraActive)) return
        runCatching {
            runOnLiteRtThread {
                StillPreloadGuard.executeIfAllowed(skipIfLiveCameraActive) {
                    val priorPriority = Process.getThreadPriority(Process.myTid())
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                        val wasCold = sharedStillSession == null
                        val session = getOrCreateStillSessionOnGpuThread()
                        if (wasCold && session != null) {
                            if (StillPreloadGuard.shouldSkip(skipIfLiveCameraActive)) return@executeIfAllowed
                            session.inputBuffers[0].writeFloat(session.inputArray)
                            session.model.run(session.inputBuffers, session.outputBuffers)
                            session.outputBuffers[session.cornerOutIdx].readFloat()
                        }
                    } finally {
                        runCatching { Process.setThreadPriority(priorPriority) }
                    }
                }
            }
        }
    }

    fun setLiveCameraActive(active: Boolean) {
        StillPreloadGuard.liveCameraActive = active
    }

    internal fun isLiveCameraActiveForTest(): Boolean = StillPreloadGuard.liveCameraActive

    fun setPreviewPaused(paused: Boolean) {
        sharedPreviewPaused = paused
    }

    private fun readThermalStatusLabel(): String {
        if (Build.VERSION.SDK_INT < 29) return "N/A"
        val status = runCatching {
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.currentThermalStatus
        }.getOrNull() ?: return "UNKNOWN"
        return when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "NONE"
            PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
            PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
            else -> "UNKNOWN($status)"
        }
    }

    private fun publishBackendSummary() {
        val prefs = pipelinePrefs ?: return
        val gpu = sharedGpuRenderer ?: "Unknown GPU"
        val live = sharedLiveBackendLabel ?: "not loaded yet"
        val still = sharedStillBackendLabel ?: "not loaded yet"
        prefs.reportMlBackend("GPU: $gpu\nLive (480×640): $live\nStill (768×1024): $still")
    }

    private fun createCompiledSessionOnGpuThread(
        asset: String,
        cacheToken: String,
        isLive: Boolean,
        inW: Int,
        inH: Int,
        cornerW: Int,
        cornerH: Int,
        maskW: Int,
        maskH: Int,
        gpuPrecision: CompiledModel.GpuOptions.Precision = CompiledModel.GpuOptions.Precision.FP16,
        labelPrefix: String = "",
    ): CompiledSession? =
        try {
            val env = getOrCreateEnvironmentOnGpuThread()
            val gpuRenderer = sharedGpuRenderer ?: probeGpuRenderer().also { sharedGpuRenderer = it }
            val preferredBackends = preferredGpuBackendsFor(gpuRenderer)
            val cpuOpts = CompiledModel.CpuOptions(numThreads = 4)
            var activeLabel: String? = null
            var compiled: CompiledModel? = null
            var memfdErr: String? = null
            val memfd = NativeModelVault.openModelMemfd(context.assets, asset)
            fun tryLoadFromPath(modelPath: String, fdToRewind: Int): CompiledModel? {
                for (backend in preferredBackends) {
                    val attempt = runCatching {
                        if (fdToRewind >= 0) NativeModelVault.rewindFd(fdToRewind)
                        val useProgramCache = backend != CompiledModel.GpuOptions.Backend.OPENGL
                        val key = "${cacheToken}_${backend.name.lowercase()}"
                        val gpuOptions = CompiledModel.Options(Accelerator.GPU).apply {
                            this.cpuOptions = cpuOpts
                            this.gpuOptions = CompiledModel.GpuOptions(
                                precision = gpuPrecision,
                                serializationDir = if (useProgramCache) context.cacheDir.absolutePath else null,
                                modelCacheKey = if (useProgramCache) key else null,
                                serializeProgramCache = if (useProgramCache) true else null,
                                backend = backend,
                            )
                        }
                        CompiledModel.create(modelPath, gpuOptions, env)
                    }
                    val loaded = attempt.getOrNull()
                    if (loaded != null) {
                        val precisionLabel = if (gpuPrecision == CompiledModel.GpuOptions.Precision.FP32) "FP32" else "FP16"
                        activeLabel = "$labelPrefix${backendDisplayName(backend)} $precisionLabel (LiteRT 2.4.2)"
                        Log.i(TAG, "$asset loaded on $activeLabel [GPU: $gpuRenderer]")
                        return loaded
                    } else {
                        val ex = attempt.exceptionOrNull()
                        if (fdToRewind >= 0 && memfdErr == null && ex != null) {
                            memfdErr = (ex.message ?: ex.javaClass.simpleName).take(48)
                        }
                        Log.w(TAG, "$asset LiteRT 2.x ${backend.name} GPU init failed ($modelPath)", ex)
                    }
                }
                val cpuAttempt = runCatching {
                    if (fdToRewind >= 0) NativeModelVault.rewindFd(fdToRewind)
                    val cpuOnly = CompiledModel.Options(Accelerator.CPU).apply {
                        this.cpuOptions = cpuOpts
                    }
                    CompiledModel.create(modelPath, cpuOnly, env)
                }
                val cpuLoaded = cpuAttempt.getOrNull()
                if (cpuLoaded != null) {
                    activeLabel = "${labelPrefix}CPU 4T fallback (LiteRT 2.4.2)"
                    Log.w(TAG, "$asset falling back to 4-thread CPU [GPU: $gpuRenderer]")
                    return cpuLoaded
                } else {
                    val ex = cpuAttempt.exceptionOrNull()
                    if (fdToRewind >= 0 && memfdErr == null && ex != null) {
                        memfdErr = (ex.message ?: ex.javaClass.simpleName).take(48)
                    }
                    Log.w(TAG, "$asset CPU fallback failed ($modelPath)", ex)
                }
                return null
            }

            if (memfd >= 0) {
                compiled = try {
                    tryLoadFromPath("/proc/self/fd/$memfd", memfd)
                } finally {
                    NativeModelVault.closeFd(memfd)
                }
            } else {
                Log.w(TAG, "$asset openModelMemfd failed (rc=$memfd) — trying temp .tflite fallback")
            }

            val model = compiled ?: run {
                val tmp = java.io.File.createTempFile("mdl_", ".tflite", context.codeCacheDir)
                try {
                    val ok = NativeModelVault.decryptModelToFile(context.assets, asset, tmp.absolutePath)
                    if (!ok) {
                        error("vault decrypt failed (memfdRc=$memfd${memfdErr?.let { ", $it" } ?: ""})")
                    }
                    tryLoadFromPath(tmp.absolutePath, -1)
                        ?: error("LiteRT load failed (memfdRc=$memfd${memfdErr?.let { ", $it" } ?: ""})")
                } finally {
                    tmp.delete()
                }
            }
            if (isLive) sharedLiveBackendLabel = activeLabel else sharedStillBackendLabel = activeLabel
            publishBackendSummary()
            val inputBuffers = model.createInputBuffers()
            val outputBuffers = model.createOutputBuffers()
            val cornerCount = 4 * cornerW * cornerH
            val maskCount = 3 * maskW * maskH
            var cornerIdx = -1
            var maskIdx = -1
            for (idx in outputBuffers.indices) {
                when (outputBuffers[idx].readFloat().size) {
                    cornerCount -> cornerIdx = idx
                    maskCount -> maskIdx = idx
                }
            }
            require(cornerIdx >= 0 && maskIdx >= 0) {
                "Unexpected output buffer sizes for $asset (expected corner=$cornerCount, mask=$maskCount)"
            }
            CompiledSession(
                model = model,
                inputBuffers = inputBuffers,
                outputBuffers = outputBuffers,
                inputArray = FloatArray(3 * inW * inH),
                cornerOutIdx = cornerIdx,
                maskOutIdx = maskIdx,
            )
        } catch (e: Exception) {
            val reason = e.message?.take(80) ?: e.javaClass.simpleName
            val fallbackLabel = "Load failed: $reason"
            if (isLive) sharedLiveBackendLabel = fallbackLabel else sharedStillBackendLabel = fallbackLabel
            publishBackendSummary()
            Log.e(TAG, "$asset failed to load — falling back to manual crop", e)
            null
        }

    /**
     * Returns the 4 page corners in [bitmap]'s own pixel space (order handled
     * internally — the returned [Quad] is canonical TL/TR/BR/BL), or null if
     * the model is unavailable or inference threw. Runs synchronously; call
     * off the main thread. [bitmap] must be `ARGB_8888`.
     */
    fun detect(bitmap: Bitmap): Quad? = predictLive(bitmap)?.quad

    /** True while a still-image GPU inference is running; live analysis skips frames so preview buffers never stall. */
    fun isStillInFlight(): Boolean = stillInFlight

    /** Live 480x640 3:4 portrait ConvNeXt-Femto + ASPP GPU prediction returning corners and 120x160 3-class mask probabilities. */
    internal fun predictLive(bitmap: Bitmap): StillPrediction? {
        if (stillInFlight) return null
        return runLiteRtJoint(isLive = true, bitmap, LIVE_W, LIVE_H, LIVE_W / 4, LIVE_H / 4, LIVE_MASK_W, LIVE_MASK_H, "live480x640-aspp", applyMaskRepair = true)
    }

    /** Convenience corner-only view of the still prediction, also used by diagnostics. */
    fun detectStill(bitmap: Bitmap): Quad? = predictStill(bitmap)?.quad

    /** 3:4 portrait 768x1024 V5.3 MobileNetV4-Hybrid-Medium GPU prediction; auto-rotates landscape inputs 90 deg CW and un-rotates outputs back. */
    internal fun predictStill(bitmap: Bitmap): StillPrediction? {
        stillInFlight = true
        try {
            if (bitmap.width <= bitmap.height) {
                return runLiteRtJoint(isLive = false, bitmap, STILL_W, STILL_H, STILL_W / 4, STILL_H / 4, STILL_MASK_W, STILL_MASK_H, "still768x1024-hybrid", applyMaskRepair = true)
            }
            val origW = bitmap.width
            val origH = bitmap.height
            val rotated = Bitmap.createBitmap(
                bitmap, 0, 0, origW, origH,
                Matrix().apply { postRotate(90f) },
                false,
            )
            val rotPred = try {
                runLiteRtJoint(isLive = false, rotated, STILL_W, STILL_H, STILL_W / 4, STILL_H / 4, STILL_MASK_W, STILL_MASK_H, "still768x1024-hybrid-rot", applyMaskRepair = true)
            } finally {
                if (rotated !== bitmap) rotated.recycle()
            } ?: return null
            return unrotateCw90Prediction(rotPred, origH)
        } finally {
            stillInFlight = false
        }
    }

    private fun runLiteRtJoint(
        isLive: Boolean,
        bitmap: Bitmap,
        inW: Int,
        inH: Int,
        cornerW: Int,
        cornerH: Int,
        maskW: Int,
        maskH: Int,
        label: String,
        applyMaskRepair: Boolean,
    ): StillPrediction? {
        val startNs = System.nanoTime()
        return try {
            val transform = V2ModelGeometry.transform(bitmap.width, bitmap.height, inW, inH)
            val cornerPlane = cornerW * cornerH
            val plane = maskW * maskH
            var waitMs = 0L
            var preMs = 0L
            var runMs = 0L
            var readMs = 0L
            val rawOutputs = runOnLiteRtThread {
                val execStartNs = System.nanoTime()
                waitMs = (execStartNs - startNs) / 1_000_000
                val session = (if (isLive) getOrCreateLiveSessionOnGpuThread() else getOrCreateStillSessionOnGpuThread())
                    ?: return@runOnLiteRtThread null
                val preStartNs = System.nanoTime()
                V2ModelPreprocessing.preprocessIntoArray(bitmap, inW, inH, session.inputArray)
                val preDoneNs = System.nanoTime()
                preMs = (preDoneNs - preStartNs) / 1_000_000
                session.inputBuffers[0].writeFloat(session.inputArray)
                session.model.run(session.inputBuffers, session.outputBuffers)
                val runDoneNs = System.nanoTime()
                runMs = (runDoneNs - preDoneNs) / 1_000_000
                val cornerOut = session.outputBuffers[session.cornerOutIdx].readFloat()
                val maskOut = session.outputBuffers[session.maskOutIdx].readFloat()
                readMs = (System.nanoTime() - runDoneNs) / 1_000_000
                cornerOut to maskOut
            } ?: return null
            val (cornerOut, maskOut) = rawOutputs
            val postStartNs = System.nanoTime()
            // Convert Stage-1 mask logits to model-space probabilities once (reused for mask-gated
            // peak selection).
            val modelMaskProbs = FloatArray(3 * plane)
            val twoPlane = 2 * plane
            for (idx in 0 until plane) {
                val v0 = maskOut[idx]
                val v1 = maskOut[plane + idx]
                val v2 = maskOut[twoPlane + idx]
                val m = maxOf(v0, maxOf(v1, v2))
                val e0 = kotlin.math.exp((v0 - m).toDouble())
                val e1 = kotlin.math.exp((v1 - m).toDouble())
                val e2 = kotlin.math.exp((v2 - m).toDouble())
                val inv = 1.0 / (e0 + e1 + e2)
                modelMaskProbs[idx] = (e0 * inv).toFloat()
                modelMaskProbs[plane + idx] = (e1 * inv).toFloat()
                modelMaskProbs[twoPlane + idx] = (e2 * inv).toFloat()
            }
            // Top-2 mask-gated local 9x9 FP32 soft-argmax around heatmap peaks on CPU.
            val coords = Array(4) { k ->
                localSoftArgmax(
                    cornerOut, k * cornerPlane, cornerW, cornerH, inW, inH, radius = 4,
                    maskProbs = modelMaskProbs, maskW = maskW, maskH = maskH,
                )
            }
            val finiteCoords = coords.all { point -> point.all { it.isFinite() } }
            require(finiteCoords)
            fun p(i: Int) = PointF(transform.sourceX(coords[i][0]), transform.sourceY(coords[i][1]))
            var quad = Quad(topLeft = p(0), bottomLeft = p(1), bottomRight = p(2), topRight = p(3))

            val nativeSourceProbs = FloatArray(3 * plane)
            val nativeMaskOk = try {
                NativeImaging.softmaxAndSourceMask(
                    maskOut, maskW, maskH, bitmap.width, bitmap.height, inW, inH,
                    transform.left.toFloat(), transform.top.toFloat(), transform.sx.toFloat(), transform.sy.toFloat(),
                    nativeSourceProbs,
                )
            } catch (_: UnsatisfiedLinkError) {
                false
            }
            val sourceProbabilities = if (nativeMaskOk) {
                nativeSourceProbs
            } else {
                require(modelMaskProbs.all { it.isFinite() && it in 0f..1f })
                V2ModelPreprocessing.sourceMask(
                    modelMaskProbs, bitmap.width, bitmap.height, inW, inH, maskW, maskH,
                )
            }
            val postDoneNs = System.nanoTime()
            val postMs = (postDoneNs - postStartNs) / 1_000_000
            if (applyMaskRepair) {
                quad = repairQuadFromMask(quad, sourceProbabilities, maskW, maskH, bitmap.width, bitmap.height)
            }
            val repairDoneNs = System.nanoTime()
            val repairMs = (repairDoneNs - postDoneNs) / 1_000_000
            val totalMs = (repairDoneNs - startNs) / 1_000_000
            if (!isLive) {
                val previewPaused = sharedPreviewPaused
                val thermal = readThermalStatusLabel()
                pipelinePrefs?.reportStillTrace(
                    "wait=${waitMs}ms pre=${preMs}ms run=${runMs}ms read=${readMs}ms " +
                        "post=${postMs}ms repair=${repairMs}ms total=${totalMs}ms | " +
                        "preview=${if (previewPaused) "PAUSED" else "ACTIVE"} | thermal=$thermal",
                )
            }
            Log.d(TAG, "$label inference: ${totalMs}ms")
            StillPrediction(quad, sourceProbabilities, maskW, maskH)
        } catch (e: Exception) {
            Log.w(TAG, "$label joint model inference failed", e)
            null
        }
    }

    private companion object {
        val litertExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "rediscan-litert-gpu").apply { isDaemon = true }
        }
        fun <T> runOnLiteRtThread(block: () -> T): T = litertExecutor.submit(Callable(block)).get()

        @Volatile var stillInFlight: Boolean = false
        @Volatile var sharedPreviewPaused: Boolean = false
        var sharedEnvironment: Environment? = null
        var sharedLiveSession: CompiledSession? = null
        var sharedStillSession: CompiledSession? = null
        var sharedGpuRenderer: String? = null
        var sharedLiveBackendLabel: String? = null
        var sharedStillBackendLabel: String? = null
        const val TAG = "CornerModel"

        fun backendDisplayName(backend: CompiledModel.GpuOptions.Backend): String = when (backend) {
            CompiledModel.GpuOptions.Backend.OPENCL -> "OpenCL"
            CompiledModel.GpuOptions.Backend.OPENGL -> "OpenGL"
            CompiledModel.GpuOptions.Backend.WEBGPU -> "WebGPU"
            CompiledModel.GpuOptions.Backend.AUTOMATIC -> "Auto GPU"
        }

        fun preferredGpuBackendsFor(gpuRenderer: String): List<CompiledModel.GpuOptions.Backend> {
            val lower = gpuRenderer.lowercase()
            val hw = Build.HARDWARE.lowercase()
            return when {
                lower.contains("adreno") || lower.contains("xclipse") ||
                    hw.startsWith("s5e") || hw.contains("exynos") ->
                    listOf(CompiledModel.GpuOptions.Backend.OPENCL, CompiledModel.GpuOptions.Backend.OPENGL)
                else ->
                    listOf(CompiledModel.GpuOptions.Backend.AUTOMATIC, CompiledModel.GpuOptions.Backend.OPENGL)
            }
        }

        fun probeGpuRenderer(): String {
            var display = EGL14.EGL_NO_DISPLAY
            var context = EGL14.EGL_NO_CONTEXT
            var surface = EGL14.EGL_NO_SURFACE
            return try {
                display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                if (display == EGL14.EGL_NO_DISPLAY) return Build.HARDWARE
                val version = IntArray(2)
                if (!EGL14.eglInitialize(display, version, 0, version, 1)) return Build.HARDWARE
                val configAttribs = intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_NONE,
                )
                val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
                val numConfigs = IntArray(1)
                if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] == 0) {
                    return Build.HARDWARE
                }
                val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
                context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
                if (context == EGL14.EGL_NO_CONTEXT) return Build.HARDWARE
                val surfAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
                surface = EGL14.eglCreatePbufferSurface(display, configs[0], surfAttribs, 0)
                if (surface == EGL14.EGL_NO_SURFACE) return Build.HARDWARE
                if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return Build.HARDWARE
                GLES20.glGetString(GLES20.GL_RENDERER)?.takeIf { it.isNotBlank() } ?: Build.HARDWARE
            } catch (_: Throwable) {
                Build.HARDWARE
            } finally {
                if (display != EGL14.EGL_NO_DISPLAY) {
                    runCatching { EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT) }
                    if (surface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(display, surface) }
                    if (context != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(display, context) }
                }
            }
        }
        const val LIVE_MODEL_ASSET = "live_model_unavailable"
        const val STILL_MODEL_ASSET = "still_model_unavailable"
        const val LIVE_W = 480
        const val LIVE_H = 640
        const val LIVE_MASK_W = 240
        const val LIVE_MASK_H = 320
        const val STILL_W = 768
        const val STILL_H = 1024
        const val STILL_MASK_W = 384
        const val STILL_MASK_H = 512
    }
}

/** Local (2*radius+1)^2 soft-argmax around the global heatmap peak: subpixel precision immune to distant secondary blobs. */
internal fun localSoftArgmax(
    heatmap: Array<FloatArray>,
    cornerW: Int,
    cornerH: Int,
    inW: Int,
    inH: Int,
    radius: Int = 4,
): FloatArray {
    var maxV = Float.NEGATIVE_INFINITY
    var peakX = 0
    var peakY = 0
    for (y in 0 until cornerH) {
        val row = heatmap[y]
        for (x in 0 until cornerW) {
            val v = row[x]
            if (v > maxV) {
                maxV = v
                peakX = x
                peakY = y
            }
        }
    }
    if (!maxV.isFinite()) return floatArrayOf(Float.NaN, Float.NaN)
    val y0 = (peakY - radius).coerceAtLeast(0)
    val y1 = (peakY + radius).coerceAtMost(cornerH - 1)
    val x0 = (peakX - radius).coerceAtLeast(0)
    val x1 = (peakX + radius).coerceAtMost(cornerW - 1)
    var sum = 0.0
    var ex = 0.0
    var ey = 0.0
    val scaleX = inW.toDouble() / cornerW
    val scaleY = inH.toDouble() / cornerH
    for (y in y0..y1) {
        val row = heatmap[y]
        val py = y * scaleY
        for (x in x0..x1) {
            val w = kotlin.math.exp((row[x] - maxV).toDouble())
            sum += w
            ex += w * (x * scaleX)
            ey += w * py
        }
    }
    return if (sum > 0.0) floatArrayOf((ex / sum).toFloat(), (ey / sum).toFloat())
    else floatArrayOf(Float.NaN, Float.NaN)
}

/**
 * Flat-buffer overload of [localSoftArgmax] with optional top-2 mask-gated peak selection:
 * when a secondary peak separated by > max(radius * 2, 8) cells is near the global maximum:
 * - Generic rule ([logitMargin] = 1.5f): swap when Peak #1 has weak local 3x3 p_main support
 *   (max < 0.25) while Peak #2 is on main_page (max >= 0.50 and mean >= primaryMean + 0.15).
 * - `other_page`-specific rule ([otherPageLogitMargin] = 2.5f): when Peak #1 sits directly on
 *   `other_page` (maxOther >= 0.50 and maxMain < 0.15) while Peak #2 is strongly supported by
 *   `main_page` (maxMain >= 0.50 and meanMain >= primaryMeanMain + 0.25), swap even within 2.5
 *   logits. Background-occluded peaks (e.g. thumb occlusion) keep the tighter 1.5f margin.
 */
internal fun localSoftArgmax(
    heatmap: FloatArray,
    offset: Int,
    cornerW: Int,
    cornerH: Int,
    inW: Int,
    inH: Int,
    radius: Int = 4,
    maskProbs: FloatArray? = null,
    maskW: Int = 0,
    maskH: Int = 0,
    logitMargin: Float = 1.5f,
    otherPageLogitMargin: Float = 2.5f,
    maskSupportDelta: Float = 0.25f,
): FloatArray {
    var maxV = Float.NEGATIVE_INFINITY
    var peakX = 0
    var peakY = 0
    for (y in 0 until cornerH) {
        val rowOff = offset + y * cornerW
        for (x in 0 until cornerW) {
            val v = heatmap[rowOff + x]
            if (v > maxV) {
                maxV = v
                peakX = x
                peakY = y
            }
        }
    }
    if (!maxV.isFinite()) return floatArrayOf(Float.NaN, Float.NaN)

    if (maskProbs != null && maskW > 0 && maskH > 0 && maskProbs.size >= 3 * maskW * maskH) {
        val minSep = maxOf(radius * 2, 8)
        var maxV2 = Float.NEGATIVE_INFINITY
        var peak2X = -1
        var peak2Y = -1
        for (y in 0 until cornerH) {
            val rowOff = offset + y * cornerW
            val dy = kotlin.math.abs(y - peakY)
            for (x in 0 until cornerW) {
                if (dy <= minSep && kotlin.math.abs(x - peakX) <= minSep) continue
                val v = heatmap[rowOff + x]
                if (v > maxV2) {
                    maxV2 = v
                    peak2X = x
                    peak2Y = y
                }
            }
        }
        if (peak2X >= 0 && maxV2 >= maxV - maxOf(logitMargin, otherPageLogitMargin)) {
            val plane = maskW * maskH
            val twoPlane = 2 * plane
            fun patchSupport(cx: Int, cy: Int): FloatArray {
                val mx = ((cx + 0.5f) * maskW / cornerW).toInt().coerceIn(0, maskW - 1)
                val my = ((cy + 0.5f) * maskH / cornerH).toInt().coerceIn(0, maskH - 1)
                var maxMain = 0f
                var sumMain = 0f
                var maxOther = 0f
                var cnt = 0
                for (yy in (my - 1).coerceAtLeast(0)..(my + 1).coerceAtMost(maskH - 1)) {
                    val row = yy * maskW
                    for (xx in (mx - 1).coerceAtLeast(0)..(mx + 1).coerceAtMost(maskW - 1)) {
                        val pOther = maskProbs[plane + row + xx]
                        val pMain = maskProbs[twoPlane + row + xx]
                        if (pMain > maxMain) maxMain = pMain
                        if (pOther > maxOther) maxOther = pOther
                        sumMain += pMain
                        cnt++
                    }
                }
                val meanMain = if (cnt > 0) sumMain / cnt else 0f
                return floatArrayOf(maxMain, meanMain, maxOther)
            }
            val p1 = patchSupport(peakX, peakY)
            val p2 = patchSupport(peak2X, peak2Y)
            val swapGeneric = maxV2 >= maxV - logitMargin &&
                p1[0] < 0.25f && p2[0] >= 0.50f && p2[1] >= p1[1] + 0.15f
            val swapOtherPage = maxV2 >= maxV - otherPageLogitMargin &&
                p1[2] >= 0.50f && p1[0] < 0.15f &&
                p2[0] >= 0.50f && p2[1] >= p1[1] + 0.25f
            if (swapGeneric || swapOtherPage) {
                peakX = peak2X
                peakY = peak2Y
                maxV = maxV2
            }
        }
    }

    val y0 = (peakY - radius).coerceAtLeast(0)
    val y1 = (peakY + radius).coerceAtMost(cornerH - 1)
    val x0 = (peakX - radius).coerceAtLeast(0)
    val x1 = (peakX + radius).coerceAtMost(cornerW - 1)
    var sum = 0.0
    var ex = 0.0
    var ey = 0.0
    val scaleX = inW.toDouble() / cornerW
    val scaleY = inH.toDouble() / cornerH
    for (y in y0..y1) {
        val rowOff = offset + y * cornerW
        val py = y * scaleY
        for (x in x0..x1) {
            val w = kotlin.math.exp((heatmap[rowOff + x] - maxV).toDouble())
            sum += w
            ex += w * (x * scaleX)
            ey += w * py
        }
    }
    return if (sum > 0.0) floatArrayOf((ex / sum).toFloat(), (ey / sum).toFloat())
    else floatArrayOf(Float.NaN, Float.NaN)
}

/**
 * Bidirectional Mask -> Quad safety net: only fires when a quad corner dips inward (obtuse angle > 99 deg)
 * while an ultra-confident main_page wedge (p_main >= 0.96, p_other <= 0.025, >= 2.5% page area) sits outside it.
 * Fits the mask's two outer boundary lines and snaps that single corner if rectangularity and Quad-Mask IoU jump cleanly.
 */
internal fun repairQuadFromMask(
    quad: Quad,
    probs: FloatArray,
    maskW: Int,
    maskH: Int,
    srcW: Int,
    srcH: Int,
): Quad {
    val plane = maskW * maskH
    if (probs.size != 3 * plane || srcW <= 0 || srcH <= 0) return quad
    val sx = maskW.toFloat() / srcW
    val sy = maskH.toFloat() / srcH
    // Cyclic [TL, TR, BR, BL] in mask coordinates
    val qx = floatArrayOf(quad.topLeft.x * sx, quad.topRight.x * sx, quad.bottomRight.x * sx, quad.bottomLeft.x * sx)
    val qy = floatArrayOf(quad.topLeft.y * sy, quad.topRight.y * sy, quad.bottomRight.y * sy, quad.bottomLeft.y * sy)
    val angs = quadAnglesDeg(qx, qy)

    val mainMask = BooleanArray(plane)
    val otherMask = BooleanArray(plane)
    var mainCount = 0
    var minX = maskW; var maxX = 0; var minY = maskH; var maxY = 0
    for (y in 0 until maskH) {
        val rowOff = y * maskW
        for (x in 0 until maskW) {
            val idx = rowOff + x
            val p0 = probs[idx]; val p1 = probs[plane + idx]; val p2 = probs[2 * plane + idx]
            if (p2 >= p0 && p2 >= p1) {
                mainMask[idx] = true
                mainCount++
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            } else if (p1 >= p0 && p1 > p2) {
                otherMask[idx] = true
            }
        }
    }
    if (mainCount < 200) return quad

    fun evalQuad(cxArr: FloatArray, cyArr: FloatArray): DoubleArray {
        var inter = 0; var union = 0; var otherIn = 0
        for (y in 0 until maskH step 2) {
            val rowOff = y * maskW
            val py = y.toFloat()
            for (x in 0 until maskW step 2) {
                val idx = rowOff + x
                val inQ = pointInConvexQuad(x.toFloat(), py, cxArr, cyArr)
                val isM = mainMask[idx]
                if (inQ && isM) inter++
                if (inQ || isM) union++
                if (inQ && otherMask[idx]) otherIn++
            }
        }
        val sampledMain = (mainCount / 4.0).coerceAtLeast(1.0)
        return doubleArrayOf(inter.toDouble() / union.coerceAtLeast(1), otherIn.toDouble() / sampledMain)
    }

    var baseStats = evalQuad(qx, qy)
    var curAngs = angs
    var changed = false
    val centroidX = (qx[0] + qx[1] + qx[2] + qx[3]) * 0.25f
    val centroidY = (qy[0] + qy[1] + qy[2] + qy[3]) * 0.25f

    // Corner specs: idx -> (sideA: 0=top,1=bottom; sideB: 2=left,3=right; isLeft, isTop)
    val specs = arrayOf(
        intArrayOf(0, 0, 2, 1, 1), // TL
        intArrayOf(1, 0, 3, 0, 1), // TR
        intArrayOf(2, 1, 3, 0, 0), // BR
        intArrayOf(3, 1, 2, 1, 0), // BL
    )
    if (angs.any { it > 99.0 }) {
        for (spec in specs) {
        val idx = spec[0]
        if (curAngs[idx] <= 99.0) continue
        val isLeft = spec[3] == 1
        val isTop = spec[4] == 1
        var wedgeCount = 0
        var sumMain = 0.0
        var sumOther = 0.0
        for (y in 0 until maskH step 2) {
            if ((isTop && y >= centroidY) || (!isTop && y < centroidY)) continue
            val rowOff = y * maskW
            for (x in 0 until maskW step 2) {
                if ((isLeft && x >= centroidX) || (!isLeft && x < centroidX)) continue
                val pIdx = rowOff + x
                if (mainMask[pIdx] && !pointInConvexQuad(x.toFloat(), y.toFloat(), qx, qy)) {
                    wedgeCount++
                    sumMain += probs[2 * plane + pIdx]
                    sumOther += probs[plane + pIdx]
                }
            }
        }
        val wedgeFrac = (wedgeCount * 4.0) / mainCount
        if (wedgeFrac < 0.025 || wedgeCount == 0) continue
        if (sumMain / wedgeCount < 0.96 || sumOther / wedgeCount > 0.025) continue

        val la = fitMaskEdgeLine(mainMask, maskW, maskH, minX, maxX, minY, maxY, spec[1]) ?: continue
        val lb = fitMaskEdgeLine(mainMask, maskW, maskH, minX, maxX, minY, maxY, spec[2]) ?: continue
        val det = la[0] * lb[1] - lb[0] * la[1]
        if (kotlin.math.abs(det) < 1e-6) continue
        val ix = ((la[1] * lb[2] - lb[1] * la[2]) / det).toFloat().coerceIn(0f, (maskW - 1).toFloat())
        val iy = ((la[2] * lb[0] - lb[2] * la[0]) / det).toFloat().coerceIn(0f, (maskH - 1).toFloat())

        val candX = qx.copyOf().apply { this[idx] = ix }
        val candY = qy.copyOf().apply { this[idx] = iy }
        if (!isConvexQuad(candX, candY)) continue
        val newAngs = quadAnglesDeg(candX, candY)
        if (kotlin.math.abs(newAngs[idx] - 90.0) >= kotlin.math.abs(curAngs[idx] - 90.0) - 4.0) continue
        val candStats = evalQuad(candX, candY)
        val dIou = candStats[0] - baseStats[0]
        val dOther = candStats[1] - baseStats[1]
        if (dIou > 0.02 && dOther < minOf(0.015, 0.25 * dIou)) {
            qx[idx] = ix
            qy[idx] = iy
            baseStats = candStats
            curAngs = newAngs
            changed = true
        }
        }
    }
    if (repairOutwardAlignedEdges(qx, qy, probs, mainMask, otherMask, mainCount, maskW, maskH)) {
        changed = true
    }
    if (repairOtherPageOvershootCorners(qx, qy, mainMask, otherMask, mainCount, maskW, maskH)) {
        changed = true
    }
    if (repairOutwardOtherPageWedgeCorners(qx, qy, mainMask, otherMask, mainCount, maskW, maskH)) {
        changed = true
    }
    if (!changed) return quad
    val invX = srcW.toFloat() / maskW
    val invY = srcH.toFloat() / maskH
    return Quad(
        topLeft = PointF(qx[0] * invX, qy[0] * invY),
        topRight = PointF(qx[1] * invX, qy[1] * invY),
        bottomRight = PointF(qx[2] * invX, qy[2] * invY),
        bottomLeft = PointF(qx[3] * invX, qy[3] * invY),
    )
}

private fun quadAnglesDeg(qx: FloatArray, qy: FloatArray): DoubleArray = DoubleArray(4) { i ->
    val p = (i + 3) % 4
    val n = (i + 1) % 4
    val v1x = (qx[p] - qx[i]).toDouble(); val v1y = (qy[p] - qy[i]).toDouble()
    val v2x = (qx[n] - qx[i]).toDouble(); val v2y = (qy[n] - qy[i]).toDouble()
    val denom = kotlin.math.hypot(v1x, v1y) * kotlin.math.hypot(v2x, v2y) + 1e-9
    val cos = ((v1x * v2x + v1y * v2y) / denom).coerceIn(-1.0, 1.0)
    Math.toDegrees(kotlin.math.acos(cos))
}

private fun isConvexQuad(qx: FloatArray, qy: FloatArray): Boolean {
    var pos = 0; var neg = 0
    for (i in 0 until 4) {
        val j = (i + 1) % 4; val k = (i + 2) % 4
        val cross = (qx[j] - qx[i]) * (qy[k] - qy[j]) - (qy[j] - qy[i]) * (qx[k] - qx[j])
        if (cross > 0f) pos++ else if (cross < 0f) neg++
    }
    return pos == 4 || neg == 4
}

private fun pointInConvexQuad(px: Float, py: Float, qx: FloatArray, qy: FloatArray): Boolean {
    var pos = 0; var neg = 0
    for (i in 0 until 4) {
        val j = (i + 1) % 4
        val cross = (qx[j] - qx[i]) * (py - qy[i]) - (qy[j] - qy[i]) * (px - qx[i])
        if (cross > 0f) pos++ else if (cross < 0f) neg++
    }
    return pos == 0 || neg == 0
}

/** Fits ax + by + c = 0 robustly (IRLS Huber) to the middle 64% of an outer mask edge (0=top,1=bottom,2=left,3=right). */
private fun fitMaskEdgeLine(
    mainMask: BooleanArray,
    w: Int,
    h: Int,
    minX: Int,
    maxX: Int,
    minY: Int,
    maxY: Int,
    side: Int,
): DoubleArray? {
    val xs = ArrayList<Double>()
    val ys = ArrayList<Double>()
    if (side == 0 || side == 1) {
        val lo = minX + ((maxX - minX) * 0.18).toInt()
        val hi = maxX - ((maxX - minX) * 0.18).toInt()
        for (x in lo..hi step 2) {
            if (side == 0) {
                for (y in minY..maxY) if (mainMask[y * w + x]) { xs.add(x.toDouble()); ys.add(y.toDouble()); break }
            } else {
                for (y in maxY downTo minY) if (mainMask[y * w + x]) { xs.add(x.toDouble()); ys.add(y.toDouble()); break }
            }
        }
    } else {
        val lo = minY + ((maxY - minY) * 0.18).toInt()
        val hi = maxY - ((maxY - minY) * 0.18).toInt()
        for (y in lo..hi step 2) {
            val rowOff = y * w
            if (side == 2) {
                for (x in minX..maxX) if (mainMask[rowOff + x]) { xs.add(x.toDouble()); ys.add(y.toDouble()); break }
            } else {
                for (x in maxX downTo minX) if (mainMask[rowOff + x]) { xs.add(x.toDouble()); ys.add(y.toDouble()); break }
            }
        }
    }
    val n = xs.size
    if (n < 15) return null
    val weights = DoubleArray(n) { 1.0 }
    var a = 0.0; var b = 1.0; var c = 0.0
    val dists = DoubleArray(n)
    for (iter in 0 until 8) {
        var wSum = 1e-9; var mx = 0.0; var my = 0.0
        for (i in 0 until n) { wSum += weights[i]; mx += weights[i] * xs[i]; my += weights[i] * ys[i] }
        mx /= wSum; my /= wSum
        var cxx = 0.0; var cxy = 0.0; var cyy = 0.0
        for (i in 0 until n) {
            val dx = xs[i] - mx; val dy = ys[i] - my; val wi = weights[i]
            cxx += wi * dx * dx; cxy += wi * dx * dy; cyy += wi * dy * dy
        }
        val diff = cxx - cyy
        val disc = kotlin.math.sqrt(diff * diff + 4.0 * cxy * cxy)
        val lamMin = 0.5 * (cxx + cyy - disc)
        if (kotlin.math.abs(cxy) > 1e-12) {
            val nx = cxy; val ny = lamMin - cxx
            val norm = kotlin.math.hypot(nx, ny) + 1e-12
            a = nx / norm; b = ny / norm
        } else if (cxx <= cyy) {
            a = 1.0; b = 0.0
        } else {
            a = 0.0; b = 1.0
        }
        c = -(a * mx + b * my)
        for (i in 0 until n) dists[i] = kotlin.math.abs(a * xs[i] + b * ys[i] + c)
        val sorted = dists.sortedArray()
        val mad = sorted[n / 2] + 1.0
        for (i in 0 until n) weights[i] = 1.0 / maxOf(1.0, dists[i] / (1.5 * mad))
    }
    return doubleArrayOf(a, b, c)
}

/**
 * Outward-only edge-aligned mask-fit pass: when an edge sits >= 6.5 mask px inside an unambiguous
 * main_page boundary, fits an IRLS Huber line (delta=2.5, 5 iters, |angle| <= 12 deg) along the outward
 * normal and shifts that edge outward if convex, bounded, shift <= 90 model px, dIoU >= 0.004, dOther <= 0.015.
 */
internal fun repairOutwardAlignedEdges(
    qx: FloatArray,
    qy: FloatArray,
    probs: FloatArray,
    maskW: Int,
    maskH: Int,
): Boolean {
    val plane = maskW * maskH
    if (probs.size != 3 * plane) return false
    val mainMask = BooleanArray(plane)
    val otherMask = BooleanArray(plane)
    var mainCount = 0
    for (idx in 0 until plane) {
        val p0 = probs[idx]
        val p1 = probs[plane + idx]
        val p2 = probs[2 * plane + idx]
        if (p2 >= p0 && p2 >= p1) {
            mainMask[idx] = true
            mainCount++
        } else if (p1 >= p0 && p1 > p2) {
            otherMask[idx] = true
        }
    }
    if (mainCount < 200) return false
    return repairOutwardAlignedEdges(qx, qy, probs, mainMask, otherMask, mainCount, maskW, maskH)
}

private fun repairOutwardAlignedEdges(
    qx: FloatArray,
    qy: FloatArray,
    probs: FloatArray,
    mainMask: BooleanArray,
    otherMask: BooleanArray,
    mainCount: Int,
    maskW: Int,
    maskH: Int,
): Boolean {
    fun evalQuad(cxArr: FloatArray, cyArr: FloatArray): DoubleArray {
        var inter = 0
        var union = 0
        var otherIn = 0
        for (y in 0 until maskH step 2) {
            val rowOff = y * maskW
            val py = y.toFloat()
            for (x in 0 until maskW step 2) {
                val idx = rowOff + x
                val inQ = pointInConvexQuad(x.toFloat(), py, cxArr, cyArr)
                val isM = mainMask[idx]
                if (inQ && isM) inter++
                if (inQ || isM) union++
                if (inQ && otherMask[idx]) otherIn++
            }
        }
        val sampledMain = (mainCount / 4.0).coerceAtLeast(1.0)
        return doubleArrayOf(inter.toDouble() / union.coerceAtLeast(1), otherIn.toDouble() / sampledMain)
    }
    if (!isConvexQuad(qx, qy)) return false
    val plane = maskW * maskH
    val cx = (qx[0] + qx[1] + qx[2] + qx[3]) * 0.25f
    val cy = (qy[0] + qy[1] + qy[2] + qy[3]) * 0.25f
    val maxSlope = kotlin.math.tan(Math.toRadians(12.0))
    val origLines = arrayOfNulls<DoubleArray>(4)
    val fittedLines = arrayOfNulls<DoubleArray>(4)
    var anyEdgeFitted = false

    for (e in 0 until 4) {
        val i0 = e
        val i1 = (e + 1) and 3
        val dx = qx[i1] - qx[i0]
        val dy = qy[i1] - qy[i0]
        val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 8f) return false
        val tx = dx / len
        val ty = dy / len
        var nx = -ty
        var ny = tx
        val mx = 0.5f * (qx[i0] + qx[i1])
        val my = 0.5f * (qy[i0] + qy[i1])
        if (nx * (mx - cx) + ny * (my - cy) < 0f) {
            nx = -nx
            ny = -ny
        }
        val origLine = doubleArrayOf(nx.toDouble(), ny.toDouble(), -(nx.toDouble() * qx[i0] + ny.toDouble() * qy[i0]))
        origLines[e] = origLine
        fittedLines[e] = origLine

        val us = ArrayList<Double>(35)
        val vs = ArrayList<Double>(35)
        for (k in 0 until 35) {
            val t = 0.12f + (0.88f - 0.12f) * (k.toFloat() / 34f)
            val px = qx[i0] + t * dx
            val py = qy[i0] + t * dy
            var sOut: Int? = null
            for (s in 44 downTo -16) {
                val sx = kotlin.math.round(px + s * nx).toInt()
                val sy = kotlin.math.round(py + s * ny).toInt()
                if (sx in 0 until maskW && sy in 0 until maskH) {
                    if (probs[2 * plane + sy * maskW + sx] >= 0.5f) {
                        sOut = s
                        break
                    }
                }
            }
            if (sOut != null && sOut > -14 && sOut < 43) {
                us.add((t * len).toDouble())
                vs.add(sOut.toDouble())
            }
        }
        val n = vs.size
        if (n < 12) continue
        val sortedV = vs.sorted()
        val medianV = sortedV[n / 2]
        if (medianV < 6.5) continue

        // IRLS Huber line fit v = m * u + b (delta = 2.5f, 5 iterations)
        val weights = DoubleArray(n) { 1.0 }
        var m = 0.0
        var b = medianV
        val delta = 2.5
        for (iter in 0 until 5) {
            var wSum = 0.0; var su = 0.0; var sv = 0.0; var suu = 0.0; var suv = 0.0
            for (i in 0 until n) {
                val w = weights[i]
                val u = us[i]
                val v = vs[i]
                wSum += w
                su += w * u
                sv += w * v
                suu += w * u * u
                suv += w * u * v
            }
            val denom = wSum * suu - su * su
            if (kotlin.math.abs(denom) < 1e-9) break
            m = (wSum * suv - su * sv) / denom
            b = (sv - m * su) / wSum
            for (i in 0 until n) {
                val r = kotlin.math.abs(vs[i] - (m * us[i] + b))
                weights[i] = if (r <= delta) 1.0 else delta / r
            }
        }
        if (kotlin.math.abs(m) > maxSlope) continue

        val a = nx.toDouble() - m * tx.toDouble()
        val bLine = ny.toDouble() - m * ty.toDouble()
        val norm = kotlin.math.hypot(a, bLine)
        if (norm < 1e-9) continue
        val c = -(a * qx[i0] + bLine * qy[i0] + b)
        fittedLines[e] = doubleArrayOf(a / norm, bLine / norm, c / norm)
        anyEdgeFitted = true
    }

    if (!anyEdgeFitted) return false
    val candX = FloatArray(4)
    val candY = FloatArray(4)
    val scaleModelX = 960f / maskW.coerceAtLeast(1)
    val scaleModelY = 1280f / maskH.coerceAtLeast(1)
    var maxShiftModel = 0.0
    for (k in 0 until 4) {
        val lPrev = fittedLines[(k + 3) and 3] ?: return false
        val lCurr = fittedLines[k] ?: return false
        val det = lPrev[0] * lCurr[1] - lCurr[0] * lPrev[1]
        if (kotlin.math.abs(det) < 1e-6) return false
        val ix = ((lPrev[1] * lCurr[2] - lCurr[1] * lPrev[2]) / det).toFloat()
        val iy = ((lPrev[2] * lCurr[0] - lCurr[2] * lPrev[0]) / det).toFloat()
        if (ix < -20f || ix > maskW + 20f || iy < -20f || iy > maskH + 20f) return false
        val shift = kotlin.math.hypot(
            ((ix - qx[k]) * scaleModelX).toDouble(),
            ((iy - qy[k]) * scaleModelY).toDouble(),
        )
        if (shift > maxShiftModel) maxShiftModel = shift
        candX[k] = ix
        candY[k] = iy
    }
    if (maxShiftModel > 90.0) return false
    if (!isConvexQuad(candX, candY)) return false

    val baseStats = evalQuad(qx, qy)
    val candStats = evalQuad(candX, candY)
    val dIou = candStats[0] - baseStats[0]
    val dOther = candStats[1] - baseStats[1]
    if (dIou >= 0.004 && dOther <= 0.015) {
        for (k in 0 until 4) {
            qx[k] = candX[k]
            qy[k] = candY[k]
        }
        return true
    }
    return false
}

/**
 * Guarded inward-trim for corners that shoot outward onto a peeking `other_page` while leaving
 * a 3x3 neighborhood around the corner empty of `mainMask`. Fits the `mainMask` boundary along the
 * two incident edges and trims only when convex, bounded, `other_page` drops >= 0.005, and IoU rises >= 0.005.
 */
internal fun repairOtherPageOvershootCorners(
    qx: FloatArray,
    qy: FloatArray,
    probs: FloatArray,
    maskW: Int,
    maskH: Int,
): Boolean {
    val plane = maskW * maskH
    if (probs.size != 3 * plane) return false
    val mainMask = BooleanArray(plane)
    val otherMask = BooleanArray(plane)
    var mainCount = 0
    for (idx in 0 until plane) {
        val p0 = probs[idx]
        val p1 = probs[plane + idx]
        val p2 = probs[2 * plane + idx]
        if (p2 >= p0 && p2 >= p1) {
            mainMask[idx] = true
            mainCount++
        } else if (p1 >= p0 && p1 > p2) {
            otherMask[idx] = true
        }
    }
    if (mainCount < 200) return false
    return repairOtherPageOvershootCorners(qx, qy, mainMask, otherMask, mainCount, maskW, maskH)
}

private fun repairOtherPageOvershootCorners(
    qx: FloatArray,
    qy: FloatArray,
    mainMask: BooleanArray,
    otherMask: BooleanArray,
    mainCount: Int,
    maskW: Int,
    maskH: Int,
): Boolean {
    if (!isConvexQuad(qx, qy)) return false

    fun evalQuad(cxArr: FloatArray, cyArr: FloatArray): DoubleArray {
        var inter = 0
        var union = 0
        var otherIn = 0
        for (y in 0 until maskH step 2) {
            val rowOff = y * maskW
            val py = y.toFloat()
            for (x in 0 until maskW step 2) {
                val idx = rowOff + x
                val inQ = pointInConvexQuad(x.toFloat(), py, cxArr, cyArr)
                val isM = mainMask[idx]
                if (inQ && isM) inter++
                if (inQ || isM) union++
                if (inQ && otherMask[idx]) otherIn++
            }
        }
        val sampledMain = (mainCount / 4.0).coerceAtLeast(1.0)
        return doubleArrayOf(inter.toDouble() / union.coerceAtLeast(1), otherIn.toDouble() / sampledMain)
    }

    fun hasMainIn3x3(cx: Float, cy: Float): Boolean {
        val ix = kotlin.math.round(cx).toInt().coerceIn(0, maskW - 1)
        val iy = kotlin.math.round(cy).toInt().coerceIn(0, maskH - 1)
        for (dy in -1..1) {
            val yy = iy + dy
            if (yy !in 0 until maskH) continue
            val row = yy * maskW
            for (dx in -1..1) {
                val xx = ix + dx
                if (xx in 0 until maskW && mainMask[row + xx]) return true
            }
        }
        return false
    }

    fun hasOtherAlongSegment(x0: Float, y0: Float, x1: Float, y1: Float): Boolean {
        for (k in 0..16) {
            val t = k / 16f
            val xx = kotlin.math.round(x0 + t * (x1 - x0)).toInt()
            val yy = kotlin.math.round(y0 + t * (y1 - y0)).toInt()
            if (xx in 0 until maskW && yy in 0 until maskH && otherMask[yy * maskW + xx]) return true
        }
        return false
    }

    fun fitInwardMainBoundaryLine(
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        centroidX: Float,
        centroidY: Float,
    ): DoubleArray? {
        val dx = bx - ax
        val dy = by - ay
        val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 8f) return null
        val tx = dx / len
        val ty = dy / len
        var nx = -ty
        var ny = tx
        val mx = 0.5f * (ax + bx)
        val my = 0.5f * (ay + by)
        // Point normal INWARD toward quad centroid
        if (nx * (centroidX - mx) + ny * (centroidY - my) < 0f) {
            nx = -nx
            ny = -ny
        }
        val maxWalk = (maxOf(maskW, maskH) / 2).coerceAtLeast(16)
        val xs = ArrayList<Double>(24)
        val ys = ArrayList<Double>(24)
        for (k in 0 until 24) {
            val t = 0.12f + 0.76f * (k.toFloat() / 23f)
            val px = ax + t * dx
            val py = ay + t * dy
            for (s in 0..maxWalk) {
                val sx = kotlin.math.round(px + s * nx).toInt()
                val sy = kotlin.math.round(py + s * ny).toInt()
                if (sx in 0 until maskW && sy in 0 until maskH && mainMask[sy * maskW + sx]) {
                    xs.add(sx.toDouble())
                    ys.add(sy.toDouble())
                    break
                }
            }
        }
        val n = xs.size
        if (n < 8) return null
        val weights = DoubleArray(n) { 1.0 }
        var a = 0.0; var b = 1.0; var c = 0.0
        val dists = DoubleArray(n)
        for (iter in 0 until 6) {
            var wSum = 1e-9; var meanX = 0.0; var meanY = 0.0
            for (i in 0 until n) { wSum += weights[i]; meanX += weights[i] * xs[i]; meanY += weights[i] * ys[i] }
            meanX /= wSum; meanY /= wSum
            var cxx = 0.0; var cxy = 0.0; var cyy = 0.0
            for (i in 0 until n) {
                val ux = xs[i] - meanX; val uy = ys[i] - meanY; val wi = weights[i]
                cxx += wi * ux * ux; cxy += wi * ux * uy; cyy += wi * uy * uy
            }
            val diff = cxx - cyy
            val disc = kotlin.math.sqrt(diff * diff + 4.0 * cxy * cxy)
            val lamMin = 0.5 * (cxx + cyy - disc)
            if (kotlin.math.abs(cxy) > 1e-12) {
                val lx = cxy; val ly = lamMin - cxx
                val norm = kotlin.math.hypot(lx, ly) + 1e-12
                a = lx / norm; b = ly / norm
            } else if (cxx <= cyy) {
                a = 1.0; b = 0.0
            } else {
                a = 0.0; b = 1.0
            }
            c = -(a * meanX + b * meanY)
            for (i in 0 until n) dists[i] = kotlin.math.abs(a * xs[i] + b * ys[i] + c)
            val sorted = dists.sortedArray()
            val mad = sorted[n / 2] + 1.0
            for (i in 0 until n) weights[i] = 1.0 / maxOf(1.0, dists[i] / (1.5 * mad))
        }
        return doubleArrayOf(a, b, c)
    }

    var baseStats = evalQuad(qx, qy)
    var changed = false

    for (i in 0 until 4) {
        if (hasMainIn3x3(qx[i], qy[i])) continue
        val prev = (i + 3) and 3
        val next = (i + 1) and 3
        val cx = (qx[0] + qx[1] + qx[2] + qx[3]) * 0.25f
        val cy = (qy[0] + qy[1] + qy[2] + qy[3]) * 0.25f
        val hasOtherEvidence = baseStats[1] > 0.008 ||
            hasOtherAlongSegment(qx[i], qy[i], cx, cy) ||
            hasOtherAlongSegment(qx[i], qy[i], qx[prev], qy[prev]) ||
            hasOtherAlongSegment(qx[i], qy[i], qx[next], qy[next])
        if (!hasOtherEvidence) continue

        val lineA = fitInwardMainBoundaryLine(qx[prev], qy[prev], qx[i], qy[i], cx, cy) ?: continue
        val lineB = fitInwardMainBoundaryLine(qx[i], qy[i], qx[next], qy[next], cx, cy) ?: continue
        val det = lineA[0] * lineB[1] - lineB[0] * lineA[1]
        if (kotlin.math.abs(det) < 1e-6) continue
        val ix = ((lineA[1] * lineB[2] - lineB[1] * lineA[2]) / det).toFloat().coerceIn(0f, maskW.toFloat())
        val iy = ((lineA[2] * lineB[0] - lineB[2] * lineA[0]) / det).toFloat().coerceIn(0f, maskH.toFloat())

        val candX = qx.copyOf().apply { this[i] = ix }
        val candY = qy.copyOf().apply { this[i] = iy }
        if (!isConvexQuad(candX, candY)) continue

        val candStats = evalQuad(candX, candY)
        val newIoU = candStats[0]
        val newOther = candStats[1]
        if (newOther <= baseStats[1] - 0.005 && newIoU >= baseStats[0] + 0.005) {
            qx[i] = ix
            qy[i] = iy
            baseStats = candStats
            changed = true
        }
    }
    return changed
}

/**
 * Symmetric outward `other_page` corner trim: handles cases where a tiny detached `main_page` dot
 * leaks onto an overlapping back sheet corner, pulling a quad corner onto an `other_page` wedge.
 *
 * Uses the largest 4-connected component of `mainMask` (ignoring detached islands) and fits IRLS
 * Huber straight boundary lines along the middle span (t in [0.18, 0.82]) of the two edges incident
 * to each corner. Trims a corner only when:
 * 1. The intersection lies inward inside the current quad, stays convex, and forms a [60, 120] deg angle.
 * 2. The corner moves between 1.5% and 35% of the mask diagonal (naturally protects inferred folded
 *    corners whose straight main_page edges still intersect at the original inferred corner).
 * 3. The removed wedge is heavily `other_page` (>= 70% of other+main, dropping >= 0.4% of main area)
 *    and loses < 1.5% of total `main_page` area.
 */
internal fun repairOutwardOtherPageWedgeCorners(
    qx: FloatArray,
    qy: FloatArray,
    probs: FloatArray,
    maskW: Int,
    maskH: Int,
): Boolean {
    val plane = maskW * maskH
    if (probs.size != 3 * plane) return false
    val mainMask = BooleanArray(plane)
    val otherMask = BooleanArray(plane)
    var mainCount = 0
    for (idx in 0 until plane) {
        val p0 = probs[idx]
        val p1 = probs[plane + idx]
        val p2 = probs[2 * plane + idx]
        if (p2 >= p0 && p2 >= p1) {
            mainMask[idx] = true
            mainCount++
        } else if (p1 >= p0 && p1 > p2) {
            otherMask[idx] = true
        }
    }
    if (mainCount < 200) return false
    return repairOutwardOtherPageWedgeCorners(qx, qy, mainMask, otherMask, mainCount, maskW, maskH)
}

private fun largestConnectedComponent4(mask: BooleanArray, w: Int, h: Int): BooleanArray {
    val plane = w * h
    val labels = IntArray(plane)
    val queue = IntArray(plane)
    var nextLabel = 1
    var bestLabel = 0
    var bestArea = 0
    for (start in 0 until plane) {
        if (!mask[start] || labels[start] != 0) continue
        val label = nextLabel++
        var head = 0
        var tail = 0
        queue[tail++] = start
        labels[start] = label
        while (head < tail) {
            val cur = queue[head++]
            val x = cur % w
            val y = cur / w
            if (x > 0) {
                val nb = cur - 1
                if (mask[nb] && labels[nb] == 0) { labels[nb] = label; queue[tail++] = nb }
            }
            if (x + 1 < w) {
                val nb = cur + 1
                if (mask[nb] && labels[nb] == 0) { labels[nb] = label; queue[tail++] = nb }
            }
            if (y > 0) {
                val nb = cur - w
                if (mask[nb] && labels[nb] == 0) { labels[nb] = label; queue[tail++] = nb }
            }
            if (y + 1 < h) {
                val nb = cur + w
                if (mask[nb] && labels[nb] == 0) { labels[nb] = label; queue[tail++] = nb }
            }
        }
        if (tail > bestArea) {
            bestArea = tail
            bestLabel = label
        }
    }
    if (bestLabel == 0) return mask
    return BooleanArray(plane) { labels[it] == bestLabel }
}

private fun repairOutwardOtherPageWedgeCorners(
    qx: FloatArray,
    qy: FloatArray,
    mainMask: BooleanArray,
    otherMask: BooleanArray,
    mainCount: Int,
    maskW: Int,
    maskH: Int,
): Boolean {
    if (!isConvexQuad(qx, qy)) return false

    // Fast exit when there is negligible other_page inside the current quad (step 2 sampling).
    var origOtherSampled = 0
    for (y in 0 until maskH step 2) {
        val rowOff = y * maskW
        val py = y.toFloat()
        for (x in 0 until maskW step 2) {
            val idx = rowOff + x
            if (otherMask[idx] && pointInConvexQuad(x.toFloat(), py, qx, qy)) {
                origOtherSampled++
            }
        }
    }
    val sampledMain = (mainCount / 4.0).coerceAtLeast(1.0)
    if (origOtherSampled < 8 || origOtherSampled / sampledMain < 0.004) return false

    val largestMain = largestConnectedComponent4(mainMask, maskW, maskH)
    val diag = kotlin.math.hypot(maskW.toDouble(), maskH.toDouble())
    var changed = false

    fun fitInwardMainLine(
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        cx: Float,
        cy: Float,
    ): DoubleArray? {
        val dx = bx - ax
        val dy = by - ay
        val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 8f) return null
        val tx = dx / len
        val ty = dy / len
        var nx = -ty
        var ny = tx
        val mx = 0.5f * (ax + bx)
        val my = 0.5f * (ay + by)
        if (nx * (cx - mx) + ny * (cy - my) < 0f) {
            nx = -nx
            ny = -ny
        }
        val maxWalk = (maxOf(maskW, maskH) / 2).coerceAtLeast(16)
        val xs = ArrayList<Double>(28)
        val ys = ArrayList<Double>(28)
        for (k in 0 until 28) {
            val t = 0.18f + 0.64f * (k.toFloat() / 27f)
            val px = ax + t * dx
            val py = ay + t * dy
            for (s in 0..maxWalk) {
                val sx = kotlin.math.round(px + s * nx).toInt()
                val sy = kotlin.math.round(py + s * ny).toInt()
                if (sx in 0 until maskW && sy in 0 until maskH && largestMain[sy * maskW + sx]) {
                    xs.add(sx.toDouble())
                    ys.add(sy.toDouble())
                    break
                }
            }
        }
        val n = xs.size
        if (n < 8) return null
        val weights = DoubleArray(n) { 1.0 }
        var a = 0.0; var b = 1.0; var c = 0.0
        val dists = DoubleArray(n)
        for (iter in 0 until 6) {
            var wSum = 1e-9; var meanX = 0.0; var meanY = 0.0
            for (i in 0 until n) { wSum += weights[i]; meanX += weights[i] * xs[i]; meanY += weights[i] * ys[i] }
            meanX /= wSum; meanY /= wSum
            var cxx = 0.0; var cxy = 0.0; var cyy = 0.0
            for (i in 0 until n) {
                val ux = xs[i] - meanX; val uy = ys[i] - meanY; val wi = weights[i]
                cxx += wi * ux * ux; cxy += wi * ux * uy; cyy += wi * uy * uy
            }
            val diff = cxx - cyy
            val disc = kotlin.math.sqrt(diff * diff + 4.0 * cxy * cxy)
            val lamMin = 0.5 * (cxx + cyy - disc)
            if (kotlin.math.abs(cxy) > 1e-12) {
                val lx = cxy; val ly = lamMin - cxx
                val norm = kotlin.math.hypot(lx, ly) + 1e-12
                a = lx / norm; b = ly / norm
            } else if (cxx <= cyy) {
                a = 1.0; b = 0.0
            } else {
                a = 0.0; b = 1.0
            }
            c = -(a * meanX + b * meanY)
            for (i in 0 until n) dists[i] = kotlin.math.abs(a * xs[i] + b * ys[i] + c)
            val sorted = dists.sortedArray()
            val mad = sorted[n / 2] + 1.0
            for (i in 0 until n) weights[i] = 1.0 / maxOf(1.0, dists[i] / (1.5 * mad))
        }
        return doubleArrayOf(a, b, c)
    }

    for (i in 0 until 4) {
        val prev = (i + 3) and 3
        val next = (i + 1) and 3
        val cx = (qx[0] + qx[1] + qx[2] + qx[3]) * 0.25f
        val cy = (qy[0] + qy[1] + qy[2] + qy[3]) * 0.25f

        val lineA = fitInwardMainLine(qx[prev], qy[prev], qx[i], qy[i], cx, cy) ?: continue
        val lineB = fitInwardMainLine(qx[i], qy[i], qx[next], qy[next], cx, cy) ?: continue
        val det = lineA[0] * lineB[1] - lineB[0] * lineA[1]
        if (kotlin.math.abs(det) < 1e-6) continue
        val ix = ((lineA[1] * lineB[2] - lineB[1] * lineA[2]) / det).toFloat().coerceIn(0f, (maskW - 1).toFloat())
        val iy = ((lineA[2] * lineB[0] - lineB[2] * lineA[0]) / det).toFloat().coerceIn(0f, (maskH - 1).toFloat())

        val moveFrac = kotlin.math.hypot((ix - qx[i]).toDouble(), (iy - qy[i]).toDouble()) / diag
        if (moveFrac < 0.015 || moveFrac > 0.35) continue
        if (!pointInConvexQuad(ix, iy, qx, qy)) continue

        val candX = qx.copyOf().apply { this[i] = ix }
        val candY = qy.copyOf().apply { this[i] = iy }
        if (!isConvexQuad(candX, candY)) continue
        val cornerAngle = quadAnglesDeg(candX, candY)[i]
        if (cornerAngle < 60.0 || cornerAngle > 120.0) continue

        // Measure removed wedge W = (in current quad) AND (outside candidate quad).
        var wedgeOther = 0
        var wedgeMain = 0
        for (y in 0 until maskH step 2) {
            val rowOff = y * maskW
            val py = y.toFloat()
            for (x in 0 until maskW step 2) {
                val idx = rowOff + x
                if (!otherMask[idx] && !mainMask[idx]) continue
                val px = x.toFloat()
                if (pointInConvexQuad(px, py, qx, qy) && !pointInConvexQuad(px, py, candX, candY)) {
                    if (otherMask[idx]) wedgeOther++ else wedgeMain++
                }
            }
        }
        val otherDom = wedgeOther.toDouble() / maxOf(1, wedgeOther + wedgeMain)
        val mainLossFrac = wedgeMain.toDouble() / sampledMain
        val otherDropFrac = wedgeOther.toDouble() / sampledMain
        if (wedgeOther >= 8 && otherDom >= 0.70 && mainLossFrac < 0.015 && otherDropFrac >= 0.004) {
            qx[i] = ix
            qy[i] = iy
            changed = true
        }
    }
    return changed
}

/** Inverse of 90-degree clockwise landscape-to-portrait rotation for both Quad coordinates and 3-class planar mask probabilities. */
internal fun unrotateCw90Prediction(rotPred: StillPrediction, origHeight: Int): StillPrediction {
    val origQuad = rotPred.quad?.let { q ->
        fun unrot(pt: PointF) = PointF(pt.y, (origHeight - 1f) - pt.x)
        Quad(
            topLeft = unrot(q.topRight),
            topRight = unrot(q.bottomRight),
            bottomRight = unrot(q.bottomLeft),
            bottomLeft = unrot(q.topLeft),
        )
    }
    val rotProbs = rotPred.probabilities
    val rw = rotPred.maskWidth
    val rh = rotPred.maskHeight
    if (rotProbs == null || rotProbs.size != 3 * rw * rh) {
        return StillPrediction(origQuad, null, rh, rw)
    }
    val ow = rh
    val oh = rw
    val plane = ow * oh
    val origProbs = FloatArray(3 * plane)
    for (c in 0 until 3) {
        val cOff = c * plane
        for (oy in 0 until oh) {
            val rx = oh - 1 - oy
            val dstRow = cOff + oy * ow
            for (ox in 0 until ow) {
                origProbs[dstRow + ox] = rotProbs[cOff + ox * rw + rx]
            }
        }
    }
    return StillPrediction(origQuad, origProbs, ow, oh)
}

/** Coordinates use source pixels; masks are resampled onto a source-aligned square grid. */
internal data class StillPrediction(
    val quad: Quad?,
    val probabilities: FloatArray? = null,
    val maskWidth: Int = 192,
    val maskHeight: Int = 192,
)

internal object StillPreloadGuard {
    @Volatile var liveCameraActive: Boolean = false

    fun shouldSkip(skipIfLiveCameraActive: Boolean): Boolean =
        skipIfLiveCameraActive && liveCameraActive

    inline fun executeIfAllowed(skipIfLiveCameraActive: Boolean, block: () -> Unit): Boolean {
        if (shouldSkip(skipIfLiveCameraActive)) return false
        block()
        return true
    }
}
