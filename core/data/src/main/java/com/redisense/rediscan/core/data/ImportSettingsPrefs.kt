package com.redisense.rediscan.core.data

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Device-local PDF import render DPI (Settings > Scan quality). Mirrors OnboardingPrefs' plain-prefs precedent. */
@Singleton
class ImportSettingsPrefs @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs by lazy { context.getSharedPreferences("import_settings", Context.MODE_PRIVATE) }

    fun getDpi(): Int = prefs.getInt(KEY_DPI, DEFAULT_DPI)

    fun setDpi(dpi: Int) {
        prefs.edit { putInt(KEY_DPI, dpi) }
    }

    companion object {
        const val DPI_ADAPTIVE = 0
        const val ADAPTIVE_VECTOR_FALLBACK_DPI = 300
        val ALLOWED_DPIS = listOf(DPI_ADAPTIVE, 300, 400, 500, 600)
        const val DEFAULT_DPI = DPI_ADAPTIVE
        private const val KEY_DPI = "dpi"
    }
}
