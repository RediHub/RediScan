package com.redisense.rediscan.core.data

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Device-local "has the first-launch onboarding flow been completed" flag. Mirrors ActiveProviderStore's plain-prefs precedent. */
@Singleton
class OnboardingPrefs @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs by lazy { context.getSharedPreferences("onboarding", Context.MODE_PRIVATE) }

    fun isCompleted(): Boolean = prefs.getBoolean(KEY_COMPLETED, false)

    fun setCompleted() {
        prefs.edit { putBoolean(KEY_COMPLETED, true) }
    }

    private companion object {
        const val KEY_COMPLETED = "completed"
    }
}
