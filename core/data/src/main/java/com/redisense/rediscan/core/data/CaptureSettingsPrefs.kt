package com.redisense.rediscan.core.data

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Device-local "last selected flash mode" — persists across scans and app relaunch.
 * Mirrors OnboardingPrefs' plain-prefs precedent. Stores the enum's plain name() as a
 * String rather than the FlashMode type itself: FlashMode lives in :feature:capture,
 * which core/data can't depend on.
 * Also retains the last successfully opened capture dimensions across app relaunches.
 */
@Singleton
class CaptureSettingsPrefs @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs by lazy { context.getSharedPreferences("capture_settings", Context.MODE_PRIVATE) }

    fun getFlashModeName(): String? = prefs.getString(KEY_FLASH_MODE, null)

    fun setFlashModeName(name: String) {
        prefs.edit { putString(KEY_FLASH_MODE, name) }
    }

    /** Dimensions only: capture route and vendor flags come from current camera support. */
    fun getCaptureResolutionSize(): Pair<Int, Int>? {
        val parts = prefs.getString(KEY_CAPTURE_RESOLUTION, null)?.split('x') ?: return null
        if (parts.size != 2) return null
        val width = parts[0].toIntOrNull() ?: return null
        val height = parts[1].toIntOrNull() ?: return null
        return if (width > 0 && height > 0) width to height else null
    }

    fun setCaptureResolutionSize(width: Int, height: Int) {
        require(width > 0 && height > 0)
        prefs.edit { putString(KEY_CAPTURE_RESOLUTION, "${width}x${height}") }
    }

    private val _reviewAfterEachScan by lazy {
        MutableStateFlow(getReviewAfterEachScan())
    }
    val reviewAfterEachScan: StateFlow<Boolean>
        get() = _reviewAfterEachScan.asStateFlow()

    fun getReviewAfterEachScan(): Boolean = prefs.getBoolean(KEY_REVIEW_AFTER_EACH_SCAN, false)

    fun setReviewAfterEachScan(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_REVIEW_AFTER_EACH_SCAN, enabled) }
        _reviewAfterEachScan.value = enabled
    }

    private companion object {
        const val KEY_FLASH_MODE = "flash_mode"
        const val KEY_CAPTURE_RESOLUTION = "capture_resolution"
        const val KEY_REVIEW_AFTER_EACH_SCAN = "review_after_each_scan"
    }
}
