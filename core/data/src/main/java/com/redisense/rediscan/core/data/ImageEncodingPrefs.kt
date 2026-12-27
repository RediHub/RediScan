package com.redisense.rediscan.core.data

import android.content.Context
import androidx.core.content.edit
import com.redisense.rediscan.core.storage.StoredImageFormat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ImageEncodingPrefs @Inject constructor(@ApplicationContext private val context: Context) {
    private val prefs by lazy { context.getSharedPreferences("image_encoding", Context.MODE_PRIVATE) }
    fun getFormat(): StoredImageFormat = StoredImageFormat.entries.firstOrNull {
        it.name == prefs.getString("format", null)
    } ?: StoredImageFormat.HEIC
    fun setFormat(format: StoredImageFormat) { prefs.edit { putString("format", format.name) } }
}
