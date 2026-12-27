package com.redisense.rediscan.core.data

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Device-local "which SyncProvider is connected" state — never synced. Mirrors DriveAuthRepository's plain-prefs precedent. */
@Singleton
class ActiveProviderStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs by lazy { context.getSharedPreferences("active_provider", Context.MODE_PRIVATE) }

    private val _activeProviderId by lazy { MutableStateFlow(prefs.getString(KEY_PROVIDER_ID, null)) }
    val activeProviderIdFlow: StateFlow<String?> by lazy { _activeProviderId.asStateFlow() }

    fun activeProviderId(): String? = prefs.getString(KEY_PROVIDER_ID, null)

    fun setActiveProvider(providerId: String) {
        prefs.edit { putString(KEY_PROVIDER_ID, providerId) }
        _activeProviderId.value = providerId
    }

    fun clearActiveProvider() {
        prefs.edit { remove(KEY_PROVIDER_ID) }
        _activeProviderId.value = null
    }

    private companion object {
        const val KEY_PROVIDER_ID = "provider_id"
    }
}
