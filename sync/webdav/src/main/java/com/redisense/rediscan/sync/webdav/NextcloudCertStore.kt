package com.redisense.rediscan.sync.webdav

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** TOFU cert pin storage, keyed by host — device-local, never synced. */
@Singleton
class NextcloudCertStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs by lazy { context.getSharedPreferences("nextcloud_cert_pins", Context.MODE_PRIVATE) }

    fun pinnedFingerprint(host: String): String? = prefs.getString(host, null)

    fun pin(host: String, sha256Fingerprint: String) {
        prefs.edit { putString(host, sha256Fingerprint) }
    }

    fun clear(host: String) {
        prefs.edit { remove(host) }
    }
}
