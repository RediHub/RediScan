package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.os.SystemClock
import com.redisense.rediscan.core.imaging.NativeImaging
import kotlinx.coroutines.*
import java.io.File

internal data class MultiFrameCaptureReport(
    val acquiredAtMs: Long,
    val capturePerFrameMs: Long,
    val mergeMs: Long,
    val notice: String,
    val detectorBitmap: Bitmap? = null,
)

/** Extra shots are expendable. The already-acquired baseline remains available on failure. */
internal object MultiFrameCapture {
    suspend fun stage(
        session: PersistentCameraSession,
        base: CapturedPixelFrame,
        frameCount: Int,
        requestedHdr: Boolean,
        requestedFusion: Boolean,
        baseCaptureMs: Long,
        outputFile: File,
        canCaptureExtra: () -> Boolean,
        sceneStable: Boolean = false,
    ): MultiFrameCaptureReport {
        val frames = mutableListOf<OwnedYuvFrame>()
        val notes = mutableListOf<String>()
        var bitmap: Bitmap? = null
        var capturePerFrameMs = baseCaptureMs
        try {
            // Keep the hardware Image alive until packing succeeds, so allocation failure can
            // still use the established single-image staging path without another shutter.
            try {
                frames += OwnedYuvFrame.copy(base)
            } catch (failure: Throwable) {
                if (failure !is Exception && failure !is OutOfMemoryError) throw failure
                currentCoroutineContext().ensureActive()
                val acquiredAt = SystemClock.elapsedRealtime()
                prepareOwnedCapture(base) { ExperimentalPixelCapture.stage(it, outputFile) }
                return MultiFrameCaptureReport(acquiredAt, baseCaptureMs, 0,
                    "Single frame; fusion storage unavailable (${failure.javaClass.simpleName}).")
            }
            val metadata = base.metadata ?: CaptureFrameMetadata(base.image.timestamp, null, null, null)
            base.close()
            // HDR requires measured exposure metadata, including on cameras which advertise
            // compensation but do not publish sensor exposure/ISO in their capture results.
            val knownExposure = metadata.exposureNs?.let { it > 0 } == true &&
                metadata.sensitivity?.let { it > 0 } == true
            val useHdrControls = requestedHdr && knownExposure
            val decision = chooseAdaptiveFusionFrameCount(
                maxFrameCount = frameCount,
                requestedHdr = requestedHdr,
                requestedFusion = requestedFusion,
                sensitivityIso = metadata.sensitivity,
                exposureNs = metadata.exposureNs,
                sceneStable = sceneStable,
            )
            decision.note?.let(notes::add)
            val plan = planFrameExposures(useHdrControls, decision.frameCount, metadata,
                session.exposureCapabilities, fusion = requestedFusion)
            plan.reason?.let(notes::add)
            if (requestedHdr && !knownExposure) notes += if (requestedFusion)
                "Exposure metadata unavailable; using same-exposure fusion."
            else "Exposure metadata unavailable; HDR bracket not verified."
            var verifiedHdr = false
            val extraStartedAt = SystemClock.elapsedRealtime()
            var nextExtraIndex = 0
            if (plan.extras.size >= 2 && !useHdrControls && canCaptureExtra()) {
                var burstFrames: List<CapturedPixelFrame>? = null
                try {
                    withTimeout(EXTRA_CAPTURE_BUDGET_MS) {
                        val startedAt = SystemClock.elapsedRealtime()
                        val capturedList = session.captureBurst(base.rotationDegrees, plan.extras).also { burstFrames = it }
                        if (capturedList.isNotEmpty()) {
                            capturePerFrameMs = maxOf(capturePerFrameMs, (SystemClock.elapsedRealtime() - startedAt) / capturedList.size)
                        }
                        for (captured in capturedList) {
                            currentCoroutineContext().ensureActive()
                            val candidate = captured.metadata ?: CaptureFrameMetadata(captured.image.timestamp, null, null, null)
                            check(captured.image.width == frames[0].width && captured.image.height == frames[0].height &&
                                compatibleFusionFrame(metadata, candidate, hdr = false)) { "Extra frame changed lens, exposure or dimensions" }
                            frames += OwnedYuvFrame.copy(captured)
                            nextExtraIndex++
                        }
                    }
                } catch (failure: Throwable) {
                    if (failure !is Exception && failure !is OutOfMemoryError) throw failure
                    currentCoroutineContext().ensureActive()
                    // Fall back gracefully to sequential capture for remaining frames.
                } finally {
                    burstFrames?.forEach { it.close() }
                }
            }
            for (extraIndex in nextExtraIndex until plan.extras.size) {
                val control = plan.extras[extraIndex]
                currentCoroutineContext().ensureActive()
                if (!canCaptureExtra()) { notes += "Camera or flash changed; extra frames stopped."; break }
                val remainingMs = EXTRA_CAPTURE_BUDGET_MS - (SystemClock.elapsedRealtime() - extraStartedAt)
                if (remainingMs <= 0L) { notes += "Extra-frame time limit reached."; break }
                var extra: CapturedPixelFrame? = null
                try {
                    withTimeout(remainingMs) {
                        val startedAt = SystemClock.elapsedRealtime()
                        val captured = session.capture(base.rotationDegrees, control).also { extra = it }
                        capturePerFrameMs = maxOf(capturePerFrameMs, SystemClock.elapsedRealtime() - startedAt)
                        val candidate = captured.metadata ?: CaptureFrameMetadata(captured.image.timestamp, null, null, null)
                        val isHdrBracket = plan.hdrExtraStartIndex?.let { extraIndex >= it } == true
                        check(captured.image.width == frames[0].width && captured.image.height == frames[0].height &&
                            compatibleFusionFrame(metadata, candidate, hdr = isHdrBracket)) { "Extra frame changed lens, exposure or dimensions" }
                        if (isHdrBracket) {
                            check(confirmedHdrBracket(metadata, candidate)) { "Camera did not deliver the requested HDR exposure" }
                        }
                        // Publish ownership before leaving the timeout scope: a cancellation
                        // at its return boundary cannot strand an allocated native buffer.
                        frames += OwnedYuvFrame.copy(captured)
                        if (isHdrBracket) verifiedHdr = true
                    }
                } catch (failure: Throwable) {
                    if (failure !is Exception && failure !is OutOfMemoryError) throw failure
                    currentCoroutineContext().ensureActive()
                    notes += if (failure is TimeoutCancellationException) "Extra-frame time limit reached."
                        else "Extra frame unavailable (${failure.message ?: failure.javaClass.simpleName})."
                    break
                } finally {
                    extra?.close()
                }
            }
            val acquiredAt = SystemClock.elapsedRealtime()
            val first = frames[0]
            val swap = first.rotationDegrees == 90 || first.rotationDegrees == 270
            val mergeStartedAt = SystemClock.elapsedRealtime()
            var report: IntArray? = null
            var rowFallback = false
            withContext(Dispatchers.Default) {
                currentCoroutineContext().ensureActive()
                val output = try {
                    Bitmap.createBitmap(if (swap) first.height else first.width,
                        if (swap) first.width else first.height, Bitmap.Config.ARGB_8888).also { bitmap = it }
                } catch (_: OutOfMemoryError) {
                    rowFallback = true
                    notes += "Bitmap allocation exceeded memory budget; original frame streamed losslessly."
                    return@withContext
                }
                if (frames.size > 1) {
                    try {
                        report = NativeImaging.fuseYuvFrames(frames.flatMap { it.planes.asList() }.toTypedArray(),
                            first.width, first.height, frames.map { it.matrix }.toIntArray(),
                            frames.map { it.fullRange }.toBooleanArray(), verifiedHdr, first.rotationDegrees, output)
                    } catch (_: OutOfMemoryError) {
                        notes += "Merge exceeded memory budget; original frame retained."
                    }
                }
                if (report == null) {
                    if (frames.size > 1) notes += "Merge unavailable; original frame retained."
                    check(NativeImaging.yuv420ToBitmap(first.planes[0], first.planes[1], first.planes[2],
                        first.width, first.height, first.width, 1, (first.width + 1) / 2, 1,
                        (first.width + 1) / 2, 1, first.rotationDegrees, first.matrix, first.fullRange, output)) {
                        "Could not prepare the original YUV frame"
                    }
                    report = intArrayOf(1, 0, frames.size - 1, 0)
                }
                currentCoroutineContext().ensureActive()
            }
            val mergeMs = SystemClock.elapsedRealtime() - mergeStartedAt
            val capturedCount = frames.size
            // Only the baseline stays alive through PNG compression. If even the PNG row
            // allocation fails, release the full bitmap and stream the baseline in one row.
            frames.drop(1).forEach { it.close() }
            if (!rowFallback) {
                try {
                    LosslessBitmapStager.stage(checkNotNull(bitmap), outputFile)
                } catch (_: OutOfMemoryError) {
                    currentCoroutineContext().ensureActive()
                    bitmap?.recycle()
                    bitmap = null
                    rowFallback = true
                    notes += "PNG staging exceeded memory budget; original frame streamed losslessly."
                }
            }
            if (rowFallback) {
                LosslessYuvRowStager.stage(first, outputFile)
                report = intArrayOf(1, 0, capturedCount - 1, 0)
            }
            val detectorBitmap = if (!rowFallback && bitmap != null) {
                try {
                    val src = checkNotNull(bitmap)
                    val (detW, detH) = computeStillDecodeTarget(src.width, src.height, 1280)
                    val scaled = Bitmap.createScaledBitmap(src, detW, detH, true)
                    if (scaled === src) src.copy(Bitmap.Config.ARGB_8888, false) else scaled
                } catch (_: OutOfMemoryError) {
                    null
                }
            } else null
            val used = checkNotNull(report)[0]
            val hdrUsed = verifiedHdr && report?.getOrNull(3) == 1
            if (requestedHdr && !hdrUsed) notes += "HDR did not contribute to the saved frame."
            val label = if (used == 1) "Single frame" else if (hdrUsed) "HDR exposure fusion" else "Frame fusion"
            val detail = "$label: $used/$capturedCount frames used (limit $frameCount); merge $mergeMs ms."
            return MultiFrameCaptureReport(acquiredAt, capturePerFrameMs, mergeMs,
                (listOf(detail) + notes).joinToString(" "), detectorBitmap)
        } finally {
            base.close()
            frames.forEach { it.close() }
            bitmap?.recycle()
        }
    }

    private const val EXTRA_CAPTURE_BUDGET_MS = 4_000L
}
