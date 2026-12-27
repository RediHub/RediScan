package com.redisense.rediscan.feature.capture

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.media.ImageReader
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor
import java.util.UUID
import com.redisense.rediscan.core.data.CameraCompatibilityReport
import com.redisense.rediscan.core.data.CameraCompatibilityRow
import com.redisense.rediscan.core.data.YuvSupportStatus
import org.json.JSONArray
import org.json.JSONObject

internal class YuvCompatibilityChecker(private val context: Context) {
    private val mutex = Mutex()
    private val prefs by lazy { context.getSharedPreferences("yuv_compatibility", Context.MODE_PRIVATE) }
    private var activeKey: String? = null
    private var checked = emptyMap<YuvCaptureRoute, Boolean>()
    private val missingIdentity = UUID.randomUUID().toString()

    fun warmPrefs() {
        prefs
    }

    suspend fun cachedSnapshot(
        cameraId: String,
        cacheCandidates: List<YuvCaptureRoute>,
    ): Map<YuvCaptureRoute, Boolean> = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadCache(cameraId, cacheCandidates)
            checked
        }
    }

    @SuppressLint("NewApi") // Caller gates the existing API 33+ capture path.
    suspend fun check(cameraId: String, candidates: List<YuvCaptureRoute>, cacheCandidates: List<YuvCaptureRoute> = candidates,
        deviceProvider: suspend () -> CameraDevice,
    ): YuvCompatibilityResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                // Firmware, app stream-policy revision, camera and exact declarations invalidate
                // results. ANDROID_ID prevents a restored backup from trusting another device's scan.
                loadCache(cameraId, cacheCandidates)
                var device: CameraDevice? = null
                val result = checkYuvCompatibility(candidates, checked) { route ->
                    // Cached checks do not wait for an open device. CameraX can restore its
                    // lifecycle binding while backgrounded, when no device should be open.
                    val activeDevice = device ?: deviceProvider().also { device = it }
                    check(activeDevice.id == cameraId) { "The selected camera changed during its compatibility check" }
                    querySession(activeDevice, route)
                }
                currentCoroutineContext().ensureActive()
                checked = checked + result.checked
                persist()
                result
            }
        }

    suspend fun rememberTest(cameraId: String, candidates: List<YuvCaptureRoute>, result: YuvManualTestResult,
        report: CameraCompatibilityReport,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadCache(cameraId, candidates)
            // The explicit test replaces old results, including formerly positive routes
            // which could not be verified this time. Canceled tests never reach this write.
            checked = result.checked
            persist(report)
        }
    }

    suspend fun loadReport(): CameraCompatibilityReport? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val encoded = prefs.getString("report", null) ?: return@withLock null
            val report = runCatching { decodeReport(encoded) }.getOrNull() ?: return@withLock null
            if (!matchesSavedIdentity(prefs.getString("report_identity", null), report.cameraId, emptyList())) {
                return@withLock null
            }
            val key = identityKey(report.cameraId, emptyList())
            if (prefs.getString("report_identity", null) != key) {
                check(prefs.edit().putString("report_identity", key).commit()) { "Could not preserve saved camera results" }
            }
            report
        }
    }

    private fun deviceIdentity(): String = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        ?.takeIf { it.isNotBlank() } ?: missingIdentity

    private fun firmwareIdentity(): String =
        "${Build.FINGERPRINT}:${BuildConfig.EXPERIMENTAL_SAMSUNG_STREAMS}:${BuildConfig.DIAGNOSTIC_A55_YUV_SESSION_PROBE}"

    private fun identityKey(cameraId: String, candidates: List<YuvCaptureRoute>): String =
        yuvCompatibilityCacheKey(deviceIdentity(), firmwareIdentity(), cameraId, candidates)

    private fun matchesSavedIdentity(key: String?, cameraId: String, candidates: List<YuvCaptureRoute>): Boolean =
        isCompatibleYuvCacheKey(key, deviceIdentity(), firmwareIdentity(), cameraId, candidates)

    private fun loadCache(cameraId: String, candidates: List<YuvCaptureRoute>) {
        val key = identityKey(cameraId, candidates)
        if (activeKey != key) {
            activeKey = key
            checked = if (matchesSavedIdentity(prefs.getString("key", null), cameraId, candidates)) cachedYuvCompatibility(candidates,
                prefs.getStringSet("supported", emptySet()).orEmpty(),
                prefs.getStringSet("rejected", emptySet()).orEmpty()) else emptyMap()
        }
    }

    suspend fun reject(routes: List<YuvCaptureRoute>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (activeKey != null) {
                checked = checked + routes.associateWith { false }
                persist()
            }
        }
    }

    private fun persist(report: CameraCompatibilityReport? = null) {
        val editor = prefs.edit().apply {
            putString("key", activeKey)
            putStringSet("supported", checked.filterValues { it }.keys.map { it.cacheId }.toSet())
            putStringSet("rejected", checked.filterValues { !it }.keys.map { it.cacheId }.toSet())
            if (report != null) {
                putString("report_identity", identityKey(report.cameraId, emptyList()))
                putString("report", encodeReport(report))
            }
        }
        // All callers are on Dispatchers.IO. Complete the disk write before declaring the
        // test complete, including when an APK update immediately stops the app process.
        check(editor.commit()) { "Could not save camera compatibility results" }
    }

    @SuppressLint("NewApi")
    fun querySession(device: CameraDevice, route: YuvCaptureRoute): Boolean {
        // These surfaces have no configured session and receive no buffers or shutter requests.
        ImageReader.newInstance(PIXEL_METERING_WIDTH, PIXEL_METERING_HEIGHT, ImageFormat.YUV_420_888, PIXEL_METERING_MAX_IMAGES).use { metering ->
            ImageReader.newInstance(route.resolution.width, route.resolution.height, ImageFormat.YUV_420_888, PIXEL_PICTURE_MAX_IMAGES).use { picture ->
                val configuration = pixelSessionConfiguration(metering, picture, route.format,
                    Executor { it.run() }, object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) = Unit
                        override fun onConfigureFailed(session: CameraCaptureSession) = Unit
                    }, route.physicalCameraId)
                return device.isSessionConfigurationSupported(configuration)
            }
        }
    }

}

private fun encodeReport(report: CameraCompatibilityReport): String = JSONObject().apply {
    put("camera", report.cameraId)
    put("model", report.deviceModel)
    put("time", report.completedAtMs)
    put("rows", JSONArray().apply {
        report.rows.forEach { row -> put(JSONObject().apply {
            put("width", row.width); put("height", row.height); put("label", row.label)
            put("status", row.status.name); put("detail", row.detail)
        }) }
    })
}.toString()

private fun decodeReport(value: String): CameraCompatibilityReport {
    val json = JSONObject(value)
    val rows = json.getJSONArray("rows")
    return CameraCompatibilityReport(json.getString("camera"), json.getString("model"), json.getLong("time"),
        (0 until rows.length()).map { index -> rows.getJSONObject(index).let {
            CameraCompatibilityRow(it.getInt("width"), it.getInt("height"), it.getString("label"),
                YuvSupportStatus.valueOf(it.getString("status")), it.getString("detail"))
        } })
}
