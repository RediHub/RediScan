package com.redisense.rediscan.core.data

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** App-only experimental preference. Never changes system camera settings. */
@Singleton
class CapturePipelinePrefs @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("capture_pipeline", Context.MODE_PRIVATE)
    private val _jpegFreeEnabled = MutableStateFlow(prefs.getBoolean("jpeg_free", true))
    val jpegFreeEnabled = _jpegFreeEnabled.asStateFlow()
    private val _multiFrameMode = MutableStateFlow(readMultiFrameMode())
    val multiFrameMode = _multiFrameMode.asStateFlow()
    private val _lastCapture = MutableStateFlow<String?>(null)
    val lastCapture = _lastCapture.asStateFlow()
    private val _lastProcessing = MutableStateFlow<String?>(null)
    val lastProcessing = _lastProcessing.asStateFlow()
    private val _lastOcr = MutableStateFlow<String?>(null)
    val lastOcr = _lastOcr.asStateFlow()
    private val _cameraCompatibility = MutableStateFlow<String?>(null)
    val cameraCompatibility = _cameraCompatibility.asStateFlow()

    private val _livePreview = MutableStateFlow<String?>(null)
    val livePreview = _livePreview.asStateFlow()
    private val _mlBackend = MutableStateFlow<String?>(null)
    val mlBackend = _mlBackend.asStateFlow()
    private val _stillTrace = MutableStateFlow<String?>(null)
    val stillTrace = _stillTrace.asStateFlow()
    private val cameraEventsLock = Any()
    private val cameraEventsBuffer = ArrayDeque<String>(25)
    private var cameraOpenOriginMs: Long = 0L
    private val timeFormatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val _cameraStartupEvents = MutableStateFlow<List<String>>(emptyList())
    val cameraStartupEvents = _cameraStartupEvents.asStateFlow()

    fun setJpegFreeEnabled(enabled: Boolean) {
        prefs.edit { putBoolean("jpeg_free", enabled) }
        _jpegFreeEnabled.value = enabled
    }

    fun setMultiFrameMode(mode: CaptureMultiFrameMode) {
        prefs.edit { putString(MULTI_FRAME_MODE_KEY, mode.name) }
        _multiFrameMode.value = mode
    }

    fun getMultiFrameMode(): CaptureMultiFrameMode = _multiFrameMode.value

    private fun readMultiFrameMode(): CaptureMultiFrameMode =
        prefs.getString(MULTI_FRAME_MODE_KEY, null)
            ?.let { stored -> CaptureMultiFrameMode.entries.firstOrNull { it.name == stored } }
            ?: CaptureMultiFrameMode.FUSION

    // Session-only feedback: no diagnostic files or per-shot history on the device.
    fun reportPreview(message: String) { _livePreview.value = message }
    fun reportMlBackend(message: String) { _mlBackend.value = message }
    fun reportStillTrace(message: String) { _stillTrace.value = message }
    fun reportCapture(message: String) { _lastCapture.value = message }
    fun reportProcessing(message: String) { _lastProcessing.value = message }
    fun reportOcr(message: String) { _lastOcr.value = message }
    fun reportCameraCompatibility(message: String) { _cameraCompatibility.value = message }

    fun recordCameraEvent(tag: String, detail: String = "") {
        synchronized(cameraEventsLock) {
            val nowEpochMs = System.currentTimeMillis()
            val nowElapsedMs = SystemClock.elapsedRealtime()
            if (tag == "openRequested" || cameraOpenOriginMs == 0L) {
                cameraOpenOriginMs = nowElapsedMs
            }
            val deltaMs = (nowElapsedMs - cameraOpenOriginMs).coerceAtLeast(0L)
            val ts = timeFormatter.format(Date(nowEpochMs))
            val entry = if (detail.isNotBlank()) "$ts +${deltaMs}ms [$tag] $detail" else "$ts +${deltaMs}ms [$tag]"
            if (cameraEventsBuffer.size >= 25) cameraEventsBuffer.removeFirst()
            cameraEventsBuffer.addLast(entry)
            _cameraStartupEvents.value = cameraEventsBuffer.toList()
        }
    }

    private companion object {
        const val MULTI_FRAME_MODE_KEY = "multi_frame_mode"
    }
}
