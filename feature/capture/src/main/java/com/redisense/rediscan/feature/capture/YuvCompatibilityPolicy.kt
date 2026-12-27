package com.redisense.rediscan.feature.capture

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import java.security.MessageDigest

internal data class YuvCaptureRoute(val resolution: CaptureResolution, val format: CapturePixelFormat, val physicalCameraId: String? = null) {
    init { require(format.isYuv) }
    val cacheId: String get() = "${resolution.width}x${resolution.height}:${format.name}:${format.samsungStreamUseCase}:${physicalCameraId.orEmpty()}"
}

/** Candidates are declarations, not support. Only a positive exact-session query enables one. */
internal fun yuvCompatibilityCandidates(capabilities: CapturePixelCapabilities, widePhysicalId: String? = null): List<YuvCaptureRoute> {
    fun eligible(size: CaptureResolution) = size.width > 0 && size.height > 0 &&
        size.pixelCount <= MAX_JPEG_FREE_CAPTURE_PIXELS &&
        abs(size.width.toDouble() / size.height - 4.0 / 3.0) < 0.02
    val publicSizes = capabilities.publicYuvSizes.filter { !it.vendorOnly && eligible(it) }
    val routes = buildList {
        publicSizes.forEach { add(YuvCaptureRoute(it, CapturePixelFormat.YUV)) }
        capabilities.samsungPictureYuvSizes.filter { eligible(it) && it.label in listOf("24M", "50M") }.forEach {
            add(YuvCaptureRoute(it.copy(vendorOnly = true), CapturePixelFormat.SAMSUNG_YUV_PICTURE))
        }
        capabilities.samsungHighresYuvSizes.filter { eligible(it) && it.label in listOf("24M", "50M") }.forEach {
            add(YuvCaptureRoute(it.copy(vendorOnly = true), CapturePixelFormat.SAMSUNG_YUV_HIGHRES))
        }
        capabilities.samsungSessionProbeSizes.filter { eligible(it) && it.label in listOf("24M", "50M") }.filter { probe ->
            publicSizes.none { it.width == probe.width && it.height == probe.height } &&
                capabilities.samsungPictureYuvSizes.none { it.width == probe.width && it.height == probe.height }
        }.forEach { add(YuvCaptureRoute(it.copy(vendorOnly = true), CapturePixelFormat.SAMSUNG_YUV_SESSION_PROBE)) }
    }.map { it.copy(physicalCameraId = wideLensForResolution(it.resolution, widePhysicalId)) }.distinct().sortedWith(compareBy<YuvCaptureRoute> { it.format != CapturePixelFormat.YUV }
        .thenByDescending { it.resolution.pixelCount }.thenBy { it.format.ordinal })
    // Small sensors still get their largest available output. On larger sensors, omit
    // sub-megapixel preview sizes from the document capture picker and from the scan.
    val largest = routes.maxOfOrNull { it.resolution.pixelCount } ?: return emptyList()
    return routes.filter { it.resolution.pixelCount >= 1_000_000 || it.resolution.pixelCount == largest }
}

internal fun yuvResolutionChoices(routes: List<YuvCaptureRoute>): List<CaptureResolution> = routes
    .map { it.resolution }.sortedWith(compareByDescending<CaptureResolution> { it.pixelCount }.thenBy { it.vendorOnly })
    .distinctBy { it.label }
    .let { list -> list.filterNot { it.label == "3M" }.ifEmpty { list } }

internal fun chooseYuvResolution(choices: List<CaptureResolution>, requested: CaptureResolution?): CaptureResolution? =
    choices.firstOrNull { it.width == requested?.width && it.height == requested.height }
        // Compatibility retesting can replace a stream with another size of the same MP setting.
        ?: requested?.let { saved -> choices.firstOrNull { it.label == saved.label } }
        ?: choices.firstOrNull()

internal data class YuvCompatibilityResult(val checked: Map<YuvCaptureRoute, Boolean>, val problem: String? = null) {
    val supported: List<YuvCaptureRoute> get() = checked.filterValues { it }.keys.toList()
}

/** Unavailable queries, resource failures and cancellation must never become cached rejection. */
internal suspend fun checkYuvCompatibility(
    candidates: List<YuvCaptureRoute>,
    cached: Map<YuvCaptureRoute, Boolean>,
    query: suspend (YuvCaptureRoute) -> Boolean,
): YuvCompatibilityResult {
    val checked = cached.filterKeys { it in candidates }.toMutableMap()
    var problem: String? = null
    for (route in candidates) {
        currentCoroutineContext().ensureActive()
        if (route in checked) continue
        try {
            val supported = query(route)
            currentCoroutineContext().ensureActive()
            checked[route] = supported
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnsupportedOperationException) {
            problem = "This camera cannot check uncompressed capture support."
            break
        } catch (e: IllegalArgumentException) {
            checked[route] = false
        } catch (e: Exception) {
            // A busy/disconnected/closed device affects the whole scan, not just this size.
            problem = "Couldn't finish checking uncompressed capture. Reopen the camera to retry."
            break
        }
    }
    return YuvCompatibilityResult(checked, problem)
}

internal fun cachedYuvCompatibility(
    candidates: List<YuvCaptureRoute>, supported: Set<String>, rejected: Set<String>,
): Map<YuvCaptureRoute, Boolean> = candidates.mapNotNull { route ->
    when {
        route.cacheId in supported && route.cacheId !in rejected -> route to true
        route.cacheId in rejected && route.cacheId !in supported -> route to false
        else -> null
    }
}.toMap()

// Increment only when the tested stream layout/support policy changes, not on APK updates.
private const val LEGACY_VERSIONED_YUV_POLICY = "yuv-session-v4-persistent-wide-640x480-reader3-still2"
internal const val YUV_CACHE_POLICY_REVISION = LEGACY_VERSIONED_YUV_POLICY

internal fun yuvCompatibilityCacheKey(
    deviceIdentity: String, firmware: String, cameraId: String, candidates: List<YuvCaptureRoute>,
    streamPolicyRevision: String = YUV_CACHE_POLICY_REVISION,
): String = compatibilityIdentityDigest(listOf(streamPolicyRevision, deviceIdentity, firmware, cameraId) +
    candidates.map { it.cacheId }.sorted())

/** Recover the exact former v4 keys from shipped builds 0–32 without trusting another device. */
internal fun isCompatibleYuvCacheKey(
    storedKey: String?, deviceIdentity: String, firmware: String, cameraId: String,
    candidates: List<YuvCaptureRoute>, streamPolicyRevision: String = YUV_CACHE_POLICY_REVISION,
): Boolean {
    if (storedKey == null) return false
    if (storedKey == yuvCompatibilityCacheKey(deviceIdentity, firmware, cameraId, candidates, streamPolicyRevision)) return true
    // A future camera-policy revision must not migrate results for the old stream layout.
    if (streamPolicyRevision != LEGACY_VERSIONED_YUV_POLICY) return false
    val routes = candidates.map { it.cacheId }.sorted()
    return (0..32).any { legacyVersion ->
        storedKey == compatibilityIdentityDigest(listOf(LEGACY_VERSIONED_YUV_POLICY, deviceIdentity,
            firmware, cameraId, legacyVersion.toString()) + routes)
    }
}

private fun compatibilityIdentityDigest(input: List<String>): String {
    // Length framing prevents ambiguous concatenation of identities or declarations.
    return MessageDigest.getInstance("SHA-256").digest(input.joinToString("") { "${it.length}:$it" }.toByteArray())
        .joinToString("") { "%02x".format(it) }
}
