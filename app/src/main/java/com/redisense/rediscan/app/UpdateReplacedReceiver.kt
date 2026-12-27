package com.redisense.rediscan.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.redisense.rediscan.core.data.ProgressNotifications

/**
 * Cleans up staged update artifacts after a self-update completes.
 * Never launches `MainActivity` from `MY_PACKAGE_REPLACED`.
 */
class UpdateReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val wasManualInstall = AppUpdateManager.consumeRecentManualInstall(context)
        AppUpdateManager.cleanupUpdateCacheFiles(context)
        AppUpdateManager.clearPersistedStagedState(context)
        ProgressNotifications.cancelAppUpdate(context)
        ProgressNotifications.notifyAppUpdated(context, BuildConfig.VERSION_NAME, headsUpReopen = wasManualInstall)
    }
}
