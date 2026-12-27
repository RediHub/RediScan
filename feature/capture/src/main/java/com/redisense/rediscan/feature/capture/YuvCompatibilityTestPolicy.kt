package com.redisense.rediscan.feature.capture

import com.redisense.rediscan.core.data.CameraCompatibilityRow
import com.redisense.rediscan.core.data.YuvSupportStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class YuvRouteTestResult(val supported: Boolean?, val detail: String)
internal data class YuvManualTestResult(val routes: Map<YuvCaptureRoute, YuvRouteTestResult>) {
    val checked: Map<YuvCaptureRoute, Boolean> get() = routes.mapNotNull { (route, result) ->
        result.supported?.let { route to it }
    }.toMap()
}

/** Samsung's declared vendor routes need real configuration, independent of a standard query. */
internal suspend fun testYuvRoute(
    route: YuvCaptureRoute,
    query: suspend () -> Boolean,
    configure: suspend () -> Unit,
): YuvRouteTestResult {
    val declaredVendor = route.format == CapturePixelFormat.SAMSUNG_YUV_PICTURE ||
        route.format == CapturePixelFormat.SAMSUNG_YUV_HIGHRES
    var queryFailure: String? = null
    val supported = try {
        query().also { currentCoroutineContext().ensureActive() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: UnsupportedOperationException) {
        val detail = "Camera cannot query this session: ${e.message.orEmpty()}"
        queryFailure = detail
        if (!declaredVendor) return YuvRouteTestResult(null, detail)
        null
    } catch (e: IllegalArgumentException) {
        val detail = "Session query rejected the configuration: ${e.message.orEmpty()}"
        queryFailure = detail
        if (!declaredVendor) return YuvRouteTestResult(false, detail)
        null
    } catch (e: Exception) {
        return YuvRouteTestResult(null, "Camera check failed: ${e.message ?: e.javaClass.simpleName}")
    }
    val queryDetail = queryFailure ?: when (supported) {
        true -> "YUV session query passed."
        false -> "YUV session query reported unsupported."
        null -> "Standard query could not validate the Samsung session."
    }
    if (!declaredVendor) return YuvRouteTestResult(supported, queryDetail)
    return try {
        configure()
        currentCoroutineContext().ensureActive()
        YuvRouteTestResult(true, "YUV session configured without taking a photo. $queryDetail")
    } catch (e: CancellationException) {
        throw e
    } catch (e: CaptureCapabilityFailure) {
        YuvRouteTestResult(false, "YUV configuration rejected: ${e.message.orEmpty()}. $queryDetail")
    } catch (e: IllegalArgumentException) {
        YuvRouteTestResult(false, "Invalid YUV configuration: ${e.message.orEmpty()}. $queryDetail")
    } catch (e: Exception) {
        // onConfigureFailed can reflect resource pressure. It is not a permanent capability verdict.
        YuvRouteTestResult(null, "Couldn't configure the YUV session: ${e.message ?: e.javaClass.simpleName}. $queryDetail")
    }
}

internal suspend fun runYuvRouteTests(
    candidates: List<YuvCaptureRoute>,
    onProgress: (Int, Int, YuvCaptureRoute) -> Unit,
    test: suspend (YuvCaptureRoute) -> YuvRouteTestResult,
): YuvManualTestResult {
    val unique = candidates.distinct().sortedWith(compareBy<YuvCaptureRoute> { it.format != CapturePixelFormat.YUV }
        .thenByDescending { it.resolution.pixelCount }.thenBy { it.format.ordinal })
    val results = linkedMapOf<YuvCaptureRoute, YuvRouteTestResult>()
    for ((index, route) in unique.withIndex()) {
        currentCoroutineContext().ensureActive()
        onProgress(index + 1, unique.size, route)
        results[route] = test(route)
    }
    return YuvManualTestResult(results)
}

internal fun yuvCompatibilityRows(
    detected: List<CaptureResolution>, candidates: List<YuvCaptureRoute>, result: YuvManualTestResult,
): List<CameraCompatibilityRow> = detected.filter(::isCompatibilityTestSize).distinctBy { it.width to it.height }.sortedByDescending { it.pixelCount }.map { size ->
    val matching = candidates.filter { it.resolution.width == size.width && it.resolution.height == size.height }
    val tested = matching.mapNotNull { result.routes[it] }
    val positive = tested.firstOrNull { it.supported == true }
    val (status, detail) = when {
        positive != null -> YuvSupportStatus.SUPPORTED to positive.detail
        size.pixelCount > MAX_JPEG_FREE_CAPTURE_PIXELS ->
            YuvSupportStatus.NOT_TESTED to "Above the app's 51MP limit; not tested."
        matching.isEmpty() -> YuvSupportStatus.UNSUPPORTED to "This camera does not offer a usable YUV output at this size."
        tested.size != matching.size || tested.any { it.supported == null } ->
            YuvSupportStatus.NOT_TESTED to (tested.firstOrNull { it.supported == null }?.detail ?: "Test did not finish for this size.")
        else -> YuvSupportStatus.UNSUPPORTED to tested.joinToString(" ") { it.detail }.ifBlank { "YUV session unsupported." }
    }
    CameraCompatibilityRow(size.width, size.height, size.label, status, detail)
}
